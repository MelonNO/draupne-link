package de.droiddrone.pc.gui;

import de.droiddrone.common.FcCommand;
import de.droiddrone.common.FleetCmd;
import de.droiddrone.common.FleetStatus;
import de.droiddrone.common.MissionBlock;
import de.droiddrone.common.MissionUpload;
import de.droiddrone.common.launch.LaunchSequence;
import de.droiddrone.common.launch.LaunchWire;
import de.droiddrone.pc.ArduModes;
import de.droiddrone.pc.MonoClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25, the code review's DISPATCH findings (D4 - D6, D15): one drone marked SAFE TO AUTOLAUNCH, DISPATCHed over
 * flat ground through a fake phone on loopback that answers as the fleet role does (its rally point and route read
 * back, its return height, its mark, its launch, MISSION_START into AUTO) - or doesn't, as each test says. Names made up.
 */
class DispatchReviewTest {
    static final double LAT = 60.0, LON = 10.0;
    private final List<String> log = new CopyOnWriteArrayList<>();
    private final List<String> previews = new CopyOnWriteArrayList<>();
    /** Run on Swing's thread while the preview is open (the pilot's other clicks meanwhile). */
    private volatile Runnable duringPreview = () -> { };
    private volatile de.droiddrone.pc.route.TerrainSource terrain = (la, lo) -> 100;
    private volatile de.droiddrone.pc.route.TerrainFill.Lookup tiles;
    private FleetOps ops;
    private Phone phone;

    @AfterEach
    void close() {
        if (ops != null) ops.close();
        if (phone != null) phone.close();
    }

    private void start() throws Exception {
        phone = new Phone();
        ops = new FleetOps(new FleetOps.Host() {
            public String flownPhone() {
                return null;
            }

            public InetSocketAddress addressOf(String p) {
                return "D1".equals(p) ? phone.at : null;
            }

            public String key() {
                return "DD";
            }

            public void log(String line) {
                log.add(line);
            }

            public void alert(String text) {
                log.add("! " + text);
            }

            public void flyNow(String p) {
            }

            public boolean confirm(String question) {
                return true;
            }

            public boolean confirmTitled(String title, String text) {
                previews.add(text);
                duringPreview.run();
                return true;
            }

            public long checkInWaitMs(String p) {
                return 0;
            }

            public int gpsFix(String p) {
                return 1;
            }

            public de.droiddrone.pc.route.TerrainSource terrain() {
                return terrain;
            }

            public de.droiddrone.pc.route.TerrainFill.Lookup terrainTiles() {
                return tiles;
            }
        });
        ops.linkForTests();
        ops.markForTests("D1", 7, LAT, LON);
        tickUntil(() -> ops.statusForTests("D1") != null && ops.markTaken("D1"), 5000, "its first report");
    }

    private double[] there() {
        return de.droiddrone.common.group.GeoLocal.offset(LAT, LON, 0, 250);
    }

    private void dispatch() throws Exception {
        double[] t = there();
        SwingUtilities.invokeAndWait(() -> ops.dispatch(t[0], t[1]));
    }

