package de.droiddrone.pc.rover;

import de.droiddrone.common.DataReader;
import de.droiddrone.common.DataWriter;
import de.droiddrone.common.FcCommon;
import de.droiddrone.common.FcInfo;
import de.droiddrone.common.TelemetryData;
import de.droiddrone.common.TelemetryRecords;
import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.MonoClock;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The rover's warnings from the telemetry records the Pi sends (as the phone's Mavlink.java writes them): battery LOW and
 * CRITICAL per cell of a 4S or 6S Li-ion pack, TILT, NO GPS. Warnings only: reading them sends nothing.
 */
class RoverWarningsTest {
    /** ArduRover 4.7.3 on a ground rover (MAV_TYPE 10), as the Pi reports it. */
    static final FcInfo ROVER = new FcInfo(FcInfo.FC_VARIANT_ARDUPILOT, 4, 7, 3, 0, 0, 3, 10);

    static void feed(FcTelemetry t, TelemetryData... records) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        for (TelemetryData r : records) TelemetryRecords.write(r, ROVER, out);
        t.parse(new DataReader(bytes.toByteArray(), true), ROVER);
    }

    static TelemetryData sysStatus(int millivolts) {
        DataWriter w = new DataWriter(true);
        w.writeByte((byte) Math.round(millivolts / 4100f));
        w.writeShort((short) millivolts);
        w.writeByte((byte) 80);
        return new TelemetryData(FcCommon.DD_MAVLINK_SYS_STATUS, w.getData());
    }

    static TelemetryData attitude(double rollDeg, double pitchDeg) {
        DataWriter w = new DataWriter(true);
        w.writeShort((short) (rollDeg * 10));
        w.writeShort((short) (pitchDeg * -10));
        w.writeShort((short) 90);
        return new TelemetryData(FcCommon.DD_MAVLINK_ATTITUDE, w.getData());
    }

    static TelemetryData mode(boolean armed) {
        DataWriter w = new DataWriter(true);
        w.writeInt(0);
        w.writeBoolean(armed);
        return new TelemetryData(FcCommon.DD_MAVLINK_MODE, w.getData());
    }

    static TelemetryData gps(int mavFix) {
        DataWriter w = new DataWriter(true);
        w.writeByte((byte) mavFix);
        w.writeShort((short) 0);
        w.writeByte((byte) 12);
        return new TelemetryData(FcCommon.DD_MAVLINK_GPS_RAW_INT, w.getData());
    }

    final RoverWarnings w = new RoverWarnings();
    final FcTelemetry t = new FcTelemetry();

    static List<String> texts(List<RoverWarnings.Warning> l) {
        return l.stream().map(RoverWarnings.Warning::text).toList();
    }

    /** The pack at this voltage from start for ms, read every 100 ms; the last warnings. */
    List<RoverWarnings.Warning> pack(int mv, long start, long ms) throws IOException {
        List<RoverWarnings.Warning> last = null;
        for (long at = start; at <= start + ms; at += 100) {
            feed(t, sysStatus(mv));
            last = w.now(t, at);
        }
        return last;
    }

    @Test
    void aFourSIsCountedOnceSteadyAndWarnsLowThenCritical() throws IOException {
        long t0 = 1_000_000;
        assertTrue(pack(15_200, t0, 1000).isEmpty());
        assertEquals(0, w.cells(), "not steady long enough yet");
        pack(15_200, t0 + 1100, 1000);
        assertEquals(4, w.cells());
        assertTrue(pack(13_000, t0 + 2200, 3000).isEmpty(), "3.25 V a cell: fine");
        assertTrue(pack(12_700, t0 + 5300, 1500).isEmpty(), "3.175 V: LOW only after 2 s");
        assertEquals(List.of("BATTERY LOW"), texts(pack(12_700, t0 + 6900, 600)));
        assertEquals(RoverWarnings.Level.WARN, pack(12_700, t0 + 7600, 100).get(0).level());
        assertEquals(List.of("BATTERY LOW"), texts(pack(11_900, t0 + 7800, 1500)), "2.975 V: CRITICAL after 2 s too");
        List<RoverWarnings.Warning> crit = pack(11_900, t0 + 9400, 600);
        assertEquals(List.of("BATTERY CRITICAL"), texts(crit), "CRITICAL in place of LOW");
        assertEquals(RoverWarnings.Level.ALARM, crit.get(0).level());
        assertEquals(4, w.cells(), "kept as it drains");
    }

    @Test
    void aSixSIsSixAndASagDoesNotFlicker() throws IOException {
        long t0 = 2_000_000;
        pack(22_000, t0, 2000);
        assertEquals(6, w.cells(), "22 V is no 4S");
        assertEquals("6S 22.0 V", w.batteryText(t));
        // 19.1 V = 3.18 V a cell for a second under load, then back: no warning
        assertTrue(pack(19_100, t0 + 2100, 1000).isEmpty());
        assertTrue(pack(20_500, t0 + 3200, 3000).isEmpty());
        // low for real, then charged a little (3.25 V: between, as it is), then well above: it goes after 2 s
        assertEquals(List.of("BATTERY LOW"), texts(pack(19_000, t0 + 6300, 2500)));
        assertEquals(List.of("BATTERY LOW"), texts(pack(19_500, t0 + 8900, 3000)), "3.25 V: inside the 0.1 V band");
        assertEquals(List.of("BATTERY LOW"), texts(pack(20_000, t0 + 12_000, 1500)), "3.33 V for 1.5 s: not yet");
        assertTrue(pack(20_000, t0 + 13_600, 600).isEmpty(), "above for 2 s: gone");
    }

    @Test
    void thePackGoneCountsAgain() throws IOException {
        long t0 = 3_000_000;
        pack(22_000, t0, 2000);
        assertEquals(6, w.cells());
        pack(5_000, t0 + 2100, 200); // unplugged
        assertEquals(0, w.cells());
        pack(16_000, t0 + 2400, 2000);
        assertEquals(4, w.cells(), "a 4S now");
        // no word for GONE_MS: a swap may have happened
        pack(22_500, t0 + 4500 + RoverWarnings.GONE_MS + 1, 2000);
        assertEquals(6, w.cells());
        // a 4S reading as a full 6S is impossible: counted again
        RoverWarnings x = new RoverWarnings();
        long t1 = 5_000_000;
        for (long at = t1; at <= t1 + 2000; at += 100) x.cells(16.0, at);
        assertEquals(4, x.cells());
        for (long at = t1 + 2100; at <= t1 + 4000; at += 100) x.cells(24.0, at);
        assertEquals(6, x.cells());
    }

    @Test
    void noVoltageNoBatteryWarning() {
        assertTrue(w.now(t, 1000).isEmpty());
        assertNull(w.batteryText(t));
        assertTrue(w.now(null, 1000).isEmpty());
    }

    @Test
    void tiltByTheInstrumentsThresholds() throws IOException {
        // round 3: one tilt setting - the pitch and roll instruments' (amber 25 / red 30, roll 15 / 20); the old single
        // value is gone
        feed(t, attitude(10, 20));
        assertTrue(w.now(t, MonoClock.ms()).isEmpty(), "roll 10, pitch 20: green");
        feed(t, attitude(16, 5));
        List<RoverWarnings.Warning> l = w.now(t, MonoClock.ms());
        assertEquals(List.of("TILT"), texts(l), "roll 16: amber");
        assertEquals(RoverWarnings.Level.WARN, l.get(0).level());
        assertFalse(l.get(0).blink());
        feed(t, attitude(5, 26));
        assertEquals(RoverWarnings.Level.WARN, w.now(t, MonoClock.ms()).get(0).level(), "pitch 26: amber");
        feed(t, attitude(5, -31));
        l = w.now(t, MonoClock.ms());
        assertEquals(RoverWarnings.Level.ALARM, l.get(0).level(), "pitch 31 (nose down): red");
        assertTrue(l.get(0).blink(), "and blinking");
        feed(t, attitude(21, 0));
        assertEquals(RoverWarnings.Level.ALARM, w.now(t, MonoClock.ms()).get(0).level(), "roll 21: red");
        w.tilt(new de.droiddrone.pc.rover.RoverSettings.Tilt(40, 50, 30, 40));
        assertTrue(w.now(t, MonoClock.ms()).isEmpty(), "the thresholds are settings");
        w.tilt(null);
        assertFalse(w.now(t, MonoClock.ms()).isEmpty());
        long later = MonoClock.ms() + RoverWarnings.FRESH_MS + 1;
        w.telemetryClock = () -> later;
        assertTrue(w.now(t, MonoClock.ms()).isEmpty(), "an old attitude says nothing");
    }

    @Test
    void noGpsWithoutAThreeDFix() throws IOException {
        feed(t, mode(false));
        assertEquals(List.of("NO GPS"), texts(w.now(t, MonoClock.ms())), "no GPS record at all");
        feed(t, gps(2));
        assertEquals(List.of("NO GPS"), texts(w.now(t, MonoClock.ms())), "2D only");
        feed(t, gps(3));
        assertTrue(w.now(t, MonoClock.ms()).isEmpty());
        feed(t, gps(1));
        assertEquals(List.of("NO GPS"), texts(w.now(t, MonoClock.ms())));
    }

    @Test
    void theyStopNothingAndSendNothing() throws IOException {
        DriveModeTest.ModePort port = new DriveModeTest.ModePort();
        new DriveInput(port, DriveInput.Layout.DEFAULT, () -> 0L, 1); // a drive beside it, as in the app
        long t0 = 4_000_000;
        feed(t, mode(true), attitude(40, 0), gps(0));
        pack(11_000, t0, 5000);
        assertTrue(port.sets.isEmpty());
        assertEquals(0, port.stops);
        assertTrue(port.asked.isEmpty());
    }
}
