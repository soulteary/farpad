package io.github.soulteary.farpad

/** Keeps the last target across connections. Display IDs only identify a live connection. */
internal class DisplaySelection(
    @JvmField var name: String?,
    @JvmField var product: String?,
    @JvmField var ambiguous: Boolean
) {
    class Screen(@JvmField val id: Int, @JvmField val name: String?, @JvmField val product: String?)

    @JvmField var confirmedId = NONE

    fun choose(screen: Screen) {
        name = screen.name
        product = screen.product
        ambiguous = false
        confirmedId = screen.id
    }

    fun resolve(screens: List<Screen>, allowFirstSingle: Boolean): Int {
        if (name == null && allowFirstSingle && screens.size == 1) {
            name = screens[0].name
            product = screens[0].product
        }
        var count = 0
        var match = NONE
        var confirmedPresent = false
        for (screen in screens) {
            if (name != screen.name || (product != null && product != screen.product)) continue
            count++
            match = screen.id
            if (screen.id == confirmedId) confirmedPresent = true
        }
        // Removing one of two identical targets cannot identify the survivor.
        if (count > 1) ambiguous = true
        if (confirmedPresent) return confirmedId
        confirmedId = NONE
        return if (count == 1 && !ambiguous && !name.isNullOrEmpty()) match else NONE
    }

    companion object {
        const val NONE = -1
    }
}
