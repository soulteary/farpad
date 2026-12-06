package io.github.soulteary.farpad

/** One cursor connection attempt and its bounded retries, scoped to one selected display. */
internal class CursorBinding {
    enum class Result { READY, TOKEN_UNAVAILABLE, DISPLAY_UNAVAILABLE, DENIED, REJECTED }

    private var retries = 0
    private var retryAt = -1L
    private var failure: Result? = null

    fun due(now: Long) = failure == null || (retryAt >= 0 && now >= retryAt)

    fun failed(result: Result, now: Long): Int {
        failure = result
        retryAt = -1
        if (result != Result.TOKEN_UNAVAILABLE || retries == delaysMs.size) return 0
        val delay = delaysMs[retries++]
        retryAt = now + delay
        return delay
    }

    fun message() = when {
        retryAt >= 0 -> "正在等待系统连接外屏光标…"
        failure == Result.TOKEN_UNAVAILABLE -> "系统尚未允许在此外屏显示光标。请保持外屏连接，在「无障碍设置」中关闭再启用本应用的输入服务。"
        failure == Result.DENIED -> "系统限制了此外屏上的光标窗口，请检查无障碍权限或选择其他显示器。"
        failure == Result.DISPLAY_UNAVAILABLE -> "外屏暂不可用，请检查连接并重新选择显示器。"
        else -> "系统未能建立外屏光标窗口，请重新选择显示器，或在无障碍设置中重新启用控制。"
    }

    companion object {
        private val delaysMs = intArrayOf(150, 450, 1200)

        // A BadTokenException can also describe permission, duplicate and singleton errors.
        @JvmStatic
        fun badToken(message: String?): Result = when {
            message == null -> Result.REJECTED
            "permission denied" in message -> Result.DENIED
            "token " in message && "is not valid" in message -> Result.TOKEN_UNAVAILABLE
            else -> Result.REJECTED
        }
    }
}
