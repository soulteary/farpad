package io.github.soulteary.farpad

/** Estimates the lift velocity in dp/ms, then integrates a decaying velocity in finger pixels. */
internal class ScrollMomentum {
    companion object {
        const val MIN_PERCENT = 0
        const val MAX_PERCENT = 200
        const val DEFAULT_PERCENT = 100
        private const val FILTER_MS = 32.0
        private const val MIN_LIFT_SPEED = 0.14 // 140 dp/s
        private const val MAX_SPEED = 2.4 // 2400 dp/s
        private const val PAUSE_MS = 90L
        private const val MAX_FRAME_GAP_MS = 160L
    }

    private var tracking = false
    private var running = false
    private var density = 0f
    private var lastSampleMs = 0L
    private var lastMotionMs = 0L
    private var motionSamples = 0
    private var velocity = 0.0
    private var releaseMs = 0L
    private var lastFrameMs = 0L
    private var decayMs = 0.0
    private var emittedDp = 0.0

    fun begin(density: Float, timeMs: Long) {
        stop()
        this.density = density
        tracking = timeMs >= 0 && density > 0f && density.isFinite()
        lastSampleMs = timeMs
        lastMotionMs = timeMs
    }

    fun sample(signedFingerDy: Float, timeMs: Long) {
        if (!tracking || timeMs < lastSampleMs) return
        if (!signedFingerDy.isFinite()) {
            stop()
            return
        }
        val dt = timeMs - lastSampleMs
        if (dt == 0L) return
        lastSampleMs = timeMs
        if (dt >= PAUSE_MS) {
            velocity = 0.0
            motionSamples = 0
            return // A gap makes the terminal speed unknown.
        }
        val sample = (signedFingerDy.toDouble() / density / dt).coerceIn(-MAX_SPEED, MAX_SPEED)
        if (sample != 0.0) {
            if (timeMs - lastMotionMs >= PAUSE_MS || sample * velocity < 0) {
                velocity = 0.0
                motionSamples = 0
            }
            lastMotionMs = timeMs
            motionSamples = minOf(2, motionSamples + 1)
        }
        velocity += (sample - velocity) * -Math.expm1(-dt / FILTER_MS)
    }

    fun release(strength: Int, timeMs: Long): Boolean {
        if (!tracking) return false
        tracking = false
        if (strength <= 0 || motionSamples < 2 || timeMs < lastSampleMs ||
            timeMs - lastMotionMs >= PAUSE_MS) return false
        velocity *= Math.exp(-(timeMs - lastSampleMs) / FILTER_MS)
        if (Math.abs(velocity) < MIN_LIFT_SPEED) return false
        decayMs = 110.0 * minOf(MAX_PERCENT, strength) / DEFAULT_PERCENT
        releaseMs = timeMs
        lastFrameMs = timeMs
        emittedDp = 0.0
        running = true
        return true
    }

    fun step(uptimeMs: Long): Float {
        if (!running || uptimeMs <= lastFrameMs) return 0f
        if (uptimeMs - lastFrameMs > MAX_FRAME_GAP_MS) {
            stop() // Do not send overdue movement after the UI thread was suspended.
            return 0f
        }
        lastFrameMs = uptimeMs
        val elapsed = minOf((uptimeMs - releaseMs).toDouble(), 4 * decayMs)
        val totalDp = velocity * decayMs * -Math.expm1(-elapsed / decayMs)
        val deltaPx = (totalDp - emittedDp) * density
        emittedDp = totalDp
        if (elapsed >= 4 * decayMs) running = false
        return deltaPx.coerceIn(-Float.MAX_VALUE.toDouble(), Float.MAX_VALUE.toDouble()).toFloat()
    }

    fun isRunning(): Boolean = running

    fun stop() {
        tracking = false
        running = false
        velocity = 0.0
        motionSamples = 0
    }
}
