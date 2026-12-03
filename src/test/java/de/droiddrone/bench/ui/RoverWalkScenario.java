package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Ui;
import de.droiddrone.bench.Watch;
import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.fleet.VirtualFleet;
import de.droiddrone.pc.gui.RoverCalibrationWalkAccess;
import de.droiddrone.pc.gui.RoverWalkAccess;
import de.droiddrone.pc.rover.GamepadInput;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.virt.VirtualArduRover;
import de.droiddrone.rover.pi.virt.VirtualRover;
import de.droiddrone.testing.Wire;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import javax.swing.JPopupMenu;
import java.awt.Component;
import java.awt.Dialog;
import java.awt.Frame;
import java.awt.Point;
import java.awt.Window;
import java.awt.event.KeyEvent;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * The rover walked as the pilot drives it today (rounds 3 - 7: no buttons under the video, the pad drives everything),
 * nobody at the PC: the real app (fresh settings, no radio, a made-up Xbox pad) against a virtual rover - the real Pi
 * program on loopback with its made-up ArduRover Pixhawk and camera (VirtualRover, DEMO's kind) - behind a stretch of
 * made-up network the walk can cut. Each step is checked on what the window shows (the video's OSD as it paints it,
 * read through PaintedWords; the window's controls) and on what the rover itself does (its Pixhawk's state):
 * <ol>
 * <li>found by name: the PHONE list, a FLEET row with wheels; CONTROL ROVER: LINK READY, DISCONNECT (no STANDBY MODE);
 * SETUP > Set up the controller names the pad driving (round 10: the controller card that did is gone), no drone's ARM
 * SWITCH NOT READ;</li>
 * <li>the rover's picture; its OSD: volts per cell and battery %, no mAh/km; a trigger on the disarmed rover: NOT ARMED,
 * HOLD [Menu] TO ARM in the warnings box, nothing moves;</li>
 * <li>the ROVER menu: each section opens and closes, nothing of it left on the window; WARNINGS &gt; Battery cells
 * changes the per-cell figure; CALIBRATION... opens SETUP > Set up the controller, whose CALIBRATE FOR A ROVER opens
 * "Rover calibration", its 3D pad drawn and following the left stick,
 * the window answering within the bench's freeze limit all the while (it froze 0.6 - 0.7 s until 3 Dec);</li>
 * <li>Menu tapped: not armed; Menu held with a trigger in: refused; Menu held 1 s: ARMED, MANUAL;</li>
 * <li>trigger and steering: the rover drives and turns right; D-pad left / right: the throttle limit; X / B / Y: the
 * diffs and the lights on the picture; left-stick click: SPEED and back to MANUAL;</li>
 * <li>the camera: the right stick aims, RB / LB zoom (n.n x), D-pad down / up look back / forward, the right-stick click
 * focuses (FOCUS); A: TRACK on, A again: off;</li>
 * <li>GO HERE from the map's right-click, approved: the rover drives itself; a trigger ends it (HOLD, CANCELLED) and
 * the rover is the driver's again once the trigger is let go;</li>
 * <li>the link cut: LINK LOST in the warnings box, the rover holds; the link back with the trigger still held: no jump,
 * the rover drives again once the trigger was let go;</li>
 * <li>Menu held: DISARMED; armed again, DISCONNECT: no question, the rover disarmed, the link ended.</li>
 * </ol>
 * Each step's time and what it saw go to rover-walk-steps.txt in the run's folder (BENCH_ROOT), the pictures to the film.
 * <p>
 * Run alone: {@code gradlew benchRover} (BENCH_ROOT for where its report goes). Its own tag: never in {@code test}.
 */
@Tag("roverwalk")
class RoverWalkScenario {
    static final String ROVER = "RoverAlpha";
    static final String ROVER_IP = "127.0.0.2";
    static final Pattern CELL = Pattern.compile("\\d\\.\\d\\dV"), PERCENT = Pattern.compile("\\d{1,3}%"),
            ZOOM = Pattern.compile("\\d+\\.\\d x");

    /** The made-up Xbox pad: there or not, and its state. */
    static final class BenchPad implements GamepadInput.Source {
        final Joystick.Info info = new Joystick.Info(9, "Xbox Controller", "bench-xbox-pad");
        volatile boolean there = true;
        volatile PadState state = PadState.rest();

        @Override
        public List<Joystick.Info> pads() {
            return there ? List.of(info) : List.of();
        }

        @Override
        public PadState read(Joystick.Info pad) {
            return there && pad.sameDevice(info) ? state : null;
        }

        @Override
        public boolean isPad(Joystick.Info device) {
            return device != null && device.sameDevice(info);
        }

        /** A button pressed and let go, the sticks as they are. */
        void tap(int button) {
            state = state.press(button, true);
            Ui.pause(200);
            state = state.press(button, false);
            Ui.pause(300);
        }

        /** A button held this long, then let go. */
        void hold(int button, long ms) {
            state = state.press(button, true);
            Ui.pause(ms);
            state = state.press(button, false);
        }

        void axis(int axis, float value) {
            state = state.with(axis, value);
        }

        void rest() {
            state = PadState.rest();
        }
    }

    private final List<String> steps = new ArrayList<>();
    private long t0;

    private void step(AppRig rig, String text) {
        long wall = System.currentTimeMillis();
        String line = String.format(Locale.ROOT, "%6.1f s  %s  %s", (wall - t0) / 1000.0,
                new java.text.SimpleDateFormat("HH:mm:ss.SSS").format(new java.util.Date(wall)), text);
        steps.add(line);
        rig.film.remark(line);
    }

    @Test
    void thePilotsWalk() throws Exception {
        BenchPad pad = new BenchPad();
        GamepadInput.use(pad);
        System.setProperty("draupne.mark", "ROVER TEST");
        VirtualRover[] rover = {null};
        Wire[] wire = {null};
        t0 = System.currentTimeMillis();
        try {
            AppRig.scenario("rover-walk").run(rig -> {
                Ui ui = rig.ui;
                Window main = rig.main();
                rig.radio.plugged(false); // no radio: the pad only
                step(rig, "app up, fresh settings, no radio; title: " + Ui.edt(() -> rig.main().getTitle()));
                rig.check(Ui.edt(() -> rig.main().getTitle()).endsWith(" - ROVER TEST"), "the test build's mark on the title");

                // ---------------------------------------------------------- the virtual rover, behind a wire the walk can cut
                VirtualRover.Options o = new VirtualRover.Options();
                o.bind = InetAddress.getByName(ROVER_IP);
                o.key = rig.config.getKey();
                o.name = ROVER;
                o.camera = true;
                o.stateDir = rig.sandbox.root().resolve("rover-walk-state"); // fresh each run: its throttle limit the Pi's own
                // the ZR10's own yaw range (docs/rover/CAMERA.md): the real rover's mount is set to +/-80 and cannot look back
                // (the pilot's word is still needed for +/-135) - D-pad down is walked with a mount that can
                o.fc.params.put("MNT1_YAW_MIN", -135f);
                o.fc.params.put("MNT1_YAW_MAX", 135f);
                rover[0] = VirtualRover.start(o);
                VirtualRover r = rover[0];
                wire[0] = new Wire(o.bind, r.port());
                rig.fleet.announceExtra(new VirtualFleet.Drone("127.0.0.1", wire[0].port()));
                rig.fleet.startHeartbeat();
                step(rig, "virtual rover up: the Pi program at " + ROVER_IP + ":" + r.port() + " with its made-up ArduRover and camera, reached through a wire at 127.0.0.1:"
                        + wire[0].port() + "; " + describe(r.fc().snapshot()));

                // ---------------------------------------------------------- 1. found by name; CONTROL ROVER
                javax.swing.JComboBox<?> phones = ui.all(javax.swing.JComboBox.class).get(0);
                ui.until(ROVER + " in the PHONE list", 30_000, () -> item(phones, ROVER) != null);
                step(rig, "PHONE list offers " + item(phones, ROVER));
                FleetScenario.openFleet(ui);
                Window map = ui.window(BaselineFleetKit.MAP);
                ui.until(ROVER + "'s FLEET row", 20_000, () -> Ui.edt(() -> RoverWalkAccess.fleetRowGround(map, ROVER)) != null);
                rig.check(Boolean.TRUE.equals(Ui.edt(() -> RoverWalkAccess.fleetRowGround(map, ROVER))), "the FLEET row is a ground vehicle's (wheels)");
                ui.shot("the rover in FLEET");
                step(rig, "FLEET row for " + ROVER + " with the ground mark");
                ui.front(main);

                ui.choose(phones, item(phones, ROVER));
                ui.click("CONTROL ROVER");
                ui.until("LINK READY in the header", 25_000, () -> ui.has("LINK READY"));
                ui.waitForControl("DISCONNECT", 10_000);
                rig.check(shownIn(ui, main, "DISCONNECT") && !shownIn(ui, main, "STANDBY MODE"), "DISCONNECT, not STANDBY MODE, for a rover");
                rig.check(!shownIn(ui, main, "DEEP SLEEP") && !shownIn(ui, main, "CHECK EVERY"), "no DEEP SLEEP or CHECK EVERY for a rover");
                rig.check(!Ui.edt(() -> RoverWalkAccess.horizonOn(main)), "no artificial horizon on a rover's OSD");
                rig.check("DRIVE".equals(Ui.edt(() -> RoverWalkAccess.timerWord(main))), "the OSD's timer says DRIVE");
                List<String> bar = Ui.edt(() -> RoverWalkAccess.modeButtons(main));
                rig.check(!bar.contains("STP") && !bar.contains("GO") && !bar.contains("LAND"), "no STOP / GO / LAND for a rover on the mode bar: " + bar);
                // round 10: the controller card is gone - SETUP > Set up the controller names the pad that drives; how a
                // rover arms is the OSD's NOT ARMED / HOLD [Menu] TO ARM (step 2), never the drone's ARM SWITCH NOT READ
                Window setup = BaselineToolsCalibrationScenario.openSetup(ui);
                ui.until("the controller's setup names the pad", 8000, () -> ui.sees("IN USE NOW: Xbox Controller (pad)"));
                rig.check(!ui.sees("ARM SWITCH NOT READ"), "no drone arm-switch words");
                ui.closeWindow(setup);
                step(rig, "CONTROL ROVER: LINK READY, DISCONNECT (no STANDBY MODE, no DEEP SLEEP), no horizon, DRIVE timer, mode bar " + bar
                        + "; SETUP > Set up the controller: IN USE NOW: Xbox Controller (pad) (no ARM SWITCH NOT READ)");

                // ---------------------------------------------------------- 2. the picture and the OSD, disarmed
                ui.until("the rover's picture", 30_000, () -> Ui.edt(() -> RoverWalkAccess.hasPicture(main)));
                PaintedWords.Painted p = untilPainted(rig, main, "volts per cell and battery % on the picture", 20_000,
                        w -> first(w, CELL) != null && first(w, PERCENT) != null);
                double packV = r.fc().snapshot().batteryV();
                double cell = Double.parseDouble(first(p, CELL).replace("V", ""));
                int pct = Integer.parseInt(first(p, PERCENT).replace("%", ""));
                rig.check(Math.abs(cell - packV / 4) < 0.05, "volts per cell = the pack's " + fmt(packV) + " V / 4 cells: " + first(p, CELL));
                double wantPct = Math.max(0, Math.min(100, (packV / 4 - 3.0) / 1.1 * 100));
                rig.check(Math.abs(pct - wantPct) <= 3, "battery % by the pilot's line (3.00 V 0 %, 4.10 V 100 %): " + pct + " % (about " + Math.round(wantPct) + ")");
                rig.check(p.words().stream().noneMatch(w -> w.text().toUpperCase(Locale.ROOT).contains("MAH/KM")), "no mAh/km on a rover's picture");
                rig.check(p.has("/CELL"), "\"/CELL\" beside the figure");
                ui.shot("the rover's picture, disarmed");
                step(rig, "picture up; OSD " + first(p, CELL) + "/CELL, " + first(p, PERCENT) + " (pack " + fmt(packV) + " V), no mAh/km; painted: " + summary(p));

                pad.axis(PadState.RIGHT_TRIGGER, triggerFor(0.5));
                p = untilPainted(rig, main, "NOT ARMED and HOLD [Menu] TO ARM on the picture", 6000,
                        w -> w.has("NOT ARMED") && w.words().stream().anyMatch(x -> x.text().startsWith("HOLD")) && w.has("TO ARM"));
                rig.check(p.find("NOT ARMED").is(RoverWalkAccess.osdRed()), "NOT ARMED in the OSD's red");
                ui.shot("a trigger on the disarmed rover: NOT ARMED");
                Ui.pause(800);
                VirtualArduRover.Snapshot s = r.fc().snapshot();
                rig.check(!s.armed() && s.speedMs() < 0.05, "nothing moves with the trigger in, disarmed: " + describe(s));
                pad.rest();
                step(rig, "RT 50 % disarmed: warnings box " + p.texts().stream().filter(t -> t.contains("ARM") || t.startsWith("HOLD")).toList()
                        + " (the Menu sign drawn between HOLD and TO ARM); the rover stands");

                // ---------------------------------------------------------- 3. the ROVER menu, disarmed
                roverMenu(rig, main, r, pad);

                // ---------------------------------------------------------- 4. arming from the pad
                pad.hold(PadState.MENU, 300);
                Ui.pause(1700);
                rig.check(!r.fc().snapshot().armed(), "Menu tapped (0.3 s): not armed");
                pad.axis(PadState.RIGHT_TRIGGER, triggerFor(0.5));
                pad.hold(PadState.MENU, 1400);
                p = untilPainted(rig, main, "ARM refused on the picture", 4000, w -> w.words().stream().anyMatch(x -> x.text().startsWith("ARM refused")));
                rig.check(!r.fc().snapshot().armed(), "not armed with a trigger in");
                String refused = p.words().stream().filter(x -> x.text().startsWith("ARM refused")).findFirst().map(PaintedWords.Word::text).orElse("");
                pad.rest();
                Ui.pause(500);
                step(rig, "Menu tapped: not armed; Menu held with RT in: \"" + refused + "\", not armed");

                pad.hold(PadState.MENU, 1300);
                ui.until("the rover armed", 6000, () -> r.fc().snapshot().armed());
                ui.until("the rover in MANUAL", 6000, () -> r.fc().snapshot().mode() == RoverRules.MODE_MANUAL);
                p = untilPainted(rig, main, "NOT ARMED gone from the picture", 5000, w -> !w.has("NOT ARMED"));
                ui.shot("armed: MANUAL");
                step(rig, "Menu held 1.3 s: ARMED, " + RoverRules.modeName(r.fc().snapshot().mode()) + "; painted: " + summary(p));

                // ---------------------------------------------------------- 5. driving
                VirtualArduRover.Snapshot before = r.fc().snapshot();
                pad.axis(PadState.RIGHT_TRIGGER, triggerFor(0.5));
                pad.axis(PadState.LEFT_X, 0.6f);
                ui.until("the rover moving", 6000, () -> r.fc().snapshot().speedMs() > 0.5);
                Ui.pause(2500);
                VirtualArduRover.Snapshot moving = r.fc().snapshot();
                double turned = angle(moving.headingDeg() - before.headingDeg());
                double went = metres(before, moving);
                rig.check(moving.rcIn()[2] > 1500, "throttle (RC2) forward of 1500: " + moving.rcIn()[2]);
                rig.check(moving.rcIn()[1] > 1500, "steering (RC1) right of 1500 for the stick right: " + moving.rcIn()[1]);
                rig.check(went > 1.5, "the rover drove: " + fmt(went) + " m");
                rig.check(turned > 10, "stick right: the rover turns right (heading grows): " + fmt(turned) + " deg");
                ui.shot("driving: RT 50 %, stick right");
                pad.rest();
                ui.until("the rover standing again", 10_000, () -> r.fc().snapshot().speedMs() < 0.1);
                step(rig, "RT 50 % + left stick right 0.6: RC1 " + moving.rcIn()[1] + ", RC2 " + moving.rcIn()[2] + ", " + fmt(moving.speedMs())
                        + " m/s, " + fmt(went) + " m, heading +" + fmt(turned) + " deg; let go: standing");

                // the throttle limit: D-pad right / left, THROTTLE n % on the picture for a while
                int limit0 = r.state().throttleLimitPct;
                pad.tap(PadState.DPAD_RIGHT);
                ui.until("the rover's throttle limit up 5 %", 4000, () -> r.state().throttleLimitPct == limit0 + 5);
                p = untilPainted(rig, main, "THROTTLE " + (limit0 + 5) + " % on the picture", 3000, w -> w.has("THROTTLE " + (limit0 + 5)));
                ui.shot("D-pad right: THROTTLE " + (limit0 + 5) + " %");
                pad.tap(PadState.DPAD_LEFT);
                pad.tap(PadState.DPAD_LEFT);
                ui.until("the rover's throttle limit down 10 %", 4000, () -> r.state().throttleLimitPct == limit0 - 5);
                untilPainted(rig, main, "THROTTLE " + (limit0 - 5) + " % on the picture", 3000, w -> w.has("THROTTLE " + (limit0 - 5)));
                pad.tap(PadState.DPAD_RIGHT);
                ui.until("the throttle limit back", 4000, () -> r.state().throttleLimitPct == limit0);
                untilPainted(rig, main, "THROTTLE n % gone from the picture after a while", 8000, w -> w.words().stream().noneMatch(x -> x.text().startsWith("THROTTLE ")));
                step(rig, "D-pad right / left / left / right: throttle limit " + limit0 + " -> " + (limit0 + 5) + " -> " + (limit0 - 5) + " -> " + limit0
                        + " % on the rover, THROTTLE n % on the picture, gone after a while");

                // the diffs and the lights: X / B / Y, on the picture
                int amber0 = strokes(painted(main), RoverWalkAccess.diffColour());
                pad.tap(PadState.X);
                ui.until("the front diff locked", 8000, () -> r.state().aux[RoverWire.FRONT_DIFF] == RoverWire.POS_ON);
                p = untilPainted(rig, main, "the diff light on the picture", 4000, w -> strokes(w, RoverWalkAccess.diffColour()) > amber0 + 2);
                int amberFront = strokes(p, RoverWalkAccess.diffColour());
                ui.shot("X: front diff locked");
                Ui.pause(1500); // the settle time before the next switch
                pad.tap(PadState.B);
                ui.until("the rear diff locked", 8000, () -> r.state().aux[RoverWire.REAR_DIFF] == RoverWire.POS_ON);
                p = untilPainted(rig, main, "the diff light with both axles crossed", 4000, w -> strokes(w, RoverWalkAccess.diffColour()) > amberFront);
                ui.shot("B: both diffs locked");
                Ui.pause(1500);
                int lamp0 = strokes(painted(main), RoverWalkAccess.lampColour());
                pad.tap(PadState.Y);
                ui.until("the lights on", 6000, () -> r.state().aux[RoverWire.LIGHTS] == RoverWire.POS_ON);
                p = untilPainted(rig, main, "the lamp on the picture", 4000, w -> strokes(w, RoverWalkAccess.lampColour()) >= lamp0 + 3);
                ui.shot("Y: lights on");
                VirtualArduRover.Snapshot sw = r.fc().snapshot();
                step(rig, "X, B, Y: front diff, rear diff, lights ON on the rover (outputs 3/4/5: " + sw.servo()[2] + " / " + sw.servo()[3] + " / " + sw.servo()[4]
                        + "), the diff light and the lamp on the picture (amber strokes " + amber0 + " -> " + amberFront + " -> " + strokes(p, RoverWalkAccess.diffColour()) + ")");
                Ui.pause(1500);
                pad.tap(PadState.X);
                ui.until("the front diff open", 8000, () -> r.state().aux[RoverWire.FRONT_DIFF] == RoverWire.POS_OFF);
                Ui.pause(1500);
                pad.tap(PadState.B);
                ui.until("the rear diff open", 8000, () -> r.state().aux[RoverWire.REAR_DIFF] == RoverWire.POS_OFF);
                pad.tap(PadState.Y);
                ui.until("the lights off", 6000, () -> r.state().aux[RoverWire.LIGHTS] == RoverWire.POS_OFF);
                untilPainted(rig, main, "no diff light, no lamp on the picture", 5000,
                        w -> strokes(w, RoverWalkAccess.diffColour()) <= amber0 && strokes(w, RoverWalkAccess.lampColour()) <= lamp0);
                step(rig, "X, B, Y again: both diffs open, lights off; the diff light and the lamp gone");
                Ui.pause(1500);

                // MANUAL / SPEED: the left-stick click
                pad.tap(PadState.LEFT_THUMB);
                ui.until("SPEED on the rover", 6000, () -> r.fc().snapshot().mode() == RoverRules.MODE_ACRO);
                p = untilPainted(rig, main, "SPEED on the picture", 4000, w -> w.has("SPEED"));
                ui.shot("left-stick click: SPEED");
                pad.tap(PadState.LEFT_THUMB);
                ui.until("MANUAL on the rover", 6000, () -> r.fc().snapshot().mode() == RoverRules.MODE_MANUAL);
                untilPainted(rig, main, "MANUAL on the picture", 4000, w -> w.has("MANUAL"));
                step(rig, "left-stick click: SPEED (ArduRover ACRO) on the rover and the picture; again: MANUAL");

                // ---------------------------------------------------------- 6. the camera
                double yaw0 = r.fc().snapshot().gimbalYawDeg();
                pad.axis(PadState.RIGHT_X, 0.8f);
                Ui.pause(1200);
                pad.rest();
                ui.until("the gimbal turned right", 4000, () -> angle(r.fc().snapshot().gimbalYawDeg() - yaw0) > 5);
                double yaw1 = r.fc().snapshot().gimbalYawDeg();
                // the yaw dial draws the rover's reported gimbal yaw (its figure is drawn as shapes: not read here, pictured)
                ui.until("the window's rover state with the new yaw (the yaw dial's)", 4000, () -> dialYaw(main) != null && Math.abs(angle(dialYaw(main) - yaw1)) < 3);
                ui.shot("right stick: the camera turned right");
                step(rig, "right stick right 1.2 s: the gimbal's yaw " + fmt(yaw0) + " -> " + fmt(yaw1) + " deg, the window's yaw dial has " + fmt(dialYaw(main)));
                double zoom0 = r.fc().snapshot().zoomPct();
                pad.hold(PadState.RB, 1500);
                ui.until("the camera zoomed in", 4000, () -> r.fc().snapshot().zoomPct() > zoom0 + 1);
                p = untilPainted(rig, main, "the zoom (n.n x) on the picture, above 1.0 x", 5000, w -> first(w, ZOOM) != null && !"1.0 x".equals(first(w, ZOOM)));
                String zoomIn = first(p, ZOOM);
                ui.shot("RB: zoomed in " + zoomIn);
                double zoom1 = r.fc().snapshot().zoomPct();
                pad.hold(PadState.LB, 2500);
                ui.until("the camera zoomed out", 4000, () -> r.fc().snapshot().zoomPct() < zoom1 - 1);
                step(rig, "RB 1.5 s: zoom " + fmt(zoom0) + " -> " + fmt(zoom1) + " % (picture " + zoomIn + "); LB 2.5 s: " + fmt(r.fc().snapshot().zoomPct()) + " %");
                pad.tap(PadState.DPAD_DOWN);
                ui.until("the camera looking back (as far as the mount turns, 135)", 8000, () -> Math.abs(angle(r.fc().snapshot().gimbalYawDeg())) > 130);
                ui.until("the window's yaw dial looking back with it", 5000, () -> dialYaw(main) != null && Math.abs(dialYaw(main)) > 120
                        && Math.abs(angle(dialYaw(main) - r.fc().snapshot().gimbalYawDeg())) < 4);
                double back = r.fc().snapshot().gimbalYawDeg(), backDial = dialYaw(main);
                ui.shot("D-pad down: looking back");
                pad.tap(PadState.DPAD_UP);
                ui.until("the camera looking forward", 8000, () -> Math.abs(angle(r.fc().snapshot().gimbalYawDeg())) < 10);
                step(rig, "D-pad down: gimbal yaw " + fmt(back) + " deg (back; the window's dial " + fmt(backDial) + "); D-pad up: "
                        + fmt(r.fc().snapshot().gimbalYawDeg()) + " deg (forward)");
                int focus0 = r.fc().autofocuses();
                pad.tap(PadState.RIGHT_THUMB);
                ui.until("the camera's autofocus", 4000, () -> r.fc().autofocuses() > focus0);
                p = untilPainted(rig, main, "FOCUS on the picture", 3000, w -> w.has("FOCUS"));
                step(rig, "right-stick click: autofocus taken by the camera (" + r.fc().autofocuses() + "), FOCUS on the picture");
                pad.tap(PadState.A);
                ui.until("TRACK on", 5000, () -> !"OFF".equals(Ui.edt(() -> RoverWalkAccess.trackMode(main))));
                p = untilPainted(rig, main, "TRACK on the picture", 3000, w -> w.has("TRACK"));
                ui.shot("A: TRACK");
                String trackMode = Ui.edt(() -> RoverWalkAccess.trackMode(main));
                pad.tap(PadState.A);
                ui.until("TRACK off", 5000, () -> "OFF".equals(Ui.edt(() -> RoverWalkAccess.trackMode(main))));
                untilPainted(rig, main, "TRACK gone from the picture", 3000, w -> !w.has("TRACK"));
                step(rig, "A: tracking " + trackMode + ", TRACK on the picture; A again: OFF, TRACK gone");

                // ---------------------------------------------------------- 7. GO HERE from the map; a trigger ends it
                goHereAndCancel(rig, main, r, pad);

                // ---------------------------------------------------------- 8. the link cut and back
                linkCutAndBack(rig, main, r, pad, wire[0]);

                // ---------------------------------------------------------- 9. disarm; armed again, DISCONNECT
                pad.rest();
                Ui.pause(600);
                pad.hold(PadState.MENU, 1300);
                ui.until("the rover disarmed", 6000, () -> !r.fc().snapshot().armed());
                ui.until("DISARMED in the window's rover state", 4000, () -> "DISARMED".equals(Ui.edt(() -> RoverWalkAccess.state(main))));
                ui.shot("Menu held: disarmed");
                step(rig, "Menu held 1.3 s: DISARMED");
                Ui.pause(1000);
                pad.hold(PadState.MENU, 1300);
                ui.until("the rover armed again", 6000, () -> r.fc().snapshot().armed());
                Ui.pause(1500);
                int dialogs = dialogs(ui).size();
                ui.click("DISCONNECT");
                long asked = System.currentTimeMillis() + 3000;
                boolean question = false;
                while (System.currentTimeMillis() < asked && !question) {
                    question = dialogs(ui).size() > dialogs;
                    Ui.pause(100);
                }
                rig.check(!question, "DISCONNECT on an armed rover asks nothing: " + dialogTitles(ui));
                ui.until("the rover disarmed by DISCONNECT", 6000, () -> !r.fc().snapshot().armed());
                ui.until("CONTROL ROVER again", 15_000, () -> ui.has("CONTROL ROVER"));
                rig.check(!ui.has("LINK READY"), "the link ended");
                ui.shot("DISCONNECT: ended");
                step(rig, "armed again, DISCONNECT: no question, the rover disarmed, the link ended (CONTROL ROVER again)");
            });
        } finally {
            if (wire[0] != null) wire[0].close();
            if (rover[0] != null) rover[0].close();
            GamepadInput.use(null);
            System.clearProperty("draupne.mark");
            try {
                Path log = de.droiddrone.bench.Sandbox.runRoot().resolve("rover-walk-steps.txt");
                Files.write(log, steps, StandardCharsets.UTF_8);
            } catch (Exception ignored) {
                // the film has the same lines
            }
        }
    }

    // ------------------------------------------------------------------ the ROVER menu

    /** Its sections, as the menu names them (round 9: rows that turn the menu to the section's page). */
    static final List<String> SECTIONS = List.of("DRIVING", "CAMERA", "HOME", "PARKED", "WARNINGS", "BOOT");

    /** The rows of the open ROVER menu's page (the one with a row beginning so), as the pilot reads them. */
    private static List<String> roverRows(Ui ui, String start) {
        javax.swing.JMenuItem any = LabSceneKit.menuRow(ui, start);
        return Ui.edt(() -> {
            List<String> out = new ArrayList<>();
            java.awt.Container menu = any == null ? null : any.getParent();
            if (menu != null) for (Component c : menu.getComponents()) {
                String t = Ui.textOf(c);
                if (t != null && !t.isBlank()) out.add(t);
            }
            return out;
        });
    }

    /** A click on the - (-1) or + (1) of the open page's row of steps that begins with these words. */
    private static void stepRow(Ui ui, String start, int step) {
        javax.swing.JMenuItem row = LabSceneKit.menuRow(ui, start);
        java.awt.Point at = Ui.edt(() -> de.droiddrone.pc.gui.BenchAccess.step(row, step));
        ui.clickAt(row, at.x, at.y);
    }

    /** The value the open page's row of steps that begins with these words shows. */
    private static String stepValue(Ui ui, String start) {
        javax.swing.JMenuItem row = LabSceneKit.menuRow(ui, start);
        return row == null ? null : Ui.edt(() -> de.droiddrone.pc.gui.BenchAccess.stepValue(row));
    }

    private void roverMenu(AppRig rig, Window main, VirtualRover r, BenchPad pad) {
        Ui ui = rig.ui;
        for (String section : SECTIONS) {
            openRoverMenu(ui);
            ui.until("the ROVER menu's " + section, 5000, () -> LabSceneKit.menuRow(ui, section) != null);
            ui.click(LabSceneKit.menuRow(ui, section));
            ui.until(section + "'s page", 5000, () -> LabSceneKit.menuRow(ui, section + " Back to") != null);
            List<String> rows = roverRows(ui, section + " Back to");
            ui.shot("ROVER > " + section);
            rig.check(rows.size() > 1, "ROVER > " + section + " shows its rows: " + rows);
            closeMenus(ui);
            String left = leftOver(ui, main);
            rig.check(left == null, "ROVER > " + section + " closed, nothing of it left on the window: " + left);
            step(rig, "ROVER > " + section + ": " + rows + "; closed, nothing left");
        }

        // WARNINGS > Battery cells: the per-cell figure follows
        String cells4 = first(painted(main), CELL);
        double packV = r.fc().snapshot().batteryV();
        openRoverMenu(ui);
        ui.click(LabSceneKit.menuRow(ui, "WARNINGS"));
        ui.until("Battery cells in WARNINGS", 4000, () -> "4S".equals(stepValue(ui, "BATTERY CELLS")));
        stepRow(ui, "BATTERY CELLS", 1);
        stepRow(ui, "BATTERY CELLS", 1);
        ui.until("6S", 4000, () -> "6S".equals(stepValue(ui, "BATTERY CELLS")));
        ui.shot("ROVER > WARNINGS > Battery cells");
        closeMenus(ui);
        PaintedWords.Painted p = untilPainted(rig, main, "volts per cell for 6 cells", 5000, w -> {
            String c = first(w, CELL);
            return c != null && Math.abs(Double.parseDouble(c.replace("V", "")) - packV / 6) < 0.05;
        });
        String cells6 = first(p, CELL);
        ui.shot("6 cells: " + cells6 + "/CELL");
        String setting = settingFor(rig, "6");
        rig.check(setting != null, "the cell count kept per rover in the settings: " + setting);
        openRoverMenu(ui);
        ui.click(LabSceneKit.menuRow(ui, "WARNINGS"));
        ui.until("Battery cells: 6S in WARNINGS", 4000, () -> "6S".equals(stepValue(ui, "BATTERY CELLS")));
        stepRow(ui, "BATTERY CELLS", -1);
        stepRow(ui, "BATTERY CELLS", -1);
        ui.until("4S again", 4000, () -> "4S".equals(stepValue(ui, "BATTERY CELLS")));
        closeMenus(ui);
        untilPainted(rig, main, "volts per cell for 4 cells again", 5000, w -> {
            String c = first(w, CELL);
            return c != null && Math.abs(Double.parseDouble(c.replace("V", "")) - packV / 4) < 0.05;
        });
        step(rig, "ROVER > WARNINGS > Battery cells: 6S -> " + cells6 + "/CELL (was " + cells4 + ", pack " + fmt(packV) + " V; kept as " + setting + "); 4S again");

        // CALIBRATION: "Rover calibration" opens, its 3D pad drawn, and follows the left stick swept end to end. Until 3 Dec
        // its first paint held the window's thread 0.6 - 0.7 s (the pad rendered on it: runs W-r1 / W-r2 / W-defects); the
        // window's slowest answer from the click to the close is measured here (the bench calls 500 ms a freeze)
        long[] slowest = {0};
        java.util.concurrent.atomic.AtomicBoolean probing = new java.util.concurrent.atomic.AtomicBoolean(true);
        Thread probe = new Thread(() -> {
            while (probing.get()) {
                long t = System.nanoTime();
                try {
                    javax.swing.SwingUtilities.invokeAndWait(() -> { });
                } catch (Exception e) {
                    return;
                }
                slowest[0] = Math.max(slowest[0], (System.nanoTime() - t) / 1_000_000);
                Ui.pause(20);
            }
        }, "walkCalibrationProbe");
        openRoverMenu(ui);
        probe.setDaemon(true);
        probe.start();
        Window cal;
        long clicked, padAfter;
        try {
            clicked = System.nanoTime();
            ui.click(LabSceneKit.menuRow(ui, "CALIBRATION"));
            // round 10: CALIBRATION opens SETUP > Set up the controller, CALIBRATE FOR A ROVER the rover's calibration
            ui.until("SETUP > Set up the controller", 6000, () -> ui.window("Set up the controller") != null);
            Window setupScreen = ui.window("Set up the controller");
            ui.click(BaselineToolsKit.in(ui, setupScreen, "CALIBRATE FOR A ROVER"));
            ui.until("the rover calibration's window", 6000, () -> ui.window("Rover calibration") != null);
            cal = ui.window("Rover calibration");
            ui.until("the calibration's 3D pad drawn", 10_000, () -> Ui.edt(() -> RoverCalibrationWalkAccess.padPictureShown(cal)));
            padAfter = (System.nanoTime() - clicked) / 1_000_000; // the pad's first picture, rendered off the window's thread
            for (int i = 0; i <= 40; i++) { // the left stick swept, each reading a new picture of the pad
                pad.axis(PadState.LEFT_X, (float) Math.sin(i * Math.PI / 20));
                Ui.pause(40);
            }
            pad.rest();
            ui.shot("ROVER > CALIBRATION");
            ui.closeWindow(cal);
            ui.until("the calibration's window closed", 6000, () -> ui.window("Rover calibration") == null);
            ui.closeWindow(setupScreen);
            ui.until("the controller's setup closed", 6000, () -> ui.window("Set up the controller") == null);
        } finally {
            probing.set(false);
        }
        try {
            probe.join(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        rig.check(slowest[0] < Watch.FREEZE_MS, "the window answered within " + Watch.FREEZE_MS + " ms while the rover calibration opened and its pad moved: " + slowest[0] + " ms");
        String left = leftOver(ui, main);
        rig.check(left == null, "ROVER > CALIBRATION closed, nothing of the menu left: " + left);
        step(rig, "ROVER > CALIBRATION: \"Rover calibration\" opened, its 3D pad drawn " + padAfter + " ms after the click, the left stick swept 1.6 s, closed; "
                + "the window's slowest answer meanwhile " + slowest[0] + " ms");
    }

    /** MENU (if its row is folded) and ROVER pressed: the ROVER menu open. */
    private static void openRoverMenu(Ui ui) {
        closeMenus(ui);
        MenusScenario.open(ui, "ROVER");
        ui.until("the ROVER menu", 5000, () -> LabSceneKit.menuRow(ui, "DRIVING") != null);
    }

    /** Esc until no menu is open. */
    private static void closeMenus(Ui ui) {
        for (int i = 0; i < 4 && popupShowing(ui); i++) {
            ui.key(KeyEvent.VK_ESCAPE);
            Ui.pause(150);
        }
    }

    private static boolean popupShowing(Ui ui) {
        return ui.all(JPopupMenu.class).stream().anyMatch(c -> Ui.edt(c::isShowing));
    }

    /**
     * A second after a menu closed: what is left of it - a menu still showing, its wipe's picture still on the window
     * ("menu ghosts"), a window of a menu's still up - or null for nothing.
     */
    private static String leftOver(Ui ui, Window main) {
        Ui.pause(1000);
        List<String> left = new ArrayList<>();
        if (popupShowing(ui)) left.add("a menu still open");
        for (Window w : ui.windows()) {
            int pictures = Ui.edt(() -> RoverWalkAccess.menuPictures(w));
            if (pictures > 0) left.add(pictures + " menu picture(s) on \"" + title(w) + "\"");
            if (!(w instanceof Frame) && !(w instanceof Dialog)) {
                boolean menuWindow = Ui.edt(() -> hasMenuParts(w));
                if (menuWindow) left.add("a menu's window still showing at " + Ui.edt(w::getBounds));
            }
        }
        return left.isEmpty() ? null : String.join("; ", left);
    }

    private static boolean hasMenuParts(Component c) {
        if (c instanceof JPopupMenu || c instanceof javax.swing.JMenuItem) return c.isShowing();
        if (c instanceof java.awt.Container k) for (Component x : k.getComponents()) if (hasMenuParts(x)) return true;
        return false;
    }

    private static String title(Window w) {
        return Ui.edt(() -> w instanceof Frame f ? f.getTitle() : w instanceof Dialog d ? d.getTitle() : w.getClass().getSimpleName());
    }

    /** The settings line that keeps this rover's cell count (value as given), or null. */
    private static String settingFor(AppRig rig, String value) {
        try {
            for (var e : rig.settingsOnDisk().entrySet()) {
                String k = e.getKey().toLowerCase(Locale.ROOT);
                if (k.contains(ROVER.toLowerCase(Locale.ROOT)) && k.contains("cell") && value.equals(e.getValue())) return e.getKey() + "=" + e.getValue();
            }
        } catch (java.io.IOException ignored) {
            // said as none
        }
        return null;
    }

    // ------------------------------------------------------------------ self-driving from the map

    private void goHereAndCancel(AppRig rig, Window main, VirtualRover r, BenchPad pad) {
        Ui ui = rig.ui;
        pad.rest();
        Window mapWindow = BaselineToolsKit.mapWindow(ui);
        Component map = BaselineToolsKit.mapIn(ui, mapWindow);
        VirtualArduRover.Snapshot at = r.fc().snapshot();
        double tLat = at.lat() + 30 / 111_320.0, tLon = at.lon();
        Point pt = BaselineToolsKit.onMap(map, tLat, tLon);
        Point first = pt;
        if (first == null || !Ui.edt(() -> map.contains(first))) {
            BaselineMapDronesScenario.centreOn(ui, at.lat(), at.lon());
            ui.front(mapWindow);
            pt = BaselineToolsKit.onMap(map, tLat, tLon);
        }
        Point click = pt;
        rig.check(click != null && Ui.edt(() -> map.contains(click)), "the point 30 m north of the rover is on the map: " + click);
        ui.rightClickAt(map, click.x, click.y);
        ui.until("the map's right-click menu", 5000, () -> popupShowing(ui));
        String item = FleetScenario.menuRow(ui, "GO HERE");
        ui.shot("the map's right-click: " + item);
        ui.click(item);
        ui.until("the GO HERE box", 6000, () -> LabSceneKit.dialog(ui, "GO HERE: " + ROVER) != null);
        Window box = LabSceneKit.dialog(ui, "GO HERE: " + ROVER);
        Component go = BaselineToolsKit.in(ui, box, "GO");
        ui.until("GO in the box pressable", 6000, () -> ui.whyNotPressable(go, null) == null);
        ui.shot("the GO HERE box");
        ui.click(go);
        ui.until("the rover driving itself (GUIDED)", 8000, () -> r.fc().snapshot().mode() == RoverRules.MODE_GUIDED);
        ui.until("the rover moving by itself", 10_000, () -> r.fc().snapshot().speedMs() > 0.3);
        double from = metres(at.lat(), at.lon(), tLat, tLon);
        // it turns towards the point first (it stood facing elsewhere): closer by 3 m within 15 s
        ui.until("the rover on its way to the point (3 m closer)", 15_000, () -> {
            VirtualArduRover.Snapshot q = r.fc().snapshot();
            return metres(q.lat(), q.lon(), tLat, tLon) < from - 3;
        });
        VirtualArduRover.Snapshot self = r.fc().snapshot();
        double toPoint = metres(self.lat(), self.lon(), tLat, tLon);
        rig.check(self.mode() == RoverRules.MODE_GUIDED, "still driving itself: " + RoverRules.modeName(self.mode()));
        ui.front(main);
        ui.shot("GO HERE: driving itself");
        step(rig, "map right-click \"" + item + "\", the GO HERE box's GO: GUIDED, " + fmt(self.speedMs()) + " m/s, " + fmt(toPoint) + " m to go of "
                + fmt(from));

        pad.axis(PadState.RIGHT_TRIGGER, triggerFor(0.3));
        long pressed = System.currentTimeMillis();
        ui.until("HOLD after the trigger", 3000, () -> r.fc().snapshot().mode() == RoverRules.MODE_HOLD);
        long held = System.currentTimeMillis() - pressed;
        PaintedWords.Painted p = untilPainted(rig, main, "CANCELLED on the picture", 4000, w -> w.words().stream().anyMatch(x -> x.text().contains("CANCELLED")));
        ui.shot("the trigger: self-driving ended");
        Ui.pause(800);
        rig.check(r.fc().snapshot().mode() == RoverRules.MODE_HOLD, "still HOLD while the trigger is held: " + RoverRules.modeName(r.fc().snapshot().mode()));
        pad.rest();
        ui.until("the driver's MANUAL once the trigger is let go", 5000, () -> r.fc().snapshot().mode() == RoverRules.MODE_MANUAL);
        String cancelled = p.words().stream().filter(x -> x.text().contains("CANCELLED")).findFirst().map(PaintedWords.Word::text).orElse("");
        step(rig, "RT 30 %: HOLD after " + held + " ms, \"" + cancelled + "\" on the picture, HOLD while held; let go: MANUAL");
        // driven by the pad again
        pad.axis(PadState.RIGHT_TRIGGER, triggerFor(0.4));
        ui.until("the pad drives again", 6000, () -> r.fc().snapshot().speedMs() > 0.3);
        pad.rest();
        ui.until("standing", 10_000, () -> r.fc().snapshot().speedMs() < 0.1);
        step(rig, "RT again: the pad drives; let go: standing");
    }

    // ------------------------------------------------------------------ the link cut and back

    private void linkCutAndBack(AppRig rig, Window main, VirtualRover r, BenchPad pad, Wire wire) {
        Ui ui = rig.ui;
        pad.axis(PadState.RIGHT_TRIGGER, triggerFor(0.4));
        ui.until("driving before the cut", 6000, () -> r.fc().snapshot().speedMs() > 0.3);
        // one way first: the PC's frames lost, the rover's own word still comes - the rover says LINK LOST itself
        wire.rule((toPhone, d, len) -> toPhone ? Wire.Rule.LOST : 0);
        long cut = System.currentTimeMillis();
        ui.until("the rover holding by its link-loss rule", 4000, () -> r.fc().snapshot().mode() == RoverRules.MODE_HOLD);
        long holdMs = System.currentTimeMillis() - cut;
        PaintedWords.Painted p = untilPainted(rig, main, "LINK LOST on the picture (the rover's word)", 8000, w -> w.words().stream().anyMatch(x -> x.text().contains("LINK LOST")));
        String lost = p.words().stream().filter(x -> x.text().contains("LINK LOST")).findFirst().map(PaintedWords.Word::text).orElse("");
        ui.shot("the link cut one way: LINK LOST");
        ui.until("the rover stopped while cut", 10_000, () -> r.fc().snapshot().speedMs() < 0.1);
        step(rig, "the wire cut PC -> rover with RT 40 % held: the rover in HOLD after " + holdMs + " ms, \"" + lost + "\" on the picture, the rover stopped");
        // then both ways: the PC hears nothing - its own words for it
        wire.rule((toPhone, d, len) -> Wire.Rule.LOST);
        p = untilPainted(rig, main, "NO LINK on the picture (nothing heard)", 8000, w -> w.words().stream().anyMatch(x -> x.text().contains("NO LINK")));
        String none = p.words().stream().filter(x -> x.text().contains("NO LINK")).findFirst().map(PaintedWords.Word::text).orElse("");
        ui.shot("the link cut both ways: NO LINK");
        step(rig, "the wire cut both ways: \"" + none + "\" on the picture; all painted: " + summary(p));
        Ui.pause(1500);
        wire.clear();
        long back = System.currentTimeMillis();
        ui.until("the rover's state fresh again", 20_000, () -> RoverWalkAccess.roverState(main) != null && ui.has("LINK READY"));
        long backMs = System.currentTimeMillis() - back;
        // the trigger still held: no jump
        long end = System.currentTimeMillis() + 2500;
        double most = 0;
        while (System.currentTimeMillis() < end) {
            most = Math.max(most, r.fc().snapshot().speedMs());
            Ui.pause(50);
        }
        rig.check(most < 0.1, "the link back with the trigger still held: no jump (fastest " + fmt(most) + " m/s)");
        rig.check(r.fc().snapshot().mode() == RoverRules.MODE_HOLD, "HOLD while the trigger is held: " + RoverRules.modeName(r.fc().snapshot().mode()));
        untilPainted(rig, main, "LINK LOST and NO LINK gone from the picture", 8000,
                w -> w.words().stream().noneMatch(x -> x.text().contains("LINK LOST") || x.text().contains("NO LINK")));
        pad.rest();
        ui.until("the driver's MANUAL once the trigger is let go", 6000, () -> r.fc().snapshot().mode() == RoverRules.MODE_MANUAL);
        pad.axis(PadState.RIGHT_TRIGGER, triggerFor(0.4));
        ui.until("driving again", 6000, () -> r.fc().snapshot().speedMs() > 0.3);
        ui.shot("the link back: driving again");
        pad.rest();
        ui.until("standing", 10_000, () -> r.fc().snapshot().speedMs() < 0.1);
        step(rig, "the wire healed: LINK READY and the rover's state again after " + backMs + " ms; trigger still held: no jump (fastest " + fmt(most)
                + " m/s), HOLD; let go: MANUAL; RT again: driving");
    }

    // ------------------------------------------------------------------ the picture

    /** The video with its OSD, painted once now. */
    private static PaintedWords.Painted painted(Window main) {
        return PaintedWords.of(Ui.edt(() -> RoverWalkAccess.video(main)));
    }

    /**
     * Paints the video until what is painted is as asked, and gives that paint; fails with a picture and the words
     * painted last when it is not within the time.
     */
    private PaintedWords.Painted untilPainted(AppRig rig, Window main, String what, long ms, Predicate<PaintedWords.Painted> ok) {
        long end = System.currentTimeMillis() + ms;
        PaintedWords.Painted p = painted(main);
        while (!ok.test(p)) {
            if (System.currentTimeMillis() > end) {
                rig.ui.shot("TIMED OUT after " + ms + " ms waiting for " + what);
                throw new AssertionError("Timed out after " + ms + " ms waiting for " + what + ". Painted on the video now: " + summary(p));
            }
            Ui.pause(150);
            p = painted(main);
        }
        return p;
    }

    /** The first word painted that is wholly this pattern. */
    static String first(PaintedWords.Painted p, Pattern pattern) {
        for (PaintedWords.Word w : p.words()) if (pattern.matcher(w.text().trim()).matches()) return w.text().trim();
        return null;
    }

    /** The gimbal yaw the window's yaw dial draws now (the rover's reported, degrees; null: no rover state). */
    static Double dialYaw(Window main) {
        RoverWire.State st = RoverWalkAccess.roverState(main);
        return st == null ? null : st.gimbalYawCd / 100.0;
    }

    /** Strokes in this colour. */
    static int strokes(PaintedWords.Painted p, java.awt.Color c) {
        int n = 0;
        for (PaintedWords.Stroked s : p.strokes()) if (s.colour().getRGB() == c.getRGB() || (s.colour().getRed() == c.getRed()
                && s.colour().getGreen() == c.getGreen() && s.colour().getBlue() == c.getBlue())) n++;
        return n;
    }

    /** The painted words in one line, for the step log. */
    static String summary(PaintedWords.Painted p) {
        List<String> t = new ArrayList<>(p.texts());
        String s = String.join(" | ", t);
        return s.length() > 900 ? s.substring(0, 900) + " ..." : s;
    }

    // ------------------------------------------------------------------ small things

    private static List<Window> dialogs(Ui ui) {
        List<Window> out = new ArrayList<>();
        for (Window w : ui.windows()) if (w instanceof Dialog) out.add(w);
        return out;
    }

    private static List<String> dialogTitles(Ui ui) {
        List<String> out = new ArrayList<>();
        for (Window w : dialogs(ui)) out.add(title(w));
        return out;
    }

    static String describe(VirtualArduRover.Snapshot s) {
        return (s.armed() ? "armed " : "disarmed ") + RoverRules.modeName(s.mode()) + String.format(Locale.ROOT, " at %.6f %.6f heading %.0f, %.1f m/s, pack %.2f V",
                s.lat(), s.lon(), s.headingDeg(), s.speedMs(), s.batteryV());
    }

    static String fmt(double v) {
        return String.format(Locale.ROOT, "%.2f", v);
    }

    /** -180 .. 180. */
    static double angle(double deg) {
        double a = ((deg % 360) + 540) % 360 - 180;
        return a;
    }

    static double metres(VirtualArduRover.Snapshot a, VirtualArduRover.Snapshot b) {
        return metres(a.lat(), a.lon(), b.lat(), b.lon());
    }

    static double metres(double lat1, double lon1, double lat2, double lon2) {
        double n = (lat2 - lat1) * 111_320.0, e = (lon2 - lon1) * 111_320.0 * Math.cos(Math.toRadians(lat1));
        return Math.hypot(n, e);
    }

    /** A control with these words is showing in this window (not another window's, not a hidden one). */
    static boolean shownIn(Ui ui, Window w, String words) {
        return ui.all(words).stream().anyMatch(c -> Ui.edt(() -> c.isShowing() && javax.swing.SwingUtilities.getWindowAncestor(c) == w));
    }

    /** The trigger axis (GLFW: -1 out .. 1 in) that PadMapper reads as this share of full throttle. */
    static float triggerFor(double share) {
        double t = de.droiddrone.pc.rover.PadMapper.TRIGGER_DEAD + share * (1 - de.droiddrone.pc.rover.PadMapper.TRIGGER_DEAD);
        return (float) (2 * t - 1);
    }

    /** The PHONE list's entry for this device (its text as shown), or null. */
    static String item(javax.swing.JComboBox<?> combo, String name) {
        return Ui.edt(() -> {
            for (int i = 0; i < combo.getItemCount(); i++) {
                String s = String.valueOf(combo.getItemAt(i));
                if (s.trim().split("\\s+")[0].equalsIgnoreCase(name)) return s;
            }
            return null;
        });
    }
}
