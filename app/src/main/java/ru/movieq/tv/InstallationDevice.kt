package ru.movieq.tv

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.tv.TvInputInfo
import android.media.tv.TvInputManager

internal enum class InstallationDevice(val bucket: String) {
    PHONE("phone"), TABLET("tablet"), TV("tv"), BOX("box"), TV_UNKNOWN("tvunknown"), OTHER("other")
}

internal fun installationDevice(
    tvMode: Boolean, touch: Boolean, widthDp: Int, hdmiInput: Boolean, hdmiOutput: Boolean
): InstallationDevice = when {
    hdmiInput -> InstallationDevice.TV
    hdmiOutput && (tvMode || !touch) -> InstallationDevice.BOX
    tvMode -> InstallationDevice.TV_UNKNOWN
    !touch || widthDp <= 0 -> InstallationDevice.OTHER
    widthDp >= 600 -> InstallationDevice.TABLET
    else -> InstallationDevice.PHONE
}

@Suppress("DEPRECATION")
internal fun Context.installationDevice(): InstallationDevice {
    val config = resources.configuration
    val mode = config.uiMode and Configuration.UI_MODE_TYPE_MASK
    if (mode == Configuration.UI_MODE_TYPE_WATCH || mode == Configuration.UI_MODE_TYPE_CAR)
        return InstallationDevice.OTHER
    val tv = mode == Configuration.UI_MODE_TYPE_TELEVISION ||
        packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
        packageManager.hasSystemFeature(PackageManager.FEATURE_TELEVISION)
    val touch = config.touchscreen == Configuration.TOUCHSCREEN_FINGER
    val input = (tv || !touch) && runCatching {
        getSystemService(TvInputManager::class.java)?.tvInputList?.any { it.type == TvInputInfo.TYPE_HDMI } == true
    }.getOrDefault(false)
    val output = !input && (tv || !touch) && runCatching {
        getSystemService(AudioManager::class.java)?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            ?.any { it.type == AudioDeviceInfo.TYPE_HDMI } == true
    }.getOrDefault(false)
    return installationDevice(tv, touch, config.smallestScreenWidthDp, input, output)
}
