package io.github.soulteary.farpad;

import java.util.List;
import java.util.Objects;

/** Keeps the last target across connections. Display IDs only identify a live connection. */
final class DisplaySelection {
    static final int NONE = -1;

    static final class Screen {
        final int id;
        final String name, product;

        Screen(int id, String name, String product) {
            this.id = id;
            this.name = name;
            this.product = product;
        }
    }

    String name, product;
    boolean ambiguous;
    int confirmedId = NONE;

    DisplaySelection(String name, String product, boolean ambiguous) {
        this.name = name;
        this.product = product;
        this.ambiguous = ambiguous;
    }

    void choose(Screen screen) {
        name = screen.name;
        product = screen.product;
        ambiguous = false;
        confirmedId = screen.id;
    }

    int resolve(List<Screen> screens, boolean allowFirstSingle) {
        if (name == null && allowFirstSingle && screens.size() == 1) {
            Screen only = screens.get(0);
            name = only.name;
            product = only.product;
        }
        int count = 0, match = NONE;
        boolean confirmedPresent = false;
        for (Screen screen : screens) {
            if (!Objects.equals(name, screen.name)
                    || (product != null && !product.equals(screen.product))) continue;
            count++;
            match = screen.id;
            if (screen.id == confirmedId) confirmedPresent = true;
        }
        // Once identical targets have coexisted, removing one cannot identify the survivor.
        if (count > 1) ambiguous = true;
        if (confirmedPresent) return confirmedId;
        confirmedId = NONE;
        return count == 1 && !ambiguous && name != null && !name.isEmpty() ? match : NONE;
    }
}
