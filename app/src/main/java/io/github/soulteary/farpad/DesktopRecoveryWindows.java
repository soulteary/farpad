package io.github.soulteary.farpad;

import android.content.Context;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.util.SparseArray;
import android.util.Log;
import android.util.SparseBooleanArray;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Checks the new display before a reconnect can bring an activity to the front. */
final class DesktopRecoveryWindows {
    enum State { CLEAR, OCCUPIED, UNKNOWN }
    private static final int UNCONFIRMED = -1, BUSY = -2;
    private static final Map<String, Set<String>> homes = new HashMap<>();
    private static final SparseArray<String> homeWindows = new SparseArray<>();
    private static final SparseBooleanArray occupiedDisplays = new SparseBooleanArray();
    private static boolean queried;

    static void reset() {
        queried = false;
        homes.clear();
        homeWindows.clear();
        occupiedDisplays.clear();
    }

    private static void readHomes(Context context) {
        if (queried) return;
        queried = true;
        for (String category : new String[] {Intent.CATEGORY_SECONDARY_HOME, Intent.CATEGORY_HOME}) {
            Intent intent = new Intent(Intent.ACTION_MAIN).addCategory(category);
            for (ResolveInfo item : context.getPackageManager().queryIntentActivities(intent, 0)) {
                ActivityInfo info = item.activityInfo;
                Set<String> classes = homes.computeIfAbsent(info.packageName, key -> new HashSet<>());
                classes.add(info.name);
                if (info.targetActivity != null) classes.add(info.targetActivity);
            }
        }
    }

    static void observe(Context context, AccessibilityEvent event) {
        if (!DesktopRecovery.current.waiting() || event == null) return;
        int id = event.getWindowId();
        if (event.getEventType() == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            if ((event.getWindowChanges() & AccessibilityEvent.WINDOWS_CHANGE_REMOVED) != 0) homeWindows.remove(id);
        } else if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (event.getPackageName() == null || event.getClassName() == null) return;
            readHomes(context);
            String pkg = event.getPackageName().toString();
            Set<String> classes = homes.get(pkg);
            String className = event.getClassName().toString();
            if (classes != null && classes.contains(className)) {
                if (id >= 0) {
                    homeWindows.put(id, pkg);
                    Log.i("FarPad", "Reconnect observed HOME activity on window " + id);
                }
                return;
            }
            if (className.startsWith("android.widget.") || className.startsWith("android.view.")) {
                if (!pkg.equals(homeWindows.get(id))) homeWindows.remove(id);
                return;
            }
            homeWindows.remove(id);
            if (Build.VERSION.SDK_INT >= 33 && event.getDisplayId() > Display.DEFAULT_DISPLAY) {
                try {
                    context.getPackageManager().getActivityInfo(new ComponentName(pkg, className), 0);
                    occupiedDisplays.put(event.getDisplayId(), true);
                    Log.i("FarPad", "Reconnect observed non-HOME activity on display " + event.getDisplayId());
                } catch (PackageManager.NameNotFoundException | SecurityException ignored) {
                    // A window event can describe a view or a system decoration, too.
                }
            }
        }
    }

    static State inspect(DeskService service, int displayId) {
        int window = verifiedHome(service, displayId);
        boolean stable = DesktopRecovery.current.stableHome(window);
        if (window == BUSY) return State.OCCUPIED;
        return stable ? State.CLEAR : State.UNKNOWN;
    }

    private static int verifiedHome(DeskService service, int displayId) {
        if (occupiedDisplays.get(displayId)) return BUSY;
        if (service == null) return UNCONFIRMED;
        List<AccessibilityWindowInfo> windows;
        try {
            windows = service.getWindowsOnAllDisplays().get(displayId);
        } catch (SecurityException | IllegalStateException e) {
            return UNCONFIRMED;
        }
        if (windows == null || windows.isEmpty()) return UNCONFIRMED;
        readHomes(service);
        boolean unknown = false;
        int homeWindow = UNCONFIRMED;
        for (AccessibilityWindowInfo window : windows) {
            switch (window.getType()) {
                case AccessibilityWindowInfo.TYPE_APPLICATION:
                    AccessibilityNodeInfo root = window.getRoot();
                    if (root == null || root.getPackageName() == null) {
                        unknown = true;
                    } else {
                        String pkg = root.getPackageName().toString();
                        if (!homes.containsKey(pkg)) return BUSY;
                        // A launcher package can also contain settings and other normal activities.
                        if (!pkg.equals(homeWindows.get(window.getId()))) {
                            Log.i("FarPad", "Reconnect HOME package has unconfirmed activity on window " + window.getId());
                            unknown = true;
                        } else homeWindow = window.getId();
                    }
                    break;
                case AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY:
                case AccessibilityWindowInfo.TYPE_MAGNIFICATION_OVERLAY:
                    break;
                case AccessibilityWindowInfo.TYPE_SYSTEM:
                    if (window.isFocused() || window.isActive()) return BUSY;
                    break;
                default:
                    return BUSY;
            }
        }
        return unknown ? UNCONFIRMED : homeWindow;
    }
}
