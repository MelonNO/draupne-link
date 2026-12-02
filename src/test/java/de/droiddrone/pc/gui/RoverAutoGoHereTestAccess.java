package de.droiddrone.pc.gui;

import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;

/** Tests: every component under a container. */
final class RoverAutoGoHereTestAccess {
    private RoverAutoGoHereTestAccess() {
    }

    static List<Component> all(Container root) {
        List<Component> out = new ArrayList<>();
        if (root == null) return out;
        for (Component c : root.getComponents()) {
            out.add(c);
            if (c instanceof Container k) out.addAll(all(k));
        }
        return out;
    }
}
