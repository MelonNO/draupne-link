package de.droiddrone.pc.setup.ardu;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Fleet PRD AP-7 / AS-2: Drone setup's one way of writing an ArduPilot flight controller - the same steps as for
 * Betaflight: the whole parameter list read, saved as a backup (.param) BEFORE anything is written, the plan the pilot
 * confirmed written one parameter at a time and each read back, a stop at the first that doesn't read back as
 * written. Refused while the flight controller says armed or hasn't said (a drone on the bench only). RESTORE writes
 * a backup back the same way. Runs on the caller's worker thread.
 */
public final class ArduSetupWriter {
    static final long PARAM_TIMEOUT_MS = 1500;

    /**
     * What a write did: the backup's file, the parameters written, and the failure that stopped it (null: none). kept
     * (RESTORE): the backup's values left as the board has them - its own ({@link #boardsOwn}).
     */
    public record Result(Path backup, List<String> written, String failure, List<String> kept) {
        public Result(Path backup, List<String> written, String failure) {
            this(backup, written, failure, List.of());
        }

        public boolean ok() {
            return failure == null;
        }
    }

    /**
     * 2026-11-26 (the lab's A1: RESTORE "BARO1_GND_PRESS reads back 101327.32, not 100128.05: stopped." after 17 of its
     * values): what ArduPilot measures, counts or finds itself - never a setting of the pilot's, so never written back.
     * Its ground pressure (measured at each start and while disarmed: a value written is measured over at once), the
     * IDs of the sensors it found (read only), its gyros' offsets (measured at each start), its counters (STAT_*), its
     * mission's item count and its parameter format (read only). A backup's old value of these stopped RESTORE, or was
     * meaningless on the board. The calibrations the pilot runs (accelerometer, compass, LEVEL) are settings: restored.
     */
    private static final java.util.regex.Pattern BOARDS_OWN = java.util.regex.Pattern.compile(
            "BARO\\d*_GND_PRESS|GND_ABS_PRESS\\d*" // the ground pressure (GND_ABS_PRESS: before Copter 4.0)
                    + "|BARO\\d*_DEVID|COMPASS_DEV_ID\\d*|INS\\d*_(?:ACC|GYR)\\d*_ID|ARSPD\\d*_DEVID" // the sensors found
                    + "|INS\\d*_GYR\\d*OFFS_[XYZ]" // measured at each start
                    + "|STAT_\\w+|MIS_TOTAL|FORMAT_VERSION|SYSID_SW_\\w+");

    /** A parameter ArduPilot sets itself (see {@link #BOARDS_OWN}): RESTORE leaves it as the board has it. */
    public static boolean boardsOwn(String name) {
        return name != null && BOARDS_OWN.matcher(name).matches();
    }

    /** 2026-12-01 (Q-86): a gyro's offsets (INS_GYROFFS_X, INS_GYR2OFFS_Z ...). */
    private static final java.util.regex.Pattern GYRO_OFFSETS = java.util.regex.Pattern.compile("INS\\d*_GYR\\d*OFFS_[XYZ]");

    /**
     * 2026-12-01 (Q-86, F-190, the pilot: "bycal"): RESTORE leaves this backup value as the board has it. The gyro offsets
     * are the board's own only while it measures them at each start (INS_GYRO_CAL 1, ArduPilot's default); with
     * INS_GYRO_CAL 0 they are a stored calibration, and restored.
     * @param gyroCalAtStart INS_GYRO_CAL is not 0 on the board after the restore
     */
    static boolean keptOnRestore(String name, boolean gyroCalAtStart) {
        if (!boardsOwn(name)) return false;
        return gyroCalAtStart || !GYRO_OFFSETS.matcher(name).matches();
    }

    /**
     * 2026-12-01 (Q-86): INS_GYRO_CAL as the board will have it after a restore - the backup's, which the restore writes
     * when the board has it, or the board's own - is not 0. Not known anywhere: ArduPilot's default 1.
     */
    static boolean gyroCalAtStart(Map<String, Float> backup, Map<String, Float> now) {
        Float cal = now.containsKey("INS_GYRO_CAL") && backup.containsKey("INS_GYRO_CAL") ? backup.get("INS_GYRO_CAL") : now.get("INS_GYRO_CAL");
        return cal == null || Math.round(cal) != 0;
    }

    private final MavSession fc;
    private final Consumer<String> log;

    /** Rover work: why a ground vehicle's setup is refused. */
    public static final String GROUND_REFUSED = "A rover: this setup is for drones. Nothing written.";

    public ArduSetupWriter(MavSession fc, Consumer<String> log) {
        this.fc = fc;
        this.log = log == null ? s -> { } : log;
    }

