package io.github.soulteary.farpad;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.LinearLayout;
import android.widget.TextView;

/** One finger moves or clicks. A held finger drags, and a two-finger stroke scrolls. */
final class TouchpadView extends LinearLayout {
    interface Listener {
        void move(float dx, float dy);
        void click();
        boolean beginDrag();
        void dragBy(float dx, float dy);
        void endDrag(boolean cancelled);
        boolean beginScroll(boolean reportFailure);
        void scrollBy(float dy);
        void endScroll();
        void interruptScroll();
        boolean hasPendingScrollMotion();
    }

    private enum Mode { IDLE, TAP, MOVE, DRAG, SCROLL, SCROLL_LIFTED, FINISHED }
    private final Listener listener;
    private final TextView title;
    private final float slop;
    private final float density;
    private final PointerAcceleration acceleration = new PointerAcceleration();
    private final ScrollTuning scrollTuning = new ScrollTuning();
    private final ScrollMomentum momentum = new ScrollMomentum();
    private final Paint texture = new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean accelerate = true;
    private Mode mode = Mode.IDLE;
    private float startX, startY, lastX, lastY;
    private float scrollStartY, scrollY;
    private int inertiaPercent = ScrollMomentum.DEFAULT_PERCENT;
    private boolean scrolling, crossedScrollSlop, brakingTouch, momentumEnded;
    private final Runnable hold = this::startDrag;
    private final Runnable coast = this::advanceMomentum;

    private void startDrag() {
        if (mode == Mode.TAP) {
            if (listener.beginDrag()) {
                mode = Mode.DRAG;
                acceleration.reset(SystemClock.uptimeMillis());
                title.setText("按住中 · 松手释放");
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            } else {
                mode = Mode.FINISHED;
            }
        }
    }

