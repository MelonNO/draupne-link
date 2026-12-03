package de.droiddrone.pc.rover.setup;

import de.droiddrone.pc.setup.ardu.ArduPlan;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 8: what the factory-new ArduRover in the simulator showed of the plan (RoverFactoryToDrivesSitlTest, run 1).
 * <ul>
 *   <li>A factory ArduRover 4.7.3 reads RC1_DZ 30 - its start value for the steering channel, not stored. With the
 *       sticks moved (RCMAP) and a restart it read 0, and SETTINGS asked again: the stick channels' dead zones are
 *       written (stored) whenever the plan moves the sticks.</li>
 *   <li>WP_SPEED where the Pi keeps it (80 % of the limit) is already so.</li>
 *   <li>A pack below BATT_LOW_VOLT refuses arming ("PreArm: Battery 1 low voltage failsafe") even with the failsafe's
 *       action off: the plan's words no longer say the battery never blocks arming.</li>
 * </ul>
 */
class RoverPlanRound8Test {
    private static final RoverPlan.Choices REAL = RoverPlan.Choices.defaults(1);

    private static ArduPlan.Change change(List<ArduPlan.Change> plan, String name) {
        for (ArduPlan.Change c : plan) if (c.name().equals(name)) return c;
        return null;
    }

    @Test
    void theStickDeadZonesAreStoredWhenThePlanMovesTheSticks() {
        Map<String, Float> factory = new LinkedHashMap<>(RoverBoards.fresh());
        factory.put("RC1_DZ", 30f); // as ArduRover 4.7.3 shows it at its start (SITL, round 8)
        List<ArduPlan.Change> plan = RoverPlan.plan(REAL, factory);
        assertNotNull(change(plan, "RCMAP_THROTTLE"), "the sticks move");
        ArduPlan.Change dz = change(plan, "RC1_DZ");
        assertNotNull(dz, "RC1_DZ written though it reads 30: its start value moves with RCMAP - " + RoverPlan.lines(plan));
        assertEquals(30f, dz.to());
        assertTrue(dz.writable());
        assertNotNull(change(plan, "RC2_DZ"), "the throttle's too");
        // a rover whose sticks are where the plan wants them: nothing written again
        Map<String, Float> set = new LinkedHashMap<>(RoverBoards.realRoverNow());
        assertNull(change(RoverPlan.plan(REAL, set), "RC1_DZ"));
    }

    @Test
    void wpSpeedWhereThePiKeepsItIsAlreadySo() {
        Map<String, Float> b = new LinkedHashMap<>(RoverBoards.realRoverNow());
        b.put("WP_SPEED", (float) (6 / 3.6 * de.droiddrone.rover.pi.RoverDrive.CRUISE_SHARE));
        assertNull(change(RoverPlan.plan(REAL, b), "WP_SPEED"), "the Pi's own value");
        b.put("WP_SPEED", 2f);
        assertEquals(1.67f, change(RoverPlan.plan(REAL, b), "WP_SPEED").to(), 1e-3);
    }

    @Test
    void theBatteryWordsSayWhatArduRoverDoes() {
        Map<String, ArduPlan.Wanted> w = RoverPlan.wanted(REAL);
        for (String n : new String[]{"BATT_ARM_VOLT", "BATT_ARM_MAH"}) {
            assertFalse(w.get(n).why().contains("never blocks arming"), n + ": a pack below the low warning does refuse arming");
        }
        assertTrue(w.get("BATT_FS_LOW_ACT").why().contains("refuses to arm"), w.get("BATT_FS_LOW_ACT").why());
    }

    @Test
    void eachRefusalOfAFactoryBoardGetsItsNextStep() {
        Map<String, String> want = new LinkedHashMap<>();
        want.put("PreArm: 3D Accel calibration needed", "LEVEL");
        want.put("PreArm: Accels inconsistent", "Wait");
        want.put("PreArm: Compass not calibrated", "COMPASS");
        want.put("PreArm: Radio failsafe on", "Pi");
        want.put("PreArm: Mount: not healthy", "GIMBAL ON SERIAL");
        want.put("PreArm: Battery 1 low voltage failsafe", "charge");
        want.put("PreArm: Battery 1 unhealthy", "POWER MODULE");
        want.put("PreArm: Hardware safety switch", "BRD_SAFETY_DEFLT");
        want.put("PreArm: Logging failed", "microSD");
        want.put("PreArm: System not initialised", "starting");
        want.put("Arm: Throttle (RC2) is not neutral", "1500");
        for (Map.Entry<String, String> e : want.entrySet()) {
            String a = PreArmWords.advice(e.getKey());
            assertNotNull(a, e.getKey());
            assertTrue(a.contains(e.getValue()), e.getKey() + " -> " + a);
        }
        assertNull(PreArmWords.advice("EKF3 IMU0 is using GPS"), "not a refusal");
    }
}
