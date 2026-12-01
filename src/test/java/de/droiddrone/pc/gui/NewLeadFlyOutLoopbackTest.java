package de.droiddrone.pc.gui;

import de.droiddrone.pc.ArduModes;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.FleetSwitches;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.air.GroupController;
import de.droiddrone.pc.air.virt.VirtualCopter;
import de.droiddrone.pc.air.virt.VirtualFleetPhone;
import de.droiddrone.pc.setup.ardu.FakeArduPilot;
import de.droiddrone.pc.setup.ardu.TunnelWire;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.swing.JMenuItem;
import javax.swing.SwingUtilities;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * F-114 (2026-11-25, the SITL lab, the real phone app on real ArduPilot): DISCARD LEAD makes a follower in its cell the
 * new lead and the pilot's session goes to it at once. Its phone drops the group's orders while a pilot session is up and
 * stops its follower's rules (FleetRole, FL-7): it stayed in its cell in GUIDED - the sticks do nothing there - the PC
 * never saw it out of the group, and POS HOLD never came. One lab run it left after 24 s (its way out came before the
 * session), the next not in 90 s.
 * <p>
 * End to end on loopback: FleetOps' own switch and ticks, the group's link, a real pilot session (ControlLink) to the
 * new lead's virtual phone - which keeps the phone's session rules: in session it drops GROUP orders, its follower's
 * rules stand still, and the PC's MAVLink tunnel goes to its "ArduPilot" (DO_REPOSITION only in GUIDED unless asked to
 * change to it). The hand-over waits for that session, as it can be up before the group's next order. Names and places
 * made up; real time.
 */
class NewLeadFlyOutLoopbackTest {
    static final double LAT = 60.0, LON = 10.0, GROUND = 0;
    /** The safety net's wait (FleetOps.NEW_LEAD_OUT_MS): 30 s after DISCARD LEAD. */
    static final long OUT_MS = 30_000;
    private static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    private final Map<String, VirtualFleetPhone> phones = new LinkedHashMap<>();
    private final List<String> log = new CopyOnWriteArrayList<>();
    private final PcConfig config;
    private volatile String flown = "Lead";
    /** The pilot link to the drone flown here (null: none - the first lead is flown without one here). */
    private volatile ControlLink link;
    private FleetOps ops;
    /**
     * The new lead is out of GUIDED as the sticks reach it (switchMode). F-114's lab retest, before Q-4: ArduPilot took the
     * mode switch's POS HOLD with the pilot's first frames. Since Q-4 a take-over in the air sends the mode channel as
     * "ignore" and the drone keeps its mode - out of GUIDED then as a follower holding in its cell (LOITER, F-118) is. The
     * PC's way out must take GUIDED back either way. (2026-11-25, AG-TIDY: the words; the stand-in is unchanged.)
     */
    private volatile boolean switchAtHandOver;
    /** The mode the switch stands at (POS HOLD unless a test says). */
    private volatile int switchMode = ArduModes.POSHOLD;
    /**
     * What the window would answer (GuidedPoint.takeGuidedBack): true - the pilot asked no mode, the drone in no failsafe's
     * mode (F-118: a follower holding in LOITER too); false where a test has the pilot's own mode.
     */
    private volatile boolean mayTakeBack = true;
    /** F-116: the mode the window's telemetry shows for the drone flown here (-1: not known). */
    private volatile int modeShown = -1;
    /** F-118: the pilot asked a mode of the radio (GPS RESCUE, the mode switch) - as the window's session would say. */
    private volatile boolean pilotAsked;
    /** F-118: a way out's tunnel opening this slow (ms); how often the pilot's mode was sent again. */
    private volatile long flyOutDelayMs;
    private volatile int modeAgain;
    /**
     * Q-37: the window's own session of the radio when a test sets one (null: pilotAsked stands in) - pilotAskedMode and
     * pilotModeAgain ask it, and the hand-over starts the new lead's as MainWindow does (F-134's carry).
     */
    private volatile de.droiddrone.pc.RcSession radio;
    private volatile boolean rescueOn;
    private final List<Integer> radioModes = new CopyOnWriteArrayList<>();

    NewLeadFlyOutLoopbackTest() throws java.io.IOException {
        config = PcConfig.defaults();
    }

    @AfterEach
    void close() {
        if (ops != null) ops.close();
        ControlLink l = link;
        if (l != null) l.close();
        for (VirtualFleetPhone p : phones.values()) p.close();
    }

    private VirtualFleetPhone phone(String id, double e, double n, double alt) throws Exception {
        VirtualFleetPhone p = new VirtualFleetPhone(id, LAT, LON, GROUND, e, n, alt, config.getKey());
        p.copter.climb = 8;
        p.copter.guidedSpeed = 15;
        phones.put(id, p);
        return p;
    }

