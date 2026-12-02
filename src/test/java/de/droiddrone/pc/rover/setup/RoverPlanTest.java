package de.droiddrone.pc.rover.setup;

import de.droiddrone.pc.setup.ardu.ArduPlan;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The rover's Pixhawk plan (RoverPlan) against a factory-fresh ArduRover 4.7.3 (the simulator's own list) and the
 * real rover as the night left it: with the real wiring (throttle on output 2) and the simulator's (throttle on 3),
 * each setting with its reason, the hidden groups written once their enable is on, a fresh board planned and written
 * until nothing is left ends where the real rover is - but for the four values chosen on purpose.
 */
class RoverPlanTest {
    private static final RoverPlan.Choices REAL = RoverPlan.Choices.defaults(1);
    private static final RoverPlan.Choices SIM = REAL.withOutputs(RoverOutputs.SIMULATOR);

    private static ArduPlan.Change change(List<ArduPlan.Change> plan, String name) {
        for (ArduPlan.Change c : plan) if (c.name().equals(name)) return c;
        return null;
    }

    private static void assertChange(List<ArduPlan.Change> plan, String name, float from, float to) {
        ArduPlan.Change c = change(plan, name);
        assertNotNull(c, name + " in the plan: " + plan);
        if (Float.isNaN(from)) assertTrue(c.missing(), name + " hidden now");
        else assertEquals(from, c.now(), 1e-4, name + " now");
        assertEquals(to, c.to(), 1e-4, name + " to");
    }

    @Test
    void everySettingSaysWhyInOneShortLine() {
        for (RoverPlan.Choices c : List.of(REAL, SIM)) {
            for (Map.Entry<String, ArduPlan.Wanted> e : RoverPlan.wanted(c).entrySet()) {
                String why = e.getValue().why();
                assertFalse(why == null || why.isBlank(), e.getKey());
                assertTrue(why.length() <= 80, e.getKey() + ": " + why);
                assertFalse(why.contains("\n"), e.getKey());
                assertTrue(e.getKey().length() <= 16, e.getKey() + ": ArduPilot names are 16 at most");
            }
        }
    }

