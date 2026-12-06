package io.github.soulteary.farpad;

import org.junit.Test;

/** JVM regression checks for converting finger travel into signed scrolling distance. */
public final class ScrollTuningTest {
    @Test public void appliesSpeedAndDirectionWithinLimits() {
        ScrollTuning tuning = new ScrollTuning();
        checkTravel(tuning, 40f);  // The initial setting follows the fingers at 100%.
        tuning.set(130, true);
        checkTravel(tuning, 52f);
        tuning.set(130, false);
        checkTravel(tuning, -52f);
        tuning.set(Integer.MIN_VALUE, true);
        checkTravel(tuning, 20f);
        tuning.set(Integer.MAX_VALUE, false);
        checkTravel(tuning, -80f);
    }

    private static void checkTravel(ScrollTuning tuning, float expected) {
        if (tuning.distance(40f) != expected || tuning.distance(-40f) != -expected
                || tuning.distance(0f) != 0f) {
            throw new AssertionError("Unexpected scroll mapping for 40 px (expected " + expected + ")");
        }
    }
}
