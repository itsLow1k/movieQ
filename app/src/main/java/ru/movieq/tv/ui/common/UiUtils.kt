package ru.movieq.tv.ui.common

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import androidx.compose.ui.input.key.Key
import kotlin.math.roundToInt

object UiUtils {
    @JvmStatic
    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).roundToInt()

    @JvmStatic
    fun roundedDrawable(context: Context, color: Int, radiusDp: Int): GradientDrawable =
        roundedDrawable(context, color, radiusDp, Color.TRANSPARENT, 0)

    @JvmStatic
    fun roundedDrawable(
        context: Context,
        color: Int,
        radiusDp: Int,
        strokeColor: Int,
        strokeWidthDp: Int
    ): GradientDrawable {
        val drawable = GradientDrawable()
        drawable.setColor(color)
        drawable.cornerRadius = dp(context, radiusDp).toFloat()
        if (strokeWidthDp > 0) {
            drawable.setStroke(dp(context, strokeWidthDp), strokeColor)
        }
        return drawable
    }

}

internal fun Key.isTvConfirmKey(): Boolean =
    this == Key.DirectionCenter || this == Key.Enter || this == Key.NumPadEnter
