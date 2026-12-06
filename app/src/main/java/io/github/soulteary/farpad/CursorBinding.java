package io.github.soulteary.farpad;

/** One cursor connection attempt and its bounded retries, scoped to one selected display. */
final class CursorBinding {
    enum Result { READY, TOKEN_UNAVAILABLE, DISPLAY_UNAVAILABLE, DENIED, REJECTED }

    private static final int[] DELAYS_MS = {150, 450, 1200};
    private int retries;
    private long retryAt = -1;
    private Result failure;

    // ViewRootImpl also throws BadTokenException for permission, duplicate and singleton errors.
    // Only retry its explicit invalid-token result. Unrecognized vendor errors remain terminal.
    static Result badToken(String message) {
        if (message != null && message.contains("permission denied")) return Result.DENIED;
        if (message != null && message.contains("token ") && message.contains("is not valid")) {
            return Result.TOKEN_UNAVAILABLE;
        }
        return Result.REJECTED;
    }

    boolean due(long now) { return failure == null || (retryAt >= 0 && now >= retryAt); }

    int failed(Result result, long now) {
        failure = result;
        retryAt = -1;
        if (result != Result.TOKEN_UNAVAILABLE || retries == DELAYS_MS.length) return 0;
        int delay = DELAYS_MS[retries++];
        retryAt = now + delay;
        return delay;
    }

    String message() {
        if (retryAt >= 0) return "正在等待系统连接外屏光标…";
        if (failure == Result.TOKEN_UNAVAILABLE) {
            return "系统尚未允许在此外屏显示光标。请保持外屏连接，在「无障碍设置」中关闭再启用本应用的输入服务。";
        }
        if (failure == Result.DENIED) return "系统限制了此外屏上的光标窗口，请检查无障碍权限或选择其他显示器。";
        if (failure == Result.DISPLAY_UNAVAILABLE) return "外屏暂不可用，请检查连接并重新选择显示器。";
        return "系统未能建立外屏光标窗口，请重新选择显示器，或在无障碍设置中重新启用控制。";
    }
}
