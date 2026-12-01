package de.droiddrone.pc.setup.ardu;

import de.droiddrone.pc.PcConfig;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-12-01 (Q-81, the pilot: "switch"): an ArduPilot drone's BEEPER - Drone setup puts ArduPilot's Lost Copter Sound
 * (RCx_OPTION 30) on the highest free AUX (up to AUX12 = RC16), never on this PC's ARM, mode switch or radio switches,
 * never over another function on the board; one beeper. Made-up parameters only.
 */
class ArduBeeperTest {
    /** A Copter as shipped: RC1 - RC16 with no function. */
    private static Map<String, Float> board() {
        Map<String, Float> p = new HashMap<>();
        for (int ch = 1; ch <= 16; ch++) p.put("RC" + ch + "_OPTION", 0f);
        return p;
    }

    @Test
    void theHighestFreeAuxUpToTwelve() {
        assertEquals(12, ArduBeeper.aux(Set.of(1, 2, 3, 4), board()), "AUX12 = RC16, ArduPilot's last switch");
        assertEquals(11, ArduBeeper.aux(Set.of(1, 2, 12), board()), "AUX12 is this PC's: the next one down");
        Map<String, Float> b = board();
        b.put("RC16_OPTION", 7f); // something of the pilot's own there (Mission Planner)
        b.put("RC15_OPTION", 153f);
        assertEquals(10, ArduBeeper.aux(Set.of(1, 2), b), "never over another function");
        Map<String, Float> few = new HashMap<>();
        few.put("RC5_OPTION", 153f);
        few.put("RC6_OPTION", 0f);
        assertEquals(2, ArduBeeper.aux(Set.of(), few), "a board without RC7 - RC16 options: the one it has");
        assertEquals(0, ArduBeeper.aux(Set.of(2), few), "none free: not set");
        assertEquals(0, ArduBeeper.aux(Set.of(), Map.of()));
    }

    @Test
    void whereTheBoardHasItAlreadyItStaysWhenThatAuxIsFree() {
        Map<String, Float> b = board();
        b.put("RC9_OPTION", 30f); // AUX5, put by an earlier setup
        assertEquals(5, ArduBeeper.aux(Set.of(1, 2), b));
        assertTrue(ArduBeeper.onBoard(5, b));
        assertEquals(12, ArduBeeper.aux(Set.of(1, 2, 5), b), "AUX5 is this PC's switch now: moved");
        assertFalse(ArduBeeper.onBoard(12, b));
    }

    @Test
    void theSoundOnItsAuxAndOffOnEveryOtherChannelButArms() {
        Map<String, Float> b = board();
        b.put("RC7_OPTION", 30f); // on the PC's PREARM switch: every flip would beep
        b.put("RC5_OPTION", 30f); // on the ARM channel: the plan puts ARM there
        Map<String, ArduPlan.Wanted> w = ArduBeeper.wanted(12, 1, b);
        assertEquals(30f, w.get("RC16_OPTION").value());
        assertTrue(w.get("RC16_OPTION").why().contains("AUX12"), w.get("RC16_OPTION").why());
        assertEquals(0f, w.get("RC7_OPTION").value(), "one BEEPER: the button's");
        assertFalse(w.containsKey("RC5_OPTION"), "ARM's channel is the plan's");
        assertEquals(2, w.size());
        Map<String, ArduPlan.Wanted> none = ArduBeeper.wanted(0, 1, b);
        assertEquals(0f, none.get("RC7_OPTION").value());
        assertEquals(1, none.size(), "none free: nothing set, an old one still off");
    }

    @Test
    void inThePlanItIsALineThePilotReadsBeforeConfirm() {
        Map<String, Float> b = board();
        b.put("RCMAP_PITCH", 2f);
        Map<String, ArduPlan.Wanted> extra = ArduBeeper.wanted(ArduBeeper.aux(Set.of(1, 2, 3, 4), b), 1, b);
        List<String> lines = ArduPlan.lines(ArduPlan.plan(ArduPlan.Choices.defaults(2), extra, b));
        assertTrue(lines.contains("RC16_OPTION 0 -> 30  (BEEPER on AUX12 (Lost Copter Sound))"), lines.toString());
        assertTrue(lines.contains("RC5_OPTION 0 -> 153  (ARM on AUX1)"), "ARM as before: " + lines);
        assertEquals("Switches: ARM AUX1, modes AUX2, BEEPER AUX12 (the BEEPER button)", ArduBeeper.line(1, 2, 12));
        assertTrue(ArduBeeper.line(1, 2, 0).contains("BEEPER not set"), ArduBeeper.line(1, 2, 0));
    }

    @Test
    void thisPcsRadioAndSwitchesAreTaken() throws Exception {
        PcConfig c = PcConfig.defaults(); // the radio on AUX1 - 4: ARM 1, modes 2, PREARM 3, GPS rescue 4
        assertEquals(Set.of(1, 2, 3, 4), ArduBeeper.takenOnThisPc(c));
        c.apply(Map.of("aux9", "button3", "fleet.switchesOnRadio", "true", "drone.prearmAux", "off"));
        assertEquals(Set.of(1, 2, 3, 4, 5, 6, 9), ArduBeeper.takenOnThisPc(c), "a radio switch on AUX9, the fleet's buttons on AUX5 / AUX6");
        c.apply(Map.of("aux12", "axis8"));
        assertEquals(11, ArduBeeper.aux(ArduBeeper.takenOnThisPc(c), board()), "the radio drives AUX12: not the button's");
    }
}