    private FleetOps ops() {
        return new FleetOps(new FleetOps.Host() {
            public String flownPhone() {
                return flown;
            }

            public InetSocketAddress addressOf(String phone) {
                VirtualFleetPhone p = phones.get(phone);
                return p == null ? null : p.address();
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
                flown = phone;
            }

            /**
             * As the window: the link to the old lead ends, the new lead's opens (the hand-over's fast connect) - and here
             * its phone's session is up before the group's next order (the lab's bad case), as it can be.
             */
            public void handOver(String phone, boolean flying) {
                ControlLink was = link;
                if (was != null) was.close();
                ControlLink l = new ControlLink(config, LOOP, phones.get(phone).address().getPort(), 0);
                l.handOver();
                try {
                    l.start();
                } catch (java.io.IOException e) {
                    throw new RuntimeException(e);
                }
                link = l;
                flown = phone;
                de.droiddrone.pc.RcSession old = radio;
                if (old != null) { // Q-37: the new lead's session as MainWindow.connect starts it in a hand-over
                    de.droiddrone.pc.RcSession s = de.droiddrone.pc.RcSessionAccess.arduSession(radioModes::add);
                    Boolean rescue = old.rescueSwitch();
                    if (rescue != null) s.carryRescueSwitch(rescue);
                    if (flying) s.handedOver();
                    s.onInput(de.droiddrone.pc.RcSessionAccess.radio(1f, rescueOn));
                    radio = s;
                }
                long until = System.currentTimeMillis() + 3000;
                while (System.currentTimeMillis() < until && !phones.get(phone).inSession()) pause(2);
                if (switchAtHandOver) { // out of GUIDED as the sticks come: switchMode (see switchAtHandOver)
                    VirtualCopter c = phones.get(phone).copter;
                    long by = System.currentTimeMillis() + 5000;
                    while (System.currentTimeMillis() < by && c.mode() == VirtualCopter.Mode.GUIDED) {
                        l.sendFcCommand(de.droiddrone.common.FcCommand.mode(switchMode));
                        pause(200);
                    }
                }
            }

            public boolean flownArmed() {
                VirtualFleetPhone p = phones.get(flown);
                return p != null && p.armed();
            }

            public double[] flownPosition() {
                VirtualFleetPhone p = phones.get(flown);
                return p == null ? null : p.latLon();
            }

            public boolean flownMode(int mode) {
                ControlLink l = link;
                return l != null && l.sendFcCommand(de.droiddrone.common.FcCommand.mode(mode));
            }

            /** As the window: through the pilot link's tunnel to the drone flown here (F-114). */
            public String flyOutTo(String drone, double lat, double lon, double altAmsl, double speedMs) {
                return flyOutTo(drone, lat, lon, altAmsl, speedMs, false);
            }

            public String flyOutTo(String drone, double lat, double lon, double altAmsl, double speedMs, boolean takeGuided) {
                ControlLink l = link;
                if (l == null || !drone.equals(flown)) return "not flown here";
                return GuidedPoint.flyOut(new TunnelWire(l), lat, lon, altAmsl, speedMs, takeGuided);
            }

            public boolean takeGuidedBack(long sinceMonoMs) {
                return mayTakeBack;
            }

            public int flownArduMode() {
                return modeShown;
            }

            public int pilotSwitchMode() {
                return switchMode;
            }

            public boolean pilotAskedMode(long sinceMonoMs) {
                de.droiddrone.pc.RcSession r = radio;
                return r != null ? r.pilotAskedModeSince(sinceMonoMs) : pilotAsked;
            }

            public String flyOutTo(String drone, double lat, double lon, double altAmsl, double speedMs,
                                   java.util.function.BooleanSupplier takeGuided) {
                ControlLink l = link;
                if (l == null || !drone.equals(flown)) return "not flown here";
                pause(flyOutDelayMs); // the tunnel's opening, as slow as a test needs
                return GuidedPoint.flyOut(new TunnelWire(l), lat, lon, altAmsl, speedMs, takeGuided);
            }

            public boolean pilotModeAgain() {
                ControlLink l = link;
                modeAgain++;
                de.droiddrone.pc.RcSession r = radio;
                int mode = r != null ? r.pilotModeNow() : ArduModes.RTL;
                return l != null && mode >= 0 && l.sendFcCommand(de.droiddrone.common.FcCommand.mode(mode));
            }

            public long checkInWaitMs(String phone) {
                return 0;
            }

            public boolean confirm(String question) {
                return true;
            }

            public de.droiddrone.pc.route.TerrainSource terrain() {
                return (lat, lon) -> GROUND;
            }
        });
    }

