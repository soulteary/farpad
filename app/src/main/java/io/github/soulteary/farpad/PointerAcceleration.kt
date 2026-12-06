package io.github.soulteary.farpad

/** Transfer curve for a single contact. Distances are handset dp and times are event uptime. */
internal class PointerAcceleration {
    companion object {
        const val MIN_SPEED_PERCENT = 50
        const val MAX_SPEED_PERCENT = 200
        const val MIN_STRENGTH_PERCENT = 0
        const val MAX_STRENGTH_PERCENT = 200
        const val DEFAULT_PERCENT = 100
        const val STEP_PERCENT = 10

        private const val PRECISION_GAIN = 0.70f
        private const val PRECISION_SPEED = 75.0 // dp/s
        private const val FULL_SPEED = 550.0 // dp/s
        private const val PAUSE_MS = 140L
        private const val RAMP_MS = 350.0
    }

    private var lastSampleTime = 0L
    private var lastMotionTime = 0L
    private var lastDx = 0f
    private var lastDy = 0f
    private var speed = 0.0
    private var movingMs = 0.0
    private var speedScale = 1f
    private var strength = 1f

    fun setTuning(speedPercent: Int, strengthPercent: Int) {
        speedScale = speedPercent.coerceIn(MIN_SPEED_PERCENT, MAX_SPEED_PERCENT) / 100f
        strength = strengthPercent.coerceIn(MIN_STRENGTH_PERCENT, MAX_STRENGTH_PERCENT) / 100f
    }

    fun usesCurve(enabled: Boolean): Boolean = enabled && strength > 0f

    fun pointerGain(enabled: Boolean, dxDp: Float, dyDp: Float, timeMs: Long): Float {
        if (!usesCurve(enabled)) return speedScale
        // Strength scales the difference from linear tracking. Speed scales the whole output.
        return speedScale * (1f + strength * (gain(dxDp, dyDp, timeMs) - 1f))
    }

    fun reset(timeMs: Long) {
        lastSampleTime = timeMs
        lastMotionTime = timeMs
        lastDx = 0f
        lastDy = 0f
        speed = 0.0
        movingMs = 0.0
    }

    private fun gain(dxDp: Float, dyDp: Float, timeMs: Long): Float {
        if (!dxDp.isFinite() || !dyDp.isFinite() || timeMs < lastSampleTime) {
            reset(maxOf(timeMs, lastSampleTime))
            return PRECISION_GAIN
        }
        val distance = Math.hypot(dxDp.toDouble(), dyDp.toDouble())
        val dt = timeMs - lastSampleTime
        lastSampleTime = timeMs
        if (distance == 0.0) {
            // Stationary samples advance the sampling clock, but never charge the ramp.
            speed *= Math.exp(-dt / 20.0)
            if (speed <= PRECISION_SPEED) movingMs = 0.0
            return PRECISION_GAIN
        }

        val previousDistance = Math.hypot(lastDx.toDouble(), lastDy.toDouble())
        val dot = dxDp.toDouble() * lastDx + dyDp.toDouble() * lastDy
        val reversed = dot < -0.25 * distance * previousDistance
        if (dt == 0L || timeMs - lastMotionTime >= PAUSE_MS || reversed) {
            reset(timeMs)
            lastDx = dxDp
            lastDy = dyDp
            return PRECISION_GAIN
        }

        lastMotionTime = timeMs
        lastDx = dxDp
        lastDy = dyDp
        val sample = minOf(FULL_SPEED, 1000 * distance / dt)
        // Smooth in elapsed time so 60 Hz and 120 Hz feel alike. Settle faster when slowing down.
        val smoothingMs = if (sample < speed) 20.0 else 40.0
        speed += (sample - speed) * -Math.expm1(-dt / smoothingMs)
        movingMs = if (speed > PRECISION_SPEED) minOf(RAMP_MS, movingMs + dt) else 0.0
        val speedWeight = smoothStep((speed - PRECISION_SPEED) / (FULL_SPEED - PRECISION_SPEED))
        return (PRECISION_GAIN + speedWeight * (0.80 + 1.10 * smoothStep(movingMs / RAMP_MS))).toFloat()
    }

    private fun smoothStep(value: Double): Double {
        val t = value.coerceIn(0.0, 1.0)
        return t * t * (3 - 2 * t)
    }
}
