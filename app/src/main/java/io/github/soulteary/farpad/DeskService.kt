package io.github.soulteary.farpad

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.GestureDescription.StrokeDescription
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.Region
import android.hardware.display.DisplayManager
import android.icu.text.BreakIterator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import java.util.Locale
import kotlin.math.abs

/** Only the phone controller in this process calls this service, on the main thread. */
class DeskService : AccessibilityService(), DisplayManager.DisplayListener {
    companion object {
        private val stateListeners = linkedSetOf<Runnable>()
        private val main = Handler(Looper.getMainLooper())
        private var instance: DeskService? = null

        @JvmStatic fun get(): DeskService? = instance

        @JvmStatic fun addStateListener(listener: Runnable) {
            stateListeners.add(listener)
        }

        @JvmStatic fun removeStateListener(listener: Runnable) {
            stateListeners.remove(listener)
            main.removeCallbacks(listener)
        }

        @JvmStatic fun eligible(display: Display?): Boolean =
            display != null && display.isValid && display.displayId != Display.DEFAULT_DISPLAY &&
                (display.flags and Display.FLAG_PRIVATE) == 0 &&
                (display.flags and Display.FLAG_PRESENTATION) != 0
    }

    private lateinit var displays: DisplayManager
    private var target: Display? = null
    private var windows: WindowManager? = null
    private var cursor: Cursor? = null
    private var drag: DragSession? = null
    private var scroll: ScrollSession? = null
    private var scrollActionTarget: AccessibilityNodeInfo? = null
    private val size = Point()
    private var rotation = 0
    private val applyMode = Runnable { updateCursorMode() }
    private var x = 0f
    private var y = 0f

    override fun onServiceConnected() {
        super.onServiceConnected()
        displays = getSystemService(DisplayManager::class.java)!!
        displays.registerDisplayListener(this, null)
        instance = this
        announce()
    }

    private fun announce() {
        // A refresh may bind a new window. Deliver after the current service callback returns.
        for (listener in stateListeners) main.post(listener)
    }

    private fun disconnect() {
        if (instance !== this) return
        unbindDisplay()
        displays.unregisterDisplayListener(this)
        instance = null
        announce()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        disconnect()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        disconnect()
        super.onDestroy()
    }

    override fun onInterrupt() {
        interruptScroll()
        endDrag(true)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        DesktopRecoveryWindows.observe(this, event)
    }

    override fun onDisplayAdded(id: Int) {}

    override fun onDisplayChanged(id: Int) {
        if (id != getTargetDisplayId()) return
        if (!eligible(displays.getDisplay(id))) {
            onDisplayRemoved(id)
            return
        }
        val display = target ?: return
        val next = Point()
        display.getRealSize(next)
        val nextRotation = display.rotation
        if (next != size || nextRotation != rotation) {
            interruptScroll()
            endDrag(true)
            x = clamp(x / maxOf(1, size.x - 1) * (next.x - 1), next.x)
            y = clamp(y / maxOf(1, size.y - 1) * (next.y - 1), next.y)
            size.set(next.x, next.y)
            rotation = nextRotation
            cursor?.invalidate()
        }
    }

    override fun onDisplayRemoved(id: Int) {
        if (id == getTargetDisplayId()) {
            unbindDisplay()
            announce()
        }
    }

    fun getTargetDisplayId(): Int = target?.displayId ?: Display.INVALID_DISPLAY

