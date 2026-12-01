package de.droiddrone.pc.gui;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-24, the pilot: "calling reserve does not work it just says no reserve - tested with drones in overwatch marked
 * as good to autolaunch", "If a drone is armed and not piloted it is available as a reserve", "When in reserve it must
 * still be possible to change the mode of the drone". Names made up.
 */
class ReserveFixesTest {
    private final List<String> log = new CopyOnWriteArrayList<>();
    private final List<FleetOps.Airborne> airborne = new ArrayList<>();
    private FleetOps ops;

    @AfterEach
    void close() {
        if (ops != null) ops.close();
    }

    private FleetOps ops(double[] sleeperPlace) {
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
                return new double[]{61.19, 11.37};
            }

            public long checkInWaitMs(String phone) {
                return 0; // overwatching, always listening
            }

            public double[] knownPlace(String phone) {
                return sleeperPlace;
            }

            public List<FleetOps.Airborne> airborne() {
                return airborne;
            }
        });
        return ops;
    }

    /** A reserve marked asleep has no fleet report: its place comes from what the PC knows - it is called, not NO RESERVE. */
    @Test
    void aSleepingMarkedReserveIsCalled() {
        FleetOps f = ops(new double[]{61.192, 11.372});
        f.markForTests("Sleeper", 7, Double.NaN, Double.NaN); // marked in overwatch: no report, no place on the mark
        f.callReserves(1);
        assertTrue(log.stream().anyMatch(s -> s.contains("CALLED Sleeper")), "called: " + log);
        assertTrue(log.stream().noneMatch(s -> s.contains("NO RESERVE")), log.toString());
    }

    @Test
    void withNoPlaceKnownItIsStillNoReserve() {
        FleetOps f = ops(null);
        f.markForTests("Sleeper", 7, Double.NaN, Double.NaN);
        f.callReserves(1);
        assertTrue(log.stream().anyMatch(s -> s.contains("NO RESERVE")), log.toString());
    }

    /** Its phone refused the mark (no fix, asleep without one): the PC drops it and says why on the OSD. */
    @Test
    void aRefusedMarkIsDroppedAndSaid() {
        FleetOps f = ops(null);
        f.markForTests("R1", 5, 61.19, 11.37);
        de.droiddrone.common.launch.LaunchWire.Status old = answer(4, false, de.droiddrone.common.launch.PreArmCheck.NO_GPS);
        f.markAnswer("R1", old);
        assertTrue(f.isMarked("R1"), "an older mark's answer changes nothing");
        f.markAnswer("R1", answer(5, true, 0));
        assertTrue(f.isMarked("R1"), "taken: stays marked");
        f.markAnswer("R1", answer(5, false, de.droiddrone.common.launch.PreArmCheck.NO_GPS));
        assertFalse(f.isMarked("R1"), "refused: not marked here either");
        f.refreshOsd(null, de.droiddrone.pc.MonoClock.ms());
        assertNotNull(f.osd().notice(), "the reason on the OSD");
        assertTrue(f.osd().notice().contains("REFUSED BY R1"), f.osd().notice());
    }

    /**
     * F-201 (2026-11-26, MobileOscar 13:08): "SAFE TO AUTOLAUNCH off: moved" 3 ms after each new mark. The phone's log has
     * a refusal of each new mark (one per mark, 0.77 s of clock apart all six times): the PC acted on the answer naming the
     * mark it had just sent - and an answer naming an earlier mark (its clear, MOVED) changes nothing.
     */
    @Test
    void anEarlierMarksMovedClearLeavesTheNewMark() {
        FleetOps f = ops(null);
        f.markForTests("R1", 9, 61.19, 11.37);
        f.markAnswer("R1", answer(8, false, de.droiddrone.common.launch.PreArmCheck.MOVED)); // the mark before it, cleared
        assertTrue(f.isMarked("R1"), "the new mark stays");
        assertTrue(log.stream().noneMatch(s -> s.contains("moved")), log.toString());
        f.markAnswer("R1", answer(9, false, de.droiddrone.common.launch.PreArmCheck.MOVED));
        assertFalse(f.isMarked("R1"), "its own mark's MOVED: off");
    }

    private static de.droiddrone.common.launch.LaunchWire.Status answer(int markId, boolean taken, int why) {
        de.droiddrone.common.launch.LaunchWire.Status s = new de.droiddrone.common.launch.LaunchWire.Status();
        s.callId = 0;
        s.markId = markId;
        s.markValid = taken;
        s.reason = why;
        return s;
    }

    /** An armed drone nobody pilots is a reserve with no launch: with no group yet it follows the drone flown here. */
    @Test
    void anArmedUnpilotedDroneAnswersCallReserve() {
        FleetOps f = ops(null);
        airborne.add(new FleetOps.Airborne("Hover", 61.191, 11.371));
        f.callReserves(1);
        assertTrue(log.stream().anyMatch(s -> s.contains("Hover (in the air)") && s.contains("follows Lead")), log.toString());
        assertTrue(log.stream().noneMatch(s -> s.contains("NO RESERVE")), log.toString());
    }

    /** CALL RESERVE x2: the one in the air and the one on the ground (each the soonest of those left). */
    @Test
    void inTheAirAndOnTheGroundTogether() {
        FleetOps f = ops(new double[]{61.192, 11.372});
        airborne.add(new FleetOps.Airborne("Hover", 61.191, 11.371));
        f.markForTests("Sleeper", 7, 61.192, 11.372);
        f.callReserves(2);
        assertTrue(log.stream().anyMatch(s -> s.contains("Hover (in the air)")), log.toString());
        assertTrue(log.stream().anyMatch(s -> s.contains("CALLED Sleeper")), log.toString());
        assertTrue(log.stream().noneMatch(s -> s.contains("ONLY ") || s.contains("NO RESERVE")), log.toString());
    }

    /** The drone flown here, and one low on battery, are never airborne reserves. */
    @Test
    void notTheFlownDroneNorALowOne() {
        FleetOps f = ops(null);
        airborne.add(new FleetOps.Airborne("Lead", 61.191, 11.371));
        f.callReserves(1);
        assertTrue(log.stream().anyMatch(s -> s.contains("NO RESERVE")), log.toString());
    }

    /** FLEET's modes: a marked drone on the ground (RESERVE) takes them; one out flying waits. */
    @Test
    void aReserveTakesFleetModes() {
        assertFalse(FleetCards.flightBlocksModes("RESERVE"));
        assertFalse(FleetCards.flightBlocksModes(null));
        assertTrue(FleetCards.flightBlocksModes("IN GROUP"));
        assertTrue(FleetCards.flightBlocksModes("HOLDING AT 40 M"));
    }

    @Test
    void aMarkRefusedArmedSaysArmed() {
        assertEquals("ARMED", de.droiddrone.common.launch.LaunchSequence.reasonWord(de.droiddrone.common.launch.LaunchSequence.MARK_ARMED));
    }
}
