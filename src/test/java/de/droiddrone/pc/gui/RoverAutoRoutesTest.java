package de.droiddrone.pc.gui;

import de.droiddrone.common.FcCommand;
import de.droiddrone.common.MissionItem;
import de.droiddrone.pc.map.TileCache;
import de.droiddrone.pc.route.Route;
import de.droiddrone.pc.route.TerrainStore;
import de.droiddrone.pc.rover.auto.AutoPort;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.SwingUtilities;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover round 2, routes on the screen: with a rover flown here the map's route goes to the rover's own box (the route
 * window is never opened, no terrain is planned, no heights), whose START sends the route and then starts it; with a
 * drone, the route window is as before. Boxes and windows are made, never shown; the rover made up.
 */
class RoverAutoRoutesTest {
    @TempDir
    Path dir;

    /** A rover ready to drive itself; its uploads kept and answered at once. */
    static final class Port implements AutoPort {
        boolean pilot = true;
        RoverWire.State state = RoverAutoGoHereTest.Port.ready();
        final List<byte[]> sent = new ArrayList<>();
        final List<List<MissionItem>> uploads = new ArrayList<>();
        int stops;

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
            return new Fix(59.9, 10.7, true, 0, 0, 0);
        }

        public int mode() {
            return RoverRules.MODE_HOLD;
        }

        public boolean armed() {
            return true;
        }

        public double[] home() {
            return new double[]{59.9, 10.7};
        }

        public boolean send(byte[] c) {
            sent.add(c);
            return true;
        }

        public void goTo(double lat, double lon, double speedMs, java.util.function.BooleanSupplier wanted, Consumer<String> done) {
        }

        public void limitSpeed(double speedMs, Consumer<String> done) {
            done.accept(null);
        }

        public boolean stop() {
            stops++;
            return true;
        }

        public boolean set(int item, int value) {
            return true;
        }

        public Ack lastAck() {
            return null;
        }