    @JvmName("bindDisplay")
    internal fun bindDisplay(displayId: Int): CursorBinding.Result {
        val display = displays.getDisplay(displayId)
        if (eligible(display) && getTargetDisplayId() == displayId) return CursorBinding.Result.READY
        unbindDisplay()
        if (display == null || !eligible(display)) return CursorBinding.Result.DISPLAY_UNAVAILABLE
        return try {
            // Each fresh accessibility context resolves the service token for this display.
            val context = if (Build.VERSION.SDK_INT < 32) createDisplayContext(display)
                else createWindowContext(display, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, null)
            val wm = context.getSystemService(WindowManager::class.java)!!
            val view = Cursor(context)
            val lp = LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCHABLE or
                    LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT
            )
            lp.setFitInsetsTypes(0)
            lp.gravity = Gravity.TOP or Gravity.LEFT
            lp.layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            lp.title = "FarPad cursor"
            lp.preferredDisplayModeId = ExternalModes.preferredMode(display)
            wm.addView(view, lp)
            windows = wm
            cursor = view
            target = display
            display.getRealSize(size)
            rotation = display.rotation
            ExternalModes.watch(applyMode)
            x = size.x / 2f
            y = size.y / 2f
            view.invalidate()
            CursorBinding.Result.READY
        } catch (e: WindowManager.BadTokenException) {
            CursorBinding.badToken(e.message)
        } catch (e: WindowManager.InvalidDisplayException) {
            CursorBinding.Result.DISPLAY_UNAVAILABLE
        } catch (e: SecurityException) {
            CursorBinding.Result.DENIED
        } catch (e: IllegalArgumentException) {
            CursorBinding.Result.REJECTED
        }
    }

    private fun updateCursorMode() {
        val view = cursor ?: return
        val lp = view.layoutParams as LayoutParams
        val preferred = ExternalModes.preferredMode(target)
        if (lp.preferredDisplayModeId == preferred) return
        interruptScroll()
        endDrag(true)
        lp.preferredDisplayModeId = preferred
        try {
            windows?.updateViewLayout(view, lp)
        } catch (e: WindowManager.InvalidDisplayException) {
            onCursorDisplayLost()
        } catch (e: IllegalArgumentException) {
            onCursorDisplayLost()
        }
    }

    private fun onCursorDisplayLost() {
        // The output disappeared during window relayout.
        unbindDisplay()
        announce()
    }

    fun unbindDisplay() {
        interruptScroll()
        scrollActionTarget = null
        ExternalModes.unwatch(applyMode)
        endDrag(true)
        cursor?.let {
            try {
                windows?.removeViewImmediate(it)
            } catch (ignored: IllegalArgumentException) {
                // Display was removed first.
            }
        }
        cursor = null
        windows = null
        target = null
    }

    fun move(dx: Float, dy: Float) {
        if (!eligible(target)) return
        interruptScroll()
        x = clamp(x + dx, size.x)
        y = clamp(y + dy, size.y)
        cursor?.postInvalidateOnAnimation()
    }

    private fun clamp(position: Float, length: Int): Float = maxOf(0f, minOf(length - 1f, position))

    fun click(): Boolean {
        interruptScroll()
        if (!eligible(target)) return false
        val window = windowAtCursor()
        val activeDrag = drag ?: return tap(window, x, y)
        val owner = cursor
        if (activeDrag.owner !== owner) return false
        val windowId = window?.id ?: -1
        val px = x
        val py = y
        return activeDrag.release.queueTap {
            if (cursor !== owner || !eligible(target)) return@queueTap
            val current = windowAt(targetWindows(), px.toInt(), py.toInt())
            if ((current?.id ?: -1) != windowId || !tap(current, px, py)) failed(owner)
        }
    }

    fun beginScroll(): Boolean {
        interruptScroll()
        if (!eligible(target) || drag?.release?.ending == false) return false
        // A second finger can arrive while the previous drag's UP is still in flight.
        if (drag != null) endDrag(true)
        val window = windowAtCursor()
        // The platform hit-tests DOWN. A standard list need not enumerate all its row
        // nodes before the first drag segment can reach the actual point under the cursor.
        val hit = hitAtCursor(window?.root, Rect(), 0, true)
        val node = hit?.takeIf { hasScrollActions(it) }
        if (node == null && hit != null && (hit.isClickable || hit.isLongClickable || hit.isEditable)) return false
        val session = ScrollSession(window, node ?: hit, node)
        if (!session.locate(window)) return false
        scroll = session
        return true
    }

    fun scrollBy(dy: Float) {
        val session = scroll ?: return
        if (session.ending || !dy.isFinite() || dy == 0f) return
        session.pending += dy
        session.advance()
    }

    fun hasPendingScrollMotion(): Boolean {
        val session = scroll ?: return false
        return abs(session.pending) >= 1 || (session.busy && !session.lifting && !session.confirming)
    }

    fun endScroll(cancelled: Boolean) {
        if (cancelled) {
            interruptScroll()
        } else {
            val session = scroll ?: return
            main.removeCallbacks(session.confirm)
            session.ending = true
            session.advance()
        }
    }

    fun interruptScroll() {
        val old = scroll ?: return
        scroll = null
        main.removeCallbacks(old.tick)
        main.removeCallbacks(old.confirm)
        if (old.stroke != null && !old.lifting && old.display.isValid && instance === this) old.lift()
    }

    /** Hold one remote touch through manual input and the controller's momentum frames. Each
     * segment continues the last accepted endpoint. Motion received in flight stays coalesced. */
    private inner class ScrollSession(
        window: AccessibilityWindowInfo?,
        var region: AccessibilityNodeInfo?,
        var scroller: AccessibilityNodeInfo?
    ) {
        val display = checkNotNull(target)
        val owner = checkNotNull(cursor)
        val windowId = window?.id ?: -1
        val bounds = Rect()
        val tick = Runnable { advance() }
        val confirm = Runnable { confirmPosition() }
        val slop = ViewConfiguration.get(owner.context).scaledTouchSlop + 1
        val edge = ViewConfiguration.get(owner.context).scaledEdgeSlop
        var granular = Build.VERSION.SDK_INT >= 35 && scroller?.isGranularScrollingSupported == true
        var refined = false
        var stroke: StrokeDescription? = null
        var pending = 0.0
        var anchorX = 0
        var fingerX = 0
        var fingerY = 0
        var pageDirection = 0
        var nextAction = 0L
        var ending = false
        var busy = false
        var lifting = false
        var anchored = false
        var actions = scroller != null && scroller == scrollActionTarget
        var needsConfirmation = false
        var confirming = false
        var settled = false
        var smoothingBacklog = false

        fun locate(window: AccessibilityWindowInfo?): Boolean {
            if ((window?.id ?: -1) != windowId) return false
            bounds.set(edge, edge, size.x - edge, size.y - edge)
            val area = Rect()
            if (window != null) {
                window.getBoundsInScreen(area)
                if (!bounds.intersect(area)) return false
            }
            val current = region
            if (current != null) {
                if (anchored && (!current.refresh() || !current.isVisibleToUser)) return false
                current.getBoundsInScreen(area)
                if (!area.contains(x.toInt(), y.toInt()) || !bounds.intersect(area)) return false
            } else if (!bounds.contains(x.toInt(), y.toInt())) {
                return false
            }
            if (bounds.width() < 2 || bounds.height() <= slop + 2) actions = true
            return !actions || scroller != null
        }

        fun refine(window: AccessibilityWindowInfo?): Boolean {
            if (refined || scroller == null) return true
            if (!locate(window)) return false
            // Re-anchoring and node actions must stay inside the nested control. Pay for
            // the detailed hit test only when a stroke changes its starting location.
            var node = hitAtCursor(scroller, Rect(), 0, false)
            var depth = 0
            while (node != null && !hasScrollActions(node)) {
                if (depth >= 64) return false
                node = node.parent
                depth++
            }
            if (node == null) return false
            region = node
            scroller = node
            granular = Build.VERSION.SDK_INT >= 35 && node.isGranularScrollingSupported
            refined = true
            return locate(window)
        }

        fun advance() {
            if (scroll !== this || busy || drag != null) return
            if (actions) {
                advanceAction()
                return
            }
            var pixels = pending.toInt()
            val available = if (pixels > 0) bounds.bottom - 1 - fingerY else fingerY - bounds.top
            val reanchor = stroke != null && abs(pending) > slop + 1 && abs(pixels.toDouble()) > available
            if (reanchor) {
                smoothingBacklog = true
                liftForEdge()
                return
            }
            if (stroke == null) {
                if (abs(pending) <= slop + 1) {
                    if (ending) scroll = null // A shorter first stroke could tap the control.
                    return
                }
                val window = windowAtCursor()
                if (!locate(window)) {
                    interruptScroll()
                    return
                }
                if (actions) {
                    advanceAction()
                    return
                }
                var startY = maxOf(bounds.top, minOf(bounds.bottom - 1, Math.round(y)))
                val room = if (pixels > 0) bounds.bottom - 1 - startY else startY - bounds.top
                if (region != null && (anchored || room <= slop + 1 || !bounds.contains(Math.round(x), Math.round(y)))) {
                    if (!refine(window)) {
                        interruptScroll()
                        return
                    }
                    if (actions) {
                        advanceAction()
                        return
                    }
                    startY = if (pixels > 0) bounds.top else bounds.bottom - 1
                } else if (room <= slop + 1) {
                    interruptScroll()
                    return
                }
                val startX = maxOf(bounds.left, minOf(bounds.right - 1, Math.round(x)))
                if (startX != Math.round(x) || startY != Math.round(y)) {
                    // A floating window can cover the distant anchor while leaving the
                    // cursor unobscured. Try points nearer the cursor within the same region.
                    val visible = targetWindows()
                    val nearY = maxOf(bounds.top, minOf(bounds.bottom - 1, Math.round(y)))
                    while (true) {
                        val under = windowAt(visible, startX, startY)
                        if (under != null && under.id == windowId) break
                        if (startY == nearY) {
                            interruptScroll()
                            return
                        }
                        startY = nearY + (startY - nearY) / 2
                    }
                    val travelRoom = if (pixels > 0) bounds.bottom - 1 - startY else startY - bounds.top
                    if (travelRoom <= slop + 1) {
                        interruptScroll()
                        return
                    }
                }
                fingerY = startY
                anchorX = startX
                fingerX = startX
            }
            if (smoothingBacklog) {
                // Coalesced input collected during the nested hit test must not turn into
                // a whole page of motion in a single frame.
                val limit = maxOf(2 * slop + 2, bounds.height() / 12)
                if (abs(pixels.toDouble()) <= limit) smoothingBacklog = false
                pixels = maxOf(-limit, minOf(limit, pixels))
            }
            val delta = maxOf(bounds.top - fingerY, minOf(bounds.bottom - 1 - fingerY, pixels))
            if (delta == 0) {
                if (stroke != null && (ending || abs(pending) > slop + 1)) {
                    lift()
                } else if (stroke != null && needsConfirmation) {
                    needsConfirmation = false
                    main.postDelayed(confirm, 48)
                }
                return
            }
            main.removeCallbacks(confirm)
            needsConfirmation = true
            settled = false
            val travel = path(fingerX.toFloat(), fingerY.toFloat(), fingerX.toFloat(), (fingerY + delta).toFloat())
            val part = stroke?.continueStroke(travel, 0, 16, true) ?: StrokeDescription(travel, 0, 16, true)
            stroke = part
            fingerY += delta
            pending -= delta
            anchored = true
            send(part)
        }

        fun alternateX(): Int {
            if (fingerX != anchorX) return anchorX
            return anchorX + if (anchorX + 1 < bounds.right) 1 else -1
        }

        private fun pathToX(endX: Int): Path = path(fingerX.toFloat(), fingerY.toFloat(), endX.toFloat(), fingerY.toFloat())

        fun confirmPosition() {
            val current = stroke ?: return
            if (scroll !== this || busy || ending) return
            // Android can extrapolate a MOVE on a frame between two real samples. Once
            // motion stops, send one same-Y sample so the view settles while fingers rest.
            val endX = alternateX()
            val part = current.continueStroke(pathToX(endX), 0, 1, true)
            stroke = part
            fingerX = endX
            settled = true
            confirming = true
            send(part)
        }

        fun liftForEdge() {
            if (settled) {
                lift()
                return
            }
            main.removeCallbacks(confirm)
            lifting = true
            val endX = alternateX()
            // The rounded 1px move lands about halfway through this stroke, after the
            // velocity tracker has gone idle. Queue a real UP immediately after that MOVE.
            val settle = checkNotNull(stroke).continueStroke(pathToX(endX), 0, 112, true)
            if (!dispatchGesture(onDisplay(display, settle), null, null)) {
                rejected()
                return
            }
            fingerX = endX
            val part = settle.continueStroke(pathToX(fingerX), 0, 1, false)
            stroke = part
            send(part)
        }

        fun lift() {
            main.removeCallbacks(confirm)
            // ScrollView reads velocity before adding UP. A slow horizontal pixel clears
            // its old vertical velocity, unless the idle sample already settled the view.
            lifting = true
            val endX = if (settled) fingerX else alternateX()
            val part = checkNotNull(stroke).continueStroke(pathToX(endX), 0, if (settled) 1 else 160, false)
            stroke = part
            send(part)
        }

        fun send(part: StrokeDescription) {
            busy = true
            val accepted = dispatchGesture(onDisplay(display, part), object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription) {
                    if (scroll !== this@ScrollSession || part !== stroke) return
                    busy = false
                    confirming = false
                    if (lifting) {
                        lifting = false
                        stroke = null
                    }
                    advance()
                }

                override fun onCancelled(g: GestureDescription) {
                    if (part === stroke) rejected()
                }
            }, null)
            if (!accepted) rejected()
        }

        fun rejected() {
            if (scroll !== this) return
            // A cancelled stroke may already have moved. Only a new gesture may try
            // the original node's accessibility action on displays that reject touch.
            scroll = null
            scrollActionTarget = scroller
            failed(owner)
        }

        fun advanceAction() {
            if (abs(pending) < 1) {
                if (ending) scroll = null
                return
            }
            val now = SystemClock.uptimeMillis()
            if (now < nextAction) {
                main.removeCallbacks(tick)
                main.postAtTime(tick, nextAction)
                return
            }
            val window = windowAtCursor()
            if (!refine(window) || !locate(window)) {
                interruptScroll()
                return
            }
            val direction = if (pending > 0) 1 else -1
            // Legacy actions move an entire page. Respond once at onset, then pace them
            // by viewport height rather than sending a page for each touch sample.
            val threshold = if (direction == pageDirection) bounds.height() else slop
            if (!granular && abs(pending) < threshold) {
                if (ending) scroll = null
                return
            }
            anchored = true
            val amount = if (granular) pending else Math.copySign(minOf(abs(pending), bounds.height().toDouble()), pending)
            if (!semanticScroll(scroller, amount.toFloat(), bounds.height())) {
                interruptScroll()
                return
            }
            nextAction = now + if (granular) 40 else 120
            pageDirection = direction
            pending -= amount
            if (ending) advance()
        }
    }

    private fun hitAtCursor(
        node: AccessibilityNodeInfo?, bounds: Rect, depth: Int, stopAtScroller: Boolean
    ): AccessibilityNodeInfo? {
        if (node == null || !node.isVisibleToUser || depth > 64) return null
        node.getBoundsInScreen(bounds)
        if (!bounds.contains(x.toInt(), y.toInt())) return null
        if (stopAtScroller && hasScrollActions(node)) return node
        for (i in node.childCount - 1 downTo 0) {
            val hit = hitAtCursor(node.getChild(i), bounds, depth + 1, stopAtScroller)
            if (hit != null) return hit
        }
        return node
    }

    private fun hasScrollActions(node: AccessibilityNodeInfo): Boolean =
        node.isScrollable || (node.actions and (AccessibilityNodeInfo.ACTION_SCROLL_FORWARD or
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) != 0 ||
            node.actionList.contains(AccessibilityAction.ACTION_SCROLL_DOWN) ||
            node.actionList.contains(AccessibilityAction.ACTION_SCROLL_UP)

    private fun semanticScroll(node: AccessibilityNodeInfo?, dy: Float, visibleHeight: Int): Boolean {
        if (node == null || visibleHeight < 1 || !node.isEnabled) return false
        var action = if (dy < 0) AccessibilityAction.ACTION_SCROLL_DOWN else AccessibilityAction.ACTION_SCROLL_UP
        if (!node.actionList.contains(action)) {
            action = if (dy < 0) AccessibilityAction.ACTION_SCROLL_FORWARD else AccessibilityAction.ACTION_SCROLL_BACKWARD
        }
        if (!node.actionList.contains(action)) return false
        val args = if (Build.VERSION.SDK_INT >= 35 && node.isGranularScrollingSupported) {
            Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_SCROLL_AMOUNT_FLOAT, abs(dy) / visibleHeight) }
        } else null
        return node.performAction(action.id, args)
    }

    fun beginDrag(): Boolean {
        if (!eligible(target) || drag != null) return false
        interruptScroll()
        val session = DragSession()
        drag = session
        return session.press()
    }

    fun dragBy(dx: Float, dy: Float) {
        val session = drag ?: return
        if (session.release.ending || session.owner !== cursor) return
        move(dx, dy)
        session.wantedX = x
        session.wantedY = y
        session.advance()
    }

    fun endDrag(cancelled: Boolean) {
        val session = drag ?: return
        session.release.end(cancelled)
        session.advance()
    }

    /** Each continuation starts where the previous accepted stroke ended. Only one is in flight.
     * Motion is coalesced to the latest cursor position while waiting for the gesture callback. */
    private inner class DragSession {
        val display = checkNotNull(target)
        val owner = checkNotNull(cursor)
        val wake = Runnable { advance() }
        lateinit var stroke: StrokeDescription
        var sentX = x
        var sentY = y
        var wantedX = x
        var wantedY = y
        val release = DragRelease()
        var busy = false
        var holdUntil = 0L

        fun press(): Boolean {
            stroke = StrokeDescription(path(sentX, sentY, sentX, sentY), 0, 1, true)
            return send(false)
        }

        fun advance() {
            if (drag !== this) return
            if (!display.isValid || instance !== this@DeskService) {
                finish(false)
                return
            }
            if (busy) return
            if (!release.cancelled && SystemClock.uptimeMillis() < holdUntil) {
                // The framework may report a stationary stroke complete as soon as DOWN is sent.
                // Give the external widget its own long-press interval before moving or lifting.
                main.removeCallbacks(wake)
                main.postAtTime(wake, holdUntil)
                return
            }
            val toX = if (release.cancelled) sentX else wantedX
            val toY = if (release.cancelled) sentY else wantedY
            val moved = sentX != toX || sentY != toY
            if (!moved && !release.ending) return
            stroke = stroke.continueStroke(path(sentX, sentY, toX, toY), 0, if (moved) 32 else 1, !release.ending)
            sentX = toX
            sentY = toY
            send(release.ending)
        }

        fun send(last: Boolean): Boolean {
            busy = true
            val accepted = dispatchGesture(onDisplay(display, stroke), object : GestureResultCallback() {
                override fun onCompleted(gesture: GestureDescription) {
                    if (drag !== this@DragSession) return
                    busy = false
                    if (last) {
                        finish(false)
                    } else {
                        if (holdUntil == 0L) {
                            holdUntil = SystemClock.uptimeMillis() + ViewConfiguration.getLongPressTimeout() + 60
                        }
                        advance()
                    }
                }

                override fun onCancelled(gesture: GestureDescription) {
                    finish(true)
                }
            }, null)
            if (!accepted) finish(true)
            return accepted
        }

        fun finish(rejected: Boolean) {
            if (drag !== this) return
            main.removeCallbacks(wake)
            drag = null
            if (rejected && !release.cancelled) failed(owner)
            release.complete(!rejected && display.isValid && owner === cursor && instance === this@DeskService)
            scroll?.advance()
        }
    }

    private fun path(x: Float, y: Float, endX: Float, endY: Float): Path = Path().apply {
        moveTo(x, y)
        if (x != endX || y != endY) lineTo(endX, endY)
    }

    private fun onDisplay(display: Display, stroke: StrokeDescription): GestureDescription =
        GestureDescription.Builder().setDisplayId(display.displayId).addStroke(stroke).build()

    private fun failed(owner: Cursor?) {
        if (cursor === owner) Toast.makeText(this, "外屏未完成手势，请重试", Toast.LENGTH_SHORT).show()
    }

    private fun tapGesture(px: Float, py: Float, tappedEditor: AccessibilityNodeInfo?): Boolean {
        val display = target ?: return false
        if (!eligible(display)) return false
        val description = onDisplay(display, StrokeDescription(path(px, py, px, py), 0, 60))
        val owner = cursor
        return dispatchGesture(description, object : GestureResultCallback() {
            override fun onCancelled(gesture: GestureDescription) {
                if (cursor !== owner) return
                // Some presentation displays reject touch after accepting the request.
                // Keep keyboard access to the original editor if it is still under the pointer.
                if (tappedEditor != null && x == px && y == py && tappedEditor.refresh()) {
                    val window = windowAtCursor()
                    val bounds = Rect()
                    tappedEditor.getBoundsInScreen(bounds)
                    if (window != null && window.id == tappedEditor.windowId &&
                        tappedEditor.isVisibleToUser && tappedEditor.isEnabled && bounds.contains(x.toInt(), y.toInt()) &&
                        (tappedEditor.isFocused || tappedEditor.performAction(AccessibilityNodeInfo.ACTION_FOCUS))) return
                }
                failed(owner)
            }
        }, null)
    }

    private fun targetWindows(): List<AccessibilityWindowInfo>? {
        val display = target ?: return null
        if (!eligible(display)) return null
        return windowsOnAllDisplays.get(display.displayId)
    }

    private fun windowAtCursor(): AccessibilityWindowInfo? = windowAt(targetWindows(), x.toInt(), y.toInt())

    private fun windowAt(windows: List<AccessibilityWindowInfo>?, px: Int, py: Int): AccessibilityWindowInfo? {
        if (windows == null) return null
        val area = Region()
        for (window in windows) {
            if (window.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
            window.getRegionInScreen(area)
            if (area.contains(px, py)) return window
        }
        return null
    }

    // Prefer native actions on conventional controls. Some external displays reject touch gestures.
    private fun tap(window: AccessibilityWindowInfo?, px: Float, py: Float): Boolean {
        val root = window?.root
        return (root != null && clickAtPoint(root, px, py, Rect(), 0)) || tapGesture(px, py, null)
    }

    private fun clickAtPoint(node: AccessibilityNodeInfo, px: Float, py: Float, bounds: Rect, depth: Int): Boolean {
        if (!node.isVisibleToUser || depth > 64) return false
        node.getBoundsInScreen(bounds)
        if (!bounds.contains(px.toInt(), py.toInt())) return false
        for (i in node.childCount - 1 downTo 0) {
            val child = node.getChild(i)
            if (child != null && clickAtPoint(child, px, py, bounds, depth + 1)) return true
        }
        // ACTION_CLICK focuses an EditText but carries no character position. Let the
        // editor hit-test the actual tap so wrapped lines and bidi text use its layout.
        if (node.isEditable && node.isEnabled && tapGesture(px, py, node)) return true
        val action = AccessibilityNodeInfo.ACTION_CLICK
        return node.isEnabled && (node.actions and action) != 0 && node.performAction(action)
    }

    private fun editor(): AccessibilityNodeInfo? {
        val list = targetWindows() ?: return null
        for (window in list) {
            if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) {
                if (window.type == AccessibilityWindowInfo.TYPE_SYSTEM && (window.isActive || window.isFocused)) return null
                continue
            }
            val root = window.root ?: return null
            val node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            // Take only the top application. A covered editor could still report local focus.
            // findFocus may return a cached node after the editor changes its selection.
            return node?.takeIf {
                it.windowId == window.id && it.refresh() && it.isFocused && it.isEditable &&
                    it.isVisibleToUser && it.isEnabled && !it.isPassword
            }
        }
        return null
    }

    @JvmName("insertText")
    internal fun insertText(text: String?): TextReplacement = replace(editor(), text, false)

    fun backspace(): Boolean = replace(editor(), "", true) == TextReplacement.APPLIED

    fun enter(): Boolean {
        val node = editor() ?: return false
        val enter = AccessibilityAction.ACTION_IME_ENTER
        if (node.actionList.contains(enter) && node.performAction(enter.id)) return true
        return node.isMultiLine && replace(node, "\n", false) == TextReplacement.APPLIED
    }

    private fun replace(node: AccessibilityNodeInfo?, input: String?, delete: Boolean): TextReplacement {
        if (node == null || input == null || !node.actionList.contains(AccessibilityAction.ACTION_SET_TEXT)) {
            return TextReplacement.UNAVAILABLE
        }
        val value = if (node.isShowingHintText) null else node.text
        val before = value?.toString().orEmpty()
        var start = minOf(node.textSelectionStart, node.textSelectionEnd)
        var end = maxOf(node.textSelectionStart, node.textSelectionEnd)
        if (before.isEmpty()) {
            start = 0
            end = 0
        }
        if (start < 0 || end > before.length) return TextReplacement.UNAVAILABLE
        if (delete && start == end) {
            if (start == 0) return TextReplacement.APPLIED
            // Accessibility offsets are UTF-16. Delete a user-perceived character,
            // including joined emoji, combining marks and regional-indicator pairs.
            val chars = BreakIterator.getCharacterInstance(Locale.ROOT)
            chars.setText(before)
            if (!chars.isBoundary(end)) end = chars.following(end)
            start = chars.preceding(end)
        }
        return TextReplacement.apply(before, start, end, input, node.maxTextLength) { after, caret ->
            setText(node, after, caret)
        }
    }

    private fun setText(node: AccessibilityNodeInfo, after: String, caret: Int): Boolean {
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, after) }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false
        val selection = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, caret)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, caret)
        }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selection)
        return true
    }

    private inner class Cursor(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val shape = Path()
        private val origin = IntArray(2)

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            shape.moveTo(0f, 0f)
            shape.lineTo(2f, 23f)
            shape.lineTo(8f, 17f)
            shape.lineTo(12f, 25f)
            shape.lineTo(16f, 23f)
            shape.lineTo(12f, 15f)
            shape.lineTo(21f, 14f)
            shape.close()
            paint.strokeJoin = Paint.Join.ROUND
        }

        override fun onDraw(canvas: Canvas) {
            getLocationOnScreen(origin)
            canvas.save()
            canvas.translate(this@DeskService.x - origin[0], this@DeskService.y - origin[1])
            val density = resources.displayMetrics.density
            canvas.scale(density, density)
            paint.style = Paint.Style.FILL
            paint.color = Color.WHITE
            canvas.drawPath(shape, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.6f
            paint.color = Color.BLACK
            canvas.drawPath(shape, paint)
            canvas.restore()
        }
    }
}
