package io.github.soulteary.farpad

/** Delivers one subsequent tap only after the external long press has released successfully. */
internal class DragRelease {
    @JvmField var ending = false
    @JvmField var cancelled = false
    private var pendingTap: Runnable? = null

    fun end(cancel: Boolean) {
        ending = true
        cancelled = cancelled || cancel
        if (cancelled) pendingTap = null
    }

    fun queueTap(tap: Runnable?): Boolean {
        if (!ending || cancelled || pendingTap != null) return false
        pendingTap = tap
        return true
    }

    fun complete(released: Boolean) {
        val tap = pendingTap
        pendingTap = null
        if (released && !cancelled) tap?.run()
    }
}