    @Test
    void aFreshArduRoverWithTheRealWiring() {
        List<ArduPlan.Change> plan = RoverPlan.plan(REAL, RoverBoards.fresh());
        // outputs: throttle moves from 3 to 2, 3 becomes the front diff, the script's and the lights' outputs
        assertChange(plan, "SERVO2_FUNCTION", 0, 70);
        assertChange(plan, "SERVO3_FUNCTION", 70, 94);
        assertChange(plan, "SERVO4_FUNCTION", 0, 95);
        assertChange(plan, "SERVO5_FUNCTION", 0, 55);
        assertNull(change(plan, "SERVO6_FUNCTION"), "output 6 stays off on a fresh board: no gear (round 4)");
        assertNull(change(plan, "SERVO1_FUNCTION"), "steering is on 1 already");
        // the sticks: throttle on channel 2, the unused ones out of the way
        assertChange(plan, "RCMAP_THROTTLE", 3, 2);
        assertChange(plan, "RCMAP_PITCH", 2, 12);
        assertChange(plan, "RCMAP_YAW", 4, 11);
        assertChange(plan, "RC1_MIN", 1100, 1101);
        assertChange(plan, "RC2_DZ", 0, 30);
        // no stick gesture arms; the Pi lost: stop at 0.5 s, HOLD 1 s later; the ground station failsafe as back-up
        assertChange(plan, "ARMING_RUDDER", 2, 0);
        assertChange(plan, "RC_FS_TIMEOUT", 1, 0.5f);
        assertChange(plan, "FS_TIMEOUT", 1.5f, 1);
        assertChange(plan, "FS_GCS_ENABLE", 0, 1);
        assertChange(plan, "FS_GCS_TIMEOUT", 5, 2);
        assertChange(plan, "RC_OVERRIDE_TIME", 3, 1);
        // no mode channel; a stray one could only pick HOLD
        assertChange(plan, "MODE_CH", 8, 0);
        for (int i = 1; i <= 6; i++) assertChange(plan, "MODE" + i, 0, 4);
        // hidden until their enable is on: shown by the enable the plan writes first
        assertChange(plan, "NET_ENABLE", 0, 1);
        assertChange(plan, "NET_P2_TYPE", 0, 1);
        assertEquals("NET_P2_TYPE", change(plan, "NET_P2_IP3").shownBy());
        assertEquals(26f, change(plan, "NET_P2_IP3").to());
        assertEquals("NET_ENABLE", change(plan, "NET_IPADDR3").shownBy());
        assertEquals("MNT1_TYPE", change(plan, "MNT1_YAW_MAX").shownBy());
        assertEquals(135f, change(plan, "MNT1_YAW_MAX").to(), "the pilot's limits: LOOK BACK");
        assertEquals(-135f, change(plan, "MNT1_YAW_MIN").to());
        assertEquals("BATT_MONITOR", change(plan, "BATT_LOW_VOLT").shownBy());
        assertEquals(12.8f, change(plan, "BATT_LOW_VOLT").to(), 1e-4, "4S: 3.2 V a cell");
        assertEquals(12.0f, change(plan, "BATT_CRT_VOLT").to(), 1e-4, "4S: 3.0 V a cell");
        assertEquals(0f, change(plan, "BATT_FS_CRT_ACT").to(), "warnings only");
        assertChange(plan, "SCR_ENABLE", 0, 1);
        assertChange(plan, "CAM1_TYPE", 0, 4);
        assertChange(plan, "SERIAL1_PROTOCOL", 2, 8);
        assertChange(plan, "WP_SPEED", 2, 1.67f);
        assertEquals(List.of(), RoverPlan.blocking(plan), "nothing missing on a fresh 4.7.3");
        List<String> lines = RoverPlan.lines(plan);
        assertTrue(lines.stream().noneMatch(l -> l.startsWith("NOT SET")), String.join("\n", lines));
        assertTrue(lines.contains("SERVO3_FUNCTION 70 -> 94  (output 3: front diff (switch script))"), String.join("\n", lines));
        assertTrue(lines.stream().anyMatch(l -> l.startsWith("NET_P2_IP3 -> 26") && l.contains("once NET_P2_TYPE is on")), String.join("\n", lines));
        assertTrue(lines.get(lines.size() - 1).startsWith("Then RESTART PIXHAWK"), lines.get(lines.size() - 1));
        // the compass and the level are the calibration's
        assertTrue(plan.stream().noneMatch(c -> c.name().startsWith("COMPASS_") || c.name().startsWith("INS_")), plan.toString());
    }

    @Test
    void theSimulatorsWiringKeepsItsThrottleOnThree() {
        Map<String, Float> sim = new LinkedHashMap<>(RoverBoards.fresh());
        sim.put("SERVO2_FUNCTION", 70f); // RoverSitl's REAL_WIRING: throttle on 2 and on 3
        List<ArduPlan.Change> plan = RoverPlan.plan(SIM, sim);
        assertNull(change(plan, "SERVO3_FUNCTION"), "throttle stays on 3: " + plan);
        assertChange(plan, "SERVO9_FUNCTION", 0, 94);
        assertChange(plan, "SERVO2_FUNCTION", 70, 0);
        assertTrue(change(plan, "SERVO2_FUNCTION").why().contains("throttle is on output 3"), change(plan, "SERVO2_FUNCTION").why());
        assertChange(plan, "SERVO4_FUNCTION", 0, 95);
        assertNull(change(plan, "SERVO9_MIN"), "the front diff's ends are ArduRover's own 1100 / 1900");
    }

    @Test
    void anotherOutputThatWouldAlsoDriveIsSwitchedOff() {
        Map<String, Float> b = new LinkedHashMap<>(RoverBoards.fresh());
        b.put("SERVO8_FUNCTION", 26f);
        b.put("SERVO10_FUNCTION", 94f);
        b.put("SERVO7_FUNCTION", 56f); // a pass-through of RC6 on output 7: off since round 3 (nothing connected there)
        b.put("SERVO11_FUNCTION", 56f); // the same on another output: not driving, left as it is
        List<ArduPlan.Change> plan = RoverPlan.plan(REAL, b);
        assertChange(plan, "SERVO8_FUNCTION", 26, 0);
        assertChange(plan, "SERVO10_FUNCTION", 94, 0);
        assertChange(plan, "SERVO7_FUNCTION", 56, 0);
        assertNull(change(plan, "SERVO11_FUNCTION"), "a pass-through on output 11 is not the plan's");
    }

