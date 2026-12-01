package de.droiddrone.pc.gui;

import de.droiddrone.common.launch.LaunchSequence;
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
 * 2026-11-25 (test day, AG-FLEET): DISPATCH from the map's right-click as the pilot uses it - marked drones on the
 * ground, the route, the launch, the transit, what FLEET says when it goes wrong - with virtual fleet phones on loopback
 * (the shared launch rules, kinematic copters for ArduPilot). Names and places made up; real time.
 */
class DispatchTestDayLoopbackTest {
    static final double LAT = 60.0, LON = 10.0, GROUND = 100;
    private final Map<String, VirtualFleetPhone> phones = new LinkedHashMap<>();
    private final List<String> log = new CopyOnWriteArrayList<>();
    /** The map's ground (AMSL), everywhere. */
    private volatile double mapGround = GROUND;
    /** The drone this PC flies (the group's lead), or null. */
    private volatile String flown;
    private FleetOps ops;

    @AfterEach
    void close() {
        if (ops != null) ops.close();
        for (VirtualFleetPhone p : phones.values()) p.close();
    }

    /** On the ground at its own height above sea level (its barometer / GPS: its home). */
    private VirtualFleetPhone onTheGround(String id, double e, double n, double groundAmsl) throws Exception {
        VirtualFleetPhone p = new VirtualFleetPhone(id, LAT, LON, groundAmsl, e, n, groundAmsl, "DD");
        p.copter.climb = 8;
        p.copter.guidedSpeed = 15;
        p.landed();
        phones.put(id, p);
        return p;
    }

    /** In the air at its height above sea level, its home on the ground under it. */
    private VirtualFleetPhone inTheAir(String id, double e, double n, double altAmsl) throws Exception {
        VirtualFleetPhone p = new VirtualFleetPhone(id, LAT, LON, GROUND, e, n, altAmsl, "DD");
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
                return "DD";
            }

            public void log(String line) {
                log.add(line);
            }

            public void alert(String text) {
                log.add("! " + text);
            }

