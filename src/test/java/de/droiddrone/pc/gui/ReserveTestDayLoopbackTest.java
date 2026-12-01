package de.droiddrone.pc.gui;

import de.droiddrone.common.launch.LaunchSequence;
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
 * 2026-11-25 (test day, AG-FLEET): CALL RESERVE and AUTOLAUNCH end to end as the pilot uses them - the right-click's
 * SAFE TO AUTOLAUNCH, the radio's CALL RESERVE (callReserves), AUTOLAUNCH from the map - with virtual fleet phones on
 * loopback running the shared launch rules (LaunchSequence). Names and places made up; real time.
 */
class ReserveTestDayLoopbackTest {
    static final double LAT = 60.0, LON = 10.0;
    private final Map<String, VirtualFleetPhone> phones = new LinkedHashMap<>();
    private final List<String> log = new CopyOnWriteArrayList<>();
    private volatile String flown = "Lead";
    /** The ground the phones stand on (AMSL), and the map's ground (a function of the place). */
    private volatile double ground = 0;
    private volatile de.droiddrone.pc.route.TerrainSource terrain = (lat, lon) -> ground;
    /** The phones the window has filed asleep (deep sleep) - not heard awake since. */
    private final java.util.Set<String> asleep = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private FleetOps ops;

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

    private VirtualFleetPhone lead() throws Exception {
        VirtualFleetPhone lead = phone("Lead", 200, 0, ground + 90);
        lead.copter.pilot(200, 0, ground + 90);
        return lead;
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
                return p != null && p.armed();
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

            public boolean asleep(String phone) {
                return asleep.contains(phone);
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
            Thread.sleep(200);
        }
        fail("waited " + ms / 1000 + " s for: " + what + "\n" + log);
    }

