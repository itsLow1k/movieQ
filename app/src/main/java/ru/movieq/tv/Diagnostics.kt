package ru.movieq.tv

import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.zip.CRC32
import javax.net.ssl.SSLException
import org.json.JSONException
import ru.movieq.tv.data.update.UpdateHttpException
import ru.movieq.tv.data.network.ApiHttpException
import ru.movieq.tv.data.source.hdrezka.HdRezkaAccessException
import ru.movieq.tv.data.source.hdrezka.HdRezkaHttpException
import ru.movieq.tv.data.source.rutor.RutorUnknownPage

internal enum class FailureAt(val id: String) {
    AUTH("auth"), VOICE("speech"), PROBE("probe"), TORRAPP("torrapp"), PREFERENCES("preferences"),
    CRASH("crash"), WEB("web"), PAGES("pages"), JACRED("jacred"), RUTOR("rutor"),
    REZKA("rezka"), TITLE("title"), STREAM("stream"), PLAYER("player"), TORRENT("torrent"),
    HANDOFF("handoff"), CHECK("check"), DOWNLOAD("download"), INSTALL("install"), LIBRARY("library"), STORAGE("storage")
}

internal enum class FailureKind(val id: String) {
    DISK("disk"), PERMISSION("permission"), LINKAGE("linkage"), DATABASE("database"), FILE("file"),
    TIMEOUT("timeout"), DNS("dns"), TLS("tls"), CONNECT("connect"), SOCKET("socket"),
    HTTP("http"), EOF("eof"), ACCESS("access"), FORMAT("format"), IO("io"), MEMORY("memory"),
    NULL("null"), INDEX("index"), STATE("state"), ARGUMENT("arg"), CAST("cast"), SECURITY("security"),
    STACK("stack"), MISSING("missing"), OTHER("other")
}

internal object Diagnostics {
    private val appFile = Regex("""[A-Za-z0-9_]+\.kt""")
    private val shortClass = Regex("""[a-z]{1,6}[0-9]{0,5}""")
    private val version = BuildConfig.VERSION_NAME.substringBefore('-') +
        when (BuildConfig.BUILD_TYPE) {
            "debug" -> "d"
            "releaseCheck" -> "c"
            else -> "r"
        } + BuildConfig.VERSION_CODE
    // Only bounded categories may leave the device, including for errors without stack frames.
    private val environment = """\.e[0-9]{2}\.(?:phone|tablet|tv|box|tvunknown|other)\.(?:main|worker)\.(?:boot|active|long)\.""" +
        """(?:none|read|write|clear|session|history|settings|favorite|local|remote|tracker|jacred|rutor|rezka|""" +
        """create|load|inspect|credentials|prefill|auto|manual|size|hash|package|version|sdk|folder|save|""" +
        """network|audio|busy|service|permission|fallback|fetch|render|webview|probe|redirect|format|hlsend)"""
    private val playback = """\.p(?:open|voice|episode|quality|playing|lookup|voiceurl|episodeurl)\.[lrfq][hmou][nbfs][xadl][0-3][0-3][fmso]"""
    private val pattern = Regex(
        """diag:[0-9]{1,2}\.[0-9]{1,2}\.[0-9]{1,3}[a-z]?[drc][1-9][0-9]{0,8}\.""" +
            FailureAt.entries.joinToString("|", "(", ")") { it.id } + """\.""" +
            FailureKind.entries.joinToString("|", "(", ")") { it.id } +
            """\.(0|[45][0-9]{2})\.(0|[1-7][0-9]{3})(?:$environment)?(?:$playback)?(?:\.[0-9a-f]{8}x[0-9]{1,6}){0,5}"""
    )

    fun valid(key: String) = key.length <= 145 && pattern.matches(key)

    private fun category(error: Throwable?) = when (error) {
        is java.io.FileNotFoundException -> FailureKind.FILE
        is LinkageError -> FailureKind.LINKAGE
        is android.database.sqlite.SQLiteFullException -> FailureKind.DISK
        is android.database.sqlite.SQLiteException -> FailureKind.DATABASE
        is android.content.ActivityNotFoundException -> FailureKind.MISSING
        is SocketTimeoutException, is java.util.concurrent.TimeoutException -> FailureKind.TIMEOUT
        is UnknownHostException -> FailureKind.DNS
        is SSLException -> FailureKind.TLS
        is ConnectException, is java.net.NoRouteToHostException -> FailureKind.CONNECT
        is SocketException -> FailureKind.SOCKET
        is EOFException -> FailureKind.EOF
        is HdRezkaAccessException -> FailureKind.ACCESS
        is JSONException, is RutorUnknownPage, is NumberFormatException -> FailureKind.FORMAT
        is java.io.InterruptedIOException -> FailureKind.TIMEOUT
        is IOException -> FailureKind.IO
        is OutOfMemoryError -> FailureKind.MEMORY
        is StackOverflowError -> FailureKind.STACK
        is NullPointerException -> FailureKind.NULL
        is IndexOutOfBoundsException -> FailureKind.INDEX
        is IllegalStateException -> FailureKind.STATE
        is IllegalArgumentException -> FailureKind.ARGUMENT
        is ClassCastException -> FailureKind.CAST
        is SecurityException -> FailureKind.SECURITY
        else -> FailureKind.OTHER
    }

    // Only code coordinates. Never format the exception, message, thread, path or request.
    internal fun frameCode(frame: StackTraceElement, debug: Boolean): String? {
        val owner = frame.className
        val inApp = owner.startsWith("ru.movieq.tv.")
        val symbol = if (debug) {
            if (!inApp) return null
            frame.fileName?.takeIf(appFile::matches) ?: return null
        } else {
            if (!inApp && !shortClass.matches(owner)) return null
            owner + "#" + frame.methodName
        }
        val id = CRC32().apply { update(symbol.toByteArray()) }.value.toString(16).padStart(8, '0')
        return id + "x" + frame.lineNumber.coerceIn(0, 999999)
    }

    fun key(at: FailureAt, error: Throwable? = null, reason: FailureKind? = null,
            media: Int = 0, http: Int = 0, context: String = ""): String {
        val chain = generateSequence(error) { it.cause }.take(6).toList()
        val status = (listOf(http) + chain.mapNotNull {
            when (it) {
                is ApiHttpException -> it.statusCode
                is UpdateHttpException -> it.code
                is HdRezkaHttpException -> it.code
                else -> null
            }
        }).firstOrNull { it in 400..599 } ?: 0
        val cause = reason ?: if (status != 0) FailureKind.HTTP else chain.asReversed()
            .map(::category).firstOrNull { it != FailureKind.OTHER } ?: FailureKind.OTHER
        val player = media.takeIf { at == FailureAt.PLAYER && it in 1000..7999 } ?: 0
        val frames = chain.asReversed().asSequence().filterNot { it is OutOfMemoryError || it is StackOverflowError }
            .flatMap { it.stackTrace.asSequence().take(64) }
            .mapNotNull { frameCode(it, BuildConfig.DEBUG) }.distinct().take(5)
        return buildString {
            append("diag:$version." + at.id + "." + cause.id + ".$status.$player")
            append(context)
            for (frame in frames) {
                if (length + frame.length + 1 > 145) break
                append('.').append(frame)
            }
        }
    }
}
