package ru.movieq.tv.ui.settings

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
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

    fun check() = runTask("Проверяем обновления…", "Не удалось проверить обновления") {
        val asset = MovieQRelease.check()
        when {
            asset == null -> showMessage("Обновлений нет", "На телевизоре установлена актуальная версия movieQ.")
            activity.packageName != MovieQRelease.PACKAGE -> showMessage(
                "Доступна версия ${asset.version}",
                "Обновление с GitHub доступно для обычной сборки movieQ."
            )
            else -> showAction("Доступна версия ${asset.version}",
                "Установлена версия ${BuildConfig.VERSION_NAME}. APK будет загружен с GitHub.",
                "Скачать") {
                runTask("Скачиваем movieQ…", "Не удалось скачать обновление") {
                    val apk = MovieQRelease.download(activity, asset)
                    showInstall(apk, asset.version)
                }
            }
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
        launch(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Не удалось открыть установщик Android.")
    }

    private fun launch(intent: Intent, message: String) {
        try {
            activity.startActivity(intent)
        } catch (error: RuntimeException) {
            AppErrorLogger.log("AppUpdateSettings", "Cannot start update action", error)
            showMessage("Установка недоступна", message)
        }
    }

    private fun runTask(title: String, errorTitle: String, task: suspend () -> Unit) {
        showMessage(title, "Подключение к GitHub", button = "Отмена")
        work = scope.launch {
            try {
                task()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                AppErrorLogger.log("AppUpdateSettings", errorTitle, error)
                val message = (error as? IllegalStateException)?.message
                    ?: "Проверьте подключение к GitHub и повторите попытку."
                showMessage(errorTitle, message)
            }
        }
    }

    private fun showMessage(title: String, description: String, button: String = "Закрыть") {
        dialog = ChoiceRequest(title, description, "close", listOf(Choice(button, "close")), showCancel = false) {}
    }

    private fun showAction(title: String, description: String, button: String, action: () -> Unit) {
        dialog = ChoiceRequest(title, description, "action", listOf(Choice(button, "action"))) { action() }
    }
}
