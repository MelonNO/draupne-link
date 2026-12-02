package de.droiddrone.pc.rover;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 3 (the pilot, 2 Dec): the pitch and roll instruments' thresholds - pitch 25 / 30, roll 10 less (15 / 20) to
 * start - kept on this PC, read back, each alarm above its warn, out-of-range values brought into range.
 */
class RoverSettingsTiltTest {
    @Test
    void thePilotsStartingValuesKeptAndReadBack() {
        Map<String, String> file = new HashMap<>();
        RoverSettings s = new RoverSettings(file::get, file::putAll);
        assertEquals(new RoverSettings.Tilt(25, 30, 15, 20), s.tilt(), "the pilot's placeholders");
        s.tilt(new RoverSettings.Tilt(20, 28, 12, 18));
        assertEquals("20", file.get(RoverSettings.PITCH_WARN_KEY));
        assertEquals("18", file.get(RoverSettings.ROLL_ALARM_KEY));
        assertEquals(new RoverSettings.Tilt(20, 28, 12, 18), new RoverSettings(file::get, file::putAll).tilt(), "read back on the next start");
    }

    @Test
    void outOfRangeIsBroughtIn() {
        RoverSettings.Tilt t = new RoverSettings.Tilt(40, 30, 1, 200);
        assertEquals(40, t.pitchWarnDeg());
        assertEquals(41, t.pitchAlarmDeg(), "the alarm stays above the warn");
        assertEquals(RoverSettings.Tilt.MIN_DEG, t.rollWarnDeg());
        assertEquals(RoverSettings.Tilt.MAX_DEG, t.rollAlarmDeg());
        Map<String, String> bad = Map.of(RoverSettings.PITCH_WARN_KEY, "x");
        assertEquals(25, new RoverSettings(bad::get, m -> { }).tilt().pitchWarnDeg(), "unreadable: the start value");
    }
}
