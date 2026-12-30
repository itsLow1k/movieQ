package ru.movieq.tv

import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.UUID
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.SystemClock
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
    ADD("actions:add"), REMOVE("actions:remove"), HANDOFF("actions:handoff"),
    FRAME("actions:frame"), SWITCH("actions:switch"), EARLY("actions:early"), OVERFLOW("actions:overflow"),
    CANCEL("update:cancel"), INSTALL("update:install"),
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

internal fun counterRequest(key: String, count: Int, signingKey: String = BuildConfig.REPORT_KEY, receipt: String? = null): Request {
    val body = ((receipt?.let { "$it/" } ?: "") + "$key:$count").toByteArray()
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
        add("frame_time:$band")
    }
}

private val versionFormat = """[0-9]{1,2}\.[0-9]{1,2}\.[0-9]{1,3}[a-z]?"""
private val dynamicCounter = Regex(
    """(?:(?:version|upgrade):$versionFormat|stage:(?:start|offer|done|failed|cancel|install)\.$versionFormat""" +
        """|playback:(?:lookup|voiceurl|episodeurl|open|voice|episode|quality|playing)\.(?:start|retry|attempt|ready|recovered|exhausted|rollback|failed|cancel)\.$versionFormat""" +
        """|result:(?:HTML|RUTOR|HDREZKA|JACRED)\.(?:empty|ok|partial|error|cancel)""" +
        """|duration:(?:HTML|RUTOR|HDREZKA|JACRED)\.(?:fast|medium|slow|long)""" +
        """|android:(?:[6-9]|1[0-9]|20)|region:[A-Z]{2}|device:(?:phone|tablet|tv|box|tvunknown|other))"""
)

internal fun queuedCounters(values: Map<String, *>): MutableMap<String, Int> = mutableMapOf<String, Int>().apply {
    for (key in values.keys) {
        if (key !in allowedCounters && !dynamicCounter.matches(key) && !(key.startsWith("diag:") && Diagnostics.valid(key))) continue
        val n = values[key]
        if (n is Int && n in 1..10000) put(key, n)
    }
}

private enum class Group(val delayMs: Long) {
    UPGRADE(0), ERRORS(5_000), DEVICE(0), DAILY(0), ACTIONS(900_000);
    val lock = Mutex()
}

private fun groupOf(key: String) = when (key.substringBefore(':')) {
    "upgrade", "stage", "update" -> Group.UPGRADE
    "diag", "errors" -> Group.ERRORS
    "device" -> Group.DEVICE
    "android", "region", "version" -> Group.DAILY
    else -> Group.ACTIONS
}

internal data class SearchMeasurement(val source: String, val start: Long)

internal class ReportWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (BuildConfig.BUILD_TYPE != "release" || BuildConfig.REPORT_KEY.isEmpty() ||
            !TermsActivity.hasAccepted(applicationContext)) return Result.success()
        return if (Metrics.retry(applicationContext)) Result.success() else Result.retry()
    }
}

internal object Metrics {
    private val startedAt = System.nanoTime()
    @Volatile private var deviceType = InstallationDevice.OTHER
    private var prefs: SharedPreferences? = null
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    internal var post: (Request) -> Int = { request ->
        if (BuildConfig.BUILD_TYPE == "release") MovieQVps.client.newCall(request).execute().use { it.code }
        else 204 // Test builds never contact the production receiver.
    }
    private var appContext: Context? = null
    private val pending = mutableMapOf<Group, Job>()
    private val day get() = TimeUnit.MILLISECONDS.toDays(System.currentTimeMillis())

