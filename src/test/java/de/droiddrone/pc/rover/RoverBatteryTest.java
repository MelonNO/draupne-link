package de.droiddrone.pc.rover;

import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.MonoClock;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 7, the pilot: "make the battery cell count be a adjustable value. Show the per cell count in the top left and
 * also show a battery % meter. &lt;3V is 0% &gt;4.1 is 100%". A rover's cell count is set per rover by its name (1 - 14,
 * 4 when not set) and is THE count - no guess from the voltage; volts per cell = pack / cells; the meter is a straight
 * line from 3.00 V (0 %) to 4.10 V (100 %); an old or missing voltage is "--", never 0 %. The LOW / CRITICAL warnings
 * keep their limits per cell and use this count.
 */
class RoverBatteryTest {
    @Test
    void thePercentRuleAndItsEdges() {
        assertEquals(0, RoverBattery.percent(2.99), "under 3.00 V: 0 %");
        assertEquals(0, RoverBattery.percent(3.00), "3.00 V: 0 %");
        assertEquals(50, RoverBattery.percent(3.55), "half way: 50 %");
        assertEquals(100, RoverBattery.percent(4.10), "4.10 V: 100 %");
        assertEquals(100, RoverBattery.percent(4.11), "over 4.10 V: 100 %");
        assertEquals(79, RoverBattery.percent(3.87), "straight between: (3.87 - 3.00) / 1.10");
        assertEquals(1, RoverBattery.percent(3.011));
        assertEquals(-1, RoverBattery.percent(Double.NaN), "unknown: no figure");
    }

    @Test
    void theCellCountIsPerRoverByItsName() {
        Map<String, String> file = new HashMap<>();
        assertEquals(4, RoverBattery.cells(file::get, "RoverAlpha"), "never set: 4");
        file.putAll(RoverBattery.setting("RoverAlpha", 6));
        assertEquals("6", file.get("rover.battery.RoverAlpha.cells"), "kept in this PC's settings by its name");
        assertEquals(6, RoverBattery.cells(file::get, "RoverAlpha"));
        assertEquals(4, RoverBattery.cells(file::get, "RoverBravo"), "another rover: its own (the default)");
        file.putAll(RoverBattery.setting("RoverBravo", 14));
        assertEquals(14, RoverBattery.cells(file::get, "RoverBravo"));
        assertEquals(6, RoverBattery.cells(file::get, "RoverAlpha"), "RoverAlpha's untouched");
        assertEquals("1", RoverBattery.setting("RoverAlpha", 0).get(RoverBattery.key("RoverAlpha")), "1 - 14 only");
        assertEquals("14", RoverBattery.setting("RoverAlpha", 20).get(RoverBattery.key("RoverAlpha")));
        file.put(RoverBattery.key("RoverCharlie"), "six");
        assertEquals(4, RoverBattery.cells(file::get, "RoverCharlie"), "a broken line: the default");
        file.put(RoverBattery.key("RoverCharlie"), " 30 ");
        assertEquals(14, RoverBattery.cells(file::get, "RoverCharlie"), "a number out of range: brought in");
        assertEquals(4, RoverBattery.cells(file::get, null), "no rover named: the default");
    }

    final FcTelemetry t = new FcTelemetry();

    @Test
    void voltsPerCellAndTheMeterFromTheTelemetry() throws IOException {
        assertSame(RoverBattery.Reading.NONE, RoverBattery.read(t, 4, false, MonoClock.ms()), "no battery record yet");
        RoverWarningsTest.feed(t, RoverWarningsTest.sysStatus(15_480));
        RoverBattery.Reading r = RoverBattery.read(t, 4, false, MonoClock.ms());
        assertEquals(3.87, r.cellVolts(), 1e-9, "pack / cells");
        assertFalse(r.stale());
        assertEquals("3.87V", r.voltsText());
        assertEquals(79, r.percent());
        assertEquals("79%", r.percentText());
        assertEquals("2.58V", RoverBattery.read(t, 6, false, MonoClock.ms()).voltsText(), "the count set is the count used");
        assertEquals("0%", RoverBattery.read(t, 6, false, MonoClock.ms()).percentText(), "a real empty pack is 0 %");
        assertSame(RoverBattery.Reading.NONE, RoverBattery.read(t, 0, false, MonoClock.ms()), "no count: no reading");
        RoverWarningsTest.feed(t, RoverWarningsTest.sysStatus(500)); // the Pixhawk on USB, no pack
        assertEquals("--%", RoverBattery.read(t, 4, false, MonoClock.ms()).percentText(), "no pack: --, not 0 %");
        assertEquals("-.--V", RoverBattery.read(t, 4, false, MonoClock.ms()).voltsText());
    }

