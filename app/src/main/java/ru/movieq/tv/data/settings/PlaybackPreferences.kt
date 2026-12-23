package ru.movieq.tv.data.settings

import android.content.Context

internal class PlaybackPreferences(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("playback", Context.MODE_PRIVATE)

    var confirmExit: Boolean
        get() = preferences.getBoolean("confirm_exit", true)
        set(value) { preferences.edit().putBoolean("confirm_exit", value).apply() }

    var hdRezkaVolumePercent: Int
        get() = preferences.getInt("hdrezka_volume_percent", 100).coerceIn(0, 100)
        set(value) { preferences.edit().putInt("hdrezka_volume_percent", value.coerceIn(0, 100)).apply() }

    var showHdRezkaVolume: Boolean
        get() = preferences.getBoolean("show_hdrezka_volume", false)
        set(value) { preferences.edit().putBoolean("show_hdrezka_volume", value).apply() }
}
