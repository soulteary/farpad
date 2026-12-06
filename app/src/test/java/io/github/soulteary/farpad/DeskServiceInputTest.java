package io.github.soulteary.farpad;

import android.graphics.Canvas;
import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.view.Display;
import android.view.View;
import android.view.WindowManager;
import android.view.inspector.WindowInspector;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAccessibilityService;
import org.robolectric.shadows.ShadowAccessibilityService.GestureDispatch;
import org.robolectric.shadows.ShadowDisplayManager;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {30, 36}, manifest = Config.NONE)
public final class DeskServiceInputTest {
    private ServiceController<DeskService> controller;
    private DeskService service;
    private int displayId;

    @Before public void connectDisplay() {
        controller = Robolectric.buildService(DeskService.class).create();
        service = controller.get();
        service.onServiceConnected();
        displayId = ShadowDisplayManager.addDisplay("w640dp-h480dp-mdpi");
        Display display = service.getSystemService(DisplayManager.class).getDisplay(displayId);
        shadowOf(display).setFlags(Display.FLAG_PRESENTATION);
        assertEquals(CursorBinding.Result.READY, service.bindDisplay(displayId));
    }

    @After public void disconnectDisplay() {
        controller.destroy();
        ShadowDisplayManager.removeDisplay(displayId);
    }

    @Test public void drawsCursorAtMovedExternalScreenCoordinates() {
        View cursor = WindowInspector.getGlobalWindowViews().stream()
                .filter(view -> ((WindowManager.LayoutParams) view.getLayoutParams()).type ==
                        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
                .findFirst().get();
        Display display = service.getSystemService(DisplayManager.class).getDisplay(displayId);
        Point size = new Point();
        display.getRealSize(size);
        int[] origin = new int[2];
        cursor.getLocationOnScreen(origin);
        float[] drawn = {Float.NaN, Float.NaN};
        Canvas canvas = new Canvas() {
            @Override public void translate(float dx, float dy) {
                drawn[0] = dx;
                drawn[1] = dy;
                super.translate(dx, dy);
            }
        };

        service.move(18.5f, -32.25f);
        cursor.draw(canvas);
        assertEquals(size.x / 2f + 18.5f - origin[0], drawn[0], 0f);
        assertEquals(size.y / 2f - 32.25f - origin[1], drawn[1], 0f);

        service.move(-size.x, size.y);
        cursor.draw(canvas);
        assertEquals(-origin[0], drawn[0], 0f);
        assertEquals(size.y - 1 - origin[1], drawn[1], 0f);
    }

    @Test public void coalescesScrollDuringDispatchAndLiftsAfterLastFrame() {
        ShadowAccessibilityService shadow = shadowOf(service);
        shadow.setCanDispatchGestures(true);
        assertTrue(service.beginScroll());
        service.scrollBy(40f);
        service.scrollBy(15f);
        service.endScroll(false);
        List<GestureDispatch> parts = shadow.getGesturesDispatched();
        assertEquals(1, parts.size());
        GestureDispatch first = parts.get(0);
        assertEquals(displayId, first.description().getDisplayId());
        assertEquals(16, first.description().getStroke(0).getDuration());
        assertTrue(first.description().getStroke(0).willContinue());
        assertTrue(service.hasPendingScrollMotion());

        first.callback().onCompleted(first.description());
        parts = shadow.getGesturesDispatched();
        assertEquals(2, parts.size());
        GestureDispatch second = parts.get(1);
        assertEquals(16, second.description().getStroke(0).getDuration());
        assertTrue(second.description().getStroke(0).willContinue());

        // A stale completion cannot lift the current finger.
        first.callback().onCompleted(first.description());
        assertEquals(2, shadow.getGesturesDispatched().size());
        second.callback().onCompleted(second.description());
        parts = shadow.getGesturesDispatched();
        assertEquals(3, parts.size());
        GestureDispatch lift = parts.get(2);
        assertEquals(160, lift.description().getStroke(0).getDuration());
        assertFalse(lift.description().getStroke(0).willContinue());
        lift.callback().onCompleted(lift.description());
        assertFalse(service.hasPendingScrollMotion());
    }
}
