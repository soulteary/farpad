package io.github.soulteary.farpad;

import org.junit.Test;

/** Checks for the release decision and the integral of the inertia curve. */
public final class ScrollMomentumTest {
    private static final long LIFT = 320;
    private static final int SAMPLE_MS = 8;

    @Test public void checksReleaseDecayAndInterruption() {
        double normal = glide(1f, 1f, 100, 16);
        check(normal > 90 && normal < 120, "default travel at 1000 dp/s");
        close(glide(1f, -1f, 100, 16), -normal, "direction symmetry");
        close(glide(3f, 1f, 100, 16), normal * 3, "physical density conversion");
        close(glide(1f, 1f, 100, 8), normal, "frame-independent distance");
        close(glide(1f, 1f, 50, 16), normal / 2, "shorter glide");
        close(glide(1f, 1f, 200, 16), normal * 2, "longer glide");
        close(glide(1f, 1f, Integer.MAX_VALUE, 16), normal * 2, "strength cap");
        check(glide(1f, Float.MAX_VALUE / 16, 200, 16) < 530, "velocity and distance cap");
        longSwipe(normal);
        releaseConditions();
        interruption();
    }

    @Test public void unevenFramesFollowReferenceGlideUntilItStops() {
        ScrollMomentum momentum = swipe(2f, 1f);
        check(momentum.release(125, LIFT), "fast swipe should launch");
        // Per-frame pixel distances captured from v0.7.5 at 125% inertia.
        int[] elapsed = {8, 16, 32, 64, 128, 256, 400, 550};
        float[] expected = {15.542737f, 14.664236f, 26.888783f, 45.240944f,
                64.25206f, 65.66849f, 27.736498f, 9.957198f};
        for (int i = 0; i < elapsed.length; i++) {
            org.junit.Assert.assertEquals("frame at " + elapsed[i] + " ms", expected[i],
                    momentum.step(LIFT + elapsed[i]), 0.0001f);
        }
        check(!momentum.isRunning(), "glide ends at the last frame");
    }

    private static ScrollMomentum swipe(float density, float speedDpMs) {
        ScrollMomentum m = new ScrollMomentum();
        m.begin(density, 0);
        for (long t = SAMPLE_MS; t <= LIFT; t += SAMPLE_MS) {
            m.sample(speedDpMs * SAMPLE_MS * density, t);
        }
        return m;
    }

    private static double glide(float density, float speedDpMs, int strength, int frameMs) {
        ScrollMomentum m = swipe(density, speedDpMs);
        check(m.release(strength, LIFT), "fast swipe should launch");
        double total = 0;
        float previous = Float.POSITIVE_INFINITY;
        for (long t = LIFT + frameMs; m.isRunning(); t += frameMs) {
            check(t <= LIFT + 1000, "tail must end");
            float delta = m.step(t);
            check(delta * Math.signum(speedDpMs) >= 0, "tail cannot reverse");
            check(Float.isFinite(delta) && Math.abs(delta) <= previous, "tail must slow down");
            check(m.step(t) == 0, "repeated frame must not move twice");
            previous = Math.abs(delta);
            total += delta;
        }
        check(m.step(LIFT + 2000) == 0, "tail must stay stopped");
        return total;
    }

    private static void longSwipe(double shortTravel) {
        ScrollMomentum m = new ScrollMomentum();
        m.begin(1, 0);
        for (long t = 8; t <= 8000; t += 8) m.sample(8f, t);
        check(m.release(100, 8000), "a long swipe should still glide");
        double travel = 0;
        for (long frame = 8016; m.isRunning(); frame += 16) {
            check(frame < 9000, "a long drag cannot accumulate unbounded glide time");
            travel += m.step(frame);
        }
        close(travel, shortTravel, "8 seconds of steady travel must not charge a longer tail");
    }

    private static void releaseConditions() {
        check(!swipe(1, 1).release(0, LIFT), "0% disables inertia");
        check(!swipe(1, .06f).release(100, LIFT), "slow drag ends on lift");
        check(!swipe(1, 1).release(100, LIFT + 110), "holding still before final lift");
        ScrollMomentum slowed = swipe(1, 1);
        for (long t = LIFT + 8; t <= LIFT + 80; t += 8) slowed.sample(0, t);
        check(!slowed.release(100, LIFT + 80), "stationary samples discard old velocity");
        ScrollMomentum one = swipe(1, 1);
        one.sample(-8, LIFT + 8);
        check(!one.release(100, LIFT + 8), "one reversed sample must not revive previous velocity");
        ScrollMomentum reversed = swipe(1, 1);
        for (int i = 1; i <= 6; i++) reversed.sample(-8, LIFT + 8 * i);
        check(reversed.release(100, LIFT + 48) && reversed.step(LIFT + 64) < 0, "recent direction wins");
    }

    private static void interruption() {
        ScrollMomentum m = swipe(1, 1);
        check(m.release(100, LIFT), "swipe setup");
        m.stop();
        check(!m.isRunning() && m.step(LIFT + 16) == 0, "explicit cancel");
        m = swipe(1, 1);
        m.release(100, LIFT);
        m.begin(2, LIFT + 5);
        check(!m.isRunning() && !m.release(100, LIFT + 6), "new contact clears old velocity");
        m = swipe(1, 1);
        m.release(100, LIFT);
        check(m.step(LIFT + 250) == 0 && !m.isRunning(), "skip overdue frame after suspension");
        m = swipe(1, 1);
        m.sample(Float.NaN, LIFT + 8);
        check(!m.release(100, LIFT + 8), "invalid input must not launch");
    }

    private static void close(double actual, double expected, String message) {
        check(Math.abs(actual - expected) < .01, message + " (expected " + expected + ", got " + actual + ")");
    }

    private static void check(boolean passed, String message) {
        if (!passed) throw new AssertionError(message);
    }
}
