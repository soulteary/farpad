package io.github.soulteary.farpad;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** Tracks a requested desktop, including one Android recreated on the controller's saved screen. */
final class DesktopRecovery {
    static final DesktopRecovery current = new DesktopRecovery();
    private DisplaySelection.Screen requested;
    private final Map<Integer, DisplaySelection.Screen> visible = new HashMap<>();
    private DisplaySelection.Screen savedTarget;
    private boolean canAdopt = true;
    private boolean waiting;
    private int lastHomeWindow = -1;

    void launched(DisplaySelection.Screen screen) {
        canAdopt = false;
        savedTarget = null;
        requested = screen;
        waiting = false;
    }

    void selectedForRestore(DisplaySelection.Screen target) {
        if (!canAdopt) return;
        savedTarget = target;
        adoptVisibleDesktop();
    }

    void shown(DisplaySelection.Screen screen) {
        visible.put(screen.id, screen);
        adoptVisibleDesktop();
    }

    private void adoptVisibleDesktop() {
        // Either activity can resume first after process death or an in-place package upgrade.
        if (!canAdopt || savedTarget == null) return;
        DisplaySelection.Screen desktop = visible.get(savedTarget.id);
        if (desktop != null && savedTarget.name != null && !savedTarget.name.isEmpty()
                && savedTarget.name.equals(desktop.name) && Objects.equals(savedTarget.product, desktop.product)) {
            launched(savedTarget);
        }
    }

    void hidden(int id) {
        visible.remove(id);
    }

    void closed(int id) {
        if (requested != null && requested.id == id) clear();
        hidden(id);
    }

    boolean lost(int id) {
        boolean seen = requested != null && requested.id == id && visible.containsKey(id);
        if (seen) {
            waiting = true;
            lastHomeWindow = -1;
        }
        hidden(id);
        return seen;
    }

    void clear() {
        canAdopt = false;
        savedTarget = null;
        requested = null;
        waiting = false;
        lastHomeWindow = -1;
    }

    boolean waiting() { return waiting; }

    boolean stableHome(int window) {
        boolean stable = waiting && window >= 0 && lastHomeWindow == window;
        lastHomeWindow = window;
        return stable;
    }

    boolean finish(boolean displayClear) {
        boolean open = waiting && displayClear;
        clear();
        return open;
    }

    boolean reconnects(DisplaySelection.Screen screen, boolean ambiguous) {
        return waiting && !ambiguous && screen != null && screen.id != requested.id
                && requested.name != null && !requested.name.isEmpty()
                && requested.name.equals(screen.name) && Objects.equals(requested.product, screen.product);
    }
}