    /** The window's once-a-second ticks (faster here) until it holds; false: it never did. */
    private boolean tickUntil(java.util.function.BooleanSupplier what, long ms, String why) throws Exception {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            SwingUtilities.invokeAndWait(ops::tickReserves);
            if (what.getAsBoolean()) return true;
            Thread.sleep(150);
        }
        return what.getAsBoolean();
    }

    private void ticks(long ms) throws Exception {
        tickUntil(() -> false, ms, "");
    }

    private String state() throws Exception {
        String[] s = new String[1];
        SwingUtilities.invokeAndWait(() -> s[0] = ops.stateOf("D1"));
        return s[0];
    }

    private void unmark() {
        for (javax.swing.JMenuItem i : ops.items("D1")) if (i.getText().startsWith(FleetOps.UNMARK_ITEM)) i.doClick();
    }

    /** D4: its mark taken off while the preview was open - it was dispatched all the same. */
    @Test
    void aDroneUnmarkedDuringThePreviewIsNotSent() throws Exception {
        start();
        duringPreview = this::unmark;
        dispatch();
        assertTrue(tickUntil(() -> previews.size() == 1, 10_000, "previewed"), log.toString());
        ticks(3000);
        assertNull(state(), "not dispatched: " + log);
        assertTrue(phone.routes.isEmpty(), "no route sent to it");
    }

    /** D4: the mark gone before its launch - the dispatch waited for ever, FLEET said READY for good. */
    @Test
    void theMarkGoneBeforeTheLaunchEndsTheDispatch() throws Exception {
        start();
        dispatch();
        assertTrue(tickUntil(() -> previews.size() == 1, 10_000, "previewed"), log.toString());
        SwingUtilities.invokeAndWait(this::unmark);
        tickUntil(() -> log.stream().anyMatch(s -> s.startsWith("! DISPATCH: D1")), 10_000, "said");
        assertNull(state(), "its dispatch is over: " + log);
        assertTrue(log.stream().anyMatch(s -> s.startsWith("! DISPATCH: D1")), "the pilot told: " + log);
        assertEquals(0, phone.launches.get(), "never launched");
    }

    /** D4: its route upload failed - the entry stayed: FLEET said HOLDING for a drone on the ground. */
    @Test
    void aFailedRouteUploadEndsTheDispatch() throws Exception {
        start();
        phone.failRoute = true;
        dispatch();
        assertTrue(tickUntil(() -> log.stream().anyMatch(s -> s.contains("route upload failed")), 15_000, "failed"), log.toString());
        ticks(1000);
        String st = state();
        assertNotNull(st);
        assertTrue(st.startsWith("RESERVE"), "a reserve on the ground again, no dispatch word: " + st);
    }

    /** D5: a second DISPATCH while the first plans planned and sent the same drone again. */
    @Test
    void aSecondDispatchWhileTheFirstPlansTakesNothing() throws Exception {
        start();
        CountDownLatch slow = new CountDownLatch(1);
        terrain = (la, lo) -> {
            try {
                slow.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return 100;
        };
        dispatch();
        double[] t = there();
        SwingUtilities.invokeAndWait(() -> assertTrue(ops.placeItems(t[0], t[1]).isEmpty(), "being planned: not offered again"));
        dispatch(); // the pilot's second click all the same
        slow.countDown();
        assertTrue(tickUntil(() -> !previews.isEmpty(), 10_000, "previewed"), log.toString());
        ticks(1500);
        assertEquals(1, previews.size(), "planned once: " + previews);
    }

    /** D5: the terrain lookup says how far it got (in flight it is slow). */
    @Test
    void dispatchSaysItLooksUpTheTerrain() throws Exception {
        start();
        terrain = new de.droiddrone.pc.route.TerrainStore(null);
        tiles = (la, lo) -> 100.0;
        dispatch();
        assertTrue(tickUntil(() -> !previews.isEmpty(), 15_000, "previewed"), log.toString());
        assertTrue(log.stream().anyMatch(s -> s.startsWith("DISPATCH: looking up")), log.toString());
    }

    /** D6: MISSION_START went once (one datagram) - lost, the drone held at its launch layer in GUIDED for good. */
    @Test
    void missionStartGoesAgainUntilTheDroneIsInAuto() throws Exception {
        start();
        phone.takeAuto = false;
        dispatch();
        assertTrue(tickUntil(() -> phone.starts.get() > 0, 20_000, "started"), log.toString());
        ticks(3500);
        assertTrue(phone.starts.get() >= 3, "again once a second: " + phone.starts.get());
        phone.takeAuto = true;
        tickUntil(() -> phone.mode == ArduModes.AUTO, 3000, "in AUTO");
        ticks(500);
        int n = phone.starts.get();
        ticks(2500);
        assertEquals(n, phone.starts.get(), "in AUTO: no more");
        assertTrue(log.stream().noneMatch(s -> s.contains("AUTO NOT TAKEN")), log.toString());
    }

    /** D6: never in AUTO: the pilot told after about 10 s, the log and the OSD. */
    @Test
    void noAutoIsSaid() throws Exception {
        start();
        phone.takeAuto = false;
        dispatch();
        assertTrue(tickUntil(() -> phone.starts.get() > 0, 20_000, "started"), log.toString());
        SwingUtilities.invokeAndWait(() -> ops.tickDispatch(MonoClock.ms() + 11_000));
        assertTrue(log.stream().anyMatch(s -> s.startsWith("! DISPATCH: D1") && s.contains("AUTO")), log.toString());
        SwingUtilities.invokeAndWait(() -> ops.refreshOsd(null, MonoClock.ms()));
        assertNotNull(ops.osd().notice());
        assertTrue(ops.osd().notice().contains("AUTO"), ops.osd().notice());
    }

    /** D15: GROUP FLIGHT listed a dispatched drone, its launch order out, as a RESERVE. */
    @Test
    void aDispatchedDroneIsNoReserveInGroupFlight() throws Exception {
        start();
        phone.answerLaunch = false;
        dispatch();
        assertTrue(tickUntil(() -> phone.launches.get() > 0, 20_000, "launch ordered"), log.toString());
        FleetOps.GroupView[] v = new FleetOps.GroupView[1];
        SwingUtilities.invokeAndWait(() -> v[0] = ops.groupView());
        for (FleetOps.GroupRow r : v[0].rows()) assertFalse(r.name().equals("D1") && r.role().equals("RESERVE"), "listed: " + v[0].rows());
    }

    /** A fleet phone on loopback: answers every command with a report (and keeps reporting), as the fleet role does. */
    private static final class Phone {
        final DatagramSocket s;
        final InetSocketAddress at;
        final MissionBlock.Assembler parts = new MissionBlock.Assembler();
        final List<Integer> routes = new CopyOnWriteArrayList<>();
        final AtomicInteger starts = new AtomicInteger(), launches = new AtomicInteger();
        volatile InetSocketAddress pc;
        volatile int block, blockState, rtlDm = -1, mode = ArduModes.LOITER;
        volatile boolean failRoute, answerLaunch = true, takeAuto = true, armed;

        Phone() throws Exception {
            s = new DatagramSocket(0, InetAddress.getLoopbackAddress());
            s.setSoTimeout(200);
            at = new InetSocketAddress(InetAddress.getLoopbackAddress(), s.getLocalPort());
            Thread t = new Thread(this::run, "fakeFleetPhone");
            t.setDaemon(true);
            t.start();
        }

        void close() {
            s.close();
        }

        private void run() {
            byte[] buf = new byte[2048];
            while (!s.isClosed()) {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    s.receive(p);
                } catch (java.net.SocketTimeoutException quiet) {
                    if (pc != null) report();
                    continue;
                } catch (java.io.IOException e) {
                    continue;
                }
                FleetCmd c = FleetCmd.read(p.getData(), p.getLength());
                if (c == null) continue;
                pc = new InetSocketAddress(p.getAddress(), p.getPort());
                switch (c.inner()) {
                    case MissionBlock.PACKET -> {
                        MissionBlock.Part part = MissionBlock.readPart(c.data, c.at + 1, c.length - 1);
                        MissionBlock whole = part == null ? null : parts.offer(part);
                        if (whole != null) {
                            boolean route = whole.missionType == MissionUpload.TYPE_MISSION;
                            if (route) routes.add(whole.blockId);
                            block = whole.blockId;
                            blockState = route && failRoute ? MissionUpload.FAILED : MissionUpload.DONE;
                        }
                    }
                    case FleetCmd.RETURN -> rtlDm = (int) Math.round(FleetCmd.readReturnHeight(c) * 10);
                    case FleetCmd.MARK -> {
                        byte[] d = c.data;
                        int a = c.at;
                        LaunchWire.Status st = new LaunchWire.Status();
                        st.markId = (d[a + 1] & 0xff) << 24 | (d[a + 2] & 0xff) << 16 | (d[a + 3] & 0xff) << 8 | (d[a + 4] & 0xff);
                        st.markValid = st.markId != 0;
                        send(status(st));
                    }
                    case FleetCmd.LAUNCH -> {
                        LaunchWire.Order o = LaunchWire.decodeOrder(c.data, c.at + 1, c.length - 1);
                        if (o == null || o.kind != LaunchWire.KIND_LAUNCH) break;
                        launches.incrementAndGet();
                        if (!answerLaunch) break;
                        armed = true;
                        mode = ArduModes.GUIDED;
                        LaunchWire.Status st = new LaunchWire.Status();
                        st.callId = o.callId;
                        st.markId = o.markId;
                        st.state = LaunchSequence.ON_THE_WAY;
                        st.passedFloor = st.armed = st.connected = true;
                        st.heightM = o.approachHeightM;
                        send(status(st));
                    }
                    case FcCommand.PACKET -> {
                        byte[] inner = java.util.Arrays.copyOfRange(c.data, c.at, c.at + c.length);
                        FcCommand f = FcCommand.read(inner, inner.length);
                        if (f != null && f.kind == FcCommand.MISSION_START) {
                            starts.incrementAndGet();
                            if (takeAuto) mode = ArduModes.AUTO;
                        }
                    }
                    default -> {
                    }
                }
                report();
            }
        }

        private void report() {
            FleetStatus r = new FleetStatus();
            r.lat = LAT;
            r.lon = LON;
            r.altAmsl = armed ? 160 : 100;
            r.homeAmsl = 100;
            r.battery = 80;
            r.flags = FleetStatus.GNSS | (armed ? FleetStatus.ARMED : FleetStatus.LANDED);
            r.mode = mode;
            r.routeBlock = block;
            r.routeState = blockState;
            r.rtlAltDm = rtlDm;
            send(r.encode());
        }

        private static byte[] status(LaunchWire.Status st) {
            byte[] e = LaunchWire.encode(st);
            byte[] out = new byte[1 + e.length];
            out[0] = FleetCmd.LAUNCH_STATUS;
            System.arraycopy(e, 0, out, 1, e.length);
            return out;
        }

        private void send(byte[] d) {
            InetSocketAddress to = pc;
            if (to == null) return;
            try {
                s.send(new DatagramPacket(d, d.length, to.getAddress(), to.getPort()));
            } catch (java.io.IOException ignored) {
            }
        }
    }
}