    TouchpadView(Context context, Listener listener) {
        super(context);
        this.listener = listener;
        density = context.getResources().getDisplayMetrics().density;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        setClickable(true);
        setFocusable(true);
        setGravity(Gravity.CENTER);
        setOrientation(VERTICAL);
        setContentDescription("触控板");
        setStateDescription("单指移动，轻点单击，双指滚动，长按拖动");
        GradientDrawable surface = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xff24585a, 0xff13393d, 0xff102f34});
        surface.setCornerRadius(24 * density);
        setBackground(surface);
        setClipToOutline(true);
        setWillNotDraw(false);
        texture.setColor(0x277bd0c0);
        title = label("触控板", 26, 0xfff3fffb);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        TextView hints = label("单指移动 · 轻点单击\n双指滚动 · 长按拖动", 14, 0xffd0e6df);
        hints.setLineSpacing(3 * density, 1);
        int gap = Math.round(8 * density);
        hints.setPadding(gap, gap, gap, 0);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float step = 16 * density;
        for (float y = step / 2; y < getHeight(); y += step) {
            for (float x = step / 2; x < getWidth(); x += step) {
                canvas.drawCircle(x, y, .85f * density, texture);
            }
        }
    }

    void setScrollTuning(int speedPercent, boolean natural) {
        if (scrolling || mode == Mode.SCROLL) resetGesture();
        scrollTuning.set(speedPercent, natural);
    }

    void setScrollInertia(int percent) {
        if (scrolling || mode == Mode.SCROLL) resetGesture();
        inertiaPercent = percent;
    }

    void setPointerAccelerationEnabled(boolean enabled) {
        accelerate = enabled;
    }

    void setPointerTuning(int speedPercent, int strengthPercent) {
        if (mode != Mode.IDLE) resetGesture();
        acceleration.setTuning(speedPercent, strengthPercent);
    }

    private TextView label(String value, int size, int color) {
        TextView label = new TextView(getContext());
        label.setText(value);
        label.setTextSize(size);
        label.setTextColor(color);
        label.setGravity(Gravity.CENTER);
        label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(label);
        return label;
    }

    @Override public boolean performClick() {
        super.performClick();
        if (isEnabled()) listener.click();
        return true;
    }

    void resetGesture() {
        if (mode == Mode.DRAG) listener.endDrag(true);
        cancelScroll();
        finishTouch();
    }

    private void finishTouch() {
        removeCallbacks(hold);
        mode = Mode.IDLE;
        acceleration.reset(0);
        brakingTouch = false;
        title.setText("触控板");
        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
    }

    private void cancelScroll() {
        removeCallbacks(coast);
        momentum.stop();
        scrolling = false;
        momentumEnded = false;
        listener.interruptScroll();
    }

    private void finishScroll() {
        if (scrolling) listener.endScroll();
        scrolling = false;
    }

    private void advanceMomentum() {
        if (!scrolling) return;
        float dy = momentum.step(SystemClock.uptimeMillis());
        if (dy != 0) listener.scrollBy(scrollTuning.distance(dy));
        if (momentum.isRunning()) {
            postOnAnimation(coast);
        } else {
            momentumEnded = true;
            finishScroll();
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) return false;
        int action = event.getActionMasked();
        if ((action == MotionEvent.ACTION_POINTER_UP || action == MotionEvent.ACTION_UP)
                && (event.getFlags() & MotionEvent.FLAG_CANCELED) != 0) {
            resetGesture();
            return true;
        }
        float x = event.getX();
        float y = event.getY();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                boolean wasCoasting = momentum.isRunning() || (momentumEnded && listener.hasPendingScrollMotion());
                resetGesture();
                brakingTouch = wasCoasting;
                getParent().requestDisallowInterceptTouchEvent(true);
                mode = Mode.TAP;
                startX = lastX = x;
                startY = lastY = y;
                acceleration.reset(event.getEventTime());
                if (!brakingTouch) postDelayed(hold, ViewConfiguration.getLongPressTimeout());
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                removeCallbacks(hold);
                if (mode == Mode.DRAG) listener.endDrag(true);
                if (event.getPointerCount() == 2 && mode != Mode.IDLE && mode != Mode.FINISHED) {
                    // A predicted last MOVE can overshoot the actual centroid and be
                    // corrected only on UP. Forward the measured samples for this scroll.
                    requestUnbufferedDispatch(event);
                    if (scrolling) cancelScroll();
                    mode = Mode.SCROLL;
                    scrollStartY = scrollY = (y + event.getY(1)) / 2;
                    momentum.begin(density, event.getEventTime());
                    crossedScrollSlop = false;
                    // Resolve the recipient while the fingers settle. No remote DOWN is
                    // dispatched until their centroid actually moves past touch slop.
                    scrolling = listener.beginScroll(false);
                    title.setText("双指滚动");
                } else {
                    cancelScroll();
                    mode = Mode.FINISHED;
                }
                return true;
            case MotionEvent.ACTION_MOVE:
                if (mode == Mode.SCROLL) {
                    scrollSamples(event);
                } else {
                    moveSamples(event);
                }
                return true;
            case MotionEvent.ACTION_POINTER_UP:
                if (mode == Mode.SCROLL) {
                    scrollSamples(event);
                    mode = Mode.SCROLL_LIFTED;
                }
                return true;
            case MotionEvent.ACTION_UP:
                moveSamples(event);
                if (mode == Mode.TAP && !brakingTouch) performClick();
                if (mode == Mode.DRAG) {
                    listener.endDrag(false);
                }
                if (mode == Mode.SCROLL_LIFTED && scrolling) {
                    if (crossedScrollSlop && momentum.release(inertiaPercent, event.getEventTime())) postOnAnimation(coast);
                    else finishScroll();
                }
                finishTouch();
                return true;
            case MotionEvent.ACTION_CANCEL:
                resetGesture();
                return true;
            default:
                return true;
        }
    }

    private void scrollSamples(MotionEvent event) {
        for (int i = 0; i < event.getHistorySize() && mode == Mode.SCROLL; i++) {
            float centroid = (event.getHistoricalY(0, i) + event.getHistoricalY(1, i)) / 2;
            scrollFinger(centroid, event.getHistoricalEventTime(i));
        }
        if (mode == Mode.SCROLL) scrollFinger((event.getY(0) + event.getY(1)) / 2, event.getEventTime());
    }

    private void scrollFinger(float y, long timeMs) {
        float delta = y - scrollY;
        scrollY = y;
        momentum.sample(delta, timeMs);
        if (!crossedScrollSlop) {
            delta = y - scrollStartY;
            if (Math.abs(delta) <= slop) return;
            if (!scrolling && !listener.beginScroll(true)) {
                mode = Mode.FINISHED;
                return;
            }
            scrolling = true;
            crossedScrollSlop = true;
        }
        if (delta != 0) listener.scrollBy(scrollTuning.distance(delta));
    }

    private void moveSamples(MotionEvent event) {
        // Even at a fixed gain, a batch may leave tap slop and return before its last sample.
        for (int i = 0; i < event.getHistorySize(); i++) {
            moveFinger(event.getHistoricalX(i), event.getHistoricalY(i), event.getHistoricalEventTime(i));
        }
        moveFinger(event.getX(), event.getY(), event.getEventTime());
    }

    private void moveFinger(float x, float y, long timeMs) {
        if (mode == Mode.TAP && Math.hypot(x - startX, y - startY) > slop) {
            removeCallbacks(hold);
            mode = Mode.MOVE;
        }
        if (mode == Mode.MOVE || mode == Mode.DRAG) {
            float dx = x - lastX;
            float dy = y - lastY;
            float gain = acceleration.pointerGain(accelerate, dx / density, dy / density, timeMs);
            if (dx == 0 && dy == 0) return;
            if (mode == Mode.DRAG) listener.dragBy(dx * gain, dy * gain);
            else listener.move(dx * gain, dy * gain);
            lastX = x;
            lastY = y;
        }
    }

    @Override protected void onDetachedFromWindow() {
        resetGesture();
        super.onDetachedFromWindow();
    }
}