    @Test
    void anOldOrMissingVoltageIsDashesNeverZero() throws IOException {
        assertEquals("--%", RoverBattery.Reading.NONE.percentText());
        assertEquals("-.--V", RoverBattery.Reading.NONE.voltsText());
        assertTrue(RoverBattery.Reading.NONE.stale());
        RoverWarningsTest.feed(t, RoverWarningsTest.sysStatus(15_480));
        long now = MonoClock.ms();
        assertFalse(RoverBattery.read(t, 4, false, now + RoverBattery.STALE_MS).stale(), "2 s: still fresh");
        RoverBattery.Reading old = RoverBattery.read(t, 4, false, now + RoverBattery.STALE_MS + 1);
        assertTrue(old.stale(), "nothing from the flight controller for over 2 s");
        assertEquals(-1, old.percent());
        assertEquals("--%", old.percentText(), "the meter: --");
        assertEquals("3.87V", old.voltsText(), "the last figure, drawn as stale");
        RoverBattery.Reading lost = RoverBattery.read(t, 4, true, now);
        assertTrue(lost.stale(), "the flight controller lost");
        assertEquals("--%", lost.percentText());
        RoverWarningsTest.feed(t, RoverWarningsTest.sysStatus(11_000)); // empty: 2.75 V a cell, fresh
        assertEquals("0%", RoverBattery.read(t, 4, false, MonoClock.ms()).percentText(), "0 % is said only for a real empty pack");
        assertEquals("--%", RoverBattery.read(t, 4, false, MonoClock.ms() + RoverBattery.STALE_MS + 1).percentText());
    }

    // ------------------------------------------------------------------ the warnings use this count

    final RoverWarnings w = new RoverWarnings();

    List<String> pack(int mv, long start, long ms) throws IOException {
        List<RoverWarnings.Warning> last = null;
        for (long at = start; at <= start + ms; at += 100) {
            RoverWarningsTest.feed(t, RoverWarningsTest.sysStatus(mv));
            last = w.now(t, at);
        }
        return RoverWarningsTest.texts(last);
    }

    @Test
    void theWarningsUseTheCountSetNoGuess() throws IOException {
        long t0 = 1_000_000;
        w.cellCount(6);
        pack(22_000, t0, 100);
        assertEquals(6, w.cells(), "the count set, at once (no steady wait, no guess)");
        assertEquals(List.of("BATTERY LOW"), pack(19_000, t0 + 200, 2500), "6S: 3.17 V a cell is LOW after 2 s");
        assertEquals(List.of("BATTERY CRITICAL"), pack(17_800, t0 + 2800, 2500), "2.97 V a cell: CRITICAL");
        w.cellCount(4);
        assertTrue(pack(22_000, t0 + 5400, 2500).isEmpty(), "set to 4: a 22 V pack is 5.5 V a cell - no re-count from the voltage");
        assertEquals(4, w.cells());
        assertEquals(List.of("BATTERY LOW"), pack(12_700, t0 + 8000, 2500), "4S: 3.175 V a cell is LOW");
        w.cellCount(1);
        assertTrue(pack(3_900, t0 + 10_600, 2500).isEmpty(), "a 1S pack under the old 9 V 'unplugged': read, fine at 3.9 V");
        assertEquals(1, w.cells());
        assertEquals(List.of("BATTERY LOW"), pack(3_150, t0 + 13_200, 2500), "and LOW at 3.15 V");
        assertTrue(pack(500, t0 + 15_800, 2500).isEmpty(), "no pack (0.5 V): no warning");
    }

    // ------------------------------------------------------------------ the connection's driving

    static RoverDriving driving(Map<String, String> settings) {
        DriveModeTest.ModePort port = new DriveModeTest.ModePort();
        GamepadInput.Source none = new GamepadInput.Source() {
            public List<Joystick.Info> pads() {
                return List.of();
            }

            public PadState read(Joystick.Info p) {
                return null;
            }

            public boolean isPad(Joystick.Info device) {
                return false;
            }
        };
        RoverDriving d = new RoverDriving(port, new DriveInput(port, DriveInput.Layout.DEFAULT, () -> 0L), new GamepadInput(none),
                () -> RoverDriving.Pick.AUTO, () -> 0L);
        d.settings(new RoverSettings(settings::get, settings::putAll));
        return d;
    }

    @Test
    void theConnectionsDrivingTakesItsRoversCountByName() {
        Map<String, String> file = new HashMap<>(RoverBattery.setting("RoverAlpha", 6));
        RoverDriving d = driving(file);
        assertEquals(4, d.cells(), "no name yet: the default");
        d.name("RoverAlpha");
        assertEquals("RoverAlpha", d.name());
        assertEquals(6, d.cells(), "its own count");
        assertEquals(6, d.warnings().cellCount(), "and the warnings use it");
        file.putAll(RoverBattery.setting("RoverAlpha", 8)); // the ROVER menu while connected: in force at once
        assertEquals(8, d.cells());
        assertEquals(8, d.warnings().cellCount());
        d.name("RoverBravo");
        assertEquals(4, d.warnings().cellCount(), "a rover never set: 4 - never a guess");
    }

    /** DEMO's rovers (VirtualRover, a 4S Li-ion pack) are never set: the default count fits their pack. */
    @Test
    void demoRoversHaveACountThatFitsTheirPack() {
        assertEquals(RoverBattery.DEFAULT_CELLS, new de.droiddrone.rover.pi.virt.VirtualRover.Options().fc.cells);
    }
}
