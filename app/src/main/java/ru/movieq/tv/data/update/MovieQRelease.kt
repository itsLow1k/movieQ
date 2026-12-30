package ru.movieq.tv.data.update

import android.content.Context
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.BufferedSink
import okio.HashingSource
import okio.Source
import okio.buffer
import okio.sink
import okio.source
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import ru.movieq.tv.BuildConfig
import ru.movieq.tv.data.network.readCancellable
import ru.movieq.tv.data.network.readLimitedBytes

internal class UpdateHttpException(val code: Int, message: String) : IllegalStateException(message)

internal class UpdateValidationException(val point: String, message: String) : IllegalStateException(message)

internal object MovieQRelease {
    private inline fun verifyApk(valid: Boolean, point: String, message: () -> String) {
        if (!valid) throw UpdateValidationException(point, message())
    }

    const val PACKAGE = "ru.movieq.tv"
    private const val REPOSITORY = "itsLow1k/movieQ"
    private const val APK_LIMIT = 100 * 1024 * 1024L
    private val versionPattern = Regex("""(\d+)\.(\d+)\.(\d+)([a-z]?)""")
    private val digestPattern = Regex("sha256:[a-f0-9]{64}", RegexOption.IGNORE_CASE)
    private val notesListMarker = Regex("""^(?:[-*+] |\d+[.)] )""")
    private val notesLink = Regex("""!?\[([^\]]*)\]\([^)]+\)""")
    private val http = OkHttpClient.Builder()
        .followSslRedirects(false)
        .callTimeout(90, TimeUnit.SECONDS)
        .build()

    data class Asset(val version: String, val url: HttpUrl, val size: Long, val sha256: String, val fullNotes: String)

    private const val RELEASES_URL = "https://api.github.com/repos/$REPOSITORY/releases"

    private suspend fun githubJson(url: String, limit: Int): String {
        val request = Request.Builder().url(url).header("Accept", "application/vnd.github+json").build()
        return http.newCall(request).readCancellable { response ->
            requireSuccess(response.code)
            response.body.readLimitedBytes(limit) {
                IllegalStateException("Ответ GitHub слишком большой.")
            }.toString(Charsets.UTF_8)
        }
    }

    suspend fun check(declinedVersion: String? = null): Asset? = withContext(Dispatchers.Default) {
        val latest = JSONObject(githubJson("$RELEASES_URL/latest", 512 * 1024))
        val asset = selectAsset(latest, BuildConfig.VERSION_NAME, declinedVersion) ?: return@withContext null
        withReleaseHistory(asset, BuildConfig.VERSION_NAME) { page ->
            JSONArray(githubJson("$RELEASES_URL?per_page=100&page=$page", 4 * 1024 * 1024))
        }
    }

    internal suspend fun withReleaseHistory(
        latest: Asset,
        installedVersion: String,
        loadPage: suspend (Int) -> JSONArray
    ): Asset {
        val installed = requireNotNull(parseVersion(installedVersion.substringBefore('-')))
        val target = requireNotNull(parseVersion(latest.version))
        val notes = mutableMapOf(latest.version to latest.fullNotes)
        // Keep the verified update available even when GitHub cannot return the history.
        val complete = try {
            withTimeoutOrNull(8_000L) {
                var page = 1
                do {
                    val releases = loadPage(page++)
                    for (index in 0 until releases.length()) {
                        val release = releases.optJSONObject(index) ?: continue
                        if (release.optBoolean("draft") || release.optBoolean("prerelease")) continue
                        val tag = release.optString("tag_name")
                        if (!tag.startsWith("v")) continue
                        val version = tag.drop(1)
                        val parsed = parseVersion(version) ?: continue
                        if (compareVersions(parsed, installed) <= 0 || compareVersions(parsed, target) >= 0) continue
                        if (version !in notes) notes[version] = releaseNotes(release)
                    }
                } while (releases.length() == 100)
                true
            } ?: false
        } catch (error: CancellationException) {
            throw error
        } catch (_: IOException) {
            false
        } catch (_: JSONException) {
            false
        } catch (_: IllegalStateException) {
            false
        }
        if (complete && notes.size == 1) return latest
        val versions = notes.keys.sortedWith { a, b -> compareVersions(parseVersion(b)!!, parseVersion(a)!!) }
        val sections = versions.joinToString("\n\n") { version ->
            val changes = notes.getValue(version).ifBlank { "Описание выпуска отсутствует." }
            "Версия $version\n$changes"
        }
        val warning = if (complete) "" else "Не удалось загрузить всю историю выпусков.\n\n"
        return latest.copy(fullNotes = warning + sections)
    }

    private fun releaseNotes(release: JSONObject): String =
        if (release.isNull("body")) "" else formatNotes(release.optString("body"))

