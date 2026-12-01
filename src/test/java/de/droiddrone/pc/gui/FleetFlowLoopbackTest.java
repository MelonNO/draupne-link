package de.droiddrone.pc.gui;

import de.droiddrone.common.FleetStatus;
import de.droiddrone.common.launch.LaunchSequence;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.air.GroupLink;
import de.droiddrone.pc.air.virt.VirtualFleetPhone;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.swing.JMenuItem;
import javax.swing.SwingUtilities;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The fleet's flows through the window's own controls (FleetOps' right-click items pressed on Swing's thread, its
 * once-a-second tick) against virtual fleet phones on loopback: a drone used twice (dispatched or called again after it
 * landed), a reserve call cancelled, a group lost while a reserve climbs, TRAFFIC of drones gone quiet, a flying
 * follower not taken as a reserve. Kinematic copters stand in for ArduPilot; names and places made up; real time.
 */
class FleetFlowLoopbackTest {
    static final double LAT = 60.0, LON = 10.0, GROUND = 0;
    private final Map<String, VirtualFleetPhone> phones = new LinkedHashMap<>();
    private final List<String> log = new CopyOnWriteArrayList<>();
    private final Set<String> noAddress = ConcurrentHashMap.newKeySet();
    private volatile String flown = "Lead";
    /** The ground the PC's terrain look-ups see (AMSL). */
    private volatile double terrainNow = GROUND;
    private FleetOps ops;

    @AfterEach
    void close() {
        if (ops != null) ops.close();
        for (VirtualFleetPhone p : phones.values()) p.close();
    }

    private VirtualFleetPhone phone(String id, double e, double n, double alt) throws Exception {
        VirtualFleetPhone p = new VirtualFleetPhone(id, LAT, LON, GROUND, e, n, alt, "DD");
        p.copter.climb = 8;
        p.copter.guidedSpeed = 15;
        phones.put(id, p);
        return p;
    }

    private VirtualFleetPhone onTheGround(String id, double e, double n) throws Exception {
        VirtualFleetPhone p = phone(id, e, n, GROUND);
        p.landed();
        return p;
    }

