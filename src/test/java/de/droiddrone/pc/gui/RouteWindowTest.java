package de.droiddrone.pc.gui;

import de.droiddrone.common.FcCommand;
import de.droiddrone.common.FcInfo;
import de.droiddrone.common.MissionBlock;
import de.droiddrone.common.MissionItem;
import de.droiddrone.common.MissionUpload;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.map.TileCache;
import de.droiddrone.pc.route.Route;
import de.droiddrone.pc.route.TerrainFill;
import de.droiddrone.pc.route.TerrainStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JButton;
import javax.swing.JMenuItem;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.geom.Point2D;
import java.net.InetAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static de.droiddrone.testing.Waits.waitForOnSwing;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Fleet area B through the ROUTE window's buttons and the map's right-click: draw, edit, plan over made-up ground,
 * UPLOAD to an ArduPilot drone whose phone answers (or doesn't, or says it failed), GO, FENCE - and what goes wrong:
 * an edit while a plan is out, an upload while one runs, a drone that moved since the plan, a watching PC, a route
 * over the antimeridian, no ground heights to be had. Never shown on screen; nothing leaves the PC.
 */
class RouteWindowTest {
    static final double LAT = 59.91, LON = 10.73;

    @TempDir
    Path dir;
    private RouteWindow window;
    private MapView map;
    private StandInLink link;
    private final List<double[]> lookedUp = new CopyOnWriteArrayList<>();
    private volatile boolean offline;
    private volatile boolean watching;
    /** Ground lookups here take their time (a slow service): each slowMs. */
    private volatile java.util.function.BiPredicate<Double, Double> slow = (lat, lon) -> false;
    private volatile long slowMs = 200;
    private final List<String> logged = new CopyOnWriteArrayList<>();

    /** The phone's side of the upload as the tests want it. */
    enum Phone { ANSWERS, SLOW, SILENT, FAILS }

    /** Ground heights as the phone reports them; what the route window reads of the drone. */
    static final class StandInTelemetry extends FcTelemetry {
        volatile FcTelemetry.Gps gps;
        volatile FcTelemetry.Home home;
        volatile boolean armed;
        volatile FcTelemetry.RouteUpload upload;
        /** Its height over home (null: not known) and ArduPilot mode (-1: none yet), as its telemetry says. */
        volatile FcTelemetry.Altitude alt;
        volatile int mode = -1;

        @Override
        public Altitude getAltitude() {
            return alt;
        }

        @Override
        public int getArduMode() {
            return mode;
        }

        @Override
        public Gps getGps() {
            return gps;
        }

        @Override
        public Home getHome() {
            return home;
        }

        @Override
        public boolean isArmedNow(long nowMs, long maxAgeMs) {
            return armed;
        }

        @Override
        public RouteUpload getRouteUpload() {
            return upload;
        }

        @Override
        public RouteUpload getRouteUpload(int block) { // RouteSender asks for its own block's
            RouteUpload u = upload;
            return u != null && u.block() == block ? u : null;
        }
    }

    /** This PC's link to an ArduPilot drone; its phone answers a route block as the real one does (never started: no socket). */
    static final class StandInLink extends ControlLink {
        final StandInTelemetry t = new StandInTelemetry();
        final List<byte[]> blocks = new CopyOnWriteArrayList<>();
        final List<byte[]> commands = new CopyOnWriteArrayList<>();
        /** RTL_ALT (cm) set on the drone, in order; the drone refuses it. */
        final List<Integer> rtlSet = new CopyOnWriteArrayList<>();
        volatile boolean rtlRefused;
        volatile Phone phone = Phone.ANSWERS;

        StandInLink() throws java.io.IOException {
            super(PcConfig.defaults(), InetAddress.getLoopbackAddress(), 1, 0);
        }

        @Override
        public FcTelemetry getTelemetry() {
            return t;
        }

        @Override
        public FcInfo getFcInfo() {
            return new FcInfo(FcInfo.FC_VARIANT_ARDUPILOT, 4, 6, 0, 0, 0, 3, 2);
        }

        /** Rally blocks (type 2) apart from the route's; every block's type in the order sent. */
        final List<byte[]> rallies = new CopyOnWriteArrayList<>();
        final List<Integer> order = new CopyOnWriteArrayList<>();
        /** The phone's parts put together, and each whole block's items by the datagram that made it whole. */
        final MissionBlock.Assembler parts = new MissionBlock.Assembler();
        static final java.util.Map<byte[], List<MissionItem>> whole = new java.util.concurrent.ConcurrentHashMap<>();

        /** The phone fails the rally point (the route's answer is {@link #phone}'s). */
        volatile boolean rallyFails;

        @Override
        public boolean sendMissionBlock(byte[] packet) {
            // as the phone: one part of a block, whole when all have come (the window sends a long route in parts)
            MissionBlock.Part part = MissionBlock.readPart(packet, 1, packet.length - 1);
            assertNotNull(part, "a part that reads");
            assertTrue(packet.length <= de.droiddrone.common.UdpCommon.packetLength, packet.length + " bytes");
            MissionBlock whole = parts.offer(part);
            if (whole == null) {
                int got = parts.percent(part.blockId);
                if (got >= 0 && phone != Phone.SILENT) t.upload = new FcTelemetry.RouteUpload(part.blockId, MissionBlock.RECEIVING, got, "", MonoClock.ms());
                return true;
            }
            StandInLink.whole.put(packet, whole.items);
            boolean isRally = packet[3] == MissionUpload.TYPE_RALLY;
            (isRally ? rallies : blocks).add(packet);
            order.add((int) packet[3]);
            int block = (packet[1] & 0xff) << 8 | (packet[2] & 0xff);
            Phone p = isRally ? (rallyFails ? Phone.FAILS : Phone.ANSWERS) : phone;
            if (p == Phone.SILENT) return true;
            Thread answer = new Thread(() -> {
                try {
                    t.upload = new FcTelemetry.RouteUpload(block, MissionUpload.UPLOADING, 30, "", MonoClock.ms());
                    Thread.sleep(p == Phone.SLOW ? 1500 : 50);
                    t.upload = p == Phone.FAILS ? new FcTelemetry.RouteUpload(block, MissionUpload.FAILED, 40, "item 3 refused", MonoClock.ms())
                            : new FcTelemetry.RouteUpload(block, MissionUpload.DONE, 100, "", MonoClock.ms());
                } catch (InterruptedException ignored) {
                }
            });
            answer.setDaemon(true);
            answer.start();
            return true;
        }

        @Override
        public boolean sendFcCommand(byte[] command) {
            commands.add(command);
            return true;
        }

        void at(double lat, double lon) {
            t.gps = new FcTelemetry.Gps(2, 12, 0, 0, -1, 0, lat, lon, 0, 0, 0, MonoClock.ms(), true, false);
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        link = new StandInLink();
        link.at(LAT, LON);
        link.t.home = new FcTelemetry.Home(LAT, LON, MonoClock.ms());
        TerrainFill.Lookup ground = (lat, lon) -> {
            if (slow.test(lat, lon)) {
                try {
                    Thread.sleep(slowMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            lookedUp.add(new double[]{lat, lon});
            return offline ? null : 100.0 + 20 * Math.sin(lat * 3000); // made-up hills
        };
        SwingUtilities.invokeAndWait(() -> {
            Theme.install();
            map = new MapView(new TileCache(dir, "test", false));
            map.setSize(800, 600);
            map.setFollow(false);
            map.centreOn(LAT, LON, 15);
            window = new RouteWindow(null, map, new TerrainStore(null), ground, () -> link, () -> null, () -> watching);
            window.setRtlSetter((l, cm) -> { // RT-9: as the tunnel would, read back
                link.rtlSet.add(cm);
                return link.rtlRefused ? "RTL_ALT not taken." : null;
            });
            window.setLog(logged::add);
        });
    }

    @AfterEach
    void tearDown() throws Exception {
        SwingUtilities.invokeAndWait(() -> window.dispose());
    }

    private JButton upload() {
        return window.sendButtons()[0];
    }

    private JButton go() {
        return window.sendButtons()[1];
    }

    private void route(double[]... points) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            Route r = new Route("Test");
            for (double[] p : points) r.add(p[0], p[1]);
            window.setRoute(r);
        });
    }

    private void planned() throws Exception {
        waitForOnSwing(() -> window.planned() && upload().isEnabled(), 20_000, "planned: " + window.statusText());
    }

    private void click(JButton b) throws Exception {
        SwingUtilities.invokeAndWait(b::doClick);
    }

    private JMenuItem menuItem(double lat, double lon, String startsWith) {
        Point2D at = map.projection().toScreen(lat, lon);
        for (Component c : map.menu((int) at.getX(), (int) at.getY()).getComponents()) {
            if (c instanceof JMenuItem i && i.getText().startsWith(startsWith)) return i;
        }
        throw new AssertionError("no " + startsWith);
    }

    private static List<MissionItem> items(byte[] block) {
        return StandInLink.whole.get(block);
    }

    // ------------------------------------------------------------------ the pilot's way

    @Test
    void drawUploadGoOnTheGround() throws Exception {
        route(new double[]{LAT + 0.002, LON}, new double[]{LAT + 0.002, LON + 0.003});
        planned();
        assertTrue(go().isEnabled(), "GO once planned: it sends the route first (2026-11-24, the pilot: GO couldn't be pressed)");
        click(upload());
        waitForOnSwing(() -> go().isEnabled(), 10_000, "uploaded: " + window.statusText());
        assertTrue(window.statusText().startsWith("Route on the drone, read back"), window.statusText());
        List<MissionItem> m = items(link.blocks.get(0));
        assertEquals(MissionItem.NAV_TAKEOFF, m.get(1).command, "planned on the ground: it takes off");
        assertEquals(MissionItem.NAV_LAND, m.get(m.size() - 1).command, "and lands where it took off");
        click(go());
        assertEquals(FcCommand.MISSION_START, FcCommand.read(link.commands.get(0), link.commands.get(0).length).kind);
    }

    /** 2026-11-24, the pilot: "it is not possible to press GO" - GO alone sends the route, then flies it (armed). */
    @Test
    void goAloneSendsTheRouteThenFliesIt() throws Exception {
        route(new double[]{LAT + 0.002, LON}, new double[]{LAT + 0.002, LON + 0.003});
        planned();
        click(go()); // on the ground: up it goes, and it waits to be armed
        waitForOnSwing(() -> window.statusText().contains("Arm it, then GO"), 10_000, "sent: " + window.statusText());
        assertFalse(link.blocks.isEmpty(), "the route went up");
        assertTrue(link.commands.isEmpty(), "not flown on the ground by itself");
        click(go()); // the pilot's GO on the route that is on the drone
        waitForOnSwing(() -> !link.commands.isEmpty(), 5000, "flown");
        assertEquals(FcCommand.MISSION_START, FcCommand.read(link.commands.get(0), link.commands.get(0).length).kind);
    }

    /**
     * 2026-11-24, the pilot: "The fly to here does not work unless route has been opened" - the ground at the drone's
     * home was not among the plan's nodes: UPLOAD planned again and asked again for ever. Now looked up, then on it goes.
     */
    @Test
    void flyHereGoesOnWhenTheHomesGroundIsNotKnownYet() throws Exception {
        link.t.armed = true;
        link.t.home = new FcTelemetry.Home(LAT - 0.006, LON - 0.006, MonoClock.ms()); // took off ~800 m away: not on the route
        SwingUtilities.invokeAndWait(() -> window.flyHereAuto(LAT + 0.003, LON + 0.002));
        waitForOnSwing(() -> !link.commands.isEmpty(), 20_000, "FLY HERE flown: " + window.statusText());
        assertEquals(FcCommand.MISSION_START, FcCommand.read(link.commands.get(0), link.commands.get(0).length).kind);
        assertTrue(lookedUp.stream().anyMatch(q -> Math.abs(q[0] - (LAT - 0.006)) < 2e-4 && Math.abs(q[1] - (LON - 0.006)) < 2e-4),
                "the home's ground was looked up");
    }

    @Test
    void aPointDeletedOnTheMapIsNeverUploadedFromTheOldPlan() throws Exception {
        double[] a = {LAT + 0.002, LON}, b = {LAT + 0.002, LON + 0.003}, c = {LAT + 0.004, LON + 0.003};
        route(a, b, c);
        planned();
        SwingUtilities.invokeAndWait(() -> {
            menuItem(c[0], c[1], "Route point 3: delete").doClick();
            assertFalse(window.planned(), "the plan of three points is gone with the third");
            assertFalse(upload().isEnabled(), "no UPLOAD until the two points are planned");
            upload().doClick();
        });
        assertTrue(link.blocks.isEmpty(), "nothing sent from the old plan");
        planned();
        click(upload());
        waitForOnSwing(() -> !link.blocks.isEmpty(), 5000, "sent");
        for (MissionItem m : items(link.blocks.get(0))) {
            assertTrue(Math.abs(m.x / 1e7 - c[0]) > 1e-4 || Math.abs(m.y / 1e7 - c[1]) > 1e-4, "point 3 is not in it: " + m.x + " " + m.y);
        }
    }

    @Test
    void theLastPointDeletedLeavesNothingToUpload() throws Exception {
        double[] a = {LAT + 0.002, LON};
        route(a);
        planned();
        SwingUtilities.invokeAndWait(() -> menuItem(a[0], a[1], "Route point 1: delete").doClick());
        Thread.sleep(500);
        SwingUtilities.invokeAndWait(() -> {
            assertFalse(window.planned());
            assertFalse(upload().isEnabled());
            assertFalse(go().isEnabled());
        });
    }

    @Test
    void clearWhileThePlanIsOutLeavesNoPlan() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            Route r = new Route("Test");
            r.add(LAT + 0.002, LON);
            r.add(LAT + 0.004, LON + 0.004);
            window.setRoute(r);
            window.setRoute(null); // CLEAR at once
        });
        Thread.sleep(1500);
        SwingUtilities.invokeAndWait(() -> {
            assertFalse(window.planned(), "the old route's plan came in after CLEAR: " + window.statusText());
            assertFalse(upload().isEnabled());
            assertNull(map.route());
        });
    }

    @Test
    void aPointsOwnHeightIsFlown() throws Exception {
        double[] a = {LAT + 0.002, LON}, b = {LAT + 0.002, LON + 0.003};
        route(a, b);
        planned();
        SwingUtilities.invokeAndWait(() -> menuItem(b[0], b[1], "Route point 2: its own height").doClick());
        SwingUtilities.invokeAndWait(() -> {
            javax.swing.JSpinner point = all(window.getContentPane(), javax.swing.JSpinner.class).get(2);
            assertTrue(point.isEnabled(), "point 2 selected");
            point.setValue(150.0);
            assertEquals(150, map.route().point(1).heightM(), 1e-9);
        });
        planned();
        click(upload());
        waitForOnSwing(() -> go().isEnabled(), 10_000, window.statusText());
        List<MissionItem> m = items(link.blocks.get(0));
        MissionItem hold = m.stream().filter(x -> x.command == MissionItem.NAV_LOITER_UNLIM).findFirst().orElseThrow();
        assertTrue(hold.z > 100 + 150 - 25, "the hold at point 2 is 150 m over its ground: " + hold.z);
    }

    // ------------------------------------------------------------------ what goes wrong

    @Test
    void itsReturnHeightClearsTheGroundAndIsReadBackBeforeGo() throws Exception {
        route(new double[]{LAT + 0.002, LON}, new double[]{LAT + 0.002, LON + 0.003});
        planned();
        double[] asked = new double[2];
        SwingUtilities.invokeAndWait(() -> window.setReturnPlan((min, la, lo, homeAmsl) -> {
            asked[0] = min;
            return min + 10; // another drone's way home crosses: a layer up
        }, dm -> asked[1] = dm));
        click(upload());
        waitForOnSwing(() -> go().isEnabled(), 10_000, "uploaded");
        assertEquals(1, link.rtlSet.size(), "RTL_ALT set once, after the route");
        // over the highest ground on the way home (at least home's own) by the route's height
        assertTrue(asked[0] >= new de.droiddrone.pc.route.Route("x").heightM() - 0.01, "RT-9 over the ground: " + asked[0]);
        assertEquals(Math.ceil((asked[0] + 10) * 10 - 1e-6) * 10, link.rtlSet.get(0), 0.01, "the planner's height, to the dm");
        assertEquals(link.rtlSet.get(0) / 10, (int) asked[1], "told back as read back");
        SwingUtilities.invokeAndWait(() -> assertTrue(window.statusText().contains("Comes home"), window.statusText()));
        // refused by the drone: no GO
        link.rtlRefused = true;
        click(upload());
        waitForOnSwing(() -> window.statusText().startsWith("Return height"), 10_000, "refused");
        // no GO of it without its return height: GO now sends it again first (2026-11-24) - never flies it as it is
        SwingUtilities.invokeAndWait(() -> assertFalse(window.routeOnDrone(), "no GO without its return height"));
    }

    @Test
    void theRallyPointGoesUpBeforeTheRouteOnlyWhenItChanged() throws Exception {
        route(new double[]{LAT + 0.002, LON}, new double[]{LAT + 0.002, LON + 0.003});
        planned();
        click(upload());
        waitForOnSwing(() -> go().isEnabled(), 10_000, "uploaded: " + window.statusText());
        assertEquals(List.of((int) MissionUpload.TYPE_RALLY, (int) MissionUpload.TYPE_MISSION), link.order, "the rally point first, then the route");
        click(upload());
        waitForOnSwing(() -> link.blocks.size() == 2 && go().isEnabled(), 10_000, "again: " + window.statusText());
        assertEquals(1, link.rallies.size(), "the same rally point is not sent again");
        SwingUtilities.invokeAndWait(() -> window.setRallyPlace((la, lo) -> new double[]{la + 0.0005, lo}));
        click(upload());
        waitForOnSwing(() -> link.blocks.size() == 3 && go().isEnabled(), 10_000, "moved: " + window.statusText());
        assertEquals(2, link.rallies.size(), "a new place goes up");
        assertEquals((int) MissionUpload.TYPE_RALLY, link.order.get(link.order.size() - 2));
        // the rally point refused: no route after it, no GO, UPLOAD again
        link.rallyFails = true;
        SwingUtilities.invokeAndWait(() -> window.setRallyPlace((la, lo) -> new double[]{la + 0.001, lo}));
        SwingUtilities.invokeAndWait(() -> {
            upload().doClick();
            assertFalse(go().isEnabled(), "no GO while the rally point goes up");
            assertFalse(upload().isEnabled());
        });
        waitForOnSwing(() -> window.statusText().startsWith("Rally point:"), 10_000, window.statusText());
        assertEquals(3, link.blocks.size(), "no route after a refused rally point");
        SwingUtilities.invokeAndWait(() -> {
            assertFalse(window.routeOnDrone(), "GO sends it again first");
            assertTrue(upload().isEnabled());
        });
    }

    @Test
    void aSecondUploadWhileTheFirstRunsSendsNothingAndGoWaits() throws Exception {
        route(new double[]{LAT + 0.002, LON}, new double[]{LAT + 0.002, LON + 0.003});
        planned();
        click(upload());
        waitForOnSwing(() -> go().isEnabled(), 10_000, "a first route up");
        link.phone = Phone.SLOW;
        link.blocks.clear();
        SwingUtilities.invokeAndWait(() -> {
            upload().doClick();
            assertFalse(go().isEnabled(), "no GO on the route before while a new one goes up");
            assertFalse(upload().isEnabled());
            upload().doClick();
            go().doClick();
        });
        waitForOnSwing(() -> go().isEnabled(), 10_000, "the second up: " + window.statusText());
        assertEquals(1, link.blocks.stream().map(b -> (b[1] & 0xff) << 8 | (b[2] & 0xff)).distinct().count(), "one block");
        assertTrue(link.commands.isEmpty(), "GO sent nothing meanwhile");
    }

    @Test
    void thePhoneSilentOrFailingLeavesNoGo() throws Exception {
        route(new double[]{LAT + 0.002, LON}, new double[]{LAT + 0.002, LON + 0.003});
        planned();
        link.phone = Phone.FAILS;
        click(upload());
        waitForOnSwing(() -> window.statusText().startsWith("Route upload failed"), 10_000, window.statusText());
        assertTrue(window.statusText().contains("item 3 refused"));
        SwingUtilities.invokeAndWait(() -> {
            assertFalse(window.routeOnDrone(), "GO sends it again first");
            assertTrue(upload().isEnabled(), "UPLOAD again");
        });
        link.phone = Phone.SILENT;
        click(upload());
        waitForOnSwing(() -> window.statusText().startsWith("The phone didn't answer"), 25_000, window.statusText());
        SwingUtilities.invokeAndWait(() -> {
            assertFalse(window.routeOnDrone(), "GO sends it again first");
            assertTrue(upload().isEnabled());
        });
    }

    @Test
    void theDroneTookOffAndMovedSinceThePlan() throws Exception {
        route(new double[]{LAT + 0.004, LON}, new double[]{LAT + 0.004, LON + 0.003});
        planned(); // on the ground at LAT, LON
        link.t.armed = true;
        link.at(LAT + 0.002, LON + 0.001); // in the air, 230 m on
        click(upload());
        assertTrue(link.blocks.isEmpty(), "not the ground plan from the old start");
        assertTrue(window.statusText().contains("moved"), window.statusText());
        planned();
        click(upload());
        waitForOnSwing(() -> !link.blocks.isEmpty(), 5000, "sent");
        List<MissionItem> m = items(link.blocks.get(0));
        assertTrue(m.stream().noneMatch(x -> x.command == MissionItem.NAV_TAKEOFF), "in the air: no take-off");
        assertNotEquals(MissionItem.NAV_LAND, m.get(m.size() - 1).command, "and it holds at the end, not lands");
    }

    @Test
    void aWatchingPcSendsNothingEvenAtAClick() throws Exception {
        route(new double[]{LAT + 0.002, LON}, new double[]{LAT + 0.002, LON + 0.003});
        planned();
        watching = true;
        waitForOnSwing(() -> !upload().isVisible(), 3000, "hidden");
        SwingUtilities.invokeAndWait(() -> {
            for (JButton b : window.sendButtons()) {
                assertFalse(b.isEnabled(), b.getText() + ": grey too (a hidden button still clicks)");
                b.doClick();
            }
        });
        Thread.sleep(300);
        assertTrue(link.blocks.isEmpty());
        assertTrue(link.commands.isEmpty());
    }

    @Test
    void aHundredAndTwentyPoints() throws Exception {
        double[][] pts = new double[120][];
        for (int i = 0; i < pts.length; i++) pts[i] = new double[]{LAT + 0.001 + (i % 2) * 0.0008, LON + i * 0.0004};
        route(pts);
        planned();
        click(upload());
        waitForOnSwing(() -> go().isEnabled(), 15_000, window.statusText());
        assertTrue(items(link.blocks.get(0)).size() > 120, "every point in it");
    }

    @Test
    void overTheAntimeridianTheGroundIsLookedUpThereOnly() throws Exception {
        link.at(-16.75, 179.9990);
        link.t.home = new FcTelemetry.Home(-16.75, 179.9990, MonoClock.ms());
        route(new double[]{-16.75, 179.9996}, new double[]{-16.75, -179.9996});
        planned();
        assertFalse(lookedUp.isEmpty());
        for (double[] p : lookedUp) assertTrue(Math.abs(p[1]) > 179.99, "looked up at " + p[0] + ", " + p[1] + ": the long way round");
    }

    @Test
    void noGroundHeightsToBeHadStopsAsking() throws Exception {
        offline = true;
        route(new double[]{LAT + 0.002, LON}, new double[]{LAT + 0.002, LON + 0.003});
        waitForOnSwing(() -> window.statusText().contains("can't plan"), 10_000, window.statusText());
        int asked = lookedUp.size();
        Thread.sleep(1500);
        assertEquals(asked, lookedUp.size(), "not asked again and again");
        assertFalse(window.planned());
    }

    @Test
    void aRouteFileCantGoUnderTheFloorOrOffTheScale() {
        Route r = Route.fromText("draupne-route 1\nname x\nheight Infinity\nsmoothing NaN\npoint 59.9 10.7 2.0\npoint 59.91 10.71 -\n");
        assertEquals(Route.DEFAULT_HEIGHT_M, r.heightM(), "an infinite height is not taken");
        assertEquals(Route.DEFAULT_SMOOTHING_M, r.smoothingM());
        assertEquals(Route.MIN_HEIGHT_M, r.point(0).heightM(), "2 m from a file: the floor, as on the map");
        assertFalse(r.point(1).hasOwnHeight());
        assertThrows(IllegalArgumentException.class, () -> Route.fromText("draupne-route 1\npoint NaN 10 -\n"));
        assertThrows(IllegalArgumentException.class, () -> Route.fromText("draupne-route 1\npoint 59 10 Infinity\n"));
        r.setOwnHeight(1, Double.POSITIVE_INFINITY);
        assertFalse(r.point(1).hasOwnHeight());
    }

    // ------------------------------------------------------------------ review 2026-11-25 (D3, D7 - D9, D11)

    private static boolean missionStart(byte[] c) {
        return FcCommand.read(c, c.length).kind == FcCommand.MISSION_START;
    }

    /** D3: a route uploaded to one drone, then another flown here - GO sent MISSION_START to the other, without its route. */
    @Test
    void goOnAnotherDroneSendsItTheRouteFirstNeverStartsWhatItHasnt() throws Exception {
        route(new double[]{LAT + 0.002, LON}, new double[]{LAT + 0.002, LON + 0.003});
        planned();
        click(upload());
        waitForOnSwing(() -> window.routeOnDrone(), 10_000, "on A: " + window.statusText());
        StandInLink a = link;
        StandInLink b = new StandInLink(); // TAKE CONTROL / NEW LEAD / a connect: another drone flown here
        b.at(LAT, LON);
        b.t.home = new FcTelemetry.Home(LAT, LON, MonoClock.ms());
        link = b;
        click(go());
        assertTrue(b.commands.isEmpty(), "B never got this route: no MISSION_START to it");
        waitForOnSwing(() -> !b.blocks.isEmpty(), 20_000, "GO sends B the route first: " + window.statusText());
        Thread.sleep(500);
        assertFalse(b.rallies.isEmpty(), "and its own rally point");
        assertTrue(b.commands.isEmpty(), "B on the ground: it waits to be armed");
        assertTrue(a.commands.isEmpty(), "A: nothing");
        a.close();
    }

    /** D3: FLY HERE's route going up to A while the pilot takes B - the GO at its end went to B. */
    @Test
    void flyHereGoesOnlyToTheDroneItWentUpTo() throws Exception {
        link.t.armed = true;
        link.phone = Phone.SLOW;
        StandInLink a = link;
        SwingUtilities.invokeAndWait(() -> window.flyHereAuto(LAT + 0.003, LON + 0.002));
        waitForOnSwing(() -> !a.blocks.isEmpty(), 20_000, "going up to A: " + window.statusText());
        StandInLink b = new StandInLink();
        b.at(LAT, LON);
        b.t.armed = true;
        link = b;
        Thread.sleep(3000); // A's upload done, its return height set
        assertTrue(b.commands.stream().noneMatch(RouteWindowTest::missionStart), "B never got this route");
        assertTrue(a.commands.stream().noneMatch(RouteWindowTest::missionStart), "nor A: the pilot flies B now");
        a.close();
    }

    /** D3: GO on a route already on the drone - it took off and moved since: planned and sent again, never the old start's. */
    @Test
    void goOnTheRouteOnTheDroneChecksWhereItIsNow() throws Exception {
        route(new double[]{LAT + 0.004, LON}, new double[]{LAT + 0.004, LON + 0.003});
        planned();
        click(upload());
        waitForOnSwing(() -> window.routeOnDrone(), 10_000, "on the drone: " + window.statusText());
        link.t.armed = true;
        link.t.alt = new FcTelemetry.Altitude(40, 0);
        link.at(LAT + 0.002, LON + 0.001); // up, 230 m on
        click(go());
        assertTrue(link.commands.isEmpty(), "not the ground plan from the old start");
        waitForOnSwing(() -> !link.commands.isEmpty(), 20_000, "planned again, sent, flown: " + window.statusText());
        assertEquals(2, link.blocks.size(), "a second route went up first");
        assertTrue(items(link.blocks.get(1)).stream().noneMatch(x -> x.command == MissionItem.NAV_TAKEOFF), "in the air: no take-off");
    }

    /** D7: the route edited while FLY HERE looked up the home's ground - the edited route was uploaded and flown by itself. */
    @Test
    void anEditDuringTheHomesGroundLookupStopsFlyHere() throws Exception {
        link.t.armed = true;
        double hLat = LAT - 0.006, hLon = LON - 0.006;
        link.t.home = new FcTelemetry.Home(hLat, hLon, MonoClock.ms());
        slowMs = 2500;
        slow = (la, lo) -> Math.abs(la - hLat) < 2e-4 && Math.abs(lo - hLon) < 2e-4;
        SwingUtilities.invokeAndWait(() -> window.flyHereAuto(LAT + 0.003, LON + 0.002));
        waitForOnSwing(() -> window.statusText().startsWith("Ground height at home"), 20_000, window.statusText());
        SwingUtilities.invokeAndWait(() -> {
            assertFalse(upload().isEnabled(), "busy: no UPLOAD during the lookup");
            assertFalse(go().isEnabled(), "nor GO");
            all(window.getContentPane(), javax.swing.JSpinner.class).get(0).setValue(80.0); // the pilot's edit
        });
        Thread.sleep(5000);
        assertTrue(link.commands.isEmpty(), "edited: not flown by itself - " + window.statusText());
        assertTrue(link.blocks.isEmpty(), "nor sent");
    }

    /** D8: the route changed while the terrain of the one before was looked up - the new one was never planned. */
    @Test
    void aRouteChangedDuringTheTerrainLookupIsPlannedAfterIt() throws Exception {
        slow = (la, lo) -> lo < LON - 0.004;
        route(new double[]{LAT, LON - 0.008});
        waitForOnSwing(() -> lookedUp.stream().anyMatch(q -> q[1] < LON - 0.004), 20_000, "in the slow part: " + window.statusText());
        route(new double[]{LAT + 0.002, LON + 0.002}); // another, while the first's lookup runs
        waitForOnSwing(() -> window.planned(), 20_000, "the new route planned: " + window.statusText());
        SwingUtilities.invokeAndWait(() -> assertEquals(LON + 0.002, map.route().point(0).lon(), 1e-9));
    }

    /** D9: armed on the ground the route needs its take-off - ArduPilot refuses AUTO without one. */
    @Test
    void armedOnTheGroundTheRouteTakesOff() throws Exception {
        link.t.armed = true;
        link.t.alt = new FcTelemetry.Altitude(0.2, 0);
        route(new double[]{LAT + 0.002, LON}, new double[]{LAT + 0.002, LON + 0.003});
        planned();
        click(upload());
        waitForOnSwing(() -> window.routeOnDrone(), 10_000, window.statusText());
        assertEquals(MissionItem.NAV_TAKEOFF, items(link.blocks.get(0)).get(1).command, "armed, still on the ground: it takes off");
    }

    /** D9: "flying the route" only once its telemetry says AUTO; else AUTO NOT TAKEN after a few seconds. */
    @Test
    void goSaysFlyingOnlyOnceTheDroneIsInAuto() throws Exception {
        link.t.armed = true;
        link.t.alt = new FcTelemetry.Altitude(40, 0);
        link.t.mode = de.droiddrone.pc.ArduModes.LOITER;
        route(new double[]{LAT + 0.002, LON}, new double[]{LAT + 0.002, LON + 0.003});
        planned();
        click(upload());
        waitForOnSwing(() -> window.routeOnDrone(), 10_000, window.statusText());
        click(go());
        assertFalse(link.commands.isEmpty(), "sent");
        assertFalse(window.statusText().contains("flying"), "not in AUTO yet: " + window.statusText());
        waitForOnSwing(() -> window.statusText().startsWith("AUTO NOT TAKEN"), 10_000, window.statusText());
        link.commands.clear();
        click(go());
        link.t.mode = de.droiddrone.pc.ArduModes.AUTO;
        waitForOnSwing(() -> window.statusText().contains("flying the route"), 5000, window.statusText());
    }

    /** D11: the window shut during FLY HERE - it went on, uploaded and flew with the window closed. */
    @Test
    void closingTheWindowStopsFlyHere() throws Exception {
        link.t.armed = true;
        SwingUtilities.invokeAndWait(() -> {
            window.flyHereAuto(LAT + 0.003, LON + 0.002);
            window.dispatchEvent(new java.awt.event.WindowEvent(window, java.awt.event.WindowEvent.WINDOW_CLOSING));
        });
        Thread.sleep(3000);
        assertTrue(link.commands.isEmpty(), "not flown with the window shut");
        assertTrue(link.blocks.isEmpty(), "nor sent");
        assertTrue(logged.stream().anyMatch(s -> s.contains("FLY HERE")), "the log says so: " + logged);
    }

    private static <T extends Component> List<T> all(Component root, Class<T> type) {
        List<T> out = new java.util.ArrayList<>();
        collect(root, type, out);
        return out;
    }

    private static <T extends Component> void collect(Component c, Class<T> type, List<T> out) {
        if (type.isInstance(c)) out.add(type.cast(c));
        if (c instanceof java.awt.Container k) for (Component x : k.getComponents()) collect(x, type, out);
    }

}
