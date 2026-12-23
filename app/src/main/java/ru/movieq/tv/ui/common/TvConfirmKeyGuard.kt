package ru.movieq.tv.ui.common

import android.view.KeyEvent
import ru.movieq.tv.core.logging.AppErrorLogger

/** The launcher can deliver the release of its OK press to the new activity. */
internal class TvConfirmKeyGuard {
    private val confirmKeysWithPendingDown = mutableSetOf<Int>()

    fun shouldConsume(event: KeyEvent): Boolean {
        if (!isConfirmKeyCode(event.keyCode)) return false
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                confirmKeysWithPendingDown.add(event.keyCode)
                false
            }
            KeyEvent.ACTION_UP -> {
                if (confirmKeysWithPendingDown.remove(event.keyCode)) {
                    false
                } else {
                    AppErrorLogger.log(
                        "MainActivity",
                        "Suppressed orphaned confirm key up (keyCode=${event.keyCode}) without matching key down"
                    )
                    true
                }
            }
            else -> false
        }
    }

    private fun isConfirmKeyCode(keyCode: Int): Boolean =
        keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
            keyCode == KeyEvent.KEYCODE_ENTER ||
            keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
}