    private FleetOps ops() {
        return new FleetOps(new FleetOps.Host() {
            public String flownPhone() {
                return flown;
            }

            public InetSocketAddress addressOf(String phone) {
                VirtualFleetPhone p = phones.get(phone);
                return p == null || noAddress.contains(phone) ? null : p.address();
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

            public long checkInWaitMs(String phone) {
                return 0;
            }

            public boolean confirm(String question) {
                return true;
            }

            public boolean confirmTitled(String title, String text) {
                return true;
            }

            public de.droiddrone.pc.route.TerrainSource terrain() {
                return (lat, lon) -> terrainNow;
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

    private List<JMenuItem> items(String drone) throws Exception {
        List<JMenuItem>[] out = new List[1];
        SwingUtilities.invokeAndWait(() -> out[0] = ops.items(drone));
        return out[0];
    }

    private void click(String drone, String startsWith) throws Exception {
        SwingUtilities.invokeAndWait(() -> ops.allItems(drone).stream().filter(i -> i.getText().startsWith(startsWith)).findFirst()
                .orElseThrow(() -> new AssertionError("no '" + startsWith + "' for " + drone + ": "
                        + ops.allItems(drone).stream().map(JMenuItem::getText).toList())).doClick());
    }

    private String state(String drone) throws Exception {
        String[] s = new String[1];
        SwingUtilities.invokeAndWait(() -> s[0] = ops.stateOf(drone));
        return s[0];
    }

    /** Down where it is (LAND, quickly), then disarmed: as a drone that came down and was switched off. */
    private void land(VirtualFleetPhone p) throws Exception {
        synchronized (p.copter) {
            p.copter.descent = 15;
            p.copter.landSpeed = 15;
            p.copter.apply(de.droiddrone.common.group.FleetIntent.DOWN, LAT, LON);
        }
        long end = System.currentTimeMillis() + 20_000;
        while (!p.copter.landed && System.currentTimeMillis() < end) Thread.sleep(100);
        assertTrue(p.copter.landed, p.copter.id + " down");
        p.landed();
    }

    /** The lead flown by the pilot (holding east of the group) and two followers, formed with the menu. */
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

    /**
     * A reserve that once settled in a group, landed later and was marked and called again: it joins the new group.
     * Before, it stayed "settled" for good on this PC and never joined any group again - it climbed and hung in its
     * approach layer.
     */
    @Test
    void aReserveCalledASecondTimeJoinsAgain() throws Exception {
        group();
        VirtualFleetPhone r = onTheGround("R1", -150, 60);
        ops = ops();
        form("F1", "F2");
        mark("R1");
        SwingUtilities.invokeAndWait(ops::callReserve);
        until(() -> {
            try {
                String s = state("R1");
                return s != null && s.startsWith("IN GROUP");
            } catch (Exception e) {
                return false;
            }
        }, 150_000, "R1 in its place");
        // 2026-11-26 (F-222): ARRIVED - and the OSD's reserve list going - now waits until it has stood 2 s in its place
        // (PlaceDwell.STEADY_MS); FLEET's IN GROUP comes as it reaches it. So the list goes within a few seconds, not at once
        until(() -> {
            try {
                tick();
                SwingUtilities.invokeAndWait(() -> ops.refreshOsd(null, MonoClock.ms() + 10_000));
                return ops.osd().reserves() == null;
            } catch (Exception e) {
                return false;
            }
        }, 15_000, "its call is over: no reserve list on the OSD");
        assertNull(ops.osd().reserves(), "its call is over: no reserve list on the OSD: " + ops.osd().reserves());
        SwingUtilities.invokeAndWait(ops::end);
        Thread.sleep(500);
        land(r); // it came down again, somewhere
        Thread.sleep(1500);
        form("F1", "F2");
        mark("R1");
        SwingUtilities.invokeAndWait(ops::callReserve);
        until(() -> r.isFollower() && ops.memberStateForTests("R1") != null, 60_000, "R1 joins the new group");
        assertEquals(2, r.arms.size(), "armed twice, each on a call: " + r.arms);
    }

    /**
     * A drone dispatched, back on the ground and marked again is offered to DISPATCH (and CALL RESERVE) again. Before,
     * it stayed "dispatched": DISPATCH left it out and so did CALL RESERVE ("none marked").
     */
    @Test
    void aDroneDispatchedOnceCanBeDispatchedAgain() throws Exception {
        VirtualFleetPhone d = onTheGround("D1", 0, 0);
        d.copter.guidedSpeed = 20;
        d.copter.maxSpeed = 20;
        flown = null;
        ops = ops();
        mark("D1");
        double[] target = de.droiddrone.common.group.GeoLocal.offset(LAT, LON, 0, 200);
        SwingUtilities.invokeAndWait(() -> ops.dispatch(target[0], target[1]));
        until(d::routeDone, 90_000, "D1 at its slot");
        until(() -> { try { return String.valueOf(state("D1")).startsWith("YOUR TURN"); } catch (Exception e) { return false; } }, 5000, "FLEET says YOUR TURN at the slot (ArduPilot holds there in AUTO)");
        land(d);
        Thread.sleep(1500); // its next report says so
        mark("D1");
        List<JMenuItem>[] place = new List[1];
        SwingUtilities.invokeAndWait(() -> place[0] = ops.placeItems(target[0], target[1]));
        assertEquals(1, place[0].size(), "DISPATCH offered again: " + log);
        assertTrue(place[0].get(0).getText().startsWith("DISPATCH 1 marked drone"), place[0].get(0).getText());
        assertEquals("RESERVE", state("D1"), "a reserve again, not an old dispatch's word");
    }

    /**
     * AC-2: a second DISPATCH while the first one's drone is still out gets layers above it; one while a follower group
     * flies goes above the group's layers. Before, every DISPATCH started at the same 60 m layer.
     */
    @Test
    void dispatchesTakeLayersNobodyElseHas() throws Exception {
        onTheGround("D1", 0, 0);
        onTheGround("D2", 25, 0);
        flown = null;
        ops = ops();
        mark("D1");
        double[] target = de.droiddrone.common.group.GeoLocal.offset(LAT, LON, 0, 300);
        SwingUtilities.invokeAndWait(() -> ops.dispatch(target[0], target[1]));
        until(() -> log.stream().anyMatch(l -> l.contains("D1 launching")), 30_000, "D1 launching");
        mark("D2");
        double[] other = de.droiddrone.common.group.GeoLocal.offset(LAT, LON, 100, 300);
        SwingUtilities.invokeAndWait(() -> ops.dispatch(other[0], other[1]));
        until(() -> log.stream().anyMatch(l -> l.contains("D2 launching")), 30_000, "D2 launching");
        assertTrue(log.stream().anyMatch(l -> l.contains("D1 launching (climbs to 60 m)")), log.toString());
        assertTrue(log.stream().anyMatch(l -> l.contains("D2 launching (climbs to 70 m)")), "D2 above D1: " + log);

        // a group flying: a new DISPATCH goes above its layers and its reserves' approach layers
        group();
        flown = "Lead";
        onTheGround("D3", 50, -100);
        form("F1", "F2");
        mark("D3");
        List<JMenuItem>[] place = new List[1];
        SwingUtilities.invokeAndWait(() -> place[0] = ops.placeItems(target[0], target[1]));
        // 2026-11-25 WEDGE (Q-51, Q-54): two followers - the point at 50 m (a step over the 40 m floor), rank 1 at 60,
        // the over-layer at 70, a reserve's approach layer at 80: the DISPATCH a step over that (the cube's was 80)
        assertTrue(place[0].get(0).getText().contains("(90 m above ground)"), place[0].get(0).getText());
    }

    /**
     * AC-4: a dispatched drone leaves its column only at its own layer. Before, its route started at the follower floor
     * (40 m) and it climbed the rest on the way - through the layers of the drones sent before it (10 SITL drones: one
     * passed 2 m beside another holding at its slot, 3 m under it).
     */
    @Test
    void aDispatchedDroneLeavesItsColumnOnlyAtItsOwnLayer() throws Exception {
        VirtualFleetPhone d1 = onTheGround("D1", 0, 0), d2 = onTheGround("D2", 25, 0);
        flown = null;
        ops = ops();
        mark("D1");
        mark("D2");
        double[] target = de.droiddrone.common.group.GeoLocal.offset(LAT, LON, 0, 300);
        SwingUtilities.invokeAndWait(() -> ops.dispatch(target[0], target[1]));
        double[] at = {Double.NaN, Double.NaN};
        long end = System.currentTimeMillis() + 90_000;
        for (int i = 0; System.currentTimeMillis() < end && (Double.isNaN(at[0]) || Double.isNaN(at[1])); i++) {
            if (i % 12 == 0) tick();
            if (Double.isNaN(at[0]) && log.stream().anyMatch(l -> l.contains("D1 TRANSIT"))) at[0] = d1.copter.u;
            if (Double.isNaN(at[1]) && log.stream().anyMatch(l -> l.contains("D2 TRANSIT"))) at[1] = d2.copter.u;
            Thread.sleep(20);
        }
        assertTrue(at[0] >= 58, "D1's route starts at its 60 m layer, not the 40 m floor: " + at[0] + " " + log);
        assertTrue(at[1] >= 68, "D2's at its 70 m: " + at[1] + " " + log);
    }

    /**
     * A dispatched drone its phone does not launch (here LOW BATTERY): the pilot is told and FLEET stops saying
     * LAUNCHING. Before, only a failed launch was said - such a drone stayed LAUNCHING for good, nobody told (the SITL
     * lab found it with two real phone apps).
     */
    @Test
    void aDispatchedDroneItsPhoneDoesNotLaunchIsSaidAndNotLeftLaunching() throws Exception {
        VirtualFleetPhone d = onTheGround("D1", 0, 0);
        d.copter.battery = 20; // under the launch's 40 %
        flown = null;
        ops = ops();
        mark("D1");
        double[] target = de.droiddrone.common.group.GeoLocal.offset(LAT, LON, 0, 300);
        SwingUtilities.invokeAndWait(() -> ops.dispatch(target[0], target[1]));
        until(() -> log.stream().anyMatch(l -> l.contains("D1 NOT LAUNCHED - LOW BATTERY")), 60_000, "the pilot told: NOT LAUNCHED, LOW BATTERY");
        assertEquals(List.of(), d.arms, "never armed");
        String s = state("D1");
        assertNotEquals("LAUNCHING", s, "FLEET no longer says LAUNCHING");
        List<JMenuItem>[] place = new List[1];
        SwingUtilities.invokeAndWait(() -> place[0] = ops.placeItems(target[0], target[1]));
        assertTrue(place[0].isEmpty() || !place[0].get(0).getText().startsWith("DISPATCH 1"), "not offered for DISPATCH until marked again: " + place[0]);
    }

    /** AL-5: the last call is cancelled from the lead's menu before its drone arms; the drone stays marked and callable. */
    @Test
    void theLastReserveCallIsCancelledBeforeItArms() throws Exception {
        group();
        VirtualFleetPhone r = onTheGround("R1", -150, 60);
        ops = ops();
        form("F1", "F2");
        mark("R1");
        assertTrue(items("Lead").stream().noneMatch(i -> i.getText().startsWith("CALL RESERVE: cancel")), "nothing to cancel yet");
        r.setLink(false); // the call doesn't reach it yet
        SwingUtilities.invokeAndWait(ops::callReserve);
        tick();
        click("Lead", "CALL RESERVE: cancel the last");
        assertTrue(log.stream().anyMatch(l -> l.contains("CANCELLED R1")), log.toString());
        r.setLink(true);
        for (int i = 0; i < 12; i++) {
            tick();
            Thread.sleep(250);
        }
        assertEquals(List.of(), r.arms, "never armed");
        assertTrue(ops.isMarked("R1"), "still marked");
        SwingUtilities.invokeAndWait(ops::callReserve);
        assertTrue(log.stream().noneMatch(l -> l.contains("NO RESERVE")), "callable again: " + log);
        until(() -> r.launchState() == LaunchSequence.CLIMBING || !r.arms.isEmpty(), 20_000, "R1 launched on the new call");
    }

    /**
     * AL-10: the group lost while a reserve climbs and the lead now not reachable for a moment: it joins as soon as it
     * is. Before, the failed start was never answered and the reserve stayed "forming" for good - it never joined.
     */
    @Test
    void aReserveWhoseNewLeadIsUnreachableForAMomentJoinsLater() throws Exception {
        group();
        VirtualFleetPhone r = onTheGround("R1", -150, 60);
        ops = ops();
        form("F1", "F2");
        mark("R1");
        SwingUtilities.invokeAndWait(ops::callReserve);
        until(() -> r.launchState() == LaunchSequence.CLIMBING, 30_000, "R1 climbing");
        SwingUtilities.invokeAndWait(ops::end);
        noAddress.add("F1");
        flown = "F1";
        for (int i = 0; i < 40; i++) { // past the floor, it tries to form round F1 - not reachable
            tick();
            Thread.sleep(250);
        }
        noAddress.remove("F1");
        until(() -> r.isFollower() && ops.picture() != null && "F1".equals(ops.picture().lead()), 30_000, "R1 follows F1");
    }

    /**
     * FA20 / AC-5: two presses, two reserves climbing at once - each in an approach layer of its own. Before, both were
     * given the group's next approach layer: the second press was refused (NO LAYER FREE) while the first was on its way.
     */
    @Test
    void twoPressesCallTwoReservesEachInItsOwnLayer() throws Exception {
        group();
        VirtualFleetPhone r1 = onTheGround("R1", -150, 60);
        VirtualFleetPhone r2 = onTheGround("R2", -150, -60);
        ops = ops();
        form("F1", "F2");
        mark("R1");
        mark("R2");
        SwingUtilities.invokeAndWait(ops::callReserve);
        SwingUtilities.invokeAndWait(ops::callReserve);
        assertTrue(log.stream().anyMatch(l -> l.contains("CALLED R1")) && log.stream().anyMatch(l -> l.contains("CALLED R2")),
                "both called: " + log);
        // 2026-11-26 (red twoPressesCallTwoReservesEachInItsOwnLayer): the top of each climb is its highest point, looked
        // at until each is ON THE WAY (or past it: the group's first order moves a reserve on at once) and climbing no
        // more (under 0.3 m/s). Before, its height at the first look after ON THE WAY: still climbing at 6.5 m/s there
        // (1 m under its layer), looked at every 250 ms - 1.2 m off from run to run, 87.1 / 95.9 for the layers 90 / 100.
        // The highest point also shows the layer the group gave it (its first order moves it on from the climb's own)
        double[] top = {0, 0};
        boolean[] past = {false, false};
        VirtualFleetPhone[] rs = {r1, r2};
        until(() -> {
            for (int i = 0; i < 2; i++) {
                top[i] = Math.max(top[i], rs[i].copter.u);
                int s = rs[i].launchState();
                if (s >= LaunchSequence.ON_THE_WAY && s <= LaunchSequence.IN_GROUP && rs[i].copter.vu < 0.3) past[i] = true;
            }
            return past[0] && past[1];
        }, 90_000, "both past the tops of their climbs");
        assertTrue(Math.abs(top[0] - top[1]) >= 9, "each its own approach layer: " + top[0] + " / " + top[1]);
        until(() -> r1.isFollower() && r2.isFollower(), 90_000, "both join");
    }

    /**
     * AC-13: no reserve is called into an approach layer over the ceiling - NO LAYER FREE. Before, CALL RESERVE never
     * looked at the ceiling.
     */
    @Test
    void noReserveAboveTheCeiling() throws Exception {
        group();
        VirtualFleetPhone r = onTheGround("R1", -150, 60);
        ops = ops();
        SwingUtilities.invokeAndWait(() -> ops.setDesignForTests(de.droiddrone.pc.air.GroupDesign.with(
                de.droiddrone.pc.air.AirParams.defaults(), 20, 10, 20, 120, 100, 60, 95)));
        // 2026-11-25 WEDGE (Q-51, Q-54): the point at 70 m (a step over the 60 m floor), rank 1 at 80, the over-layer at
        // 90 - the group fits under the 95 m ceiling; a reserve's approach layer a step over that, at 100 m, doesn't
        form("F1", "F2");
        mark("R1");
        SwingUtilities.invokeAndWait(ops::callReserve);
        assertTrue(log.stream().anyMatch(l -> l.contains("NO LAYER FREE")), log.toString());
        for (int i = 0; i < 8; i++) {
            tick();
            Thread.sleep(250);
        }
        assertEquals(List.of(), r.arms, "never armed");
    }

    /**
     * Q-71 (2026-11-26, the pilot: hold, "make sure to have the log note if this happens"): a reserve in the air the group
     * can't take in - no layer under the ceiling (AC-13) - holds where it is. The log and the OSD say so once; the log
     * says so again when it joins, once a layer is free. Here an AUTOLAUNCH holder (at the floor over itself, no layer of
     * the group's) with a group formed after it, and the floor stepped down: a layer under the ceiling again.
     */
    @Test
    void aReserveWithNoLayerUnderTheCeilingHoldsAndJoinsWhenOneFrees() throws Exception {
        // the lead at 80 m, at the over-layer (Q-92, 2026-11-26: the group keeps its over-layer a step under its lead - at
        // 90 m it would hold the over-layer at 80 m whatever the floor, and no floor stepped down would free a layer under
        // the 85 m ceiling; before, the lead at 90 m)
        VirtualFleetPhone lead = phone("Lead", 200, 0, 80);
        lead.copter.pilot(200, 0, 80);
        phone("F1", -30, -30, 60);
        VirtualFleetPhone r = onTheGround("R1", -150, 60);
        ops = ops();
        // one follower: the point at 70 m (a step over the 60 m floor), the over-layer at 80; a reserve's approach layer
        // a step over that, at 90 m, is over the 85 m ceiling
        SwingUtilities.invokeAndWait(() -> ops.setDesignForTests(de.droiddrone.pc.air.GroupDesign.with(
                de.droiddrone.pc.air.AirParams.defaults(), 20, 10, 20, 120, 100, 60, 85)));
        SwingUtilities.invokeAndWait(() -> ops.autolaunch("R1"));
        until(() -> {
            try {
                return "HOLDING".equals(state("R1"));
            } catch (Exception e) {
                return false;
            }
        }, 60_000, "R1 up and holding");
        form("F1");
        String holds = "! R1 holds: no layer under the ceiling - joins when one frees.";
        until(() -> log.contains(holds), 20_000, "R1 refused, holding");
        SwingUtilities.invokeAndWait(() -> ops.refreshOsd(null, MonoClock.ms()));
        assertEquals(holds.substring(2).toUpperCase(java.util.Locale.ROOT), ops.osd().notice(), "on the OSD too");
        for (int i = 0; i < 16; i++) { // its launch's words, once a second
            tick();
            Thread.sleep(250);
        }
        assertEquals(1, log.stream().filter(holds::equals).count(), "said once: " + log);
        assertNull(ops.memberStateForTests("R1"), "not in the group");
        assertTrue(r.copter.u < 85, "held under the ceiling: " + r.copter.u);
        click("F1", "Floor -5 m");
        click("F1", "Floor -5 m"); // 50 m: the approach layer at 80 m, under the ceiling
        String joins = "R1 joins: a layer under the ceiling is free.";
        until(() -> ops.memberStateForTests("R1") != null, 20_000, "R1 joins");
        assertEquals(1, log.stream().filter(joins::equals).count(), "the join said: " + log);
        assertTrue(log.indexOf(joins) > log.indexOf(holds), log.toString());
        assertEquals(1, log.stream().filter(holds::equals).count(), "the hold said once: " + log);
    }

    /**
     * FL-14 through the menu: floor - stops at 10 m (the followers' orders carry it within 2 s); floor + past the
     * ceiling says so at once (AC-13), not only when a reserve is refused later.
     */
    @Test
    void theFloorStepsDownTo10AndWarnsOverTheCeiling() throws Exception {
        group();
        ops = ops();
        form("F1", "F2");
        for (int i = 0; i < 8; i++) click("F1", "Floor -5 m");
        assertEquals(10, ops.floorM(), 1e-9);
        until(() -> ops.picture() != null && Math.abs(ops.picture().floorM() - 10) < 1e-6, 2000, "the group's floor 10 m");
        for (int i = 0; i < 30 && log.stream().noneMatch(l -> l.contains("over the ceiling")); i++) click("F1", "Floor +5 m");
        // 2026-11-25 WEDGE (Q-51, Q-54, Q-60): two followers - the point a step (10 m) over the floor, rank 1 a step
        // higher, the over-layer a step over that: the group's top 30 m over the floor, over the default 160 m ceiling
        // first at a floor of 135 m (top 165 m)
        String said = "! Floor 135 m: group top 165 m, over the ceiling (160 m)";
        assertTrue(log.stream().anyMatch(l -> l.startsWith(said)), said + "\n" + log);
        assertTrue(log.stream().noneMatch(l -> l.startsWith("! Floor 130 m: group top")), "at 130 m its top is the ceiling: " + log);
    }

    /**
     * AC-3 through the window: the ground under the group rises (here: the terrain the PC looks up, all of it 20 m
     * higher) - looked up off Swing's thread every few seconds, the group's base follows, every follower climbs by it.
     */
    @Test
    void theGroupClimbsWithTheGroundUnderIt() throws Exception {
        group();
        ops = ops();
        // the lead down a step over the over-layer, at 80 m (Q-92, 2026-11-26: higher, the group would follow the lead's
        // height, not the ground's - group() has it at 90 m, 10 m over that)
        VirtualFleetPhone lead = phones.get("Lead");
        lead.copter.pilot(200, 0, GROUND + 80);
        until(() -> Math.abs(lead.copter.u - (GROUND + 80)) < 1, 30_000, "the lead at 80 m");
        form("F1", "F2");
        // 2026-11-25 WEDGE (Q-51, Q-54): the point a step over the 40 m floor at 50 m, place 2 (rank 1) a step higher at
        // 60 m - which of the two is the point goes by their batteries (Q-49)
        until(() -> {
            double a = phones.get("F1").copter.u - GROUND, b = phones.get("F2").copter.u - GROUND;
            return Math.abs(Math.min(a, b) - 50) < 1 && Math.abs(Math.max(a, b) - 60) < 1;
        }, 60_000, "the point at 50 m, place 2 at 60 m");
        double f1 = phones.get("F1").copter.u, f2 = phones.get("F2").copter.u;
        terrainNow = GROUND + 20;
        until(() -> phones.get("F1").copter.u > f1 + 18 && phones.get("F2").copter.u > f2 + 18, 60_000, "both 20 m higher");
    }

    /** FA1: a follower in the air (its report says armed and flying) is not marked SAFE TO AUTOLAUNCH. */
    @Test
    void aFlyingFollowerIsNotMarked() throws Exception {
        group();
        ops = ops();
        form("F1", "F2");
        click("F1", "SAFE TO AUTOLAUNCH, ADD TO RESERVE");
        assertFalse(ops.isMarked("F1"), "not marked: " + log);
        assertTrue(log.stream().anyMatch(l -> l.contains("Not known landed")), log.toString());
        // F-208 (2026-11-26): every refusal names its drone
        assertTrue(log.stream().anyMatch(l -> l.contains("SAFE TO AUTOLAUNCH: F1 - Not known landed")), log.toString());
        assertTrue(items("Lead").stream().anyMatch(i -> i.getText().equals("CALL RESERVE (none marked)")),
                "and no reserve: " + items("Lead").stream().map(JMenuItem::getText).toList());
    }

    /**
     * AC-8: TRAFFIC on the OSD only for drones heard lately (or a cut-off follower where its plan has it). Before, a
     * drone gone quiet stayed TRAFFIC where it was last heard, for good.
     */
    @Test
    void trafficForgetsADroneGoneQuiet() throws Exception {
        try (DatagramSocket a = new DatagramSocket(0, InetAddress.getLoopbackAddress());
             DatagramSocket b = new DatagramSocket(0, InetAddress.getLoopbackAddress());
             GroupLink l = new GroupLink("DD", new GroupLink.Listener() {
                 public void event(String text) {
                 }

                 public void newLead(String drone) {
                 }
             })) {
            l.phone("Me", new InetSocketAddress(InetAddress.getLoopbackAddress(), a.getLocalPort()));
            l.phone("Other", new InetSocketAddress(InetAddress.getLoopbackAddress(), b.getLocalPort()));
            l.track(List.of("Me", "Other"));
            InetSocketAddress pc = learn(a);
            learn(b);
            double[] there = de.droiddrone.common.group.GeoLocal.offset(LAT, LON, 12, 0);
            report(a, pc, LAT, LON, 100);
            report(b, pc, there[0], there[1], 103);
            long until = System.currentTimeMillis() + 3000;
            while ((l.status("Me") == null || l.status("Other") == null) && System.currentTimeMillis() < until) Thread.sleep(20);
            long now = MonoClock.ms();
            String t = FleetOps.traffic(l, List.of("Other"), "Me", l.status("Me"), now);
            assertNotNull(t, "a drone 12 m off is TRAFFIC");
            assertTrue(t.startsWith("TRAFFIC 12 M E"), t);
            long quietUntil = System.currentTimeMillis() + GroupLink.TRAFFIC_STALE_MS + 1500;
            while (System.currentTimeMillis() < quietUntil) { // only this one goes on reporting
                report(a, pc, LAT, LON, 100);
                Thread.sleep(500);
            }
            assertNull(FleetOps.traffic(l, List.of("Other"), "Me", l.status("Me"), MonoClock.ms()), "not heard for long: no TRAFFIC");
        }
    }

    private static InetSocketAddress learn(DatagramSocket s) throws Exception {
        byte[] buf = new byte[512];
        DatagramPacket p = new DatagramPacket(buf, buf.length);
        s.setSoTimeout(3000);
        s.receive(p);
        return new InetSocketAddress(p.getAddress(), p.getPort());
    }

    private static void report(DatagramSocket s, InetSocketAddress to, double lat, double lon, double alt) throws Exception {
        FleetStatus st = new FleetStatus();
        st.lat = lat;
        st.lon = lon;
        st.altAmsl = alt;
        st.battery = 80;
        st.flags = FleetStatus.ARMED | FleetStatus.GNSS;
        byte[] d = st.encode();
        s.send(new DatagramPacket(d, d.length, to.getAddress(), to.getPort()));
    }
}
