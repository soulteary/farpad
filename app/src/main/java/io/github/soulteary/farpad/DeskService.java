package io.github.soulteary.farpad;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.Region;
import android.hardware.display.DisplayManager;
import android.icu.text.BreakIterator;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.Toast;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static android.view.WindowManager.LayoutParams;
import static android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction;

/** Only the phone controller in this process calls this service, on the main thread. */
public final class DeskService extends AccessibilityService implements DisplayManager.DisplayListener {
    private static final Set<Runnable> stateListeners = new LinkedHashSet<>();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static DeskService instance;
    private DisplayManager displays;
    private Display target;
    private WindowManager windows;
    private Cursor cursor;
    private DragSession drag;
    private ScrollSession scroll;
    private AccessibilityNodeInfo scrollActionTarget;
    private final Point size = new Point();
    private int rotation;
    private final Runnable applyMode = this::updateCursorMode;
    private float x, y;

    public static DeskService get() { return instance; }

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        displays = getSystemService(DisplayManager.class);
        displays.registerDisplayListener(this, null);
        instance = this;
        announce();
    }

    static void addStateListener(Runnable listener) { stateListeners.add(listener); }

    static void removeStateListener(Runnable listener) {
        stateListeners.remove(listener);
        main.removeCallbacks(listener);
    }

    private void announce() {
        // A refresh may bind a new window. Deliver after the current service callback returns.
        for (Runnable listener : stateListeners) main.post(listener);
    }

    private void disconnect() {
        if (instance != this) return;
        unbindDisplay();
        displays.unregisterDisplayListener(this);
        instance = null;
        announce();
    }

    @Override public boolean onUnbind(Intent intent) {
        disconnect();
        return super.onUnbind(intent);
    }

    @Override public void onDestroy() { disconnect(); super.onDestroy(); }
    @Override public void onInterrupt() {
        interruptScroll();
        endDrag(true);
    }
    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        DesktopRecoveryWindows.observe(this, event);
    }
    @Override public void onDisplayAdded(int id) {}

    @Override public void onDisplayChanged(int id) {
        if (id != getTargetDisplayId()) return;
        if (!eligible(displays.getDisplay(id))) {
            onDisplayRemoved(id);
            return;
        }
        Point next = new Point();
        target.getRealSize(next);
        int nextRotation = target.getRotation();
        if (!next.equals(size) || nextRotation != rotation) {
            interruptScroll();
            endDrag(true);
            x = clamp(x / Math.max(1, size.x - 1) * (next.x - 1), next.x);
            y = clamp(y / Math.max(1, size.y - 1) * (next.y - 1), next.y);
            size.set(next.x, next.y);
            rotation = nextRotation;
            cursor.invalidate();
        }
    }

    @Override public void onDisplayRemoved(int id) {
        if (id == getTargetDisplayId()) {
            unbindDisplay();
            announce();
        }
    }

    public int getTargetDisplayId() {
        return target == null ? Display.INVALID_DISPLAY : target.getDisplayId();
    }

    static boolean eligible(Display display) {
        return display != null && display.isValid() && display.getDisplayId() != Display.DEFAULT_DISPLAY
                && (display.getFlags() & Display.FLAG_PRIVATE) == 0
                && (display.getFlags() & Display.FLAG_PRESENTATION) != 0;
    }

    CursorBinding.Result bindDisplay(int displayId) {
        Display display = displays.getDisplay(displayId);
        if (eligible(display) && getTargetDisplayId() == displayId) return CursorBinding.Result.READY;
        unbindDisplay();
        if (!eligible(display)) return CursorBinding.Result.DISPLAY_UNAVAILABLE;
        try {
            // Each fresh accessibility context resolves the service token for this display.
            Context context = Build.VERSION.SDK_INT < 32 ? createDisplayContext(display)
                    : createWindowContext(display, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, null);
            WindowManager wm = context.getSystemService(WindowManager.class);
            Cursor view = new Cursor(context);
            LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT,
                    LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, LayoutParams.FLAG_NOT_FOCUSABLE
                    | LayoutParams.FLAG_NOT_TOUCHABLE | LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            lp.setFitInsetsTypes(0);
            lp.gravity = Gravity.TOP | Gravity.LEFT;
            lp.layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            lp.setTitle("FarPad cursor");
            lp.preferredDisplayModeId = ExternalModes.preferredMode(display);
            wm.addView(view, lp);
            windows = wm;
            cursor = view;
            target = display;
            display.getRealSize(size);
            rotation = display.getRotation();
            ExternalModes.watch(applyMode);
            x = size.x / 2f;
            y = size.y / 2f;
            cursor.invalidate();
            return CursorBinding.Result.READY;
        } catch (WindowManager.BadTokenException e) {
            return CursorBinding.badToken(e.getMessage());
        } catch (WindowManager.InvalidDisplayException e) {
            return CursorBinding.Result.DISPLAY_UNAVAILABLE;
        } catch (SecurityException e) {
            return CursorBinding.Result.DENIED;
        } catch (IllegalArgumentException e) {
            return CursorBinding.Result.REJECTED;
        }
    }

    private void updateCursorMode() {
        if (cursor == null) return;
        LayoutParams lp = (LayoutParams) cursor.getLayoutParams();
        int preferred = ExternalModes.preferredMode(target);
        if (lp.preferredDisplayModeId == preferred) return;
        interruptScroll();
        endDrag(true);
        lp.preferredDisplayModeId = preferred;
        try {
            windows.updateViewLayout(cursor, lp);
        } catch (WindowManager.InvalidDisplayException | IllegalArgumentException ignored) {
            // The output disappeared during window relayout.
            unbindDisplay();
            announce();
        }
    }

    public void unbindDisplay() {
        interruptScroll();
        scrollActionTarget = null;
        ExternalModes.unwatch(applyMode);
        endDrag(true);
        if (cursor != null) {
            try { windows.removeViewImmediate(cursor); }
            catch (IllegalArgumentException ignored) { /* Display was removed first. */ }
        }
        cursor = null;
        windows = null;
        target = null;
    }

    public void move(float dx, float dy) {
        if (!eligible(target)) return;
        interruptScroll();
        x = clamp(x + dx, size.x);
        y = clamp(y + dy, size.y);
        cursor.postInvalidateOnAnimation();
    }

    private static float clamp(float position, int length) {
        return Math.max(0f, Math.min(length - 1f, position));
    }

    public boolean click() {
        interruptScroll();
        if (!eligible(target)) return false;
        AccessibilityWindowInfo window = windowAtCursor();
        if (drag == null) return tap(window, x, y);
        if (drag.owner != cursor) return false;
        final Cursor owner = cursor;
        final int windowId = window == null ? -1 : window.getId();
        final float px = x, py = y;
        return drag.release.queueTap(() -> {
            if (cursor != owner || !eligible(target)) return;
            AccessibilityWindowInfo current = windowAt(targetWindows(), (int)px, (int)py);
            if ((current == null ? -1 : current.getId()) != windowId || !tap(current, px, py)) failed(owner);
        });
    }

    public boolean beginScroll() {
        interruptScroll();
        if (!eligible(target) || (drag != null && !drag.release.ending)) return false;
        // A second finger can arrive while the previous drag's UP is still in flight.
        if (drag != null) endDrag(true);
        AccessibilityWindowInfo window = windowAtCursor();
        AccessibilityNodeInfo root = window == null ? null : window.getRoot();
        // The platform hit-tests DOWN. A standard list need not enumerate all its row
        // nodes before the first drag segment can reach the actual point under the cursor.
        AccessibilityNodeInfo hit = hitAtCursor(root, new Rect(), 0, true);
        AccessibilityNodeInfo node = hit != null && hasScrollActions(hit) ? hit : null;
        if (node == null && hit != null && (hit.isClickable() || hit.isLongClickable()
                || hit.isEditable())) return false;
        ScrollSession session = new ScrollSession(window, node != null ? node : hit, node);
        if (!session.locate(window)) return false;
        scroll = session;
        return true;
    }

    public void scrollBy(float dy) {
        if (scroll == null || scroll.ending || !Float.isFinite(dy) || dy == 0) return;
        scroll.pending += dy;
        scroll.advance();
    }

    boolean hasPendingScrollMotion() {
        return scroll != null && (Math.abs(scroll.pending) >= 1
                || (scroll.busy && !scroll.lifting && !scroll.confirming));
    }

    public void endScroll(boolean cancelled) {
        if (cancelled) {
            interruptScroll();
        } else if (scroll != null) {
            main.removeCallbacks(scroll.confirm);
            scroll.ending = true;
            scroll.advance();
        }
    }

    public void interruptScroll() {
        ScrollSession old = scroll;
        if (old == null) return;
        scroll = null;
        main.removeCallbacks(old.tick);
        main.removeCallbacks(old.confirm);
        if (old.stroke != null && !old.lifting && old.display.isValid() && instance == this) old.lift();
    }

    /** Hold one remote touch through manual input and the controller's momentum frames. Each
     * segment continues the last accepted endpoint. Motion received in flight stays coalesced. */
    private final class ScrollSession {
        final Display display = target;
        final Cursor owner = cursor;
        final int windowId;
        AccessibilityNodeInfo region, scroller;
        final Rect bounds = new Rect();
        final Runnable tick = this::advance;
        final Runnable confirm = this::confirmPosition;
        final int slop = ViewConfiguration.get(cursor.getContext()).getScaledTouchSlop() + 1;
        final int edge = ViewConfiguration.get(cursor.getContext()).getScaledEdgeSlop();
        boolean granular, refined;
        GestureDescription.StrokeDescription stroke;
        double pending;
        int anchorX, fingerX, fingerY, pageDirection;
        long nextAction;
        boolean ending, busy, lifting, anchored, actions;
        boolean needsConfirmation, confirming, settled;
        boolean smoothingBacklog;

        ScrollSession(AccessibilityWindowInfo window, AccessibilityNodeInfo region, AccessibilityNodeInfo scroller) {
            this.region = region;
            this.scroller = scroller;
            windowId = window == null ? -1 : window.getId();
            granular = scroller != null && Build.VERSION.SDK_INT >= 35 && scroller.isGranularScrollingSupported();
            actions = scroller != null && scroller.equals(scrollActionTarget);
        }

        boolean locate(AccessibilityWindowInfo window) {
            if ((window == null ? -1 : window.getId()) != windowId) return false;
            bounds.set(edge, edge, size.x - edge, size.y - edge);
            Rect area = new Rect();
            if (window != null) {
                window.getBoundsInScreen(area);
                if (!bounds.intersect(area)) return false;
            }
            if (region != null) {
                if (anchored && (!region.refresh() || !region.isVisibleToUser())) return false;
                region.getBoundsInScreen(area);
                if (!area.contains((int)x, (int)y) || !bounds.intersect(area)) return false;
            } else if (!bounds.contains((int)x, (int)y)) {
                return false;
            }
            if (bounds.width() < 2 || bounds.height() <= slop + 2) actions = true;
            return !actions || scroller != null;
        }

        boolean refine(AccessibilityWindowInfo window) {
            if (refined || scroller == null) return true;
            if (!locate(window)) return false;
            // Re-anchoring and node actions must stay inside the nested control. Pay for
            // the detailed hit test only when a stroke changes its starting location.
            AccessibilityNodeInfo node = hitAtCursor(scroller, new Rect(), 0, false);
            for (int depth = 0; node != null && !hasScrollActions(node); depth++) {
                if (depth >= 64) return false;
                node = node.getParent();
            }
            if (node == null) return false;
            scroller = region = node;
            granular = Build.VERSION.SDK_INT >= 35 && node.isGranularScrollingSupported();
            refined = true;
            return locate(window);
        }

        void advance() {
            if (scroll != this || busy || drag != null) return;
            if (actions) {
                advanceAction();
                return;
            }
            int pixels = (int)pending;
            int available = pixels > 0 ? bounds.bottom - 1 - fingerY : fingerY - bounds.top;
            boolean reanchor = stroke != null && Math.abs(pending) > slop + 1
                    && Math.abs((double)pixels) > available;
            if (reanchor) {
                smoothingBacklog = true;
                liftForEdge();
                return;
            }
            if (stroke == null) {
                if (Math.abs(pending) <= slop + 1) {
                    if (ending) scroll = null; // A shorter first stroke could tap the control.
                    return;
                }
                AccessibilityWindowInfo window = windowAtCursor();
                if (!locate(window)) { interruptScroll(); return; }
                if (actions) { advanceAction(); return; }
                int startY = Math.max(bounds.top, Math.min(bounds.bottom - 1, Math.round(y)));
                int room = pixels > 0 ? bounds.bottom - 1 - startY : startY - bounds.top;
                if (region != null && (anchored || room <= slop + 1
                        || !bounds.contains(Math.round(x), Math.round(y)))) {
                    if (!refine(window)) { interruptScroll(); return; }
                    if (actions) { advanceAction(); return; }
                    startY = pixels > 0 ? bounds.top : bounds.bottom - 1;
                } else if (room <= slop + 1) {
                    interruptScroll();
                    return;
                }
                int startX = Math.max(bounds.left, Math.min(bounds.right - 1, Math.round(x)));
                if (startX != Math.round(x) || startY != Math.round(y)) {
                    // A floating window can cover the distant anchor while leaving the
                    // cursor unobscured. Try points nearer the cursor within the same region.
                    List<AccessibilityWindowInfo> visible = targetWindows();
                    int nearY = Math.max(bounds.top, Math.min(bounds.bottom - 1, Math.round(y)));
                    while (true) {
                        AccessibilityWindowInfo under = windowAt(visible, startX, startY);
                        if (under != null && under.getId() == windowId) break;
                        if (startY == nearY) { interruptScroll(); return; }
                        startY = nearY + (startY - nearY) / 2;
                    }
                    int travelRoom = pixels > 0 ? bounds.bottom - 1 - startY : startY - bounds.top;
                    if (travelRoom <= slop + 1) { interruptScroll(); return; }
                }
                fingerY = startY;
                anchorX = fingerX = startX;
            }
            if (smoothingBacklog) {
                // Coalesced input collected during the nested hit test must not turn into
                // a whole page of motion in a single frame.
                int limit = Math.max(2 * slop + 2, bounds.height() / 12);
                if (Math.abs((double)pixels) <= limit) smoothingBacklog = false;
                pixels = Math.max(-limit, Math.min(limit, pixels));
            }
            int delta = Math.max(bounds.top - fingerY, Math.min(bounds.bottom - 1 - fingerY, pixels));
            if (delta == 0) {
                if (stroke != null && (ending || Math.abs(pending) > slop + 1)) {
                    lift();
                } else if (stroke != null && needsConfirmation) {
                    needsConfirmation = false;
                    main.postDelayed(confirm, 48);
                }
                return;
            }
            main.removeCallbacks(confirm);
            needsConfirmation = true;
            settled = false;
            Path travel = path(fingerX, fingerY, fingerX, fingerY + delta);
            stroke = stroke == null ? new GestureDescription.StrokeDescription(travel, 0, 16, true)
                    : stroke.continueStroke(travel, 0, 16, true);
            fingerY += delta;
            pending -= delta;
            anchored = true;
            send(stroke);
        }

        int alternateX() {
            if (fingerX != anchorX) return anchorX;
            return anchorX + (anchorX + 1 < bounds.right ? 1 : -1);
        }

        void confirmPosition() {
            if (scroll != this || busy || ending || stroke == null) return;
            // Android can extrapolate a MOVE on a frame between two real samples. Once
            // motion stops, send one same-Y sample so the view settles while fingers rest.
            int endX = alternateX();
            stroke = stroke.continueStroke(path(fingerX, fingerY, endX, fingerY), 0, 1, true);
            fingerX = endX;
            settled = confirming = true;
            send(stroke);
        }

        void liftForEdge() {
            if (settled) { lift(); return; }
            main.removeCallbacks(confirm);
            lifting = true;
            int endX = alternateX();
            // The rounded 1px move lands about halfway through this stroke, after the
            // velocity tracker has gone idle. Queue a real UP immediately after that MOVE.
            GestureDescription.StrokeDescription settle = stroke.continueStroke(
                    path(fingerX, fingerY, endX, fingerY), 0, 112, true);
            if (!dispatchGesture(onDisplay(display, settle), null, null)) { rejected(); return; }
            fingerX = endX;
            stroke = settle.continueStroke(path(fingerX, fingerY, fingerX, fingerY), 0, 1, false);
            send(stroke);
        }

        void lift() {
            main.removeCallbacks(confirm);
            // ScrollView reads velocity before adding UP. A slow horizontal pixel clears
            // its old vertical velocity, unless the idle sample already settled the view.
            lifting = true;
            int endX = settled ? fingerX : alternateX();
            stroke = stroke.continueStroke(path(fingerX, fingerY, endX, fingerY), 0,
                    settled ? 1 : 160, false);
            send(stroke);
        }

        void send(GestureDescription.StrokeDescription part) {
            busy = true;
            boolean accepted = dispatchGesture(onDisplay(display, part), new GestureResultCallback() {
                @Override public void onCompleted(GestureDescription g) {
                    if (scroll != ScrollSession.this || part != stroke) return;
                    busy = confirming = false;
                    if (lifting) {
                        lifting = false;
                        stroke = null;
                    }
                    advance();
                }

                @Override public void onCancelled(GestureDescription g) {
                    if (part == stroke) rejected();
                }
            }, null);
            if (!accepted) rejected();
        }

        void rejected() {
            if (scroll != this) return;
            // A cancelled stroke may already have moved. Only a new gesture may try
            // the original node's accessibility action on displays that reject touch.
            scroll = null;
            scrollActionTarget = scroller;
            failed(owner);
        }

        void advanceAction() {
            if (Math.abs(pending) < 1) { if (ending) scroll = null; return; }
            long now = SystemClock.uptimeMillis();
            if (now < nextAction) {
                main.removeCallbacks(tick);
                main.postAtTime(tick, nextAction);
                return;
            }
            AccessibilityWindowInfo window = windowAtCursor();
            if (!refine(window) || !locate(window)) { interruptScroll(); return; }
            int direction = pending > 0 ? 1 : -1;
            // Legacy actions move an entire page. Respond once at onset, then pace them
            // by viewport height rather than sending a page for each touch sample.
            double threshold = direction == pageDirection ? bounds.height() : slop;
            if (!granular && Math.abs(pending) < threshold) { if (ending) scroll = null; return; }
            anchored = true;
            double amount = granular ? pending : Math.copySign(Math.min(Math.abs(pending), bounds.height()), pending);
            if (!semanticScroll(scroller, (float)amount, bounds.height())) { interruptScroll(); return; }
            nextAction = now + (granular ? 40 : 120);
            pageDirection = direction;
            pending -= amount;
            if (ending) advance();
        }
    }

    private AccessibilityNodeInfo hitAtCursor(AccessibilityNodeInfo node, Rect bounds, int depth,
            boolean stopAtScroller) {
        if (node == null || !node.isVisibleToUser() || depth > 64) return null;
        node.getBoundsInScreen(bounds);
        if (!bounds.contains((int)x, (int)y)) return null;
        if (stopAtScroller && hasScrollActions(node)) return node;
        for (int i = node.getChildCount() - 1; i >= 0; i--) {
            AccessibilityNodeInfo hit = hitAtCursor(node.getChild(i), bounds, depth + 1, stopAtScroller);
            if (hit != null) return hit;
        }
        return node;
    }

    private static boolean hasScrollActions(AccessibilityNodeInfo node) {
        return node.isScrollable() || (node.getActions() & (AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                | AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) != 0
                || node.getActionList().contains(AccessibilityAction.ACTION_SCROLL_DOWN)
                || node.getActionList().contains(AccessibilityAction.ACTION_SCROLL_UP);
    }

    private static boolean semanticScroll(AccessibilityNodeInfo node, float dy, int visibleHeight) {
        if (node == null || visibleHeight < 1 || !node.isEnabled()) return false;
        AccessibilityAction action = dy < 0 ? AccessibilityAction.ACTION_SCROLL_DOWN
                : AccessibilityAction.ACTION_SCROLL_UP;
        if (!node.getActionList().contains(action)) {
            action = dy < 0 ? AccessibilityAction.ACTION_SCROLL_FORWARD : AccessibilityAction.ACTION_SCROLL_BACKWARD;
        }
        if (!node.getActionList().contains(action)) return false;
        Bundle args = null;
        if (Build.VERSION.SDK_INT >= 35 && node.isGranularScrollingSupported()) {
            args = new Bundle();
            args.putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_SCROLL_AMOUNT_FLOAT,
                    Math.abs(dy) / visibleHeight);
        }
        return node.performAction(action.getId(), args);
    }

    public boolean beginDrag() {
        if (!eligible(target) || drag != null) return false;
        interruptScroll();
        DragSession session = new DragSession();
        drag = session;
        return session.press();
    }

    public void dragBy(float dx, float dy) {
        if (drag == null || drag.release.ending || drag.owner != cursor) return;
        move(dx, dy);
        drag.wantedX = x;
        drag.wantedY = y;
        drag.advance();
    }

    public void endDrag(boolean cancelled) {
        if (drag == null) return;
        drag.release.end(cancelled);
        drag.advance();
    }

    /** Each continuation starts where the previous accepted stroke ended. Only one is in flight.
     * Motion is coalesced to the latest cursor position while waiting for the gesture callback. */
    private final class DragSession {
        final Display display = target;
        final Cursor owner = cursor;
        final Runnable wake = this::advance;
        GestureDescription.StrokeDescription stroke;
        float sentX = x, sentY = y;
        float wantedX = x, wantedY = y;
        final DragRelease release = new DragRelease();
        boolean busy;
        long holdUntil;

        boolean press() {
            stroke = new GestureDescription.StrokeDescription(
                    path(sentX, sentY, sentX, sentY), 0, 1, true);
            return send(false);
        }

        void advance() {
            if (drag != this) return;
            if (!display.isValid() || instance != DeskService.this) {
                finish(false);
                return;
            }
            if (busy) return;
            if (!release.cancelled && SystemClock.uptimeMillis() < holdUntil) {
                // The framework may report a stationary stroke complete as soon as DOWN is sent.
                // Give the external widget its own long-press interval before moving or lifting.
                main.removeCallbacks(wake);
                main.postAtTime(wake, holdUntil);
                return;
            }
            float toX = release.cancelled ? sentX : wantedX;
            float toY = release.cancelled ? sentY : wantedY;
            boolean moved = sentX != toX || sentY != toY;
            if (!moved && !release.ending) return;
            stroke = stroke.continueStroke(path(sentX, sentY, toX, toY), 0, moved ? 32 : 1, !release.ending);
            sentX = toX;
            sentY = toY;
            send(release.ending);
        }

        boolean send(boolean last) {
            busy = true;
            boolean accepted = dispatchGesture(onDisplay(display, stroke), new GestureResultCallback() {
                @Override public void onCompleted(GestureDescription gesture) {
                    if (drag != DragSession.this) return;
                    busy = false;
                    if (last) {
                        finish(false);
                    } else {
                        if (holdUntil == 0) holdUntil = SystemClock.uptimeMillis()
                                + ViewConfiguration.getLongPressTimeout() + 60;
                        advance();
                    }
                }

                @Override public void onCancelled(GestureDescription gesture) { finish(true); }
            }, null);
            if (!accepted) finish(true);
            return accepted;
        }

        void finish(boolean rejected) {
            if (drag != this) return;
            main.removeCallbacks(wake);
            drag = null;
            if (rejected && !release.cancelled) failed(owner);
            release.complete(!rejected && display.isValid() && owner == cursor && instance == DeskService.this);
            if (scroll != null) scroll.advance();
        }
    }

    private static Path path(float x, float y, float endX, float endY) {
        Path path = new Path();
        path.moveTo(x, y);
        if (x != endX || y != endY) path.lineTo(endX, endY);
        return path;
    }

    private static GestureDescription onDisplay(Display display, GestureDescription.StrokeDescription stroke) {
        return new GestureDescription.Builder().setDisplayId(display.getDisplayId())
                .addStroke(stroke).build();
    }

    private void failed(Cursor owner) {
        if (cursor == owner) Toast.makeText(this, "外屏未完成手势，请重试", Toast.LENGTH_SHORT).show();
    }

    private boolean tapGesture(float px, float py, AccessibilityNodeInfo tappedEditor) {
        if (!eligible(target)) return false;
        GestureDescription description = onDisplay(target, new GestureDescription.StrokeDescription(
                path(px, py, px, py), 0, 60));
        final Cursor owner = cursor;
        return dispatchGesture(description, new GestureResultCallback() {
            @Override public void onCancelled(GestureDescription gesture) {
                if (cursor != owner) return;
                // Some presentation displays reject touch after accepting the request.
                // Keep keyboard access to the original editor if it is still under the pointer.
                if (tappedEditor != null && x == px && y == py && tappedEditor.refresh()) {
                    AccessibilityWindowInfo window = windowAtCursor();
                    Rect bounds = new Rect();
                    tappedEditor.getBoundsInScreen(bounds);
                    if (window != null && window.getId() == tappedEditor.getWindowId()
                            && tappedEditor.isVisibleToUser() && tappedEditor.isEnabled()
                            && bounds.contains((int) x, (int) y)
                            && (tappedEditor.isFocused() || tappedEditor.performAction(
                                    AccessibilityNodeInfo.ACTION_FOCUS))) return;
                }
                failed(owner);
            }
        }, null);
    }

    private List<AccessibilityWindowInfo> targetWindows() {
        if (!eligible(target)) return null;
        return getWindowsOnAllDisplays().get(target.getDisplayId());
    }

    private AccessibilityWindowInfo windowAtCursor() {
        return windowAt(targetWindows(), (int)x, (int)y);
    }

    private static AccessibilityWindowInfo windowAt(List<AccessibilityWindowInfo> windows, int px, int py) {
        if (windows == null) return null;
        Region area = new Region();
        for (AccessibilityWindowInfo window : windows) {
            if (window.getType() == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue;
            window.getRegionInScreen(area);
            if (area.contains(px, py)) return window;
        }
        return null;
    }

    // Prefer native actions on conventional controls. Some external displays reject touch gestures.
    private boolean tap(AccessibilityWindowInfo window, float px, float py) {
        AccessibilityNodeInfo root = window == null ? null : window.getRoot();
        return (root != null && clickAtPoint(root, px, py, new Rect(), 0)) || tapGesture(px, py, null);
    }

    private boolean clickAtPoint(AccessibilityNodeInfo node, float px, float py, Rect bounds, int depth) {
        if (!node.isVisibleToUser() || depth > 64) return false;
        node.getBoundsInScreen(bounds);
        if (!bounds.contains((int)px, (int)py)) return false;
        for (int i = node.getChildCount() - 1; i >= 0; i--) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null && clickAtPoint(child, px, py, bounds, depth + 1)) return true;
        }
        // ACTION_CLICK focuses an EditText but carries no character position. Let the
        // editor hit-test the actual tap so wrapped lines and bidi text use its layout.
        if (node.isEditable() && node.isEnabled() && tapGesture(px, py, node)) return true;
        int action = AccessibilityNodeInfo.ACTION_CLICK;
        return node.isEnabled() && (node.getActions() & action) != 0 && node.performAction(action);
    }

    private AccessibilityNodeInfo editor() {
        List<AccessibilityWindowInfo> list = targetWindows();
        if (list == null) return null;
        for (AccessibilityWindowInfo window : list) {
            if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) {
                if (window.getType() == AccessibilityWindowInfo.TYPE_SYSTEM
                        && (window.isActive() || window.isFocused())) return null;
                continue;
            }
            AccessibilityNodeInfo root = window.getRoot();
            if (root == null) return null;
            AccessibilityNodeInfo node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            // Take only the top application. A covered editor could still report local focus.
            // findFocus may return a cached node after the editor changes its selection.
            if (node != null && node.getWindowId() == window.getId() && node.refresh()
                    && node.isFocused() && node.isEditable()
                    && node.isVisibleToUser() && node.isEnabled() && !node.isPassword()) return node;
            return null;
        }
        return null;
    }

    TextReplacement insertText(String text) { return replace(editor(), text, false); }
    public boolean backspace() { return replace(editor(), "", true) == TextReplacement.APPLIED; }

    public boolean enter() {
        AccessibilityNodeInfo node = editor();
        if (node == null) return false;
        AccessibilityAction enter = AccessibilityAction.ACTION_IME_ENTER;
        if (node.getActionList().contains(enter) && node.performAction(enter.getId())) return true;
        return node.isMultiLine() && replace(node, "\n", false) == TextReplacement.APPLIED;
    }

    private TextReplacement replace(AccessibilityNodeInfo node, String input, boolean delete) {
        if (node == null || input == null || !node.getActionList().contains(
                AccessibilityAction.ACTION_SET_TEXT)) return TextReplacement.UNAVAILABLE;
        CharSequence value = node.isShowingHintText() ? null : node.getText();
        String before = value == null ? "" : value.toString();
        int start = Math.min(node.getTextSelectionStart(), node.getTextSelectionEnd());
        int end = Math.max(node.getTextSelectionStart(), node.getTextSelectionEnd());
        if (before.isEmpty()) start = end = 0;
        if (start < 0 || end > before.length()) return TextReplacement.UNAVAILABLE;
        if (delete && start == end) {
            if (start == 0) return TextReplacement.APPLIED;
            // Accessibility offsets are UTF-16. Delete a user-perceived character,
            // including joined emoji, combining marks and regional-indicator pairs.
            BreakIterator chars = BreakIterator.getCharacterInstance(Locale.ROOT);
            chars.setText(before);
            if (!chars.isBoundary(end)) end = chars.following(end);
            start = chars.preceding(end);
        }
        return TextReplacement.apply(before, start, end, input, node.getMaxTextLength(),
                (after, caret) -> setText(node, after, caret));
    }

    private boolean setText(AccessibilityNodeInfo node, String after, int caret) {
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, after);
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false;
        Bundle selection = new Bundle();
        selection.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, caret);
        selection.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, caret);
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selection);
        return true;
    }

    private final class Cursor extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path shape = new Path();
        private final int[] origin = new int[2];

        Cursor(Context context) {
            super(context);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            shape.moveTo(0, 0);
            shape.lineTo(2, 23);
            shape.lineTo(8, 17);
            shape.lineTo(12, 25);
            shape.lineTo(16, 23);
            shape.lineTo(12, 15);
            shape.lineTo(21, 14);
            shape.close();
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override protected void onDraw(Canvas canvas) {
            getLocationOnScreen(origin);
            canvas.save();
            canvas.translate(x - origin[0], y - origin[1]);
            float density = getResources().getDisplayMetrics().density;
            canvas.scale(density, density);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.WHITE);
            canvas.drawPath(shape, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.6f);
            paint.setColor(Color.BLACK);
            canvas.drawPath(shape, paint);
            canvas.restore();
        }
    }
}