        public void upload(List<MissionItem> items, Consumer<String> done) {
            uploads.add(items);
            done.accept(null);
        }
    }

    private static void onSwing(Runnable r) throws Exception {
        SwingUtilities.invokeAndWait(r);
    }

    @Test
    void aRoversRouteGoesToItsOwnBoxAndStartsFromThere() throws Exception {
        Port port = new Port();
        RoverAutoStrip[] strip = {null};
        RouteWindow[] window = {null};
        MapView[] map = {null};
        onSwing(() -> {
            strip[0] = new RoverAutoStrip(null, port);
            strip[0].showBoxes = false;
            map[0] = new MapView(new TileCache(dir, "test", false));
            window[0] = new RouteWindow(null, map[0], new TerrainStore(null), (lat, lon) -> {
                fail("no terrain looked up for a rover's route");
                return null;
            }, () -> null, () -> null, () -> false);
            window[0].setRover(strip[0].routes());
        });
        Route r = new Route("Track");
        r.add(59.901, 10.7);
        r.add(59.901, 10.702);
        onSwing(() -> {
            window[0].setRoute(r); // the map's ROUTE tool drew it
            assertFalse(window[0].isVisible(), "the route window is not the rover's");
            assertSame(r, map[0].route(), "the route drawn on the map");
            assertNull(map[0].routePlanned(), "no terrain plan for a rover");
            RoverAutoBox box = strip[0].box();
            assertNotNull(box, "the rover's route box");
            List<String> t = box.texts();
            assertTrue(t.contains("2 points, FORWARDS."), t.toString());
            assertTrue(t.contains("up to 4.5 km/h (self-driving limit)"), t.toString());
            assertTrue(box.goEnabled());
            assertTrue(port.uploads.isEmpty(), "nothing sent by the box itself");
            strip[0].routes().setBackwards(true);
            box.refresh();
            assertTrue(box.texts().contains("2 points, BACKWARDS (reverse gear)."), box.texts().toString());
            box.clickGo();
        });
        assertEquals(1, port.uploads.size(), "START: the route to the rover");
        List<MissionItem> m = port.uploads.get(0);
        assertEquals(RoverAutoRouteHelpers.REVERSE, m.get(2).command);
        assertEquals(1, port.sent.size(), "then START, once it is on the rover");
        assertEquals(FcCommand.MISSION_START, FcCommand.read(port.sent.get(0), port.sent.get(0).length).kind);
        onSwing(() -> {
            window[0].open(); // the map window's ROUTE button: the rover's box again
            assertFalse(window[0].isVisible());
            assertNotNull(strip[0].box());
        });
    }

    @Test
    void aDronesRouteWindowIsAsBefore() throws Exception {
        Port port = new Port();
        port.pilot = false;
        RoverAutoStrip[] strip = {null};
        RouteWindow[] window = {null};
        List<double[]> looked = new ArrayList<>();
        onSwing(() -> {
            strip[0] = new RoverAutoStrip(null, port);
            strip[0].showBoxes = false;
            MapView map = new MapView(new TileCache(dir, "test", false));
            window[0] = new RouteWindow(null, map, new TerrainStore(null), (lat, lon) -> {
                looked.add(new double[]{lat, lon});
                return 100.0;
            }, () -> null, () -> null, () -> false);
            window[0].setRover(strip[0].routes());
            Route r = new Route("Track");
            r.add(59.901, 10.7);
            window[0].setRoute(r);
            assertNull(strip[0].box(), "no rover box for a drone");
        });
        de.droiddrone.testing.Waits.waitForOnSwing(() -> window[0].planned(), 10_000, "the drone's route planned over the terrain");
        assertFalse(looked.isEmpty());
    }

    /** Earlier drives: the list (rovers only), DRIVE IT AGAIN or BACKWARDS into the route box; nothing sent by either. */
    @Test
    void anEarlierDriveGoesIntoTheRouteBox() throws Exception {
        double m = 1 / 111_320.0, mlon = 1 / (111_320.0 * Math.cos(Math.toRadians(59.9)));
        de.droiddrone.pc.map.FlightTrack live = new de.droiddrone.pc.map.FlightTrack(dir);
        long t = 1000;
        for (int i = 0; i <= 30; i++) {
            double n = i <= 15 ? i * 2.0 : 30, e = i <= 15 ? 0 : (i - 15) * 2.0;
            live.sample(new de.droiddrone.pc.FcTelemetry.Gps(2, 12, 6.0, 100, 0, 0, 59.9 + n * m, 10.7 + e * mlon, 0, 0, 0.8, t += 500), true);
        }
        live.close();
        Path gpx = null;
        for (int i = 0; i < 50 && gpx == null; i++) {
            gpx = de.droiddrone.pc.map.FlightTrack.newest(dir);
            if (gpx == null) Thread.sleep(50);
        }
        Thread.sleep(300);
        Path track = gpx;
        Port port = new Port();
        RoverAutoStrip[] strip = {null};
        onSwing(() -> {
            strip[0] = new RoverAutoStrip(null, port);
            strip[0].showBoxes = false;
            strip[0].drivesSource = () -> de.droiddrone.pc.rover.auto.Drives.of(List.of(
                    new de.droiddrone.pc.flights.FlightLibrary.Flight(1000, 9000, "RoverBravo", track, null, null, null, null, 60),
                    new de.droiddrone.pc.flights.FlightLibrary.Flight(2000, 9000, "MobileOscar", track, null, null, null, null, 60)), "RoverAlpha");
            strip[0].openDrives();
        });
        RoverAutoDrives drives = strip[0].drivesBox();
        de.droiddrone.testing.Waits.waitForOnSwing(() -> drives.listed() > 0, 5000, "the drives listed");
        onSwing(() -> {
            assertEquals(1, drives.listed(), "another rover's drive; never a drone's");
            drives.pick(0);
            drives.clickBackwards();
        });
        de.droiddrone.testing.Waits.waitForOnSwing(() -> strip[0].box() != null, 5000, "the route box");
        onSwing(() -> {
            List<String> texts = strip[0].box().texts();
            assertTrue(texts.contains("3 points, BACKWARDS (reverse gear)."), texts.toString());
            List<double[]> path = strip[0].mapPath();
            assertEquals(3, path.size(), "drawn on the map");
            assertEquals(10.7 + 30 * mlon, path.get(0)[1], 1e-6, "from the drive's end");
        });
        assertTrue(port.uploads.isEmpty() && port.sent.isEmpty(), "nothing sent before START");
    }

    /** MAV_CMD_DO_SET_REVERSE, as the route builds it. */
    static final class RoverAutoRouteHelpers {
        static final int REVERSE = de.droiddrone.pc.rover.auto.RoverRoute.DO_SET_REVERSE;
    }
}
