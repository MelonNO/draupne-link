package de.droiddrone.pc.gui;

import de.droiddrone.common.MissionItem;
import de.droiddrone.pc.map.TileCache;
import de.droiddrone.pc.rover.auto.AutoCheck;
import de.droiddrone.pc.rover.auto.AutoPort;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JMenuItem;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 11 (G1, the pilot: "GO arms and drives"): the map's GO HERE for a rover flown here that both its words say is
 * DISARMED - offered (not greyed "arm first"), its approval box says ARMS AND DRIVES, GO asks the rover to arm (no place
 * yet). Boxes made, never shown.
 */
class RoverAutoArmBoxTest {
    @TempDir
    Path dir;
    private long now = 50_000;

    static class Port implements AutoPort {
        RoverWire.State state = disarmed();
        boolean armed, pilot = true;
        int armRequests;
        final List<String> log = new ArrayList<>();
        final List<double[]> places = new ArrayList<>();
        final List<byte[]> sent = new ArrayList<>();

        static RoverWire.State disarmed() {
            RoverWire.State s = new RoverWire.State();
            s.flags = RoverWire.FLAG_FC_LINK;
            s.aux[RoverWire.FRONT_DIFF] = RoverWire.POS_OFF;
            s.aux[RoverWire.REAR_DIFF] = RoverWire.POS_OFF;
            RoverDriveWire.State d = new RoverDriveWire.State();
            d.flags = RoverDriveWire.FLAG_OUTPUTS_OK | RoverDriveWire.FLAG_POSITION_OK;
            d.autoLimitX10 = 60;
            s.extras.put(RoverDriveWire.EXTRA_ID, d.encode());
            return s;
        }

        public boolean pilotOfRover() {
            return pilot;
        }

        @Override
        public void log(String line) {
            log.add(line);
        }

        public String name() {
            return pilot ? "RoverAlpha" : null;
        }

        public RoverWire.State state() {
            return state;
        }

        public Fix fix() {
            return new Fix(59.9, 10.7, true, 0, 0, 0);
        }

        public int mode() {
            return RoverRules.MODE_HOLD;
        }

        public boolean armed() {
            return armed;
        }

        public double[] home() {
            return null;
        }

        public boolean send(byte[] fcCommand) {
            sent.add(fcCommand);
            return true;
        }

        public void goTo(double lat, double lon, double speedMs, java.util.function.BooleanSupplier stillWanted, Consumer<String> done) {
            places.add(new double[]{lat, lon});
        }

        public void limitSpeed(double speedMs, Consumer<String> done) {
        }

        public boolean stop() {
            return true;
        }

        public boolean set(int item, int value) {
            return true;
        }

        public Ack lastAck() {
            return null;
        }

        public void upload(List<MissionItem> items, Consumer<String> done) {
        }

        @Override
        public boolean armToDrive() {
            armRequests++;
            return true;
        }
    }

    private static void onSwing(Runnable r) throws Exception {
        SwingUtilities.invokeAndWait(r);
    }

    @Test
    void aDisarmedRoverIsOfferedGoHereThatSaysItArmsAndDrives() throws Exception {
        Port port = new Port();
        RoverAutoUi[] ui = {null};
        onSwing(() -> {
            ui[0] = new RoverAutoUi(null, port, () -> now);
            ui[0].showBoxes = false;
        });
        RoverAutoUi s = ui[0];
        onSwing(() -> {
            assertNull(s.goHereWhyNot(), "offered");
            assertTrue(s.goHere("RoverAlpha", 59.901, 10.7));
            RoverAutoBox b = s.box();
            assertNotNull(b, "the approval box");
            assertTrue(b.texts().contains(AutoCheck.ARMS_AND_DRIVES), b.texts().toString());
            assertTrue(b.goEnabled(), b.texts().toString());
            b.clickGo();
            assertEquals(1, port.armRequests, "GO asks the rover to arm");
            assertTrue(port.places.isEmpty(), "no place before it is armed");
            assertEquals("GO HERE: ARMING", s.words());
        });
        // the map: GO HERE offered, not greyed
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
            }

            public void changeHeight() {
            }

            public boolean flies() {
                return false;
            }
        });
        boolean offered = false;
        for (Component c : map.menu(200, 150).getComponents()) {
            if (c instanceof JMenuItem i && i.getText().startsWith("GO HERE")) {
                assertEquals("GO HERE: RoverAlpha", i.getText());
                assertTrue(i.isEnabled());
                offered = true;
            }
        }
        assertTrue(offered, "GO HERE on the right-click");
    }

    @Test
    void theBoxSaysWhyNotWithATriggerHeld() throws Exception {
        Port port = new Port() {
            @Override
            public String sticksWhy() {
                return "release the trigger";
            }
        };
        onSwing(() -> {
            RoverAutoUi s = new RoverAutoUi(null, port, () -> now);
            s.showBoxes = false;
            assertTrue(s.goHere("RoverAlpha", 59.901, 10.7));
            RoverAutoBox b = s.box();
            assertTrue(b.texts().contains("Sticks not at rest: release the trigger"), b.texts().toString());
            assertFalse(b.goEnabled());
            b.clickGo();
            assertEquals(0, port.armRequests);
        });
    }

    /**
     * "without disconnected" (the pilot chose: a plain line, no connecting by itself): a rover chosen here that this PC
     * does not fly gets GO HERE greyed "CONNECT first", and a GO HERE for it never takes the drone's way (whose AUTOLAUNCH
     * first ends the link) - nothing is opened, nothing sent.
     */
    @Test
    void aRoverNotConnectedHereSaysConnectFirst() throws Exception {
        assertEquals("CONNECT first", RoverAutoUi.connectFirst("RoverBravo", false));
        assertNull(RoverAutoUi.connectFirst("RoverBravo", true), "something is flown here: its own rules");
        assertNull(RoverAutoUi.connectFirst("MobileAlpha", false), "a drone: as before");
        assertNull(RoverAutoUi.connectFirst(null, false));
        Port port = new Port();
        port.pilot = false;
        onSwing(() -> {
            RoverAutoUi s = new RoverAutoUi(null, port, () -> now);
            s.showBoxes = false;
            assertTrue(s.goHere("RoverBravo", 59.901, 10.7), "handled here, never the drone's way");
            assertNull(s.box());
            assertFalse(s.goHere("MobileAlpha", 59.901, 10.7), "a drone's GUIDED POINT goes on as before");
        });
        assertEquals(List.of("GO HERE not opened: RoverBravo is not connected here - CONNECT first."), port.log);
        assertEquals(0, port.armRequests);
        assertTrue(port.places.isEmpty() && port.sent.isEmpty());
        MapView map = new MapView(new TileCache(dir, "test", false));
        map.setSize(400, 300);
        map.centreOn(59.9, 10.7, 15);
        map.setGuided(new MapView.GuidedHost() { // as MainWindow's host: nothing flown here, RoverBravo chosen
            public String drone() {
                return null;
            }

            public String whyNot() {
                return RoverAutoUi.connectFirst("RoverBravo", false);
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
                return RoverAutoUi.connectFirst("RoverBravo", false) == null;
            }
        });
        boolean shown = false;
        for (Component c : map.menu(200, 150).getComponents()) {
            if (c instanceof JMenuItem i && i.getText().startsWith("GO HERE")) {
                assertEquals("GO HERE (CONNECT first)", i.getText());
                assertFalse(i.isEnabled());
                shown = true;
            }
            if (c instanceof JMenuItem i) assertFalse(i.getText().startsWith("GUIDED POINT") || i.getText().startsWith("FLY HERE"), i.getText());
        }
        assertTrue(shown);
    }
}
