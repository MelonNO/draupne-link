package de.droiddrone.pc.gui;

import de.droiddrone.common.launch.LaunchSequence;
import de.droiddrone.pc.FleetSwitches;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.air.virt.VirtualFleetPhone;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.swing.JMenuItem;
import javax.swing.SwingUtilities;
import java.net.InetSocketAddress;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25, the fleet code review's findings that need drones flying: FleetOps' own controls pressed on Swing's
 * thread, its once-a-second tick, virtual fleet phones on loopback (kinematic copters for ArduPilot). Names and places
 * made up; real time.
 */
class FleetReviewLoopbackTest {
    static final double LAT = 60.0, LON = 10.0;
    private final Map<String, VirtualFleetPhone> phones = new LinkedHashMap<>();
    private final List<String> log = new CopyOnWriteArrayList<>();
    private volatile String flown = "Lead";
    /** Q-40: the ArduPilot mode of the drone flown here, as the window's telemetry says it (-1: not known). */
    private volatile int flownMode = -1;
    /** Q-72: the modes asked of the drone flown here ("drone mode"). */
    private final List<String> modesAsked = new CopyOnWriteArrayList<>();
    /** The ground the phones stand on (AMSL), and the ground the PC's map has (a function of the place). */
    private volatile double ground = 0;
    private volatile de.droiddrone.pc.route.TerrainSource terrain = (lat, lon) -> ground;
    /** Where the drone flown here is, as the window says (null: its phone's place now). */
    private FleetOps ops;
    /** F-179: the name service's drones in the air with nobody at their sticks (CALL RESERVE's airborne answers); off: none. */
    private volatile boolean airborneAnswers;
    /**
     * F-207 (2026-11-26, the pilot's session): the window's link after a hand-over - ArduPilot's info and a fresh status
     * linkUpMs after it (flownPhone null, flownArduMode -1 until then), ARMED only after two statuses in a row armedKnownMs
     * after it (flownArmed false until then). 0: at once, as before. handedAt: the last hand-over (wall clock ms).
     */
    private volatile long linkUpMs, armedKnownMs, handedAt;

    private long sinceHandOver() {
        return System.currentTimeMillis() - handedAt;
    }

    @AfterEach
    void close() {
        if (ops != null) ops.close();
        for (VirtualFleetPhone p : phones.values()) p.close();
    }

    private VirtualFleetPhone phone(String id, double e, double n, double alt) throws Exception {
        VirtualFleetPhone p = new VirtualFleetPhone(id, LAT, LON, ground, e, n, alt, "DD");
        p.copter.climb = 8;
        p.copter.guidedSpeed = 15;
        phones.put(id, p);
        return p;
    }

    private VirtualFleetPhone onTheGround(String id, double e, double n) throws Exception {
        VirtualFleetPhone p = phone(id, e, n, ground);
        p.landed();
        return p;
    }