    @Synchronized fun start(context: Context, launch: Boolean) {
        if (BuildConfig.REPORT_KEY.isEmpty()) return
        val p = context.getSharedPreferences("daily_counts", Context.MODE_PRIVATE)
        appContext = context.applicationContext
        if (prefs !== p) {
            pending.values.forEach { it.cancel() }
            pending.clear()
            prefs = p
            deviceType = runCatching { context.installationDevice() }.getOrDefault(InstallationDevice.OTHER)
        }
        val previous = p.getInt("version", 0)
        val version = BuildConfig.VERSION_NAME.substringBefore('-')
        val upgraded = previous in 1 until BuildConfig.VERSION_CODE
        val today = day
        val daily = p.getLong("last", -1) != today
        val edit = p.edit().putInt("version", BuildConfig.VERSION_CODE)
        if (upgraded) {
            val key = "upgrade:$version"
            edit.putInt(key, (p.getInt(key, 0) + 1).coerceAtMost(10000)).remove(Group.UPGRADE.name)
        }
        if (daily) {
            // Mark collection, not delivery. The actual values remain pending until acknowledged.
            edit.putLong("last", today)
            val country = Locale.getDefault().country
            if (country in Locale.getISOCountries()) edit.putInt("region:$country", 1)
            val android = Build.VERSION.RELEASE.substringBefore('.').toIntOrNull()
            if (android != null && android in 6..20) edit.putInt("android:$android", 1)
            if (!upgraded) edit.putInt("version:$version", 1)
        }
        if (!p.getBoolean("deviceReported", false) && p.all.keys.none { it.startsWith("device:") }) {
            edit.putInt("device:" + deviceType.bucket, 1)
        }
        if (launch) edit.putInt(Metric.LAUNCH.code, (p.getInt(Metric.LAUNCH.code, 0) + 1).coerceAtMost(10000))
        edit.apply()
        queuedCounters(p.all).keys.map(::groupOf).distinct().forEach { schedule(p, it, daily) }
    }

    fun update(metric: Metric, version: String) {
        val key = "stage:" + metric.code.substringAfter(':') + "." + version
        if (dynamicCounter.matches(key)) increment(key)
    }

    fun hit(metric: Metric) = increment(metric.code, metric == Metric.CRASH)

