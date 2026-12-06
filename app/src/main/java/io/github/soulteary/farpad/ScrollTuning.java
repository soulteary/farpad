package io.github.soulteary.farpad;

/** Converts signed finger travel into signed content travel, after touch slop. */
final class ScrollTuning {
    static final int MIN_PERCENT = 50, MAX_PERCENT = 200, DEFAULT_PERCENT = 100;
    private float scale = 1f;

    void set(int speedPercent, boolean natural) {
        int speed = Math.max(MIN_PERCENT, Math.min(MAX_PERCENT, speedPercent));
        scale = (natural ? speed : -speed) / 100f;
    }

    float distance(float fingerDy) {
        return fingerDy * scale;
    }
}
