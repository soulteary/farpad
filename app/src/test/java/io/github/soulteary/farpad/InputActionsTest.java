package io.github.soulteary.farpad;

import org.junit.Test;

/** JVM regression checks for length-limited editors and taps arriving before a remote drag's UP. */
public final class InputActionsTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    @Test public void checksEditorLimitsAndDeferredTaps() {
        checkEditor();
        checkDragRelease();
    }

    private static void checkEditor() {
        TextReplacement.Writer noWrite = (text, pos) -> {
            throw new AssertionError("An oversized edit reached ACTION_SET_TEXT: " + text);
        };
        check(TextReplacement.apply("ABCDE", 1, 1, "X", 5, noWrite) == TextReplacement.TOO_LONG,
                "Inserting at capacity must preserve the existing suffix");
        check(TextReplacement.apply("ABCDE", 1, 2, "🙂", 5, noWrite) == TextReplacement.TOO_LONG,
                "A supplementary character occupies two UTF-16 units");
        check(TextReplacement.apply("", 0, 0, "A", 0, noWrite) == TextReplacement.TOO_LONG,
                "Zero capacity must be respected");
        check(TextReplacement.apply("ABCDE", 1, 3, "🙂", 5,
                (text, caret) -> text.equals("A🙂DE") && caret == 3) == TextReplacement.APPLIED,
                "Equal-length selection replacement should fit exactly");
        check(TextReplacement.apply("ABCDE", 1, 1, "X", -1,
                (text, caret) -> text.equals("AXBCDE") && caret == 2) == TextReplacement.APPLIED,
                "Unknown length limit must preserve normal editing");
        check(TextReplacement.apply("ABCDE", 1, 3, "", 5,
                (text, caret) -> text.equals("ADE") && caret == 1) == TextReplacement.APPLIED,
                "Deletion must preserve both sides and restore the insertion point");
        check(TextReplacement.apply("", 0, 0, "A", 2,
                (text, caret) -> false) == TextReplacement.UNAVAILABLE,
                "An action rejected by the editor must not clear the phone draft");
    }

    private static void checkDragRelease() {
        StringBuilder events = new StringBuilder();
        Runnable tap = () -> events.append(" tap");
        DragRelease drag = new DragRelease();
        check(!drag.queueTap(tap), "Tap during an active drag must be rejected");
        drag.end(false);
        check(drag.queueTap(tap), "First tap after handset lift must be accepted");
        check(!drag.queueTap(tap), "An already accepted tap must not be overwritten");
        check(events.length() == 0, "Tap must wait for remote UP");
        events.append("up");
        drag.complete(true);
        drag.complete(true);
        check(events.toString().equals("up tap"), "Send the accepted tap exactly once after UP");

        DragRelease cancelled = new DragRelease();
        cancelled.end(false);
        check(cancelled.queueTap(tap), "Pending tap for cancellation");
        cancelled.end(true);    // New scroll, resize, disconnect, or interrupted gesture.
        cancelled.end(false);
        check(!cancelled.queueTap(tap), "Cancellation cannot be undone by a late lift");
        cancelled.complete(true);
        DragRelease stale = new DragRelease();
        stale.end(false);
        check(stale.queueTap(tap), "Pending tap for rejected or stale completion");
        stale.complete(false);  // Failed UP or changed display/cursor owner.
        stale.complete(true);
        check(events.toString().equals("up tap"), "Cancelled and stale taps must never reach the target");
    }
}
