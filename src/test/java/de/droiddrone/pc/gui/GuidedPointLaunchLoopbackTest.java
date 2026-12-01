package de.droiddrone.pc.gui;

import de.droiddrone.pc.air.virt.VirtualFleetPhone;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-12-01 (Q-79, the pilot: "make it autolaunch if able then move to the guided point, if not marked as safe to
 * autolaunch tell the user that"): GUIDED POINT HERE for the drone flown here while it is on the ground. The window ends
 * its link (its phone takes no launch while a pilot flies it) and hands the point to FleetOps.launchToPoint: marked SAFE
 * TO AUTOLAUNCH, it is AUTOLAUNCHed and goes to the point once it holds up there; not marked, it is said and nothing
 * launches. Virtual fleet phones on loopback; real time. Before Q-79 there was no launchToPoint: the point went to the
 * disarmed drone and nothing happened.
 */
class GuidedPointLaunchLoopbackTest {
    private final FleetLoopbackRig rig = new FleetLoopbackRig();
    /** The point: some 110 m north-east of where it stands. */
    private static final double P_LAT = FleetLoopbackRig.LAT + 0.001, P_LON = FleetLoopbackRig.LON + 0.001;

    @AfterEach
    void close() {
        rig.close();
    }

    @Test
    void markedOnTheGroundItAutolaunchesThenGoesToThePoint() throws Exception {
        VirtualFleetPhone r1 = rig.onTheGround("R1", -150, 60);
        rig.ops();
        rig.mark("R1");
        rig.flown = null; // the window ended its link to R1 first
        String why = rig.get(() -> rig.ops.launchToPoint("R1", P_LAT, P_LON, 60));
        assertNull(why, rig.log.toString());
        assertTrue(rig.get(() -> rig.ops.launchingToPoint("R1")));
        rig.until(() -> rig.count("GUIDED POINT: R1 up - to the point at 60 m ...") == 1, 90_000, "R1 up, its point sent");
        assertTrue(r1.armed(), "launched: " + rig.log);
        rig.until(() -> r1.clears.get() > 0, 5000, "the point at its phone");
        assertFalse(rig.get(() -> rig.ops.launchingToPoint("R1")));
        assertEquals(0, rig.log.stream().filter(l -> l.contains("joins the next formation")).count(), "its point next, not a formation: " + rig.log);
    }

    @Test
    void notMarkedItIsSaidAndNothingLaunches() throws Exception {
        VirtualFleetPhone r1 = rig.onTheGround("R1", -150, 60);
        rig.ops();
        rig.flown = null;
        String why = rig.get(() -> rig.ops.launchToPoint("R1", P_LAT, P_LON, 60));
        assertEquals("R1 not marked SAFE TO AUTOLAUNCH - not launched", why);
        rig.ticks(3000);
        assertFalse(r1.armed(), "nothing launched: " + rig.log);
        assertFalse(rig.ops.isMarked("R1"), "not marked by it either");
        assertEquals(0, r1.clears.get(), "no point sent");
    }

    /**
     * A formation up: AUTOLAUNCH alone takes a drone into it - a GUIDED POINT's launch goes straight up and to its point,
     * never into the formation.
     */
    @Test
    void withAFormationUpItGoesToThePointNotIntoTheFormation() throws Exception {
        rig.group();
        VirtualFleetPhone r1 = rig.onTheGround("R1", -150, 60);
        rig.ops();
        rig.form("F1", "F2");
        rig.mark("R1");
        String why = rig.get(() -> rig.ops.launchToPoint("R1", P_LAT, P_LON, 60));
        assertNull(why, rig.log.toString());
        rig.until(() -> {
            assertNull(rig.ops.memberStateForTests("R1"), "never in the formation: " + rig.log);
            return rig.count("GUIDED POINT: R1 up - to the point at 60 m ...") == 1;
        }, 90_000, "R1 up, its point sent");
        rig.ticks(3000);
        assertNull(rig.ops.memberStateForTests("R1"), "not taken into the formation afterwards: " + rig.log);
        assertTrue(r1.clears.get() > 0, "the point at its phone");
        assertEquals(0, rig.count("AUTOLAUNCH: R1 - up and into the formation."), rig.log.toString());
    }
}
