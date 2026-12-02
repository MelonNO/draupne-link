package de.droiddrone.bench.ui;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_global_position_int;
import com.MAVLink.common.msg_servo_output_raw;
import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Census;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.AppPaths;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.setup.ardu.ArduPlan;
import de.droiddrone.pc.setup.ardu.ArduSetupWriter;
import de.droiddrone.pc.setup.ardu.ArduTools;
import de.droiddrone.pc.setup.ardu.ArduUsb;
import de.droiddrone.pc.setup.ardu.ParamFile;
import de.droiddrone.pc.sitl.ArduSitl;
import de.droiddrone.pc.sitl.SitlOnUsb;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JSpinner;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.Window;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A1, A2 (2026-11-26, SITL flights pressing the buttons; T7 of the test plan): SETUP &gt; ARDUPILOT DRONE SETUP walked
 * with its own controls in the sealed app against real ArduPilot Copter - one SITL board ({@link SitlOnUsb}, a fresh
 * eeprom, an instance of its own, never the lab's 60 - 69) plugged in as the bench's USB flight controller: the bench's
 * FakeUsb lists the made-up port {@link #PORT}, and ArduUsb (the app's way of finding an ArduPilot board on USB, the
 * board speaking first) opens it as a TCP connection of its own to SITL's SERIAL1. Between them only a tap that reads
 * both ways, so what ArduPilot answered the app is held against what the app then says. The bench reads ArduPilot's own
 * word through a MAVLink session of its own on SITL's console (SERIAL0), never the app's. No phone, no flight: Drone
 * setup on a bench, props off.
 * <p>
 * Things the plan asked that the app does not offer (said in the film, checked as far as they go): the ArduPilot pages
 * have no RESTORE (ArduSetupWriter.restore, "RESTORE writes a backup back the same way", has no caller in the app) and
 * no CANCEL for ACCELEROMETER or COMPASS. A1 restores with the app's own ArduSetupWriter.restore over the bench's
 * session, as a ground station loading the .param file would; A2's accelerometer calibration ends by ArduPilot's own
 * refusal (a SITL drone can't be turned, so its positions are one), its compass calibration is cancelled by the bench's
 * session (MAV_CMD_DO_CANCEL_MAG_CAL, as Mission Planner would).
 * <p>
 * Each runs alone, in the lab lane (SITL's ports and CPU), under 10 min, BENCH_MODE quiet:
 * {@code gradlew benchLab --tests "*ArduSetupSitlScenario.confirmReadBackRestore"} and
 * {@code gradlew benchLab --tests "*ArduSetupSitlScenario.calibrateMotorsArmTest"}.
 */
@Tag("lab")
class ArduSetupSitlScenario {
    /** The made-up USB port SITL is on. */
    static final String PORT = "COMSITL";
    static final String WIZARD = "ArduPilot drone setup";

    /** A1's presses (flight-controls.tsv's ids): all with ArduPilot disarmed (its own word: the census asks it). */
    static final List<String> PRESSES_A1 = List.of("setup.ardupilot @ground", "ardu.search-again @ground", "bf.confirm @ground",
            "ardu.restart-board @ground");
    /** A2's presses; each motor letter and DONE - IT IS SO by its own words (one inventory row has all four letters). */
    static final List<String> PRESSES_A2 = List.of("setup.ardupilot @ground", "bf.confirm @ground", "ardu.level @ground",
            "ardu.accelerometer @ground", "WizardDialog\tDONE - IT IS SO @ground", "ardu.compass @ground", "ardu.restart-board @ground",
            "ardu.motors @ground",
            "WizardDialog\tA @ground", "WizardDialog\tB @ground", "WizardDialog\tC @ground", "WizardDialog\tD @ground",
            "ardu.arm-test @ground");

    /**
     * Today's values (2026-11-25, T2 / WEDGE, Q-30, Q-47, Q-57, F-154) as numbers of their own here, not the app's
     * constants: the avoidance at 10 m / 8 m (2026-12-01, Q-111; before, 8 / 8), warned at 16 m / 16 m, 5 s ahead, flying on after a stop; the phone app
     * stopped: RTL in every mode; RTL straight up.
     */
    static final Map<String, Float> TODAY = todays();

    private static Map<String, Float> todays() {
        Map<String, Float> m = new LinkedHashMap<>();
        m.put("AVD_F_DIST_XY", 10f); // 2026-12-01 (Q-111): 2 m outside the protection sideways. Before, 8
        m.put("AVD_F_DIST_Z", 8f);
        m.put("AVD_W_DIST_XY", 16f);
        m.put("AVD_W_DIST_Z", 16f);
        m.put("AVD_F_TIME", 5f);
        m.put("AVD_F_RCVRY", 1f);
        m.put("FS_OPTIONS", 0f);
        m.put("RTL_CONE_SLOPE", 0f);
        return m;
    }

    /** ArduPilot's quad X (SITL's quad): the letters' outputs - A front right 1, B rear right 4, C rear left 2, D front left 3. */
    static final int[] MOTOR_OUTPUT = {1, 4, 2, 3};
    /** A motor counts as risen this far over where it was (us); a test spins at 5 %, 50 us over the bottom. */
    static final int RISE_US = 20;
    /** The others may move this much (us) while one is tested. */
    static final int STILL_US = 10;
    /** A motor test lasts 1 s (ArduTools.motorTest): risen at most this long (ms). */
    static final long SPIN_MS = 1500;
    /** How long each motor press is watched (ms). */
    static final long MOTOR_WATCH_MS = 4000;
    /** ARM TEST on the bench: never this high over home (m). */
    static final double GROUND_M = 0.5;

    private SitlOnUsb board;
    private Exception boardFailed;

    /** The app sealed as ever; SITL may start (ArduCopter.elf) and write its own folder (its eeprom, its logs). */
    private AppRig.Plan withBoard(String name) {
        if (!ArduSitl.installed()) throw new AssertionError("ArduPilot SITL is not installed (" + ArduSitl.ENV + "): the lab lane has it");
        return AppRig.scenario(name).programs("ArduCopter.elf").writable(SitlOnUsb.writes()).before(user -> {
            try {
                board = SitlOnUsb.start();
            } catch (Exception e) {
                boardFailed = e; // said by the scene itself: the rig still ends as it should
            }
        });
    }

    /** The board ready and plugged in: the census told whether ArduPilot is armed, the port on the bench's USB, ArduUsb's wire to it. */
    private void plugIn(AppRig rig) throws Exception {
        if (boardFailed != null) throw boardFailed;
        Census.lab(board::armed);
        rig.film.remark("ArduPilot SITL instance " + board.instance() + ", a fresh eeprom. The bench's console: TCP " + board.consolePort()
                + " (SERIAL0). The app's USB: " + PORT + " = TCP " + board.usbPort() + " (SERIAL1), through ArduUsb; FakeUsb lists the port.");
        board.awaitReady(120_000);
        rig.usb.plug(PORT, "ArduPilot SITL (MAVLink)", () -> {
            throw new java.io.UncheckedIOException(new java.io.IOException(PORT + " speaks MAVLink (ArduUsb), not Betaflight's MSP"));
        });
        ArduUsb.use(p -> PORT.equals(p.systemName()) ? board.usbWire() : SitlOnUsb.nothing());
        rig.film.remark("SITL ready: 3D fix, position known. ArduPilot says: " + board.lastTexts(6));
    }

    private void unplug() {
        ArduUsb.use(null);
        Census.lab(null);
        if (board != null) board.close();
        board = null;
    }

    // ------------------------------------------------------------------ A1

    /**
     * A1 (T7): CONFIRM, read back, restore. A fresh SITL board read twice by the bench (its starting values; what moves
     * by itself kept apart). SETUP &gt; ARDUPILOT DRONE SETUP: FIND finds it on {@link #PORT} with its own system id, and
     * again after Search again (a new USB connection). SETTINGS: its plan is Drone setup's own (ArduPlan) for the page's
     * choices; CONFIRM. PORTS: the drone-to-drone radio on a free SERIAL (never SERIAL1, the app's); CONFIRM. FRAME AND
     * TUNING: the page's own choice (Betaflight X); CONFIRM. Read back on the bench's own session: every change of the
     * three plans, and today's values written as numbers here (AVD 10 / 8 / 16 / 16 - Q-111, AVD_F_TIME 5, AVD_F_RCVRY 1,
     * FS_OPTIONS 0, RTL_CONE_SLOPE 0). RESTART BOARD: ArduPilot takes it (its answer on the app's USB), restarts (the
     * bench's console connected again), the app finds it again by itself, and every value is still there. Close. The
     * backup of the first CONFIRM is in the sandbox's Documents and holds the starting values; it is written back with
     * the app's own RESTORE code (no button offers it; the board's own values - its ground pressure, counters, sensor IDs
     * - kept as it has them) and, restarted, every parameter is SITL's starting value again. The app never opened the
     * board as a Betaflight one.
     */
    @Test
    void confirmReadBackRestore() throws Exception {
        try {
            withBoard("ardu-setup-confirm").run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                plugIn(rig);
                Map<String, Float> start = board.params();
                Ui.pause(3000);
                Set<String> moving = new TreeSet<>(names(differ(start, board.params(), Set.of())));
                rig.film.remark("SITL's starting values: " + start.size() + " parameters, system id " + board.console().fcSysId()
                        + ". Moving by themselves (left out of the comparisons, as STAT_*): " + moving);

                // FIND, and Search again
                long openedAt = MonoClock.ms();
                Window wizard = openSetup(rig);
                pilot.until("the board found on " + PORT, 30_000, () -> labels(wizard).contains("ArduPilot on " + PORT));
                checkFound(rig, wizard, "FIND");
                int opens = board.usbOpens();
                ui.click(button(ui, wizard, "Search again"));
                pilot.until("the board found again by Search again", 30_000,
                        () -> board.usbOpens() > opens && labels(wizard).contains("ArduPilot on " + PORT));
                checkFound(rig, wizard, "Search again");
                rig.check(board.usbOpenNow() == 1, "Search again let the first USB connection go: " + board.usbOpenNow() + " open");

                // SETTINGS: Drone setup's plan for the page's own choices, CONFIRM
                next(ui, wizard, 5000);
                AbstractButton confirm = button(ui, wizard, "CONFIRM");
                ui.until("SETTINGS' plan (CONFIRM on)", 90_000, confirm::isEnabled);
                String settingsPlan = areas(wizard);
                int[] boxes = settingsBoxes(ui, wizard);
                ArduPlan.Choices choices = new ArduPlan.Choices(boxes[0], boxes[1], boxes[2], 1, 2, ArduPlan.DEFAULT_MODES.clone(), boxes[3],
                        ArduPlan.CRUISE_MS, ArduPlan.CLIMB_MS, ArduPlan.DESCENT_MS, true);
                List<ArduPlan.Change> settingsWant = ArduPlan.plan(choices, start);
                rig.film.remark("SETTINGS' boxes: FLEET ID " + boxes[0] + ", CELLS " + boxes[1] + ", PACK " + boxes[2] + " mAh, HOME HEIGHT " + boxes[3]
                        + " m. Its plan:\n" + settingsPlan);
                Set<String> shown = new TreeSet<>(), planned = new TreeSet<>();
                for (Line l : planLines(settingsPlan)) shown.add(l.name());
                for (ArduPlan.Change c : settingsWant) if (c.writable()) planned.add(c.name());
                rig.check(shown.equals(planned), "SETTINGS shows Drone setup's own plan (ArduPlan) for its choices, ARM on AUX1 and the modes on AUX2"
                        + " (this PC's radio has none of its own): shown but not planned " + minus(shown, planned) + ", planned but not shown " + minus(planned, shown));
                String settingsDone = confirmAndWait(rig, wizard, "SETTINGS");
                Matcher bm = Pattern.compile("Backup: (.+?\\.param)").matcher(settingsDone);
                String backupName = bm.find() ? bm.group(1) : null;
                rig.check(backupName != null, "SETTINGS names its backup: " + lastLines(settingsDone, 3));

                // PORTS: the radio on a free SERIAL, CONFIRM
                next(ui, wizard, 60_000);
                int radio = freeSerial(start);
                rig.film.remark("PORTS: the drone-to-drone radio on SERIAL" + radio + " (" + protocols(start) + ")");
                ui.choose(comboWith(ui, wizard, "None fitted"), "SERIAL" + radio);
                AbstractButton portsConfirm = button(ui, wizard, "CONFIRM");
                ui.until("PORTS' plan for SERIAL" + radio, 30_000, () -> portsConfirm.isEnabled() && areas(wizard).contains("SERIAL" + radio + "_PROTOCOL"));
                String portsPlan = areas(wizard);
                rig.film.remark("PORTS' plan:\n" + portsPlan);
                confirmAndWait(rig, wizard, "PORTS");

                // FRAME AND TUNING: the page's own choice, CONFIRM
                next(ui, wizard, 60_000);
                AbstractButton tuningConfirm = button(ui, wizard, "CONFIRM");
                ui.until("FRAME AND TUNING's plan", 30_000, () -> tuningConfirm.isEnabled() && areas(wizard).contains("FRAME_TYPE"));
                String tuningPlan = areas(wizard);
                rig.film.remark("FRAME AND TUNING's plan:\n" + tuningPlan);
                confirmAndWait(rig, wizard, "FRAME AND TUNING");

                // what the app wrote (its PARAM_SETs on the USB) is what its three plans showed, nothing else
                Set<String> planNames = new TreeSet<>();
                for (ArduPlan.Change c : settingsWant) if (c.writable()) planNames.add(c.name());
                for (String plan : List.of(portsPlan, tuningPlan)) for (Line l : planLines(plan)) planNames.add(l.name());
                Set<String> sent = new TreeSet<>();
                for (SitlOnUsb.Tap.Frame f : board.tap().since(openedAt)) if (f.paramSet()) sent.add(f.text());
                rig.check(!sent.isEmpty() && planNames.containsAll(sent), "the app wrote only what its three plans showed (" + sent.size()
                        + " parameters): written but not planned " + minus(sent, planNames));

                // read back on the bench's own session
                Map<String, Float> written = board.params();
                readBack(rig, "after the three CONFIRMs", written, settingsWant, settingsPlan, portsPlan, tuningPlan, radio);

                // RESTART BOARD
                int restarts = board.restarts(), opensBefore = board.usbOpens();
                long restartAt = MonoClock.ms();
                ui.click(button(ui, wizard, "RESTART BOARD"));
                pilot.until("the app's word after RESTART BOARD", 120_000, () -> {
                    String a = areas(wizard);
                    return a.contains("Back: the board answers again.") || a.contains("Not back yet") || a.contains("Restart:") || a.contains("no restart");
                });
                String afterRestart = areas(wizard);
                Integer rebootAck = board.tap().answer(restartAt, ArduTools.MAV_CMD_PREFLIGHT_REBOOT, null);
                rig.film.remark("RESTART BOARD: ArduPilot's answer on the app's USB " + rebootAck + "; the app: " + lastLines(afterRestart, 2)
                        + "; ArduPilot on the console: " + board.lastTexts(6));
                rig.check(rebootAck != null && rebootAck == 0, "RESTART BOARD: ArduPilot took the restart (COMMAND_ACK " + rebootAck + ")");
                pilot.until("ArduPilot's console back after the restart", 60_000, () -> board.restarts() > restarts);
                rig.check(afterRestart.contains("Back: the board answers again."), "the app found the board again by itself: " + lastLines(afterRestart, 2));
                rig.check(board.usbOpens() > opensBefore, "... through a new USB connection (" + opensBefore + " -> " + board.usbOpens() + ")");
                Map<String, Float> kept = board.params();
                readBack(rig, "after RESTART BOARD", kept, settingsWant, settingsPlan, portsPlan, tuningPlan, radio);

                // Close: the board let go
                ui.click(button(ui, wizard, "Close"));
                ui.until("the guide closed", 10_000, () -> !wizard.isShowing());
                pilot.until("the app let the board go", 10_000, () -> board.usbOpenNow() == 0);
                rig.check(rig.usb.opened().isEmpty(), "the app never opened the ArduPilot board as a Betaflight one (MSP): " + rig.usb.opened());
                List<String> missing = rig.census.missing(PRESSES_A1);
                rig.check(missing.isEmpty(), "every press of the scene made: missing " + missing);

                // the backup, and the app's own RESTORE (the bench's, after the last press)
                Path backup = backupName == null ? null : AppPaths.arduPilotBackupsDir().resolve(backupName);
                rig.check(backup != null && Files.isRegularFile(backup), "the backup is in the sandbox's Documents: " + backup);
                if (backup == null || !Files.isRegularFile(backup)) return;
                Map<String, Float> saved = ParamFile.read(backup);
                List<String> notStart = new ArrayList<>();
                for (String n : planNames) {
                    Float s = saved.get(n), v = start.get(n);
                    if (v != null && (s == null || !ArduPlan.same(s, v))) notStart.add(n + " " + s + " (start " + v + ")");
                }
                rig.check(!saved.isEmpty() && notStart.isEmpty(), "the backup (" + saved.size() + " parameters; SITL had " + start.size()
                        + ") holds SITL's starting value of every parameter the guide wrote: " + notStart);
                rig.film.remark("The ArduPilot pages offer no RESTORE: the backup " + backup.getFileName() + " is written back with the app's own "
                        + "ArduSetupWriter.restore over the bench's session, as a ground station loading the .param file would.");
                List<String> restoreLog = new CopyOnWriteArrayList<>();
                ArduSetupWriter.Result r = new ArduSetupWriter(board.console(), restoreLog::add).restore(backup);
                rig.film.remark("RESTORE: " + (r.ok() ? "ok" : "STOPPED: " + r.failure()) + ", " + r.written().size() + " written: " + r.written()
                        + "; kept as the board has them (its own): " + r.kept() + "; its log: " + restoreLog.stream().filter(l -> l.startsWith("Kept")).toList());
                rig.check(r.ok(), "RESTORE wrote the backup back, each read back: " + r.failure());
                // 2026-11-26 (lab-0200: ADSB_* "null -> 14.0" ...): a feature's own parameters come and go only at a start
                // (ADSB_TYPE, AVD_ENABLE, SERIAL5's MAVLink, TERRAIN_ENABLE) - restarted, as a ground station loading a
                // .param file says to, then compared
                board.restart(120_000);
                rig.film.remark("Restarted after RESTORE (on the bench's console): ArduPilot says " + board.lastTexts(4));
                Map<String, Float> back = board.params();
                List<String> notBack = differ(start, back, moving);
                rig.check(notBack.isEmpty(), "every parameter is SITL's starting value again after a restart (" + start.size()
                        + "; STAT_*, the board's own and the moving ones left out): " + notBack);
            });
        } finally {
            unplug();
        }
    }

    /** The board's line on FIND: on {@link #PORT}, with the system id ArduPilot says on the console. */
    private void checkFound(AppRig rig, Window wizard, String how) {
        Matcher m = Pattern.compile("ArduPilot on " + PORT + ", system id (\\d+)").matcher(labels(wizard));
        int said = m.find() ? Integer.parseInt(m.group(1)) : -1;
        int own = board.console().fcSysId();
        rig.check(said == own, how + ": the board found on " + PORT + " with ArduPilot's own system id " + own + " (the app: " + said + ")");
    }

    /**
     * Every change of SETTINGS' plan (ArduPlan for its choices), of PORTS' and FRAME AND TUNING's (their plans as shown),
     * and today's values, against what ArduPilot holds (the bench's session).
     */
    private void readBack(AppRig rig, String when, Map<String, Float> now, List<ArduPlan.Change> settingsWant, String settingsPlan,
                          String portsPlan, String tuningPlan, int radio) {
        List<String> wrong = new ArrayList<>(), notSet = new ArrayList<>();
        int held = 0;
        for (ArduPlan.Change c : settingsWant) {
            if (c.notSet()) {
                notSet.add(c.name());
                continue;
            }
            if (c.missing() && c.shownBy() == null) continue; // the other version's name: its twin is checked
            Float v = now.get(c.name());
            if (v == null || !ArduPlan.same(v, c.to())) wrong.add(c.name() + " " + v + ", planned " + c.to());
            else held++;
        }
        for (String plan : List.of(settingsPlan, portsPlan, tuningPlan)) {
            for (Line l : planLines(plan)) {
                Float v = now.get(l.name());
                float to = Float.parseFloat(l.to());
                if (v == null || Math.abs(v - to) > 0.006f) wrong.add(l.name() + " " + v + ", the page said -> " + l.to());
                else held++;
            }
        }
        rig.film.remark("Read back " + when + ": " + held + " planned values held; not set on this board (said NOT SET by the page): " + notSet);
        rig.check(wrong.isEmpty(), "read back " + when + ": every value of the three plans is on the board: " + wrong);
        List<String> today = new ArrayList<>();
        TODAY.forEach((n, v) -> {
            Float have = now.get(n);
            if (have == null || !ArduPlan.same(have, v)) today.add(n + " " + have + ", today's " + v);
        });
        rig.check(today.isEmpty(), "read back " + when + ": today's values (AVD 10 / 8 / 16 / 16, AVD_F_TIME 5, AVD_F_RCVRY 1, FS_OPTIONS 0," // Q-111
                + " RTL_CONE_SLOPE 0): " + today);
        Float proto = now.get("SERIAL" + radio + "_PROTOCOL"), frame = now.get("FRAME_TYPE");
        rig.check(proto != null && Math.round(proto) == 2, "read back " + when + ": the radio's SERIAL" + radio + " is MAVLink 2: " + proto);
        rig.check(frame != null && Math.round(frame) == 12, "read back " + when + ": FRAME_TYPE 12, Betaflight X (FRAME AND TUNING's choice): " + frame);
    }

    // ------------------------------------------------------------------ A2

    /**
     * A2: calibrate, motors, ARM TEST. SETTINGS written with CONFIRM (the ARM switch the bench check needs), PORTS as it
     * is, FRAME AND TUNING on ArduPilot X (SITL's quad's own motor order: nothing to change). CALIBRATE: LEVEL - ArduPilot
     * accepts it (its COMMAND_ACK on the app's USB) and the app says done. ACCELEROMETER - ArduPilot asks for a position,
     * the app shows the same words; DONE - IT IS SO for each position asked until ArduPilot ends it (a SITL drone can't
     * be turned: it refuses positions it can't tell apart) - the app's last word is ArduPilot's (done / failed). COMPASS -
     * the app says what ArduPilot answered; cancelled by the bench's session (the app has no CANCEL); the app claims no
     * result ArduPilot didn't send. RESTART BOARD (BACK to FRAME AND TUNING's): ArduPilot arms only after a restart once a
     * compass calibration was started (2026-11-26); the app finds the board again by itself. MOTORS: A - D one at a time,
     * SERVO_OUTPUT_RAW on the bench's session: only the pressed motor's output rises (A front right 1, B rear right 4, C rear left 2, D front left 3), for at most 1.5 s,
     * and the app's line is ArduPilot's answer. BENCH: the accelerometer calibrated the quick way on the bench's session
     * (as the SITL lab's drones are; the six-position one can't be done in SITL) and ArduPilot's pre-arm checks passed
     * (no calibration left running), then ARM TEST: ArduPilot armed and disarmed again by its own word, never above 0.5 m,
     * and the app says so. FINISH. The app never opened the board as a Betaflight one.
     */
    @Test
    void calibrateMotorsArmTest() throws Exception {
        try {
            withBoard("ardu-setup-calibrate").run(rig -> {
                Ui ui = rig.ui;
                Pilot pilot = new Pilot(rig);
                plugIn(rig);

                Window wizard = openSetup(rig);
                pilot.until("the board found on " + PORT, 30_000, () -> labels(wizard).contains("ArduPilot on " + PORT));
                checkFound(rig, wizard, "FIND");
                next(ui, wizard, 5000);
                AbstractButton confirm = button(ui, wizard, "CONFIRM");
                ui.until("SETTINGS' plan (CONFIRM on)", 90_000, confirm::isEnabled);
                confirmAndWait(rig, wizard, "SETTINGS");
                Float arm = board.params().get("RC5_OPTION");
                rig.check(arm != null && Math.round(arm) == ArduPlan.RC_OPTION_ARM_DISARM, "SETTINGS put ARM on AUX1 (RC5_OPTION 153): " + arm);
                next(ui, wizard, 60_000); // PORTS: as it is
                ui.until("PORTS: nothing to change", 30_000, () -> areas(wizard).contains("Nothing to change."));
                next(ui, wizard, 30_000);
                ui.choose(comboWith(ui, wizard, "ArduPilot X"), "ArduPilot X");
                ui.until("FRAME AND TUNING: nothing to change on ArduPilot X", 30_000, () -> areas(wizard).contains("Nothing to change."));
                next(ui, wizard, 30_000);

                // CALIBRATE
                level(rig, wizard);
                accelerometer(rig, pilot, wizard);
                compass(rig, wizard);
                restartAfterCompass(rig, pilot, wizard);

                // MOTORS
                next(ui, wizard, 10_000);
                motors(rig, pilot, wizard);

                // BENCH
                next(ui, wizard, 10_000);
                armTest(rig, pilot, wizard);
                press(ui, wizard, "FINISH", 10_000);
                ui.until("the guide closed", 10_000, () -> !wizard.isShowing());

                rig.check(rig.usb.opened().isEmpty(), "the app never opened the ArduPilot board as a Betaflight one (MSP): " + rig.usb.opened());
                List<String> missing = rig.census.missing(PRESSES_A2);
                rig.check(missing.isEmpty(), "every press of the scene made: missing " + missing);
            });
        } finally {
            unplug();
        }
    }

    /** LEVEL: ArduPilot's answer on the app's USB, and the app's word for it. */
    private void level(AppRig rig, Window wizard) {
        Ui ui = rig.ui;
        long t = MonoClock.ms();
        ui.click(button(ui, wizard, "LEVEL"));
        ui.until("LEVEL's answer", 20_000, () -> areas(wizard).contains("level: ") || areas(wizard).contains("LEVEL: "));
        Integer ack = board.tap().answer(t, ArduTools.MAV_CMD_PREFLIGHT_CALIBRATION, 2f);
        String out = areas(wizard);
        rig.film.remark("LEVEL: ArduPilot's answer " + ack + ", its texts " + board.tap().textsSince(t) + "; the app: " + lastLines(out, 1));
        rig.check(ack != null && ack == 0, "LEVEL: ArduPilot accepted it (COMMAND_ACK on the app's USB: " + ack + ")");
        rig.check(out.contains("level: done") == (ack != null && ack == 0), "LEVEL: the app says what ArduPilot answered: " + lastLines(out, 1));
    }

    /**
     * ACCELEROMETER: started; each position ArduPilot asks for (its COMMAND_LONG on the app's USB) shown by the app and
     * answered with DONE - IT IS SO - not one asked again because it came before the last answer - until ArduPilot ends
     * it. The app's last word against ArduPilot's own end.
     */
    private void accelerometer(AppRig rig, Pilot pilot, Window wizard) {
        Ui ui = rig.ui;
        long t = MonoClock.ms();
        ui.click(button(ui, wizard, "ACCELEROMETER"));
        AbstractButton done = button(ui, wizard, "DONE - IT IS SO");
        List<String> shownAsked = new ArrayList<>();
        int lastCode = -1;
        long answeredAt = 0;
        for (int presses = 0; presses < 8; presses++) {
            int code = lastCode;
            long at = answeredAt;
            pilot.until("ArduPilot's next position, or its end", 30_000, () -> accelEnded(wizard) || freshAsk(t, code, at) > 0);
            if (accelEnded(wizard)) break;
            int asked = freshAsk(t, code, at);
            ArduTools.Position p = ArduTools.Position.of(asked);
            ui.until("DONE - IT IS SO on for " + (p == null ? asked : p.words), 5000, () -> done.isEnabled() || accelEnded(wizard));
            if (accelEnded(wizard)) break;
            String words = p == null ? "?" + asked : p.words;
            shownAsked.add(words + (labels(wizard).contains(words) ? "" : " (NOT shown)"));
            lastCode = asked;
            answeredAt = MonoClock.ms();
            ui.click(done);
        }
        pilot.until("the accelerometer calibration's end", 60_000, () -> accelEnded(wizard));
        String out = areas(wizard);
        Integer ack = board.tap().answer(t, ArduTools.MAV_CMD_PREFLIGHT_CALIBRATION, 1f);
        int end = 0;
        for (SitlOnUsb.Tap.Frame f : board.tap().since(t)) {
            if (!f.asked(ArduTools.MAV_CMD_ACCELCAL_VEHICLE_POS)) continue;
            int c = Math.round(f.p1());
            if (c == ArduTools.ACCELCAL_SUCCESS || c == ArduTools.ACCELCAL_FAILED) end = c;
        }
        String sitlSaid = end == ArduTools.ACCELCAL_SUCCESS ? "done" : end == ArduTools.ACCELCAL_FAILED ? "failed" : "no end";
        rig.film.remark("ACCELEROMETER: ArduPilot's answer " + ack + "; it asked " + shownAsked + "; its end: " + sitlSaid + "; its texts on the app's USB "
                + board.tap().textsSince(t) + ". The app: " + lastLines(out, 2) + ". The app has no CANCEL for it.");
        rig.check(!shownAsked.isEmpty() && shownAsked.stream().noneMatch(s -> s.endsWith("(NOT shown)")),
                "ACCELEROMETER started: each position ArduPilot asked for shown by the app in its words: " + shownAsked);
        rig.check(end != 0, "ACCELEROMETER ended by ArduPilot itself (" + sitlSaid + ") after " + shownAsked.size() + " DONE - IT IS SO");
        boolean appDone = out.contains("accelerometer: done"), appFailed = out.contains("accelerometer: failed");
        rig.check(appDone == (end == ArduTools.ACCELCAL_SUCCESS) && appFailed == (end == ArduTools.ACCELCAL_FAILED),
                "ACCELEROMETER: the app's last word is ArduPilot's (" + sitlSaid + "): " + lastLines(out, 1));
        boolean again = button(ui, wizard, "ACCELEROMETER").isEnabled() && button(ui, wizard, "LEVEL").isEnabled()
                && button(ui, wizard, "COMPASS").isEnabled();
        rig.check(again, "after the accelerometer's end ACCELEROMETER, LEVEL and COMPASS can be pressed again");
    }

    /** ArduPilot's last position ask (1 - 6) on the app's USB since t that is not the one answered at answeredAt (or 5 s later still); 0: none. */
    private int freshAsk(long t, int answered, long answeredAt) {
        int found = 0;
        for (SitlOnUsb.Tap.Frame f : board.tap().since(t)) {
            if (!f.asked(ArduTools.MAV_CMD_ACCELCAL_VEHICLE_POS)) continue;
            int c = Math.round(f.p1());
            if (c < 1 || c > 6 || f.atMs() < answeredAt) continue;
            if (c != answered || f.atMs() > answeredAt + 5000) found = c;
        }
        return found;
    }

    private static boolean accelEnded(Window wizard) {
        return areas(wizard).contains("accelerometer: ");
    }

    /**
     * COMPASS: the app's word against ArduPilot's answer; then, the app having no CANCEL, cancelled on the bench's
     * session; no compass result shown by the app that ArduPilot didn't send it.
     */
    private void compass(AppRig rig, Window wizard) throws Exception {
        Ui ui = rig.ui;
        long t = MonoClock.ms();
        ui.click(button(ui, wizard, "COMPASS"));
        ui.until("COMPASS's answer", 20_000, () -> areas(wizard).contains("compass: ") || areas(wizard).contains("compass refused")
                || areas(wizard).contains("COMPASS: "));
        Integer ack = board.tap().answer(t, ArduTools.MAV_CMD_DO_START_MAG_CAL, null);
        String out = areas(wizard);
        rig.check(ack != null, "COMPASS: ArduPilot answered the start on the app's USB: " + ack);
        boolean started = ack != null && ack == 0;
        rig.check(out.contains("compass: turn it round every axis") == started && out.contains("compass refused") == (ack != null && ack != 0),
                "COMPASS: the app says what ArduPilot answered (" + ack + "): " + lastLines(out, 1));
        Ui.pause(3000); // calibrating a moment: a SITL drone isn't turned, so it never ends by itself
        int cancelled = board.cancelCompassCal();
        rig.film.remark("COMPASS: ArduPilot's answer " + ack + ". The app has no CANCEL: the bench cancelled it on its own session (DO_CANCEL_MAG_CAL: "
                + cancelled + "). ArduPilot on the console: " + board.lastTexts(6));
        rig.check(cancelled == 0, "COMPASS cancelled on the bench's session: ArduPilot took it (" + cancelled + ")");
        Ui.pause(2000);
        long reports = board.tap().since(t).stream().filter(SitlOnUsb.Tap.Frame::compassReport).count();
        String after = areas(wizard);
        long shown = after.lines().filter(l -> l.startsWith("compass ") && l.contains("fitness")).count();
        rig.check(shown == reports, "COMPASS: the app shows a result only for one ArduPilot sent it: " + reports + " sent, " + shown + " shown");
        rig.film.remark("COMPASS after the cancel, the app says: " + lastLines(after, 2));
    }

    /**
     * 2026-11-26 (lab-0200's A2 stopped: "ArduPilot's pre-arm checks never passed in 120 s: ... PreArm: Compass
     * calibrated requires reboot" four times, "Accels inconsistent" once): ArduPilot wants a restart after any compass
     * calibration it has started - cancelled or not, none finished here (its MAG_CAL_REPORTs: 0); its Compass::
     * _start_calibration sets the flag. A pilot restarts it, so does the scene: the app's one RESTART BOARD is FRAME AND
     * TUNING's (BACK), then NEXT to CALIBRATE again. The app's CALIBRATE says nothing of the restart: said in the film.
     */
    private void restartAfterCompass(AppRig rig, Pilot pilot, Window wizard) {
        Ui ui = rig.ui;
        String said = areas(wizard) + labels(wizard);
        if (!said.toLowerCase(Locale.ROOT).contains("restart")) {
            rig.film.remark("PROBABLE FINDING (not failed): after COMPASS the app doesn't say that ArduPilot arms only after a restart"
                    + " (its \"PreArm: Compass calibrated requires reboot\"); CALIBRATE has no RESTART BOARD - FRAME AND TUNING has. The app: "
                    + lastLines(areas(wizard), 2));
        }
        int restarts = board.restarts(), opensBefore = board.usbOpens();
        long restartAt = MonoClock.ms();
        press(ui, wizard, "Back", 10_000);
        AbstractButton restart = button(ui, wizard, "RESTART BOARD");
        ui.until("RESTART BOARD on (FRAME AND TUNING)", 30_000, restart::isEnabled);
        ui.click(restart);
        pilot.until("the app's word after RESTART BOARD", 120_000, () -> {
            String a = areas(wizard);
            return a.contains("Back: the board answers again.") || a.contains("Not back yet") || a.contains("Restart:") || a.contains("no restart");
        });
        String after = areas(wizard);
        Integer ack = board.tap().answer(restartAt, ArduTools.MAV_CMD_PREFLIGHT_REBOOT, null);
        rig.film.remark("RESTART BOARD after COMPASS: ArduPilot's answer on the app's USB " + ack + "; the app: " + lastLines(after, 2));
        rig.check(ack != null && ack == 0, "RESTART BOARD after COMPASS: ArduPilot took the restart (COMMAND_ACK " + ack + ")");
        pilot.until("ArduPilot's console back after the restart", 60_000, () -> board.restarts() > restarts);
        rig.check(after.contains("Back: the board answers again.") && board.usbOpens() > opensBefore,
                "RESTART BOARD after COMPASS: the app found the board again by itself, on a new USB connection: " + lastLines(after, 2));
        next(ui, wizard, 30_000); // CALIBRATE again
    }

    /** MOTORS: A - D one at a time; SERVO_OUTPUT_RAW on the bench's session: only the pressed motor's output rises, for at most 1.5 s. */
    private void motors(AppRig rig, Pilot pilot, Window wizard) throws Exception {
        Ui ui = rig.ui;
        try (Outputs outs = new Outputs(board)) {
            int asked = board.stream(msg_servo_output_raw.MAVLINK_MSG_ID_SERVO_OUTPUT_RAW, 20);
            pilot.until("SERVO_OUTPUT_RAW on the bench's session (asked: " + asked + ")", 10_000, () -> outs.count() > 10);
            for (int m = 0; m < 4; m++) {
                String letter = String.valueOf((char) ('A' + m));
                int want = MOTOR_OUTPUT[m];
                Ui.pause(1500); // the one before at rest
                long t = MonoClock.ms();
                long[] base = outs.lastBefore(t);
                ui.click(button(ui, wizard, letter));
                pilot.until("motor " + letter + "'s line", 10_000, () -> areas(wizard).contains("motor " + letter + ":"));
                long left = t + MOTOR_WATCH_MS - MonoClock.ms();
                if (left > 0) Ui.pause(left);
                List<long[]> seen = outs.between(t, t + MOTOR_WATCH_MS);
                int[] rise = new int[4];
                for (long[] s : seen) for (int o = 0; o < 4; o++) rise[o] = (int) Math.max(rise[o], s[o + 1] - base[o + 1]);
                List<Integer> risen = new ArrayList<>(), moved = new ArrayList<>();
                for (int o = 0; o < 4; o++) {
                    if (rise[o] >= RISE_US) risen.add(o + 1);
                    else if (rise[o] > STILL_US) moved.add(o + 1);
                }
                long upAt = -1, downAt = -1;
                for (long[] s : seen) {
                    boolean up = s[want] - base[want] >= RISE_US;
                    if (up && upAt < 0) upAt = s[0];
                    else if (!up && upAt >= 0 && downAt < 0) downAt = s[0];
                }
                long upFor = upAt < 0 ? 0 : downAt < 0 ? t + MOTOR_WATCH_MS - upAt : downAt - upAt;
                Integer ack = board.tap().answer(t, ArduTools.MAV_CMD_DO_MOTOR_TEST, null);
                String out = areas(wizard);
                String line = out.lines().filter(l -> l.startsWith("motor " + letter + ":")).reduce((a, b) -> b).orElse("");
                rig.film.remark(String.format(Locale.ROOT, "Motor %s: ArduPilot's answer %s; outputs 1-4 at rest %d %d %d %d, rose %d %d %d %d us;"
                                + " output %d up %d ms (from %d ms after the press). The app: %s", letter, ack, base[1], base[2], base[3], base[4],
                        rise[0], rise[1], rise[2], rise[3], want, upFor, upAt < 0 ? -1 : upAt - t, line));
                rig.check(risen.equals(List.of(want)) && moved.isEmpty(), "motor " + letter + ": only output " + want + " rose (risen " + risen
                        + ", others moving " + moved + ")");
                rig.check(upAt >= 0 && downAt >= 0 && upFor <= SPIN_MS, "motor " + letter + ": spun at most 1.5 s and stopped (" + upFor + " ms)");
                rig.check(line.contains("spinning 1 s") == (ack != null && ack == 0) && !line.isEmpty(),
                        "motor " + letter + ": the app says what ArduPilot answered (" + ack + "): " + line);
            }
        }
    }

    /**
     * BENCH: the quick accelerometer calibration and ArduPilot's pre-arm checks on the bench's session first; ARM TEST
     * watched by ArduPilot's own word: armed, then disarmed, never off the ground.
     */
    private void armTest(AppRig rig, Pilot pilot, Window wizard) throws Exception {
        Ui ui = rig.ui;
        int cal = board.simpleAccelCal();
        rig.film.remark("BENCH: the accelerometer calibrated the quick way on the bench's session (as the SITL lab's drones): " + cal
                + ". The six-position one can't be done in SITL (the drone can't be turned).");
        rig.check(cal == 0, "the bench's quick accelerometer calibration taken: " + cal);
        board.awaitPreArm(120_000);
        rig.film.remark("ArduPilot's pre-arm checks pass (no compass calibration left running): " + board.lastTexts(4));
        board.stream(msg_global_position_int.MAVLINK_MSG_ID_GLOBAL_POSITION_INT, 10);
        try (ArmWatch w = new ArmWatch(board)) {
            ui.click(button(ui, wizard, "ARM TEST"));
            pilot.until("ARM TEST's answer", 40_000, () -> {
                String a = areas(wizard);
                return a.contains("OK.") || a.contains("NOT ") || a.contains("not tested") || a.contains("arm test:") || a.contains("No ARM switch");
            });
            pilot.until("ArduPilot disarmed after ARM TEST", 15_000, () -> !board.armed());
            w.close();
            String out = areas(wizard);
            rig.film.remark("ARM TEST, ArduPilot's own word: " + w.says() + ". The app: " + lastLines(out, 4) + ". ArduPilot on the console: "
                    + board.lastTexts(6));
            rig.check(w.everArmed && w.disarmedAfter, "ARM TEST: ArduPilot armed, then disarmed (its heartbeat and its own texts on the bench's session): " + w.says());
            rig.check(!Double.isInfinite(w.low) && w.high <= GROUND_M, String.format(Locale.ROOT,
                    "ARM TEST: never off the ground (its height read throughout) - at most %.2f m over home", w.high));
            boolean ok = out.contains("Armed on the overrides, and disarmed again: OK.");
            rig.check(ok == (w.everArmed && w.disarmedAfter), "ARM TEST: the app says what ArduPilot did: " + lastLines(out, 2));
            rig.check(out.contains("ARM switch up (channel 5)"), "ARM TEST: the ARM switch on channel 5 (AUX1), where SETTINGS put it: " + lastLines(out, 4));
        }
    }

    /**
     * ArduPilot's arm state and height over home, read ten times a second on a thread of its own while ARM TEST runs.
     * 2026-11-30, item 4 (ardu-setup-calibrate: ArduPilot armed for 0.4 s, the bench said "never armed"): the arm state is
     * the console's changes since the watch began ({@link SitlOnUsb#armEventsSince}) - its heartbeat's flag, once a
     * second, and its own "Arming motors" / "Disarming motors", which come at once - not a poll of the last heartbeat.
     */
    private static final class ArmWatch implements AutoCloseable {
        private final SitlOnUsb board;
        volatile boolean everArmed, disarmedAfter, on = true;
        volatile double high = Double.NEGATIVE_INFINITY, low = Double.POSITIVE_INFINITY;
        private final long from = System.currentTimeMillis(), fromMono = MonoClock.ms();
        private volatile List<SitlOnUsb.ArmEvent> events = List.of();
        private long to;

        ArmWatch(SitlOnUsb board) {
            this.board = board;
            Thread t = new Thread(() -> {
                while (on) {
                    look();
                    Ui.pause(100);
                }
            }, "arduSetupArmWatch");
            t.setDaemon(true);
            t.start();
        }

        private void look() {
            List<SitlOnUsb.ArmEvent> es = board.armEventsSince(fromMono);
            boolean[] seen = SitlOnUsb.armedThenDisarmed(es);
            events = es;
            everArmed = seen[0];
            disarmedAfter = seen[1];
            double h = board.heightM();
            if (!Double.isNaN(h)) {
                high = Math.max(high, h);
                low = Math.min(low, h);
            }
        }

        String says() {
            long end = to > 0 ? to : System.currentTimeMillis();
            // 2026-11-30, item 4: each change with its source and time, so a miss explains itself in the film
            List<String> seen = new ArrayList<>();
            for (SitlOnUsb.ArmEvent e : events) {
                seen.add(String.format(Locale.ROOT, "+%.1f s %s (%s)", (e.atMs() - fromMono) / 1000.0, e.armed() ? "armed" : "disarmed", e.how()));
            }
            return String.format(Locale.ROOT, "%.0f s: %s %s, %.2f - %.2f m over home", (end - from) / 1000.0,
                    everArmed ? disarmedAfter ? "armed, then disarmed" : "armed, never disarmed" : "never armed", seen, low, high);
        }

        @Override
        public void close() {
            if (!on) return;
            on = false;
            look();
            to = System.currentTimeMillis();
        }
    }

    /** SERVO_OUTPUT_RAW on the bench's session: {MonoClock ms, output 1, 2, 3, 4} each. */
    private static final class Outputs implements AutoCloseable {
        private final SitlOnUsb board;
        private final List<long[]> samples = new CopyOnWriteArrayList<>();
        private final Consumer<MAVLinkPacket> listener = p -> {
            if (p.msgid != msg_servo_output_raw.MAVLINK_MSG_ID_SERVO_OUTPUT_RAW) return;
            msg_servo_output_raw s = new msg_servo_output_raw(p);
            samples.add(new long[]{MonoClock.ms(), s.servo1_raw, s.servo2_raw, s.servo3_raw, s.servo4_raw});
        };

        Outputs(SitlOnUsb board) {
            this.board = board;
            board.onPacket(listener);
        }

        int count() {
            return samples.size();
        }

        /** The last sample before t (the outputs at rest), or zeros. */
        long[] lastBefore(long t) {
            long[] last = new long[5];
            for (long[] s : samples) if (s[0] < t) last = s;
            return last;
        }

        List<long[]> between(long from, long to) {
            List<long[]> out = new ArrayList<>();
            for (long[] s : samples) if (s[0] >= from && s[0] <= to) out.add(s);
            return out;
        }

        @Override
        public void close() {
            board.removePacketListener(listener);
        }
    }

    // ------------------------------------------------------------------ the guide's window

    /** SETUP &gt; ARDUPILOT DRONE SETUP pressed; its window. */
    private static Window openSetup(AppRig rig) {
        Ui ui = rig.ui;
        ui.click(LabSceneKit.openRow(rig, "SETUP", "SET UP A NEW VEHICLE"));
        ui.until("the vehicle choice", 10_000, () -> ui.window("Set up a new vehicle") != null); // round 4: one entry, a choice
        ui.click("DRONE");
        ui.click("ARDUPILOT");
        ui.until("the ArduPilot drone setup", 10_000, () -> LabSceneKit.dialog(ui, WIZARD) != null);
        return LabSceneKit.dialog(ui, WIZARD);
    }

    /** A button of the guide by its words: the showing page's, or the footer's. */
    private static AbstractButton button(Ui ui, Window wizard, String words) {
        return (AbstractButton) LabFleetScenario.inWindow(ui, wizard, words);
    }

    /** A button of the guide pressed once it can be (a page's job greys it while it runs). */
    private static void press(Ui ui, Window wizard, String words, long ms) {
        AbstractButton b = button(ui, wizard, words);
        ui.until(words + " on", ms, b::isEnabled);
        ui.click(b);
    }

    private static void next(Ui ui, Window wizard, long ms) {
        press(ui, wizard, "NEXT", ms);
    }

    /** The showing page's CONFIRM pressed and its write over: "Done:" (each read back) or STOPPED. The page's text then. */
    private static String confirmAndWait(AppRig rig, Window wizard, String page) {
        Ui ui = rig.ui;
        String before = areas(wizard);
        int ends = ends(before);
        press(ui, wizard, "CONFIRM", 60_000);
        ui.until(page + " written (Done: or STOPPED)", 180_000, () -> ends(areas(wizard)) > ends);
        String after = areas(wizard);
        rig.film.remark(page + " CONFIRM: " + lastLines(after, 2));
        rig.check(after.contains("Done:") && !after.contains("STOPPED"), page + ": CONFIRM wrote its plan, each read back: " + lastLines(after, 2));
        return after;
    }

    private static int ends(String text) {
        return text.split("Done:", -1).length + text.split("STOPPED", -1).length - 2;
    }

    /** The showing page's text areas (its plan, its log), their lines as they are. */
    static String areas(Window wizard) {
        return Ui.edt(() -> {
            StringBuilder s = new StringBuilder();
            collect(wizard, s, true);
            return s.toString();
        });
    }

    /** The guide's showing labels (the board found, the position asked, the footer's word), each made plain. */
    static String labels(Window wizard) {
        return Ui.edt(() -> {
            StringBuilder s = new StringBuilder();
            collect(wizard, s, false);
            return s.toString();
        });
    }

    private static void collect(Component c, StringBuilder s, boolean areas) {
        if (!c.isShowing()) return;
        if (areas && c instanceof JTextArea a) s.append(a.getText()).append('\n');
        if (!areas && c instanceof JLabel l && l.getText() != null) s.append(Ui.norm(l.getText())).append('\n');
        if (c instanceof Container k) for (Component x : k.getComponents()) collect(x, s, areas);
    }

    /** SETTINGS' four boxes as the page has them: FLEET ID, CELLS, PACK (mAh), HOME HEIGHT (m). */
    private static int[] settingsBoxes(Ui ui, Window wizard) {
        List<JSpinner> boxes = new ArrayList<>();
        for (JSpinner s : ui.all(JSpinner.class)) if (Ui.edt(() -> SwingUtilities.getWindowAncestor(s)) == wizard) boxes.add(s);
        if (boxes.size() < 4) throw new AssertionError("SETTINGS shows " + boxes.size() + " boxes, not 4");
        int[] v = new int[4];
        for (int i = 0; i < 4; i++) {
            JSpinner s = boxes.get(i);
            v[i] = Ui.edt(() -> ((Number) s.getValue()).intValue());
        }
        return v;
    }

    /** The guide's showing list that has this entry. */
    @SuppressWarnings("rawtypes")
    private static JComboBox comboWith(Ui ui, Window wizard, String entry) {
        for (JComboBox c : ui.all(JComboBox.class)) {
            boolean is = Ui.edt(() -> {
                if (SwingUtilities.getWindowAncestor(c) != wizard) return false;
                for (int i = 0; i < c.getItemCount(); i++) if (entry.equals(String.valueOf(c.getItemAt(i)))) return true;
                return false;
            });
            if (is) return c;
        }
        throw new AssertionError("No list with \"" + entry + "\" on the page: " + ui.buttons());
    }

    /** One change of a plan as the page shows it: "NAME now -> to  (why)", or "NAME -> to  (why; once X is on)". */
    record Line(String name, String now, String to) {
    }

    private static final Pattern CHANGE = Pattern.compile("^([A-Z][A-Z0-9_]{0,15}) (?:(\\S+) )?-> (-?[0-9.]+)  \\(");

    static List<Line> planLines(String text) {
        List<Line> out = new ArrayList<>();
        for (String l : text.split("\\R")) {
            Matcher m = CHANGE.matcher(l);
            if (m.find()) out.add(new Line(m.group(1), m.group(2), m.group(3)));
        }
        return out;
    }

    private static String lastLines(String text, int n) {
        List<String> l = text.lines().filter(s -> !s.isBlank()).toList();
        return String.join(" | ", l.subList(Math.max(0, l.size() - n), l.size()));
    }

    // ------------------------------------------------------------------ parameters

    /** The parameters that differ between two readings ("NAME a -> b"; one missing: null), STAT_* and these left out. */
    static List<String> differ(Map<String, Float> a, Map<String, Float> b, Set<String> leaveOut) {
        Set<String> all = new TreeSet<>(a.keySet());
        all.addAll(b.keySet());
        List<String> out = new ArrayList<>();
        for (String n : all) {
            // the board's own (its ground pressure, its counters, its sensors' IDs ...: ArduSetupWriter.boardsOwn) move by themselves
            if (leaveOut.contains(n) || n.startsWith("STAT_") || ArduSetupWriter.boardsOwn(n)) continue;
            Float x = a.get(n), y = b.get(n);
            if (x == null || y == null || !ArduPlan.same(y, x)) out.add(n + " " + x + " -> " + y);
        }
        return out;
    }

    private static List<String> names(List<String> differ) {
        List<String> out = new ArrayList<>();
        for (String d : differ) out.add(d.substring(0, d.indexOf(' ')));
        return out;
    }

    /** The first SERIALn (2 - 8: never SERIAL1, the app's USB here) with nothing on it, for the drone-to-drone radio. */
    private static int freeSerial(Map<String, Float> params) {
        for (int n = 2; n <= 8; n++) {
            Float p = params.get("SERIAL" + n + "_PROTOCOL");
            if (p != null && (Math.round(p) == -1 || Math.round(p) == 0)) return n;
        }
        throw new AssertionError("No free SERIAL2 - 8 on this SITL for the radio: " + protocols(params));
    }

    private static String protocols(Map<String, Float> params) {
        List<String> out = new ArrayList<>();
        for (int n = 0; n <= 8; n++) {
            Float p = params.get("SERIAL" + n + "_PROTOCOL");
            if (p != null) out.add("SERIAL" + n + " " + Math.round(p));
        }
        return String.join(", ", out);
    }

    private static Set<String> minus(Set<String> a, Set<String> b) {
        Set<String> out = new TreeSet<>(a);
        out.removeAll(b);
        return out;
    }
}
