package ru.movieq.tv.ui.theme

import android.content.Context
import androidx.core.content.ContextCompat
import ru.movieq.tv.R

object AppColors {
    const val TEXT_PRIMARY: Int = -0x70504
    const val TEXT_SECONDARY: Int = -0x342a1f
    const val TEXT_MUTED: Int = -0x6b5c48
    const val SUCCESS: Int = -0x791054
    const val ERROR: Int = -0x35a5b
    const val CURSOR_FILL: Int = -0x26070504
    const val CURSOR_STROKE: Int = -0xc74208

    @JvmStatic
    fun black(context: Context): Int = ContextCompat.getColor(context, R.color.black)
}

