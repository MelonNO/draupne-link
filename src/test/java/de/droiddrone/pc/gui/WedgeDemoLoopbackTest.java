package de.droiddrone.pc.gui;

import de.droiddrone.common.FcCommand;
import de.droiddrone.common.FcInfo;
import de.droiddrone.pc.ArmSwitch;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.FleetSwitches;
import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.Names;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.RcMapper;
import de.droiddrone.pc.RcSession;
import de.droiddrone.pc.air.GroupLink;
import de.droiddrone.pc.air.virt.VirtualFleetPhone;
import de.droiddrone.pc.fleet.DemoCamera;
import de.droiddrone.pc.fleet.Fleet;
import de.droiddrone.pc.fleet.VirtualDrone;
import de.droiddrone.pc.fleet.WedgeDrones;
import de.droiddrone.pc.setup.ardu.TunnelWire;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.JMenuItem;
import javax.swing.SwingUtilities;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-26 (Q-99 flyable demo): DEMO's wedge end to end on loopback - its drones ({@link WedgeDrones}) flown by the
 * PC's own parts as the window wires them: the real ControlLink and RcSession (the ARM gate, the mode switch, the radio's
 * DISCARD LEAD and CALL RESERVE switches) at 50 frames a second, the window's fleet logic (FleetOps: its items, its
 * switch, its ticks), the hand-over to a new lead as MainWindow.handOverTo does it. Real time; names and places made up.
 * <p>
 * 2026-11-27 Q-99 demo, shared world (the pilot: "Remove the already spawned wedge ... let other drones be called to
 * demonstrate the wedge"): every one starts on the ground, marked SAFE TO AUTOLAUNCH. The pilot takes one off (PILOT UAV,
 * ARM with the throttle down, up) and builds the wedge round it with CALL RESERVE - the first call with no group comes to
 * the drone flown here and forms the group round it, the next ones join from below; it follows; DISCARD LEAD hands the
 * sticks on. A Betaflight drone flown here (one of DEMO's six, a VirtualDrone on the real link) can't have a group formed
 * round it: its CALL RESERVE says why with no group, and calls into the group once one flies. The end leaves nothing.
 */
class WedgeDemoLoopbackTest {
    static final double LAT = 60.0, LON = 10.0;
    /** The radio's frame: roll, pitch, yaw, throttle, ARM (AUX1), AUX2, AUX3, the mode switch (AUX4), DISCARD LEAD (AUX5), CALL RESERVE (AUX6). */
    static final int ARM = 4, MODE = 7, DISCARD = 8, RESERVE = 9, CHANNELS = 10;
    /** Into the CALL RESERVE log line's "no group yet - it comes to X" once the call went (FleetOps.callReserves). */
    static final String NO_GROUP_YET = "CALL RESERVE: no group yet";
    private static final InetAddress LOOP = InetAddress.getLoopbackAddress();

    private final PcConfig config = PcConfig.defaults();
    private final List<String> log = new CopyOnWriteArrayList<>();
    private final RcMapper mapper;
    private Fleet fleet;
    private WedgeDrones drones;
    private FleetOps ops;
    private volatile ControlLink link;
    private volatile RcSession session;
    private volatile String flown;
    private int pcPort;
    /**
     * The radio as the pilot holds it (microseconds); the thread below sends it to the session in use. 2026-11-27 Q-99
     * demo, shared world: at rest as a pilot connects to a drone on the ground - throttle down, ARM off, POS HOLD.
     */
    private final int[] radio = {1500, 1500, 1500, 1000, 1000, 1000, 1000, 2000, 1000, 1000};
    private volatile boolean sending;
    /** 2026-11-27 Q-99 demo, shared world: no radio - the frames are DEMO's own keys' (WedgeDemo.keySticks). */
    private volatile WedgeDemo keys;
    private Thread sticks;
    private final AtomicInteger videoConfigs = new AtomicInteger(), videoFragments = new AtomicInteger();
    /** 2026-11-27 Q-99 demo, shared world: DEMO's Betaflight drones (its six) on their own loopback addresses, by name. */
    private final Map<String, VirtualDrone> six = new ConcurrentHashMap<>();

    WedgeDemoLoopbackTest() throws java.io.IOException {
        String[] specs = new String[CHANNELS];
        for (int i = 0; i < CHANNELS; i++) specs[i] = "axis" + i;
        mapper = new RcMapper(specs);
    }

    @BeforeEach
    void setUp() throws Exception {
        try (DatagramSocket s = new DatagramSocket(0, LOOP)) {
            pcPort = s.getLocalPort(); // the PC's link port: the same for every link, as config.getPort() in the app
        }
        fleet = new Fleet(config, null, log::add);
        fleet.setGroundAmsl(WedgeDrones.GROUND); // DEMO's one ground (DemoMode)
        drones = new WedgeDrones(fleet, LAT, LON, ARM, MODE, log::add);
        ops = ops();
        sending = true;
        sticks = new Thread(() -> {
            while (sending) {
                RcSession s = session;
                WedgeDemo k = keys;
                short[] frame = k == null || s == null ? null : k.keySticks(flown);
                if (frame != null) s.onStandIn(frame); // no radio: the keys' frame, as MainWindow's input listener
                else if (s != null) s.onInput(state());
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "testRadio");
        sticks.setDaemon(true);
        sticks.start();
    }

    @AfterEach
    void tearDown() throws Exception {
        sending = false;
        if (sticks != null) sticks.join(1000);
        ControlLink l = link;
        if (l != null) l.close();
        if (keys != null) SwingUtilities.invokeAndWait(() -> keys.close());
        if (ops != null) ops.close();
        if (drones != null) drones.close();
        if (fleet != null) fleet.close();
    }

    private Joystick.State state() {
        float[] axes = new float[CHANNELS];
        synchronized (radio) {
            for (int i = 0; i < CHANNELS; i++) axes[i] = (radio[i] - 1000) / 500f - 1f;
        }
        return new Joystick.State(axes, new boolean[0]);
    }

    private void radio(int channel, int us) {
        synchronized (radio) {
            radio[channel] = us;
        }
    }

    // ------------------------------------------------------------------ the window, as MainWindow wires it

    /** Where a drone is reached: a wedge drone's own loopback address (127.0.0.61 up), or one of the six's. */
    private InetSocketAddress addressOf(String phone) {
        VirtualDrone v = phone == null ? null : six.get(phone);
        if (v != null) return new InetSocketAddress(v.address(), v.port());
        return drones.addressOf(phone);
    }

    /** CONNECT (or a hand-over's fast connect): the link on the PC's port, its session wired as MainWindow.connect does. */
    private void connect(String phone, boolean handOver, boolean flying) {
        ControlLink was = link;
        RcSession old = session;
        session = null;
        link = null;
        if (was != null) was.close();
        InetSocketAddress to = addressOf(phone); // as the name map gives it
        ControlLink l = new ControlLink(config, to.getAddress(), to.getPort(), pcPort);
        if (handOver) l.handOver();
        l.setEvents(e -> log.add("LINK: " + e));
        l.setVideoListener(new ControlLink.VideoListener() {
            public void onVideoConfig(int width, int height, boolean hevc, boolean frontCamera, byte[] codecConfig) {
                if (width == 1280 && height == 720 && !hevc) videoConfigs.incrementAndGet();
            }

            public void onVideoFragment(boolean keyFrame, short frameNum, int offset, int frameSize, byte[] buf, int dataOffset, int length) {
                videoFragments.incrementAndGet();
            }
        }, false);
        try {
            l.start();
        } catch (java.io.IOException e) {
            throw new RuntimeException(e);
        }
        RcSession s = new RcSession(l, mapper, e -> log.add("PC: " + e), (ArmSwitch) null);
        if (handOver && old != null) { // F-134: the same radio flies the new lead
            Boolean rescue = old.rescueSwitch();
            if (rescue != null) s.carryRescueSwitch(rescue);
        }
        if (handOver && flying) s.handedOver();
        s.setFleetSwitches(new FleetSwitches(FleetSwitches.DEFAULT_DISCARD_LEAD_AUX, FleetSwitches.DEFAULT_CALL_RESERVE_AUX), ops::onSwitch);
        s.setModeSwitchIndex(MODE);
        s.setModeCommand(mode -> l.sendFcCommand(FcCommand.mode(mode)));
        s.setModeKeptFcMode(() -> arduMode(l));
        s.setArduArmGate(ARM, -1, () -> {
            FcTelemetry.Status st = l.getTelemetry().getStatus();
            return l.getTelemetry().fromArduPilot() || st != null && st.isArduPilot();
        });
        link = l;
        flown = phone;
        session = s;
    }

    private static int arduMode(ControlLink l) {
        if (l == null) return -1;
        FcTelemetry.Status st = l.getTelemetry().getStatus();
        return st != null && MonoClock.ms() - st.receivedAt() < RcSession.FC_ARMED_FRESH_MS ? l.getTelemetry().getArduMode() : -1;
    }

    /** The window's fleet logic with a host as MainWindow's: the link above, the radio's session, the drones' addresses. */
    private FleetOps ops() {
        return new FleetOps(new FleetOps.Host() {
            public String flownPhone() { // as the window: once the link knows its FC is ArduPilot
                ControlLink l = link;
                return l == null || l.getFcInfo() == null || l.getFcInfo().getFcVariant() != FcInfo.FC_VARIANT_ARDUPILOT ? null : flown;
            }

            public String flownAny() { // 2026-11-27 Q-99 demo, shared world: as the window - whatever its FC
                return link == null ? null : flown;
            }

            public boolean flownArmed() {
                ControlLink l = link;
                return l != null && l.getTelemetry().isArmedNow(MonoClock.ms(), 3000);
            }

            public double[] flownPosition() {
                ControlLink l = link;
                FcTelemetry.Gps g = l == null ? null : l.getTelemetry().getGps();
                return g != null && g.positionOk() ? new double[]{g.latDeg(), g.lonDeg()} : null;
            }

            public String flyOutTo(String drone, double lat, double lon, double altAmsl, double speedMs) {
                return flyOutTo(drone, lat, lon, altAmsl, speedMs, false);
            }

            public String flyOutTo(String drone, double lat, double lon, double altAmsl, double speedMs, boolean takeGuided) {
                ControlLink l = link;
                if (l == null || drone == null || !drone.equalsIgnoreCase(flownPhone())) return "not flown here";
                return GuidedPoint.flyOut(new TunnelWire(l), lat, lon, altAmsl, speedMs, takeGuided);
            }

            public String flyOutTo(String drone, double lat, double lon, double altAmsl, double speedMs,
                                   java.util.function.BooleanSupplier takeGuided) {
                ControlLink l = link;
                if (l == null || drone == null || !drone.equalsIgnoreCase(flownPhone())) return "not flown here";
                return GuidedPoint.flyOut(new TunnelWire(l), lat, lon, altAmsl, speedMs, takeGuided);
            }

            public boolean pilotModeAgain() {
                RcSession s = session;
                ControlLink l = link;
                int mode = s == null ? -1 : s.pilotModeNow();
                return l != null && mode >= 0 && l.sendFcCommand(FcCommand.mode(mode));
            }

            public boolean takeGuidedBack(long sinceMonoMs) {
                RcSession s = session;
                return s != null && GuidedPoint.takeGuidedBack(s.pilotAskedModeSince(sinceMonoMs), flownArduMode());
            }

            public int pilotSwitchMode() {
                RcSession s = session;
                return s == null ? -1 : s.modeSwitchMode();
            }

            public boolean pilotAskedMode(long sinceMonoMs) {
                RcSession s = session;
                return s != null && s.pilotAskedModeSince(sinceMonoMs);
            }

            public int flownArduMode() {
                return arduMode(link);
            }

            public boolean flownMode(int mode) {
                ControlLink l = link;
                return l != null && l.sendFcCommand(FcCommand.mode(mode));
            }

            public InetSocketAddress addressOf(String phone) {
                return WedgeDemoLoopbackTest.this.addressOf(phone);
            }

            public String key() {
                return config.getKey();
            }

            public void log(String line) {
                log.add(line);
            }

            public void alert(String text) {
                log.add("! " + text);
            }

            public void flyNow(String phone) {
                connect(phone, false, false);
            }

            public void handOver(String phone, boolean flying) { // MainWindow.handOverTo: the old link ends, the new opens
                connect(phone, true, flying);
            }

            public long checkInWaitMs(String phone) {
                return 0;
            }

            public boolean confirm(String question) {
                return true;
            }

            public int gpsFix(String phone) {
                return 1; // FLEET's card, from its name reply's check-in
            }

            public de.droiddrone.pc.route.TerrainSource terrain() {
                return (la, lo) -> WedgeDrones.GROUND; // as the window while DEMO's wedge flies
            }

            public boolean virtualOnly() { // 2026-12-01 (Q-101): as MainWindow's while DEMO's wedge is up (demoWedgeUp)
                return demoWedgeUp;
            }
        });
    }

    // ------------------------------------------------------------------ helpers

    /**
     * 2026-12-01 (Q-101): DEMO's speed as the window has it while DEMO's wedge is up - the fleet logic's virtualOnly (its
     * GroupLink's join speed with it) and WedgeDemo's tick (each reserve on its way in sped up). Off: as before.
     */
    private volatile boolean demoWedgeUp;

    private void tick() {
        try {
            SwingUtilities.invokeAndWait(() -> {
                ops.tickReserves();
                ops.refreshOsd(null, MonoClock.ms());
                if (demoWedgeUp) WedgeDemo.speedReserves(drones, ops::joining); // as WedgeDemo.tick
            });
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private void until(BooleanSupplier ok, long ms, String what) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            tick();
            if (ok.getAsBoolean()) return;
            Thread.sleep(250);
        }
        fail("waited " + ms / 1000 + " s for: " + what + "\n" + String.join("\n", log));
    }

    private void ticksFor(long ms) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            tick();
            Thread.sleep(250);
        }
    }

    private void click(String drone, String startsWith) throws Exception {
        SwingUtilities.invokeAndWait(() -> ops.allItems(drone).stream().filter(i -> i.getText().startsWith(startsWith)).findFirst()
                .orElseThrow(() -> new AssertionError("no '" + startsWith + "' for " + drone + ": "
                        + ops.allItems(drone).stream().map(JMenuItem::getText).toList())).doClick());
    }

    private <T> T onSwing(java.util.function.Supplier<T> s) throws Exception {
        List<T> out = new ArrayList<>();
        SwingUtilities.invokeAndWait(() -> out.add(s.get()));
        return out.get(0);
    }

    private double[] at(String drone) {
        VirtualFleetPhone p = drones.phone(drone);
        synchronized (p.copter) {
            return new double[]{p.copter.e, p.copter.n, p.copter.u};
        }
    }

    private double meanNorth(List<String> names) {
        double s = 0;
        for (String n : names) s += at(n)[1];
        return s / names.size();
    }

    private boolean streaming(String drone) {
        return ((DemoCamera) drones.phone(drone).camera()).streaming();
    }

    private long streamingCount() {
        return drones.names().stream().filter(this::streaming).count();
    }

    /** In its place in the group: a follower the fleet logic says IN GROUP. */
    private boolean inGroup(String drone) {
        String st = ops.stateOf(drone);
        return ops.isFollower(drone) && st != null && st.startsWith("IN GROUP");
    }

    /** The drones launched for a call: armed by their phone's launch (VirtualFleetPhone.arms), never by a pilot. */
    private List<String> launched() {
        return drones.names().stream().filter(n -> !drones.phone(n).arms.isEmpty()).toList();
    }

    /** DEMO's start picture: every one on the ground, disarmed, marked SAFE TO AUTOLAUNCH by its item (as WedgeDemo presses it). */
    private void allMarked() throws Exception {
        for (String n : drones.names()) {
            VirtualFleetPhone p = drones.phone(n);
            assertFalse(p.armed(), n + " disarmed");
            assertEquals(WedgeDrones.GROUND, at(n)[2], 0.01, n + " on the ground");
            click(n, FleetOps.MARK_ITEM);
        }
        until(() -> drones.names().stream().allMatch(ops::isMarked), 5000, "all marked");
        assertNull(ops.picture(), "no group: nothing formed by itself");
    }

    /**
     * PILOT UAV on this one, then as a pilot: the sticks live with the throttle down and ARM off, ARM on (throttle down),
     * up to 25 m, out north 40 m or more (clear of the row), held.
     */
    private void takeOff(String d) throws Exception {
        SwingUtilities.invokeAndWait(() -> connect(d, false, false));
        until(() -> session != null && session.isRcEnabled() && drones.phone(d).sticksTaken() > 10, 15_000, "the sticks live on " + d);
        VirtualFleetPhone p = drones.phone(d);
        radio(ARM, 2000);
        for (int attempt = 0; attempt < 3 && !p.armed(); attempt++) { // ARM off a moment and on again, as a pilot would
            long end = System.currentTimeMillis() + 3000;
            while (System.currentTimeMillis() < end && !p.armed()) ticksFor(250);
            if (p.armed()) break;
            radio(ARM, 1000);
            ticksFor(1000);
            radio(ARM, 2000);
        }
        assertTrue(p.armed(), "ARM with the throttle down armed it\n" + String.join("\n", log));
        until(() -> !ops.isMarked(d), 5000, d + "'s mark off: armed by the pilot");
        radio(3, 1850); // up
        until(() -> at(d)[2] - WedgeDrones.GROUND > 25, 30_000, d + " up past 25 m");
        radio(3, 1500); // POS HOLD holds with the throttle in the middle
        double n0 = at(d)[1];
        radio(1, 2000); // out north
        until(() -> at(d)[1] - n0 > 40, 30_000, d + " out north, clear of the row");
        radio(1, 1500);
        ticksFor(3000); // it brakes
    }

    /** CALL RESERVE once - C on the keys, the radio's switch: one press (FleetSwitches' event), then a moment. */
    private void callReserve() throws Exception {
        ops.onSwitch(FleetSwitches.CALL_RESERVE | 1 << 8);
        ticksFor(1500);
    }

    /** The end (WedgeDemo.down): the fleet logic forgets them, the link to one ends, the drones close. */
    private void end() throws Exception {
        List<String> names = drones.names();
        List<InetSocketAddress> at = new ArrayList<>();
        for (String n : names) at.add(drones.addressOf(n));
        SwingUtilities.invokeAndWait(() -> ops.forgetDrones(names));
        session = null;
        ControlLink l = link;
        link = null;
        if (l != null) l.close();
        drones.close();
        ticksFor(1500);
        assertNull(ops.picture(), "no group");
        assertFalse(ops.active(), "no group flying");
        for (String n : names) {
            assertFalse(ops.isMarked(n), n + " not marked");
            assertFalse(ops.isFollower(n), n + " no follower");
            assertNull(ops.statusForTests(n), n + ": no report kept");
            assertNull(ops.memberStateForTests(n), n + ": no member");
            assertNull(onSwing(() -> ops.stateOf(n)), n + ": no fleet state");
        }
        assertTrue(onSwing(() -> ops.groupView().rows()).isEmpty(), "GROUP FLIGHT lists nobody");
        assertTrue(onSwing(() -> ops.groupView().reserves()).isEmpty(), "no reserves listed");
        assertTrue(fleet.extras().isEmpty(), "nothing announced: " + fleet.extras());
        assertEquals(0, streamingCount(), "no camera streams");
        // no drone answers at its old address any more
        try (DatagramSocket s = new DatagramSocket(0, LOOP)) {
            s.setSoTimeout(300);
            byte[] q = Names.query(config.getKey());
            for (InetSocketAddress a : at) s.send(new DatagramPacket(q, q.length, a.getAddress(), a.getPort()));
            byte[] buf = new byte[512];
            assertThrows(SocketTimeoutException.class, () -> s.receive(new DatagramPacket(buf, buf.length)), "a name reply after the end");
        }
    }

    // ------------------------------------------------------------------ the tests

    /**
     * 2026-11-27 Q-99 demo, shared world: the wedge built by calls. All on the ground, marked; one taken off (PILOT UAV, ARM
     * with the throttle down, up and out north). CALL RESERVE three times with no group: the first comes to the drone flown
     * here (never "no drone flown here with a known place") and the group forms round it, the next two join it - the three
     * nearest, each launched by its phone, never the one flown here. Flown north, the wedge follows; DISCARD LEAD takes the
     * session to the new lead, the camera with it, and the old lead joins as a follower. Its signs on the map go with their
     * group reports (B9). The end leaves nothing.
     */
    @Test
    void theWedgeIsBuiltByCallingRoundADroneTakenOffFromTheRowItFollowsAndDiscardLeadHandsOn() throws Exception {
        allMarked();
        List<String> names = drones.names();
        String lead = names.get(0); // the west end of the row
        takeOff(lead);
        until(() -> videoConfigs.get() > 0 && videoFragments.get() > 50, 15_000, "the flown drone's camera on the PC");
        assertEquals(1, streamingCount(), "only the drone in session streams");

        long calledAt = System.currentTimeMillis();
        callReserve();
        assertTrue(log.stream().anyMatch(l -> l.startsWith(NO_GROUP_YET) && l.contains(lead)), "the first call comes to " + lead + ":\n"
                + String.join("\n", log));
        assertFalse(log.stream().anyMatch(l -> l.contains("no drone flown here")), String.join("\n", log));
        callReserve();
        callReserve();
        until(() -> launched().size() == 3, 30_000, "three reserves armed for their launch");
        List<String> called = launched();
        assertFalse(called.contains(lead), "never the drone flown here: " + called);
        assertEquals(List.of(names.get(1), names.get(2), names.get(3)), called.stream().sorted(java.util.Comparator.comparing(names::indexOf)).toList(),
                "the three nearest to it");
        until(() -> ops.picture() != null && lead.equals(ops.picture().lead()), 120_000, "the group formed round " + lead);
        until(() -> called.stream().allMatch(this::inGroup), 300_000, "all three in their places in the wedge");
        System.out.println("CALL RESERVE x3 to all IN GROUP: " + (System.currentTimeMillis() - calledAt) / 1000 + " s " + called);
        assertEquals(3, ops.picture().followers(), "three follow " + lead);
        for (String r : called) assertTrue(at(r)[2] - WedgeDrones.GROUND > 40, r + " up with the wedge: " + (at(r)[2] - WedgeDrones.GROUND));
        for (String r : names) if (!called.contains(r) && !r.equals(lead)) assertTrue(ops.isMarked(r), r + " still a reserve on the ground");

        // flown north: the wedge follows; a follower's sign moves with its group reports (B9), not the 5 s name scan
        String rear = called.get(called.size() - 1);
        VirtualFleetPhone rp = drones.phone(rear);
        double[] scan = rp.latLon(), start = rp.latLon(), lastSign = null, lastTrue = null;
        long scanAt = System.currentTimeMillis();
        double signErr = 0, scanErr = 0, signStep = 0, trueStep = 0, groupN = meanNorth(called);
        int reported = 0, samples = 0;
        radio(1, 2000);
        long t0 = System.currentTimeMillis();
        while (System.currentTimeMillis() - t0 < 26_000) {
            if (System.currentTimeMillis() - t0 > 12_000) radio(1, 1500);
            tick();
            long now = System.currentTimeMillis();
            if (now - scanAt >= 5000) { // NameService.SCAN_MS: where its name reply said it was
                scan = rp.latLon();
                scanAt = now;
            }
            double[] report = onSwing(() -> ops.groupPlace(rear, System.currentTimeMillis()));
            double[] sign = MainWindow.groupSignPlace(scan, scanAt, report), truth = rp.latLon();
            samples++;
            if (report != null) reported++;
            signErr = Math.max(signErr, metres(sign, truth));
            scanErr = Math.max(scanErr, metres(scan, truth));
            if (lastSign != null) {
                signStep = Math.max(signStep, metres(sign, lastSign));
                trueStep = Math.max(trueStep, metres(truth, lastTrue));
            }
            lastSign = sign;
            lastTrue = truth;
            Thread.sleep(Math.max(0, 500 - (System.currentTimeMillis() - now)));
        }
        radio(1, 1500);
        String said = String.format(java.util.Locale.ROOT, "%s moved %.0f m; its sign off it by %.1f m at most (the scan's %.1f m), its"
                + " biggest step %.1f m (the drone's %.1f m); reported in %d of %d looks", rear, metres(start, rp.latLon()), signErr, scanErr,
                signStep, trueStep, reported, samples);
        System.out.println(said);
        assertTrue(meanNorth(called) - groupN > 20, "the wedge followed its lead north: " + (meanNorth(called) - groupN) + " m");
        assertTrue(reported >= samples - 2, "a member's place comes from its group reports: " + said);
        assertTrue(signErr < 15, "the sign stays with its drone: " + said);
        assertTrue(signStep <= 2 * trueStep + 2, "the sign moves in steps of the drone's own: " + said);

        // DISCARD LEAD on the radio: the sticks to the new lead (the point), the camera with them, the old lead a follower
        assertTrue(called.stream().allMatch(ops::isFollower), "all still in the group");
        radio(DISCARD, 2000);
        until(() -> flown != null && !lead.equals(flown) && drones.phone(flown).inSession() && drones.phone(flown).sticksTaken() > 0,
                5000, "the sticks on the new lead");
        radio(DISCARD, 1000);
        String next = flown;
        assertTrue(called.contains(next), "the new lead came from the wedge: " + next);
        assertEquals(next, ops.picture() == null ? null : ops.picture().lead(), "the group's lead");
        until(() -> !drones.phone(lead).inSession(), 5000, "the old lead's session over");
        until(() -> streaming(next) && !streaming(lead), 8000, "the camera with the session");
        until(() -> log.stream().anyMatch(l -> l.contains(next) && l.contains("out of the group")), 45_000, next + " out of the group");
        until(() -> ops.isFollower(lead), 90_000, "the old lead " + lead + " joins as a follower");
        until(() -> session != null && session.isRcEnabled(), 5000, "its sticks live");
        double[] before = at(next);
        radio(1, 2000);
        ticksFor(4000);
        radio(1, 1500);
        double[] after = at(next);
        assertTrue(Math.hypot(after[0] - before[0], after[1] - before[1]) > 10,
                "the sticks fly the new lead: " + Math.hypot(after[0] - before[0], after[1] - before[1]) + " m\n" + String.join("\n", log));

        end();
    }

    private static double metres(double[] a, double[] b) {
        return de.droiddrone.common.group.GeoLocal.distance(a[0], a[1], b[0], b[1]);
    }

    /**
     * 2026-11-27 Q-99 demo, shared world: no radio - DEMO's own keys (WedgeDemo.keySticks, RcSession.onStandIn). On the
     * ground the keys' sticks go live (throttle down, ARM off, as the drone has it); X arms it, R takes it up, let go it
     * holds; C (the keys' CALL RESERVE) brings a reserve that forms the group round it. Before, the keys held ARM on and
     * the throttle in the middle: a drone on the ground never armed.
     */
    @Test
    void withNoRadioTheKeysArmTakeOffAndCallAReserve() throws Exception {
        allMarked();
        WedgeDemo k = keysFor(drones);
        String d = drones.names().get(0);
        SwingUtilities.invokeAndWait(() -> connect(d, false, false));
        keys = k;
        until(() -> session != null && session.isRcEnabled() && drones.phone(d).sticksTaken() > 10, 15_000, "the keys' sticks live");
        assertFalse(drones.phone(d).armed(), "not armed by connecting");
        k.armKey(); // X
        until(() -> drones.phone(d).armed(), 5000, "X armed it");
        k.keyForTests(java.awt.event.KeyEvent.VK_R, true);
        until(() -> at(d)[2] - WedgeDrones.GROUND > 20, 30_000, "R took it up");
        k.keyForTests(java.awt.event.KeyEvent.VK_R, false);
        k.keyForTests(java.awt.event.KeyEvent.VK_W, true);
        ticksFor(5000);
        k.keyForTests(java.awt.event.KeyEvent.VK_W, false);
        ticksFor(5000); // it brakes
        double[] stop = at(d);
        ticksFor(2000);
        assertTrue(Math.hypot(at(d)[0] - stop[0], at(d)[1] - stop[1]) < 0.5 && Math.abs(at(d)[2] - stop[2]) < 0.5, "let go, it holds");
        assertTrue(stop[1] > 15, "W flew it north: " + stop[1] + " m\n" + String.join("\n", log));
        assertTrue(drones.phone(d).armed());
        assertEquals(0, drones.phone(d).pilotDisarms.get(), "never disarmed by the keys");
        callReserve(); // C
        until(() -> launched().size() == 1, 30_000, "a reserve armed for its launch");
        String r = launched().get(0);
        until(() -> inGroup(r), 180_000, r + " in its place round " + d);
        assertEquals(d, ops.picture().lead());

        end();
    }

    /** A WedgeDemo for its keys only - its drones these (as up() makes them; nothing pressed, no card). */
    private static WedgeDemo keysFor(WedgeDrones d) throws Exception {
        WedgeDemo w = new WedgeDemo(new WedgeDemo.Host() {
            public Fleet fleet() {
                return null;
            }

            public int armIndex() {
                return ARM;
            }

            public int modeIndex() {
                return MODE;
            }

            public MapView map() {
                return null;
            }

            public javax.swing.JLayeredPane cardLayer() {
                return null;
            }

            public void sideView(javax.swing.JComponent view) {
            }

            public void noteDrones(List<String> names) {
            }

            public void forgetDrones(List<String> names) {
            }

            public void scanNames() {
            }

            public boolean namesKnown(List<String> names) {
                return true;
            }

            public String flown() {
                return null;
            }

            public List<JMenuItem> items(String phone) {
                return List.of();
            }

            public GroupLink.Picture picture() {
                return null;
            }

            public boolean isFollower(String phone) {
                return false;
            }

            public boolean isMarked(String phone) {
                return false;
            }

            public void log(String line) {
            }

            public void endAsked() {
            }
        });
        w.useForTests(d, ARM, -1, MODE);
        return w;
    }

    /**
     * 2026-11-27 Q-99 demo, shared world (the pilot's window, 07:52: "CALL RESERVE: no group, and no drone flown here with
     * a known place." flying MobileWhiskey, one of DEMO's six): a Betaflight drone flown here on the real link - its GPS
     * the PC's, on DEMO's ground - can't have a group formed round it (only an ArduPilot drone leads one: the group follows
     * its lead's fleet reports). With no group CALL RESERVE says so by name and calls nobody; with a group flying (built
     * round an ArduPilot drone first), CALL RESERVE from it sends the nearest reserve into that group.
     */
    @Test
    void aBetaflightDroneFlownHereSaysWhyWithNoGroupAndCallsIntoTheGroupOnceOneFlies() throws Exception {
        allMarked();
        VirtualDrone w = fleet.add(fleet.freeName(), LAT + 30 / 111_320.0, LON, 0); // one of DEMO's six, beside the row
        six.put(w.name(), w);
        SwingUtilities.invokeAndWait(() -> connect(w.name(), false, false));
        until(() -> link != null && link.getFcInfo() != null && link.getTelemetry().getGps() != null
                && link.getTelemetry().getGps().positionOk(), 20_000, "its GPS on the PC");
        assertNotEquals(FcInfo.FC_VARIANT_ARDUPILOT, link.getFcInfo().getFcVariant(), "a Betaflight drone");
        assertEquals(WedgeDrones.GROUND, link.getTelemetry().getGps().altM(), 3, "its GPS height above the sea: DEMO's one ground");
        callReserve();
        assertTrue(log.contains("! CALL RESERVE: no group, and " + w.name() + " can't lead one: not ArduPilot."), String.join("\n", log));
        assertFalse(log.stream().anyMatch(l -> l.contains("no drone flown here")), "its place was known: " + String.join("\n", log));
        assertEquals("no group, and " + w.name() + " can't lead one: not ArduPilot", onSwing(() -> ops.callRefusalNow()),
                "GROUP FLIGHT's CALL RESERVE says the same");
        ticksFor(3000);
        assertTrue(launched().isEmpty(), "nobody called: " + launched());

        // a group round an ArduPilot drone first, then the Betaflight one flown here again: its call joins that group
        String lead = drones.names().get(0);
        takeOff(lead);
        callReserve();
        until(() -> launched().size() == 1, 30_000, "a reserve for " + lead);
        String first = launched().get(0);
        until(() -> inGroup(first), 180_000, first + " in its place round " + lead);
        SwingUtilities.invokeAndWait(() -> connect(w.name(), false, false)); // PILOT UAV on the six: the lead is left holding
        until(() -> link.getFcInfo() != null && link.getTelemetry().getGps() != null && link.getTelemetry().getGps().positionOk(),
                20_000, "the six's GPS again");
        callReserve();
        until(() -> launched().size() == 2, 30_000, "a second reserve, called from " + w.name());
        String second = launched().stream().filter(n -> !n.equals(first)).findFirst().orElseThrow();
        until(() -> inGroup(second), 240_000, second + " joins the group");
        assertEquals(lead, ops.picture().lead(), "the group's lead stays " + lead);
        assertEquals(2, ops.picture().followers(), "two follow it");
        assertFalse(log.stream().anyMatch(l -> l.contains("no drone flown here")), String.join("\n", log));

        end();
    }

    /**
     * 2026-12-01 (Q-103; the pilot: "five" - "5, and the scenario works (a lead + 4 called in)"): DEMO on the pilot's PC -
     * his ten phones keep their names, DEMO's own eleven are kept for them - builds the wedge with the five names left: one
     * taken off, four called in, all in their places round it. Q-101 (the pilot: "fast"): with DEMO's wedge up its
     * reserves fly in twice as fast - the PC's orders (GroupLink's join speed) and their FC's limits (WedgeDemo's tick) -
     * and each is as real again once in its place.
     */
    @Test
    void onThePilotsPcFiveBuildTheWedgeALeadAndFourCalledInTwiceAsFast() throws Exception {
        drones.close();
        for (int i = 0; i < 10; i++) config.set("name." + Names.Kind.PHONE.name(i), "PHONE"); // his ten phones in the name map
        fleet.close();
        fleet = new Fleet(config, null, log::add);
        fleet.setGroundAmsl(WedgeDrones.GROUND);
        fleet.expectOwn(() -> 6 + 1 + 4); // DemoMode.ownDrones: the six, the virtual pilot PC's, the scenario's four
        for (int i = 0; i < 6; i++) fleet.add(fleet.freeName(), LAT + (40 + 10 * i) / 111_320.0, LON, 0); // the six, up first (the fleet closes them)
        drones = new WedgeDrones(fleet, LAT, LON, ARM, MODE, log::add);
        List<String> names = drones.names();
        assertEquals(5, names.size(), "five on the pilot's PC: " + names);
        demoWedgeUp = true;
        allMarked();
        String lead = names.get(0);
        takeOff(lead);

        long calledAt = System.currentTimeMillis();
        for (int i = 0; i < 4; i++) callReserve();
        until(() -> launched().size() == 4, 30_000, "four reserves armed for their launch");
        List<String> called = launched();
        assertFalse(called.contains(lead), "never the drone flown here: " + called);
        until(() -> called.stream().anyMatch(n -> drones.phone(n).reserveSpeed() > 1), 10_000, "DEMO's reserves on their way, sped up");
        until(() -> ops.picture() != null && lead.equals(ops.picture().lead()), 120_000, "the group formed round " + lead);
        until(() -> called.stream().allMatch(this::inGroup), 360_000, "all four in their places in the wedge");
        System.out.println("Q-103 / Q-101: CALL RESERVE x4 to all IN GROUP, DEMO's speed: " + (System.currentTimeMillis() - calledAt) / 1000 + " s " + called);
        assertEquals(4, ops.picture().followers(), "a lead and four");
        ticksFor(1000);
        for (String n : names) assertEquals(1, drones.phone(n).reserveSpeed(), 0, n + ": as real again, in its place (or flown)");
        for (String r : called) assertTrue(at(r)[2] - WedgeDrones.GROUND > 40, r + " up with the wedge");

        end();
    }
}
