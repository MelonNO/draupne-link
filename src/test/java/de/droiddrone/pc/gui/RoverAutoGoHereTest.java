package de.droiddrone.pc.gui;

import de.droiddrone.common.FcCommand;
import de.droiddrone.common.MissionItem;
import de.droiddrone.pc.map.TileCache;
import de.droiddrone.pc.rover.auto.AutoPort;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover round 2, click-to-go on the screen: the map's right-click offers GO HERE for a rover (no FLY HERE, no height),
 * the approval box shows target, distance, speed and the true diffs - or why not - and only its GO sends; the
 * strip's STOP always goes. Boxes are made, never shown; the rover made up.
 */
class RoverAutoGoHereTest {
    @TempDir
    Path dir;

    private static List<String> texts(JPopupMenu m) {
        List<String> out = new ArrayList<>();
        for (Component c : m.getComponents()) if (c instanceof JMenuItem i) out.add(i.getText());
        return out;
    }

    @Test
    void aRoverGetsGoHereWithoutFlyHereOrHeights() {
        MapView map = new MapView(new TileCache(dir, "test", false));
        map.setSize(400, 300);
        map.centreOn(61.1859, 11.3738, 15);
        boolean[] rover = {true};
        List<String> pressed = new ArrayList<>();
        map.setFlyHere(() -> "RoverAlpha", (lat, lon) -> pressed.add("fly"));
        map.setGuided(new MapView.GuidedHost() {
            public String drone() {
                return rover[0] ? "RoverAlpha" : "MobileOscar";
            }

            public double[] point() {
                return null;
            }

            public void here(String to, double lat, double lon) {
                pressed.add("here " + to);
            }

            public void changeHeight() {
                pressed.add("height");
            }

            public boolean flies() {
                return !rover[0];
            }
        });
        List<String> t = texts(map.menu(200, 150));
        assertTrue(t.contains("GO HERE: RoverAlpha"), t.toString());
        assertTrue(t.stream().noneMatch(s -> s.startsWith("FLY HERE") || s.startsWith("GUIDED")), t.toString());
        for (Component c : map.menu(200, 150).getComponents()) {
            if (c instanceof JMenuItem i && i.getText().startsWith("GO HERE")) i.doClick();
        }
        assertEquals(List.of("here RoverAlpha"), pressed);
        rover[0] = false; // a drone: as before
        t = texts(map.menu(200, 150));
        assertTrue(t.contains(GuidedPoint.ITEM + ": MobileOscar"), t.toString());
        assertTrue(t.contains("GUIDED HEIGHT..."), t.toString());
        assertTrue(t.contains("FLY HERE (AUTO): RoverAlpha"), "the fly-here supplier is the window's: " + t);
    }

    /** A rover ready to drive itself (armed, unlocked, outputs at an end, a position). */
    static final class Port implements AutoPort {
        boolean pilot = true;
        RoverWire.State state = ready();
        Fix fix = new Fix(59.9, 10.7, true, 0, 0, 0);
        final List<byte[]> sent = new ArrayList<>();
        int stops;
        final List<String> log = new ArrayList<>();

        static RoverWire.State ready() {
            RoverWire.State s = new RoverWire.State();
            s.flags = RoverWire.FLAG_FC_LINK | RoverWire.FLAG_ARMED;
            s.aux[0] = RoverWire.POS_OFF;
            s.aux[1] = RoverWire.POS_OFF;
            s.aux[2] = RoverWire.POS_ON;
            RoverDriveWire.State d = new RoverDriveWire.State();
            d.flags = RoverDriveWire.FLAG_OUTPUTS_OK | RoverDriveWire.FLAG_POSITION_OK;
            d.autoLimitX10 = 45;
            s.extras.put(RoverDriveWire.EXTRA_ID, d.encode());
            return s;
        }

        public boolean pilotOfRover() {
            return pilot;
        }

        public String name() {
            return pilot ? "RoverAlpha" : null;
        }

        public RoverWire.State state() {
            return state;
        }

        public Fix fix() {
            return fix;
        }

        public int mode() {
            return RoverRules.MODE_HOLD;
        }

        boolean armed = true;

        public boolean armed() {
            return armed;
        }

        public double[] home() {
            return new double[]{59.899, 10.7};
        }

        public boolean send(byte[] c) {
            sent.add(c);
            return true;
        }

        final List<double[]> places = new ArrayList<>();

        public void goTo(double lat, double lon, double speedMs, java.util.function.BooleanSupplier wanted, Consumer<String> done) {
            places.add(new double[]{lat, lon, speedMs});
        }

