package ru.movieq.tv.ui.settings

// Coordinates are relative to the complete row, including its padding and description.
internal fun settingsRevealTop(headingTop: Float?, rowHeight: Float, viewportHeight: Float): Float =
    headingTop?.coerceAtMost(0f)?.takeIf { rowHeight - it <= viewportHeight } ?: 0f

internal fun settingsScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
    // Reduce the preferred margin when the requested region needs more of the viewport.
    val edge = minOf(containerSize * 0.1f, ((containerSize - size) / 2f).coerceAtLeast(0f))
    return when {
        offset < edge -> offset - edge
        offset + size > containerSize - edge -> offset + size - containerSize + edge
        else -> 0f
    }
}
