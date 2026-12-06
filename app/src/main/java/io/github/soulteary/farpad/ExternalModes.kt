package io.github.soulteary.farpad

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Display
import java.util.regex.Pattern
import kotlin.math.abs

/** Preferences are per display name. Mode IDs belong only to the current connection. */
internal object ExternalModes {
    private var selected: Session? = null
    private val windows = mutableListOf<Runnable>()

    @JvmStatic
    fun select(context: Context, display: Display?): Session? {
        val previous = selected
        if (display == null || !DeskService.eligible(display)) {
            previous?.let { removed(it.displayId) }
            return null
        }
        if (previous == null || !previous.matches(display)) {
            previous?.stop()
            val next = Session(context.applicationContext, display)
            selected = next
            next.start()
            updateWindows()
        } else {
            previous.resolve(display)
        }
        return selected
    }

    @JvmStatic
    fun removed(id: Int) {
        val session = selected ?: return
        if (session.displayId != id) return
        session.stop()
        selected = null
        updateWindows()
    }

    @JvmStatic
    fun preferredMode(display: Display?): Int {
        val session = selected ?: return 0
        return if (display != null && DeskService.eligible(display) && session.matches(display)) {
            session.requestedModeId()
        } else 0
    }

    @JvmStatic fun watch(window: Runnable) { windows.add(window) }
    @JvmStatic fun unwatch(window: Runnable) { windows.remove(window) }

    private fun updateWindows() {
        for (window in windows.toList()) window.run()
    }

    private class Choice(val width: Int, val height: Int, val hz: Float) {
        fun record() = when (this) {
            FLUID -> "fluid"
            SYSTEM -> "system"
            else -> "$width $height $hz"
        }

        fun manualId(supported: Array<Display.Mode>, current: Int, pickedId: Int): Int {
            var manual = 0
            var nearest = Float.POSITIVE_INFINITY
            for (mode in supported) {
                if (mode.physicalWidth != width || mode.physicalHeight != height) continue
                val difference = abs(mode.refreshRate - hz)
                if (difference == 0f && mode.modeId == pickedId) return pickedId
                if (difference <= 0.001f &&
                    (difference < nearest || (difference == nearest && mode.modeId == current))) {
                    nearest = difference
                    manual = mode.modeId
                }
            }
            return manual
        }

        companion object {
            val FLUID = Choice(0, 0, 0f)
            val SYSTEM = Choice(0, 0, 0f)
            private val whitespace = Pattern.compile("\\s+")

            fun read(line: String?): Choice {
                if (line == "system") return SYSTEM
                if (line == null || line == "fluid") return FLUID
                val parts = whitespace.split(line)
                if (parts.size != 3) return FLUID
                val width = parts[0].toIntOrNull() ?: return FLUID
                val height = parts[1].toIntOrNull() ?: return FLUID
                val hz = parts[2].toFloatOrNull() ?: return FLUID
                return if (width > 0 && height > 0 && hz.isFinite() && hz > 0f) {
                    Choice(width, height, hz)
                } else FLUID
            }

            fun fluidId(supported: Array<Display.Mode>, current: Int): Int {
                var fastest = 0f
                for (mode in supported) {
                    if (mode.refreshRate.isFinite()) fastest = maxOf(fastest, mode.refreshRate)
                }
                // Compare against the maximum so near-ties are independent of enumeration order.
                var largest = 0L
                var best = 0
                for (mode in supported) {
                    val rate = mode.refreshRate
                    if (!rate.isFinite() || rate <= 0f || fastest - rate > 0.01f) continue
                    val area = mode.physicalWidth.toLong() * mode.physicalHeight
                    if (area > largest || (area == largest && mode.modeId == current)) {
                        largest = area
                        best = mode.modeId
                    }
                }
                return best
            }
        }
    }

    class Session(app: Context, display: Display) : DisplayManager.DisplayListener {
        private val manager = app.getSystemService(DisplayManager::class.java)!!
        val displayId = display.displayId
        private val name = display.name
        private val file = DisplayModeFile(app, name)
        private var choice = Choice.read(file.read())
        private var desiredId = 0
        private var pickedId = 0
        private var fluid = false

        init { resolve(display) }

        fun start() { manager.registerDisplayListener(this, Handler(Looper.getMainLooper())) }
        fun stop() { manager.unregisterDisplayListener(this) }
        fun matches(display: Display) = displayId == display.displayId && name == display.name

        fun requestedModeId() = if (this === selected) desiredId else 0
        fun stillConnectedTo(id: Int) = this === selected && displayId == id
        fun isFluid() = fluid
        fun requestFluid() = change(Choice.FLUID, null)

        fun request(mode: Display.Mode?): Boolean {
            val next = mode?.let { Choice(it.physicalWidth, it.physicalHeight, it.refreshRate) }
                ?: Choice.SYSTEM
            return change(next, mode)
        }

        private fun change(next: Choice, fromDialog: Display.Mode?): Boolean {
            if (this !== selected) return false
            val display = manager.getDisplay(displayId) ?: return false
            if (!DeskService.eligible(display) || !matches(display)) return false
            if (fromDialog != null && display.supportedModes.none { mode ->
                    mode.modeId == fromDialog.modeId && mode.physicalWidth == next.width &&
                        mode.physicalHeight == next.height && mode.refreshRate.compareTo(next.hz) == 0
                }) return false
            val record = next.record()
            if (record != choice.record() && !file.write(record)) return false
            choice = next
            pickedId = fromDialog?.modeId ?: 0
            resolve(display)
            return true
        }

        fun resolve(display: Display) {
            var id = 0
            fluid = false
            if (choice !== Choice.SYSTEM) {
                val supported = display.supportedModes
                val current = display.mode.modeId
                if (choice !== Choice.FLUID) id = choice.manualId(supported, current, pickedId)
                if (id == 0) {
                    fluid = true
                    id = Choice.fluidId(supported, current)
                }
            }
            if (id != desiredId) {
                desiredId = id
                if (this === selected) updateWindows()
            }
        }

        override fun onDisplayRemoved(id: Int) {
            if (this === selected) removed(id)
        }

        override fun onDisplayChanged(id: Int) {
            if (this !== selected || id != displayId) return
            val display = manager.getDisplay(id)
            if (display != null && DeskService.eligible(display) && matches(display)) resolve(display)
            else removed(id)
        }

        override fun onDisplayAdded(id: Int) {}
    }
}