    private void ticks(long ms) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            tick();
            Thread.sleep(200);
        }
    }

    private void click(String drone, String startsWith) throws Exception {
        SwingUtilities.invokeAndWait(() -> ops.allItems(drone).stream().filter(i -> i.getText().startsWith(startsWith)).findFirst()
                .orElseThrow(() -> new AssertionError("no '" + startsWith + "' for " + drone + ": "
                        + ops.allItems(drone).stream().map(JMenuItem::getText).toList())).doClick());
    }

    private void mark(String drone) throws Exception {
        click(drone, FleetOps.MARK_ITEM);
        until(() -> ops.isMarked(drone), 2000, drone + " marked");
        Thread.sleep(1500); // its report, with where it stands
        tick();
    }

    private void form(String... followers) throws Exception {
        for (String f : followers) click(f, "FOLLOW GROUP: add");
        click(followers[0], "FOLLOW GROUP: start");
        until(() -> ops.picture() != null, 10_000, "the group formed");
    }

    private long count(String startsWith) {
        return log.stream().filter(l -> l.startsWith(startsWith)).count();
    }

    private boolean said(String part) {
        return log.stream().anyMatch(l -> l.contains(part));
    }

    /**
     * AL-3 / AL-6: CALL RESERVE sends a reserve that can launch. R1 is the nearest, but its last report says its battery
     * is under the launch minimum its phone holds (PreArmCheck: 40 %): R2 is called at once. Before, R1 was called (the
     * battery was never looked at), its phone refused it (NOT LAUNCHED - LOW BATTERY) and only then R2 was called - for a
     * reserve asleep, a whole check-in later.
     */
    @Test
    void aReserveTooLowToLaunchIsNotCalledTheNextOneIs() throws Exception {
        lead();
        VirtualFleetPhone low = onTheGround("R1", 150, 0);
        low.copter.battery = 25;
        VirtualFleetPhone r2 = onTheGround("R2", -300, 0);
        ops = ops();
        mark("R1");
        mark("R2");
        SwingUtilities.invokeAndWait(() -> ops.callReserves(1)); // the radio's CALL RESERVE, no group yet: to Lead
        assertTrue(said("CALLED R2"), log.toString());
        assertFalse(said("CALLED R1"), "R1 can't launch: " + log);
        until(() -> r2.launchState() == LaunchSequence.CLIMBING, 30_000, "R2 climbing");
        assertEquals(LaunchSequence.IDLE, low.launchState(), "R1 never got a launch order");
    }

    /**
     * FA17 / AL-3 with no group yet (CALL RESERVE to the drone flown here): R1's phone refuses its launch - it lies on its
     * side (TIPPED) - and the next reserve, R2, is called in its place. Before, the next reserve was looked for round
     * the group's centre, and with no group that was 0 N 0 E: NO RESERVE, and nobody came.
     */
    @Test
    void aReserveNotLaunchedWithNoGroupYetCallsTheNext() throws Exception {
        lead();
        VirtualFleetPhone tipped = onTheGround("R1", 150, 0);
        tipped.tiltDeg = 80;
        VirtualFleetPhone r2 = onTheGround("R2", -300, 0);
        ops = ops();
        mark("R1");
        mark("R2");
        SwingUtilities.invokeAndWait(() -> ops.callReserves(1));
        assertTrue(said("CALLED R1"), log.toString());
        until(() -> tipped.launchState() == LaunchSequence.NOT_LAUNCHED, 30_000, "R1 refused by its phone");
        until(() -> said("CALLED R2"), 5000, "the next reserve called");
        assertFalse(said("NO RESERVE"), log.toString());
        until(() -> r2.launchState() == LaunchSequence.CLIMBING, 30_000, "R2 climbing");
        assertEquals(List.of(), tipped.arms, "R1 never armed");
    }

    /**
     * AL-4 / FA3: a marked reserve moved since it was marked (picked up and set down 30 m away) is SAFE TO AUTOLAUNCH no
     * more: the mark goes, and CALL RESERVE sends the other one.
     */
    @Test
    void aMarkedReserveThatMovedIsDroppedAndTheOtherIsCalled() throws Exception {
        lead();
        VirtualFleetPhone moved = onTheGround("R1", 150, 0);
        onTheGround("R2", -300, 0);
        ops = ops();
        mark("R1");
        mark("R2");
        synchronized (moved.copter) {
            moved.copter.n += 30;
        }
        until(() -> !ops.isMarked("R1"), 5000, "R1's mark off");
        assertTrue(said("SAFE TO AUTOLAUNCH cleared: R1 - moved 30 m"), log.toString());
        SwingUtilities.invokeAndWait(() -> ops.callReserves(1));
        assertTrue(said("CALLED R2"), log.toString());
        assertFalse(said("CALLED R1"), log.toString());
    }

    /**
     * AL-4: a drone carried to its launch spot while nobody heard it, then marked: its mark stands where it is now.
     * Before, the mark took the place of its last report - minutes old, where it landed - and its first fresh report
     * dropped the mark at once ("moved 60 m"): SAFE TO AUTOLAUNCH gone, with only a log line to say so.
     */
    @Test
    void aDroneCarriedWhileUnheardThenMarkedStaysMarked() throws Exception {
        VirtualFleetPhone r = onTheGround("R1", -150, 60);
        ops = ops();
        mark("R1"); // heard where it stands
        click("R1", FleetOps.UNMARK_ITEM);
        assertFalse(ops.isMarked("R1"));
        r.setLink(false); // its reports stop
        synchronized (r.copter) {
            r.copter.e += 60; // carried to a better spot
        }
        Thread.sleep(6000); // its last report is old now (carried off: much longer in the field)
        click("R1", FleetOps.MARK_ITEM); // marked while not heard: the mark goes again until its phone hears it
        assertTrue(ops.isMarked("R1"));
        r.setLink(true);
        ticks(6000);
        assertTrue(ops.isMarked("R1"), "still SAFE TO AUTOLAUNCH: " + log);
        assertFalse(said("moved"), log.toString());
    }

    /**
     * FA17 / AL-17: a reserve whose climb fails (it tips over, the phone's watchdog cuts the motors) is said once - one
     * alert, with the next reserve called. Before, the same failure came twice at once (the queue's event and the alert
     * after it), each with the alert sound.
     */
    @Test
    void aFailedClimbIsSaidOnceAndTheNextReserveIsCalled() throws Exception {
        lead();
        phone("F1", -30, -30, 60);
        VirtualFleetPhone r1 = onTheGround("R1", -150, 60);
        VirtualFleetPhone r2 = onTheGround("R2", -150, 120);
        ops = ops();
        form("F1");
        mark("R1");
        mark("R2");
        SwingUtilities.invokeAndWait(ops::callReserve);
        until(() -> r1.launchState() == LaunchSequence.CLIMBING, 30_000, "R1 climbing");
        r1.tiltDeg = 70; // a branch: it tips over in its climb
        until(() -> r1.launchState() == LaunchSequence.LAUNCH_FAILED, 10_000, "R1's watchdog");
        until(() -> said("CALLED R2"), 5000, "the next reserve called");
        ticks(2000);
        assertEquals(1, count("! LAUNCH FAILED"), "once: " + log);
        assertFalse(r1.armed(), "motors off");
    }

    /**
     * AL-5: the last call cancelled before its order reached the phone (here held for the mark's answer, as it is for a
     * reserve asleep until it wakes). Its phone never had the call, and no answer to the cancel ever comes. Afterwards
     * it is a reserve as before: AUTOLAUNCH takes it up. Before, the cancel stayed queued for its phone - sent again
     * every 2 s for good - and the drone counted as launching: AUTOLAUNCH did nothing, without a word.
     */
    @Test
    void aCallCancelledBeforeItsOrderWentLeavesNothingQueued() throws Exception {
        lead();
        VirtualFleetPhone r = onTheGround("R1", -150, 60);
        ops = ops();
        mark("R1");
        SwingUtilities.invokeAndWait(() -> ops.callReserves(1));
        SwingUtilities.invokeAndWait(ops::cancelLastCall);
        assertTrue(said("CANCELLED R1"), log.toString());
        ticks(8000);
        assertEquals(LaunchSequence.IDLE, r.launchState(), "its phone never had the call");
        assertTrue(ops.isMarked("R1"), "still a reserve");
        SwingUtilities.invokeAndWait(() -> ops.autolaunch("R1"));
        until(() -> r.launchState() == LaunchSequence.CLIMBING || r.launchState() == LaunchSequence.ON_THE_WAY, 30_000,
                "R1 up by AUTOLAUNCH");
    }

    /**
     * AUTOLAUNCH whose climb fails (it tips over: motors off): one alert, the OSD says the failure - and no NO RESERVE,
     * nobody else is called (the pilot picked this drone). Before, two alerts at once and NO RESERVE on the OSD.
     */
    @Test
    void anAutolaunchWhoseClimbFailsIsSaidOnce() throws Exception {
        VirtualFleetPhone r = onTheGround("R1", -150, 60);
        onTheGround("R2", -150, 120);
        ops = ops();
        mark("R2"); // a reserve that must not be called for it
        SwingUtilities.invokeAndWait(() -> ops.autolaunch("R1"));
        until(() -> r.launchState() == LaunchSequence.CLIMBING, 30_000, "R1 climbing");
        r.tiltDeg = 70;
        until(() -> r.launchState() == LaunchSequence.LAUNCH_FAILED, 10_000, "R1's watchdog");
        ticks(2000);
        assertEquals(1, count("! LAUNCH FAILED"), log.toString());
        assertFalse(said("CALLED R2"), log.toString());
        SwingUtilities.invokeAndWait(() -> ops.refreshOsd(null, MonoClock.ms()));
        assertNotNull(ops.osd().notice());
        assertTrue(ops.osd().notice().startsWith("LAUNCH FAILED"), ops.osd().notice());
        assertTrue(ops.osd().reserves() == null || !ops.osd().reserves().contains("NO RESERVE"), ops.osd().reserves());
    }

    /**
     * AUTOLAUNCH of a drone that isn't level: its phone refuses (NOT LAUNCHED - TIPPED), said once on the OSD's notice.
     * The reserves' line has nothing to say - the pilot called no reserve. Before, it said NO RESERVE for 5 s.
     */
    @Test
    void anAutolaunchNotLevelIsRefusedAndNoReserveIsNotSaid() throws Exception {
        VirtualFleetPhone r = onTheGround("R1", -150, 60);
        r.tiltDeg = 60;
        ops = ops();
        SwingUtilities.invokeAndWait(() -> ops.autolaunch("R1"));
        until(() -> r.launchState() == LaunchSequence.NOT_LAUNCHED, 30_000, "refused by its phone");
        until(() -> count("! NOT LAUNCHED: R1") > 0, 5000, "the alert");
        SwingUtilities.invokeAndWait(() -> ops.refreshOsd(null, MonoClock.ms()));
        assertNotNull(ops.osd().notice());
        assertTrue(ops.osd().notice().contains("TIPPED"), ops.osd().notice());
        assertNull(ops.osd().reserves(), "no reserve was called: " + ops.osd().reserves());
        ticks(2000);
        assertEquals(1, count("! NOT LAUNCHED: R1"), log.toString());
        assertTrue(r.arms.isEmpty(), "never armed");
        assertFalse(ops.isMarked("R1"));
    }

    /**
     * Q-5 (2026-11-25, the pilot): a reserve whose way to the group crosses ground the map doesn't know (a height tile
     * missing) launches, its approach a fixed 30 m over the highest ground known on its way - here 60 m over its home
     * becomes 70 (the floor 40 + 30). Before, it was only said (GROUND NOT KNOWN ON ITS WAY) and flew at 60.
     */
    @Test
    void aReservesWayOverGroundNotKnownGoesThirtyMetresHigher() throws Exception {
        ground = 100;
        lead();
        VirtualFleetPhone r = onTheGround("R1", -150, 60);
        // the map knows the ground for the route planner and the return height, not when the way is looked at again
        terrain = (lat, lon) -> StackWalker.getInstance().walk(f -> f.anyMatch(x -> x.getMethodName().equals("pathGround")))
                ? Double.NaN : ground;
        ops = ops();
        mark("R1");
        SwingUtilities.invokeAndWait(() -> ops.callReserves(1)); // no group yet: to Lead
        until(() -> said("R1: approach raised from 60 to 70 m"), 15_000, "its approach raised");
        assertEquals(1, count("! R1: GROUND NOT KNOWN ON ITS WAY - 30 M HIGHER"), log.toString());
        until(() -> r.launchState() == LaunchSequence.CLIMBING, 40_000, "R1 climbing");
        assertEquals(70, r.orderedApproachM(), 1e-6, "its order: up to 70 m over its home");
    }

    /**
     * F-187 (2026-11-26, the lab): the ground under the group can't be looked up - no height tiles there, no height
     * service. Its base stays on the highest height known, and the pilot is told once, in the log and on the OSD, for as
     * long as it lasts; known again, it is cleared (one line), and a new episode is said again. Before, nobody was told.
     */
    @Test
    void groundUnderTheGroupNotKnownIsSaidOnceAndCleared() throws Exception {
        ground = 100;
        lead();
        phone("F1", -30, -30, ground + 60);
        ops = ops();
        form("F1");
        String warning = "! GROUND UNDER THE GROUP NOT KNOWN - FLOOR FROM 100 M";
        terrain = (lat, lon) -> Double.NaN; // the map knows nothing there
        until(() -> said("GROUND UNDER THE GROUP NOT KNOWN"), 15_000, "the ground not known said");
        assertEquals(1, count(warning), log.toString());
        SwingUtilities.invokeAndWait(() -> ops.refreshOsd(null, MonoClock.ms()));
        assertEquals(warning.substring(2), ops.osd().notice(), "on the OSD");
        ticks(2 * FleetOps.GROUND_EVERY_MS + 1000); // looked up twice more, still not known
        assertEquals(1, count(warning), "said once: " + log);
        terrain = (lat, lon) -> ground; // known again
        until(() -> said("GROUND UNDER THE GROUP KNOWN AGAIN"), 15_000, "cleared");
        SwingUtilities.invokeAndWait(() -> ops.refreshOsd(null, MonoClock.ms()));
        assertNull(ops.osd().notice(), "off the OSD");
        terrain = (lat, lon) -> Double.NaN; // and gone again: a new episode
        until(() -> count(warning) == 2, 15_000, "said again");
    }

    /**
     * I-013 (2026-11-25, the pilot): CALL RESERVE - the chosen reserve's phone doesn't answer (its 4G hears nothing from
     * the PC): 20 s after its order the OSD says "R1 NO ANSWER - CALLING R2" and R2 is called. Before, the call waited
     * for good and nobody came.
     */
    @Test
    void aReserveWhosePhoneDoesNotAnswerIsGivenUpForTheNext() throws Exception {
        lead();
        VirtualFleetPhone mute = onTheGround("R1", 150, 0);
        VirtualFleetPhone r2 = onTheGround("R2", -300, 0);
        ops = ops();
        mark("R1");
        mark("R2");
        mute.deaf = true;
        SwingUtilities.invokeAndWait(() -> ops.callReserves(1));
        assertTrue(said("CALLED R1"), log.toString());
        until(() -> said("R1 NO ANSWER - CALLING R2"), 40_000, "R1 given up");
        SwingUtilities.invokeAndWait(() -> ops.refreshOsd(null, MonoClock.ms()));
        assertEquals("R1 NO ANSWER - CALLING R2", ops.osd().notice());
        until(() -> r2.launchState() == LaunchSequence.CLIMBING, 30_000, "R2 climbing");
        assertTrue(mute.arms.isEmpty(), "R1 never armed");
        assertEquals(1, count("! R1 NO ANSWER"), "said once: " + log);
        FleetOps.GroupView[] v = new FleetOps.GroupView[1];
        SwingUtilities.invokeAndWait(() -> v[0] = ops.groupView());
        assertTrue(v[0].rows().stream().noneMatch(r -> r.name().equals("R1")), "R1 no reserve on its way in GROUP FLIGHT: " + v[0].rows());
        // its cancel goes again a while (it may hear it yet), not for good
        until(() -> {
            try {
                boolean[] p = new boolean[1];
                SwingUtilities.invokeAndWait(() -> p[0] = ops.pendingForTests("R1"));
                return !p[0];
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }, 40_000, "R1's cancel given up");
    }

    /**
     * Q-32 (2026-11-25, the pilot: "Unmark it."): a reserve given up for no answer is SAFE TO AUTOLAUNCH no more - its
     * card at once, one short line in the log, and its phone too: deaf then, it gets the clear again once its reports say
     * it still holds the mark. Before, it stayed marked here (never called again under that mark) and on its phone.
     */
    @Test
    void aReserveGivenUpForNoAnswerIsUnmarkedOnItsCardAndItsPhone() throws Exception {
        lead();
        VirtualFleetPhone mute = onTheGround("R1", 150, 0);
        onTheGround("R2", -300, 0);
        ops = ops();
        mark("R1");
        mark("R2");
        mute.deaf = true;
        SwingUtilities.invokeAndWait(() -> ops.callReserves(1));
        assertTrue(said("CALLED R1"), log.toString());
        until(() -> said("R1 NO ANSWER - CALLING R2"), 40_000, "R1 given up");
        assertFalse(ops.isMarked("R1"), "R1's card: no longer SAFE TO AUTOLAUNCH: " + log);
        assertEquals(1, count("SAFE TO AUTOLAUNCH cleared: R1 - no answer."), log.toString());
        assertNotEquals(0, ops.statusForTests("R1").markId, "its phone, deaf, still holds its mark");
        ticks(4000);
        assertFalse(ops.isMarked("R1"), "not taken back from its reports");
        mute.deaf = false; // it hears the PC again
        until(() -> ops.statusForTests("R1").markId == 0, 15_000, "R1's phone let go of its mark");
        assertFalse(ops.isMarked("R1"));
        assertEquals(1, count("SAFE TO AUTOLAUNCH cleared: R1"), "said once: " + log);
    }

    /**
     * Q-35 (2026-11-25, the pilot): a reserve given up for no answer - its 4G down, nothing heard either way - holds its
     * approach layer: the next one called climbs to another. Its link back and heard disarmed on the ground, the layer
     * is free again, said in one line. Before, R2 was sent up to R1's own layer at once - the layer an armed R1, its link
     * down, could have been climbing into.
     */
    @Test
    void aReserveGivenUpForNoAnswerKeepsItsLayerUntilHeardOnTheGround() throws Exception {
        lead();
        VirtualFleetPhone gone = onTheGround("R1", 150, 0);
        VirtualFleetPhone r2 = onTheGround("R2", -300, 0);
        ops = ops();
        mark("R1");
        mark("R2");
        gone.setLink(false);
        SwingUtilities.invokeAndWait(() -> ops.callReserves(1)); // no group yet: to Lead, R1 to 60 m (the floor 40 + 20)
        assertTrue(said("CALLED R1"), log.toString());
        until(() -> said("R1 NO ANSWER - CALLING R2"), 40_000, "R1 given up");
        until(() -> r2.launchState() == LaunchSequence.CLIMBING, 30_000, "R2 climbing");
        assertEquals(70, r2.orderedApproachM(), 1e-6, "R2 a layer over the one R1 holds");
        ticks(3000);
        assertFalse(said("R1 COLUMN AND LAYER FREE"), "R1 not heard since: held - " + log);
        gone.setLink(true);
        until(() -> said("R1 COLUMN AND LAYER FREE - ON THE GROUND"), 20_000, "R1 heard on the ground: its layer free");
        ticks(2000);
        assertEquals(1, count("R1 COLUMN AND LAYER FREE"), "said once: " + log);
    }

    /**
     * Q-33 (2026-11-25, the pilot: "Say it only once the group has closed on the lead"), the lab's case: CALL RESERVE with
     * no group yet, the reserve 350 m from the drone flown here. Past the floor it forms the group round itself, in its
     * cell at once; the group then closes on the lead. RESERVE ARRIVED is said once, and only when it has - the lead
     * within the leash of the group's edge. Before: a second after the group formed, ~290 m from its edge.
     */
    @Test
    void aReserveIsSaidArrivedOnlyOnceItsGroupHasClosedOnTheLead() throws Exception {
        VirtualFleetPhone lead = lead(); // at 200 m east, 90 m up, holding there
        onTheGround("R1", -150, 0);
        ops = ops();
        mark("R1");
        SwingUtilities.invokeAndWait(() -> ops.callReserves(1));
        assertTrue(said("CALLED R1"), log.toString());
        until(() -> ops.picture() != null, 60_000, "R1's group formed round it");
        double formedAt = edgeToLead(lead);
        assertTrue(formedAt > 200, "the group formed far from the lead: " + Math.round(formedAt) + " m from its edge");
        // Q-64 (2026-11-25, the pilot: "catching"): in its cell meanwhile, the OSD says so - before, "R1 0:00"
        until(() -> FleetOps.inFormation(ops.memberStateForTests("R1")), 10_000, "R1 in its cell");
        until(() -> "+1 RESERVE:  R1 CATCHING UP".equals(osdReserves()), 5000, "the OSD's reserve line: R1 CATCHING UP");
        double[] saidAt = {Double.NaN};
        until(() -> {
            if (said("RESERVE ARRIVED R1")) {
                saidAt[0] = edgeToLead(lead);
                return true;
            }
            return false;
        }, 90_000, "RESERVE ARRIVED R1");
        de.droiddrone.pc.air.AirParams p = de.droiddrone.pc.air.AirParams.defaults();
        assertTrue(saidAt[0] <= p.leashM(), "said with the group closed on the lead: " + Math.round(saidAt[0])
                + " m from its edge (formed " + Math.round(formedAt) + " m off)\n" + log);
        ticks(3000);
        assertEquals(1, count("RESERVE ARRIVED R1"), "said once: " + log);
        assertNull(osdReserves(), "its call over: no reserve line");
    }

    /**
     * Q-65 (2026-11-25, the pilot: "log"): the group ends before it has closed on its lead - the reserve in its cell is
     * never said ARRIVED; one log line says so, "R1 IN GROUP - NOT ARRIVED", and its call is over. Before: nothing said.
     */
    @Test
    void aReserveInItsCellWhenTheGroupEndsBeforeItClosedIsSaidNotArrived() throws Exception {
        lead();
        onTheGround("R1", -150, 0);
        ops = ops();
        mark("R1");
        SwingUtilities.invokeAndWait(() -> ops.callReserves(1));
        until(() -> FleetOps.inFormation(ops.memberStateForTests("R1")), 60_000, "R1 in its cell");
        tick(); // its cell noted (IN GROUP)
        assertFalse(said("RESERVE ARRIVED R1"), "the group formed far from the lead: not closed yet - " + log);
        SwingUtilities.invokeAndWait(ops::endGroup);
        until(() -> said("R1 IN GROUP - NOT ARRIVED"), 5000, "said");
        ticks(2000);
        assertEquals(1, count("R1 IN GROUP - NOT ARRIVED"), "said once: " + log);
        assertFalse(said("RESERVE ARRIVED R1"), log.toString());
        assertNull(osdReserves(), "its call over");
    }

    /** The OSD's reserve line now, after the window's refresh (null: none). */
    private String osdReserves() {
        try {
            SwingUtilities.invokeAndWait(() -> ops.refreshOsd(null, MonoClock.ms()));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        return ops.osd().reserves();
    }

    /** The lead's distance from the group's edge now, as the OSD has it (2026-11-25 WEDGE: from the wedge's hull). */
    private double edgeToLead(VirtualFleetPhone lead) {
        double[] at = lead.latLon();
        return ops.picture().outsideM(at[0], at[1]);
    }

    /**
     * Q-7 (2026-11-25, the pilot): a reserve's barometer is calibrated at its launch - on the ground, disarmed, before
     * the height-off check (8 m) and the arming. Its barometer drifted 12 m over hours at rest: calibrated, it launches.
     * Before, the check refused it (NOT LAUNCHED - its height 12 m over the map's ground).
     */
    @Test
    void aReserveWhoseBarometerDriftedIsCalibratedAndLaunches() throws Exception {
        ground = 100;
        lead();
        VirtualFleetPhone r = onTheGround("R1", -150, 60);
        r.baroDriftM = 12;
        ops = ops();
        mark("R1");
        SwingUtilities.invokeAndWait(() -> ops.callReserves(1));
        until(() -> r.launchState() == LaunchSequence.CLIMBING || said("NOT LAUNCHED"), 40_000, "R1 climbing");
        assertFalse(said("NOT LAUNCHED"), log.toString());
        assertTrue(r.baroCals.get() >= 1, "calibrated before it armed"); // sent twice: a datagram may be lost
        assertTrue(said("R1: barometer calibrated on the ground for its launch."), log.toString());
    }

    /**
     * 2026-11-25 (test day, AG-TIDY): a reserve whose phone app is older than Q-7 (its reports carry no role, I-015) drops
     * BARO_CAL - its barometer is not calibrated, and the log says so. Before: "barometer calibrated on the ground" all the
     * same. It still launches: the height check runs as ever.
     */
    @Test
    void anOlderPhoneIsNotSaidToHaveCalibratedItsBarometer() throws Exception {
        ground = 100;
        lead();
        VirtualFleetPhone r = onTheGround("R1", -150, 60);
        r.olderPhone = true;
        ops = ops();
        mark("R1");
        SwingUtilities.invokeAndWait(() -> ops.callReserves(1));
        until(() -> r.launchState() == LaunchSequence.CLIMBING || said("NOT LAUNCHED"), 40_000, "R1 climbing");
        assertFalse(said("NOT LAUNCHED"), log.toString());
        assertEquals(0, r.baroCals.get(), "an older app has no BARO_CAL");
        assertFalse(said("barometer calibrated"), log.toString());
        assertEquals(1, count("R1: barometer not calibrated (older phone app)."), log.toString());
    }

    /**
     * 2026-12-01 (F-211, "NOT LAUNCHED: its height is 8 m under the map's ground" in the lab): the check compares like
     * with like - the reserve's height above the sea where it stands now (its FC's estimate while it is on the ground,
     * after Q-7's calibration) with the map's ground at that same spot. Its home - where it last armed, here 20 m lower
     * (it landed on higher ground) - is not what is compared. So the lab's refusals came from its drones' heights, not
     * from this check: each SITL drone's ground is the lab's own model of the place, which isn't the map's.
     */
    @Test
    void theHeightCheckComparesWhereItStandsNotItsHome() throws Exception {
        ground = 100;
        lead();
        VirtualFleetPhone r = onTheGround("R1", -150, 60);
        r.copter.homeAmsl = ground - 20; // where it last armed: 20 m lower than where it stands now
        ops = ops();
        mark("R1");
        SwingUtilities.invokeAndWait(() -> ops.callReserves(1));
        until(() -> r.launchState() == LaunchSequence.CLIMBING || said("NOT LAUNCHED"), 40_000, "R1 climbing");
        assertFalse(said("NOT LAUNCHED"), "its height where it stands is the map's ground there: " + log);
    }

    /** Q-7: the check stays - a height really off the map (its GPS, not its barometer) is still not launched. */
    @Test
    void aHeightOffTheMapAfterTheCalibrationIsStillNotLaunched() throws Exception {
        ground = 100;
        lead();
        VirtualFleetPhone r = onTheGround("R1", -150, 60);
        terrain = (lat, lon) -> ground + 20; // the map 20 m over where it stands
        ops = ops();
        mark("R1");
        SwingUtilities.invokeAndWait(() -> ops.callReserves(1));
        until(() -> count("! NOT LAUNCHED: R1") > 0, 30_000, "not launched");
        assertTrue(r.baroCals.get() >= 1, "calibrated first");
        assertTrue(r.arms.isEmpty());
    }

    /**
     * The lab, 2026-11-25 (call-reserve scene): a reserve on the ground near the drone flown here, its phone saying an
     * old launch's word (ON THE WAY, past the floor - a launch of an earlier run that never ended) - it never joins and
     * never ARRIVES: joining and arriving need it flying (armed, not landed). Before: "group lost - joins Lead", then
     * RESERVE ARRIVED for a drone asleep on the ground.
     */
    @Test
    void anOldLaunchWordOfAReserveOnTheGroundNeitherJoinsNorArrives() throws Exception {
        lead();
        VirtualFleetPhone b = onTheGround("B1", 160, 10); // near the lead
        ops = ops();
        mark("B1");
        de.droiddrone.common.launch.LaunchWire.Status old = new de.droiddrone.common.launch.LaunchWire.Status();
        old.callId = 4242;
        old.markId = 7;
        old.state = LaunchSequence.ON_THE_WAY;
        old.passedFloor = old.armed = old.connected = true;
        old.heightM = 60;
        byte[] st = de.droiddrone.common.launch.LaunchWire.encode(old);
        byte[] packet = new byte[1 + st.length];
        packet[0] = de.droiddrone.common.FleetCmd.LAUNCH_STATUS;
        System.arraycopy(st, 0, packet, 1, st.length);
        b.sendToCommander(packet);
        ticks(4000);
        assertFalse(said("group lost") || said("joins"), log.toString());
        assertFalse(said("ARRIVED"), log.toString());
        assertNull(ops.picture(), "no group round the drone flown here");
        assertTrue(b.arms.isEmpty());
    }

    /**
     * The lab, 2026-11-25: a reserve its phone doesn't launch (here TIPPED; in the lab ArduPilot refused, FC UNHEALTHY)
     * is said once, at once - "NOT LAUNCHED: R1 - TIPPED. The next reserve is called." - and its launch view's end says
     * nothing more. Before: a plain log line at once, and 10 s later "! LAUNCH FAILED: R1: NOT LAUNCHED - TIPPED".
     */
    @Test
    void aReserveNotLaunchedIsSaidOnceAtOnce() throws Exception {
        lead();
        VirtualFleetPhone tipped = onTheGround("R1", 150, 0);
        tipped.tiltDeg = 80;
        onTheGround("R2", -300, 0);
        ops = ops();
        mark("R1");
        mark("R2");
        SwingUtilities.invokeAndWait(() -> ops.callReserves(1));
        until(() -> tipped.launchState() == LaunchSequence.NOT_LAUNCHED, 30_000, "R1 refused by its phone");
        long end = System.currentTimeMillis() + 12_000; // past the launch view's 10 s
        while (System.currentTimeMillis() < end) {
            tick();
            SwingUtilities.invokeAndWait(() -> ops.refreshOsd(null, MonoClock.ms()));
            Thread.sleep(300);
        }
        assertEquals(1, count("! NOT LAUNCHED: R1 - TIPPED. The next reserve is called."), log.toString());
        assertEquals(0, count("! LAUNCH FAILED"), log.toString());
        assertEquals(0, log.stream().filter(l -> l.startsWith("NOT LAUNCHED R1")).count(), "no second word for it: " + log);
    }

    /**
     * Q-7, the lab again (2026-11-25 13:20): a reserve called a moment after it took DEEP SLEEP - its phone still reports
     * a few seconds, but asleep it has let go of its FC. Its barometer is calibrated only once it is awake (the window
     * no longer has it filed asleep), before the height check and the arming, and "calibrated" is said only then.
     * Before: BARO_CAL sent at the call, into its sleep, and "barometer calibrated" said at once.
     */
    @Test
    void aSleepingReserveIsCalibratedOnlyOnceAwakeAndSaidThen() throws Exception {
        ground = 100;
        lead();
        VirtualFleetPhone r = onTheGround("R1", -150, 60);
        r.baroDriftM = 12;
        ops = ops();
        mark("R1");
        asleep.add("R1"); // took DEEP SLEEP (its reports go on a moment)
        SwingUtilities.invokeAndWait(() -> ops.callReserves(1));
        ticks(5000);
        assertEquals(0, r.baroCals.get(), "nothing sent into its sleep");
        assertFalse(said("barometer calibrated"), log.toString());
        assertEquals(LaunchSequence.IDLE, r.launchState(), "no order before its calibration and its check");
        asleep.remove("R1"); // woken at its check-in, heard awake
        until(() -> r.launchState() == LaunchSequence.CLIMBING || said("NOT LAUNCHED"), 40_000, "R1 climbing");
        assertFalse(said("NOT LAUNCHED"), "calibrated before the 8 m check: " + log);
        assertTrue(r.baroCals.get() >= 1);
        assertEquals(1, count("R1: barometer calibrated on the ground for its launch."), log.toString());
        int calibrated = log.indexOf("R1: barometer calibrated on the ground for its launch.");
        int planned = -1;
        for (int i = 0; i < log.size() && planned < 0; i++) if (log.get(i).startsWith("Return heights: R1")) planned = i;
        assertTrue(calibrated >= 0 && planned > calibrated, "calibrated before its launch was planned and checked: " + log);
    }

    /**
     * The pilot's P1 (2026-11-25 14:15, OVERWATCH): a reserve resting in OVERWATCH, always listening (its check-in wait
     * reads 0), called - its wake queued - and no check-in for 25 s. It waits, and is not given up (before: "R1 NO
     * ANSWER - NO RESERVE" 20 s after the call, and cancelled). Woken at its check-in, it is calibrated and launches.
     */
    @Test
    void anOverwatchingReserveWhoseCheckInComesLateIsNotGivenUp() throws Exception {
        lead();
        VirtualFleetPhone r = onTheGround("R1", -150, 60);
        ops = ops();
        mark("R1");
        asleep.add("R1"); // OVERWATCH, always listening
        SwingUtilities.invokeAndWait(() -> ops.callReserves(1));
        assertTrue(said("CALLED R1"), log.toString());
        ticks(25_000); // no check-in yet
        assertFalse(said("NO ANSWER"), log.toString());
        assertTrue(said("CALLED R1") && !said("CANCELLED"), log.toString());
        asleep.remove("R1"); // its check-in: woken, heard awake
        until(() -> r.launchState() == LaunchSequence.CLIMBING, 40_000, "R1 climbing");
        assertFalse(said("NO ANSWER"), log.toString());
    }

    /**
     * 2026-11-25 (test day, AG-REVIEW): AUTOLAUNCH with a formation up launches the pilot's pick into it (CALL RESERVE's
     * way, for that drone alone). I-013 never gives up a drone the pilot picked - but took the picks from AUTOLAUNCH's
     * hold list (launchOnly), which this AUTOLAUNCH isn't on: its phone silent 20 s, it was cancelled and another
     * reserve the pilot never picked was launched in its place.
     */
    @Test
    void anAutolaunchIntoTheFormationIsNotSwappedForAnotherReserve() throws Exception {
        lead();
        phone("F1", -30, -30, 60);
        VirtualFleetPhone mute = onTheGround("R1", -150, 60);
        VirtualFleetPhone r2 = onTheGround("R2", -150, 120);
        ops = ops();
        form("F1");
        mark("R1");
        mark("R2");
        mute.deaf = true;
        SwingUtilities.invokeAndWait(() -> ops.autolaunch("R1"));
        assertTrue(said("AUTOLAUNCH: R1 - up and into the formation."), log.toString());
        assertTrue(said("CALLED R1"), log.toString());
        ticks(de.droiddrone.pc.launch.ReserveQueue.NO_ANSWER_MS + 5000);
        assertFalse(said("R1 NO ANSWER"), "the pilot's pick is not given up: " + log);
        assertFalse(said("CALLED R2"), "no reserve the pilot didn't pick: " + log);
        assertTrue(r2.arms.isEmpty(), "R2 never armed");
    }
}
