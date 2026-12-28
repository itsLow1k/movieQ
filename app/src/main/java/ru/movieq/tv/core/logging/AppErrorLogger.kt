package ru.movieq.tv.core.logging

import ru.movieq.tv.FailureAt
import ru.movieq.tv.Metrics
import ru.movieq.tv.Metric
import android.content.Context
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

object AppErrorLogger {
    private const val TAG = "AppErrorLogger"
    private const val LOG_DIR = "logs"
    private const val LOG_FILE = "errors.log"
    private const val MAX_LOG_SIZE_BYTES = 512 * 1024L
    private const val ROTATED_LOG_FILE = "errors-prev.log"

    @Volatile
    private var appContext: Context? = null

    private val timestampFormatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    // log() вызывается из множества мест приложения, в т.ч. синхронно из UI/main
    // потока (например, из onFailure/catch внутри колбэков SearchController,
    // RuTrackerParallelPageFetcher, MainScreenView — как раз в момент сетевых
    // ошибок при поиске, что не редкость на нестабильном соединении). writeEntry
    // при этом делает блокирующий дисковый I/O (append, а при превышении
    // MAX_LOG_SIZE_BYTES — ещё и полное копирование файла при ротации), что
    // могло приводить к подвисаниям UI/пропущенным кадрам именно тогда, когда
    // пользователь уже видит проблему на экране. Запись файла лога вынесена в
    // отдельный однопоточный executor — сам вызов log() с главного потока
    // теперь не блокируется на диске, а порядок записей в файле сохраняется
    // (одна очередь, одна фоновая нить).
    private val logWriter = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "AppErrorLogger-writer").apply { isDaemon = true }
    }

    fun initialize(context: Context) {
        appContext = context.applicationContext
    }

    fun log(tag: String, message: String, throwable: Throwable? = null) {
        log(tag, message, throwable, sync = false)
    }

    private fun log(tag: String, message: String, throwable: Throwable?, sync: Boolean) {
        val entry = buildString {
            append(timestamp())
            append(" [")
            append(tag)
            append("] ")
            append(message)
            append('\n')
            if (throwable != null) {
                append(formatThrowable(throwable))
                append('\n')
            }
        }

        Log.e(tag, message, throwable)
        if (sync) {
            // Необработанное исключение приводит к скорому завершению процесса
            // (см. installGlobalHandler) — если запись в лог была бы асинхронной
            // и здесь, фоновая нить писателя могла бы не успеть сбросить данные
            // на диск до смерти процесса, и самый важный лог (краш) был бы
            // потерян. Поэтому именно для краша запись выполняется синхронно.
            writeEntry(entry)
        } else {
            runCatching {
                logWriter.execute { writeEntry(entry) }
            }.onFailure {
                // Executor может быть уже отвергнут (например, во время завершения
                // процесса) — в этом случае просто пропускаем запись в файл,
                // logcat-запись выше уже сделана.
            }
        }
    }

    fun installGlobalHandler() {
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { Metrics.hit(Metric.CRASH) }
            Metrics.failure(FailureAt.CRASH, throwable)
            log(
                tag = TAG,
                message = "Uncaught exception in thread '${thread.name}'",
                throwable = throwable,
                sync = true
            )
            previousHandler?.uncaughtException(thread, throwable)
        }
    }

    fun getLogFilePath(): String =
        resolveLogFile()?.absolutePath ?: "<logger is not initialized>"

    @Synchronized
    private fun writeEntry(entry: String) {
        runCatching {
            val file = resolveLogFile() ?: return
            rotateIfNeeded(file, entry.toByteArray().size.toLong())
            file.appendText(entry)
        }.onFailure {
            Log.e(TAG, "Failed to write error log", it)
        }
    }

    private fun resolveLogFile(): File? {
        val context = appContext ?: return null
        val baseDir = context.getExternalFilesDir(null) ?: context.filesDir
        val logDir = File(baseDir, LOG_DIR).apply { mkdirs() }
        return File(logDir, LOG_FILE)
    }

    private fun rotateIfNeeded(file: File, incomingSize: Long) {
        if (!file.exists()) return
        if (file.length() + incomingSize <= MAX_LOG_SIZE_BYTES) return

        val rotatedFile = File(file.parentFile, ROTATED_LOG_FILE)
        if (rotatedFile.exists()) {
            rotatedFile.delete()
        }
        file.copyTo(rotatedFile, overwrite = true)
        file.writeText("")
    }

    private fun timestamp(): String = synchronized(timestampFormatter) { timestampFormatter.format(Date()) }

    private fun formatThrowable(throwable: Throwable): String {
        val writer = StringWriter()
        PrintWriter(writer).use { printWriter ->
            throwable.printStackTrace(printWriter)
        }
        return writer.toString().trimEnd()
    }
}
