package de.droiddrone.pc.setup.ardu;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-12-01 (Q-86, F-190, the pilot: "bycal"): RESTORE and the gyro offsets. The board measures them at every start
 * while INS_GYRO_CAL is 1 (ArduPilot's default) - an old backup's would be put back over them for nothing, so they are
 * kept; with INS_GYRO_CAL 0 they are a stored calibration and restored. Before, they were always kept. A made-up
 * ArduPilot.
 */
class ArduRestoreGyroTest {
    private FakeArduPilot fake;
    private MavSession fc;

    @AfterEach
    void close() {
        if (fc != null) fc.close();
    }

    /** A board with its gyro offsets as measured now, and INS_GYRO_CAL as given. */
    private void open(float gyroCal) throws Exception {
        fake = new FakeArduPilot();
        fake.params.put("INS_GYRO_CAL", gyroCal);
        fake.params.put("INS_GYROFFS_X", 0.0213f);
        fake.params.put("INS_GYR2OFFS_Z", -0.0121f);
        fake.params.put("BARO1_GND_PRESS", 101327.32f);
        fc = new MavSession(fake);
        assertTrue(fc.awaitHeartbeat(3000), "the FC's heartbeat");
        Thread.sleep(150);
    }

    /** A backup of the board with other gyro offsets, a ground pressure and RTL_ALT, and INS_GYRO_CAL as given (null: none). */
    private Path backup(Path dir, Float gyroCal) throws Exception {
        Map<String, Float> b = new LinkedHashMap<>(fc.readAllParams(10_000));
        if (gyroCal == null) b.remove("INS_GYRO_CAL");
        else b.put("INS_GYRO_CAL", gyroCal);
        b.put("INS_GYROFFS_X", 0.0105f);
        b.put("INS_GYR2OFFS_Z", 0.0042f);
        b.put("BARO1_GND_PRESS", 100128.05f);
        b.put("RTL_ALT", 1200f);
        Path f = dir.resolve("ArduPilot sysid 1 2026-11-30 10-00-00.param");
        ParamFile.write(f, b, "DRAUPNE Link backup before setup");
        return f;
    }

    @Test
    void measuredAtEachStartTheBoardsOwnAreKept(@TempDir Path dir) throws Exception {
        open(1f);
        List<String> log = new CopyOnWriteArrayList<>();
        ArduSetupWriter.Result r = new ArduSetupWriter(fc, log::add).restore(backup(dir, 1f));
        assertTrue(r.ok(), r.failure());
        assertEquals(0.0213f, fake.params.get("INS_GYROFFS_X"), "INS_GYRO_CAL 1: the board's own, kept");
        assertEquals(-0.0121f, fake.params.get("INS_GYR2OFFS_Z"));
        assertTrue(r.kept().containsAll(List.of("INS_GYROFFS_X", "INS_GYR2OFFS_Z", "BARO1_GND_PRESS")), r.kept().toString());
        assertEquals(1200f, fake.params.get("RTL_ALT"));
    }

    @Test
    void aStoredCalibrationIsRestored(@TempDir Path dir) throws Exception {
        open(0f);
        ArduSetupWriter.Result r = new ArduSetupWriter(fc, null).restore(backup(dir, 0f));
        assertTrue(r.ok(), r.failure());
        assertEquals(0.0105f, fake.params.get("INS_GYROFFS_X"), "INS_GYRO_CAL 0: restored");
        assertEquals(0.0042f, fake.params.get("INS_GYR2OFFS_Z"));
        assertTrue(r.written().containsAll(List.of("INS_GYROFFS_X", "INS_GYR2OFFS_Z")), r.written().toString());
        assertEquals(List.of("BARO1_GND_PRESS"), r.kept(), "the ground pressure is still the board's own");
    }

    @Test
    void itIsInsGyroCalAsTheRestoreLeavesIt(@TempDir Path dir) throws Exception {
        open(1f); // measured at each start now - the backup is of a board that had them stored
        ArduSetupWriter.Result r = new ArduSetupWriter(fc, null).restore(backup(dir, 0f));
        assertTrue(r.ok(), r.failure());
        assertEquals(0f, fake.params.get("INS_GYRO_CAL"), "restored too");
        assertEquals(0.0105f, fake.params.get("INS_GYROFFS_X"), "stored from now on: the backup's");
        fc.close();
        open(0f); // stored now - the backup of a board that measured them
        r = new ArduSetupWriter(fc, null).restore(backup(dir, 1f));
        assertTrue(r.ok(), r.failure());
        assertEquals(1f, fake.params.get("INS_GYRO_CAL"));
        assertEquals(0.0213f, fake.params.get("INS_GYROFFS_X"), "measured from the next start: kept");
        fc.close();
        open(0f); // a backup without INS_GYRO_CAL: the board's own says
        r = new ArduSetupWriter(fc, null).restore(backup(dir, null));
        assertTrue(r.ok(), r.failure());
        assertEquals(0.0105f, fake.params.get("INS_GYROFFS_X"));
    }

    @Test
    void theRuleAlone() {
        assertTrue(ArduSetupWriter.keptOnRestore("INS_GYROFFS_Y", true));
        assertFalse(ArduSetupWriter.keptOnRestore("INS_GYROFFS_Y", false));
        assertFalse(ArduSetupWriter.keptOnRestore("INS_GYR3OFFS_X", false));
        assertTrue(ArduSetupWriter.keptOnRestore("BARO1_GND_PRESS", false), "the rest of the board's own, kept either way");
        assertTrue(ArduSetupWriter.keptOnRestore("INS_GYR2_ID", false));
        assertFalse(ArduSetupWriter.keptOnRestore("RTL_ALT", true));
        assertTrue(ArduSetupWriter.gyroCalAtStart(Map.of(), Map.of()), "not known: ArduPilot's default 1");
        assertFalse(ArduSetupWriter.gyroCalAtStart(Map.of("INS_GYRO_CAL", 0f), Map.of("INS_GYRO_CAL", 1f)));
        assertTrue(ArduSetupWriter.gyroCalAtStart(Map.of("INS_GYRO_CAL", 0f), Map.of()), "a board without it: not written, its default");
    }
}
