package de.droiddrone.bench.ui;

import de.droiddrone.bench.AppRig;
import de.droiddrone.bench.Pilot;
import de.droiddrone.bench.Sandbox;
import de.droiddrone.bench.Ui;
import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.fleet.VirtualFleet;
import de.droiddrone.pc.gui.RoverWalkAccess;
import de.droiddrone.pc.rover.GamepadInput;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.RoverForBench;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.awt.Window;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * The rover walked as the pilot will walk it, nobody at the PC: the real app (fresh settings, no radio, a made-up Xbox
 * pad) against the real Pi program on loopback, its Pixhawk a made-up ArduRover 4.7.3. Found by name -> FLEET row with
 * wheels -> PILOT UAV -> the rover's panel (LOCKED) -> UNLOCK -> ARM refused with a trigger -> ARM and GO -> drive (the
 * RC override checked) -> front diff -> STOP -> GO -> pad out (HOLD) and back -> GO -> DISARM -> LOCK. Each step's
 * time goes to the scene's step log (rover-walk-steps.txt beside the film).
 * <p>
 * Run alone: {@code gradlew benchRover} (BENCH_ROOT for where its report goes). Its own tag: never in {@code test}.
 */
@Tag("roverwalk")
class RoverWalkScenario {
    static final String ROVER = "RoverAlpha";
    static final String ROVER_IP = "127.0.0.2";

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
    }

    private final List<String> steps = new ArrayList<>();
    private long t0;

    private void step(AppRig rig, String text) {
        long wall = System.currentTimeMillis();
        String line = String.format(java.util.Locale.ROOT, "%6.1f s  %s  %s", (wall - t0) / 1000.0,
                new java.text.SimpleDateFormat("HH:mm:ss.SSS").format(new java.util.Date(wall)), text);
        steps.add(line);
        rig.film.remark(line);
    }

    private static void until(Ui ui, String what, long ms, BooleanSupplier ok) {
        ui.until(what, ms, ok);
    }

    @Test
    void thePilotsWalk() throws Exception {
        BenchPad pad = new BenchPad();
        GamepadInput.use(pad);
        System.setProperty("draupne.mark", "ROVER TEST");
        RoverForBench[] rover = {null};
        Thread[] announce = {null};
        t0 = System.currentTimeMillis();
        try {
            AppRig.scenario("rover-walk").run(rig -> {
                Ui ui = rig.ui;
                Window main = rig.main();
                rig.radio.plugged(false); // no radio: the pad only
                step(rig, "app up, fresh settings, no radio; title: " + Ui.edt(() -> rig.main().getTitle()));
                rig.check(Ui.edt(() -> rig.main().getTitle()).endsWith(" - ROVER TEST"), "the test build's mark on the title");

                // the virtual rover: the Pi program on loopback, announced where the app looks for this PC's virtual drones
                Path state = Sandbox.runRoot().resolve("rover-walk-state");
                Files.createDirectories(state);
                rover[0] = RoverForBench.start(InetAddress.getByName(ROVER_IP), rig.config.getKey(), ROVER, state);
                RoverForBench r = rover[0];
                int port = r.port();
                announce[0] = new Thread(() -> {
                    while (!Thread.currentThread().isInterrupted()) {
                        try {
                            Files.writeString(VirtualFleet.file(), "heartbeat=" + System.currentTimeMillis() + "\ndrone=" + ROVER_IP + ":" + port + "\n",
                                    StandardCharsets.UTF_8);
                            Thread.sleep(1000);
                        } catch (InterruptedException e) {
                            return;
                        } catch (java.io.IOException ignored) {
                            // again in a second
                        }
                    }
                }, "benchRoverAnnounce");
                announce[0].setDaemon(true);
                announce[0].start();
                step(rig, "virtual rover up at " + ROVER_IP + ":" + port + " (Pi program + made-up ArduRover 4.7.3, LOCKED)");

                // 1. found by name: in the PHONE list, and a FLEET row with wheels
                javax.swing.JComboBox<?> phones = ui.all(javax.swing.JComboBox.class).get(0);
                until(ui, ROVER + " in the PHONE list", 30_000, () -> item(phones, ROVER) != null);
                step(rig, "PHONE list offers " + item(phones, ROVER));
                FleetScenario.openFleet(ui);
                Window map = ui.window(BaselineFleetKit.MAP);
                until(ui, ROVER + "'s FLEET row", 20_000, () -> Ui.edt(() -> RoverWalkAccess.fleetRowGround(map, ROVER)) != null);
                rig.check(Boolean.TRUE.equals(Ui.edt(() -> RoverWalkAccess.fleetRowGround(map, ROVER))), "the FLEET row is a ground vehicle's (wheels)");
                ui.shot("the rover in FLEET");
                step(rig, "FLEET row for " + ROVER + " with the ground mark");
                ui.front(main);

                // 2. PILOT UAV on it
                ui.choose(phones, item(phones, ROVER));
                // as Pilot.connect, but a rover's link button says DISCONNECT once up (no phone's STANDBY MODE)
                Pilot pilot = new Pilot(rig);
                ui.click("CONTROL ROVER");
                pilot.connecting(20_000);
                ui.until("LINK READY in the header", 20_000, pilot::linkUp);
                ui.waitForControl("DISCONNECT", 10_000);
                step(rig, "PILOT UAV: link READY");
                until(ui, "the rover's panel", 15_000, () -> Ui.edt(() -> RoverWalkAccess.panelShown(main)));
                until(ui, "LOCKED on the rover's panel", 10_000, () -> "LOCKED".equals(Ui.edt(() -> RoverWalkAccess.state(main))));
                List<String> bar = Ui.edt(() -> RoverWalkAccess.modeButtons(main));
                rig.check(bar.equals(List.of("MAN", "STP")), "the mode bar is a rover's, MAN and STP only (no LAND / RTL / GO): " + bar);
                rig.check(!Ui.edt(() -> RoverWalkAccess.horizonOn(main)), "no artificial horizon on a rover's OSD");
                rig.check(!ui.has("GUIDED POINT") && !ui.has("AUTOLAUNCH"), "no GUIDED POINT or AUTOLAUNCH offered");
                until(ui, "the LINK card without DEEP SLEEP and OVERWATCH", 3000, () -> !shownIn(ui, main, "DEEP SLEEP") && !shownIn(ui, main, "OVERWATCH"));
                rig.check(!shownIn(ui, main, "DEEP SLEEP") && !shownIn(ui, main, "OVERWATCH"), "no phone sleep modes on the LINK card for a rover");
                // round 5: what a rover pilot sees on the LINK card, the OSD, the video and the controller card
                until(ui, "the rover's LINK card rows", 5000, () -> ui.sees("ROVER PROGRAM") && ui.sees("ROVER ON TAILSCALE"));
                rig.check(!shownIn(ui, main, "DEVICE APP") && !shownIn(ui, main, "DEVICE BATTERY"), "no phone rows on a rover's LINK card");
                rig.check(shownIn(ui, main, "DISCONNECT") && !shownIn(ui, main, "STANDBY MODE"), "DISCONNECT, not STANDBY MODE, for a rover");
                rig.check("DRIVE".equals(Ui.edt(() -> RoverWalkAccess.timerWord(main))), "the OSD's timer says DRIVE");
                until(ui, "No camera stream (the made-up rover has none)", 12_000,
                        () -> "No camera stream".equals(Ui.edt(() -> RoverWalkAccess.videoIdleText(main))));
                rig.check(ui.sees("Xbox Controller (pad)"), "the controller card names the pad");
                ui.shot("connected: LOCKED");
                step(rig, "rover panel shown, LOCKED; mode bar " + bar + "; OSD without horizon; DRIVE timer; rows PI / ROVER ON TAILSCALE / ROVER PROGRAM; "
                        + "DISCONNECT; video \"No camera stream\"; controller \"Xbox Controller (pad)\"");

                // 3. UNLOCK - round 3: Menu held 1 s on a locked rover (no button under the video any more)
                pad.state = PadState.rest().press(PadState.MENU, true);
                Ui.pause(1300);
                pad.state = PadState.rest();
                until(ui, "DISARMED", 8000, () -> "DISARMED".equals(Ui.edt(() -> RoverWalkAccess.state(main))));
                Ui.pause(400);
                step(rig, "Menu 1 s on the locked rover: UNLOCK -> DISARMED");

                // 4. ARM refused with a trigger pressed
                pad.state = PadState.rest().with(PadState.RIGHT_TRIGGER, -0.5f).press(PadState.MENU, true);
                Ui.pause(1400);
                String said = Ui.edt(() -> RoverWalkAccess.status(main));
                rig.check(!r.armed(), "not armed with a trigger pressed");
                rig.check(said.contains("ARM refused"), "the OSD says why: " + said);
                pad.state = PadState.rest();
                Ui.pause(400);
                step(rig, "Menu 1 s with a trigger pressed: refused (\"" + said + "\")");

                // 5a. review A1: ARM, then STP on the mode bar before Menu is let go - no GO may follow
                pad.state = PadState.rest().press(PadState.MENU, true);
                Ui.pause(1300);
                until(ui, "the rover armed (Menu still held)", 5000, r::armed);
                ui.click("STP");
                pad.state = PadState.rest();
                Ui.pause(2000);
                rig.check(r.mode() == 4, "STP between ARM and the automatic GO: still HOLD, no GO followed (mode " + r.mode() + ")");
                until(ui, "ARMED - HOLD", 4000, () -> "ARMED - HOLD".equals(Ui.edt(() -> RoverWalkAccess.state(main))));
                step(rig, "Menu 1 s (ARM), STP on the mode bar before Menu let go: ARMED - HOLD, no GO by itself");

                // 5. GO: Menu 1 s at rest
                pad.state = PadState.rest().press(PadState.MENU, true);
                Ui.pause(1300);
                pad.state = PadState.rest();
                until(ui, "ARMED - MANUAL", 8000, () -> "ARMED - MANUAL".equals(Ui.edt(() -> RoverWalkAccess.state(main))));
                rig.check(r.armed() && r.mode() == 0, "the Pixhawk armed and in MANUAL: armed " + r.armed() + " mode " + r.mode());
                rig.check(ui.sees("RC OUTPUT: LIVE (PAD)"), "the controller card says the pad drives");
                ui.shot("ARMED - MANUAL");
                step(rig, "Menu 1 s at rest: GO -> ARMED - MANUAL");

                // 6. drive: right trigger 30 %, left stick right
                pad.state = PadState.rest().with(PadState.RIGHT_TRIGGER, triggerFor(0.30)).with(PadState.LEFT_X, 0.5f);
                until(ui, "the throttle override at 1560", 5000, () -> {
                    int[] f = r.lastOverride();
                    return f != null && Math.abs(f[1] - 1560) <= 1 && f[0] > 1500;
                });
                int[] f = r.lastOverride();
                step(rig, "RT 30 % + steering right: RC override " + Arrays.toString(Arrays.copyOf(f, 8)) + " ...");
                rig.check(Math.abs(f[1] - 1560) <= 1, "throttle (RC2) 1500 + 0.30 x 0.40 x 500 = 1560: " + f[1]);
                rig.check(f[0] > 1500, "steering (RC1) right of 1500: " + f[0]);
                for (int ch = 3; ch <= 18; ch++) {
                    int v = f[ch - 1];
                    boolean output = ch >= 3 && ch <= 6; // the switched outputs' channels: their rest value
                    rig.check(v == 0xFFFF || v == 0 || output && (v == 1500 || v == 1000) || ch == 5 && v == 1100,
                            "RC" + ch + " left alone, at an output's rest, or lights off (1100, sent from the first frame): " + v);
                }

                // 7. front diff: X; the true position after the read-back, THROTTLE BLOCKED while it settles
                pad.state = PadState.rest();
                Ui.pause(500);
                boolean[] blocked = {false};
                pad.state = PadState.rest().press(PadState.X, true);
                Ui.pause(100);
                pad.state = PadState.rest();
                until(ui, "FRONT DIFF LOCKED", 8000, () -> {
                    RoverWire.State s = RoverWalkAccess.roverState(main);
                    if (s != null && s.has(RoverWire.FLAG_THROTTLE_BLOCKED)) blocked[0] = true;
                    return "LOCKED".equals(Ui.edt(() -> RoverWalkAccess.aux(main, RoverWire.FRONT_DIFF)));
                });
                rig.check(r.servo(3) >= 1800, "the Pixhawk's output 3 at its on end: " + r.servo(3));
                rig.check(blocked[0], "THROTTLE BLOCKED seen while the diff moved and settled");
                ui.shot("front diff locked");
                step(rig, "X: front diff -> panel FRONT DIFF LOCKED (servo 3 = " + r.servo(3) + "), THROTTLE BLOCKED seen: " + blocked[0]);
                Ui.pause(1800); // the settle time

                // 8. STOP: View; a trigger then does nothing
                pad.state = PadState.rest().press(PadState.VIEW, true);
                Ui.pause(150);
                pad.state = PadState.rest();
                until(ui, "HOLD", 3000, () -> r.mode() == 4);
                pad.state = PadState.rest().with(PadState.RIGHT_TRIGGER, 0f);
                Ui.pause(1000);
                rig.check(r.mode() == 4, "the trigger in HOLD changes no mode: " + r.mode());
                pad.state = PadState.rest();
                Ui.pause(300);
                step(rig, "View: STOP -> HOLD; trigger pressed 1 s: still HOLD");

                // 9. GO: Menu 1 s
                pad.state = PadState.rest().press(PadState.MENU, true);
                Ui.pause(1200);
                pad.state = PadState.rest();
                until(ui, "MANUAL again", 4000, () -> r.mode() == 0);
                step(rig, "Menu 1 s: GO -> MANUAL");

                // 10. the pad unplugged: frames stop, the Pi holds within 1.5 s, NO PAD
                long out = System.currentTimeMillis();
                pad.there = false;
                until(ui, "HOLD after the pad went", 3000, () -> r.mode() == 4);
                long held = System.currentTimeMillis() - out;
                rig.check(held <= 1500, "HOLD within 1.5 s of the pad going: " + held + " ms");
                until(ui, "NO PAD on the panel", 3000, () -> Ui.edt(() -> RoverWalkAccess.noPad(main)));
                step(rig, "pad unplugged: frames stop, HOLD after " + held + " ms, panel says NO PAD");

                // 11. the pad back: Menu 1 s = GO
                pad.state = PadState.rest();
                pad.there = true;
                Ui.pause(2500);
                pad.state = PadState.rest().press(PadState.MENU, true);
                Ui.pause(1200);
                pad.state = PadState.rest();
                until(ui, "MANUAL after the pad came back", 6000, () -> r.mode() == 0);
                step(rig, "pad back, Menu 1 s: GO -> MANUAL");

                // 12. DISARM: View held 2 s
                pad.state = PadState.rest().press(PadState.VIEW, true);
                Ui.pause(2300);
                pad.state = PadState.rest();
                until(ui, "DISARMED", 5000, () -> !r.armed() && "DISARMED".equals(Ui.edt(() -> RoverWalkAccess.state(main))));
                step(rig, "View 2 s: DISARMED");

                // 13. LOCK - round 3: View held 2 s on a disarmed rover
                Ui.pause(400);
                pad.state = PadState.rest().press(PadState.VIEW, true);
                Ui.pause(2300);
                pad.state = PadState.rest();
                until(ui, "LOCKED", 8000, () -> "LOCKED".equals(Ui.edt(() -> RoverWalkAccess.state(main))));
                ui.shot("locked again");
                step(rig, "LOCK -> LOCKED");
                ui.click("DISCONNECT");
                until(ui, "CONTROL ROVER again", 10_000, () -> ui.has("CONTROL ROVER"));
                step(rig, "DISCONNECT -> link ended");
            });
        } finally {
            if (announce[0] != null) announce[0].interrupt();
            if (rover[0] != null) rover[0].close();
            GamepadInput.use(null);
            System.clearProperty("draupne.mark");
            try {
                Path log = Sandbox.runRoot().resolve("rover-walk-steps.txt");
                Files.write(log, steps, StandardCharsets.UTF_8);
            } catch (Exception ignored) {
                // the film has the same lines
            }
        }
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
