package de.droiddrone.pc.gui;

import de.droiddrone.pc.map.Coordinates;
import de.droiddrone.pc.map.Elevation;
import de.droiddrone.pc.map.MapGraphics;
import de.droiddrone.pc.map.Pins;
import de.droiddrone.pc.map.TileCache;
import de.droiddrone.pc.map.TileSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JLabel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25 (test day, AG-UI): MAP TOOLS' GO TO as the pilot uses it - a position typed, GO; one that can't be read
 * says so and asks again. The window is never shown; the dialogs are answered by the test.
 */
class MapGoToTest {
    @AfterEach
    void noAnswers() {
        Dialogs.testAnswers = null;
    }

    private static <T extends Component> T find(Component c, Class<T> type) {
        if (type.isInstance(c)) return type.cast(c);
        if (c instanceof Container k) for (Component x : k.getComponents()) {
            T t = find(x, type);
            if (t != null) return t;
        }
        return null;
    }

    private static List<JLabel> labels(Component c, List<JLabel> out) {
        if (c instanceof JLabel l) out.add(l);
        if (c instanceof Container k) for (Component x : k.getComponents()) labels(x, out);
        return out;
    }

    @Test
    void anUnreadableGridSaysSoAndAReadableOneGoesThere(@TempDir Path dir) throws Exception {
        SwingUtilities.invokeAndWait(Theme::install);
        List<String> typed = new ArrayList<>(List.of("0V NM 97254 42617", "32V NM 97254 42617"));
        List<String> hints = new ArrayList<>();
        Dialogs.testAnswers = (message, title) -> {
            if (!(message instanceof Container box) || !"Go to position".equals(title)) return null;
            for (JLabel l : labels(box, new ArrayList<>())) hints.add(l.getText());
            if (typed.isEmpty()) return "Cancel";
            find(box, JTextField.class).setText(typed.remove(0));
            return "Go";
        };
        MapWindow[] w = new MapWindow[1];
        javax.swing.JFrame owner = new javax.swing.JFrame(); // never shown
        try {
            SwingUtilities.invokeAndWait(() -> w[0] = new MapWindow(owner, new TileCache(dir.resolve("tiles"), "test", false), new Elevation("test", false),
                    new Pins(dir.resolve("pins.txt")), new MapGraphics(dir.resolve("graphics.kml")), TileSource.KARTVERKET_TOPO,
                    Coordinates.Format.MGRS, null, m -> { }, s -> { }, f -> { }, () -> { }));
            java.lang.reflect.Field f = MapWindow.class.getDeclaredField("tools");
            f.setAccessible(true);
            MapToolsPanel tools = (MapToolsPanel) f.get(w[0]);
            SwingUtilities.invokeAndWait(() -> tools.goTo.doClick());
            assertTrue(typed.isEmpty(), "asked again after the unreadable one, and the second was read");
            assertTrue(hints.stream().anyMatch(h -> h.startsWith("Unreadable position")), "the unreadable one was said: " + hints);
            double[] want = Coordinates.parse("32V NM 97254 42617");
            double[] centre = w[0].map().toLatLon(w[0].map().getWidth() / 2, w[0].map().getHeight() / 2);
            assertEquals(want[0], centre[0], 1e-3, "the map went there");
            assertEquals(want[1], centre[1], 1e-3);
        } finally {
            SwingUtilities.invokeAndWait(() -> {
                if (w[0] != null) w[0].dispose();
                owner.dispose();
            });
        }
    }
}
