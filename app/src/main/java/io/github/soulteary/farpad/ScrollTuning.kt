package io.github.soulteary.farpad

/** Converts signed finger travel into signed content travel, after touch slop. */
internal class ScrollTuning {
    companion object {
        const val MIN_PERCENT = 50
        const val MAX_PERCENT = 200
        const val DEFAULT_PERCENT = 100
    }

    private var scale = 1f

    fun set(speedPercent: Int, natural: Boolean) {
        val speed = speedPercent.coerceIn(MIN_PERCENT, MAX_PERCENT)
        scale = (if (natural) speed else -speed) / 100f
    }

    fun distance(fingerDy: Float): Float = fingerDy * scale
}
