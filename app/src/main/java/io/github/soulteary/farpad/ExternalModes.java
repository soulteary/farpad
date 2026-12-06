package io.github.soulteary.farpad;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;

import java.util.ArrayList;
import java.util.Objects;

/** Preferences are per display name. Runtime mode IDs belong only to the current connection. */
final class ExternalModes {
    private static Session selected;
    private static final ArrayList<Runnable> windows = new ArrayList<>();

    static Session select(Context context, Display display) {
        if (!DeskService.eligible(display)) {
            if (selected != null) removed(selected.displayId);
            return null;
        }
        if (selected == null || !selected.matches(display)) {
            if (selected != null) selected.manager.unregisterDisplayListener(selected);
            selected = new Session(context.getApplicationContext(), display);
            selected.manager.registerDisplayListener(selected, new Handler(Looper.getMainLooper()));
            updateWindows();
        } else {
            selected.resolve(display);
        }
        return selected;
    }

    static void removed(int id) {
        if (selected == null || selected.displayId != id) return;
        selected.manager.unregisterDisplayListener(selected);
        selected = null;
        updateWindows();
    }

    static int preferredMode(Display display) {
        return selected != null && DeskService.eligible(display) && selected.matches(display)
                ? selected.requestedModeId() : 0;
    }

    static void watch(Runnable window) { windows.add(window); }
    static void unwatch(Runnable window) { windows.remove(window); }

    private static void updateWindows() {
        for (Runnable window : new ArrayList<>(windows)) window.run();
    }

    private static final class Choice {
        static final Choice FLUID = new Choice(0, 0, 0), SYSTEM = new Choice(0, 0, 0);
        final int width, height;
        final float hz;

        Choice(int width, int height, float hz) {
            this.width = width;
            this.height = height;
            this.hz = hz;
        }

        static Choice read(String line) {
            if ("system".equals(line)) return SYSTEM;
            if (line == null || line.equals("fluid")) return FLUID;
            String[] parts = line.split("\\s+");
            if (parts.length == 3) {
                try {
                    int width = Integer.parseInt(parts[0]);
                    int height = Integer.parseInt(parts[1]);
                    float hz = Float.parseFloat(parts[2]);
                    if (width > 0 && height > 0 && Float.isFinite(hz) && hz > 0) {
                        return new Choice(width, height, hz);
                    }
                } catch (NumberFormatException ignored) {
                    // A malformed profile uses the same policy as a new display.
                }
            }
            return FLUID;
        }

        String record() {
            if (this == FLUID) return "fluid";
            if (this == SYSTEM) return "system";
            return width + " " + height + " " + hz;
        }

        int manualId(Display.Mode[] supported, int current, int pickedId) {
            int manual = 0;
            float nearest = Float.POSITIVE_INFINITY;
            for (Display.Mode mode : supported) {
                if (mode.getPhysicalWidth() != width || mode.getPhysicalHeight() != height) continue;
                float difference = Math.abs(mode.getRefreshRate() - hz);
                if (difference == 0 && mode.getModeId() == pickedId) return pickedId;
                if (difference <= 0.001f && (difference < nearest
                        || (difference == nearest && mode.getModeId() == current))) {
                    nearest = difference;
                    manual = mode.getModeId();
                }
            }
            return manual;
        }

        static int fluidId(Display.Mode[] supported, int current) {
            float fastest = 0;
            for (Display.Mode mode : supported) {
                float rate = mode.getRefreshRate();
                if (Float.isFinite(rate)) fastest = Math.max(fastest, rate);
            }
            // Compare against the maximum, so chains of near-ties cannot depend on enumeration order.
            long largest = 0;
            int best = 0;
            for (Display.Mode mode : supported) {
                float rate = mode.getRefreshRate();
                if (!Float.isFinite(rate) || rate <= 0 || fastest - rate > 0.01f) continue;
                long area = (long) mode.getPhysicalWidth() * mode.getPhysicalHeight();
                if (area > largest || (area == largest && mode.getModeId() == current)) {
                    largest = area;
                    best = mode.getModeId();
                }
            }
            return best;
        }
    }

    static final class Session implements DisplayManager.DisplayListener {
        private final DisplayManager manager;
        private final int displayId;
        private final String name;
        private final DisplayModeFile file;
        private Choice choice;
        private int desiredId, pickedId;
        private boolean fluid;

        private Session(Context app, Display display) {
            manager = app.getSystemService(DisplayManager.class);
            displayId = display.getDisplayId();
            name = display.getName();
            file = new DisplayModeFile(app, name);
            choice = Choice.read(file.read());
            resolve(display);
        }

        private boolean matches(Display display) {
            return displayId == display.getDisplayId() && Objects.equals(name, display.getName());
        }

        int requestedModeId() { return this == selected ? desiredId : 0; }
        boolean stillConnectedTo(int id) { return this == selected && displayId == id; }
        boolean isFluid() { return fluid; }
        boolean requestFluid() { return change(Choice.FLUID, null); }

        boolean request(Display.Mode mode) {
            Choice next = mode == null ? Choice.SYSTEM
                    : new Choice(mode.getPhysicalWidth(), mode.getPhysicalHeight(), mode.getRefreshRate());
            return change(next, mode);
        }

        private boolean change(Choice next, Display.Mode fromDialog) {
            if (this != selected) return false;
            Display display = manager.getDisplay(displayId);
            if (!DeskService.eligible(display) || !matches(display)) return false;
            if (fromDialog != null) {
                boolean found = false;
                for (Display.Mode mode : display.getSupportedModes()) {
                    if (mode.getModeId() == fromDialog.getModeId()
                            && mode.getPhysicalWidth() == next.width && mode.getPhysicalHeight() == next.height
                            && Float.compare(mode.getRefreshRate(), next.hz) == 0) {
                        found = true;
                        break;
                    }
                }
                if (!found) return false;
            }
            if (!next.record().equals(choice.record()) && !file.write(next.record())) return false;
            choice = next;
            pickedId = fromDialog == null ? 0 : fromDialog.getModeId();
            resolve(display);
            return true;
        }

        private void resolve(Display display) {
            int id = 0;
            fluid = false;
            if (choice != Choice.SYSTEM) {
                Display.Mode[] supported = display.getSupportedModes();
                int current = display.getMode().getModeId();
                if (choice != Choice.FLUID) id = choice.manualId(supported, current, pickedId);
                if (id == 0) {
                    fluid = true;
                    id = Choice.fluidId(supported, current);
                }
            }
            if (id != desiredId) {
                desiredId = id;
                if (this == selected) updateWindows();
            }
        }

        @Override public void onDisplayRemoved(int id) {
            if (this == selected) removed(id);
        }

        @Override public void onDisplayChanged(int id) {
            if (this != selected || id != displayId) return;
            Display display = manager.getDisplay(id);
            if (DeskService.eligible(display) && matches(display)) resolve(display);
            else removed(id);
        }

        @Override public void onDisplayAdded(int id) {}
    }
}
