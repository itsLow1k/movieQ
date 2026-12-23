package ru.movieq.tv.data.torrserver

import android.content.Context
import android.os.Build
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import ru.movieq.tv.config.TorrServerDefaults
import ru.movieq.tv.data.network.readCancellable

internal object TorrServeApk {
    const val RELEASE_URL = "https://github.com/YouROK/TorrServe/releases?q=MatriX"
    private const val API_URL = "https://api.github.com/repos/YouROK/TorrServe/releases"
    private const val RELEASES_PER_PAGE = 20
    private const val RELEASE_LIMIT = 512 * 1024L
    private const val APK_LIMIT = 100 * 1024 * 1024L
    private val matrixTag = Regex("""MatriX\.\d+(?:\.\d+)*\.Client""", RegexOption.IGNORE_CASE)
    private val digestPattern = Regex("sha256:[a-f0-9]{64}", RegexOption.IGNORE_CASE)
    private val http = OkHttpClient.Builder().followSslRedirects(false).callTimeout(90, TimeUnit.SECONDS).build()

    internal data class Asset(val url: HttpUrl, val size: Long, val sha256: String)

    fun cachedFile(cacheDir: File): File = File(cacheDir, "torrserve-install/TorrServe-MatriX.apk")

    suspend fun download(context: Context): File = withContext(Dispatchers.IO) {
        val asset = latestMatrixAsset()
        val apk = cachedFile(context.cacheDir)
        val directory = requireNotNull(apk.parentFile)
        check(directory.isDirectory || directory.mkdirs()) { "Не удалось создать папку для установки" }
        if (apk.isFile && apk.length() == asset.size && apk.inputStream().use { verify(asset, it, null) }) {
            checkPackage(context, apk)
            return@withContext apk
        }
        http.newCall(Request.Builder().url(asset.url).build()).readCancellable { response ->
            check(response.isSuccessful) { "GitHub вернул HTTP ${response.code}" }
            val partial = File.createTempFile("torrserve-", ".apk", directory)
            try {
                val valid = partial.outputStream().use { output -> response.body.byteStream().use { verify(asset, it, output) } }
                check(valid) { "Не удалось проверить APK TorrServe" }
                checkPackage(context, partial)
                check(partial.renameTo(apk)) { "Не удалось сохранить APK TorrServe" }
                apk
            } finally {
                partial.delete()
            }
        }
    }

    private suspend fun latestMatrixAsset(): Asset {
        var page = 1
        while (true) {
            val metadata = Request.Builder().url("$API_URL?per_page=$RELEASES_PER_PAGE&page=$page")
                .header("Accept", "application/vnd.github+json").build()
            val releases = http.newCall(metadata).readCancellable { response ->
                check(response.isSuccessful) { "GitHub вернул HTTP ${response.code}" }
                val payload = response.peekBody(RELEASE_LIMIT + 1).bytes()
                check(payload.size <= RELEASE_LIMIT) { "Ответ GitHub слишком большой" }
                JSONArray(payload.toString(Charsets.UTF_8))
            }
            selectMatrixAsset(releases)?.let { return it }
            check(releases.length() == RELEASES_PER_PAGE) { "В GitHub не найден стабильный релиз TorrServe MatriX" }
            page++
        }
    }

    internal fun selectMatrixAsset(releases: JSONArray): Asset? {
        val release = (0 until releases.length()).asSequence().mapNotNull(releases::optJSONObject).firstOrNull {
            !it.optBoolean("draft") && !it.optBoolean("prerelease") && matrixTag.matches(it.optString("tag_name"))
        } ?: return null
        val tag = release.getString("tag_name")
        val assets = release.getJSONArray("assets")
        val apks = (0 until assets.length()).mapNotNull(assets::optJSONObject).filter {
            val name = it.optString("name")
            it.optString("state") == "uploaded" && name.startsWith("TorrServe_") && name.endsWith(".apk")
        }
        val apk = apks.singleOrNull { it.optString("name") == "TorrServe_$tag.apk" } ?: apks.singleOrNull()
        checkNotNull(apk) { "В последнем релизе MatriX не найден универсальный APK TorrServe" }
        val url = apk.getString("browser_download_url").toHttpUrlOrNull()
        val size = apk.optLong("size")
        val digest = apk.optString("digest")
        check(url != null && url.isHttps && url.host == "github.com" && url.port == 443 &&
            url.pathSegments == listOf("YouROK", "TorrServe", "releases", "download", tag, apk.getString("name")) &&
            url.username.isEmpty() && url.password.isEmpty() && url.query == null && size in 1..APK_LIMIT &&
            digestPattern.matches(digest)) { "В релизе нет проверенных данных для APK TorrServe" }
        return Asset(url, size, digest.substringAfter(':').lowercase())
    }

    private fun checkPackage(context: Context, apk: File) {
        val info = context.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)
        check(info?.packageName == TorrServerDefaults.EXTERNAL_PACKAGE) {
            "Последний APK TorrServe не распознан на этом Android"
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            check((info.applicationInfo?.minSdkVersion ?: 0) <= Build.VERSION.SDK_INT) {
                "Последний TorrServe требует более новую версию Android"
            }
        }
    }

    private fun verify(asset: Asset, input: InputStream, output: OutputStream?): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        val stream = DigestInputStream(input, digest)
        val bytes = ByteArray(32 * 1024)
        var size = 0L
        while (true) {
            val count = stream.read(bytes)
            if (count < 0) break
            size += count
            if (size > asset.size) return false
            output?.write(bytes, 0, count)
        }
        return size == asset.size && digest.digest().toByteString().hex() == asset.sha256
    }
}
