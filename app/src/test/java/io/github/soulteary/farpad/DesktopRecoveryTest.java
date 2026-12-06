package io.github.soulteary.farpad;

import org.junit.Test;

public final class DesktopRecoveryTest {
    private static void check(boolean condition, String test) {
        if (!condition) throw new AssertionError(test);
    }

    @Test public void reopensOnlyKnownDesktopsOnAnIdleReplacement() {
        DisplaySelection.Screen mac = new DisplaySelection.Screen(26, "scrcpy", null);
        DisplaySelection.Screen next = new DisplaySelection.Screen(27, "scrcpy", null);
        DisplaySelection.Screen mi = new DisplaySelection.Screen(3, "Mi Monitor", "XMI/12");
        DesktopRecovery state = new DesktopRecovery();
        state.shown(mac);
        check(!state.lost(mac.id), "a desktop never requested here cannot arm recovery");
        state.launched(mac);
        check(!state.lost(mac.id), "the requested desktop must actually have appeared");
        state.shown(mac);
        check(!state.lost(mi.id), "removing another display has no effect");
        check(state.lost(mac.id), "visible requested desktop was disconnected");
        check(!state.reconnects(mi, false), "unrelated screen");
        check(!state.reconnects(mac, false), "same connection ID");
        check(!state.reconnects(new DisplaySelection.Screen(27, mac.name, "DEL/15"), false), "different product");
        check(!state.reconnects(next, true), "ambiguous identity");
        check(!state.stableHome(-1), "cursor or system bars alone cannot establish HOME");
        check(!state.stableHome(90) && !state.stableHome(91), "first or changed HOME is not stable");
        check(!state.stableHome(-1) && !state.stableHome(91), "an unknown window sample interrupts confirmation");
        check(state.stableHome(91), "two consecutive observations of the same HOME");
        check(state.reconnects(next, false) && state.finish(true), "single matching replacement and free desktop");
        check(!state.finish(true), "one launch for this disconnect");
        state.launched(next);
        state.shown(next);
        state.hidden(next.id);
        check(!state.lost(next.id), "desktop underneath another app");
        state.shown(next);
        state.closed(next.id);
        check(!state.lost(next.id), "user closed desktop");
        state.launched(next);
        state.shown(next);
        state.lost(next.id);
        check(!state.finish(false) && !state.finish(true), "occupied or unverifiable display consumes request");
        state.launched(next);
        state.shown(next);
        state.lost(next.id);
        state.clear();
        check(!state.reconnects(mac, false), "manual switch or controller leaving foreground cancels recovery");
    }

    @Test public void restoresOnlyTheSelectedVisibleDesktopAfterProcessRestart() {
        DisplaySelection.Screen mac = new DisplaySelection.Screen(26, "scrcpy", null);
        DisplaySelection.Screen next = new DisplaySelection.Screen(27, "scrcpy", null);
        DisplaySelection.Screen mi = new DisplaySelection.Screen(3, "Mi Monitor", "XMI/12");
        DesktopRecovery controllerFirst = new DesktopRecovery();
        controllerFirst.selectedForRestore(mac);
        controllerFirst.shown(mac);
        check(controllerFirst.lost(mac.id) && controllerFirst.reconnects(next, false),
                "controller resumed before Android restored the desktop");

        DesktopRecovery desktopFirst = new DesktopRecovery();
        desktopFirst.shown(mac);
        desktopFirst.shown(mi);
        desktopFirst.selectedForRestore(mac);
        check(!desktopFirst.lost(mi.id) && desktopFirst.lost(mac.id) && desktopFirst.reconnects(next, false),
                "desktop resumed before controller, with an unrelated visible desktop");

        DesktopRecovery mismatched = new DesktopRecovery();
        mismatched.shown(mac);
        mismatched.selectedForRestore(mi);
        check(!mismatched.lost(mac.id), "visible desktop was on the wrong screen");
        mismatched.shown(new DisplaySelection.Screen(mi.id, mi.name, "DEL/10"));
        check(!mismatched.lost(mi.id), "reused ID and name with different product");

        DesktopRecovery inactive = new DesktopRecovery();
        inactive.selectedForRestore(mac);
        inactive.selectedForRestore(null); // controller paused, target ambiguous, or no live display
        inactive.shown(mac);
        check(!inactive.lost(mac.id), "no unique foreground target to confirm");
        inactive.shown(mac);
        inactive.closed(mac.id);
        inactive.selectedForRestore(mac);
        check(!inactive.lost(mac.id), "desk closed before the controller resumed");

        DesktopRecovery userSwitch = new DesktopRecovery();
        userSwitch.shown(mac);
        userSwitch.clear();
        userSwitch.selectedForRestore(mac);
        check(!userSwitch.lost(mac.id), "manual switch cannot re-arm startup adoption");
    }
}
