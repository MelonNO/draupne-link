package de.droiddrone.pc.gui;

import de.droiddrone.pc.map.TileCache;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JSeparator;
import java.awt.Component;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-24, the pilot: the map's right-click without "Follow drone", "Centre on launch point", "Fit whole flight",
 * "Download this view offline" - and a drone's without "Overwatch clips"; VIEW says it is the small screen view.
 */
class MapMenuTest {
    @TempDir
    Path dir;

    private static List<String> texts(JPopupMenu m) {
        List<String> out = new ArrayList<>();
        for (Component c : m.getComponents()) if (c instanceof JMenuItem i) out.add(i.getText());
        return out;
    }

    @Test
    void theRemovedItemsAreGoneAndTheMenuEndsOnAnItem() {
        MapView map = new MapView(new TileCache(dir, "test", false));
        map.setSize(400, 300);
        map.centreOn(61.1859, 11.3738, 15);
        map.setOnClips(name -> { });
        map.setNetDrones(List.of(new MapView.NetDrone("MobileLima", 61.1859, 11.3738, "IDLE", MapView.Kind.OVERWATCH, false, null)), (n, b) -> { });
        for (int[] at : new int[][]{{200, 150}, {20, 20}}) { // on the drone, and on empty map
            JPopupMenu m = map.menu(at[0], at[1]);
            List<String> t = texts(m);
            for (String gone : List.of("Follow drone", "Centre on launch point", "Fit whole flight", "Download this view offline...")) {
                assertFalse(t.contains(gone), gone + " still offered: " + t);
            }
            assertTrue(t.stream().noneMatch(s -> s.startsWith("Overwatch clips")), "no clips on a drone's menu: " + t);
            if (m.getComponentCount() > 0) {
                assertFalse(m.getComponent(m.getComponentCount() - 1) instanceof JSeparator, "no line at the bottom");
            }
        }
    }

    @Test
    void viewSaysItIsTheSmallCameraView() {
        assertTrue(FleetOps.SMALL_VIEW.startsWith("SMALL CAMERA VIEW"));
    }
}