    /**
     * Backs up, then writes each change of the plan (missing parameters skipped) and reads it back.
     * @param backupDir where the backup goes (AppPaths.arduPilotBackupsDir())
     */
    public Result write(List<ArduPlan.Change> plan, Path backupDir, java.time.LocalDateTime now) throws InterruptedException {
        if (fc.armed()) return new Result(null, List.of(), "The drone is armed, or hasn't said: setup only on the bench, disarmed.");
        // rover work (2026-12-01): this plan is a copter's (Copter's mode numbers on the mode switch, its speeds, its
        // failsafes) - nothing of it is written to a rover or a boat
        if (de.droiddrone.rover.RoverRules.isGround(fc.mavType())) return new Result(null, List.of(), GROUND_REFUSED);
        Map<String, Float> all;
        try {
            all = fc.readAllParams(30_000);
        } catch (IOException e) {
            return new Result(null, List.of(), "Couldn't read its parameters: " + e.getMessage());
        }
        Path backup = ParamFile.backupName(backupDir, fc.fcSysId(), now);
        try {
            ParamFile.write(backup, all, "DRAUPNE Link backup before setup\nArduPilot system id " + fc.fcSysId());
        } catch (IOException e) {
            return new Result(null, List.of(), "Couldn't save the backup, nothing written: " + e.getMessage());
        }
        log.accept("Backup: " + backup.getFileName());
        List<String> written = new ArrayList<>();
        for (ArduPlan.Change c : plan) {
            if (!c.writable()) continue; // the other version's name, or not on this board (the plan said NOT SET)
            if (c.missing()) { // shown by an enable written (or on) before it: looked for again now
                float have;
                try {
                    have = fc.readParam(c.name(), PARAM_TIMEOUT_MS);
                } catch (IOException e) {
                    have = Float.NaN;
                }
                if (Float.isNaN(have)) return new Result(backup, written, c.name() + " didn't show with " + c.shownBy() + " on: stopped.");
                if (ArduPlan.same(have, c.to())) continue;
            }
            String failure = writeOne(c.name(), c.to());
            if (failure != null) return new Result(backup, written, failure);
            written.add(c.name());
        }
        return new Result(backup, written, null);
    }

    /**
     * RESTORE: every parameter of a backup that differs from the FC's now, written and read back - but the board's own
     * ({@link #boardsOwn}), left as it has them and said so (2026-11-26).
     */
    public Result restore(Path backupFile) throws InterruptedException {
        if (fc.armed()) return new Result(null, List.of(), "The drone is armed, or hasn't said: restore only on the bench, disarmed.");
        Map<String, Float> want, now;
        try {
            want = ParamFile.read(backupFile);
            now = fc.readAllParams(30_000);
        } catch (IOException e) {
            return new Result(null, List.of(), "Couldn't read: " + e.getMessage());
        }
        return restore(backupFile, want, now);
    }

    /**
     * 2026-12-01 (Q-82, F-180): Drone setup's RESTORE BACKUP - the board as it is now saved first (as before every
     * CONFIRM: a restore is undone by restoring that one), then {@link #restore(Path)}.
     * @param backupDir where the board's backup goes (AppPaths.arduPilotBackupsDir())
     */
    public Result restore(Path backupFile, Path backupDir, java.time.LocalDateTime when) throws InterruptedException {
        if (fc.armed()) return new Result(null, List.of(), "The drone is armed, or hasn't said: restore only on the bench, disarmed.");
        Map<String, Float> want, now;
        try {
            want = ParamFile.read(backupFile);
            now = fc.readAllParams(30_000);
        } catch (IOException e) {
            return new Result(null, List.of(), "Couldn't read: " + e.getMessage());
        }
        Path before = ParamFile.backupName(backupDir, fc.fcSysId(), when);
        try {
            ParamFile.write(before, now, "DRAUPNE Link backup before restore\nArduPilot system id " + fc.fcSysId());
        } catch (IOException e) {
            return new Result(null, List.of(), "Couldn't save the backup, nothing written: " + e.getMessage());
        }
        log.accept("Backup: " + before.getFileName());
        return restore(backupFile, want, now);
    }

    private Result restore(Path backupFile, Map<String, Float> want, Map<String, Float> now) throws InterruptedException {
        List<String> written = new ArrayList<>(), kept = new ArrayList<>();
        boolean gyroCal = gyroCalAtStart(want, now); // 2026-12-01 (Q-86): the gyro offsets restored only with INS_GYRO_CAL 0
        for (Map.Entry<String, Float> e : want.entrySet()) {
            Float have = now.get(e.getKey());
            if (have == null || ArduPlan.same(have, e.getValue())) continue; // a parameter this firmware lacks is left out
            if (keptOnRestore(e.getKey(), gyroCal)) {
                kept.add(e.getKey());
                continue;
            }
            String failure = writeOne(e.getKey(), e.getValue());
            if (failure != null) return new Result(backupFile, written, failure, kept);
            written.add(e.getKey());
        }
        if (!kept.isEmpty()) log.accept("Kept as the board has them (it measures or counts them itself): " + String.join(", ", kept) + ".");
        return new Result(backupFile, written, null, kept);
    }

    private String writeOne(String name, float to) throws InterruptedException {
        if (fc.armed()) return "The drone armed during setup: stopped before " + name + ".";
        try {
            float back = fc.setParam(name, to, PARAM_TIMEOUT_MS);
            if (!ArduPlan.same(back, to)) return name + " reads back " + ArduPlan.num(back) + ", not " + ArduPlan.num(to) + ": stopped.";
            log.accept(name + " = " + ArduPlan.num(back));
            return null;
        } catch (IOException e) {
            return name + ": " + e.getMessage() + " - stopped.";
        }
    }
}
