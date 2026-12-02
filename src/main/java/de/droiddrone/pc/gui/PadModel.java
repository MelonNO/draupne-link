package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.PadState;

import java.awt.Graphics2D;

/** The pilot's Xbox pad as a 3D model (filled in next); null from {@link #loaded()} until then: the drawn pad. */
final class PadModel {
    private PadModel() {
    }

    static PadModel loaded() {
        return null;
    }

    void paint(Graphics2D g, int x, int y, int w, int h, PadState s) {
    }
}
