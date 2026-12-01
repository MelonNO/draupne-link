package de.droiddrone.pc.gui;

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
 * 2026-11-26 (F-219, the pilot's sessions: every reserve called said "rally point not confirmed - it goes; its RTL lands
 * it at its home" - MobileLima 12:15:57, MobileNovember 12:16:01, MobileMike 12:16:40 and 16:34:29): the PC's 10 s wait
 * for a reserve's rally point counted from its call, while its phone slept (overwatch: the FC's port let go - nothing can
 * be uploaded). The phones checked in 13 - 55 s after the call and read the point back within 3 s. The wait counts from
 * its waking now. A virtual phone on loopback, asleep here and hearing nothing until it wakes; real time, about 40 s.
 */
class ReserveRallyWakeLoopbackTest {
    static final double LAT = 60.0, LON = 10.0, GROUND = 0;
    private final Map<String, VirtualFleetPhone> phones = new LinkedHashMap<>();
    private final List<String> log = new CopyOnWriteArrayList<>();
    private volatile String flown = "Lead";
    /** The phones the window has filed asleep (deep sleep, overwatch) - not heard awake since. */
    private final java.util.Set<String> asleep = java.util.concurrent.ConcurrentHashMap.newKeySet();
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
                return (lat, lon) -> GROUND;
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

    private boolean said(String part) {
        return log.stream().anyMatch(l -> l.contains(part));
    }

    @Test
    void aReserveCalledAsleepWaitsForItsRallyPointFromItsWakingAndLaunchesWithIt() throws Exception {
        VirtualFleetPhone lead = phone("Lead", 200, 0, 90);
        lead.copter.pilot(200, 0, 90);
        VirtualFleetPhone r1 = phone("R1", -50, 0, GROUND);
        r1.landed();
        ops = ops();
        SwingUtilities.invokeAndWait(() -> ops.allItems("R1").stream().filter(i -> i.getText().startsWith(FleetOps.MARK_ITEM))
                .findFirst().orElseThrow(() -> new AssertionError("no mark: " + ops.allItems("R1").stream().map(JMenuItem::getText).toList()))
                .doClick());
        until(() -> ops.isMarked("R1") && ops.rallyOnDrone("R1"), 10_000, "R1 marked, its rally point read back");
        double[] before = ops.rallyOf("R1");
        // it goes to sleep (overwatch: its FC's port let go, it hears nothing) and is carried 7 m - under the mark's 10 m,
        // over the rally point's 5 m: its last reports give it a new rally point, which it can't take asleep
        asleep.add("R1");
        r1.deaf = true;
        synchronized (r1.copter) {
            r1.copter.e += 7;
        }
        until(() -> !ops.rallyOnDrone("R1") && ops.rallyOf("R1") != null && ops.rallyOf("R1")[1] != before[1], 15_000,
                "a new rally point for R1, not read back");
        assertTrue(ops.isMarked("R1"), "still marked: " + log);
        SwingUtilities.invokeAndWait(() -> ops.callReserves(1));
        assertTrue(said("CALLED R1"), log.toString());
        // asleep for longer than the wait (its check-in comes later): before, "rally point not confirmed" at 10 s
        ticks(FleetOps.RALLY_WAIT_MS + 3000);
        assertFalse(said("rally point not confirmed"), "asleep: its rally point's wait has not begun - " + log);
        assertTrue(r1.arms.isEmpty(), "not off the ground asleep");
        // it checks in and wakes: the point goes up at once, read back, and it launches with it
        asleep.remove("R1");
        r1.deaf = false;
        until(() -> ops.rallyOnDrone("R1"), 10_000, "R1's new rally point read back once awake");
        until(() -> !r1.arms.isEmpty(), 60_000, "R1 launched");
        assertFalse(said("rally point not confirmed"), log.toString());
        double[] now = ops.rallyOf("R1");
        assertNotNull(r1.rally(), "its rally point on its FC");
        assertEquals(now[1], r1.rally().get(0).y / 1e7, 1e-6, "the new point on its FC when it left: " + log);
    }
}
