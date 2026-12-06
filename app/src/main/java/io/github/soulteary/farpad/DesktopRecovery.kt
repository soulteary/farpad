package io.github.soulteary.farpad

/** Tracks a requested desktop, including one Android recreated on the controller's saved screen. */
internal class DesktopRecovery {
    private var requested: DisplaySelection.Screen? = null
    private val visible = mutableMapOf<Int, DisplaySelection.Screen>()
    private var savedTarget: DisplaySelection.Screen? = null
    private var canAdopt = true
    private var waiting = false
    private var lastHomeWindow = -1

    fun launched(screen: DisplaySelection.Screen) {
        canAdopt = false
        savedTarget = null
        requested = screen
        waiting = false
    }

    fun selectedForRestore(target: DisplaySelection.Screen?) {
        if (!canAdopt) return
        savedTarget = target
        adoptVisibleDesktop()
    }

    fun shown(screen: DisplaySelection.Screen) {
        visible[screen.id] = screen
        adoptVisibleDesktop()
    }

    private fun adoptVisibleDesktop() {
        // Either activity can resume first after process death or an in-place package upgrade.
        if (!canAdopt) return
        val target = savedTarget ?: return
        val desktop = visible[target.id] ?: return
        if (!target.name.isNullOrEmpty() && target.name == desktop.name && target.product == desktop.product) {
            launched(target)
        }
    }

    fun hidden(id: Int) {
        visible.remove(id)
    }

    fun closed(id: Int) {
        if (requested?.id == id) clear()
        hidden(id)
    }

    fun lost(id: Int): Boolean {
        val seen = requested?.id == id && visible.containsKey(id)
        if (seen) {
            waiting = true
            lastHomeWindow = -1
        }
        hidden(id)
        return seen
    }

    fun clear() {
        canAdopt = false
        savedTarget = null
        requested = null
        waiting = false
        lastHomeWindow = -1
    }

    fun waiting() = waiting

    fun stableHome(window: Int): Boolean {
        val stable = waiting && window >= 0 && lastHomeWindow == window
        lastHomeWindow = window
        return stable
    }

    fun finish(displayClear: Boolean): Boolean {
        val open = waiting && displayClear
        clear()
        return open
    }

    fun reconnects(screen: DisplaySelection.Screen?, ambiguous: Boolean): Boolean {
        val last = requested ?: return false
        return waiting && !ambiguous && screen != null && screen.id != last.id &&
            !last.name.isNullOrEmpty() && last.name == screen.name && last.product == screen.product
    }

    companion object {
        @JvmField val current = DesktopRecovery()
    }
}
