package ru.movieq.tv.data.settings

data class CursorSettings(
    val step: Int = 12,
    val holdStep: Int = 96,
    val accelerationDelayMs: Int = 600,
    val accelerationEnabled: Boolean = true
) {
    fun normalized() = copy(
        step = step.coerceIn(4, 48),
        holdStep = holdStep.coerceIn(48, 144),
        accelerationDelayMs = accelerationDelayMs.coerceIn(200, 1500)
    )

    fun movementStep(heldMs: Long, repeated: Boolean): Float {
        val safe = normalized()
        if (!repeated || !safe.accelerationEnabled) return safe.step.toFloat()
        val progress = ((heldMs - safe.accelerationDelayMs).toFloat() / 600f).coerceIn(0f, 1f)
        return safe.step + (safe.holdStep - safe.step) * progress
    }
}