    @Test
    void sixCellsAndAnotherPack() {
        RoverPlan.Choices six = new RoverPlan.Choices(3, 6, 10_000, RoverOutputs.REAL, 2, RoverPlan.BATT_ANALOG, 8.0);
        Map<String, ArduPlan.Wanted> w = RoverPlan.wanted(six);
        assertEquals(19.2f, w.get("BATT_LOW_VOLT").value(), 1e-4);
        assertEquals(18.0f, w.get("BATT_CRT_VOLT").value(), 1e-4);
        assertEquals(10_000f, w.get("BATT_CAPACITY").value());
        assertEquals(4f, w.get("BATT_MONITOR").value());
        assertEquals(3f, w.get("MAV_SYSID").value());
        assertEquals(8f, w.get("SERIAL2_PROTOCOL").value(), "the gimbal on SERIAL2");
        assertFalse(w.containsKey("SERIAL1_PROTOCOL"));
        assertEquals(2.22f, w.get("WP_SPEED").value(), 1e-4, "8 km/h");
        assertThrows(IllegalArgumentException.class, () -> new RoverPlan.Choices(0, 4, 3300, RoverOutputs.REAL, 1, 21, 6));
        assertThrows(IllegalArgumentException.class, () -> new RoverPlan.Choices(1, 4, 3300, RoverOutputs.REAL, 1, 21, 40));
        assertThrows(IllegalArgumentException.class, () -> new RoverOutputs(1, 1, 3, 4, 5));
        assertThrows(IllegalArgumentException.class, () -> new RoverOutputs(1, 2, 3, 4, 17));
    }

    @Test
    void anOlderArduRoverBlocksConfirm() {
        Map<String, Float> old = new LinkedHashMap<>(RoverBoards.fresh());
        old.remove("MAV_SYSID");
        old.remove("MAV_GCS_SYSID");
        old.put("SYSID_THISMAV", 1f);
        old.put("SYSID_MYGCS", 255f);
        old.remove("NET_ENABLE"); // and no Ethernet: noted, not blocking
        List<ArduPlan.Change> plan = RoverPlan.plan(REAL, old);
        List<String> blocking = RoverPlan.blocking(plan);
        assertTrue(blocking.contains("MAV_GCS_SYSID"), blocking.toString());
        assertTrue(blocking.contains("MAV_SYSID") || !change(plan, "MAV_SYSID").missing(), blocking.toString());
        assertTrue(blocking.stream().noneMatch(RoverPlan::network), blocking.toString());
        List<String> lines = RoverPlan.lines(plan);
        assertTrue(lines.contains("NOT SET: MAV_GCS_SYSID - this firmware has SYSID_MYGCS: update ArduRover first  (sticks only from the Pi (it speaks as 255))"),
                String.join("\n", lines));
        assertTrue(lines.stream().anyMatch(l -> l.startsWith("NOT SET: NET_ENABLE - no Ethernet on this board")), String.join("\n", lines));
    }