        public void limitSpeed(double speedMs, Consumer<String> done) {
            done.accept(null);
        }

        public boolean stop() {
            stops++;
            return true;
        }

        final List<int[]> sets = new ArrayList<>();

        public boolean set(int item, int value) {
            sets.add(new int[]{item, value});
            return true;
        }

        public Ack lastAck() {
            return null;
        }

        public void upload(List<MissionItem> items, Consumer<String> done) {
            done.accept(null);
        }

        public void log(String line) {
            log.add(line);
        }
    }

    private static void onSwing(Runnable r) throws Exception {
        SwingUtilities.invokeAndWait(r);
    }

    @Test
    void theBoxShowsTheFactsAndOnlyItsGoSends() throws Exception {
        Port port = new Port();
        RoverAutoUi[] strip = {null};
        onSwing(() -> {
            strip[0] = new RoverAutoUi(null, port);
            strip[0].showBoxes = false;
            strip[0].tick();
        });
        RoverAutoUi s = strip[0];
        onSwing(() -> {
            assertFalse(s.menuItems(59.901, 10.7).isEmpty(), "offered for a rover flown here");
            assertTrue(s.goHere("RoverAlpha", 59.901, 10.7));
        });
        RoverAutoBox box = s.box();
        assertNotNull(box);
        onSwing(() -> {
            List<String> t = box.texts();
            assertTrue(t.contains("RoverAlpha"), t.toString());
            assertTrue(t.contains("59.90100, 10.70000"), t.toString());
            assertTrue(t.contains("111 m straight"), t.toString());
            assertTrue(t.contains("up to 4.5 km/h (self-driving limit)"), t.toString());
            assertTrue(t.contains("FRONT DIFF OPEN, REAR DIFF OPEN"), t.toString());
            assertTrue(box.goEnabled());
            double[] p = s.mapPoint();
            assertEquals(59.901, p[0], 1e-9);
            assertEquals(111, Math.round(p[2]));
            assertArrayEquals(new double[]{59.9, 10.7}, s.mapFrom());
        });
        assertTrue(port.sent.isEmpty(), "the box sends nothing by itself");
        // a diff moves while the box is open: GO greyed, why in plain words
        port.state.aux[1] = RoverWire.POS_BETWEEN;
        onSwing(box::refresh);
        onSwing(() -> {
            assertFalse(box.goEnabled());
            assertTrue(box.texts().contains("Rear diff still moving: not at an end"), box.texts().toString());
        });
        port.state = Port.ready();
        onSwing(box::refresh);
        onSwing(box::clickGo);
        assertTrue(port.sent.isEmpty());
        assertEquals(1, port.places.size(), "GO: the place, through the rover's tunnel");
        assertArrayEquals(new double[]{59.901, 10.7, 4.5 / 3.6}, port.places.get(0), 1e-9);
        onSwing(() -> {
            assertNull(s.box(), "GO closes the box");
            assertEquals("GO HERE: ASKED", s.words());
            s.auto().pilotActed("STOP"); // round 3: STOP is the pad's View and the mode bar's (their HOLD goes by the rover's port)
            assertEquals("CANCELLED", s.words());
        });
    }

    @Test
    void anotherRoverNamedOpensNothingAndADroneIsNotTaken() throws Exception {
        Port port = new Port();
        RoverAutoUi[] strip = {null};
        onSwing(() -> {
            strip[0] = new RoverAutoUi(null, port);
            strip[0].showBoxes = false;
        });
        onSwing(() -> {
            assertTrue(strip[0].goHere("RoverBravo", 59.901, 10.7), "handled: a rover is flown here");
            assertNull(strip[0].box());
            assertTrue(port.log.get(0).contains("RoverBravo is no longer the rover flown here"), port.log.toString());
            port.pilot = false;
            assertFalse(strip[0].goHere("MobileOscar", 59.901, 10.7), "a drone's GUIDED POINT goes on as before");
            strip[0].tick();
            assertTrue(strip[0].menuItems(59.901, 10.7).isEmpty(), "nothing on a drone's right-click");
        });
    }

