package io.github.soulteary.farpad;

/** Delivers one subsequent tap only after the external long press has released successfully. */
final class DragRelease {
    boolean ending;
    boolean cancelled;
    private Runnable pendingTap;

    void end(boolean cancel) {
        ending = true;
        cancelled |= cancel;
        if (cancelled) pendingTap = null;
    }

    boolean queueTap(Runnable tap) {
        if (!ending || cancelled || pendingTap != null) return false;
        pendingTap = tap;
        return true;
    }

    void complete(boolean released) {
        Runnable tap = pendingTap;
        pendingTap = null;
        if (released && !cancelled && tap != null) tap.run();
    }
}
