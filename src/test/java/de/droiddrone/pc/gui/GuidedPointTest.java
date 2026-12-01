package de.droiddrone.pc.gui;

import de.droiddrone.pc.map.TileCache;
import de.droiddrone.pc.setup.ardu.FakeArduPilot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import java.awt.Component;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-24, the pilot: "It must be possible to right click on the map and set a guided point. if its the first time
 * make the guided point height pop up. also add the posibility to change the guided point height when flying to".
 */
class GuidedPointTest {
    @TempDir
    Path dir;

    @Test
    void theCommandGoesToTheDronesOwnSystemAsAGuidedRepositionOverHome() {
        FakeArduPilot fc = new FakeArduPilot();
        fc.sysId = 64; // a lab drone: not system 1 - the first frames went to 1 and were ignored
        try {
            assertNull(GuidedPoint.send(fc, 61.1859, 11.3738, 60), "accepted");
            com.MAVLink.common.msg_command_int c = fc.commandInts.get(fc.commandInts.size() - 1);
            assertEquals(GuidedPoint.MAV_CMD_DO_REPOSITION, c.command);
            assertEquals(64, c.target_system, "to the drone's own id, read from its heartbeat first");
            assertEquals(GuidedPoint.FRAME_RELATIVE_ALT, c.frame, "height over home");
            assertEquals(60f, c.z, 1e-3);
            assertEquals(GuidedPoint.CHANGE_TO_GUIDED, Math.round(c.param2), "change to GUIDED");
            assertEquals(Math.round(61.1859 * 1e7), c.x);
            assertEquals(Math.round(11.3738 * 1e7), c.y);
        } finally {
            fc.close();
        }
    }

    @Test
    void aRefusalIsSaid() {
        FakeArduPilot fc = new FakeArduPilot();
        fc.results.put(GuidedPoint.MAV_CMD_DO_REPOSITION, 4); // MAV_RESULT_FAILED
        try {
            assertEquals("ArduPilot refused (4)", GuidedPoint.send(fc, 61.18, 11.37, 40));
        } finally {
            fc.close();
        }
    }

    @Test
    void heightsTypedAreTakenInsideTheLimitsOnly() {
        assertEquals(60.0, GuidedPoint.parseHeight(" 60 "));
        assertEquals(42.5, GuidedPoint.parseHeight("42,5"));
        assertEquals(55.0, GuidedPoint.parseHeight("55 m"));
        assertNull(GuidedPoint.parseHeight("3"), "under the limit: asked again (G5), not 10 m");
        assertNull(GuidedPoint.parseHeight("9000"), "over it: asked again, not 500 m");
        assertNull(GuidedPoint.parseHeight("high"));
        assertNull(GuidedPoint.parseHeight(""));
        assertNull(GuidedPoint.parseHeight(null));
        assertEquals("Guided point height, m above home (10-500):", GuidedPoint.question(null));
        assertEquals("\"600\" not taken. Guided point height, m above home (10-500):", GuidedPoint.question(" 600"));
        assertEquals(37, GuidedPoint.suggested(36.6));
        assertEquals(GuidedPoint.MIN_HEIGHT_M, GuidedPoint.suggested(2));
        assertEquals(40, GuidedPoint.suggested(Double.NaN), "its height not known: the floor's 40 m");
        assertEquals("GUIDED HEIGHT: 60 M...", GuidedPoint.heightItem(59.6));
        assertEquals("GUIDED HEIGHT...", GuidedPoint.heightItem(Double.NaN), "none kept yet");
    }

    /**
     * G5 (review 2026-11-25): "1,000" and "1.000" went to 10 m, "-20" to 10 m, "600" to 500 m, "40f" and "0x1p6" were
     * taken - a height the pilot never typed. Now only digits with at most one decimal mark, inside the limits.
     */
    @Test
    void aHeightNotTypedPlainlyOrOutOfRangeIsNotTaken() {
        for (String t : new String[]{"1,000", "1.000", "-20", "600", "3", "9000", "40f", "40d", "0x1p6", "1e2", "4 0", "+40", "40..5",
                "1,5,0", "40.", ".5", "NaN", "Infinity"}) {
            assertNull(GuidedPoint.parseHeight(t), t);
        }
        assertEquals(60.0, GuidedPoint.parseHeight(" 60 "));
        assertEquals(42.5, GuidedPoint.parseHeight("42,5"));
        assertEquals(42.5, GuidedPoint.parseHeight("42.5"));
        assertEquals(55.0, GuidedPoint.parseHeight("55 m"));
        assertEquals(55.0, GuidedPoint.parseHeight("55M"));
        assertEquals(GuidedPoint.MIN_HEIGHT_M, GuidedPoint.parseHeight("10"));
        assertEquals(GuidedPoint.MAX_HEIGHT_M, GuidedPoint.parseHeight("500"));
    }

    /**
     * G4 (review 2026-11-25): GO LOOK and DISCARD LEAD's hold are DO_REPOSITIONs in GUIDED too - the drone stayed in
     * GUIDED, so the old point stood: its marker stayed, and GUIDED HEIGHT sent the drone back to it.
     */
    @Test
    void anotherPlaceSentToTheDroneForgetsThePoint() {
        GuidedPoint.Kept kept = new GuidedPoint.Kept();
        Object link = new Object(), other = new Object();
        GuidedPoint.Point p = new GuidedPoint.Point(61.18, 11.37, 60, 1000);
        kept.sent(p, link);
        assertSame(p, kept.now(link, de.droiddrone.pc.ArduModes.GUIDED, 60_000));
        kept.otherSent(other); // another drone's: this one's point stands
        assertSame(p, kept.now(link, de.droiddrone.pc.ArduModes.GUIDED, 60_000));
        kept.otherSent(link); // GO LOOK, a hold, a route's GO to it
        assertNull(kept.now(link, de.droiddrone.pc.ArduModes.GUIDED, 60_000), "still in GUIDED, going elsewhere");
        kept.sent(p, link);
        assertNull(kept.now(other, de.droiddrone.pc.ArduModes.GUIDED, 60_000), "another link now: gone");
        assertNull(kept.now(link, de.droiddrone.pc.ArduModes.GUIDED, 60_000));
    }

