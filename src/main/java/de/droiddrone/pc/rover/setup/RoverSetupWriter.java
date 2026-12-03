package de.droiddrone.pc.rover.setup;

import de.droiddrone.pc.setup.ardu.ArduPlan;
import de.droiddrone.pc.setup.ardu.MavSession;
import de.droiddrone.pc.setup.ardu.ParamFile;
import de.droiddrone.rover.RoverRules;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The rover setup's one way of writing its Pixhawk, as the drones' ArduSetupWriter: the whole parameter list read and
 * saved as a backup (.param) BEFORE anything is written, then each change of the plan the owner confirmed written one at
 * a time and read back, a stop at the first that doesn't read back as written. Only an ArduRover (its heartbeat says a
 * ground vehicle) and only disarmed - the drones' writer refuses a rover, this one refuses anything else.
 * <p>
 * A setting an enable shows (the network, the Pi's line, the gimbal) that still doesn't show once the enable is
 * written is not a failure here: some show only after a restart. It is kept as {@link Result#waiting()} - RESTART
 * PIXHAWK, then the plan again. Runs on the caller's worker thread, never Swing's.
 */
public final class RoverSetupWriter {
    static final long PARAM_TIMEOUT_MS = 1500;
    public static final String NOT_A_ROVER = "Not ArduRover: this setup is for rovers. Nothing written.";
    public static final String ARMED = "The rover is armed, or hasn't said: setup only disarmed, wheels off the ground.";

    /**
     * What a write did: the backup's file, the parameters written, the failure that stopped it (null: none), and those
     * an enable should have shown but didn't yet (a restart first).
     */
    public record Result(Path backup, List<String> written, String failure, List<String> waiting) {
        public boolean ok() {
            return failure == null;
        }

        /** The Pixhawk must restart: a value it reads only at its start was written, or settings wait for one. */
        public boolean restartOwed() {
            return RoverPlan.restartFor(written) || !waiting.isEmpty();
        }
    }

    private final MavSession fc;
    private final Consumer<String> log;

    public RoverSetupWriter(MavSession fc, Consumer<String> log) {
        this.fc = fc;
        this.log = log == null ? s -> { } : log;
    }

    /** Refused (the reason) or null: an ArduRover, disarmed. */
    public static String refusal(MavSession fc) {
        if (fc.armed()) return ARMED;
        if (!isArduRover(fc)) return NOT_A_ROVER;
        return null;
    }

    /**
     * Its heartbeat says a ground vehicle AND ArduPilot: round 8 - PX4 set up as a rover says "ground rover" too, and is
     * no ArduRover (a factory Pixhawk 6X may come with PX4).
     */
    public static boolean isArduRover(MavSession fc) {
        return fc != null && RoverRules.isGround(fc.mavType()) && fc.autopilot() == BoardInfo.AUTOPILOT_ARDUPILOT;
    }

    /**
     * Backs up, then writes each change of the plan (missing ones skipped, shown ones looked for again) and reads it back.
     * @param backupDir where the backup goes (AppPaths.arduPilotBackupsDir(): the drones' backups beside them)
     */
    public Result write(List<ArduPlan.Change> plan, Path backupDir, LocalDateTime now) throws InterruptedException {
        String refused = refusal(fc);
        if (refused != null) return new Result(null, List.of(), refused, List.of());
        Map<String, Float> all;
        try {
            all = fc.readAllParams(30_000);
        } catch (IOException e) {
            return new Result(null, List.of(), "Couldn't read its parameters: " + e.getMessage(), List.of());
        }
        Path backup = ParamFile.backupName(backupDir, fc.fcSysId(), now);
        try {
            ParamFile.write(backup, all, "DRAUPNE Link backup before rover setup\nArduRover system id " + fc.fcSysId());
        } catch (IOException e) {
            return new Result(null, List.of(), "Couldn't save the backup, nothing written: " + e.getMessage(), List.of());
        }
        log.accept("Backup: " + backup.getFileName());
        List<String> written = new ArrayList<>(), waiting = new ArrayList<>();
        for (ArduPlan.Change c : plan) {
            if (!c.writable()) continue; // not on this board (the plan said NOT SET)
            if (c.missing()) { // shown by an enable written (or on) before it: looked for again now
                float have;
                try {
                    have = fc.readParam(c.name(), PARAM_TIMEOUT_MS);
                } catch (IOException e) {
                    have = Float.NaN;
                }
                if (Float.isNaN(have)) {
                    waiting.add(c.name());
                    continue;
                }
                if (ArduPlan.same(have, c.to())) continue;
            }
            String failure = writeOne(c.name(), c.to());
            if (failure != null) return new Result(backup, written, failure, waiting);
            written.add(c.name());
        }
        if (!waiting.isEmpty()) log.accept("After a restart: " + String.join(", ", waiting) + ".");
        return new Result(backup, written, null, waiting);
    }

    private String writeOne(String name, float to) throws InterruptedException {
        if (fc.armed()) return "The rover armed during setup: stopped before " + name + ".";
        try {
            float back = fc.setParam(name, to, PARAM_TIMEOUT_MS);
            if (!ArduPlan.same(back, to)) return name + " reads back " + RoverPlan.num(back) + ", not " + RoverPlan.num(to) + ": stopped.";
            log.accept(name + " = " + RoverPlan.num(back));
            return null;
        } catch (IOException e) {
            return name + ": " + e.getMessage() + " - stopped.";
        }
    }
}
