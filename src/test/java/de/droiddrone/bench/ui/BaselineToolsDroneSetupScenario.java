package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Ui;
import de.droiddrone.bench.hw.FakeFlightBoard;
import de.droiddrone.pc.gui.BaselineToolsAccess;
import de.droiddrone.pc.setup.ardu.ArduUsb;
import de.droiddrone.pc.setup.ardu.FakeArduPilot;
import de.droiddrone.pc.sitl.SitlOnUsb;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.awt.Component;
import java.awt.Window;
import java.nio.file.Path;
import java.util.List;

import static de.droiddrone.bench.ui.BaselineToolsKit.*;

/**
 * 2026-11-30 baseline (AREA C, the tools): Drone setup proven still to work after main's 1.0.73 was merged with the
 * fleet work - on the bench's made-up boards only, never a real one and never a COM port (the made-up ports are
 * MADEUP1, MADEUP2). Betaflight: SETUP &gt; SET UP A NEW DRONE reads the board by itself (its row OK with port, version
 * and board), the settings red until CONFIRM, BY HAND's text, CONFIRM writes after a backup in Documents and leaves the
 * board set up, NEXT's motors page and ALREADY CHECKED, BACK, CLOSE. No motor is turned: nothing that spins is
 * pressed, and the board is checked for it. ArduPilot: SETUP &gt; ARDUPILOT DRONE SETUP finds the made-up ArduPilot,
 * SETTINGS' CONFIRM writes the plan after a .param backup and reads it back, LEVEL, ACCELEROMETER and COMPASS answer,
 * FINISH; neither a motor test nor an arm is sent.
 */
@Tag("ui")
class BaselineToolsDroneSetupScenario {
    private static final String BF_PORT = "MADEUP1", AP_PORT = "MADEUP2";

    private static Component row(Window w, String title) {
        return Ui.edt(() -> BaselineToolsAccess.checkRow(w, title));
    }

    private static String state(Component row) {
        return row == null ? "none" : Ui.edt(() -> BaselineToolsAccess.rowState(row));
    }

    private static String detail(Component row) {
        return row == null ? "" : Ui.edt(() -> BaselineToolsAccess.rowDetail(row));
    }

