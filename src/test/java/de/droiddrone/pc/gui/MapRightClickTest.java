package de.droiddrone.pc.gui;

import de.droiddrone.pc.map.Coordinates;
import de.droiddrone.pc.map.Pins;
import de.droiddrone.pc.map.TileCache;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import java.awt.Component;
import java.awt.geom.Point2D;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25 (test day, AG-UI): the map's right-click as the pilot uses it - the clicked place's grid in the format
 * chosen, a pin added there, its own items on it, renamed, removed. The map is never shown; the dialogs are answered by
 * the test. "Copy ..." is never pressed here: the clipboard is the pilot's.
 */
class MapRightClickTest {
    @TempDir
    Path dir;

    @AfterEach
    void noAnswers() {
        Dialogs.testAnswers = null;
    }

    private static List<JMenuItem> items(JPopupMenu m) {
        List<JMenuItem> out = new ArrayList<>();
        for (Component c : m.getComponents()) if (c instanceof JMenuItem i) out.add(i);
        return out;
    }

    private static JMenuItem item(JPopupMenu m, String start) {
        for (JMenuItem i : items(m)) if (i.getText().startsWith(start)) return i;
        List<String> t = new ArrayList<>();
        for (JMenuItem i : items(m)) t.add(i.getText());
        return fail("no item " + start + "... in " + t);
    }

    @Test
    void aPinIsAddedWhereClickedAndItsOwnItemsWorkOnIt() {
        Pins pins = new Pins(dir.resolve("pins.txt"));
        MapView map = new MapView(new TileCache(dir.resolve("tiles"), "test", false));
        map.setSize(800, 600);
        map.centreOn(61.1859, 11.3738, 15);
        map.setPins(pins);
        Coordinates.Format[] format = {Coordinates.Format.MGRS};
        map.setCoordinateFormat(() -> format[0]);

        double[] at = map.toLatLon(250, 180);
        JPopupMenu m = map.menu(250, 180);
        assertEquals("Copy grid (" + Coordinates.format(Coordinates.Format.MGRS, at[0], at[1]) + ")", item(m, "Copy grid").getText(),
                "the clicked place's grid, as the map writes it");
        format[0] = Coordinates.Format.DECIMAL;
        assertEquals("Copy grid (" + Coordinates.format(Coordinates.Format.DECIMAL, at[0], at[1]) + ")", item(map.menu(250, 180), "Copy grid").getText(),
                "in the format the pilot chose");

        List<String> asked = new ArrayList<>();
        Dialogs.testAnswers = (message, title) -> {
            asked.add(title);
            return title.equals("Add pin") ? "  " : "Bridge"; // ADD: no name typed (the next free one); RENAME: Bridge
        };
        item(m, "Add pin here").doClick();
        assertEquals(List.of("Add pin"), asked);
        assertEquals(1, pins.list().size());
        Pins.Pin p = pins.list().get(0);
        assertFalse(p.name().isBlank(), "a pin without a name typed gets the next free one");
        assertEquals(at[0], p.lat(), 1e-9, "where it was clicked");
        assertEquals(at[1], p.lon(), 1e-9);

        Point2D s = map.projection().toScreen(p.lat(), p.lon());
        JPopupMenu onPin = map.menu((int) Math.round(s.getX()) + 3, (int) Math.round(s.getY()) - 2);
        assertNotNull(item(onPin, "Copy " + p.name() + " ("));
        assertTrue(items(onPin).stream().noneMatch(i -> i.getText().startsWith("Add pin here")), "on a pin: its own items, no ADD");
        item(onPin, "Rename " + p.name()).doClick();
        assertEquals("Bridge", pins.list().get(0).name());
        item(map.menu((int) Math.round(s.getX()), (int) Math.round(s.getY())), "Remove Bridge").doClick();
        assertTrue(pins.list().isEmpty(), "removed");
        assertTrue(new Pins(dir.resolve("pins.txt")).list().isEmpty(), "and so in its file");
    }
}
