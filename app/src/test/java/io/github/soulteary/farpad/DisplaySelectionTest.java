package io.github.soulteary.farpad;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

public final class DisplaySelectionTest {
    private static DisplaySelection.Screen screen(int id, String name, String product) {
        return new DisplaySelection.Screen(id, name, product);
    }

    private static void expect(int actual, int expected) {
        if (actual != expected) throw new AssertionError("Expected " + expected + ", got " + actual);
    }

    private static DisplaySelection restart(DisplaySelection selection) {
        return new DisplaySelection(selection.name, selection.product, selection.ambiguous);
    }

    @Test public void restoresTheChosenDisplayWhenUnambiguous() {
        DisplaySelection.Screen mac = screen(2, "scrcpy", null);
        DisplaySelection.Screen mi = screen(3, "Mi Monitor", "XMI/12");
        DisplaySelection.Screen newMac = screen(7, "scrcpy", null);
        DisplaySelection first = new DisplaySelection(null, null, false);
        expect(first.resolve(Arrays.asList(mac, mi), true), -1);
        expect(first.resolve(Collections.singletonList(mi), false), -1); // legacy saved ID only
        expect(first.resolve(Collections.singletonList(mi), true), mi.id);

        first.choose(mac);
        expect(first.resolve(Arrays.asList(mi, mac), true), mac.id);
        expect(first.resolve(Collections.singletonList(mi), true), -1);
        expect(restart(first).resolve(Collections.singletonList(mi), true), -1);
        expect(first.resolve(Arrays.asList(mi, newMac), true), newMac.id);
        expect(first.resolve(Collections.singletonList(screen(mac.id, mi.name, mi.product)), true), -1);

        DisplaySelection.Screen otherMac = screen(9, "scrcpy", null);
        expect(first.resolve(Arrays.asList(otherMac, newMac), true), -1);
        expect(first.resolve(Collections.singletonList(otherMac), true), -1);
        first.choose(newMac);
        expect(first.resolve(Arrays.asList(otherMac, newMac), true), newMac.id);
        expect(restart(first).resolve(Collections.singletonList(otherMac), true), -1);
        expect(first.resolve(Collections.singletonList(otherMac), true), -1);

        first.choose(mi);
        DisplaySelection.Screen otherModel = screen(4, mi.name, "DEL/10");
        DisplaySelection.Screen newMi = screen(6, mi.name, mi.product);
        expect(restart(first).resolve(Arrays.asList(otherModel, newMi, mac), true), newMi.id);
        expect(restart(first).resolve(Collections.singletonList(otherModel), true), -1);
        expect(restart(first).resolve(Collections.singletonList(screen(mi.id, mi.name, null)), true), -1);
        expect(restart(first).resolve(Arrays.asList(newMi, screen(8, mi.name, mi.product)), true), -1);
    }
}
