package io.github.soulteary.farpad;

import android.app.Activity;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, manifest = Config.NONE)
public final class TouchpadViewTest {
    private final List<Float> motion = new ArrayList<>();
    private TouchpadView pad;
    private int clicks, drags, cancelledDrags, scrolls, completedScrolls, interruptedScrolls;
    private boolean scrolling;
    private float far;
    private long downTime = 10;

    @Before public void setUp() {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        FrameLayout root = new FrameLayout(activity);
        activity.setContentView(root);
        far = 100 + ViewConfiguration.get(activity).getScaledTouchSlop() + 40;
        pad = new TouchpadView(activity, new TouchpadView.Listener() {
            public void move(float dx, float dy) { motion.add(dx); }
            public void click() { clicks++; }
            public boolean beginDrag() { drags++; return true; }
            public void dragBy(float dx, float dy) { }
            public void endDrag(boolean cancelled) { if (cancelled) cancelledDrags++; }
            public boolean beginScroll(boolean reportFailure) { scrolls++; scrolling = true; return true; }
            public void scrollBy(float dy) { }
            public void endScroll() { completedScrolls++; scrolling = false; }
            public void interruptScroll() {
                if (scrolling) interruptedScrolls++;
                scrolling = false;
            }
            public boolean hasPendingScrollMotion() { return false; }
        });
        root.addView(pad);
    }

    private void send(MotionEvent event) {
        try { assertTrue(pad.onTouchEvent(event)); }
        finally { event.recycle(); }
    }

    private void single(int action, long time, float x) {
        if (action == MotionEvent.ACTION_DOWN) downTime = time;
        send(MotionEvent.obtain(downTime, time, action, x, 100, 0));
    }

    private void roundTripInOneBatch() {
        single(MotionEvent.ACTION_DOWN, 10, 100);
        MotionEvent move = MotionEvent.obtain(10, 18, MotionEvent.ACTION_MOVE, far, 100, 0);
        move.addBatch(24, 100, 100, 1, 1, 0);
        assertEquals(1, move.getHistorySize());
        send(move);
        single(MotionEvent.ACTION_UP, 28, 100);
    }

    @Test public void accelerationOffStillRecognizesMovementWithinABatch() {
        pad.setPointerAccelerationEnabled(false);
        roundTripInOneBatch();
        assertEquals("movement must not click", 0, clicks);
        assertEquals(Arrays.asList(far - 100, 100 - far), motion);
    }

    @Test public void zeroStrengthStillRecognizesMovementWithinABatch() {
        pad.setPointerTuning(100, 0);
        roundTripInOneBatch();
        assertEquals("movement must not click", 0, clicks);
        assertEquals(Arrays.asList(far - 100, 100 - far), motion);
    }

    @Test public void stationaryTapRemainsOneClick() {
        pad.setPointerAccelerationEnabled(false);
        single(MotionEvent.ACTION_DOWN, 10, 100);
        single(MotionEvent.ACTION_UP, 26, 100);
        assertEquals(1, clicks);
        assertTrue(motion.isEmpty());
    }

    private void fingers(int action, int index, int count, long time, int flags) {
        MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[count];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[count];
        for (int i = 0; i < count; i++) {
            properties[i] = new MotionEvent.PointerProperties();
            properties[i].id = i;
            properties[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            coords[i] = new MotionEvent.PointerCoords();
            coords[i].x = 100 + i * 20;
            coords[i].y = 100;
            coords[i].pressure = coords[i].size = 1;
        }
        send(MotionEvent.obtain(10, time, action | (index << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                count, properties, coords, 0, 0, 1, 1, 0, 0,
                android.view.InputDevice.SOURCE_TOUCHSCREEN, flags));
    }

    @Test public void thirdFingerEndsTwoFingerGestureWithoutClick() {
        fingers(MotionEvent.ACTION_DOWN, 0, 1, 10, 0);
        fingers(MotionEvent.ACTION_POINTER_DOWN, 1, 2, 20, 0);
        fingers(MotionEvent.ACTION_POINTER_DOWN, 2, 3, 25, 0);
        fingers(MotionEvent.ACTION_POINTER_UP, 2, 3, 30, 0);
        fingers(MotionEvent.ACTION_POINTER_UP, 1, 2, 35, 0);
        fingers(MotionEvent.ACTION_UP, 0, 1, 40, 0);
        assertEquals(1, scrolls);
        assertEquals(1, interruptedScrolls);
        assertEquals(0, completedScrolls + clicks + drags);
    }

    @Test public void canceledPointerReleaseDoesNotClickWithRemainingFinger() {
        fingers(MotionEvent.ACTION_DOWN, 0, 1, 10, 0);
        fingers(MotionEvent.ACTION_POINTER_DOWN, 1, 2, 20, 0);
        fingers(MotionEvent.ACTION_POINTER_UP, 1, 2, 30, MotionEvent.FLAG_CANCELED);
        single(MotionEvent.ACTION_MOVE, 36, far);
        single(MotionEvent.ACTION_UP, 40, far);
        assertEquals(1, scrolls);
        assertEquals(1, interruptedScrolls);
        assertEquals(0, completedScrolls + clicks + drags);
        assertTrue(motion.isEmpty());
    }

    @Test public void cancelBeforeHoldLeavesNextTapUsable() {
        single(MotionEvent.ACTION_DOWN, 10, 100);
        single(MotionEvent.ACTION_CANCEL, 28, 100);
        shadowOf(Looper.getMainLooper()).idleFor(ViewConfiguration.getLongPressTimeout() + 10, TimeUnit.MILLISECONDS);
        assertEquals(0, clicks + drags);
        single(MotionEvent.ACTION_DOWN, 800, 100);
        single(MotionEvent.ACTION_UP, 816, 100);
        assertEquals(1, clicks);
    }

    @Test public void cancelDuringHoldReleasesDragWithoutClick() {
        single(MotionEvent.ACTION_DOWN, 10, 100);
        shadowOf(Looper.getMainLooper()).idleFor(ViewConfiguration.getLongPressTimeout() + 10, TimeUnit.MILLISECONDS);
        assertEquals(1, drags);
        single(MotionEvent.ACTION_CANCEL, 800, 100);
        assertEquals(1, cancelledDrags);
        assertEquals(0, clicks);
    }
}
