package io.github.soulteary.farpad;

/** Transfer curve for a single contact. Distances are handset dp and times are event uptime. */
final class PointerAcceleration {
    static final int MIN_SPEED_PERCENT = 50;
    static final int MAX_SPEED_PERCENT = 200;
    static final int MIN_STRENGTH_PERCENT = 0;
    static final int MAX_STRENGTH_PERCENT = 200;
    static final int DEFAULT_PERCENT = 100;
    static final int STEP_PERCENT = 10;

    private static final float PRECISION_GAIN = 0.70f;
    private static final double PRECISION_SPEED = 75;   // dp/s
    private static final double FULL_SPEED = 550;       // dp/s
    private static final long PAUSE_MS = 140;
    private static final double RAMP_MS = 350;

    private long lastSampleTime, lastMotionTime;
    private float lastDx, lastDy;
    private double speed, movingMs;
    private float speedScale = 1f, strength = 1f;

    void setTuning(int speedPercent, int strengthPercent) {
        speedScale = Math.max(MIN_SPEED_PERCENT, Math.min(MAX_SPEED_PERCENT, speedPercent)) / 100f;
        strength = Math.max(MIN_STRENGTH_PERCENT, Math.min(MAX_STRENGTH_PERCENT, strengthPercent)) / 100f;
    }

    boolean usesCurve(boolean enabled) {
        return enabled && strength > 0f;
    }

    float pointerGain(boolean enabled, float dxDp, float dyDp, long timeMs) {
        if (!usesCurve(enabled)) return speedScale;
        // Scale the difference from linear tracking. At 100% this keeps the
        // original curve, while speed changes the whole output independently.
        return speedScale * (1f + strength * (gain(dxDp, dyDp, timeMs) - 1f));
    }

    void reset(long timeMs) {
        lastSampleTime = lastMotionTime = timeMs;
        lastDx = lastDy = 0;
        speed = movingMs = 0;
    }

    private float gain(float dxDp, float dyDp, long timeMs) {
        if (!Float.isFinite(dxDp) || !Float.isFinite(dyDp) || timeMs < lastSampleTime) {
            reset(Math.max(timeMs, lastSampleTime));
            return PRECISION_GAIN;
        }
        double distance = Math.hypot(dxDp, dyDp);
        long dt = timeMs - lastSampleTime;
        lastSampleTime = timeMs;
        if (distance == 0) {
            // Stationary samples advance the sampling clock, but never charge the ramp.
            speed *= Math.exp(-dt / 20.0);
            if (speed <= PRECISION_SPEED) movingMs = 0;
            return PRECISION_GAIN;
        }

        double previousDistance = Math.hypot(lastDx, lastDy);
        double dot = (double) dxDp * lastDx + (double) dyDp * lastDy;
        boolean reversed = dot < -0.25 * distance * previousDistance;
        if (dt == 0 || timeMs - lastMotionTime >= PAUSE_MS || reversed) {
            reset(timeMs);
            lastDx = dxDp;
            lastDy = dyDp;
            return PRECISION_GAIN;
        }

        lastMotionTime = timeMs;
        lastDx = dxDp;
        lastDy = dyDp;
        double sample = Math.min(FULL_SPEED, 1000 * distance / dt);
        // Smooth in elapsed time so 60 Hz and 120 Hz feel alike. Settle faster
        // when the user slows down to land on a target.
        double smoothingMs = sample < speed ? 20 : 40;
        speed += (sample - speed) * -Math.expm1(-dt / smoothingMs);
        movingMs = speed > PRECISION_SPEED ? Math.min(RAMP_MS, movingMs + dt) : 0;
        double speedWeight = smoothStep((speed - PRECISION_SPEED) / (FULL_SPEED - PRECISION_SPEED));
        return (float) (PRECISION_GAIN + speedWeight * (0.80 + 1.10 * smoothStep(movingMs / RAMP_MS)));
    }

    private static double smoothStep(double t) {
        t = Math.max(0, Math.min(1, t));
        return t * t * (3 - 2 * t);
    }
}