    fun failure(at: FailureAt, error: Throwable? = null, reason: FailureKind? = null,
                media: Int = 0, http: Int = 0, point: String = "none", playback: String = "") {
        if (error is kotlinx.coroutines.CancellationException) return
        runCatching {
            val age = when (TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - startedAt)) {
                in 0..29 -> "boot"
                in 30..599 -> "active"
                else -> "long"
            }
            val thread = if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) "main" else "worker"
            val environment = ".e${Build.VERSION.SDK_INT.coerceIn(10, 99)}.${deviceType.bucket}.$thread.$age.$point"
            val key = Diagnostics.key(at, error, reason, media, http, environment + playback)
            if (Diagnostics.valid(key)) increment(key, at == FailureAt.CRASH)
        }
    }

    fun playback(operation: String, event: String) {
        val key = "playback:$operation.$event." + BuildConfig.VERSION_NAME.substringBefore('-')
        if (dynamicCounter.matches(key)) increment(key)
    }

    fun search(source: SourceSearchMode): SearchMeasurement {
        increment("source:" + source.name)
        return SearchMeasurement(source.name.replace("_", ""), SystemClock.elapsedRealtime())
    }

    fun finishSearch(measurement: SearchMeasurement?, failed: Boolean = false, empty: Boolean = false,
                     partial: Boolean = false, cancelled: Boolean = false) {
        if (measurement == null) return
        val outcome = when {
            cancelled -> "cancel"
            failed -> "error"
            partial -> "partial"
            empty -> "empty"
            else -> "ok"
        }
        increment("result:" + measurement.source + "." + outcome)
        if (failed) hit(Metric.SEARCH_ERROR)
        else if (!cancelled) increment("duration:" + measurement.source + "." +
            durationBand(SystemClock.elapsedRealtime() - measurement.start))
    }

    fun firstFrame(started: Long) {
        hit(Metric.FRAME)
        increment("frame_time:" + durationBand(SystemClock.elapsedRealtime() - started))
    }

    fun videoReady(started: Long) {
        if (started == 0L) return
        hit(Metric.PLAY)
        increment("load_time:" + durationBand(SystemClock.elapsedRealtime() - started))
    }

    @Synchronized private fun increment(key: String, sync: Boolean = false) {
        val p = prefs ?: return
        if (key.startsWith("diag:") && !p.contains(key) && p.all.keys.count { it.startsWith("diag:") } >= 64) {
            increment(Metric.OVERFLOW.code, sync)
            return
        }
        val edit = p.edit().putInt(key, (p.getInt(key, 0) + 1).coerceAtMost(10000))
        if (sync) edit.commit() else edit.apply()
        if (!sync) schedule(p, groupOf(key))
    }

    @Synchronized fun flush() {
        val p = prefs ?: return
        if (queuedCounters(p.all).keys.any { groupOf(it) == Group.ACTIONS }) schedule(p, Group.ACTIONS, true)
    }

    // One foreground job per group. WorkManager covers process death and offline launches.
    private fun schedule(p: SharedPreferences, group: Group, immediate: Boolean = false) {
        if (group in pending) {
            if (!immediate || group != Group.ACTIONS) return
            pending.remove(group)?.cancel()
        }
        pending[group] = worker.launch {
            val wait = (p.getLong(group.name, 0) - System.currentTimeMillis()).coerceIn(0L, 1_805_000L)
            if (BuildConfig.BUILD_TYPE == "release") appContext?.let { context ->
                MovieQVps.quietly("queue") {
                    val request = OneTimeWorkRequestBuilder<ReportWorker>()
                        .setInitialDelay(15, TimeUnit.MINUTES)
                        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                        .build()
                    WorkManager.getInstance(context).enqueueUniqueWork("movieq-report", ExistingWorkPolicy.KEEP, request)
                }
            }
            delay(maxOf(wait, if (group == Group.ACTIONS && (immediate || wait > 0)) 0L else group.delayMs))
            drain(p, group)
            synchronized(this@Metrics) {
                if (prefs !== p || pending[group] !== coroutineContext[Job]) return@launch
                pending.remove(group)
                if (queuedCounters(p.all).keys.any { groupOf(it) == group }) schedule(p, group)
            }
        }
    }

    internal suspend fun retry(context: Context): Boolean {
        val p = context.getSharedPreferences("daily_counts", Context.MODE_PRIVATE)
        for (group in Group.entries) drain(p, group)
        return queuedCounters(p.all).isEmpty()
    }

    private suspend fun drain(p: SharedPreferences, group: Group) = group.lock.withLock {
        val now = System.currentTimeMillis()
        if (p.getLong(group.name, 0) - now in 1..1_805_000L) return@withLock
        val batch = queuedCounters(p.all).filterKeys { groupOf(it) == group }.keys.shuffled()
            .sortedByDescending { it.startsWith("upgrade:") }.take(8)
        if (batch.isEmpty()) return@withLock
        var success = true
        for (key in batch) {
            val status = MovieQVps.quietly("metrics") { deliver(p, key) }
            if (status != 204 && status != 400) {
                success = false
                if (status == null || status == 401 || status == 429 || status >= 500) break
            }
        }
        val retryKey = "retry_" + group.name
        val edit = p.edit()
        val cooldown = if (success) {
            edit.remove(retryKey)
            if (group == Group.ERRORS) 60_000L else 0L
        } else {
            val retry = (p.getLong(retryKey, 30_000) * 2).coerceAtMost(1_800_000)
            edit.putLong(retryKey, retry)
            retry + kotlin.random.Random.nextLong(0, 5_000)
        }
        edit.putLong(group.name, if (cooldown == 0L) 0 else System.currentTimeMillis() + cooldown).apply()
    }

    // Persist the immutable portion before POST. New increments survive the acknowledgement.
    private fun deliver(p: SharedPreferences, key: String): Int {
        val marker = "delivery_$key"
        val limit = when {
            key == Metric.UPDATED.code || groupOf(key) in listOf(Group.DAILY, Group.DEVICE) ||
                key.startsWith("upgrade:") -> 1
            key.startsWith("diag:") || groupOf(key) == Group.UPGRADE -> 100
            else -> 1000
        }
        val count = minOf(p.getInt(key, 0), limit)
        if (count < 1) return 204
        val frozen = p.getString(marker, null)?.split('/')
        val id = frozen?.get(0) ?: UUID.randomUUID().toString().replace("-", "")
        val sent = frozen?.get(1)?.toInt() ?: count
        val now = System.currentTimeMillis()
        val expired = frozen != null && now - frozen[2].toLong() >= TimeUnit.DAYS.toMillis(7)
        if (frozen == null && !p.edit().putString(marker, "$id/$sent/$now").commit()) return 503
        val status = if (expired) 400 else post(counterRequest(key, sent, receipt = id))
        if (status != 204) MovieQVps.log("metrics", if (expired) "delivery expired" else "HTTP $status")
        if (status == 204 || status == 400) synchronized(this) {
            val remaining = p.getInt(key, 0) - sent
            val edit = p.edit().remove(marker)
            if (remaining > 0) edit.putInt(key, remaining) else edit.remove(key)
            if (status == 204 && key.startsWith("device:")) edit.putBoolean("deviceReported", true)
            edit.apply()
        }
        return status
    }
}
