package io.github.soulteary.farpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.LinearLayout
import android.widget.TextView

/** One finger moves or clicks. A held finger drags, and a two-finger stroke scrolls. */
internal class TouchpadView(context: Context, private val listener: Listener) : LinearLayout(context) {
    interface Listener {
        fun move(dx: Float, dy: Float)
        fun click()
        fun beginDrag(): Boolean
        fun dragBy(dx: Float, dy: Float)
        fun endDrag(cancelled: Boolean)
        fun beginScroll(reportFailure: Boolean): Boolean
        fun scrollBy(dy: Float)
        fun endScroll()
        fun interruptScroll()
        fun hasPendingScrollMotion(): Boolean
    }

    private enum class Mode { IDLE, TAP, MOVE, DRAG, SCROLL, SCROLL_LIFTED, FINISHED }

    private val title: TextView
    private val density = context.resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val acceleration = PointerAcceleration()
    private val scrollTuning = ScrollTuning()
    private val momentum = ScrollMomentum()
    private val texture = Paint(Paint.ANTI_ALIAS_FLAG)
    private var accelerate = true
    private var mode = Mode.IDLE
    private var startX = 0f
    private var startY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var scrollStartY = 0f
    private var lastCentroidY = 0f
    private var inertiaPercent = ScrollMomentum.DEFAULT_PERCENT
    private var scrolling = false
    private var crossedScrollSlop = false
    private var brakingTouch = false
    private var momentumEnded = false
    private val hold = Runnable(::startDrag)
    private val coast = Runnable(::advanceMomentum)

