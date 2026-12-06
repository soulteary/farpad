package io.github.soulteary.farpad;

import org.junit.Test;

/** Pointer trajectories and tuning across input sampling rates. */
public final class PointerAccelerationTest {
    private static final int STEP_MS = 16;
    private static final float FAST_STEP = 12f; // 750 dp/s
    private static final float MAX_GAIN = 2.60f;
    private static final float EPS = 0.001f;

    @Test public void checksPointerTrajectoriesAndTuning() {
        speedAndRamp();
        samplingRate();
        releaseAndPause();
        stationaryEvents();
        reversal();
        invalidTime();
        linearTuning();
        independentTuning();
        tuningLimits();
    }

    private static void speedAndRamp() {
        PointerAcceleration fast = fresh();
        float first = sample(fast, FAST_STEP, 0, STEP_MS);
        float early = run(fast, FAST_STEP, STEP_MS, 7);
        float steady = run(fast, FAST_STEP, 8L * STEP_MS, 93);
        float late = run(fast, FAST_STEP, 101L * STEP_MS, 500);
        float slow = run(fresh(), 0.4f, 0, 101);
        check(early > first + EPS && early < steady - EPS,
                "fast travel should ramp up across several samples", early, steady);
        check(steady > slow * 1.10f, "slow motion should retain precision", steady, slow);
        close(late, steady, 0.02f, "sustained travel should reach a plateau");

        float veryFast = run(fresh(), 160f, 0, 400);
        float extreme = run(fresh(), 1600f, 0, 400);
        close(extreme, veryFast, 0.02f, "ten times the speed above saturation should remain bounded");

        PointerAcceleration uniform = fresh();
        float previous = 0;
        for (int section = 0; section < 4; section++) {
            float travel = 0;
            for (int i = 1; i <= 6; i++) {
                travel += 8 * sample(uniform, 8, 0, (section * 6 + i) * STEP_MS);
            }
            check(travel > previous, "equal sections should travel farther during ramp-up", travel, previous);
            previous = travel;
            System.out.printf(java.util.Locale.ROOT, "48 dp section %d: %.1f%n", section + 1, travel);
        }
    }

    private static void samplingRate() {
        double at60 = travel(60, 1f, 0f);
        double at120 = travel(120, 1f, 0f);
        close(travel(60, 0.6f, 0.8f), at60, 0.01, "diagonal and horizontal strokes at the same speed");
        close(at60, at120, 0.08, "same 450 dp stroke sampled at 60 and 120 Hz");
        // The default setting preserves the 0.4.0 curve, measured with these exact traces.
        close(at60, 1013.2, 0.0002, "default 60 Hz travel changed from 0.4.0");
        close(at120, 1007.2, 0.0002, "default 120 Hz travel changed from 0.4.0");
        System.out.printf(java.util.Locale.ROOT, "450 dp input: %.1f at 60 Hz, %.1f at 120 Hz%n",
                at60, at120);
    }

    private static double travel(int hz, float directionX, float directionY) {
        PointerAcceleration pad = fresh();
        long last = 0;
        double total = 0;
        for (int i = 1; i <= 600 * hz / 1000; i++) {
            long t = Math.round(1000.0 * i / hz);
            float distance = 0.75f * (t - last);
            total += distance * sample(pad, distance * directionX, distance * directionY, t);
            last = t;
        }
        return total;
    }

    private static void releaseAndPause() {
        PointerAcceleration pad = fresh();
        long last = 100L * STEP_MS;
        run(pad, FAST_STEP, 0, 100);
        pad.reset(last);
        float freshStart = sample(fresh(), FAST_STEP, 0, STEP_MS);
        close(sample(pad, FAST_STEP, 0, last + STEP_MS), freshStart, EPS,
                "lifting the finger must clear accumulated gain");

        pad = fresh();
        run(pad, FAST_STEP, 0, 100);
        float resumed = sample(pad, FAST_STEP, 0, last + 140);
        check(resumed <= freshStart + EPS, "140 ms without samples should end acceleration", resumed, freshStart);
    }

    private static void stationaryEvents() {
        PointerAcceleration continuous = fresh();
        PointerAcceleration paused = fresh();
        sample(continuous, 32, 0, 16);
        sample(paused, 32, 0, 16);
        for (long t = 32; t <= 64; t += 16) paused.pointerGain(true, 0, 0, t);
        float afterPause = sample(paused, 32, 0, 80);
        float withoutPause = sample(continuous, 32, 0, 32);
        check(afterPause <= withoutPause + EPS, "short idle interval must not boost a flick",
                afterPause, withoutPause);

        PointerAcceleration pad = fresh();
        long t = 100L * STEP_MS;
        run(pad, FAST_STEP, 0, 100);
        // A high-rate digitizer can keep sending MOVE events at unchanged coordinates.
        for (int i = 0; i < 30; i++) {
            t += STEP_MS;
            pad.pointerGain(true, 0, 0, t);
        }
        float resumed = sample(pad, FAST_STEP, 0, t + STEP_MS);
        float freshStart = sample(fresh(), FAST_STEP, 0, STEP_MS);
        check(resumed <= freshStart + EPS, "stationary samples must not sustain gain", resumed, freshStart);
    }

