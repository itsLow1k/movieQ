package ru.movieq.tv.data.update

import android.content.Context
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.HashingSource
import okio.buffer
import okio.sink
import okio.source
import org.json.JSONObject
import ru.movieq.tv.BuildConfig
import ru.movieq.tv.data.network.readCancellable
import ru.movieq.tv.data.network.readLimitedBytes

internal object MovieQRelease {
    const val PACKAGE = "ru.movieq.tv"
    private const val REPOSITORY = "itsLow1k/movieQ"
    private const val APK_LIMIT = 100 * 1024 * 1024L
    private const val NOTES_LIMIT = 320
    private val versionPattern = Regex("""(\d+)\.(\d+)\.(\d+)""")
    private val digestPattern = Regex("sha256:[a-f0-9]{64}", RegexOption.IGNORE_CASE)
    private val notesListMarker = Regex("""^(?:[-*+] |\d+[.)] )""")
    private val notesLink = Regex("""!?\[([^\]]*)\]\([^)]+\)""")
    private val http = OkHttpClient.Builder()
        .followSslRedirects(false)
        .callTimeout(90, TimeUnit.SECONDS)
        .build()

    data class Asset(val version: String, val url: HttpUrl, val size: Long, val sha256: String, val notes: String, val fullNotes: String)

    suspend fun check(declinedVersion: String? = null): Asset? {
        val request = Request.Builder()
            .url("https://api.github.com/repos/$REPOSITORY/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .build()
        return http.newCall(request).readCancellable { response ->
            requireSuccess(response.code)
            val payload = response.body.readLimitedBytes(512 * 1024) {
                IllegalStateException("Ответ GitHub слишком большой.")
            }
            selectAsset(JSONObject(payload.toString(Charsets.UTF_8)), BuildConfig.VERSION_NAME, declinedVersion)
        }
    }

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
        val body = if (release.isNull("body")) "" else release.optString("body")
        return Asset(version, url, size, digest.substringAfter(':').lowercase(), formatNotes(body, brief = true), formatNotes(body, brief = false))
    }

    private fun formatNotes(body: String, brief: Boolean): String {
        val lines = body.lineSequence().map(String::trim).filter { line ->
            line.isNotEmpty() && (!brief || !line.startsWith('#')) && !line.startsWith("**Full Changelog**:", ignoreCase = true)
        }.map { line ->
            val text = line.trimStart('#').trimStart().replaceFirst(notesListMarker, "")
                .replace(notesLink, "$1")
                .replace("**", "").replace("`", "").trim()
            if (notesListMarker.containsMatchIn(line) && text.isNotEmpty()) "• $text" else text
        }.filter(String::isNotEmpty)
        if (!brief) return lines.joinToString("\n")
        val preview = lines.take(4).toList()
        val summary = preview.take(3).joinToString("\n")
        if (summary.length > NOTES_LIMIT) return summary.take(NOTES_LIMIT - 1).trimEnd() + "…"
        return if (preview.size > 3) "$summary…" else summary
    }

    suspend fun download(context: Context, asset: Asset): File {
        val directory = File(context.cacheDir, "movieq-update")
        val apk = File(directory, "movieQ.apk")
        val cached = withContext(Dispatchers.IO) {
            if (!apk.isFile || apk.length() != asset.size) return@withContext false
            val hashingSource = HashingSource.sha256(apk.source())
            hashingSource.buffer().use { source -> source.skip(asset.size) }
            if (hashingSource.hash.hex() != asset.sha256) return@withContext false
            checkPackage(context, apk, asset.version)
            true
        }
        if (cached) return apk
        val request = Request.Builder().url(asset.url).build()
        return http.newCall(request).readCancellable { response ->
            requireSuccess(response.code)
            check(directory.isDirectory || directory.mkdirs()) { "Не удалось подготовить папку обновления." }
            val partial = File.createTempFile("movieq-", ".apk", directory)
            try {
                val hashingSource = HashingSource.sha256(response.body.source())
                hashingSource.buffer().use { source ->
                    partial.sink().buffer().use { output -> output.write(source, asset.size) }
                    check(source.exhausted() && hashingSource.hash.hex() == asset.sha256) {
                        "APK movieQ не прошёл проверку целостности."
                    }
                }
                checkPackage(context, partial, asset.version)
                check(partial.renameTo(apk)) { "Не удалось сохранить APK movieQ." }
                apk
            } finally {
                partial.delete()
            }
        }
    }

    private fun parseVersion(version: String): List<Int>? {
        val match = versionPattern.matchEntire(version) ?: return null
        return match.groupValues.drop(1).map { it.toIntOrNull() ?: return null }
    }

    private fun compareVersions(left: List<Int>, right: List<Int>): Int =
        left.indices.firstOrNull { left[it] != right[it] }?.let { left[it].compareTo(right[it]) } ?: 0

    fun isNewerThanDeclined(version: String, declinedVersion: String?): Boolean {
        val published = parseVersion(version) ?: return false
        val declined = declinedVersion?.let(::parseVersion) ?: return true
        return compareVersions(published, declined) > 0
    }

    private fun requireSuccess(code: Int) {
        check(code in 200..299) {
            if (code == 404) "Выпуск или APK movieQ недоступен на GitHub." else "GitHub вернул ошибку HTTP $code."
        }
    }

    private fun checkPackage(context: Context, apk: File, version: String) {
        val info = context.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)
        check(info != null && info.packageName == context.packageName && info.versionName == version) {
            "Скачанный APK не соответствует выпуску movieQ."
        }
        check(PackageInfoCompat.getLongVersionCode(info) > BuildConfig.VERSION_CODE) {
            "Номер сборки APK должен быть выше установленного."
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            check((info.applicationInfo?.minSdkVersion ?: 0) <= Build.VERSION.SDK_INT) {
                "Этому выпуску нужна более новая версия Android."
            }
        }
    }
}