    internal fun selectAsset(release: JSONObject, installedVersion: String, declinedVersion: String? = null): Asset? {
        val tag = release.optString("tag_name")
        val version = tag.removePrefix("v")
        val published = parseVersion(version)
        val installed = parseVersion(installedVersion.substringBefore('-'))
        check(tag == "v$version" && published != null && installed != null &&
            !release.optBoolean("draft") && !release.optBoolean("prerelease")) {
            "Не удалось определить версию стабильного выпуска movieQ."
        }
        if (compareVersions(published, installed) <= 0) return null
        if (!isNewerThanDeclined(version, declinedVersion)) return null

        val filename = "movieQ-$version.apk"
        val assets = release.getJSONArray("assets")
        val apk = (0 until assets.length()).mapNotNull(assets::optJSONObject).singleOrNull {
            it.optString("name") == filename && it.optString("state") == "uploaded"
        }
        checkNotNull(apk) { "В выпуске $tag нет APK movieQ." }
        val url = apk.optString("browser_download_url").toHttpUrlOrNull()
        val expectedUrl = "https://github.com/$REPOSITORY/releases/download/$tag/$filename"
        val size = apk.optLong("size")
        val digest = apk.optString("digest")
        check(url != null && url.toString() == expectedUrl && size in 1..APK_LIMIT &&
            digestPattern.matches(digest)) { "GitHub не предоставил данные для проверки APK movieQ." }
        return Asset(version, url, size, digest.substringAfter(':').lowercase(), releaseNotes(release))
    }

    private fun formatNotes(body: String): String {
        val lines = body.lineSequence().map(String::trim).filter { line ->
            line.isNotEmpty() && !line.startsWith("**Full Changelog**:", ignoreCase = true)
        }.map { line ->
            val text = line.trimStart('#').trimStart().replaceFirst(notesListMarker, "")
                .replace(notesLink, "$1")
                .replace("**", "").replace("`", "").trim()
            if (notesListMarker.containsMatchIn(line) && text.isNotEmpty()) "• $text" else text
        }.filter(String::isNotEmpty)
        return lines.joinToString("\n")
    }

    sealed interface Progress {
        data object Connecting : Progress
        data class Downloading(val bytes: Long) : Progress
        data object Verifying : Progress
    }

    suspend fun download(context: Context, asset: Asset, report: (Progress) -> Unit): File {
        val directory = File(context.cacheDir, "movieq-update")
        val apk = File(directory, "movieQ.apk")
        val cached = withContext(Dispatchers.IO) {
            if (!apk.isFile || apk.length() != asset.size) return@withContext false
            report(Progress.Verifying)
            val hashingSource = HashingSource.sha256(apk.source())
            hashingSource.buffer().use { source -> source.skip(asset.size) }
            if (hashingSource.hash.hex() != asset.sha256) return@withContext false
            checkPackage(context, apk, asset.version)
            true
        }
        if (cached) return apk
        report(Progress.Connecting)
        val request = Request.Builder().url(asset.url).build()
        return http.newCall(request).readCancellable { response ->
            requireSuccess(response.code)
            verifyApk(directory.isDirectory || directory.mkdirs(), "folder") { "Не удалось подготовить папку обновления." }
            val partial = File.createTempFile("movieq-", ".apk", directory)
            try {
                partial.sink().buffer().use { output ->
                    copyApk(response.body.source(), output, asset, report)
                }
                checkPackage(context, partial, asset.version)
                verifyApk(partial.renameTo(apk), "save") { "Не удалось сохранить APK movieQ." }
                apk
            } finally {
                partial.delete()
            }
        }
    }

    internal fun copyApk(input: Source, output: BufferedSink, asset: Asset, report: (Progress) -> Unit) {
        val hashingSource = HashingSource.sha256(input)
        hashingSource.buffer().use { source ->
            var received = 0L
            var lastPercent = 0L
            report(Progress.Downloading(0))
            while (received < asset.size) {
                source.require(1)
                val count = minOf(source.buffer.size, asset.size - received)
                output.write(source, count)
                received += count
                val percent = received * 100 / asset.size
                if (percent > lastPercent) {
                    report(Progress.Downloading(received))
                    lastPercent = percent
                }
            }
            verifyApk(source.exhausted(), "size") { "Размер APK movieQ не соответствует выпуску." }
            report(Progress.Verifying)
            verifyApk(hashingSource.hash.hex() == asset.sha256, "hash") { "APK movieQ не прошёл проверку целостности." }
        }
    }

    private fun parseVersion(version: String): List<Int>? {
        val match = versionPattern.matchEntire(version) ?: return null
        val numbers = (1..3).map { match.groupValues[it].toIntOrNull() ?: return null }
        val suffix = match.groupValues[4].singleOrNull()
        return numbers + (suffix?.let { it - 'a' + 1 } ?: 0)
    }

    private fun compareVersions(left: List<Int>, right: List<Int>): Int =
        left.indices.firstOrNull { left[it] != right[it] }?.let { left[it].compareTo(right[it]) } ?: 0

    fun isNewerThanDeclined(version: String, declinedVersion: String?): Boolean {
        val published = parseVersion(version) ?: return false
        val declined = declinedVersion?.let(::parseVersion) ?: return true
        return compareVersions(published, declined) > 0
    }

    private fun requireSuccess(code: Int) {
        if (code !in 200..299) throw UpdateHttpException(code,
            if (code == 404) "Выпуск или APK movieQ недоступен на GitHub." else "GitHub вернул ошибку HTTP $code."
        )
    }

    private fun checkPackage(context: Context, apk: File, version: String) {
        val info = context.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)
        if (info == null || info.packageName != context.packageName || info.versionName != version) {
            throw UpdateValidationException("package", "Скачанный APK не соответствует выпуску movieQ.")
        }
        verifyApk(PackageInfoCompat.getLongVersionCode(info) > BuildConfig.VERSION_CODE, "version") {
            "Номер сборки APK должен быть выше установленного."
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            verifyApk((info.applicationInfo?.minSdkVersion ?: 0) <= Build.VERSION.SDK_INT, "sdk") {
                "Этому выпуску нужна более новая версия Android."
            }
        }
    }
}