    /**
     * A factory-fresh ArduRover, planned and written (each hidden group shows once its enable is written, the network's
     * addresses after a restart) until nothing is left: it ends as the real rover is - but for the values chosen on
     * purpose: the modes a stray mode channel could pick (HOLD, not MANUAL), the battery warnings (the real rover has
     * none), the self-driving speed (6 km/h, the pilot's starting value), and since round 3 (the pilot, 2 Dec) outputs 7-9
     * off (the real rover passes channel 6 through there) and no camera sticks on channels 7-9 (it has Mission Planner's)
     * - and the compass, which is the calibration's.
     */
    @Test
    void aFreshArduRoverEndsAsTheRealRover() {
        Map<String, Float> board = new LinkedHashMap<>(RoverBoards.fresh());
        Map<String, Float> hidden = RoverBoards.hidden();
        int rounds = 0;
        while (true) {
            List<ArduPlan.Change> plan = RoverPlan.plan(REAL, board);
            assertEquals(List.of(), RoverPlan.blocking(plan));
            if (plan.isEmpty()) break;
            assertTrue(++rounds < 5, "the plan comes to an end: " + plan);
            boolean restart = false;
            for (ArduPlan.Change c : plan) {
                if (!c.writable()) continue;
                if (c.missing() && !board.containsKey(c.name())) { // shown by its enable written before it
                    Float d = hidden.get(c.name());
                    if (d == null) { // the network's addresses: after a restart
                        restart = true;
                        continue;
                    }
                    board.put(c.name(), d);
                }
                board.put(c.name(), c.to());
                if (c.name().equals("NET_ENABLE")) {
                    for (Map.Entry<String, Float> h : hidden.entrySet()) if (h.getKey().startsWith("NET_")) board.putIfAbsent(h.getKey(), h.getValue());
                }
                for (Map.Entry<String, Float> h : hidden.entrySet()) { // its enable on: the group shows
                    if (c.name().equals(RoverPlan.shownBy(h.getKey())) && c.to() != 0) board.putIfAbsent(h.getKey(), h.getValue());
                }
            }
            if (restart) board.putAll(RoverBoards.netAddressDefaults());
        }
        Map<String, Float> real = RoverBoards.realRoverNow();
        Map<String, String> differ = new TreeMap<>();
        for (String n : RoverPlan.wanted(REAL).keySet()) {
            Float a = board.get(n), b = real.get(n);
            if (a == null || b == null || !ArduPlan.same(a, b)) differ.put(n, b + " -> " + a);
        }
        // round 3 (the pilot, 2 Dec): nothing on outputs 7-9 (the real rover passes channel 6 through there) and no
        // Mission Planner camera sticks on channels 7-9 (the real rover still has them) - differences on purpose
        assertEquals(Set.of("MODE1", "MODE2", "MODE3", "MODE4", "MODE5", "MODE6", "BATT_LOW_VOLT", "BATT_CRT_VOLT", "WP_SPEED",
                        "SERVO7_FUNCTION", "SERVO8_FUNCTION", "SERVO9_FUNCTION", "RC7_OPTION", "RC8_OPTION", "RC9_OPTION",
                        "SERVO6_FUNCTION"), // round 4: the gear servo is removed - the real rover still has its script output on 6
                differ.keySet(), differ.toString());
        assertEquals("56.0 -> 0.0", differ.get("SERVO7_FUNCTION"), "the real rover: RCIN6 on output 7");
        assertEquals("214.0 -> 0.0", differ.get("RC7_OPTION"), "the real rover: Mission Planner pans the camera on 7");
        assertEquals(1f, board.get("COMPASS_USE"), "the compass is the calibration's: left on");
        // the real rover against the plan: those same few
        List<ArduPlan.Change> left = RoverPlan.plan(REAL, real);
        assertEquals(differ.keySet(), new java.util.TreeSet<>(left.stream().map(ArduPlan.Change::name).toList()));
    }

    @Test
    void whatTakesARestart() {
        for (String n : new String[]{"RCMAP_THROTTLE", "NET_ENABLE", "NET_P2_IP0", "MNT1_TYPE", "CAM1_TYPE", "SCR_ENABLE", "SERIAL1_PROTOCOL",
                "BRD_SAFETY_DEFLT", "BATT_MONITOR"}) {
            assertTrue(RoverPlan.needsRestart(n), n);
        }
        for (String n : new String[]{"FS_TIMEOUT", "SERVO3_FUNCTION", "MODE_CH", "BATT_LOW_VOLT", "MNT1_YAW_MAX", "RC_FS_TIMEOUT"}) {
            assertFalse(RoverPlan.needsRestart(n), n);
        }
        assertTrue(RoverPlan.restartFor(List.of("FS_TIMEOUT", "RCMAP_YAW")));
        assertFalse(RoverPlan.restartFor(List.of("FS_TIMEOUT")));
    }
}