    init {
        isClickable = true
        isFocusable = true
        gravity = Gravity.CENTER
        orientation = VERTICAL
        contentDescription = "触控板"
        stateDescription = "单指移动，轻点单击，双指滚动，长按拖动"
        val surface = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(0xff24585a.toInt(), 0xff13393d.toInt(), 0xff102f34.toInt())
        )
        surface.cornerRadius = 24 * density
        background = surface
        clipToOutline = true
        setWillNotDraw(false)
        texture.color = 0x277bd0c0
        title = label("触控板", 26, 0xfff3fffb.toInt())
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        val hints = label("单指移动 · 轻点单击\n双指滚动 · 长按拖动", 14, 0xffd0e6df.toInt())
        hints.setLineSpacing(3 * density, 1f)
        val gap = Math.round(8 * density)
        hints.setPadding(gap, gap, gap, 0)
    }

    private fun label(value: String, size: Int, color: Int): TextView {
        val label = TextView(context)
        label.text = value
        label.textSize = size.toFloat()
        label.setTextColor(color)
        label.gravity = Gravity.CENTER
        label.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(label)
        return label
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val step = 16 * density
        var y = step / 2
        while (y < height) {
            var x = step / 2
            while (x < width) {
                canvas.drawCircle(x, y, .85f * density, texture)
                x += step
            }
            y += step
        }
    }

    fun setScrollTuning(speedPercent: Int, natural: Boolean) {
        if (scrolling || mode == Mode.SCROLL) resetGesture()
        scrollTuning.set(speedPercent, natural)
    }

    fun setScrollInertia(percent: Int) {
        if (scrolling || mode == Mode.SCROLL) resetGesture()
        inertiaPercent = percent
    }

    fun setPointerAccelerationEnabled(enabled: Boolean) {
        accelerate = enabled
    }

    fun setPointerTuning(speedPercent: Int, strengthPercent: Int) {
        if (mode != Mode.IDLE) resetGesture()
        acceleration.setTuning(speedPercent, strengthPercent)
    }

    override fun performClick(): Boolean {
        super.performClick()
        if (isEnabled) listener.click()
        return true
    }

    fun resetGesture() {
        if (mode == Mode.DRAG) listener.endDrag(true)
        cancelScroll()
        finishTouch()
    }

    private fun startDrag() {
        if (mode == Mode.TAP) {
            if (listener.beginDrag()) {
                mode = Mode.DRAG
                acceleration.reset(SystemClock.uptimeMillis())
                title.text = "按住中 · 松手释放"
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            } else {
                mode = Mode.FINISHED
            }
        }
    }

    private fun finishTouch() {
        removeCallbacks(hold)
        mode = Mode.IDLE
        acceleration.reset(0)
        brakingTouch = false
        title.text = "触控板"
        parent?.requestDisallowInterceptTouchEvent(false)
    }

    private fun cancelScroll() {
        removeCallbacks(coast)
        momentum.stop()
        scrolling = false
        momentumEnded = false
        listener.interruptScroll()
    }

    private fun finishScroll() {
        if (scrolling) listener.endScroll()
        scrolling = false
    }

    private fun advanceMomentum() {
        if (!scrolling) return
        val dy = momentum.step(SystemClock.uptimeMillis())
        if (dy != 0f) listener.scrollBy(scrollTuning.distance(dy))
        if (momentum.isRunning()) {
            postOnAnimation(coast)
        } else {
            momentumEnded = true
            finishScroll()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        val action = event.actionMasked
        if ((action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_UP) &&
            (event.flags and MotionEvent.FLAG_CANCELED) != 0) {
            resetGesture()
            return true
        }
        val x = event.x
        val y = event.y
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                val wasCoasting = momentum.isRunning() || (momentumEnded && listener.hasPendingScrollMotion())
                resetGesture()
                brakingTouch = wasCoasting
                parent.requestDisallowInterceptTouchEvent(true)
                mode = Mode.TAP
                startX = x
                lastX = x
                startY = y
                lastY = y
                acceleration.reset(event.eventTime)
                if (!brakingTouch) postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                removeCallbacks(hold)
                if (mode == Mode.DRAG) listener.endDrag(true)
                if (event.pointerCount == 2 && mode != Mode.IDLE && mode != Mode.FINISHED) {
                    // Predicted MOVE samples can overshoot the actual centroid. Use measured samples.
                    requestUnbufferedDispatch(event)
                    if (scrolling) cancelScroll()
                    mode = Mode.SCROLL
                    lastCentroidY = (y + event.getY(1)) / 2
                    scrollStartY = lastCentroidY
                    momentum.begin(density, event.eventTime)
                    crossedScrollSlop = false
                    // Resolve the recipient now, but delay remote DOWN until the centroid crosses slop.
                    scrolling = listener.beginScroll(false)
                    title.text = "双指滚动"
                } else {
                    cancelScroll()
                    mode = Mode.FINISHED
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (mode == Mode.SCROLL) scrollSamples(event) else moveSamples(event)
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (mode == Mode.SCROLL) {
                    scrollSamples(event)
                    mode = Mode.SCROLL_LIFTED
                }
            }
            MotionEvent.ACTION_UP -> {
                moveSamples(event)
                if (mode == Mode.TAP && !brakingTouch) performClick()
                if (mode == Mode.DRAG) listener.endDrag(false)
                if (mode == Mode.SCROLL_LIFTED && scrolling) {
                    if (crossedScrollSlop && momentum.release(inertiaPercent, event.eventTime)) {
                        postOnAnimation(coast)
                    } else {
                        finishScroll()
                    }
                }
                finishTouch()
            }
            MotionEvent.ACTION_CANCEL -> resetGesture()
        }
        return true
    }

    private fun scrollSamples(event: MotionEvent) {
        for (i in 0 until event.historySize) {
            if (mode != Mode.SCROLL) break
            val centroid = (event.getHistoricalY(0, i) + event.getHistoricalY(1, i)) / 2
            scrollFinger(centroid, event.getHistoricalEventTime(i))
        }
        if (mode == Mode.SCROLL) scrollFinger((event.getY(0) + event.getY(1)) / 2, event.eventTime)
    }

    private fun scrollFinger(y: Float, timeMs: Long) {
        var delta = y - lastCentroidY
        lastCentroidY = y
        momentum.sample(delta, timeMs)
        if (!crossedScrollSlop) {
            delta = y - scrollStartY
            if (Math.abs(delta) <= slop) return
            if (!scrolling && !listener.beginScroll(true)) {
                mode = Mode.FINISHED
                return
            }
            scrolling = true
            crossedScrollSlop = true
        }
        if (delta != 0f) listener.scrollBy(scrollTuning.distance(delta))
    }

    private fun moveSamples(event: MotionEvent) {
        // Even at a fixed gain, a batch may leave tap slop and return before its last sample.
        for (i in 0 until event.historySize) {
            moveFinger(event.getHistoricalX(i), event.getHistoricalY(i), event.getHistoricalEventTime(i))
        }
        moveFinger(event.x, event.y, event.eventTime)
    }

    private fun moveFinger(x: Float, y: Float, timeMs: Long) {
        if (mode == Mode.TAP && Math.hypot((x - startX).toDouble(), (y - startY).toDouble()) > slop) {
            removeCallbacks(hold)
            mode = Mode.MOVE
        }
        if (mode == Mode.MOVE || mode == Mode.DRAG) {
            val dx = x - lastX
            val dy = y - lastY
            val gain = acceleration.pointerGain(accelerate, dx / density, dy / density, timeMs)
            if (dx == 0f && dy == 0f) return
            if (mode == Mode.DRAG) listener.dragBy(dx * gain, dy * gain) else listener.move(dx * gain, dy * gain)
            lastX = x
            lastY = y
        }
    }

    override fun onDetachedFromWindow() {
        resetGesture()
        super.onDetachedFromWindow()
    }
}