    /** G7 (review 2026-11-25): the drone the menu named, or none - never another picked at the click. */
    @Test
    void aPointGoesOnlyToTheDroneTheMenuNamed() {
        assertNull(GuidedPoint.refused("MobileBravo", "MobileBravo", null));
        assertEquals("MobileBravo is no longer the drone it can go to (MobileCharlie is)",
                GuidedPoint.refused("MobileBravo", "MobileCharlie", null));
        assertEquals("MobileBravo can't take it now - watching only", GuidedPoint.refused("MobileBravo", null, "watching only"));
        assertEquals("MobileBravo can't take it now", GuidedPoint.refused("MobileBravo", null, null));
        assertEquals(GuidedPoint.ITEM + ": MobileBravo", GuidedPoint.hereItem("MobileBravo", Double.NaN));
        assertEquals(GuidedPoint.ITEM + ": MobileBravo @ 40 M", GuidedPoint.hereItem("MobileBravo", 40.2));
    }

    @Test
    void thePointStandsWhileTheDroneIsInGuided() {
        GuidedPoint.Point p = new GuidedPoint.Point(61.18, 11.37, 60, 1000);
        assertTrue(GuidedPoint.stands(p, de.droiddrone.pc.ArduModes.LOITER, 1000 + GuidedPoint.SETTLE_MS - 1), "just sent");
        assertTrue(GuidedPoint.stands(p, de.droiddrone.pc.ArduModes.GUIDED, 60_000));
        assertFalse(GuidedPoint.stands(p, de.droiddrone.pc.ArduModes.POSHOLD, 60_000), "the pilot's switch took it out");
        assertFalse(GuidedPoint.stands(null, de.droiddrone.pc.ArduModes.GUIDED, 0));
    }

    private static List<String> texts(JPopupMenu m) {
        List<String> out = new ArrayList<>();
        for (Component c : m.getComponents()) if (c instanceof JMenuItem i) out.add(i.getText());
        return out;
    }

    @Test
    void theRightClickOffersItForTheDroneFlownHereOnly() {
        MapView map = new MapView(new TileCache(dir, "test", false));
        map.setSize(400, 300);
        map.centreOn(61.1859, 11.3738, 15);
        String[] drone = {null};
        double[][] point = {null};
        double[] kept = {Double.NaN};
        List<double[]> pressed = new ArrayList<>();
        List<String> pressedFor = new ArrayList<>();
        int[] heightAsked = {0};
        map.setGuided(new MapView.GuidedHost() {
            public String drone() {
                return drone[0];
            }

            public double[] point() {
                return point[0];
            }

            public double heightM() {
                return kept[0];
            }

            public void here(String to, double lat, double lon) {
                pressedFor.add(to);
                pressed.add(new double[]{lat, lon});
            }

            public void changeHeight() {
                heightAsked[0]++;
            }
        });
        assertTrue(texts(map.menu(200, 150)).stream().noneMatch(t -> t.startsWith("GUIDED")), "nothing flown here (or watching, Betaflight)");
        drone[0] = "MobileOscar";
        List<String> t = texts(map.menu(200, 150));
        assertTrue(t.contains(GuidedPoint.ITEM + ": MobileOscar"), t.toString());
        // F-155 (2026-11-25, the pilot): always beside GUIDED POINT HERE - no point yet, no height kept: asked at the press
        assertTrue(t.contains("GUIDED HEIGHT..."), t.toString());
        JPopupMenu m = map.menu(200, 150);
        // G7 (review 2026-11-25): another drone became the one a point can go to while the menu was open
        drone[0] = "MobileBravo";
        for (Component c : m.getComponents()) {
            if (c instanceof JMenuItem i && i.getText().startsWith(GuidedPoint.ITEM)) i.doClick();
        }
        assertEquals(1, pressed.size());
        assertEquals(61.1859, pressed.get(0)[0], 1e-3, "the place under the mouse");
        assertEquals(List.of("MobileOscar"), pressedFor, "the drone the menu named, not one picked at the click");
        kept[0] = 40; // a height kept from the first time: shown with the drone
        assertTrue(texts(map.menu(200, 150)).contains(GuidedPoint.ITEM + ": MobileBravo @ 40 M"), texts(map.menu(200, 150)).toString());
        assertTrue(texts(map.menu(200, 150)).contains("GUIDED HEIGHT: 40 M..."), "no point: the next point's height");
        point[0] = new double[]{61.1859, 11.3738, 60};
        m = map.menu(200, 150);
        assertTrue(texts(m).contains("GUIDED HEIGHT: 60 M..."), texts(m).toString());
        for (Component c : m.getComponents()) {
            if (c instanceof JMenuItem i && i.getText().startsWith("GUIDED HEIGHT")) i.doClick();
        }
        assertEquals(1, heightAsked[0]);
        // never without GUIDED POINT HERE: nothing to fly, no height
        drone[0] = null;
        assertTrue(texts(map.menu(200, 150)).stream().noneMatch(s -> s.startsWith("GUIDED HEIGHT")), texts(map.menu(200, 150)).toString());
    }
}
