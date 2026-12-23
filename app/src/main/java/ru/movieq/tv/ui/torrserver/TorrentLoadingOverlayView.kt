package ru.movieq.tv.ui.torrserver

import android.app.Activity
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import ru.movieq.tv.R
import ru.movieq.tv.ui.common.UiUtils
import ru.movieq.tv.ui.theme.AppColors
import ru.movieq.tv.ui.theme.TvLayout
import ru.movieq.tv.ui.theme.TvScreenColors
import ru.movieq.tv.ui.theme.TvStyleHelper

class TorrentLoadingOverlayView(
    private val activity: Activity,
    private val root: FrameLayout,
    private val callback: Callback
) {
    interface Callback { fun onCancelRequested() }
    private var overlay: FrameLayout? = null
    private var messageView: TextView? = null
    private var torrentTitle = ""

    fun updateStage(stage: String) { messageView?.text = activity.getString(R.string.torrent_loading_message, stage, torrentTitle) }
    fun isShowing(): Boolean = overlay != null
    fun show(title: String?) {
        if (overlay != null) return
        val o = FrameLayout(activity).also { overlay = it }
        o.isClickable = true; o.isFocusable = true; o.isFocusableInTouchMode = true; o.setBackgroundColor(TvScreenColors.scrim.toArgb())
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            val inset = UiUtils.dp(activity, TvLayout.panelPadding.value.toInt())
            setPadding(inset, inset, inset, inset)
            background = TvStyleHelper.panelBackground(activity)
        }
        val progress = ProgressBar(activity).apply {
            isIndeterminate = true
            indeterminateTintList = android.content.res.ColorStateList.valueOf(TvScreenColors.accent.toArgb())
        }
        torrentTitle = title.orEmpty()
        val message = TextView(activity).apply { text = activity.getString(R.string.torrent_loading_message, activity.getString(R.string.torrent_loading_stage), torrentTitle); setTextColor(AppColors.TEXT_PRIMARY); textSize = 18f; gravity = Gravity.CENTER; setSingleLine(false); setPadding(0, UiUtils.dp(activity, 18), 0, 0) }.also { messageView = it }
        val hint = TextView(activity).apply { text = "Назад — отменить открытие."; setTextColor(AppColors.TEXT_SECONDARY); textSize = 14f; gravity = Gravity.CENTER; setSingleLine(false); setPadding(0, UiUtils.dp(activity, 10), 0, UiUtils.dp(activity, 14)) }
        val cancelButton = Button(activity).apply { text = "Назад"; textSize = 16f; isAllCaps = false; isFocusable = true; TvStyleHelper.styleSecondaryButton(this); setOnClickListener { callback.onCancelRequested() } }
        card.addView(progress, LinearLayout.LayoutParams(UiUtils.dp(activity, 44), UiUtils.dp(activity, 44)))
        card.addView(message, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(hint, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        card.addView(cancelButton, LinearLayout.LayoutParams(UiUtils.dp(activity, 190), UiUtils.dp(activity, 48)))
        o.addView(card, FrameLayout.LayoutParams(minOf(activity.resources.displayMetrics.widthPixels - UiUtils.dp(activity, 64), UiUtils.dp(activity, 520)), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        root.addView(o, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        cancelButton.requestFocus()
    }
    fun hide() { overlay?.let { root.removeView(it); overlay = null }; messageView = null }
}
