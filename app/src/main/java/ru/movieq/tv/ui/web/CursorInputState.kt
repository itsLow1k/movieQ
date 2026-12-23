package ru.movieq.tv.ui.web

/** Keeps the OK gesture independent from the current arrow hold and navigation mode. */
internal class CursorInputState {
    private var confirmHeld = false
    private var confirmConsumed = false
    private var arrow: Int? = null
    private var arrowDownTime = 0L

    /** Suppress only a pending gesture originating in web content, never a panel button press. */
    fun confirmOutsideContent(released: Boolean): Boolean {
        val wasHeld = confirmHeld
        if (released) confirmUp()
        return wasHeld
    }

    fun confirmDown(longPress: Boolean): Boolean {
        confirmHeld = true
        resetMovement()
        if (!longPress || confirmConsumed) return false
        confirmConsumed = true
        return true
    }

    fun confirmUp(): Boolean {
        val consumed = confirmConsumed
        confirmHeld = false
        confirmConsumed = false
        resetMovement()
        return consumed
    }

    /** Repeats without a fresh press in cursor mode must not inherit a previous hold. */
    fun arrowDown(key: Int, downTime: Long, eventTime: Long, repeated: Boolean): Long? {
        if (confirmHeld) return null
        if (!repeated) {
            arrow = key
            arrowDownTime = downTime
        }
        if (arrow != key || arrowDownTime != downTime) return null
        return (eventTime - arrowDownTime).coerceAtLeast(0L)
    }

    fun arrowUp(key: Int) {
        if (arrow == key) resetMovement()
    }

    fun resetMovement() { arrow = null }

    fun reset() {
        confirmHeld = false
        confirmConsumed = false
        resetMovement()
    }
}
