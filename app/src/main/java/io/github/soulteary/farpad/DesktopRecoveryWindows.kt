package io.github.soulteary.farpad

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import android.util.SparseArray
import android.util.SparseBooleanArray
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo

/** Checks the new display before a reconnect can bring an activity to the front. */
internal object DesktopRecoveryWindows {
    enum class State { CLEAR, OCCUPIED, UNKNOWN }

    private const val UNCONFIRMED = -1
    private const val BUSY = -2
    private val homes = mutableMapOf<String, MutableSet<String>>()
    private val homeWindows = SparseArray<String>()
    private val occupiedDisplays = SparseBooleanArray()
    private var queried = false

    @JvmStatic
    fun reset() {
        queried = false
        homes.clear()
        homeWindows.clear()
        occupiedDisplays.clear()
    }

    private fun readHomes(context: Context) {
        if (queried) return
        queried = true
        for (category in listOf(Intent.CATEGORY_SECONDARY_HOME, Intent.CATEGORY_HOME)) {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(category)
            for (item in context.packageManager.queryIntentActivities(intent, 0)) {
                val info = item.activityInfo
                val classes = homes.getOrPut(info.packageName) { mutableSetOf() }
                classes.add(info.name)
                info.targetActivity?.let(classes::add)
            }
        }
    }

    @JvmStatic
    fun observe(context: Context, event: AccessibilityEvent?) {
        if (!DesktopRecovery.current.waiting() || event == null) return
        val id = event.windowId
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                if (event.windowChanges and AccessibilityEvent.WINDOWS_CHANGE_REMOVED != 0) homeWindows.remove(id)
            }
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val pkg = event.packageName?.toString() ?: return
                val className = event.className?.toString() ?: return
                readHomes(context)
                if (homes[pkg]?.contains(className) == true) {
                    if (id >= 0) {
                        homeWindows.put(id, pkg)
                        Log.i("FarPad", "Reconnect observed HOME activity on window $id")
                    }
                    return
                }
                if (className.startsWith("android.widget.") || className.startsWith("android.view.")) {
                    if (pkg != homeWindows[id]) homeWindows.remove(id)
                    return
                }
                homeWindows.remove(id)
                if (Build.VERSION.SDK_INT >= 33 && event.displayId > Display.DEFAULT_DISPLAY) {
                    try {
                        context.packageManager.getActivityInfo(ComponentName(pkg, className), 0)
                        occupiedDisplays.put(event.displayId, true)
                        Log.i("FarPad", "Reconnect observed non-HOME activity on display ${event.displayId}")
                    } catch (ignored: PackageManager.NameNotFoundException) {
                        // An event can describe a view or system decoration instead of an activity.
                    } catch (ignored: SecurityException) {
                        // The package manager cannot verify this activity.
                    }
                }
            }
        }
    }

    @JvmStatic
    fun inspect(service: DeskService?, displayId: Int): State {
        val window = verifiedHome(service, displayId)
        val stable = DesktopRecovery.current.stableHome(window)
        return when {
            window == BUSY -> State.OCCUPIED
            stable -> State.CLEAR
            else -> State.UNKNOWN
        }
    }

    private fun verifiedHome(service: DeskService?, displayId: Int): Int {
        if (occupiedDisplays[displayId]) return BUSY
        if (service == null) return UNCONFIRMED
        val windows = try {
            service.windowsOnAllDisplays[displayId]
        } catch (e: SecurityException) {
            return UNCONFIRMED
        } catch (e: IllegalStateException) {
            return UNCONFIRMED
        }
        if (windows.isNullOrEmpty()) return UNCONFIRMED
        readHomes(service)
        var unknown = false
        var homeWindow = UNCONFIRMED
        for (window in windows) {
            when (window.type) {
                AccessibilityWindowInfo.TYPE_APPLICATION -> {
                    val pkg = window.root?.packageName?.toString()
                    if (pkg == null) {
                        unknown = true
                    } else if (pkg !in homes) {
                        return BUSY
                    } else if (pkg != homeWindows[window.id]) {
                        // A launcher package can also contain settings and other normal activities.
                        Log.i("FarPad", "Reconnect HOME package has unconfirmed activity on window ${window.id}")
                        unknown = true
                    } else {
                        homeWindow = window.id
                    }
                }
                AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY,
                AccessibilityWindowInfo.TYPE_MAGNIFICATION_OVERLAY -> Unit
                AccessibilityWindowInfo.TYPE_SYSTEM -> if (window.isFocused || window.isActive) return BUSY
                else -> return BUSY
            }
        }
        return if (unknown) UNCONFIRMED else homeWindow
    }
}
