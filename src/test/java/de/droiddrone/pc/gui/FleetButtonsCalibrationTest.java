package de.droiddrone.pc.gui;

import de.droiddrone.pc.FleetSwitches;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.setup.ModeSwitch;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 2026-11-24, the pilot: the controller calibration asks for DISCARD LEAD and CALL RESERVE buttons too. */
class FleetButtonsCalibrationTest {

    @Test
    void theCalibrationAsksForBothButtonsOnAFreshSetup() throws Exception {
        PcConfig config = PcConfig.defaults();
        assertFalse(FleetSwitches.onRadio(config), "not on the radio yet");
        ModeSwitch.Purpose[] p = ModeSwitch.calibrationPurposes(config);
        assertEquals("DISCARD LEAD", p[FleetSwitches.DEFAULT_DISCARD_LEAD_AUX - 1].title());
        assertEquals("CALL RESERVE", p[FleetSwitches.DEFAULT_CALL_RESERVE_AUX - 1].title());
        assertTrue(p[FleetSwitches.DEFAULT_CALL_RESERVE_AUX - 1].hint().contains("2, 3"), "the press count said");
        ModeSwitch.Purpose[] bars = ModeSwitch.purposes(config);
        assertNull(bars[FleetSwitches.DEFAULT_DISCARD_LEAD_AUX - 1], "the channel bars name them only once they are on the radio");
    }

    @Test
    void aButtonSetPutsThemOnTheRadioBothSkippedTakesThemOff() throws Exception {
        ModeSwitch.Purpose[] p = ModeSwitch.calibrationPurposes(PcConfig.defaults());
        Map<String, String> result = new HashMap<>();
        result.put("aux5", "");
        result.put("aux6", "button3");
        assertEquals("true", MainWindow.fleetButtons(p, result).get(FleetSwitches.ON_RADIO_KEY), "CALL RESERVE set");
        result.put("aux6", "");
        assertEquals("false", MainWindow.fleetButtons(p, result).get(FleetSwitches.ON_RADIO_KEY), "both skipped");
        result.put("aux5", "axis6");
        assertEquals("true", MainWindow.fleetButtons(p, result).get(FleetSwitches.ON_RADIO_KEY), "DISCARD LEAD on a switch");
    }
}