    /**
     * Betaflight on MADEUP1, its GPS and compass answered No and its 4S confirmed before the start (so CONFIRM waits
     * for no GPS): the board read, red until CONFIRM, BY HAND, CONFIRM, set up; the motors page; BACK; CLOSE.
     */
    @Test
    void betaflightBoardIsReadConfirmedAfterABackupAndLeftSetUp() throws Exception {
        FakeFlightBoard board = new FakeFlightBoard(BF_PORT);
        AppRig.scenario("baseline-tools-drone-setup-betaflight").drones(0)
                .setting("drone.gps", "no").setting("drone.compass", "no").setting("drone.cellCount", "4").setting("drone.cellCountConfirmed", "true")
                .run(rig -> {
                    Ui ui = rig.ui;
                    rig.usb.plug(BF_PORT, "Made-up Betaflight board", board::connect);
                    MenusScenario.open(ui, "SETUP");
                    ui.click("SET UP A NEW VEHICLE");
                    ui.until("the vehicle choice", 10_000, () -> ui.window("Set up a new vehicle") != null); // round 4: one entry, a choice
                    ui.click("DRONE");
                    ui.click("BETAFLIGHT");
                    ui.until("the New drone window", 10_000, () -> ui.window("New drone") != null);
                    Window w = ui.window("New drone");
                    rig.check(ui.sees("STEP 1 OF") && ui.sees("BETAFLIGHT"), "it opens on step 1, BETAFLIGHT");
                    rig.check(!enabled(in(ui, w, "BACK")), "BACK is greyed on the first page");
                    Component usb = row(w, "Flight controller on USB");
                    rig.check(usb != null, "the row \"Flight controller on USB\" is there");
                    boolean read = within(60_000, () -> "OK".equals(BaselineToolsAccess.rowState(usb)) && BaselineToolsAccess.rowDetail(usb).startsWith(BF_PORT + " -"));
                    ui.shot("the made-up board read by itself");
                    rig.film.remark("The USB row: " + state(usb) + " \"" + detail(usb) + "\"");
                    rig.check(read, "the board is read by itself: the row OK, \"" + BF_PORT + " - <version> - <board>\": " + detail(usb));
                    rig.check(detail(usb).contains("4.4.1"), "it names Betaflight's version: " + detail(usb));
                    Component settings = row(w, "Betaflight settings");
                    rig.check(within(10_000, () -> "BAD".equals(BaselineToolsAccess.rowState(settings))), "the settings row is red until CONFIRM: " + state(settings));
                    rig.check(within(10_000, () -> ui.sees("Set everything, then Confirm.")), "the page says: Set everything, then Confirm.");
                    rig.check(ui.sees("writes it (backup first)"), "and that CONFIRM writes after a backup");
                    Component confirm = in(ui, w, "CONFIRM");
                    rig.check(within(10_000, confirm::isEnabled), "CONFIRM can be pressed");
                    for (String part : List.of("RECEIVER", "STICK DELAY", "BATTERY", "GPS", "FLIGHT MODES", "ARM", "PREARM", "SIGNAL LOST")) {
                        rig.check(ui.sees(part), "the page shows " + part);
                    }
                    rig.check(board.saves == 0, "nothing saved on the board before CONFIRM: " + board.saves + " save(s)");

                    // BY HAND
                    ui.click(in(ui, w, has(ui, w, "BY HAND") ? "BY HAND" : "BY HAND (NEEDED)"));
                    ui.until("the by-hand text", 5000, () -> ui.window("Betaflight settings by hand") != null);
                    Window byHand = ui.window("Betaflight settings by hand");
                    String words = LabMoreScenario.saysIn(ui, byHand);
                    rig.film.remark("BY HAND: " + words);
                    rig.check(words.contains("MSP RX input") && words.contains("force_battery_cell_count = 4"), "BY HAND says what to set by hand, the 4S among it");
                    ui.shot("BY HAND");
                    ui.click(in(ui, byHand, "OK"));
                    ui.until("BY HAND closed", 5000, () -> !byHand.isShowing());

                    // CONFIRM
                    int cliBefore = board.cli().size();
                    ui.click(confirm);
                    // the USB row names the backup with the write's own read, until the check read 4 s later replaces it with
                    // "Done - unplug the drone." (fin-ui: looked for after the end, it had gone): watched while it waits
                    String[] backupSaid = {null};
                    boolean done = within(120_000, () -> {
                        String d = BaselineToolsAccess.rowDetail(usb);
                        if (backupSaid[0] == null && d.contains("Backup:")) backupSaid[0] = d;
                        return ui.sees("Betaflight set up - unplug the drone.") || ui.sees("Not set");
                    });
                    ui.shot("after CONFIRM");
                    String status = ui.texts().stream().filter(t -> t.startsWith("Betaflight set up") || t.startsWith("Not set")).findFirst().orElse("(none)");
                    rig.film.remark("After CONFIRM: " + status + " | the USB row: " + detail(usb) + " | the board's CLI: " + board.cli().subList(cliBefore, board.cli().size()));
                    rig.check(done && ui.sees("Betaflight set up - unplug the drone."), "CONFIRM leaves the board set up: \"Betaflight set up - unplug the drone.\" (" + status + ")");
                    List<Path> backups = files(rig.sandbox.documents().resolve("Betaflight backups"), ".txt");
                    rig.check(backups.size() == 1 && backups.get(0).getFileName().toString().startsWith("betaflight-"), "a backup of the board's settings in Documents\\DRAUPNE Link\\Betaflight backups: " + backups);
                    rig.check(!backups.isEmpty() && read(backups.get(0)).startsWith("# "), "it begins with the board's version line");
                    rig.check(board.saves >= 1 && board.cli().subList(cliBefore, board.cli().size()).stream().anyMatch(l -> l.startsWith("save")), "CONFIRM saved on the board");
                    rig.check(board.saved().contains("set force_battery_cell_count = 4"), "the board keeps the 4S asked for");
                    rig.check(rig.logged("Its settings before:"), "the log names the backup with what was written");
                    rig.check(within(10_000, () -> !"BAD".equals(BaselineToolsAccess.rowState(settings))), "the settings row is no longer red: " + state(settings));
                    rig.check(backupSaid[0] != null && !backups.isEmpty() && backupSaid[0].contains(backups.get(0).getFileName().toString()),
                            "after the write the USB row named the backup: " + backupSaid[0]);
                    rig.check(detail(usb).contains("Done - unplug the drone."), "and at the end says: Done - unplug the drone. (" + detail(usb) + ")");

                    // the motors page, BACK, CLOSE
                    ui.click(in(ui, w, "NEXT"));
                    rig.check(within(5000, () -> ui.sees("MOTORS AND ORIENTATION")), "NEXT: MOTORS AND ORIENTATION");
                    Component motors = row(w, "Motors and props");
                    rig.check(motors != null && row(w, "Accelerometer") != null && row(w, "Orientation") != null, "its rows: Accelerometer, Motors and props, Orientation");
                    ui.shot("the motors page");
                    ui.click(in(ui, w, "ALREADY CHECKED"));
                    rig.check(within(3000, () -> "OK".equals(BaselineToolsAccess.rowState(motors))), "ALREADY CHECKED: Motors and props OK (" + state(motors) + ")");
                    ui.click(in(ui, w, "BACK"));
                    rig.check(within(5000, () -> ui.sees("Betaflight set up - unplug the drone.")), "BACK: the Betaflight page as it was left");
                    int from = rig.log().size();
                    ui.click(in(ui, w, "CLOSE"));
                    ui.until("the New drone window closed", 5000, () -> !w.isShowing());
                    rig.check(rig.loggedWithin("New drone closed", 3000), "the log says the guide was closed: " + logSince(rig, from, "closed"));
                    rig.check(board.dshotCommands().isEmpty(), "no DShot command reached the board: " + board.dshotCommands());
                    int[] m = board.motors();
                    boolean still = true;
                    for (int v : m) if (v > 1000) still = false;
                    rig.check(still, "every motor at rest on the board: " + java.util.Arrays.toString(m));
                    rig.check(rig.usb.opened().stream().allMatch(BF_PORT::equals), "only the made-up port was opened: " + rig.usb.opened().stream().distinct().toList());
                });
    }

