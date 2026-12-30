package ru.movieq.tv.ui.torrserver

import ru.movieq.tv.Metrics
import ru.movieq.tv.FailureAt
import ru.movieq.tv.FailureKind
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.widget.FrameLayout
import androidx.core.net.toUri
import android.widget.Toast
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.movieq.tv.R
import ru.movieq.tv.config.TorrServerDefaults
import ru.movieq.tv.data.SavedTorrent
import ru.movieq.tv.data.WatchStatus
import ru.movieq.tv.data.source.rutracker.TorrentMetainfo
import ru.movieq.tv.data.torrserver.TorrentOpenPreparation
import ru.movieq.tv.domain.torrserver.TorrServerUseCase
import ru.movieq.tv.core.logging.AppErrorLogger
import ru.movieq.tv.domain.model.TorrentItem
import ru.movieq.tv.ui.state.MovieQViewModel

class TorrServerController(
    private val activity: Activity,
    root: FrameLayout,
    private val scope: CoroutineScope,
    private val useCase: TorrServerUseCase,
    private val viewModel: MovieQViewModel,
    private val callback: Callback? = null,
    private val launchExternal: (Intent) -> Unit = activity::startActivity
) : TorrentLoadingOverlayView.Callback {
    interface Callback {
        fun onTorrServerActivityStarted()
        fun onTorrServerCancelled()
        fun onTorrServerAppUnavailable()
    }

    private val preparation = TorrentOpenPreparation(useCase) { item, error ->
        Metrics.failure(FailureAt.TORRENT, error, point = "fallback")
        AppErrorLogger.log("TorrServerController", "Torrent payload failed for ${item.source.label}, fallback to magnet", error)
    }
    private val loadingOverlay = TorrentLoadingOverlayView(activity, root, this)
    private var addInProgress = false
    private var requestId = 0
    private var timeoutJob: Job? = null
    private var openTorrentJob: Job? = null

    fun openTorrent(item: TorrentItem?, status: WatchStatus? = null) {
        if (addInProgress) {
            Toast.makeText(activity, R.string.toast_torrent_add_already_in_progress, Toast.LENGTH_SHORT).show()
            return
        }
        val torrent = item ?: return

        if (!useCase.canOpen(torrent)) {
            Toast.makeText(activity, R.string.toast_no_torrent_link, Toast.LENGTH_LONG).show()
            return
        }

        addInProgress = true
        viewModel.setTorrentAdding(true, torrent.title)
        val current = ++requestId
        loadingOverlay.show(torrent.title)
        scheduleTimeout(current)

        openTorrentJob?.cancel()
        openTorrentJob = scope.launch {
            var temporary: java.io.File? = null
            try {
                val settings = viewModel.settingsState.value.torrServer
                val packageName = TorrServerDefaults.playbackPackages(settings.externalPackage)
                    .firstOrNull(::isPlaybackPackageEnabled) ?: settings.externalPackage
                val (openRequest, saved) = preparation.prepare(
                    torrent, settings, viewModel.getSavedTorrent(torrent)
                ) { loadingOverlay.updateStage("Получаю magnet…") }
                currentCoroutineContext().ensureActive()
                if (!isActive(current)) return@launch
                loadingOverlay.updateStage(if (openRequest is SavedTorrent.Torrent) "Подготавливаю файл…" else "Подготавливаю magnet…")
                if (!isActive(current)) return@launch
                val intent = when (openRequest) {
                    is SavedTorrent.Torrent -> if (packageName == TorrServerDefaults.SILO_PACKAGE) {
                        magnetIntent(withContext(Dispatchers.Default) {
                            TorrentMetainfo.toMagnet(openRequest.payload.bytes, torrent.title)
                        })
                    } else {
                        withContext(Dispatchers.IO) {
                            val dir = java.io.File(activity.cacheDir, "torrents").apply { mkdirs() }
                            val cutoff = System.currentTimeMillis() - 86_400_000L
                            dir.listFiles()?.filter { it.name.startsWith("handoff-") && it.lastModified() < cutoff }
                                ?.forEach { it.delete() }
                            val file = java.io.File.createTempFile("handoff-", ".torrent", dir)
                            temporary = file
                            file.writeBytes(openRequest.payload.bytes)
                            createTorrentFileIntent(torrent, file)
                        }
                    }
                    is SavedTorrent.Magnet -> magnetIntent(openRequest.value)
                }
                currentCoroutineContext().ensureActive()
                if (!isActive(current)) return@launch
                loadingOverlay.updateStage("Открываю TorrServe…")
                hideLoading(invalidate = false, cancelOpenJob = false)
                if (openTorrServePlayDialog(torrent, intent, packageName)) {
                    temporary = null
                    try {
                        viewModel.savePreparedTorrent(torrent, saved, status)
                    } catch (error: Exception) {
                        if (error is CancellationException) throw error
                        Toast.makeText(activity, "Не удалось обновить историю", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (requestId != current) return@launch
                Metrics.failure(FailureAt.TORRENT, error, point = when (torrent.source) {
                    ru.movieq.tv.domain.model.TorrentSource.RU_TRACKER -> "tracker"
                    ru.movieq.tv.domain.model.TorrentSource.JACRED -> "jacred"
                    ru.movieq.tv.domain.model.TorrentSource.RUTOR -> "rutor"
                    ru.movieq.tv.domain.model.TorrentSource.HD_REZKA -> "rezka"
                })
                AppErrorLogger.log("TorrServerController", "Failed to open torrent from ${torrent.source.label}", error)
                hideLoading(invalidate = true, cancelOpenJob = false)
                callback?.onTorrServerCancelled()
                Toast.makeText(
                    activity,
                    activity.getString(R.string.toast_torrserver_error, error.message),
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                temporary?.delete()
                if (openTorrentJob == currentCoroutineContext()[Job]) openTorrentJob = null
            }
        }
    }

    fun isAddInProgress(): Boolean = addInProgress

    override fun onCancelRequested() = cancelOpenByUser()

    private fun scheduleTimeout(current: Int) {
        timeoutJob?.cancel()
        timeoutJob = scope.launch {
            delay(viewModel.settingsState.value.torrServer.addTimeoutMs)
            if (isActive(current)) {
                Metrics.failure(FailureAt.TORRENT, reason = FailureKind.TIMEOUT)
                hideLoading(invalidate = true)
                // Без этого коллбэка фокус в списке найденных торрентов не восстанавливался
                // после таймаута (только после явной отмены пользователем), из-за чего
                // казалось, что список "теряет фокус" и выбрать другой торрент нельзя.
                callback?.onTorrServerCancelled()
                Toast.makeText(activity, R.string.toast_torrent_add_timeout, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun isActive(current: Int): Boolean = addInProgress && requestId == current

    private fun cancelOpenByUser() {
        hideLoading(invalidate = true)
        callback?.onTorrServerCancelled()
        Toast.makeText(activity, R.string.toast_torrent_add_cancelled, Toast.LENGTH_SHORT).show()
    }

    private fun hideLoading(invalidate: Boolean, cancelOpenJob: Boolean = true) {
        timeoutJob?.cancel()
        timeoutJob = null
        if (cancelOpenJob) openTorrentJob?.cancel()
        if (cancelOpenJob) openTorrentJob = null
        addInProgress = false
        viewModel.setTorrentAdding(false)
        if (invalidate) requestId++
        loadingOverlay.hide()
    }

    private fun createTorrentFileIntent(torrent: TorrentItem, file: java.io.File): Intent {
        val torrentUri = FileProvider.getUriForFile(activity, activity.packageName + ".provider", file)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(torrentUri, TORRENT_MIME_TYPE)
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        intent.clipData = ClipData.newUri(activity.contentResolver, torrent.title.ifBlank { "torrent" }, torrentUri)
        return intent
    }

    private fun isPlaybackPackageEnabled(packageName: String): Boolean = try {
        activity.packageManager.getApplicationInfo(packageName, 0).enabled
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    private fun magnetIntent(magnet: String): Intent =
        Intent(Intent.ACTION_VIEW, magnet.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)

    private fun openTorrServePlayDialog(torrent: TorrentItem, intent: Intent, packageName: String): Boolean {
        intent
            .putExtra(Intent.EXTRA_TITLE, torrent.title)
            .putExtra("title", torrent.title)
            .putExtra("save", true)
            .putExtra("source", "movieQ")
            .setPackage(packageName)

        try {
            launchExternal(intent)
            callback?.onTorrServerActivityStarted()
            return true
        } catch (error: Exception) {
            AppErrorLogger.log("TorrServerController", "Explicit TorrServe intent failed, trying implicit intent", error)
            return openImplicitTorrServeIntent(intent)
        }
    }

    private fun openImplicitTorrServeIntent(explicitIntent: Intent): Boolean {
        val implicitIntent = Intent(explicitIntent).setPackage(null)
        try {
            launchExternal(implicitIntent)
            callback?.onTorrServerActivityStarted()
            return true
        } catch (_: ActivityNotFoundException) {
            if (callback != null) callback.onTorrServerAppUnavailable()
            else Toast.makeText(activity, "Не найдено приложение для открытия раздачи", Toast.LENGTH_LONG).show()
        } catch (error: Exception) {
            Metrics.failure(FailureAt.HANDOFF, error)
            AppErrorLogger.log("TorrServerController", "Implicit TorrServe intent failed", error)
            callback?.onTorrServerCancelled()
            Toast.makeText(activity, "Не удалось открыть раздачу в TorrServe", Toast.LENGTH_LONG).show()
        }
        return false
    }

    private companion object {
        const val TORRENT_MIME_TYPE = "application/x-bittorrent"
    }
}
