package ru.movieq.tv.ui.settings

import ru.movieq.tv.FailureAt
import ru.movieq.tv.Metrics
import ru.movieq.tv.Metric
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.core.content.edit
import androidx.core.net.toUri
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import ru.movieq.tv.BuildConfig
import ru.movieq.tv.core.logging.AppErrorLogger
import ru.movieq.tv.data.update.MovieQRelease

internal class AppUpdateSettings(private val activity: Activity, private val scope: CoroutineScope) {
    private val preferences = activity.getSharedPreferences("movieq_update", Context.MODE_PRIVATE)
    private var dialog by mutableStateOf<ChoiceRequest?>(null)
    private var work: Job? = null

    @Composable
    fun Content() {
        dialog?.let { request -> SettingsChoiceDialog(request) { close() } }
    }

    fun close(): Boolean {
        if (dialog == null) return false
        dialog = null
        work?.cancel()
        work = null
        return true
    }

    fun dismiss(): Boolean {
        val request = dialog ?: return false
        close()
        request.onCancel()
        return true
    }

    fun checkOnLaunch(awaitReady: suspend () -> Unit) {
        if (activity.packageName != MovieQRelease.PACKAGE || work?.isActive == true || dialog != null) return
        work = scope.launch {
            try {
                val asset = MovieQRelease.check(preferences.getString(DECLINED_VERSION, null)) ?: return@launch
                awaitReady()
                if (!activity.isFinishing && !activity.isDestroyed) showUpdate(asset)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Metrics.failure(FailureAt.CHECK, error, point = "auto")
                AppErrorLogger.log("AppUpdateSettings", "Не удалось проверить обновления при запуске", error)
            }
        }
    }

    fun check() = runTask("Проверяем обновления…", "Не удалось проверить обновления", FailureAt.CHECK) {
        val asset = MovieQRelease.check()
        if (asset == null) showMessage("Обновлений нет", "На телевизоре установлена актуальная версия movieQ.")
        else showUpdate(asset)
    }

    internal fun showUpdate(asset: MovieQRelease.Asset, returning: Boolean = false) {
        val title = "Доступна версия ${asset.version}"
        val canDownload = activity.packageName == MovieQRelease.PACKAGE
        if (canDownload && !returning) Metrics.update(Metric.OFFER, asset.version)
        val message = if (canDownload) "Установлена версия ${BuildConfig.VERSION_NAME}."
            else "Обновление с GitHub доступно для обычной сборки movieQ."
        val choices = buildList {
            if (canDownload) add(Choice("Скачать", "download"))
            if (asset.fullNotes.isNotBlank()) add(Choice("Что изменилось", "notes"))
            if (canDownload) add(Choice("Пропустить эту версию", "skip"))
            else add(Choice("Закрыть", "close"))
        }
        val decline = {
            if (canDownload && MovieQRelease.isNewerThanDeclined(asset.version, preferences.getString(DECLINED_VERSION, null))) {
                preferences.edit { putString(DECLINED_VERSION, asset.version) }
            }
        }
        dialog = ChoiceRequest(
            title, message, if (returning) "notes" else choices.first().value, choices,
            showCancel = false, onCancel = decline
        ) { choice ->
            when (choice) {
                "notes" -> {
                    val back = { showUpdate(asset, returning = true) }
                    dialog = ChoiceRequest("Что изменилось", asset.fullNotes,
                        "back", listOf(Choice("Назад", "back")), showCancel = false,
                        scrollDescription = true, onCancel = back) { back() }
                }
                "skip" -> decline()
                "download" -> download(asset)
            }
        }
    }

    internal fun download(asset: MovieQRelease.Asset) {
        var progress by mutableStateOf<MovieQRelease.Progress>(MovieQRelease.Progress.Connecting)
        runTask("Обновление movieQ до ${asset.version}", "Не удалось скачать обновление", FailureAt.DOWNLOAD,
            content = { UpdateProgress(asset.size, progress) }) {
            Metrics.update(Metric.DOWNLOAD, asset.version)
            val apk = try {
                MovieQRelease.download(activity, asset) { progress = it }
            } catch (cancel: CancellationException) {
                Metrics.update(Metric.CANCEL, asset.version)
                throw cancel
            } catch (error: Exception) {
                Metrics.update(Metric.UPDATE_ERROR, asset.version)
                throw error
            }
            Metrics.update(Metric.DOWNLOADED, asset.version)
            showInstall(apk, asset.version)
        }
    }

    private fun showInstall(apk: File, version: String) {
        showAction("Версия $version готова к установке", "Для обновления потребуется подтверждение Android.", "Установить") {
            install(apk, version)
        }
    }

    private fun install(apk: File, version: String) {
        if (!apk.isFile) {
            showAction("APK недоступен", "Загрузите обновление ещё раз.", "Проверить обновления", ::check)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.packageManager.canRequestPackageInstalls()) {
            showAction("Разрешить установку",
                "Разрешите установку для movieQ. Если Android закроет приложение, откройте его и повторите проверку обновлений. Скачанный APK будет использован повторно.",
                "Открыть настройки Android") {
                showInstall(apk, version)
                launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${activity.packageName}".toUri()),
                    "На этом телевизоре не открываются настройки установки APK.")
            }
            return
        }
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.provider", apk)
        if (launch(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Не удалось открыть установщик Android.")) Metrics.update(Metric.INSTALL, version)
    }

    private fun launch(intent: Intent, message: String): Boolean {
        try {
            activity.startActivity(intent)
            return true
        } catch (error: RuntimeException) {
            Metrics.failure(FailureAt.INSTALL, error)
            AppErrorLogger.log("AppUpdateSettings", "Cannot start update action", error)
            showMessage("Установка недоступна", message)
            return false
        }
    }

    private fun runTask(
        title: String, errorTitle: String, at: FailureAt,
        content: @Composable () -> Unit = { UpdateConnection() },
        task: suspend () -> Unit
    ) {
        work?.cancel()
        dialog = ChoiceRequest(title, "", "cancel", listOf(Choice("Отмена", "cancel")),
            showCancel = false, content = content) {}
        work = scope.launch {
            try {
                task()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val point = when {
                    error is ru.movieq.tv.data.update.UpdateValidationException -> error.point
                    at == FailureAt.CHECK -> "manual"
                    else -> "fetch"
                }
                Metrics.failure(at, error, point = point)
                AppErrorLogger.log("AppUpdateSettings", errorTitle, error)
                val message = (error as? IllegalStateException)?.message
                    ?: "Проверьте подключение к GitHub и повторите попытку."
                showMessage(errorTitle, message)
            }
        }
    }

    private fun showMessage(title: String, description: String) {
        dialog = ChoiceRequest(title, description, "close", listOf(Choice("Закрыть", "close")),
            showCancel = false) {}
    }

    private fun showAction(title: String, description: String, button: String, action: () -> Unit) {
        dialog = ChoiceRequest(title, description, "action", listOf(Choice(button, "action"))) { action() }
    }

    private companion object {
        const val DECLINED_VERSION = "declined_version"
    }
}
