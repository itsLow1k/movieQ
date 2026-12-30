package ru.movieq.tv.ui.torrserver

import ru.movieq.tv.FailureAt
import ru.movieq.tv.Metrics
import android.app.AlertDialog
import android.content.Intent
import android.graphics.drawable.InsetDrawable
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import ru.movieq.tv.config.TorrServerDefaults
import ru.movieq.tv.core.logging.AppErrorLogger
import ru.movieq.tv.data.torrserver.TorrServeApk
import ru.movieq.tv.ui.common.UiUtils
import ru.movieq.tv.ui.theme.TvStyleHelper

internal class TorrServeAppLauncher(
    private val activity: ComponentActivity,
    private val findApp: (String) -> Intent? = { name ->
        activity.packageManager.getLeanbackLaunchIntentForPackage(name)
            ?: activity.packageManager.getLaunchIntentForPackage(name)
    },
    private val launch: (Intent) -> Unit = activity::startActivity,
    private val downloadApk: suspend () -> File = { TorrServeApk.download(activity) },
    private val canInstall: () -> Boolean = {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || activity.packageManager.canRequestPackageInstalls()
    }
) {
    private var dialog: AlertDialog? = null
    private var downloadJob: Job? = null
    private var pendingPermissionApk: File? = null
    val waitingForPermission: Boolean get() = pendingPermissionApk != null

    fun restorePermissionRequest() {
        pendingPermissionApk = TorrServeApk.cachedFile(activity.cacheDir)
    }

    fun open(preferredPackage: String = TorrServerDefaults.EXTERNAL_PACKAGE): Boolean {
        if (TorrServerDefaults.playbackPackages(preferredPackage).any { findApp(it)?.let(::tryLaunch) == true }) return true
        showInstallOffer()
        return false
    }

    fun showInstallOffer() {
        if (dialog?.isShowing == true || downloadJob?.isActive == true) return
        show(AlertDialog.Builder(activity)
            .setTitle("Установить TorrServe")
            .setMessage("Скачайте последнюю стабильную версию TorrServe MatriX с GitHub. После загрузки Android предложит подтвердить установку.")
            .setNegativeButton("Назад", null)
            .setPositiveButton("Скачать и установить") { _, _ -> downloadAndInstall() })
    }

    fun onResume() {
        val apk = pendingPermissionApk ?: return
        pendingPermissionApk = null
        if (canInstall()) install(apk)
    }

    fun close() {
        dialog?.dismiss()
        downloadJob?.cancel()
    }

    private fun downloadAndInstall() {
        val progress = AlertDialog.Builder(activity)
            .setTitle("Скачиваем TorrServe…")
            .setMessage("Загрузка APK с GitHub")
            .setNegativeButton("Назад") { _, _ -> downloadJob?.cancel() }
            .setOnCancelListener { downloadJob?.cancel() }
        show(progress, AlertDialog.BUTTON_NEGATIVE)
        downloadJob = activity.lifecycleScope.launch {
            try {
                val apk = downloadApk()
                dialog?.dismiss()
                if (canInstall()) install(apk) else requestPermission(apk)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Metrics.failure(FailureAt.TORRAPP, error, point = "fetch")
                AppErrorLogger.log("TorrServeAppLauncher", "Cannot download TorrServe APK", error)
                val message = if (error is IllegalStateException) error.message else null
                showInstallError("Не удалось подготовить TorrServe", message ?: "Проверьте подключение к GitHub и повторите загрузку.")
            }
        }
    }

    private fun requestPermission(apk: File) {
        show(AlertDialog.Builder(activity)
            .setTitle("Разрешить установку")
            .setMessage("Разрешите movieQ устанавливать приложения в настройках Android. После возврата откроется окно установки TorrServe.")
            .setNegativeButton("Назад", null)
            .setPositiveButton("Открыть настройки") { _, _ ->
                pendingPermissionApk = apk
                val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, ("package:" + activity.packageName).toUri())
                if (!tryLaunch(intent)) {
                    pendingPermissionApk = null
                    showInstallError("Установка недоступна", "На этом телевизоре не открываются настройки установки APK.")
                }
            })
    }

    private fun install(apk: File) {
        if (!apk.isFile) {
            showInstallError("Файл установки недоступен", "Скачайте APK TorrServe ещё раз.")
            return
        }
        val uri = FileProvider.getUriForFile(activity, activity.packageName + ".provider", apk)
        if (!tryLaunch(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))) {
            showInstallError("Установка недоступна", "На этом телевизоре не удалось открыть установщик Android.")
        }
    }

    private fun showInstallError(title: String, message: String) {
        show(AlertDialog.Builder(activity)
            .setTitle(title)
            .setMessage(message)
            .setNegativeButton("Закрыть", null)
            .setNeutralButton("GitHub") { _, _ ->
                if (!tryLaunch(Intent(Intent.ACTION_VIEW, TorrServeApk.RELEASE_URL.toUri()))) {
                    show(AlertDialog.Builder(activity)
                        .setTitle("Скачать на другом устройстве")
                        .setMessage("Откройте страницу на телефоне или компьютере и перенесите APK на телевизор.\n\n" + TorrServeApk.RELEASE_URL)
                        .setPositiveButton("Понятно", null))
                }
            }
            .setPositiveButton("Повторить") { _, _ -> downloadAndInstall() })
    }

    private fun show(builder: AlertDialog.Builder, focusButton: Int = AlertDialog.BUTTON_POSITIVE) {
        dialog?.dismiss()
        dialog = builder.create().also { window ->
            window.setOnShowListener {
                val panel = TvStyleHelper.panelBackground(activity)
                window.window?.setBackgroundDrawable(InsetDrawable(panel, UiUtils.dp(activity, 12)))
                listOf(AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL, AlertDialog.BUTTON_POSITIVE)
                    .forEach { id ->
                        val button = window.getButton(id)
                        if (id == AlertDialog.BUTTON_POSITIVE) TvStyleHelper.stylePrimaryButton(button)
                        else TvStyleHelper.styleSecondaryButton(button)
                        button.isAllCaps = false
                    }
                window.getButton(focusButton).requestFocus()
            }
            window.show()
        }
    }

    private fun tryLaunch(intent: Intent): Boolean = try {
        launch(intent)
        true
    } catch (error: RuntimeException) {
        Metrics.failure(FailureAt.TORRAPP, error, point = "load")
        AppErrorLogger.log("TorrServeAppLauncher", "Cannot open TorrServe action", error)
        false
    }
}