    /** The window's refreshes: the once-a-second one and the OSD's. */
    private void tick() {
        try {
            SwingUtilities.invokeAndWait(() -> {
                ops.tickReserves();
                ops.refreshOsd(null, MonoClock.ms());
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
        fail("waited " + ms / 1000 + " s for: " + what + "\n" + log);
    }

    private void click(String drone, String startsWith) throws Exception {
        SwingUtilities.invokeAndWait(() -> ops.allItems(drone).stream().filter(i -> i.getText().startsWith(startsWith)).findFirst()
                .orElseThrow(() -> new AssertionError("no '" + startsWith + "' for " + drone + ": "
                        + ops.allItems(drone).stream().map(JMenuItem::getText).toList())).doClick());
    }

    private long count(String startsWith) {
        return log.stream().filter(l -> l.startsWith(startsWith)).count();
    }

    /** The lead flown by the pilot, holding east of the group, two followers formed in their cells. */
    private void groupInCells() throws Exception {
        VirtualFleetPhone lead = phone("Lead", 200, 0, 90);
        lead.copter.pilot(200, 0, 90);
        phone("F1", -30, -30, 60);
        phone("F2", 30, 30, 70);
        ops = ops();
        click("F1", "FOLLOW GROUP: add");
        click("F2", "FOLLOW GROUP: add");
        click("F1", "FOLLOW GROUP: start");
        until(() -> ops.memberStateForTests("F1") == GroupController.State.IN_CELL
                && ops.memberStateForTests("F2") == GroupController.State.IN_CELL, 30_000, "both in their cells");
    }

    /** The pilot presses DISCARD LEAD on the radio; the drone flown here afterwards (the new lead). */
    private String discard() throws Exception {
        ops.onSwitch(FleetSwitches.DISCARD_LEAD);
        SwingUtilities.invokeAndWait(() -> { }); // the switch's work, on Swing's thread (the hand-over in it)
        return flown;
    }

    private static void pause(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static double apart(VirtualCopter a, VirtualCopter b) {
        synchronized (a) {
            synchronized (b) {
                return Math.sqrt(Math.pow(a.e - b.e, 2) + Math.pow(a.n - b.n, 2) + Math.pow(a.u - b.u, 2));
            }
        }
    }

    /**
     * The lab's case: the new lead's session up at once, its phone drops the group's orders. It must still get out of the
     * group and into POS HOLD, before the safety net's 30 s. Before F-114 it stayed in its cell in GUIDED for good.
     */
    @Test
    void theNewLeadInSessionAtOnceIsFlownOutOfTheGroupAndPutInPosHold() throws Exception {
        groupInCells();
        String next = discard();
        assertNotEquals("Lead", next, "the sticks went to the new lead " + log);
        VirtualFleetPhone p = phones.get(next);
        assertTrue(p.inSession(), "its pilot session up at once: its phone drops the group's orders");
        long t0 = System.currentTimeMillis();
        until(() -> count("NEW LEAD " + next + " is out of the group: POS HOLD - fly it.") > 0, 45_000,
                next + " out of the group and in POS HOLD (its phone in session, the group's orders dropped)");
        long took = System.currentTimeMillis() - t0;
        System.out.println("F-114: " + next + " out of the group " + took + " ms after DISCARD LEAD, " + p.repositions.size()
                + " repositions; " + log);
        assertTrue(took < OUT_MS, "out by the PC's own way, not the safety net: " + took + " ms\n" + log);
        assertFalse(p.repositions.isEmpty(), "flown out from the PC (DO_REPOSITION through the tunnel)");
        assertEquals(0, count("! NEW LEAD " + next + ": FLY IT OUT"), log.toString());
        until(() -> p.modeAsked == ArduModes.POSHOLD, 3000, "POS HOLD asked, on its phone (the session's packets on their way)");
        assertNotEquals(VirtualCopter.Mode.GUIDED, p.copter.mode(), "out of GUIDED: the sticks fly it");
        assertNull(ops.memberStateForTests(next), "no longer in the group");
        assertEquals(next, ops.picture().lead(), "the group's lead");
    }

    /**
     * F-114's safety net: its FC won't take the way out (FAILED here) - F-116: once it has made no way out for
     * FleetOps.NO_PROGRESS_MS the PC stops waiting (before: a fixed 30 s): POS HOLD now, the log and the OSD say so, and
     * the group takes it as out where it is - its lead, kept clear of.
     */
    @Test
    void aNewLeadNotOutIn30sIsPutInPosHoldAndTheGroupKeepsClearOfIt() throws Exception {
        groupInCells();
        for (String f : List.of("F1", "F2")) phones.get(f).repositionResult = 4; // MAV_RESULT_FAILED: it isn't moved
        long t0 = System.currentTimeMillis();
        String next = discard();
        assertNotEquals("Lead", next, log.toString());
        VirtualFleetPhone p = phones.get(next);
        String other = next.equals("F1") ? "F2" : "F1";
        String said = "! NEW LEAD " + next + ": FLY IT OUT OF THE GROUP";
        until(() -> count(said) > 0, 45_000, "the safety net");
        long took = System.currentTimeMillis() - t0;
        assertTrue(took >= FleetOps.FIRST_WAY_OUT_MS - 500, "not before its first way out has had its time: " + took);
        assertTrue(took < OUT_MS, "no way out made: the sticks back sooner than the old 30 s: " + took);
        assertEquals(1, count(said), log.toString());
        assertEquals(0, count("NEW LEAD " + next + " is out of the group"), log.toString());
        until(() -> p.modeAsked == ArduModes.POSHOLD, 3000, "POS HOLD asked, on its phone (the session's packets on their way)");
        assertNotEquals(VirtualCopter.Mode.GUIDED, p.copter.mode(), "out of GUIDED: the sticks fly it");
        SwingUtilities.invokeAndWait(() -> ops.refreshOsd(null, MonoClock.ms() + 1000));
        assertEquals(("NEW LEAD " + next + ": FLY IT OUT OF THE GROUP").toUpperCase(java.util.Locale.ROOT), ops.osd().notice());
        until(() -> ops.memberStateForTests(next) == null, 3000, "out of the group where it is");
        assertEquals(next, ops.picture().lead(), "the group's lead");
        // the follower left keeps clear of it (the group gives way to its lead inside the keep-out zone)
        VirtualCopter lead = p.copter, f = phones.get(other).copter;
        double start = apart(lead, f), least = start;
        long end = System.currentTimeMillis() + 12_000;
        while (System.currentTimeMillis() < end) {
            tick();
            least = Math.min(least, apart(lead, f));
            Thread.sleep(250);
        }
        double now = apart(lead, f);
        assertTrue(least >= de.droiddrone.pc.air.AirParams.defaults().radiusM(), "kept apart: " + least + " m\n" + log);
        assertTrue(now > start + 5, "the group moved away from it: " + start + " -> " + now + " m\n" + log);
    }

    /**
     * F-114's lab retest (real ArduPilot): the radio's mode switch put the new lead in POS HOLD 1.2 s after the hand-over,
     * every way out was refused ("not in GUIDED") and only the safety net came, at 30 s. The pilot hadn't moved the
     * switch: the way out takes GUIDED back, the new lead leaves the group and is put in POS HOLD once out.
     */
    @Test
    void theSwitchsModeAtTheHandOverDoesNotKeepTheNewLeadInTheGroup() throws Exception {
        groupInCells();
        switchAtHandOver = true;
        mayTakeBack = true;
        String next = discard();
        assertNotEquals("Lead", next, log.toString());
        VirtualFleetPhone p = phones.get(next);
        assertNotEquals(VirtualCopter.Mode.GUIDED, p.copter.mode(), "the switch's POS HOLD came with the sticks");
        long t0 = System.currentTimeMillis();
        until(() -> count("NEW LEAD " + next + " is out of the group: POS HOLD - fly it.") > 0, 45_000,
                next + " out of the group though the switch's POS HOLD came with the sticks");
        long took = System.currentTimeMillis() - t0;
        assertTrue(took < OUT_MS, "out by the PC's own way, not the safety net: " + took + " ms\n" + log);
        assertFalse(p.repositions.isEmpty(), "flown out from the PC");
        assertEquals(1, count("NEW LEAD " + next + ": GUIDED again to leave the group"), log.toString());
        assertEquals(0, count("! NEW LEAD " + next + ": FLY IT OUT"), log.toString());
        // the switch's stand-in asked POS HOLD at the hand-over already: the mode itself, once out
        until(() -> p.copter.mode() != VirtualCopter.Mode.GUIDED, 3000, "POS HOLD taken once out");
        assertNotEquals(VirtualCopter.Mode.GUIDED, p.copter.mode(), "out of GUIDED: the sticks fly it");
    }

    /**
     * F-116 (2026-11-25, the lab on real ArduPilot): taken back to GUIDED and flown out, the new lead first went down
     * about 15 m at under 1 m/s (ArduPilot's own descent speed), then out at 8 m/s - and the fixed 30 s safety net came
     * first. Here: a drone that descends at 0.8 m/s and keeps its own climb and descent speeds. Slow but on its way, it
     * must get out by itself, not be stopped by the safety net.
     */
    @Test
    void aSlowButSteadyWayOutIsNotCutShort() throws Exception {
        groupInCells();
        for (String f : List.of("F1", "F2")) {
            phones.get(f).copter.descent = 0.8;
            phones.get(f).copter.climb = 1.5;
            phones.get(f).climbSpeedsTaken = false;
        }
        String next = discard();
        assertNotEquals("Lead", next, log.toString());
        until(() -> count("NEW LEAD " + next + " is out of the group") > 0 || count("! NEW LEAD " + next + ": FLY IT OUT") > 0,
                95_000, next + " out of the group or given up");
        VirtualFleetPhone p = phones.get(next);
        assertEquals(0, count("! NEW LEAD " + next + ": FLY IT OUT"), "on its way all along: not cut short; ways out taken "
                + p.repositions.size() + ", denied " + p.repositionsDenied.get() + ", mode " + p.copter.mode() + ", in session "
                + p.inSession() + "\n" + log);
        assertEquals(1, count("NEW LEAD " + next + " is out of the group: POS HOLD - fly it."), log.toString());
    }

    /**
     * F-116: the way out asks for the fleet's climb and descent speeds too (ArduPilot's own, 2.5 / 1.5 m/s, unless Drone
     * setup wrote the fleet's) - the descent to the exit's layer took 16 s in the lab.
     */
    @Test
    void theWayOutAsksForTheFleetsClimbAndDescent() {
        FakeArduPilot fc = new FakeArduPilot();
        try {
            assertNull(GuidedPoint.flyOut(fc, 61.18, 11.37, 300, 8));
            java.util.Map<Integer, Float> kinds = new java.util.HashMap<>();
            for (int i = 0; i < fc.commands.size(); i++)
                if (fc.commands.get(i) == GuidedPoint.MAV_CMD_DO_CHANGE_SPEED) kinds.put(Math.round(fc.commandParams.get(i)[0]), fc.commandParams.get(i)[1]);
            assertEquals(8f, kinds.get(GuidedPoint.SPEED_GROUND), 1e-3);
            assertEquals((float) de.droiddrone.common.group.FleetSpeeds.CLIMB_MS, kinds.get(GuidedPoint.SPEED_CLIMB), 1e-3);
            assertEquals((float) de.droiddrone.common.group.FleetSpeeds.DESCENT_MS, kinds.get(GuidedPoint.SPEED_DESCENT), 1e-3);
        } finally {
            fc.close();
        }
    }

    /**
     * F-116: the safety net never overrides a mode the pilot chose: the pilot moved the mode switch (LOITER here), the way
     * out is refused, nothing goes on - the net says FLY IT OUT but sends no POS HOLD over the pilot's mode.
     */
    @Test
    void theSafetyNetLeavesThePilotsModeAlone() throws Exception {
        groupInCells();
        switchAtHandOver = true;
        switchMode = ArduModes.LOITER;
        mayTakeBack = false;
        modeShown = ArduModes.LOITER;
        String next = discard();
        VirtualFleetPhone p = phones.get(next);
        until(() -> count("! NEW LEAD " + next + ": FLY IT OUT OF THE GROUP") > 0, 45_000, "the safety net");
        pause(1500);
        assertEquals(ArduModes.LOITER, p.modeAsked, "no POS HOLD over the pilot's LOITER");
    }

    /**
     * F-118 (2026-11-25, the lab's BTR scene): the last new lead was taken back to GUIDED for its way out, then the pilot
     * switched GPS RESCUE on - RTL went out, and 0.15 s later the way out took GUIDED back (its telemetry still showed
     * POS HOLD), then POS HOLD once out: it never came home. A mode the pilot asks ends the way out at once and nothing
     * more is sent over it.
     */
    @Test
    void gpsRescueDuringTheWayOutWins() throws Exception {
        groupInCells();
        switchAtHandOver = true;
        mayTakeBack = true;
        String next = discard();
        VirtualFleetPhone p = phones.get(next);
        until(() -> !p.repositions.isEmpty(), 15_000, "on its way out");
        // the pilot: GPS RESCUE on - RTL to the drone, its session saying the pilot asked a mode
        pilotAsked = true;
        link.sendFcCommand(de.droiddrone.common.FcCommand.mode(ArduModes.RTL));
        until(() -> p.modeAsked == ArduModes.RTL, 3000, "RTL on its phone");
        int ways = p.repositions.size();
        until(() -> count("NEW LEAD " + next + ": the pilot's mode - out of the group where it is.") > 0, 5000, "the way out stopped");
        long end = System.currentTimeMillis() + 6000;
        while (System.currentTimeMillis() < end) {
            tick();
            Thread.sleep(250);
        }
        assertTrue(p.repositions.size() <= ways + 1, "no more way out after the pilot's RTL: " + ways + " -> " + p.repositions.size());
        assertEquals(ArduModes.RTL, p.modeAsked, "no POS HOLD or GUIDED over the pilot's RTL\n" + log);
        assertEquals(0, count("NEW LEAD " + next + " is out of the group: POS HOLD"), log.toString());
        assertEquals(0, count("! NEW LEAD " + next + ": FLY IT OUT"), log.toString());
        assertNull(ops.memberStateForTests(next), "out of the group where it is");
    }

    /**
     * F-118 (the lab, its second run): a way out decided before the pilot's GPS RESCUE, sent after it (its tunnel slow to
     * open), must not take GUIDED back - the take-back is asked again right before it goes.
     */
    @Test
    void aWayOutDecidedBeforeGpsRescueDoesNotTakeGuidedAfterIt() throws Exception {
        groupInCells();
        switchAtHandOver = true;
        mayTakeBack = true;
        flyOutDelayMs = 1500;
        String next = discard();
        VirtualFleetPhone p = phones.get(next);
        until(() -> !p.repositions.isEmpty(), 20_000, "on its way out");
        // the next way out is on its way (decided, its tunnel opening): the pilot switches GPS RESCUE on now
        pause(200);
        pilotAsked = true;
        link.sendFcCommand(de.droiddrone.common.FcCommand.mode(ArduModes.RTL));
        until(() -> p.modeAsked == ArduModes.RTL, 3000, "RTL on its phone");
        int ways = p.repositions.size();
        long end = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < end) {
            tick();
            Thread.sleep(250);
        }
        assertEquals(ways, p.repositions.size(), "no way out taken after the pilot's RTL\n" + log);
        assertEquals(ArduModes.RTL, p.modeAsked, log.toString());
    }

    /**
     * 2026-11-25 (test day, AG-REVIEW): the pilot asked a mode at the hand-over that never reached the new lead - the case
     * then was GPS RESCUE already on as DISCARD LEAD was pressed (Q-37 counts that as no ask now: see below); still so for
     * GPS RESCUE flipped while its armed state wasn't known (its group's report not fresh: no RTL went). F-118: the way
     * out stops at once and nothing more is sent, "the pilot's mode stands" - and GuidedHandBack had left it to FleetOps
     * (decided while it was leaving): the new lead stayed in its cell in GUIDED, the sticks dead, nothing said.
     */
    @Test
    void thePilotsModeAtTheDiscardLeavesNoNewLeadInGuided() throws Exception {
        groupInCells();
        pilotAsked = true; // a flip the session counts, its RTL not sent: the session says the pilot asked a mode
        modeShown = ArduModes.GUIDED; // as the window's telemetry shows the follower
        String next = discard();
        VirtualFleetPhone p = phones.get(next);
        assertEquals(VirtualCopter.Mode.GUIDED, p.copter.mode(), "in its cell in GUIDED");
        until(() -> count("NEW LEAD " + next + ": the pilot's mode - out of the group where it is.") > 0, 5000, "the way out stopped");
        long end = System.currentTimeMillis() + 6000;
        while (System.currentTimeMillis() < end && p.copter.mode() == VirtualCopter.Mode.GUIDED) {
            tick();
            Thread.sleep(250);
        }
        assertNotEquals(VirtualCopter.Mode.GUIDED, p.copter.mode(), "never left in GUIDED, where the sticks do nothing\n" + log);
        assertEquals(ArduModes.RTL, p.modeAsked, "the pilot's mode (the radio's GPS RESCUE: RTL), nothing of the PC's own");
        assertTrue(p.repositions.isEmpty(), "no way out taken over the pilot's mode");
    }

    /**
     * Q-37 (2026-11-25, the pilot: "fly the new lead out as usual; the next flip counts"): GPS RESCUE already on as DISCARD
     * LEAD is pressed (the old lead sent home with it). Before, the new lead's session said "GPS RESCUE is on" - the
     * pilot's mode: its way out ended at once, and 3 s later it got RTL. Now it is no ask: flown out of the group and put
     * in POS HOLD as usual, nothing sent for the switch. The window's real session here, carried over as MainWindow does.
     */
    @Test
    void aGpsRescueOnBeforeTheDiscardDoesNotStopTheNewLeadsWayOut() throws Exception {
        groupInCells();
        de.droiddrone.pc.RcSession lead = de.droiddrone.pc.RcSessionAccess.arduSession(m -> { });
        lead.onInput(de.droiddrone.pc.RcSessionAccess.radio(1f, false));
        pause(20);
        rescueOn = true;
        lead.onInput(de.droiddrone.pc.RcSessionAccess.radio(1f, true)); // the pilot sends the lead home
        assertEquals(Boolean.TRUE, lead.rescueSwitch());
        radio = lead;
        pause(20);
        String next = discard();
        assertNotEquals("Lead", next, log.toString());
        assertNotSame(lead, radio, "the new lead's own session");
        VirtualFleetPhone p = phones.get(next);
        until(() -> count("NEW LEAD " + next + " is out of the group: POS HOLD - fly it.") > 0, 45_000,
                next + " flown out and in POS HOLD, GPS RESCUE on since before");
        assertFalse(p.repositions.isEmpty(), "flown out from the PC");
        long end = System.currentTimeMillis() + FleetOps.PILOTS_MODE_MS + 1000;
        while (System.currentTimeMillis() < end) {
            tick();
            Thread.sleep(250);
        }
        assertEquals(0, count("NEW LEAD " + next + ": the pilot's mode"), log.toString());
        assertEquals(0, modeAgain, "no pilot's mode sent again");
        assertEquals(List.of(), radioModes, "nothing sent for the switch");
        assertEquals(ArduModes.POSHOLD, p.modeAsked, "no RTL\n" + log);
    }

    /**
     * 2026-11-25 (test day, AG-REVIEW): GPS RESCUE flipped just as the group takes the new lead for out - F-118's stop
     * looks only while it is leaving, and F-116's POS HOLD then goes over GUIDED or a mode not known yet: the pilot's
     * RTL, not in its telemetry yet, was overridden by POS HOLD, and the drone never came home.
     */
    @Test
    void thePilotsModeAsTheNewLeadComesOutGetsNoPosHoldOverIt() throws Exception {
        groupInCells();
        String next = discard();
        VirtualFleetPhone p = phones.get(next);
        long end = System.currentTimeMillis() + 45_000;
        while (System.currentTimeMillis() < end && ops.handingOverForTests()) { // its way out, refresh by refresh
            tick();
            Thread.sleep(100);
        }
        assertFalse(ops.handingOverForTests(), "out of the group by the PC's way\n" + log);
        org.junit.jupiter.api.Assumptions.assumeTrue(count("NEW LEAD " + next + " is out of the group") == 0,
                "the window's refresh saw it out before the pilot's flip this run");
        pilotAsked = true; // GPS RESCUE flipped: RTL to the drone, its telemetry not showing it yet
        link.sendFcCommand(de.droiddrone.common.FcCommand.mode(ArduModes.RTL));
        until(() -> p.modeAsked == ArduModes.RTL, 3000, "RTL on its phone");
        for (int i = 0; i < 8; i++) {
            tick();
            Thread.sleep(250);
        }
        assertEquals(ArduModes.RTL, p.modeAsked, "no POS HOLD over the pilot's RTL\n" + log);
        assertEquals(0, count("NEW LEAD " + next + " is out of the group: POS HOLD"), log.toString());
    }

    /**
     * F-152 (2026-11-25, the pilot's lab test, ArduPilot's own log): flown out of the group, the new lead was stopped by
     * ArduPilot's collision avoidance (LOITER, reason AVOIDANCE) - and 2 s later the way out took GUIDED back and sent it
     * on through the conflict. Once a way out was taken, GUIDED is taken back only from the switch's mode (it came with
     * the sticks, the pilot asked none): ArduPilot's own LOITER stands; the switch's POS HOLD is still flown out.
     */
    @Test
    void aModeArduPilotChoseOnTheWayOutIsNeverOverridden() throws Exception {
        groupInCells();
        mayTakeBack = true;
        switchMode = ArduModes.POSHOLD; // the radio's switch
        String next = discard();
        VirtualFleetPhone p = phones.get(next);
        until(() -> !p.repositions.isEmpty(), 20_000, "on its way out");
        // ArduPilot's avoidance stops it (LOITER) - the phone's MODE here, the PC itself not asked
        long by = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < by && p.copter.mode() == VirtualCopter.Mode.GUIDED) {
            link.sendFcCommand(de.droiddrone.common.FcCommand.mode(ArduModes.LOITER));
            pause(200);
        }
        assertNotEquals(VirtualCopter.Mode.GUIDED, p.copter.mode(), "stopped by its avoidance");
        modeShown = ArduModes.LOITER; // as the window's telemetry shows it
        int ways = p.repositions.size();
        long end = System.currentTimeMillis() + 4000;
        while (System.currentTimeMillis() < end) {
            tick();
            assertNotEquals(VirtualCopter.Mode.GUIDED, p.copter.mode(), "never taken back to GUIDED over ArduPilot's own mode\n" + log);
            Thread.sleep(250);
        }
        assertEquals(ways, p.repositions.size(), "no way out taken while it holds");
        // the switch's mode comes with the sticks (seen in the same test: POS HOLD after the first way out): flown out
        by = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < by && p.modeAsked != ArduModes.POSHOLD) { // the model flies it as a hold
            link.sendFcCommand(de.droiddrone.common.FcCommand.mode(ArduModes.POSHOLD));
            pause(200);
        }
        modeShown = ArduModes.POSHOLD;
        end = System.currentTimeMillis() + 6000;
        while (System.currentTimeMillis() < end && p.repositions.size() == ways) {
            tick();
            Thread.sleep(250);
        }
        assertTrue(p.repositions.size() > ways, "the switch's mode came with the sticks: GUIDED taken back\n" + log);
    }

    /** F-118: what counts as the pilot asking a mode since DISCARD LEAD. */
    @Test
    void thePilotAskingAModeIsTheModeSwitchOrGpsRescueSinceTheDiscard() {
        assertFalse(de.droiddrone.pc.RcSessionAccess.pilotAskedModeSince(0, 0, 10_000), "nothing moved this session");
        assertFalse(de.droiddrone.pc.RcSessionAccess.pilotAskedModeSince(9_000, 8_000, 10_000), "moved before it");
        assertTrue(de.droiddrone.pc.RcSessionAccess.pilotAskedModeSince(10_500, 0, 10_000), "the mode switch since");
        assertTrue(de.droiddrone.pc.RcSessionAccess.pilotAskedModeSince(0, 10_000, 10_000), "GPS RESCUE since");
    }

    /** As above, but the pilot moved the mode switch: never put back in GUIDED - the pilot's switch wins. */
    @Test
    void aModeThePilotChoseIsNeverTakenBack() throws Exception {
        groupInCells();
        switchAtHandOver = true;
        mayTakeBack = false;
        String next = discard();
        VirtualFleetPhone p = phones.get(next);
        assertNotEquals(VirtualCopter.Mode.GUIDED, p.copter.mode(), "the switch's POS HOLD came with the sticks");
        long end = System.currentTimeMillis() + 6000;
        while (System.currentTimeMillis() < end) {
            tick();
            assertNotEquals(VirtualCopter.Mode.GUIDED, p.copter.mode(), "never back in GUIDED\n" + log);
            Thread.sleep(250);
        }
        assertTrue(p.repositions.isEmpty(), "no way out taken: " + p.repositions.size());
        assertTrue(p.repositionsDenied.get() > 0, "asked without 'change to GUIDED', denied");
        assertEquals(0, count("NEW LEAD " + next + ": GUIDED again"), log.toString());
    }

    /**
     * The command itself: DO_REPOSITION above sea level (the group's heights) WITHOUT "change to GUIDED" - out of GUIDED
     * ArduPilot denies it, the pilot's switch wins - then GUIDED's speed (a reposition flies at WPNAV_SPEED).
     */
    @Test
    void theWayOutIsARepositionThatNeverChangesTheModeAndItsSpeed() {
        FakeArduPilot fc = new FakeArduPilot();
        fc.sysId = 64;
        try {
            assertNull(GuidedPoint.flyOut(fc, 61.1859, 11.3738, 312.5, 8));
            com.MAVLink.common.msg_command_int c = fc.commandInts.get(fc.commandInts.size() - 1);
            assertEquals(GuidedPoint.MAV_CMD_DO_REPOSITION, c.command);
            assertEquals(64, c.target_system);
            assertEquals(GuidedPoint.FRAME_AMSL, c.frame, "above sea level");
            assertEquals(312.5f, c.z, 1e-3);
            assertEquals(0, Math.round(c.param2), "no change to GUIDED");
            assertEquals(Math.round(61.1859 * 1e7), c.x);
            assertTrue(fc.commands.contains(GuidedPoint.MAV_CMD_DO_CHANGE_SPEED), "its speed: " + fc.commands);
            float[] sp = fc.commandParams.get(fc.commands.indexOf(GuidedPoint.MAV_CMD_DO_CHANGE_SPEED)); // the first: its ground speed
            assertEquals(GuidedPoint.SPEED_GROUND, Math.round(sp[0]));
            assertEquals(8f, sp[1], 1e-3);
        } finally {
            fc.close();
        }
        FakeArduPilot denied = new FakeArduPilot();
        denied.results.put(GuidedPoint.MAV_CMD_DO_REPOSITION, 2); // DENIED: not in GUIDED
        try {
            assertEquals("not in GUIDED", GuidedPoint.flyOut(denied, 61.18, 11.37, 300, 8));
            assertFalse(denied.commands.contains(GuidedPoint.MAV_CMD_DO_CHANGE_SPEED), "no speed after a refusal");
            assertEquals("no place", GuidedPoint.flyOut(denied, Double.NaN, 11.37, 300, 8));
        } finally {
            denied.close();
        }
        FakeArduPilot back = new FakeArduPilot();
        try {
            assertNull(GuidedPoint.flyOut(back, 61.18, 11.37, 300, 8, true));
            assertEquals(GuidedPoint.CHANGE_TO_GUIDED, Math.round(back.commandInts.get(back.commandInts.size() - 1).param2),
                    "with 'change to GUIDED' when taken back");
        } finally {
            back.close();
        }
    }

    /**
     * F-114's lab retest, F-118: when the way out may take GUIDED back - the pilot asked no mode since DISCARD LEAD, and
     * the drone is in the switch's mode or its follower's hold, never a failsafe's or a mission's.
     */
    @Test
    void guidedIsTakenBackOnlyWhenThePilotAskedNoModeAndNoFailsafeFlies() {
        assertTrue(GuidedPoint.takeGuidedBack(false, ArduModes.POSHOLD), "the switch's POS HOLD came with the sticks");
        assertTrue(GuidedPoint.takeGuidedBack(false, ArduModes.LOITER), "a follower holding in its cell (F-118)");
        assertTrue(GuidedPoint.takeGuidedBack(false, ArduModes.ACRO), "the switch at ACRO");
        assertFalse(GuidedPoint.takeGuidedBack(true, ArduModes.POSHOLD), "the pilot asked a mode since: the pilot's");
        assertFalse(GuidedPoint.takeGuidedBack(true, ArduModes.LOITER));
        for (int m : new int[]{ArduModes.RTL, ArduModes.SMART_RTL, ArduModes.AUTO_RTL, ArduModes.LAND, ArduModes.BRAKE, ArduModes.AUTO})
            assertFalse(GuidedPoint.takeGuidedBack(false, m), "a failsafe's or a mission's mode: " + m);
        assertFalse(GuidedPoint.takeGuidedBack(false, -1), "mode not known");
        assertFalse(GuidedPoint.takeGuidedBack(false, ArduModes.GUIDED), "in GUIDED: nothing to take");
    }

    /**
     * F-118 (the model): a new lead holding in LOITER in its cell (its phone's follower rule) at DISCARD LEAD. Before,
     * GUIDED was taken back only for the switch's mode: all its ways out were denied until the safety net.
     */
    @Test
    void aNewLeadHoldingInLoiterIsFlownOutToo() throws Exception {
        groupInCells();
        switchAtHandOver = true;
        switchMode = ArduModes.LOITER; // the follower's hold: LOITER, not the switch's POS HOLD
        String next = discard();
        VirtualFleetPhone p = phones.get(next);
        assertNotEquals(VirtualCopter.Mode.GUIDED, p.copter.mode(), "holding, not in GUIDED");
        until(() -> count("NEW LEAD " + next + " is out of the group: POS HOLD - fly it.") > 0, 45_000, "out by the PC's way");
        assertFalse(p.repositions.isEmpty(), "flown out");
        assertEquals(0, count("! NEW LEAD " + next + ": FLY IT OUT"), log.toString());
    }

    /** F-114's lab retest: the mode switch's first position is no move; a new band is, at its time. */
    @Test
    void theModeSwitchWatchTakesOnlyAMoveAsAMove() {
        de.droiddrone.pc.RcSessionAccess.Watch w = new de.droiddrone.pc.RcSessionAccess.Watch();
        short[] ch = new short[12];
        java.util.Arrays.fill(ch, (short) 1500);
        ch[5] = 2000; // AUX2 at the top: POS HOLD
        w.frame(ch, 5, 1000);
        assertEquals(0, w.movedAt(), "the first position seen");
        assertEquals(ArduModes.POSHOLD, w.mode());
        ch[5] = 1990; // the same band
        w.frame(ch, 5, 2000);
        assertEquals(0, w.movedAt());
        ch[5] = 1000; // moved
        w.frame(ch, 5, 3000);
        assertEquals(3000, w.movedAt());
        w.frame(null, 5, 4000);
        w.frame(ch, 3, 4000);
        assertEquals(3000, w.movedAt(), "no frame or no switch: nothing");
    }
}