    @Test
    void homeOffersTheArmedSpotTheHomePointAndTheTrack() throws Exception {
        Port port = new Port();
        RoverAutoUi[] strip = {null};
        onSwing(() -> {
            strip[0] = new RoverAutoUi(null, port);
            strip[0].showBoxes = false;
        });
        RoverAutoUi s = strip[0];
        onSwing(() -> {
            s.openHome();
            assertTrue(s.box().texts().contains("59.89900, 10.70000"), s.box().texts().toString());
            s.box().clickGo();
            s.tick(); // round 5: the diffs first (here already as asked), then the start
        });
        assertEquals(RoverRules.MODE_RTL, FcCommand.read(port.sent.get(0), port.sent.get(0).length).mode);
        onSwing(() -> {
            s.setHomeWay(RoverAutoUi.HomeWay.TRACK);
            s.openHome();
            s.box().clickGo();
            s.tick();
        });
        assertEquals(RoverRules.MODE_SMART_RTL, FcCommand.read(port.sent.get(1), port.sent.get(1).length).mode);
        // a home point set from GO HERE's box, then HOME to it
        onSwing(() -> {
            s.goHere("RoverAlpha", 59.902, 10.701);
            for (Component c : allButtons(s.box())) {
                if (c instanceof javax.swing.JButton b && b.getText().equals("SET AS HOME")) b.doClick();
            }
            assertNull(s.box());
            assertEquals(2, port.sent.size(), "SET AS HOME sends nothing");
            s.setHomeWay(RoverAutoUi.HomeWay.POINT);
            s.openHome();
            assertTrue(s.box().texts().contains("59.90200, 10.70100"), s.box().texts().toString());
            s.box().clickGo();
            s.tick();
        });
        assertEquals(2, port.sent.size());
        assertEquals(59.902, port.places.get(0)[0], 1e-9);
        assertEquals(10.701, port.places.get(0)[1], 1e-9);
    }

    /** Disarmed: HOME and ROUTE greyed with "ARM first", GO HERE greyed on the map ("arm first"), no box opens. */
    @Test
    void disarmedNothingIsOffered() throws Exception {
        Port port = new Port();
        port.armed = false;
        RoverAutoUi[] strip = {null};
        onSwing(() -> {
            strip[0] = new RoverAutoUi(null, port);
            strip[0].showBoxes = false;
            strip[0].tick();
        });
        RoverAutoUi s = strip[0];
        onSwing(() -> {
            for (JMenuItem top : s.menuItems(59.901, 10.7)) { // round 3: the right-click's rover items, greyed (round 5: Home options)
                List<JMenuItem> items = top instanceof javax.swing.JMenu m
                        ? java.util.Arrays.stream(m.getMenuComponents()).filter(c -> c instanceof JMenuItem).map(c -> (JMenuItem) c).toList()
                        : List.of(top);
                for (JMenuItem i : items) {
                    String t = i.getText();
                    boolean startsNothing = t.startsWith("Set home point") || t.startsWith("DRIVES");
                    assertEquals(startsNothing, i.isEnabled(), t);
                    if (!startsNothing) assertTrue(t.endsWith("(arm first)"), t);
                }
            }
            assertEquals("arm first", s.goHereWhyNot());
            assertTrue(s.goHere("RoverAlpha", 59.901, 10.7), "handled (a menu left open): nothing opened");
            assertNull(s.box());
            s.openHome();
            assertNull(s.box());
        });
        // the map: GO HERE greyed with why
        MapView map = new MapView(new TileCache(dir, "test", false));
        map.setSize(400, 300);
        map.centreOn(59.9, 10.7, 15);
        map.setGuided(new MapView.GuidedHost() {
            public String drone() {
                return s.goHereWhyNot() != null ? null : "RoverAlpha";
            }

            public String whyNot() {
                return s.goHereWhyNot();
            }

            public double[] point() {
                return null;
            }

            public void here(String to, double lat, double lon) {
                fail("not offered");
            }

            public void changeHeight() {
            }

            public boolean flies() {
                return false;
            }
        });
        List<String> t = texts(map.menu(200, 150));
        assertTrue(t.contains("GO HERE (arm first)"), t.toString());
        for (Component c : map.menu(200, 150).getComponents()) {
            if (c instanceof JMenuItem i && i.getText().startsWith("GO HERE")) assertFalse(i.isEnabled());
        }
        // armed: offered
        port.armed = true;
        onSwing(s::tick);
        assertNull(s.goHereWhyNot());
        assertTrue(texts(map.menu(200, 150)).contains("GO HERE: RoverAlpha"));
        assertTrue(port.sent.isEmpty() && port.places.isEmpty());
    }

    private static List<Component> allButtons(java.awt.Container root) {
        List<Component> out = new ArrayList<>();
        for (Component c : root.getComponents()) {
            out.add(c);
            if (c instanceof java.awt.Container k) out.addAll(allButtons(k));
        }
        return out;
    }
}
