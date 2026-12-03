package de.droiddrone.pc.rover.setup;

import de.droiddrone.pc.setup.ardu.ArduPlan;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 7 (C, the pilot: "Steering is backwards"): the steering's and the drive's direction are the rover's own - set on
 * the bench page ("STEERING WRONG WAY" / "DRIVE WRONG WAY" flip SERVOn_REVERSED) or by the pilot on the Pixhawk. The
 * setup plan never writes them back to 0, whatever the output map; it still pins the two diffs' outputs to 0 (the Pi
 * reads their ends) and the stick channels' RC1 / RC2_REVERSED to 0 (the Pi's word: above 1500 = right / forward).
 */
class RoverPlanKeepsDirectionTest {
    private static ArduPlan.Change change(List<ArduPlan.Change> plan, String name) {
        for (ArduPlan.Change c : plan) if (c.name().equals(name)) return c;
        return null;
    }

    /** The real rover as the night left it, its steering and its drive turned the other way round on the bench page. */
    private static Map<String, Float> flipped(RoverOutputs o) {
        Map<String, Float> b = new LinkedHashMap<>(RoverBoards.realRoverNow());
        b.put("SERVO" + o.steering() + "_REVERSED", 1f);
        b.put("SERVO" + o.throttle() + "_REVERSED", 1f);
        return b;
    }

    @Test
    void aReversedSteeringAndDriveStayReversed() {
        RoverPlan.Choices real = RoverPlan.Choices.defaults(1);
        List<ArduPlan.Change> plan = RoverPlan.plan(real, flipped(RoverOutputs.REAL));
        assertNull(change(plan, "SERVO1_REVERSED"), "the steering stays reversed: " + plan);
        assertNull(change(plan, "SERVO2_REVERSED"), "the drive stays reversed: " + plan);
        assertTrue(RoverPlan.lines(plan).stream().noneMatch(l -> l.startsWith("SERVO1_REVERSED") || l.startsWith("SERVO2_REVERSED")),
                String.join("\n", RoverPlan.lines(plan)));
    }

    @Test
    void noMapEverAsksForTheSteeringOrDriveDirection() {
        List<RoverOutputs> maps = List.of(RoverOutputs.REAL, RoverOutputs.SIMULATOR, new RoverOutputs(2, 1, 3, 4, 5),
                new RoverOutputs(3, 4, 1, 2, 5));
        for (RoverOutputs o : maps) {
            RoverPlan.Choices c = RoverPlan.Choices.defaults(1).withOutputs(o);
            Map<String, ArduPlan.Wanted> w = RoverPlan.wanted(c);
            assertFalse(w.containsKey("SERVO" + o.steering() + "_REVERSED"), o.describe() + ": " + w.keySet());
            assertFalse(w.containsKey("SERVO" + o.throttle() + "_REVERSED"), o.describe() + ": " + w.keySet());
            List<ArduPlan.Change> plan = RoverPlan.plan(c, flipped(o));
            assertNull(change(plan, "SERVO" + o.steering() + "_REVERSED"), o.describe() + ": " + plan);
            assertNull(change(plan, "SERVO" + o.throttle() + "_REVERSED"), o.describe() + ": " + plan);
        }
    }

    @Test
    void theDiffsAndTheStickChannelsArePinnedAsBefore() {
        RoverOutputs o = new RoverOutputs(3, 4, 1, 2, 5); // the diffs on 1 and 2: theirs is pinned, as the Pi reads their ends
        Map<String, Float> b = new LinkedHashMap<>(RoverBoards.realRoverNow());
        b.put("SERVO1_REVERSED", 1f);
        b.put("SERVO2_REVERSED", 1f);
        b.put("RC1_REVERSED", 1f);
        List<ArduPlan.Change> plan = RoverPlan.plan(RoverPlan.Choices.defaults(1).withOutputs(o), b);
        assertEquals(0f, change(plan, "SERVO1_REVERSED").to(), "front diff on 1: not reversed");
        assertEquals(0f, change(plan, "SERVO2_REVERSED").to(), "rear diff on 2: not reversed");
        assertEquals(0f, change(plan, "RC1_REVERSED").to(), "the stick channel: above 1500 = right");
    }
}
