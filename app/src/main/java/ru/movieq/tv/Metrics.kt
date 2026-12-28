package ru.movieq.tv

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.SystemClock
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import ru.movieq.tv.data.network.MovieQVps
import okhttp3.Request
import ru.movieq.tv.data.network.VpsSecurity
import okhttp3.RequestBody.Companion.toRequestBody
import ru.movieq.tv.data.settings.SourceSearchMode

internal enum class Metric(val code: String) {
    LAUNCH("actions:launch"), LIBRARY("actions:library"), SETTINGS("actions:settings"),
    VOICE("actions:voice"), SEARCH("actions:search"), TORRENT("actions:torrent"),
    PLAY("actions:play"), FAVORITE("actions:favorite"),
    OFFER("update:offer"), DOWNLOAD("update:start"), DOWNLOADED("update:done"),
    UPDATED("update:upgraded"), UPDATE_ERROR("update:failed"),
    SEARCH_ERROR("errors:search"), PLAYER_ERROR("errors:player"),
    CRASH("errors:crash"), TORRENT_ERROR("errors:torrent")
}

internal fun durationBand(ms: Long) = when {
    ms < 1000 -> "fast"
    ms < 3000 -> "medium"
    ms < 10000 -> "slow"
    else -> "long"
}

internal fun counterRequest(key: String, count: Int, signingKey: String = BuildConfig.REPORT_KEY): Request {
    val body = "$key:$count".toByteArray()
    return MovieQVps.request("count")
        .header("X-MovieQ-Report", VpsSecurity.report(body, signingKey))
        .post(body.toRequestBody("application/octet-stream".toMediaType()))
        .build()
}

private val allowedCounters = buildSet {
    Metric.entries.forEach { add(it.code) }
    SourceSearchMode.entries.forEach { add("source:" + it.name) }
    for (band in listOf("fast", "medium", "slow", "long")) {
        add("search_time:$band")
        add("load_time:$band")
    }
}

internal fun queuedCounters(values: Map<String, *>): MutableMap<String, Int> = mutableMapOf<String, Int>().apply {
    for (key in values.keys) {
        if (key !in allowedCounters && !(key.startsWith("diag:") && Diagnostics.valid(key))) continue
        val n = values[key]
        if (n is Int && n in 1..10000) put(key, n)
    }
}

// Only fixed counter names can enter this queue. Never pass an error message, URL or query.
internal object Metrics {
    private var prefs: SharedPreferences? = null
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    internal var post: (Request) -> Int = { request ->
        MovieQVps.client.newCall(request).execute().use { it.code }
    }
    private var appContext: Context? = null
    private var sending = false
    private val day get() = TimeUnit.MILLISECONDS.toDays(System.currentTimeMillis())

    @Synchronized fun start(context: Context, launch: Boolean) {
        if (BuildConfig.REPORT_KEY.isEmpty()) return
        val p = context.getSharedPreferences("daily_counts", Context.MODE_PRIVATE)
        appContext = context.applicationContext
        prefs = p
        val previous = p.getInt("version", 0)
        if (previous in 1 until BuildConfig.VERSION_CODE) hit(Metric.UPDATED)
        if (previous != BuildConfig.VERSION_CODE) p.edit().putInt("version", BuildConfig.VERSION_CODE).apply()
        if (launch) hit(Metric.LAUNCH)
        flush()
    }

    fun hit(metric: Metric) = increment(metric.code, metric == Metric.CRASH)

    fun failure(at: FailureAt, error: Throwable? = null, reason: FailureKind? = null,
                media: Int = 0, http: Int = 0) {
        if (error is kotlinx.coroutines.CancellationException) return
        runCatching {
            val key = Diagnostics.key(at, error, reason, media, http)
            if (Diagnostics.valid(key)) increment(key, at == FailureAt.CRASH)
        }
    }

    fun search(source: SourceSearchMode): Long {
        hit(Metric.SEARCH)
        increment("source:" + source.name)
        return SystemClock.elapsedRealtime()
    }

    fun finishSearch(started: Long, failed: Boolean) {
        if (started == 0L) return
        if (failed) hit(Metric.SEARCH_ERROR)
        else increment("search_time:" + durationBand(SystemClock.elapsedRealtime() - started))
    }

    fun videoReady(started: Long) {
        if (started == 0L) return
        hit(Metric.PLAY)
        increment("load_time:" + durationBand(SystemClock.elapsedRealtime() - started))
    }

    @Synchronized private fun increment(key: String, sync: Boolean = false) {
        val p = prefs ?: return
        if (key.startsWith("diag:") && !p.contains(key) && p.all.keys.count { it.startsWith("diag:") } >= 64) return
        val edit = p.edit().putInt(key, (p.getInt(key, 0) + 1).coerceAtMost(10000))
        if (sync) edit.commit() else edit.apply()
    }

    // One upload window per UTC day. Unsent counters survive offline sessions.
    @Synchronized fun flush() {
        val p = prefs ?: return
        val today = day
        if (p.getLong("last", -1) >= today || sending) return
        p.edit().putLong("last", today).apply()
        val counters = queuedCounters(p.all)
        val country = Locale.getDefault().country
        if (country in Locale.getISOCountries()) counters["region:$country"] = 1
        val android = Build.VERSION.RELEASE.substringBefore('.').toIntOrNull()
        if (android != null && android in 6..20) counters["android:$android"] = 1
        counters["version:" + BuildConfig.VERSION_NAME.substringBefore('-')] = 1
        val context = appContext
        sending = true
        worker.launch {
            try {
                MovieQVps.quietly("metrics") {
                    send(p, counters, context)
                }
            } finally {
                synchronized(this@Metrics) { sending = false }
            }
        }
    }

    private fun send(p: SharedPreferences, counters: Map<String, Int>, context: Context?) {
        for ((key, count) in counters.entries.shuffled()) {
            val limit = when {
                key == "update:upgraded" -> 1
                key.startsWith("diag:") || key.startsWith("update:") -> 100
                else -> 1000
            }
            val sent = minOf(count, limit)
            val status = post(counterRequest(key, sent))
            synchronized(this) {
                if (status != 204) {
                    MovieQVps.log("metrics", "HTTP $status")
                    return
                }
                val remaining = p.getInt(key, 0) - sent
                val edit = p.edit()
                if (remaining > 0) edit.putInt(key, remaining) else edit.remove(key)
                edit.apply()
            }
        }
        if (context != null) reportDevice(p, context)
    }

    internal fun reportDevice(p: SharedPreferences, context: Context) {
        // Keep this separate from the daily queue. Only a local acknowledgement survives upgrades.
        if (!p.getBoolean("deviceReported", false)) {
            val device = runCatching { context.installationDevice() }.getOrDefault(InstallationDevice.OTHER)
            if (post(counterRequest("device:" + device.bucket, 1)) == 204) {
                p.edit().putBoolean("deviceReported", true).commit()
            }
        }
    }
}
