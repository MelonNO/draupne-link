package de.droiddrone.pc.setup.ardu;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25 (test day, AG-UI): what is carried from a Betaflight drone to its ArduPilot setup must not carry a danger
 * without a word - on the FIND page, "From Betaflight: ..." and its notes are what the pilot reads.
 */
class FromBetaflightSafetyTest {
    private static String diff(String... lines) {
        return "# diff all\n" + String.join("\n", lines) + "\n";
    }

    /**
     * Drone setup's own MOTORS reorder writes Betaflight's motor_output_reordering. ArduPilot gets "Betaflight's motor
     * order" (FRAME_TYPE 12) on the pins as they were: the reordered motors are mixed up, the drone flips at take-off.
     * Moved motor pins (resource MOTOR) were said; this was not.
     */
    @Test
    void motorsReorderedOnBetaflightAreSaid() {
        FromBetaflight.Carried c = FromBetaflight.parse(diff("set motor_output_reordering = 1,0,2,3,4,5,6,7", "aux 0 0 0 1700 2100 0 0"), 4);
        assertTrue(c.notes().stream().anyMatch(n -> n.contains("motor order")), "said: " + c.notes());
        FromBetaflight.Carried plain = FromBetaflight.parse(diff("set motor_output_reordering = 0,1,2,3,4,5,6,7", "aux 0 0 0 1700 2100 0 0"), 4);
        assertTrue(plain.notes().isEmpty(), "in order: nothing to say: " + plain.notes());
    }

    /**
     * ArduPilot's arm switch (RCx_OPTION 153) arms UP. A Betaflight ARM on 900-1300 (armed down) was carried as it is
     * without a word: the switch's "off" position arms the ArduPilot drone.
     */
    @Test
    void anArmThatArmsDownOnBetaflightIsSaid() {
        FromBetaflight.Carried down = FromBetaflight.parse(diff("aux 0 0 0 900 1300 0 0"), 4);
        assertEquals(1, down.armAux(), "the switch itself is the radio's ARM");
        assertTrue(down.notes().stream().anyMatch(n -> n.contains("ARM") && n.contains("900-1300") && n.contains("UP")), "said: " + down.notes());
        FromBetaflight.Carried middle = FromBetaflight.parse(diff("aux 0 0 1 1300 1700 0 0"), 4);
        assertTrue(middle.notes().stream().anyMatch(n -> n.contains("ARM on AUX2")), "the middle too: " + middle.notes());
        FromBetaflight.Carried up = FromBetaflight.parse(diff("aux 0 0 0 1700 2100 0 0"), 4);
        assertTrue(up.notes().isEmpty(), "armed up, as ArduPilot: nothing to say: " + up.notes());
    }
}
