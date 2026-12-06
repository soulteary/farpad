package io.github.soulteary.farpad;

/** Estimates the lift velocity in dp/ms, then integrates a decaying velocity in finger pixels. */
final class ScrollMomentum {
    static final int MIN_PERCENT = 0, MAX_PERCENT = 200, DEFAULT_PERCENT = 100;
    private static final double FILTER_MS = 32.0;
    private static final double MIN_LIFT_SPEED = 0.14; // 140 dp/s
    private static final double MAX_SPEED = 2.4;       // 2400 dp/s
    private static final long PAUSE_MS = 90;
    private static final long MAX_FRAME_GAP_MS = 160;

    private boolean tracking, running;
    private float density;
    private long lastSampleMs, lastMotionMs;
    private int motionSamples;
    private double velocity;
    private long releaseMs, lastFrameMs;
    private double decayMs, emittedDp;

    void begin(float density, long timeMs) {
        stop();
        this.density = density;
        tracking = timeMs >= 0 && density > 0f && Float.isFinite(density);
        lastSampleMs = lastMotionMs = timeMs;
    }

    void sample(float signedFingerDy, long timeMs) {
        if (!tracking || timeMs < lastSampleMs) return;
        if (!Float.isFinite(signedFingerDy)) {
            stop();
            return;
        }
        long dt = timeMs - lastSampleMs;
        if (dt == 0) return;
        lastSampleMs = timeMs;
        if (dt >= PAUSE_MS) {
            velocity = 0;
            motionSamples = 0;
            return; // The displacement spans a gap; its terminal speed is unknown.
        }
        double sample = (double) signedFingerDy / density / dt;
        sample = Math.max(-MAX_SPEED, Math.min(MAX_SPEED, sample));
        if (sample != 0) {
            if (timeMs - lastMotionMs >= PAUSE_MS || sample * velocity < 0) {
                velocity = 0;
                motionSamples = 0;
            }
            lastMotionMs = timeMs;
            motionSamples = Math.min(2, motionSamples + 1);
        }
        velocity += (sample - velocity) * -Math.expm1(-dt / FILTER_MS);
    }

    boolean release(int strength, long timeMs) {
        if (!tracking) return false;
        tracking = false;
        if (strength <= 0 || motionSamples < 2 || timeMs < lastSampleMs
                || timeMs - lastMotionMs >= PAUSE_MS) return false;
        velocity *= Math.exp(-(timeMs - lastSampleMs) / FILTER_MS);
        if (Math.abs(velocity) < MIN_LIFT_SPEED) return false;
        decayMs = 110.0 * Math.min(MAX_PERCENT, strength) / DEFAULT_PERCENT;
        releaseMs = lastFrameMs = timeMs;
        emittedDp = 0;
        running = true;
        return true;
    }

    float step(long uptimeMs) {
        if (!running || uptimeMs <= lastFrameMs) return 0f;
        if (uptimeMs - lastFrameMs > MAX_FRAME_GAP_MS) {
            stop(); // Do not send overdue movement after the UI thread was suspended.
            return 0f;
        }
        lastFrameMs = uptimeMs;
        double elapsed = Math.min(uptimeMs - releaseMs, 4 * decayMs);
        double totalDp = velocity * decayMs * -Math.expm1(-elapsed / decayMs);
        double deltaPx = (totalDp - emittedDp) * density;
        emittedDp = totalDp;
        if (elapsed >= 4 * decayMs) running = false;
        return (float) Math.max(-Float.MAX_VALUE, Math.min(Float.MAX_VALUE, deltaPx));
    }

    boolean isRunning() { return running; }

    void stop() {
        tracking = running = false;
        velocity = 0;
        motionSamples = 0;
    }
}
