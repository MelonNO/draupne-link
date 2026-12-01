package de.droiddrone.pc.gui;

import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.fleet.Fleet;
import de.droiddrone.pc.fleet.VirtualDrone;
import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import static de.droiddrone.testing.Waits.waitFor;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-26 Q-99 demo: DEMO's presenter controls (no window here: its content only) - the virtual fleet program's
 * buttons reach the demo drone picked from the list, and only that one; an {@link DemoControls.Extra}'s drones join
 * the list with their own buttons (the WEDGE's, later); with DEMO ended it opens nothing.
 */
class DemoControlsTest {
    private static VirtualDrone add(Fleet fleet) throws IOException {
        double[] at = fleet.nextPlace(Fleet.DEFAULT_LAT, Fleet.DEFAULT_LON);
        return fleet.add(fleet.freeName(), at[0], at[1], at[2]);
    }

    private static void onSwing(Runnable r) throws Exception {
        SwingUtilities.invokeAndWait(r);
    }

    private static void press(DemoControls c, String button) throws Exception {
        onSwing(() -> {
            JButton b = c.buttonFor(button);
            assertNotNull(b, button);
            b.doClick();
        });
    }

    @Test
    void theButtonsReachTheDronePickedAndOnlyIt() throws Exception {
        List<String> log = new CopyOnWriteArrayList<>();
        try (Fleet fleet = new Fleet(PcConfig.defaults(), null, log::add)) {
            VirtualDrone zulu = add(fleet), yankee = add(fleet);
            DemoControls c = new DemoControls(() -> fleet);
            onSwing(c::content);
            onSwing(() -> assertEquals(List.of("MobileZulu  VIRTUAL", "MobileYankee  VIRTUAL"), c.labels(), "the VIRTUAL label stays"));
            onSwing(() -> assertSame(zulu, c.selected(), "the first one picked at the start"));
            onSwing(() -> c.select("MobileYankee"));

            // LINK PROBLEMS: weak reception and the AUTO tiers, LINK LOST, NO FLIGHT CONTROLLER
            press(c, "Net loss");
            long now = System.currentTimeMillis();
            assertTrue(yankee.link().silent(now), "net loss on the drone picked");
            assertFalse(zulu.link().silent(now), "not on the other");
            onSwing(() -> c.fcLost.doClick());
            assertTrue(yankee.isFcLost(), "FC lost");
            assertFalse(zulu.isFcLost());
            onSwing(() -> c.fcLost.doClick());
            assertFalse(yankee.isFcLost(), "FC back");
            onSwing(() -> {
                c.loss.setValue(30);
                c.jitter.setValue(200);
                c.bunch.setValue(100);
            });
            press(c, "Apply");
            assertEquals(30, yankee.link().lossPercent(), 1e-9, "weak link: loss");
            assertEquals(200, yankee.link().jitterMs());
            assertEquals(100, yankee.link().bunchMs());
            assertEquals(0, zulu.link().lossPercent(), 1e-9);
            press(c, "Clear");
            assertEquals(0, yankee.link().lossPercent(), 1e-9, "perfect again");
            assertEquals(0, yankee.link().jitterMs());

            // OVERWATCH + DETECTION: movement on demand, by the real detector's scene
            press(c, "Walker");
            press(c, "Vehicle");
            press(c, "Someone now");
            onSwing(() -> c.night.doClick());
            assertTrue(yankee.isNight(), "night");
            assertFalse(zulu.isNight());
            assertTrue(log.stream().anyMatch(l -> l.startsWith("MobileYankee: a walker crosses the picture")), String.join("\n", log));
            assertTrue(log.stream().anyMatch(l -> l.startsWith("MobileYankee: a vehicle crosses the picture")), String.join("\n", log));
            assertTrue(log.stream().anyMatch(l -> l.startsWith("MobileYankee: someone walks across")), String.join("\n", log));
            assertTrue(log.stream().noneMatch(l -> l.startsWith("MobileZulu: a ") || l.startsWith("MobileZulu: someone")), "nothing on the other");

            // the phone's own buttons, on the other drone now
            onSwing(() -> c.select("MobileZulu"));
            press(c, "Standby");
            assertEquals(VirtualDrone.STANDBY, zulu.mode(), "the phone's STANDBY");
            assertEquals(VirtualDrone.NORMAL, yankee.mode());
            press(c, "Wake");
            assertEquals(VirtualDrone.NORMAL, zulu.mode(), "woken");

            // the phone app restarting
            press(c, "Phone restart");
            waitFor(() -> log.stream().anyMatch(l -> l.startsWith("MobileZulu: phone app restarts")), 2000, "the app restarts", log);
            assertTrue(log.stream().noneMatch(l -> l.startsWith("MobileYankee: phone app restarts")));
        }
    }

    @Test
    void anExtrasDronesJoinTheListWithTheirOwnButtons() throws Exception {
        try (Fleet fleet = new Fleet(PcConfig.defaults(), null, s -> { })) {
            VirtualDrone zulu = add(fleet);
            JPanel arduButtons = new JPanel();
            List<String> asked = new ArrayList<>();
            DemoControls.Extra wedge = new DemoControls.Extra() {
                @Override
                public List<String> drones() {
                    return List.of("MobileAlpha");
                }

                @Override
                public JComponent controls(String drone) {
                    asked.add(drone);
                    return arduButtons;
                }
            };
            DemoControls c = new DemoControls(() -> fleet, wedge);
            onSwing(c::content);
            onSwing(() -> assertEquals(List.of("MobileZulu  VIRTUAL", "MobileAlpha  VIRTUAL"), c.labels()));
            onSwing(() -> c.select("MobileAlpha"));
            onSwing(() -> assertSame(arduButtons, c.bodyNow(), "its own buttons"));
            assertEquals(List.of("MobileAlpha"), asked);
            onSwing(c::refresh);
            assertEquals(List.of("MobileAlpha"), asked, "built once while picked");
            onSwing(() -> c.select("MobileZulu"));
            onSwing(() -> assertNotSame(arduButtons, c.bodyNow(), "the fleet's buttons again"));
            press(c, "Net loss");
            assertTrue(zulu.link().silent(System.currentTimeMillis()));
        }
    }

    /**
     * 2026-11-27 B13a (Q-99 demo; the DEMO bench scene: the window opened over the wedge's card, its lines blank for a
     * wedge drone): an extra's readout and lines fill the window's three lines and its log box; the window opens beside
     * what the extra names, never over it - under it, else to its right, else over it, on the screen.
     */
    @Test
    void anExtrasDroneFillsTheLinesAndTheWindowKeepsClearOfItsCard() throws Exception {
        try (Fleet fleet = new Fleet(PcConfig.defaults(), null, s -> { })) {
            DemoControls.Extra wedge = new DemoControls.Extra() {
                public List<String> drones() {
                    return List.of("MobileAlpha");
                }

                public JComponent controls(String drone) {
                    return new JPanel();
                }

                public String[] readout(String drone) {
                    return new String[]{"ARMED   POS HOLD   15.9 V   100 m", "link   SESSION", "power  NORMAL   battery 90 %"};
                }

                public List<String> lines(String drone) {
                    return List.of("23:57:25  " + drone + ": LINK CUT (demo)", "23:57:26  LINK LOST " + drone);
                }
            };
            DemoControls c = new DemoControls(() -> fleet, wedge);
            onSwing(c::content);
            onSwing(() -> c.select("MobileAlpha"));
            onSwing(c::refresh);
            onSwing(() -> assertEquals(List.of("ARMED   POS HOLD   15.9 V   100 m", "link   SESSION", "power  NORMAL   battery 90 %",
                    "23:57:25  MobileAlpha: LINK CUT (demo)\n23:57:26  LINK LOST MobileAlpha"), c.readoutShown()));
        }
        java.awt.Rectangle screen = new java.awt.Rectangle(0, 0, 1920, 1040), card = new java.awt.Rectangle(70, 140, 330, 80);
        java.awt.Rectangle under = DemoControls.clearOf(new java.awt.Rectangle(20, 190, 590, 640), card, screen);
        assertEquals(new java.awt.Rectangle(70, 228, 590, 640), under, "under the card, at its left edge");
        assertEquals(under, DemoControls.clearOf(new java.awt.Rectangle(700, 300, 590, 640), card, screen),
                "centred on the map it covered the wedge: under the card all the same");
        java.awt.Rectangle parked = new java.awt.Rectangle(-29944, 128, 335, 79); // the bench's quiet mode: the windows off screen
        java.awt.Rectangle q = DemoControls.clearOf(new java.awt.Rectangle(0, 188, 590, 640), parked, screen);
        assertTrue(q.y >= parked.y + parked.height, "under it, whatever its x: " + q);
        assertNull(DemoControls.clearOf(new java.awt.Rectangle(20, 190, 590, 640), null, screen), "nothing to keep clear of");
        java.awt.Rectangle beside = DemoControls.clearOf(new java.awt.Rectangle(20, 190, 590, 900), card, screen);
        assertEquals(new java.awt.Rectangle(408, 140, 590, 900), beside, "too tall for under it: beside it");
        assertFalse(beside.intersects(card));
    }

    @Test
    void withDemoEndedItOpensNothingAndItsListEmpties() throws Exception {
        AtomicReference<Fleet> running = new AtomicReference<>();
        try (Fleet fleet = new Fleet(PcConfig.defaults(), null, s -> { })) {
            add(fleet);
            running.set(fleet);
            DemoControls c = new DemoControls(running::get);
            onSwing(c::content);
            onSwing(() -> assertEquals(1, c.labels().size()));
            running.set(null); // END DEMO: DemoMode's fleet is gone
            onSwing(c::refresh); // the window's timer: it closes itself (none open here)
            onSwing(() -> c.open(null)); // the strip's button after the end: no window
            JButton strip = DemoControls.button(running::get);
            assertEquals("CONTROLS", strip.getText(), "DEMO strip's small button");
        }
    }
}