    private static void reversal() {
        PointerAcceleration pad = fresh();
        run(pad, FAST_STEP, 0, 100);
        float reversed = sample(pad, -FAST_STEP, 0, 101L * STEP_MS);
        float freshStart = sample(fresh(), -FAST_STEP, 0, STEP_MS);
        check(reversed <= freshStart + EPS, "a reversal must start a new stroke", reversed, freshStart);
    }

    private static void invalidTime() {
        PointerAcceleration pad = fresh();
        PointerAcceleration control = fresh();
        long last = 6L * STEP_MS;
        run(pad, FAST_STEP, 0, 6);
        run(control, FAST_STEP, 0, 6);
        float duplicate = sample(pad, FAST_STEP, 0, last);
        float older = sample(pad, FAST_STEP, 0, last - 2L * STEP_MS);
        check(duplicate <= 1 + EPS && older <= 1 + EPS,
                "duplicate and reversed timestamps must not amplify movement", duplicate, older);
        float next = sample(pad, FAST_STEP, 0, last + STEP_MS);
        float reference = sample(control, FAST_STEP, 0, last + STEP_MS);
        check(next <= reference + EPS, "a stale timestamp must not boost the next sample", next, reference);
    }

    private static void linearTuning() {
        for (int speed : new int[]{50, 130, 200}) {
            for (boolean enabled : new boolean[]{false, true}) {
                PointerAcceleration pad = fresh();
                pad.setTuning(speed, enabled ? 0 : 200);
                for (int step = 1; step <= 60; step++) {
                    float dx = step < 20 ? -0.4f : FAST_STEP;
                    float dy = step < 40 ? dx : -dx;
                    float gain = pad.pointerGain(enabled, dx, dy, (long)step * STEP_MS);
                    close(gain, speed / 100.0, EPS, "off and zero strength must stay linear");
                }
            }
        }
    }

    private static void independentTuning() {
        assertCurve(100, 100, 1, 1); // Explicit defaults and a fresh controller must agree.
        assertCurve(150, 100, 1.5, 1);
        assertCurve(100, 50, 1, 0.5);
        assertCurve(150, 50, 1.5, 0.5);
    }

    private static void tuningLimits() {
        assertCurve(50, 200, 0.5, 2);
        assertCurve(200, 200, 2, 2);
        assertCurve(Integer.MIN_VALUE, Integer.MAX_VALUE, 0.5, 2);
        assertCurve(Integer.MAX_VALUE, Integer.MIN_VALUE, 2, 0);
    }

    private static void assertCurve(int speed, int strength, double speedScale, double weight) {
        PointerAcceleration reference = fresh();
        PointerAcceleration positive = fresh();
        PointerAcceleration negative = fresh();
        positive.setTuning(speed, strength);
        negative.setTuning(speed, strength);
        float slow = 0, gain = 0;
        for (int step = 1; step <= 100; step++) {
            // Both tuning axes must work in the precision region, during ramp-up, and at saturation.
            float dx = step <= 20 ? 0.4f : FAST_STEP;
            float dy = dx / 2;
            long time = (long)step * STEP_MS;
            float base = sample(reference, dx, dy, time);
            double expected = speedScale * (1 + weight * (base - 1));
            gain = positive.pointerGain(true, dx, dy, time);
            float mirror = negative.pointerGain(true, -dx, -dy, time);
            close(gain, expected, EPS, "speed and strength must scale independently");
            check(gain > 0 && mirror > 0, "output must preserve direction", gain, mirror);
            close(mirror, gain, EPS, "opposite directions must have equal sensitivity");
            if (step == 20) slow = gain;
        }
        if (speed == 150 && strength == 50 || speed == 200 && strength == 200) {
            System.out.printf(java.util.Locale.ROOT,
                    "Speed %d%%, strength %d%%: slow %.3f, sustained fast %.3f%n", speed, strength, slow, gain);
        }
    }

    private static PointerAcceleration fresh() {
        PointerAcceleration pad = new PointerAcceleration();
        pad.reset(0);
        return pad;
    }

    private static float run(PointerAcceleration pad, float dx, long startTime, int steps) {
        float gain = 0;
        for (int i = 1; i <= steps; i++) {
            gain = sample(pad, dx, 0, startTime + (long)i * STEP_MS);
        }
        return gain;
    }

    private static float sample(PointerAcceleration pad, float dx, float dy, long time) {
        float gain = pad.pointerGain(true, dx, dy, time);
        check(gain > 0f && gain <= MAX_GAIN + EPS, "gain outside supported range", gain, time);
        return gain;
    }

    private static void close(double a, double b, double relativeTolerance, String message) {
        check(Math.abs(a - b) <= relativeTolerance * Math.max(1, Math.abs(b)), message, a, b);
    }

    private static void check(boolean ok, String message, double a, double b) {
        if (!ok) throw new AssertionError(message + " (" + a + ", " + b + ")");
    }
}