    private FleetOps ops() {
        return new FleetOps(new FleetOps.Host() {
            public String flownPhone() {
                return sinceHandOver() < linkUpMs ? null : flown; // F-207: as the window, its FC's info first
            }

            /** As the window: the link to the new lead opens at once; what it knows of its FC comes later (F-207). */
            public void handOver(String phone, boolean flying) {
                flown = phone;
                handedAt = System.currentTimeMillis();
            }

            public InetSocketAddress addressOf(String phone) {
                VirtualFleetPhone p = phones.get(phone);
                return p == null ? null : p.address();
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

            public void flyNow(String phone) {
                flown = phone;
            }

            public boolean flownArmed() {
                VirtualFleetPhone p = phones.get(flown);
                return sinceHandOver() >= armedKnownMs && p != null && p.armed();
            }

            public int flownArduMode() {
                return sinceHandOver() < linkUpMs ? -1 : flownMode;
            }

            public boolean flownMode(int mode) {
                modesAsked.add(flown + " " + mode); // Q-72: what the window would send the drone flown here
                return true;
            }

            public double[] flownPosition() {
                VirtualFleetPhone p = phones.get(flown);
                return p == null ? null : p.latLon();
            }

            public long checkInWaitMs(String phone) {
                return 0;
            }

            public boolean confirm(String question) {
                return true;
            }

            public de.droiddrone.pc.route.TerrainSource terrain() {
                return (lat, lon) -> terrain.heightM(lat, lon);
            }

            public List<FleetOps.Airborne> airborne() {
                if (!airborneAnswers) return List.of();
                List<FleetOps.Airborne> up = new java.util.ArrayList<>();
                for (Map.Entry<String, VirtualFleetPhone> e : phones.entrySet()) {
                    double[] at = e.getValue().latLon();
                    if (e.getValue().armed() && at != null) up.add(new FleetOps.Airborne(e.getKey(), at[0], at[1]));
                }
                return up;
            }
        });
    }

    private void tick() {
        try {
            SwingUtilities.invokeAndWait(ops::tickReserves);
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

    /** Ticks for a while, as the window does. */
    private void ticks(long ms) throws InterruptedException {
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

    private String state(String drone) {
        String[] s = new String[1];
        try {
            SwingUtilities.invokeAndWait(() -> s[0] = ops.stateOf(drone));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        return s[0];
    }

    private long count(String startsWith) {
        return log.stream().filter(l -> l.startsWith(startsWith)).count();
    }

    /** The lead flown by the pilot (holding east of the group) and two followers. */
    private void group() throws Exception {
        VirtualFleetPhone lead = phone("Lead", 200, 0, 90);
        lead.copter.pilot(200, 0, 90);
        phone("F1", -30, -30, 60);
        phone("F2", 30, 30, 70);
    }

    private void form(String... followers) throws Exception {
        for (String f : followers) click(f, "FOLLOW GROUP: add");
        click(followers[0], "FOLLOW GROUP: start");
        until(() -> ops.picture() != null, 10_000, "the group formed");
    }

    private void mark(String drone) throws Exception {
        click(drone, "SAFE TO AUTOLAUNCH, ADD TO RESERVE");
        until(() -> ops.isMarked(drone), 2000, drone + " marked");
        Thread.sleep(1500); // its report, with where it stands
        tick();
    }

    private void autolaunch(String drone) throws Exception {
        SwingUtilities.invokeAndWait(() -> ops.autolaunch(drone));
    }

    /** The pilot presses DISCARD LEAD on the radio; returns the drone flown here afterwards (the new lead). */
    private String discard() throws Exception {
        ops.onSwitch(FleetSwitches.DISCARD_LEAD);
        SwingUtilities.invokeAndWait(() -> { }); // the switch's work, on Swing's thread
        SwingUtilities.invokeAndWait(() -> { }); // the hand-over's
        return flown;
    }

    /** The pilot flies this drone off, far from the group. */
    private void flyOff(String drone, double e, double n, double alt) {
        VirtualFleetPhone p = phones.get(drone);
        synchronized (p.copter) {
            p.copter.pilot(e, n, alt);
        }
    }

    /**
     * R2: DISCARD LEAD in flight - the old lead joins the new lead's group as a follower. Before, it was added at once,
     * while the new lead was still leaving: the group still took its reports for the lead's, none came for it as a
     * member, and the next tick had it LOST - "LINK LOST Lead", the critical alert, on every DISCARD.
     */
    @Test
    void theDiscardedLeadJoinsAsAFollowerOnceTheNewLeadIsOutNeverLost() throws Exception {
        group();
        ops = ops();
        form("F1", "F2");
        until(() -> ops.memberStateForTests("F1") == de.droiddrone.pc.air.GroupController.State.IN_CELL
                && ops.memberStateForTests("F2") == de.droiddrone.pc.air.GroupController.State.IN_CELL, 30_000, "both in their cells");
        String next = discard();
        assertNotEquals("Lead", next, "the sticks went to the new lead " + log);
        ticks(4000);
        assertEquals(0, count("! LINK LOST Lead"), "the old lead never lost: " + log);
        flyOff(next, 350, -350, 90);
        until(() -> ops.memberStateForTests("Lead") != null, 90_000, "the old lead in the group, once the new one is out");
        ticks(3000);
        assertEquals(0, count("! LINK LOST Lead"), log.toString());
        assertTrue(log.stream().anyMatch(l -> l.contains("DISCARD LEAD: Lead joins " + next + "'s group as a follower")), log.toString());
    }

    /**
     * Q-40 (2026-11-25, the pilot: "never"): a lead sent home (GPS RESCUE: RTL) and then discarded is never made a follower
     * of the new lead - a follower's GUIDED targets would take it out of its RTL. It goes on home.
     */
    @Test
    void aLeadGoingHomeDiscardedIsNoFollower() throws Exception {
        group();
        ops = ops();
        form("F1", "F2");
        until(() -> ops.memberStateForTests("F1") == de.droiddrone.pc.air.GroupController.State.IN_CELL
                && ops.memberStateForTests("F2") == de.droiddrone.pc.air.GroupController.State.IN_CELL, 30_000, "both in their cells");
        flownMode = de.droiddrone.pc.ArduModes.RTL; // GPS RESCUE on: ArduPilot says RTL
        String next = discard();
        assertNotEquals("Lead", next, "the sticks went to the new lead " + log);
        flyOff(next, 350, -350, 90);
        until(() -> ops.memberStateForTests(next) == null, 90_000, "the new lead out of the group");
        ticks(4000);
        assertNull(ops.memberStateForTests("Lead"), "a lead going home is no follower: " + log);
        assertTrue(log.stream().anyMatch(l -> l.contains("DISCARD LEAD: Lead in RTL - not in the group, it goes on.")), log.toString());
        assertTrue(FleetOps.goingHome(de.droiddrone.pc.ArduModes.LAND) && FleetOps.goingHome(de.droiddrone.pc.ArduModes.SMART_RTL));
        assertFalse(FleetOps.goingHome(de.droiddrone.pc.ArduModes.POSHOLD) || FleetOps.goingHome(-1) || FleetOps.goingHome(255));
    }

    /**
     * F-106 (the test night's BTR run): a lead discarded because it broke - its link gone - joins no group. Before, it was
     * added as a follower once the new lead was out: the group counted it and LINK LOST sounded for it.
     */
    @Test
    void aBrokenLeadDiscardedJoinsNoGroup() throws Exception {
        group();
        ops = ops();
        form("F1", "F2");
        until(() -> ops.memberStateForTests("F1") == de.droiddrone.pc.air.GroupController.State.IN_CELL
                && ops.memberStateForTests("F2") == de.droiddrone.pc.air.GroupController.State.IN_CELL, 30_000, "both in their cells");
        phones.get("Lead").setLink(false); // broken: nothing more from it
        String next = discard();
        assertNotEquals("Lead", next, "the sticks went to the new lead " + log);
        flyOff(next, 350, -350, 90);
        until(() -> ops.memberStateForTests(next) == null, 90_000, "the new lead out of the group");
        ticks(4000);
        assertNull(ops.memberStateForTests("Lead"), "the broken lead is no follower: " + log);
        assertTrue(log.stream().anyMatch(l -> l.contains("DISCARD LEAD: Lead not heard - not in the group")), log.toString());
    }

    /**
     * R19: DISCARD LEAD while the pilot flies a drone that isn't the group's lead (TAKE CONTROL of another): that drone
     * is no discarded lead and joins no group. Before, it was added to the group as a follower.
     */
    @Test
    void discardWhileFlyingAnotherDroneAddsItToNoGroup() throws Exception {
        group();
        VirtualFleetPhone x = phone("X", 300, 300, 80);
        x.copter.pilot(300, 300, 80);
        ops = ops();
        form("F1", "F2");
        until(() -> ops.memberStateForTests("F1") == de.droiddrone.pc.air.GroupController.State.IN_CELL
                && ops.memberStateForTests("F2") == de.droiddrone.pc.air.GroupController.State.IN_CELL, 30_000, "both in their cells");
        flown = "X"; // the pilot flies X now; Lead still leads the group
        String next = discard();
        assertNotEquals("X", next);
        ticks(3000);
        assertNull(ops.memberStateForTests("X"), "X is no follower: " + log);
        flyOff(next, 350, -350, 90);
        until(() -> ops.memberStateForTests(next) == null, 90_000, "the new lead out of the group");
        ticks(3000);
        assertNull(ops.memberStateForTests("X"), "X is no follower after the hand-over either: " + log);
        assertTrue(log.stream().noneMatch(l -> l.contains("X joins")), log.toString());
    }

    /**
     * R8: a reserve on its way that the pilot takes (flown here now) is no reserve any more. Before, it was still
     * asked where to join: "R1 holds: no lead to join" about the pilot's own drone, and its call never ended (the OSD
     * kept "+1 RESERVE R1").
     */
    @Test
    void aReserveThePilotTakesIsNoReserveAnyMore() throws Exception {
        VirtualFleetPhone lead = phone("Lead", 200, 0, 90);
        lead.copter.pilot(200, 0, 90);
        VirtualFleetPhone r = onTheGround("R1", -150, 60);
        ops = ops();
        mark("R1");
        SwingUtilities.invokeAndWait(() -> ops.callReserves(1)); // no group yet: it comes to Lead
        for (int i = 0; i < 300 && r.launchState() != LaunchSequence.CLIMBING; i++) {
            tick();
            Thread.sleep(100);
        }
        assertEquals(LaunchSequence.CLIMBING, r.launchState(), log.toString());
        flown = "R1"; // the pilot takes it, climbing
        until(() -> r.launchState() == LaunchSequence.ON_THE_WAY, 30_000, "R1 up");
        ticks(3000);
        assertTrue(log.stream().noneMatch(l -> l.contains("R1 holds")), "the pilot's own drone holds for nobody: " + log);
        SwingUtilities.invokeAndWait(() -> ops.refreshOsd(null, MonoClock.ms() + 10_000));
        String reserves = ops.osd().reserves();
        assertTrue(reserves == null || !reserves.contains("R1"), "its call is over: " + reserves);
    }

    /**
     * R6: CALL RESERVE x2 with no group - the first reserve past the floor forms the group round the drone flown here,
     * the second joins it. Before, the second past the floor while the first's group was still forming (its lead not
     * heard yet) formed a group of its own, which took the first one's place.
     */
    @Test
    void twoReservesCalledWithNoGroupMakeOneGroup() throws Exception {
        VirtualFleetPhone lead = phone("Lead", 200, 0, 90);
        lead.copter.pilot(200, 0, 90);
        onTheGround("R1", -150, 60);
        onTheGround("R2", -150, 120);
        ops = ops();
        mark("R1");
        mark("R2");
        lead.setLink(false); // the lead's phone not heard for a moment: the first group is a while forming
        SwingUtilities.invokeAndWait(() -> ops.callReserves(2));
        until(() -> passedFloor("R1") && passedFloor("R2"), 60_000, "both past the floor");
        lead.setLink(true);
        SwingUtilities.invokeAndWait(() -> ops.refreshOsd(null, MonoClock.ms() + 60_000)); // the flown drone asked to report
        until(() -> ops.memberStateForTests("R1") != null && ops.memberStateForTests("R2") != null, 30_000, "both in the group");
        ticks(2000);
        assertEquals(1, log.stream().filter(l -> l.startsWith("FOLLOW GROUP: 1 followers")).count(), "one group: " + log);
        assertNotNull(ops.memberStateForTests("R1"));
        assertNotNull(ops.memberStateForTests("R2"));
    }

    /**
     * F-179 (2026-11-26, the lab's L10): AUTOLAUNCHed and holding, then CALL RESERVE with no group - it answers in the
     * air and follows the drone flown here (FOLLOW GROUP of it). Its launch's words kept coming and took it in again as
     * a reserve: in the lab "X joins the group." 0.2 s after "FOLLOW GROUP: 3 followers" (back to APPROACH, a new place at
     * the wedge's end); here, one word while the group was still asking where its drones are, "R1: group lost - joins
     * Lead." - a second group - and "R1 joins Lead's group." It is a follower of the one group from the start on.
     */
    @Test
    void aHolderCalledIntoANewGroupIsNotTakenInAgainAsAReserve() throws Exception {
        VirtualFleetPhone lead = phone("Lead", 200, 0, 90);
        lead.copter.pilot(200, 0, 90);
        onTheGround("R1", -150, 60);
        ops = ops();
        autolaunch("R1");
        until(() -> "HOLDING".equals(state("R1")), 60_000, "R1 up and holding");
        until(() -> count("AUTOLAUNCH: R1 holds at") == 1, 5000, "the holding said");
        airborneAnswers = true;
        SwingUtilities.invokeAndWait(() -> ops.callReserves(1));
        until(() -> ops.memberStateForTests("R1") != null, 15_000, "R1 follows the lead");
        assertEquals(1, count("CALL RESERVE: R1 (in the air) - it follows Lead."), log.toString());
        ticks(4000); // its launch's words, once a second
        assertEquals(0, log.stream().filter(l -> l.contains("R1 joins")).count(), "a follower from the start, never taken in again: " + log);
        until(() -> FleetOps.inFormation(ops.memberStateForTests("R1")), 60_000, "R1 in its place");
        assertEquals(0, log.stream().filter(l -> l.contains("R1 joins")).count(), "in its place, never taken in again: " + log);
        assertEquals(1, count("FOLLOW GROUP: 1 followers"), "one group: " + log);
    }

    private boolean passedFloor(String drone) {
        de.droiddrone.common.launch.LaunchWire.Status[] s = new de.droiddrone.common.launch.LaunchWire.Status[1];
        try {
            SwingUtilities.invokeAndWait(() -> s[0] = ops.launchStatus(drone));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        return s[0] != null && s[0].passedFloor;
    }

    /**
     * R7: DISCARD LEAD with nobody of the group to take over gives the sticks to a reserve on its way only when it is
     * really flying there - heard lately, armed, not lost. Before, the last launch word was enough: a reserve whose link
     * was gone (LOST in the group) was made the new lead, and the pilot's sticks went to a drone nobody heard.
     */
    @Test
    void discardGivesTheSticksToNoReserveNobodyHears() throws Exception {
        VirtualFleetPhone lead = phone("Lead", 200, 0, 90);
        lead.copter.pilot(200, 0, 90);
        VirtualFleetPhone f1 = phone("F1", -30, -30, 60);
        VirtualFleetPhone r = onTheGround("R1", -150, 60);
        ops = ops();
        form("F1");
        mark("R1");
        SwingUtilities.invokeAndWait(ops::callReserve);
        until(() -> ops.memberStateForTests("R1") != null, 60_000, "R1 joined, on its way");
        f1.setLink(false); // both gone quiet: lost in the group
        r.setLink(false);
        until(() -> ops.memberStateForTests("R1") == de.droiddrone.pc.air.GroupController.State.LOST
                && ops.memberStateForTests("F1") == de.droiddrone.pc.air.GroupController.State.LOST, 15_000, "both lost");
        ticks(4000); // R1's last report a few seconds old
        String next = discard();
        assertEquals("Lead", next, "the sticks stay: " + log);
        assertTrue(log.stream().anyMatch(l -> l.contains("no other drone flying to take over")), log.toString());
    }

    /**
     * Q-72 (2026-11-26, the pilot: "Make that reserve the new lead at once (it never flies the layer)"): DISCARD LEAD with
     * nobody of the group in a place (F1 cut off) and the only drone left a reserve on its way that the group can't take
     * in - no layer under the ceiling (it holds, Q-71). It is the new lead at once: the sticks go to it, POS HOLD over its
     * GUIDED as for any new lead, its call ends; it never climbs to a layer over the ceiling, never gets a follower's
     * orders, and F1, back, follows it. Before, "DISCARD LEAD: R1 not taken: no layer under the ceiling." and "no other
     * drone flying to take over".
     */
    @Test
    void discardMakesAReserveWithNoLayerTheNewLeadAtOnce() throws Exception {
        VirtualFleetPhone lead = phone("Lead", 200, 0, 90);
        lead.copter.pilot(200, 0, 90);
        VirtualFleetPhone f1 = phone("F1", -30, -30, 60);
        VirtualFleetPhone r = onTheGround("R1", -150, 60);
        ops = ops();
        // one follower: the point at 70 m (a step over the 60 m floor), the over-layer at 80; a reserve's approach layer
        // a step over that, at 90 m, is over the 85 m ceiling
        double ceiling = 85;
        SwingUtilities.invokeAndWait(() -> ops.setDesignForTests(de.droiddrone.pc.air.GroupDesign.with(
                de.droiddrone.pc.air.AirParams.defaults(), 20, 10, 20, 120, 100, 60, ceiling)));
        double[] highest = {Double.NEGATIVE_INFINITY};
        java.util.concurrent.atomic.AtomicBoolean done = new java.util.concurrent.atomic.AtomicBoolean();
        Thread watch = new Thread(() -> { // R1's height all along, ten times a second
            while (!done.get()) {
                highest[0] = Math.max(highest[0], r.copter.u);
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "q72-height");
        watch.setDaemon(true);
        watch.start();
        try {
            autolaunch("R1");
            until(() -> "HOLDING".equals(state("R1")), 60_000, "R1 up and holding");
            form("F1");
            until(() -> count("! R1 holds: no layer under the ceiling - joins when one frees.") == 1, 20_000, "R1 holding, no layer");
            SwingUtilities.invokeAndWait(() -> ops.refreshOsd(null, MonoClock.ms() + 10_000));
            assertTrue(String.valueOf(ops.osd().reserves()).contains("R1"), "its call still on: " + ops.osd().reserves());
            f1.setLink(false); // cut off: nobody of the group in a place
            until(() -> ops.memberStateForTests("F1") == de.droiddrone.pc.air.GroupController.State.LOST, 15_000, "F1 lost");
            String next = discard();
            assertEquals("R1", next, "the sticks to R1 at once: " + log);
            assertTrue(log.contains("DISCARD LEAD: R1 (on its way) is the new lead."), log.toString());
            assertEquals(0, count("! DISCARD LEAD: no other drone flying"), log.toString());
            flownMode = de.droiddrone.pc.ArduModes.GUIDED; // R1's telemetry: its launch flew it in GUIDED
            SwingUtilities.invokeAndWait(() -> ops.refreshOsd(null, MonoClock.ms()));
            assertEquals("DISCARD LEAD: R1 (ON ITS WAY) IS THE NEW LEAD.", ops.osd().notice());
            // flown as any new lead: out of no group's GUIDED - POS HOLD, the sticks fly it (FleetOps.newLeadOut)
            assertFalse(ops.newLeadLeaving(), log.toString());
            assertTrue(modesAsked.contains("R1 " + de.droiddrone.pc.ArduModes.POSHOLD), "POS HOLD for R1: " + modesAsked);
            assertTrue(log.contains("NEW LEAD R1 is out of the group: POS HOLD - fly it."), log.toString());
            // the old lead: as the code does for any DISCARD with no layer under the ceiling - not made a follower
            // 2026-12-01 (Q-88, the pilot: "join"): it holds and joins when a layer frees (oldLeadWithNoLayerHoldsAndJoins...).
            // Before, "DISCARD LEAD: Lead not in the group: no layer under the ceiling." and never in the group
            assertTrue(log.contains("DISCARD LEAD: Lead holds: no layer under the ceiling - joins when one frees."), log.toString());
            SwingUtilities.invokeAndWait(() -> ops.refreshOsd(null, MonoClock.ms() + 10_000));
            String reserves = ops.osd().reserves();
            assertTrue(reserves == null || !reserves.contains("R1"), "its call is over: " + reserves);
            f1.setLink(true);
            ticks(2000);
            flyOff("R1", -150, 450, 60);
            until(() -> f1.copter.n > 250 && FleetOps.inFormation(ops.memberStateForTests("F1")), 120_000, "F1 follows R1");
            assertEquals("R1", ops.picture().lead(), "the group's lead");
            assertNull(ops.memberStateForTests("R1"), "never a member: " + log);
            assertEquals(0, r.groupOrders.get(), "never a follower's GUIDED orders");
            assertFalse(r.isFollower());
            assertTrue(log.stream().noneMatch(l -> l.startsWith("R1 joins")), "never taken in: " + log);
        } finally {
            done.set(true);
            watch.join(1000);
        }
        assertTrue(highest[0] <= ceiling, "never over the ceiling: " + highest[0]);
    }

    /**
     * 2026-12-01 (Q-88, the pilot: "join"): Q-72's case - DISCARD LEAD made a reserve on its way the lead, and the old lead
     * has no layer under the ceiling. It holds (in the mode it was left in, E3) and joins once a layer frees, as Q-71's
     * reserves: said once in the log (the OSD keeps the new lead's line), and again when it joins. Here the floor stepped
     * down frees one.
     * Before, "DISCARD LEAD: Lead not in the group: no layer under the ceiling." and it was never in the group.
     */
    @Test
    void anOldLeadWithNoLayerUnderTheCeilingHoldsAndJoinsWhenOneFrees() throws Exception {
        VirtualFleetPhone lead = phone("Lead", 200, 0, 80);
        lead.copter.pilot(200, 0, 80);
        VirtualFleetPhone f1 = phone("F1", -30, -30, 60);
        onTheGround("R1", -150, 60);
        ops = ops();
        // as Q-72's case: one follower, the point at 70 m, the over-layer at 80; the next approach layer at 90 m is over
        // the 85 m ceiling
        SwingUtilities.invokeAndWait(() -> ops.setDesignForTests(de.droiddrone.pc.air.GroupDesign.with(
                de.droiddrone.pc.air.AirParams.defaults(), 20, 10, 20, 120, 100, 60, 85)));
        autolaunch("R1");
        until(() -> "HOLDING".equals(state("R1")), 60_000, "R1 up and holding");
        form("F1");
        until(() -> count("! R1 holds: no layer under the ceiling - joins when one frees.") == 1, 20_000, "R1 holding, no layer");
        f1.setLink(false); // cut off: nobody of the group in a place
        until(() -> ops.memberStateForTests("F1") == de.droiddrone.pc.air.GroupController.State.LOST, 15_000, "F1 lost");
        assertEquals("R1", discard(), "R1 the new lead at once (Q-72): " + log);
        String holds = "DISCARD LEAD: Lead holds: no layer under the ceiling - joins when one frees.";
        until(() -> log.contains(holds), 10_000, "the old lead holding");
        SwingUtilities.invokeAndWait(() -> ops.refreshOsd(null, MonoClock.ms()));
        assertEquals("DISCARD LEAD: R1 (ON ITS WAY) IS THE NEW LEAD.", ops.osd().notice(), "the OSD keeps the new lead's line");
        f1.setLink(true);
        until(() -> FleetOps.inFormation(ops.memberStateForTests("F1")), 60_000, "F1 back in its place");
        ticks(3000); // asked again at each tick, said once
        assertEquals(1, log.stream().filter(holds::equals).count(), "said once: " + log);
        assertNull(ops.memberStateForTests("Lead"), "not in the group yet: " + log);
        assertFalse(log.stream().anyMatch(l -> l.startsWith("DISCARD LEAD: Lead not in the group")), "never let go: " + log);
        click("F1", "Floor -5 m");
        click("F1", "Floor -5 m"); // 50 m: the next approach layer at 80 m, under the ceiling
        until(() -> ops.memberStateForTests("Lead") != null, 30_000, "the old lead joins");
        String joins = "Lead joins: a layer under the ceiling is free.";
        assertEquals(1, log.stream().filter(joins::equals).count(), "the join said: " + log);
        assertTrue(log.indexOf(joins) > log.indexOf(holds), log.toString());
        assertTrue(log.contains("DISCARD LEAD: Lead joins R1's group as a follower."), log.toString());
        assertEquals(1, log.stream().filter(holds::equals).count(), "the hold said once: " + log);
    }

    /**
     * R9: AUTOLAUNCH holds at the floor over itself - also where the map's ground at its spot is a metre over its home
     * (the DEM and its barometer never agree to the centimetre). Before, its approach was "raised" by a whole layer
     * over its own spot and it held at the floor and a layer.
     */
    @Test
    void autolaunchHoldsAtTheFloorWhereTheMapIsAMetreHigher() throws Exception {
        ground = 100;
        terrain = (lat, lon) -> 101;
        VirtualFleetPhone r = onTheGround("R1", -150, 60);
        ops = ops();
        autolaunch("R1");
        until(() -> "HOLDING".equals(state("R1")), 60_000, "R1 up and holding");
        ticks(2000);
        assertEquals(ground + ops.floorM(), r.copter.u, 3.0, "at the floor over itself (the quick climb's overshoot), not a layer over it");
        assertTrue(log.stream().noneMatch(l -> l.contains("approach raised")), log.toString());
    }

    /**
     * 2026-11-27 lab-group-buttons (lab-0100, L10): three AUTOLAUNCHes with no formation, 25 m apart, as the lab's row -
     * each straight up over itself to a layer of its own and holding there: the floor, a step over it, two steps over it
     * (AC-2 / AC-5: drones out of a group never share a layer within 500 m, LayerTable.OWN_LAYER_RANGE_M; AC-12: without
     * GNSS only height keeps them apart). The menu, the launch's line and the hold's line say the height each really
     * takes. Before, all three said 40 m - "AUTOLAUNCH (40 M)", "up to 40 m over itself", "holds at 40 m" - while the
     * PC sent the second and third to 50 and 60 m (ArduPilot's dataflash in the lab: NAV_TAKEOFF 40 / 50 / 60).
     */
    @Test
    void threeAutolaunchesHoldEachAtALayerOfItsOwnAndSaySo() throws Exception {
        List<VirtualFleetPhone> r = List.of(onTheGround("R1", -150, 60), onTheGround("R2", -125, 60), onTheGround("R3", -100, 60));
        ops = ops();
        double floor = ops.floorM(), step = ops.design().layerM();
        for (int i = 0; i < r.size(); i++) {
            String d = "R" + (i + 1);
            long want = Math.round(floor + i * step);
            mark(d); // its report in: AUTOLAUNCH goes at once
            List<String> menu = new java.util.ArrayList<>();
            SwingUtilities.invokeAndWait(() -> ops.items(d).forEach(m -> menu.add(m.getText())));
            assertTrue(menu.contains(FleetOps.AUTOLAUNCH_ITEM + " (" + want + " M)"), d + "'s menu says the height it will take: " + menu);
            autolaunch(d);
            String up = "AUTOLAUNCH: " + d + " - up to " + want + " m over itself, then holds.";
            until(() -> log.contains(up), 20_000, up);
            until(() -> count("CALLED " + d) == 1, 5000, d + " called"); // its layer taken before the next one's menu
        }
        until(() -> "HOLDING".equals(state("R1")) && "HOLDING".equals(state("R2")) && "HOLDING".equals(state("R3")), 60_000, "all three up and holding");
        ticks(2000);
        for (int i = 0; i < r.size(); i++) {
            String d = "R" + (i + 1);
            long want = Math.round(floor + i * step);
            assertEquals(ground + want, r.get(i).copter.u, 3.0, d + " holds at a layer of its own over itself");
            assertEquals(want, r.get(i).orderedApproachM(), 1e-6, d + "'s launch order");
            assertEquals(1, count("AUTOLAUNCH: " + d + " holds at " + want + " m; it joins the next formation."), d + ": the hold says its height: " + log);
        }
        for (int i = 0; i < r.size(); i++)
            for (int j = i + 1; j < r.size(); j++)
                assertTrue(Math.abs(r.get(i).copter.u - r.get(j).copter.u) >= step - 3, "R" + (i + 1) + " and R" + (j + 1)
                        + " a layer apart (AC-2): " + r.get(i).copter.u + " / " + r.get(j).copter.u);
    }

    /**
     * R11: an AUTOLAUNCH up and holding is no reserve on the ground any more. Before, it stayed marked: DISPATCH counted
     * it and sent it a route and a launch its phone ignored (sent again for good), and GROUP FLIGHT listed it a reserve.
     */
    @Test
    void anAutolaunchHolderIsNoMarkedReserve() throws Exception {
        onTheGround("R1", -150, 60);
        ops = ops();
        autolaunch("R1");
        until(() -> "HOLDING".equals(state("R1")), 60_000, "R1 up and holding");
        ticks(1500);
        assertFalse(ops.isMarked("R1"), "in the air: no longer SAFE TO AUTOLAUNCH " + log);
        List<JMenuItem>[] items = new List[1];
        SwingUtilities.invokeAndWait(() -> items[0] = ops.placeItems(LAT, LON));
        assertEquals(List.of(), items[0].stream().map(JMenuItem::getText).toList(), "no DISPATCH of it");
        FleetOps.GroupView[] v = new FleetOps.GroupView[1];
        SwingUtilities.invokeAndWait(() -> v[0] = ops.groupView());
        assertFalse(v[0].reserves().contains("R1"), "GROUP FLIGHT: no reserve " + v[0].reserves());
    }

    /**
     * R15: an AUTOLAUNCH its phone refuses (LOW BATTERY here) is said where the pilot looks - the alert and the OSD.
     * Before, NOT LAUNCHED only went to the log.
     */
    @Test
    void anAutolaunchItsPhoneRefusesIsSaidOnTheOsd() throws Exception {
        VirtualFleetPhone r = onTheGround("R1", -150, 60);
        r.copter.battery = 10;
        ops = ops();
        autolaunch("R1");
        until(() -> r.launchState() == LaunchSequence.NOT_LAUNCHED, 60_000, "refused by its phone");
        until(() -> log.stream().anyMatch(l -> l.startsWith("! NOT LAUNCHED") && l.contains("R1")), 5000, "the alert");
        SwingUtilities.invokeAndWait(() -> ops.refreshOsd(null, MonoClock.ms() + 1000));
        assertNotNull(ops.osd().notice(), log.toString());
        assertTrue(ops.osd().notice().contains("NOT LAUNCHED") && ops.osd().notice().contains("LOW BATTERY"), ops.osd().notice());
    }

    /**
     * R17: a drone whose height is off the map is not launched - said once. Before, the cancel of its call went back
     * through the order path while it was still marked: a second return plan, the drone woken for a cancel, and the
     * second plan said NOT LAUNCHED and cleared the mark again (two alerts 16 ms apart in the lab's log).
     */
    @Test
    void aHeightOffTheMapIsSaidOnce() throws Exception {
        ground = 100;
        terrain = (lat, lon) -> 120; // its barometer 20 m under the map
        onTheGround("R1", -150, 60);
        ops = ops();
        autolaunch("R1");
        until(() -> count("! NOT LAUNCHED: R1") > 0, 30_000, "not launched");
        ticks(3000);
        assertEquals(1, count("! NOT LAUNCHED: R1"), log.toString());
        assertEquals(1, count("SAFE TO AUTOLAUNCH cleared: R1"), log.toString());
        assertFalse(ops.isMarked("R1"));
    }

    /**
     * R3 (a warning for now): ground not known on a reserve's way to the group is said - its approach can't be checked
     * against it. Before, the unknown samples were left out of the highest ground on its way: all of them unknown, the
     * approach was never checked, silently. (Here the map knows the ground for the route planner and the return height,
     * and not when the way is looked at again - as a fill that failed, or ground the store has let go.)
     */
    @Test
    void groundNotKnownOnAReservesWayIsSaid() throws Exception {
        VirtualFleetPhone lead = phone("Lead", 200, 0, 90);
        lead.copter.pilot(200, 0, 90);
        onTheGround("R1", -150, 60);
        terrain = (lat, lon) -> StackWalker.getInstance().walk(f -> f.anyMatch(x -> x.getMethodName().equals("pathGround")))
                ? Double.NaN : ground;
        ops = ops();
        mark("R1");
        SwingUtilities.invokeAndWait(() -> ops.callReserves(1)); // no group yet: to Lead
        until(() -> count("! R1: GROUND NOT KNOWN ON ITS WAY") > 0, 15_000, "said");
        SwingUtilities.invokeAndWait(() -> ops.refreshOsd(null, MonoClock.ms() + 1000));
        assertNotNull(ops.osd().notice());
        assertTrue(ops.osd().notice().contains("GROUND NOT KNOWN"), ops.osd().notice());
        ticks(2000);
        assertEquals(1, count("! R1: GROUND NOT KNOWN ON ITS WAY"), "once: " + log);
    }

    // ------------------------------------------------------------------ F-207: DISCARD LEAD pressed in quick succession

    static final String SETTLING = "! DISCARD LEAD: wait - the new lead is still being taken over.";

    /** In the group, not on its way out of it (a follower, its place or its approach). */
    private boolean follower(String drone) {
        de.droiddrone.pc.air.GroupController.State s = ops.memberStateForTests(drone);
        return s != null && s != de.droiddrone.pc.air.GroupController.State.GONE
                && s != de.droiddrone.pc.air.GroupController.State.LEAVING;
    }

    private static void pauseUntil(long wallMs) throws InterruptedException {
        long w = wallMs - System.currentTimeMillis();
        if (w > 0) Thread.sleep(w);
    }

    /**
     * F-207's scene as the pilot's session had it (2026-11-26, 12:54): nobody of the group in a place - F0, its one
     * follower in a place, cut off; R1 and R2, called in the air, still on their approach (slow drones here) - so each
     * DISCARD LEAD takes a drone over where it is, no way out of the group. R1 is the nearest to Lead, R2 to R1. From here
     * the window's link as after a real hand-over: its FC's info and mode 0.3 s after it, ARMED 1.2 s after it.
     */
    private void nobodyInAPlace() throws Exception {
        VirtualFleetPhone lead = phone("Lead", 200, 0, 90);
        lead.copter.pilot(200, 0, 90);
        VirtualFleetPhone f0 = phone("F0", -30, -30, 60);
        for (VirtualFleetPhone r : List.of(phone("R1", 230, 0, 85), phone("R2", 250, 0, 80))) {
            r.copter.maxSpeed = 0.3; // on its approach for minutes: never in a place in this test
            r.copter.guidedSpeed = 0.3;
            r.copter.climb = 0.2;
            r.copter.descent = 0.2;
        }
        ops = ops();
        form("F0");
        airborneAnswers = true;
        SwingUtilities.invokeAndWait(() -> ops.callReserves(2));
        until(() -> ops.memberStateForTests("R1") == de.droiddrone.pc.air.GroupController.State.APPROACH
                && ops.memberStateForTests("R2") == de.droiddrone.pc.air.GroupController.State.APPROACH, 15_000, "R1 and R2 on their approach");
        airborneAnswers = false;
        f0.setLink(false); // cut off: nobody of the group in a place
        until(() -> ops.memberStateForTests("F0") == de.droiddrone.pc.air.GroupController.State.LOST, 15_000, "F0 lost");
        until(() -> ops.statusForTests("R1") != null && ops.statusForTests("R2") != null, 5000, "R1 and R2 reporting");
        ticks(1000); // their places in the group's own view, from their reports
        flownMode = de.droiddrone.pc.ArduModes.LOITER; // the mode the window's telemetry shows, once its link is up
        linkUpMs = 300;
        armedKnownMs = 1200;
    }

    /**
     * F-207 (2026-11-26, the pilot's session): DISCARD LEAD twice, 0.6 s apart, each new lead taken over where it is. Each
     * old lead joins the group as a follower - Lead of R1's, R1 of R2's - and both fly in R2's group in the end. Before,
     * the second old lead was never kept: the window's link to it, 0.6 s old, did not know it ARMED yet (the 12:54:26
     * presses: neither MobileLima nor MobileMike was ever a follower again).
     */
    @Test
    void twoDiscardsHalfASecondApartMakeBothOldLeadsFollowers() throws Exception {
        nobodyInAPlace();
        long t0 = System.currentTimeMillis();
        assertEquals("R1", discard(), log.toString());
        pauseUntil(t0 + 600);
        assertEquals("R2", discard(), "the second press taken: R1's take-over had settled\n" + log);
        until(() -> "R2".equals(ops.picture().lead()) && follower("Lead") && follower("R1"), 10_000,
                "both old leads followers in R2's group");
        ticks(2000);
        assertTrue(follower("Lead") && follower("R1"), log.toString());
        assertEquals(1, count("DISCARD LEAD: Lead joins R1's group as a follower."), log.toString());
        assertEquals(1, count("DISCARD LEAD: R1 joins R2's group as a follower."), log.toString());
        assertEquals(0, count(SETTLING), log.toString());
    }

    /**
     * F-207: a third press while the second take-over is still settling (R2's link not up yet) is refused with the wait
     * words and does nothing - the sticks stay with R2, both old leads still join it. Before, it went through to the next
     * drone (the pilot's 12:54:26.775 press, 0.6 s after the last).
     */
    @Test
    void aPressWhileTheTakeOverSettlesIsRefused() throws Exception {
        nobodyInAPlace();
        long t0 = System.currentTimeMillis();
        assertEquals("R1", discard(), log.toString());
        pauseUntil(t0 + 600);
        assertEquals("R2", discard(), log.toString());
        Thread.sleep(100);
        assertEquals("R2", discard(), "the sticks stay with R2\n" + log);
        assertEquals(1, count(SETTLING), log.toString());
        until(() -> "R2".equals(ops.picture().lead()) && follower("Lead") && follower("R1"), 10_000,
                "both old leads followers in R2's group");
        assertEquals(1, count("DISCARD LEAD: R1 joins R2's group as a follower."), log.toString());
    }

    /**
     * F-207: the pilot's own pace that worked (DISCARD 2 - 3 s apart on purpose): both presses go through, no wait, both
     * old leads join. The settle never makes the pilot wait longer than the link needs.
     */
    @Test
    void discardsTwoAndAHalfSecondsApartStillWork() throws Exception {
        nobodyInAPlace();
        long t0 = System.currentTimeMillis();
        assertEquals("R1", discard(), log.toString());
        while (System.currentTimeMillis() < t0 + 2500) {
            tick();
            Thread.sleep(100);
        }
        assertEquals("R2", discard(), log.toString());
        until(() -> "R2".equals(ops.picture().lead()) && follower("Lead") && follower("R1"), 10_000,
                "both old leads followers in R2's group");
        assertEquals(1, count("DISCARD LEAD: Lead joins R1's group as a follower."), log.toString());
        assertEquals(1, count("DISCARD LEAD: R1 joins R2's group as a follower."), log.toString());
        assertEquals(0, count(SETTLING), log.toString());
    }

    /**
     * F-207: the old lead, waiting for the new one to leave the group, is taken by the pilot meanwhile (PILOT UAV): it is
     * the pilot's, no follower - said in one line. Before, it was added to the group as a follower once the new lead was
     * out, flown here all the same.
     */
    @Test
    void aDiscardedLeadThePilotTakesMeanwhileIsNoFollower() throws Exception {
        group();
        ops = ops();
        form("F1", "F2");
        until(() -> ops.memberStateForTests("F1") == de.droiddrone.pc.air.GroupController.State.IN_CELL
                && ops.memberStateForTests("F2") == de.droiddrone.pc.air.GroupController.State.IN_CELL, 30_000, "both in their cells");
        String next = discard();
        assertNotEquals("Lead", next, log.toString());
        assertTrue(ops.handingOverForTests(), "the new lead leaves the group first");
        flown = "Lead"; // PILOT UAV on the old lead
        until(() -> count("DISCARD LEAD: Lead flown here - not in the group.") == 1, 5000, "said");
        flyOff(next, 350, -350, 90); // the new lead out of the group meanwhile
        until(() -> ops.memberStateForTests(next) == null, 90_000, "the new lead out of the group");
        ticks(3000);
        assertNull(ops.memberStateForTests("Lead"), "taken by the pilot: no follower " + log);
        assertEquals(0, count("DISCARD LEAD: Lead joins"), log.toString());
        assertEquals(1, count("DISCARD LEAD: Lead flown here - not in the group."), "said once " + log);
    }

    /**
     * F-205 (2026-11-26, the pilot's session, 12:46:59): the lead landed by the pilot and left armed - its phone's report
     * says ARMED and not LANDED (LANDED means disarmed), only its height over home says it is down - then DISCARD LEAD.
     * Only a lead in flight joins: it is left on the ground, said in one line. Before, it was made a follower once the new
     * lead was out: in the lab it took off by itself to 45 m, with none of AUTOLAUNCH's checks.
     */
    @Test
    void aLeadLandedAndStillArmedIsNoFollower() throws Exception {
        ground = 100; // its home's height known (the phone sends 0 for "not known")
        VirtualFleetPhone lead = phone("Lead", 200, 0, ground + 30);
        lead.flagsAsPhone = true;
        synchronized (lead.copter) {
            lead.copter.descent = 10;
            lead.copter.pilot(200, 0, ground + 30);
        }
        phone("F1", -30, -30, ground + 60);
        phone("F2", 30, 30, ground + 70);
        ops = ops();
        form("F1", "F2");
        until(() -> ops.memberStateForTests("F1") == de.droiddrone.pc.air.GroupController.State.IN_CELL
                && ops.memberStateForTests("F2") == de.droiddrone.pc.air.GroupController.State.IN_CELL, 30_000, "both in their cells");
        flyOff("Lead", 200, 0, ground); // the pilot lands it and leaves it armed
        until(() -> lead.copter.landed, 15_000, "Lead on the ground");
        until(() -> {
            de.droiddrone.common.FleetStatus s = ops.statusForTests("Lead");
            return s != null && s.has(de.droiddrone.common.FleetStatus.ARMED) && !s.has(de.droiddrone.common.FleetStatus.LANDED)
                    && s.altAmsl - s.homeAmsl < 1;
        }, 5000, "its report: armed, not LANDED, at its home's height");
        String next = discard();
        assertNotEquals("Lead", next, log.toString());
        assertEquals(1, count("DISCARD LEAD: Lead is on the ground - not made a follower."), log.toString());
        flyOff(next, 350, -350, ground + 90);
        until(() -> ops.memberStateForTests(next) == null, 90_000, "the new lead out of the group");
        ticks(3000);
        assertNull(ops.memberStateForTests("Lead"), "never a follower: " + log);
        assertEquals(0, count("DISCARD LEAD: Lead joins"), log.toString());
        assertTrue(lead.copter.landed, "still on the ground");
    }

    /**
     * F-207 (2026-11-26, 12:56, the pilot's session): CALL RESERVE x4 said "NO RESERVE: none marked." while MobileLima -
     * called up from the ground at 12:47, in its place, the lead, then left alone by a DISCARD - flew armed by the group.
     * Its launch's last word (IN GROUP) stayed, and a drone with a launch word was "launching" for good: never an airborne
     * reserve again. Its launch is over: it answers in the air as any armed drone nobody pilots.
     */
    @Test
    void aReserveWhoseLaunchEndedAnswersCallReserveInTheAirOnceAlone() throws Exception {
        group();
        phone("R1", -100, 100, 70); // up since its launch, alone now
        ops = ops();
        form("F1", "F2");
        de.droiddrone.common.launch.LaunchWire.Status s = new de.droiddrone.common.launch.LaunchWire.Status();
        s.callId = 7;
        s.markId = 3;
        s.state = LaunchSequence.IN_GROUP; // its phone's last word: its launch ended in a group
        s.passedFloor = s.armed = s.connected = true;
        SwingUtilities.invokeAndWait(() -> ops.launchStatusForTests("R1", s));
        airborneAnswers = true;
        SwingUtilities.invokeAndWait(() -> ops.callReserves(1));
        until(() -> ops.memberStateForTests("R1") != null, 5000, "R1 called in the air");
        assertEquals(1, count("CALL RESERVE: R1 (in the air) joins the group."), log.toString());
        assertEquals(0, count("! NO RESERVE"), log.toString());
    }
}
