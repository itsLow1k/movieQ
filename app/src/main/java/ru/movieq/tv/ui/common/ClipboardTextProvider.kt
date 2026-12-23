package ru.movieq.tv.ui.common

import android.content.ClipboardManager
import android.content.Context

class ClipboardTextProvider(private val context: Context) {
    fun getText(): String {
        val clipboardManager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (clipboardManager == null || !clipboardManager.hasPrimaryClip()) {
            return ""
        }

        val clipData = clipboardManager.primaryClip
        if (clipData == null || clipData.itemCount == 0) {
            return ""
        }

        return clipData.getItemAt(0).coerceToText(context).toString()
    }
}