    /**
     * ArduPilot on MADEUP2: FIND hears it, SETTINGS' CONFIRM writes the plan after a .param backup and each value reads
     * back, CALIBRATE's LEVEL, ACCELEROMETER (its six positions said DONE) and COMPASS answer, FINISH; no motor test,
     * never armed.
     */
    @Test
    void arduPilotBoardIsFoundConfirmedAfterABackupAndCalibrated() throws Exception {
        FakeArduPilot fake = new FakeArduPilot();
        try {
            AppRig.scenario("baseline-tools-drone-setup-ardupilot").drones(0).run(rig -> {
                Ui ui = rig.ui;
                rig.usb.plug(AP_PORT, "ArduPilot (made up)", () -> {
                    throw new java.io.UncheckedIOException(new java.io.IOException(AP_PORT + " speaks MAVLink (ArduUsb), not Betaflight's MSP"));
                });
                ArduUsb.use(p -> AP_PORT.equals(p.systemName()) ? fake : SitlOnUsb.nothing());
                MenusScenario.open(ui, "SETUP");
                ui.click("SET UP A NEW VEHICLE");
                ui.until("the vehicle choice", 10_000, () -> ui.window("Set up a new vehicle") != null); // round 4: one entry, a choice
                ui.click("DRONE");
                ui.click("ARDUPILOT");
                ui.until("the ArduPilot drone setup window", 10_000, () -> ui.window("ArduPilot drone setup") != null);
                Window w = ui.window("ArduPilot drone setup");
                boolean found = within(30_000, () -> ui.sees("ArduPilot on " + AP_PORT));
                ui.shot("FIND: the made-up ArduPilot found");
                rig.check(found, "FIND hears the made-up ArduPilot on " + AP_PORT + ": " + LabMoreScenario.saysIn(ui, w));
                rig.check(within(5000, () -> in(ui, w, "NEXT").isEnabled()), "NEXT can be pressed once a board is found");
                ui.click(in(ui, w, "NEXT"));
                rig.check(within(5000, () -> ui.sees("SETTINGS")), "NEXT: SETTINGS");
                rig.check(within(10_000, () -> ui.sees("RC5_OPTION")), "the plan names what CONFIRM writes (RC5_OPTION among it)");
                ui.shot("SETTINGS: the plan");
                int setsBefore = fake.sets;
                ui.click(in(ui, w, "CONFIRM"));
                boolean written = within(60_000, () -> ui.sees("Done:") || ui.sees("STOPPED"));
                ui.shot("SETTINGS: after CONFIRM");
                rig.check(written && ui.sees("each read back"), "CONFIRM writes the plan, each value read back: "
                        + ui.texts().stream().filter(t -> t.contains("Done:") || t.contains("STOPPED")).toList());
                rig.check(fake.sets > setsBefore, "parameters were set on the board: " + (fake.sets - setsBefore));
                rig.check(Float.valueOf(153f).equals(fake.params.get("RC5_OPTION")) && Float.valueOf(2f).equals(fake.params.get("SYSID_THISMAV"))
                                && Float.valueOf(3000f).equals(fake.params.get("BATT_CAPACITY")),
                        "the board holds ARM on AUX1 (RC5_OPTION 153), fleet id 2, a 3000 mAh pack: " + fake.params.get("RC5_OPTION") + ", "
                                + fake.params.get("SYSID_THISMAV") + ", " + fake.params.get("BATT_CAPACITY"));
                List<Path> backups = files(rig.sandbox.documents().resolve("ArduPilot backups"), ".param");
                rig.check(backups.size() == 1 && backups.get(0).getFileName().toString().startsWith("ArduPilot sysid"), "a .param backup in Documents\\DRAUPNE Link\\ArduPilot backups: " + backups);
                rig.check(rig.logged("ArduPilot setup:") && rig.logged("parameters written, backup"), "the log says how many were written and where the backup is");

                // on to CALIBRATE: PORTS and FRAME AND TUNING have nothing a bare board needs
                for (int i = 0; i < 4 && !ui.sees("ACCELEROMETER"); i++) {
                    ui.click(in(ui, w, "NEXT"));
                    Ui.pause(800);
                }
                rig.check(ui.sees("ACCELEROMETER") && ui.sees("LEVEL") && ui.sees("COMPASS"), "CALIBRATE: ACCELEROMETER, LEVEL, COMPASS");
                ui.click(in(ui, w, "LEVEL"));
                rig.check(within(15_000, () -> ui.sees("level: done")), "LEVEL: the board says level: done");
                ui.click(in(ui, w, "ACCELEROMETER"));
                for (int i = 0; i < 8 && !within(2500, () -> ui.sees("ccelerometer: done")); i++) {
                    if (has(ui, w, "DONE - IT IS SO") && enabled(in(ui, w, "DONE - IT IS SO"))) ui.click(in(ui, w, "DONE - IT IS SO"));
                }
                rig.check(ui.sees("ccelerometer: done"), "ACCELEROMETER: its positions answered, the board says done");
                ui.click(in(ui, w, "COMPASS"));
                rig.check(within(15_000, () -> ui.sees("turn it round")), "COMPASS: the board asks for it to be turned round");
                ui.shot("CALIBRATE answered");

                // past MOTORS and the bench check without pressing either: FINISH
                for (int i = 0; i < 3 && !has(ui, w, "FINISH"); i++) {
                    ui.click(in(ui, w, "NEXT"));
                    Ui.pause(800);
                }
                ui.click(in(ui, w, "FINISH"));
                ui.until("the ArduPilot setup closed", 10_000, () -> !w.isShowing());
                rig.check(rig.loggedWithin("ArduPilot drone setup finished.", 3000), "FINISH: \"ArduPilot drone setup finished.\" in the log");
                rig.check(!fake.commands.contains(209), "no motor test was sent (MAV_CMD_DO_MOTOR_TEST): " + fake.commands);
                rig.check(!fake.armed, "the board was never armed");
            });
        } finally {
            ArduUsb.use(null);
            fake.close();
        }
    }
}
