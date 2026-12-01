package de.droiddrone.pc.gui;

import de.droiddrone.pc.map.TileCache;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.SwingUtilities;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25 (test day, AG-UI): zooming as a pilot does on the map - the wheel over a place keeps that place under the
 * mouse; the + and - keys and buttons then zoom on the map's middle. The map is never shown; the events go straight to
 * it (no mouse is moved).
 */
class MapZoomAnchorTest {
    private static double[] onEdt(java.util.function.Supplier<double[]> s) throws Exception {
        double[][] out = new double[1][];
        SwingUtilities.invokeAndWait(() -> out[0] = s.get());
        return out[0];
    }

    /** Until the smooth zoom has got where it goes. */
    private static void settle(MapView map) throws Exception {
        double last = Double.NaN;
        int same = 0;
        for (int i = 0; i < 300; i++) {
            Thread.sleep(30);
            double[] z = onEdt(() -> new double[]{map.zoom()});
            same = z[0] == last ? same + 1 : 0;
            if (same >= 5) return; // the same for 150 ms: the 15 ms steps are over
            last = z[0];
        }
        fail("the zoom never settled");
    }

    private static double metres(double[] a, double[] b) {
        double dy = (a[0] - b[0]) * 111_320, dx = (a[1] - b[1]) * 111_320 * Math.cos(Math.toRadians(a[0]));
        return Math.hypot(dx, dy);
    }

    @Test
    void theWheelZoomsOnTheMouseThePlusKeyOnTheMiddle(@TempDir Path dir) throws Exception {
        MapView map = new MapView(new TileCache(dir, "test", false));
        SwingUtilities.invokeAndWait(() -> {
            map.setSize(800, 600);
            map.centreOn(59.91, 10.75, 12);
        });
        double[] underMouse = onEdt(() -> map.toLatLon(700, 100));
        SwingUtilities.invokeAndWait(() -> map.dispatchEvent(new MouseWheelEvent(map, MouseEvent.MOUSE_WHEEL, System.currentTimeMillis(), 0,
                700, 100, 0, false, MouseWheelEvent.WHEEL_UNIT_SCROLL, 3, -1)));
        settle(map);
        double[] z = onEdt(() -> new double[]{map.zoom()});
        assertEquals(12.6, z[0], 0.01, "one notch of the wheel in");
        double px = de.droiddrone.pc.map.Mercator.metersPerPixel(59.91, z[0]); // a pixel, m
        assertTrue(metres(underMouse, onEdt(() -> map.toLatLon(700, 100))) < 2 * px, "the place under the mouse stays there");

        double[] middle = onEdt(() -> map.toLatLon(400, 300));
        SwingUtilities.invokeAndWait(() -> map.zoomBy(1)); // the + key, the + button
        settle(map);
        assertEquals(13.6, onEdt(() -> new double[]{map.zoom()})[0], 0.01);
        double off = metres(middle, onEdt(() -> map.toLatLon(400, 300))) / de.droiddrone.pc.map.Mercator.metersPerPixel(59.91, 13.6);
        assertTrue(off < 2, "the + key zooms on the middle, not where the wheel last turned: the middle moved " + Math.round(off) + " px");
    }
}