            public void flyNow(String phone) {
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
                return (lat, lon) -> mapGround;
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

    /** The map's right-click on a place 300 m north: DISPATCH the marked drones there. */
    private void dispatch() throws Exception {
        double[] t = de.droiddrone.common.group.GeoLocal.offset(LAT, LON, 0, 300);
        SwingUtilities.invokeAndWait(() -> {
            List<JMenuItem> items = ops.placeItems(t[0], t[1]);
            assertFalse(items.isEmpty(), "DISPATCH offered");
            items.get(0).doClick();
        });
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

    /**
     * A dispatched drone whose climb fails (it tips over, its phone's watchdog cuts the motors): its DISPATCH is over -
     * said once, FLEET says LAUNCH FAILED, and once marked again it can be dispatched again. Before, it stayed LAUNCHING
     * in FLEET for good, its layer counted by every later DISPATCH, and it was never offered to DISPATCH again.
     */
    @Test
    void aDispatchWhoseClimbFailsIsOver() throws Exception {
        VirtualFleetPhone d = onTheGround("D1", 0, 0, GROUND);
        ops = ops();
        mark("D1");
        dispatch();
        until(() -> d.launchState() == LaunchSequence.CLIMBING, 40_000, "D1 climbing");
        d.tiltDeg = 70;
        until(() -> d.launchState() == LaunchSequence.LAUNCH_FAILED, 10_000, "D1's watchdog");
        ticks(2000);
        assertEquals("LAUNCH FAILED", state("D1"), log.toString());
        assertEquals(1, count("! LAUNCH FAILED: D1"), log.toString());
        d.tiltDeg = 0;
        d.landed();
        mark("D1");
        SwingUtilities.invokeAndWait(() -> assertFalse(ops.placeItems(LAT, LON).isEmpty(), "offered to DISPATCH again: " + log));
    }

    /**
     * A dispatched drone flown back and landed (disarmed): its DISPATCH is over - FLEET no longer says YOUR TURN for a
     * drone on the ground, and TAKE CONTROL isn't offered for it. Before, its last word stood for good.
     */
    @Test
    void aDispatchedDroneThatLandedIsNoLongerOut() throws Exception {
        VirtualFleetPhone d = onTheGround("D1", 0, 0, GROUND);
        ops = ops();
        mark("D1");
        dispatch();
        // 2026-11-27 aDispatchedDroneThatLandedIsNoLongerOut (the whole suite, 6 test JVMs at once: "waited 60 s for: D1 at
        // its slot" after "LAUNCH FAILED: D1 - NO DATA" - the made-up phone's late loop, fixed in VirtualFleetPhone): alone
        // it is there 46 - 47 s after DISPATCH (13 s of launch checks, the climb to 60 m, 300 m of transit), so 60 s left a
        // loaded PC 13 s. The same slot and YOUR TURN waited for, longer
        until(() -> d.routeDone() && !d.flyingRoute() && "YOUR TURN".equals(firstWord(state("D1"))), 120_000, "D1 at its slot");
        Thread.sleep(300); // holding there (the route's end has had its LOITER)
        synchronized (d.copter) {
            d.copter.descent = 15;
            d.copter.landSpeed = 15;
            d.copter.apply(de.droiddrone.common.group.FleetIntent.DOWN, LAT, LON);
        }
        until(() -> d.copter.landed, 20_000, "D1 down");
        d.landed(); // disarmed
        until(() -> d.launchState() == LaunchSequence.LAUNCH_FAILED, 5000, "its launch over (LANDED)");
        ticks(2000);
        assertNull(state("D1"), log.toString());
        SwingUtilities.invokeAndWait(() -> assertTrue(ops.items("D1").stream().noneMatch(i -> i.getText().startsWith("TAKE CONTROL")),
                "no TAKE CONTROL of a drone on the ground"));
    }

    private static String firstWord(String s) {
        if (s == null) return null;
        int i = s.indexOf("  ");
        return i < 0 ? s : s.substring(0, i);
    }

    /**
     * 2026-11-24 (the pilot chose it for reserves): a drone whose height reference is off the map is not launched - its
     * route's heights are over its home, and its home is 30 m over the map's ground here (barometer / GPS), so it would
     * fly its whole route 30 m lower over the ground than planned. DISPATCH leaves it out and says why. Before, it was
     * sent.
     */
    @Test
    void aDroneWhoseHeightIsOffTheMapIsNotDispatched() throws Exception {
        VirtualFleetPhone d = onTheGround("D1", 0, 0, GROUND + 30);
        ops = ops();
        mark("D1");
        dispatch();
        until(() -> count("! DISPATCH: D1") > 0, 15_000, "said");
        ticks(4000);
        assertTrue(d.arms.isEmpty(), "never armed: " + log);
        assertEquals(1, count("! DISPATCH: D1"), log.toString());
        assertTrue(log.stream().anyMatch(l -> l.startsWith("! DISPATCH: D1") && l.contains("30 m")), log.toString());
    }

    /**
     * The dispatch's route number comes round to 0 (they count on from a random start, 16 bits): it flies its route as
     * any other. Before, 0 was its call's number too - "no call" for its launch's words, taken for a mark's answer: its
     * route never started, and it hung at its launch height.
     */
    @Test
    void aDispatchNumberedZeroFliesItsRoute() throws Exception {
        VirtualFleetPhone d = onTheGround("D1", 0, 0, GROUND);
        ops = ops();
        mark("D1"); // its rally point is up now
        java.lang.reflect.Field next = FleetOps.class.getDeclaredField("nextBlock");
        next.setAccessible(true);
        next.setInt(ops, 0x10000);
        dispatch();
        until(d::flyingRoute, 60_000, "D1 on its route");
    }

    /**
     * Its home height not reported yet (0: ArduPilot's home not read by its phone yet): the route's heights, over its
     * home, can't be worked out - it is left out and the pilot told. Before, the route was made over a home at sea level:
     * 100 m too high here, its climb to 160 m.
     */
    @Test
    void aDroneWithoutItsHomeHeightIsNotDispatched() throws Exception {
        VirtualFleetPhone d = onTheGround("D1", 0, 0, GROUND);
        synchronized (d.copter) {
            d.copter.homeAmsl = 0;
        }
        ops = ops();
        mark("D1");
        dispatch();
        until(() -> count("! DISPATCH: D1") > 0, 15_000, "said");
        ticks(4000);
        assertTrue(d.arms.isEmpty(), "never armed: " + log);
        assertTrue(log.stream().anyMatch(l -> l.startsWith("! DISPATCH: D1") && l.contains("home height")), log.toString());
    }

    /** The height a drone's DISPATCH climbs to, as the log says it. */
    private double climbsTo(String drone) {
        for (String l : log) {
            int at = l.indexOf("DISPATCH: " + drone + " launching (climbs to ");
            if (at < 0) continue;
            String rest = l.substring(at + ("DISPATCH: " + drone + " launching (climbs to ").length());
            return Double.parseDouble(rest.substring(0, rest.indexOf(' ')));
        }
        return Double.NaN;
    }

    /**
     * AC-2: every drone out on a DISPATCH has a height of its own. D1 and D2 were sent while a follower group flew (above
     * its layers), the group ended, they are still out, then D3 is sent to the same place. Before, the layers were
     * counted from each DISPATCH's own base: D3 got D2's layer number plus one over the lower base - D1's height.
     */
    @Test
    void dispatchesBeforeAndAfterAGroupNeverShareAHeight() throws Exception {
        VirtualFleetPhone lead = inTheAir("Lead", 200, 0, GROUND + 90);
        lead.copter.pilot(200, 0, GROUND + 90);
        inTheAir("F1", -30, -30, GROUND + 60);
        inTheAir("F2", 30, 30, GROUND + 70);
        onTheGround("D1", 0, -200, GROUND);
        onTheGround("D2", 25, -200, GROUND);
        onTheGround("D3", 50, -200, GROUND);
        flown = "Lead";
        ops = ops();
        click("F1", "FOLLOW GROUP: add");
        click("F2", "FOLLOW GROUP: add");
        click("F1", "FOLLOW GROUP: start");
        until(() -> ops.picture() != null, 10_000, "the group formed");
        mark("D1");
        mark("D2");
        dispatch();
        until(() -> !Double.isNaN(climbsTo("D1")) && !Double.isNaN(climbsTo("D2")), 40_000, "D1 and D2 launching");
        SwingUtilities.invokeAndWait(ops::end); // the group ends; D1 and D2 still out
        until(() -> ops.picture() == null, 10_000, "the group ended");
        mark("D3");
        dispatch();
        until(() -> !Double.isNaN(climbsTo("D3")), 40_000, "D3 launching");
        double h1 = climbsTo("D1"), h2 = climbsTo("D2"), h3 = climbsTo("D3");
        assertTrue(Math.abs(h3 - h1) >= 9.5 && Math.abs(h3 - h2) >= 9.5, "D3 at " + h3 + " m, D1 at " + h1 + ", D2 at " + h2 + " " + log);
    }
}
