package ru.movieq.tv.ui.theme

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.widget.Button
import android.widget.EditText
import androidx.compose.ui.graphics.toArgb
import ru.movieq.tv.ui.common.UiUtils

object TvStyleHelper {
    internal fun panelBackground(context: Context): GradientDrawable =
        UiUtils.roundedDrawable(context, TvScreenColors.panel.toArgb(), TvLayout.panelRadius,
            TvScreenColors.divider.toArgb(), 1).apply {
            orientation = GradientDrawable.Orientation.TOP_BOTTOM
            colors = intArrayOf(TvScreenColors.panelTop.toArgb(), TvScreenColors.panel.toArgb())
        }

    @JvmStatic
    fun styleFocusableButton(button: Button) {
        styleSecondaryButton(button)
        button.minWidth = UiUtils.dp(button.context, 136)
    }

    @JvmStatic
    fun stylePrimaryButton(button: Button) {
        styleTvButton(button, primary = true)
    }

    @JvmStatic
    fun styleSecondaryButton(button: Button) {
        styleTvButton(button, primary = false)
    }

    private fun styleTvButton(button: Button, primary: Boolean) {
        val context = button.context
        val states = arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf(android.R.attr.state_focused), intArrayOf())
        val colors = listOf(
            tvButtonColors(focused = false, primary = primary, enabled = false),
            tvButtonColors(focused = true, primary = primary),
            tvButtonColors(focused = false, primary = primary)
        )
        button.backgroundTintList = null
        button.stateListAnimator = null
        button.background = StateListDrawable().apply {
            states.zip(colors).forEach { (state, palette) ->
                addState(state, UiUtils.roundedDrawable(context, palette.background.toArgb(),
                    TvLayout.controlRadius, palette.outline.toArgb(), 1))
            }
        }
        button.setTextColor(ColorStateList(states, colors.map { it.foreground.toArgb() }.toIntArray()))
        button.minHeight = UiUtils.dp(context, 48)
        button.minWidth = UiUtils.dp(context, 96)
        button.setPadding(UiUtils.dp(context, 16), 0, UiUtils.dp(context, 16), 0)
    }

    @JvmStatic
    fun styleTvEditText(editText: EditText) {
        val context = editText.context
        editText.setTextColor(AppColors.TEXT_PRIMARY)
        editText.setHintTextColor(AppColors.TEXT_MUTED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val cursor = GradientDrawable().apply {
                setColor(TvScreenColors.accent.toArgb())
                setSize(UiUtils.dp(context, 2), UiUtils.dp(context, 28))
            }
            val handle = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(TvScreenColors.accent.toArgb())
                setSize(UiUtils.dp(context, 22), UiUtils.dp(context, 22))
            }
            editText.setTextCursorDrawable(cursor)
            editText.setTextSelectHandle(handle)
            editText.setTextSelectHandleLeft(handle.constantState?.newDrawable()?.mutate() ?: handle)
            editText.setTextSelectHandleRight(handle.constantState?.newDrawable()?.mutate() ?: handle)
        }
        editText.textSize = 18f
        editText.setPadding(UiUtils.dp(context, 16), UiUtils.dp(context, 10), UiUtils.dp(context, 16), UiUtils.dp(context, 10))
        editText.setSelectAllOnFocus(false)
        editText.showSoftInputOnFocus = false
        editText.isFocusable = true
        editText.isFocusableInTouchMode = true
        editText.backgroundTintList = null
        editText.background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), UiUtils.roundedDrawable(
                context, TvScreenColors.field.toArgb(), TvLayout.controlRadius, TvScreenColors.focus.toArgb(), 2))
            addState(intArrayOf(), UiUtils.roundedDrawable(
                context, TvScreenColors.field.toArgb(), TvLayout.controlRadius, TvScreenColors.divider.toArgb(), 1))
        }
    }
}
