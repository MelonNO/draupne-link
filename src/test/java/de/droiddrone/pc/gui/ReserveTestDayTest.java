package de.droiddrone.pc.gui;

import de.droiddrone.common.launch.LaunchSequence;
import de.droiddrone.common.launch.LaunchWire;
import de.droiddrone.pc.MonoClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25 (test day, AG-FLEET): CALL RESERVE as the radio's switch presses it (callReserves n) with 0 to 3 marked
 * reserves on the ground - who is called (check-in wait, distance, battery), who is woken, what the pilot is told. No
 * phones: the reserves marked as the PC keeps them; the orders go nowhere. Names and places made up.
 */
class ReserveTestDayTest {
    static final double LAT = 61.19, LON = 11.37;
    private final List<String> log = new CopyOnWriteArrayList<>();
    private final Map<String, Long> waits = new HashMap<>();
    private final Set<String> lowBattery = new HashSet<>();
    private final List<String> woken = new ArrayList<>();
    private FleetOps ops;

    @AfterEach
    void close() {
        if (ops != null) ops.close();
    }

    private FleetOps ops() {
        ops = new FleetOps(new FleetOps.Host() {
            public String flownPhone() {
                return "Lead";
            }

            public java.net.InetSocketAddress addressOf(String phone) {
                return null;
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

            public double[] flownPosition() {
                return new double[]{LAT, LON};
            }

            public long checkInWaitMs(String phone) {
                return waits.getOrDefault(phone, 0L);
            }

            public void wake(String phone) {
                woken.add(phone);
            }

            public boolean lowBattery(String phone) {
                return lowBattery.contains(phone);
            }
        });
        return ops;
    }

    /** A reserve marked on the ground this many metres north of the drone flown here. */
    private void reserve(String name, int markId, double northM) {
        double[] p = de.droiddrone.common.group.GeoLocal.offset(LAT, LON, 0, northM);
        ops.markForTests(name, markId, p[0], p[1]);
    }

    private List<String> called() {
        return log.stream().filter(l -> l.startsWith("CALLED ")).map(l -> l.substring("CALLED ".length())).toList();
    }

    @Test
    void noneMarkedIsNoReserveOnTheOsd() {
        ops();
        ops.callReserves(1);
        assertEquals(List.of(), called());
        assertTrue(log.contains("! NO RESERVE: none marked."), log.toString());
        // the lab, 2026-11-25: nothing comes - not said that it does
        assertTrue(log.stream().noneMatch(l -> l.contains("no group yet")), log.toString());
        ops.refreshOsd(null, MonoClock.ms());
        assertEquals("NO RESERVE: NONE MARKED.", ops.osd().notice());
    }

    @Test
    void oneReservePressedOnceIsCalledAndWoken() {
        ops();
        reserve("R1", 1, 500);
        ops.callReserves(1);
        assertEquals(List.of("R1"), called());
        assertTrue(log.stream().anyMatch(l -> l.startsWith("CALL RESERVE: no group yet - it comes to Lead")), log.toString());
        assertEquals(List.of("R1"), woken, "woken at its next check-in (AL-7)");
        ops.refreshOsd(null, MonoClock.ms());
        assertTrue(ops.osd().reserves().startsWith("+1 RESERVE:  R1 "), ops.osd().reserves());
    }

    /** Pressed three times with two reserves: both are called, the pilot is told only two were there. */
    @Test
    void threePressesWithTwoReservesCallBothAndSaySo() {
        ops();
        reserve("R1", 1, 500);
        reserve("R2", 2, 900);
        ops.callReserves(3);
        assertEquals(List.of("R1", "R2"), called());
        assertTrue(log.contains("! " + FleetOps.onlySome(2)), log.toString());
        assertFalse(log.stream().anyMatch(l -> l.contains("NO RESERVE")), log.toString());
    }

    /** Three presses, three reserves: the three, soonest first, each its own approach layer (AC-5). */
    @Test
    void threePressesWithThreeReservesCallAllThreeSoonestFirst() {
        ops();
        reserve("Far", 1, 3000);
        reserve("Near", 2, 300);
        reserve("Mid", 3, 1200);
        ops.callReserves(3);
        assertEquals(List.of("Near", "Mid", "Far"), called());
        assertFalse(log.stream().anyMatch(l -> l.startsWith("! ")), log.toString());
        ops.refreshOsd(null, MonoClock.ms());
        assertTrue(ops.osd().reserves().startsWith("+3 RESERVES:  Near "), ops.osd().reserves());
    }

    /** Pressed again while the first is on its way: the next one; with nobody left, NO RESERVE - the first still comes. */
    @Test
    void pressedAgainWhileOneIsOnItsWay() {
        ops();
        reserve("R1", 1, 500);
        reserve("R2", 2, 900);
        ops.callReserves(1);
        ops.callReserves(1);
        assertEquals(List.of("R1", "R2"), called());
        ops.callReserves(1);
        assertEquals(List.of("R1", "R2"), called(), "each drone answers one call");
        assertTrue(log.stream().anyMatch(l -> l.startsWith("! NO RESERVE")), log.toString());
        ops.refreshOsd(null, MonoClock.ms());
        assertTrue(ops.osd().reserves().startsWith("+2 RESERVES:"), "both still coming: " + ops.osd().reserves());
    }

    /** AL-6: the nearest asleep for minutes loses to a farther one that listens now; only the one called is woken. */
    @Test
    void aFartherReserveListeningNowBeatsTheNearestAsleep() {
        ops();
        reserve("Sleeper", 1, 200);
        reserve("Awake", 2, 1500);
        waits.put("Sleeper", 5 * 60_000L);
        ops.callReserves(1);
        assertEquals(List.of("Awake"), called());
        assertEquals(List.of("Awake"), woken);
        ops.callReserves(1);
        assertEquals(List.of("Awake", "Sleeper"), called(), "the next press: the sleeper, woken now");
        assertEquals(List.of("Awake", "Sleeper"), woken);
    }

    /** A sleeper whose check-in time isn't known (overdue) is promised to nobody (ReserveChoice). */
    @Test
    void aReserveWithItsCheckInNotKnownIsNotCalled() {
        ops();
        reserve("Overdue", 1, 200);
        waits.put("Overdue", -1L);
        ops.callReserves(1);
        assertEquals(List.of(), called());
        assertTrue(log.stream().anyMatch(l -> l.startsWith("! NO RESERVE")), log.toString());
    }

    /**
     * AL-3 / AL-6: a sleeping reserve FLEET shows LOW BATTERY (its check-in's pack) isn't called - its phone would only
     * refuse it once awake (NOT LAUNCHED - LOW BATTERY), a check-in later. Before, the nearest was called all the same.
     */
    @Test
    void aSleeperFleetShowsLowOnBatteryIsNotCalled() {
        ops();
        reserve("Low", 1, 200);
        reserve("Full", 2, 1500);
        lowBattery.add("Low");
        ops.callReserves(1);
        assertEquals(List.of("Full"), called());
        assertEquals(List.of("Full"), woken, "the low one stays asleep");
    }

    /** The last call cancelled: the drone may answer the next press again (it never armed). */
    @Test
    void theLastCallCancelledThenCalledAgain() {
        ops();
        reserve("R1", 1, 500);
        ops.callReserves(1);
        ops.cancelLastCall();
        assertTrue(log.contains("CANCELLED R1"), log.toString());
        ops.refreshOsd(null, MonoClock.ms());
        assertNull(ops.osd().reserves(), "nobody coming");
        ops.callReserves(1);
        assertEquals(List.of("R1", "R1"), called());
    }

    /**
     * 2026-11-25 (test day, AG-REVIEW): a cancel goes again until its phone says CANCELLED (or is past where a cancel
     * stops it). Its phone now says its launch's word every second (F-142): the first word of the call it hadn't yet
     * cancelled (the cancel lost, or behind the order's own repeat) took the cancel for delivered, and it never went
     * again - a reserve given up for no answer (I-013) launched beside the next one.
     */
    @Test
    void aCancelGoesOnUntilItsPhoneSaysCancelled() {
        ops();
        reserve("R1", 1, 500);
        ops.callReserves(1);
        int call = ops.pendingCallForTests("R1");
        assertTrue(call > 0, "R1's order waits");
        ops.orderSentForTests("R1", call); // its LAUNCH went to its phone
        ops.cancelLastCall();
        assertTrue(ops.pendingForTests("R1"), "the cancel waits for its phone");
        ops.launchStatusForTests("R1", LaunchStatusRepeatTest.status(call, 1,
                de.droiddrone.common.launch.LaunchSequence.CHECKING, 0)); // its call's word, from before the cancel reached it
        assertTrue(ops.pendingForTests("R1"), "its phone never said CANCELLED: the cancel goes again");
        ops.launchStatusForTests("R1", LaunchStatusRepeatTest.status(call, 1,
                de.droiddrone.common.launch.LaunchSequence.CANCELLED, 0));
        assertFalse(ops.pendingForTests("R1"), "answered: no more");
    }

    /**
     * 2026-11-25 (test day, AG-REVIEW): called again after a cancel, the new call's order waits a moment (its return
     * height, its barometer). The cancelled call's CANCELLED, said again every second for 10 s (F-142), passed as the
     * last call sent and took the NEW order for delivered: it never went, and 20 s later I-013 gave the drone up.
     */
    @Test
    void aCallAgainAfterACancelIsNotDroppedByTheOldCallsRepeat() {
        ops();
        reserve("R1", 1, 500);
        ops.callReserves(1);
        int first = ops.pendingCallForTests("R1");
        ops.orderSentForTests("R1", first);
        ops.cancelLastCall();
        LaunchWire.Status cancelled = LaunchStatusRepeatTest.status(first, 1, LaunchSequence.CANCELLED, 0);
        ops.launchStatusForTests("R1", cancelled);
        assertFalse(ops.pendingForTests("R1"), "cancelled: nothing waits");
        ops.callReserves(1); // the pilot calls again: R1's new order waits to go
        int again = ops.pendingCallForTests("R1");
        assertTrue(again > 0 && again != first, "a new call: " + first + " -> " + again);
        ops.launchStatusForTests("R1", cancelled); // the old call's word again
        assertEquals(again, ops.pendingCallForTests("R1"), "the new call's order still goes");
    }
}
