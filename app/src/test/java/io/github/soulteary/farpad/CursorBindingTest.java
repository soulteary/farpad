package io.github.soulteary.farpad;

import org.junit.Test;

public final class CursorBindingTest {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    @Test public void retriesTransientFailuresAndReportsPermanentFailures() {
        CursorBinding.Result token = CursorBinding.badToken(
                "Unable to add window -- token null is not valid; is your activity running?");
        check(token == CursorBinding.Result.TOKEN_UNAVAILABLE, "A missing overlay token may arrive later");
        check(CursorBinding.badToken("permission denied for window type 2032") == CursorBinding.Result.DENIED,
                "Permission failure must stay terminal");
        check(CursorBinding.badToken("window has already been added") == CursorBinding.Result.REJECTED,
                "Duplicate windows must not be retried");
        check(CursorBinding.badToken(null) == CursorBinding.Result.REJECTED, "Unknown failure");

        CursorBinding attempt = new CursorBinding();
        long time = 100;
        for (int i = 0; i < 3; i++) {
            check(attempt.due(time), "Time for the next attempt");
            int delay = attempt.failed(token, time);
            check(delay > 0 && !attempt.due(time) && !attempt.due(time + delay - 1),
                    "Repeated display events must respect the scheduled time");
            check(attempt.message().contains("正在等待"), "Show pending state");
            time += delay;
        }
        check(attempt.failed(token, time) == 0 && !attempt.due(time + 60000), "Bounded attempts");
        check(attempt.message().contains("无障碍设置"), "Explain how to obtain a fresh token");
        check(new CursorBinding().due(time), "A fresh display or service gets its own attempts");

        for (CursorBinding.Result failure : new CursorBinding.Result[]{CursorBinding.Result.DENIED,
                CursorBinding.Result.REJECTED, CursorBinding.Result.DISPLAY_UNAVAILABLE}) {
            CursorBinding blocked = new CursorBinding();
            check(blocked.failed(failure, time) == 0 && !blocked.due(time + 60000),
                    "Terminal failures must not schedule retries");
        }
    }
}
