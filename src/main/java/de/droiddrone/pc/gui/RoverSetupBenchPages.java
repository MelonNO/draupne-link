package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.setup.RoverOutputs;
import de.droiddrone.pc.rover.setup.RoverPlan;
import de.droiddrone.pc.rover.setup.RoverTools;
import de.droiddrone.pc.setup.ardu.ArduPlan;
import de.droiddrone.pc.setup.ardu.MavSession;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextArea;
import javax.swing.SpinnerNumberModel;
import java.awt.BorderLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * "Set up a new rover", steps 7, 8 and 10 on USB: CALIBRATE (level on flat ground; the compass by a known heading - the
 * rover is too heavy to turn over), OUTPUTS with the wheels off the ground (steering direction, centre and ends; drive
 * direction; each switch and the lights), CONTROLS. Nothing moves when a page opens: each move asks WHEELS OFF THE
 * GROUND first; the drive test is refused unless both diffs read at an end (round 4: no gear any more).
 */
final class RoverSetupBenchPages {
    private RoverSetupBenchPages() {
    }

    /** ArduPilot's texts while a page listens (pre-arm checks, the script's lines). */
    static java.util.function.Consumer<String> texts(JTextArea out, String... starts) {
        return t -> {
            for (String s : starts) if (t.startsWith(s)) RoverSetupPages.append(out, "  " + t);
        };
    }

    /**
     * Round 8: the pre-arm texts with their next step (PreArmWords) - each refusal a factory-new Pixhawk gives says
     * what to do, once per text while the page listens.
     */
    static java.util.function.Consumer<String> preArmTexts(JTextArea out) {
        java.util.Set<String> said = java.util.concurrent.ConcurrentHashMap.newKeySet();
        java.util.function.Consumer<String> plain = texts(out, "PreArm", "Arm", "Mag", "EKF");
        return t -> {
            plain.accept(t);
            String a = de.droiddrone.pc.rover.setup.PreArmWords.advice(t);
            if (a != null && said.add(t)) RoverSetupPages.append(out, "    -> " + a);
        };
    }

    // ------------------------------------------------------------------ 7. CALIBRATE

    static final class CalibratePage extends WizardDialog.Page {
        private final RoverSetupPages.State state;
        final JTextArea out = RoverSetupPages.logArea();
        private final JButton level = Theme.secondaryButton("LEVEL");
        private final JButton compass = Theme.primaryButton("COMPASS BY HEADING");
        private final JButton compassOff = Theme.secondaryButton("COMPASS OFF FOR NOW");
        private final JButton prearm = Theme.secondaryButton("PRE-ARM CHECK");
        final JSpinner heading = new JSpinner(new SpinnerNumberModel(0, 0, 359, 1));
        private final javax.swing.JTextField lat = new javax.swing.JTextField(), lon = new javax.swing.JTextField();
        private final JLabel gps = Theme.label(" ", Theme.font(Font.BOLD, 14f), Theme.MUTED);
        boolean levelDone, compassDone, busy;
        private MavSession listening;

        CalibratePage(RoverSetupPages.State state) {
            this.state = state;
        }

        @Override
        String title() {
            return "Calibrate";
        }

        @Override
        String hint() {
            return "Outdoors, away from steel and cars. LEVEL: the rover still on flat ground. COMPASS: point the nose along a "
                    + "known heading (true north, from the map), enter it, COMPASS BY HEADING. Lat / lon only without a GPS fix.";
        }

        @Override
        JComponent build() {
            JPanel p = new JPanel(new BorderLayout(0, 10));
            Theme.transparent(p);
            JPanel form = new JPanel(new GridLayout(0, 2, 10, 6));
            Theme.transparent(form);
            form.add(Theme.label("NOSE POINTS AT (deg, true)", Theme.headingFont(13f), Theme.MUTED));
            form.add(heading);
            form.add(Theme.label("LAT (no GPS fix only)", Theme.headingFont(13f), Theme.MUTED));
            form.add(lat);
            form.add(Theme.label("LON (no GPS fix only)", Theme.headingFont(13f), Theme.MUTED));
            form.add(lon);
            JPanel top = new JPanel(new BorderLayout(0, 6));
            Theme.transparent(top);
            top.add(gps, BorderLayout.NORTH);
            top.add(form, BorderLayout.CENTER);
            p.add(top, BorderLayout.NORTH);
            p.add(new JScrollPane(out), BorderLayout.CENTER);
            level.addActionListener(e -> level());
            compass.addActionListener(e -> compass());
            compassOff.addActionListener(e -> compassOff());
            prearm.addActionListener(e -> prearm());
            p.add(RoverSetupPages.row(level, compass, compassOff, prearm), BorderLayout.SOUTH);
            return p;
        }

        @Override
        void onShow() {
            MavSession fc = state.fc();
            if (fc == null) return;
            if (listening != fc) {
                listening = fc;
                fc.onText(preArmTexts(out));
            }
            RoverSetupPixhawkPages.withParams(this, state, out, () -> { });
            background(() -> {
                try {
                    fc.stream(24, 2); // GPS_RAW_INT: the fix shown
                } catch (Exception ignored) {
                    // shown as unknown
                }
                return null;
            }, x -> { });
        }

        @Override
        void refresh() {
            MavSession fc = state.fc();
            int fix = fc == null ? -1 : fc.gpsFix();
            gps.setText(fix >= 3 ? "GPS: 3D fix" : fix >= 0 ? "GPS: no fix (" + fix + ") - give lat / lon for the compass" : "GPS: not heard");
            gps.setForeground(fix >= 3 ? Theme.OK : Theme.WARN);
            boolean free = fc != null && !busy;
            level.setEnabled(free);
            compass.setEnabled(free);
            compassOff.setEnabled(free);
            prearm.setEnabled(free);
        }

        private void level() {
            MavSession fc = state.fc();
            if (fc == null || busy) return;
            if (Dialogs.confirm(out, "Rover still, on flat ground?", "Level", javax.swing.JOptionPane.OK_CANCEL_OPTION) != javax.swing.JOptionPane.OK_OPTION) return;
            busy = true;
            RoverSetupPages.append(out, "LEVEL ...");
            background(() -> {
                try {
                    return new RoverTools(fc).level();
                } catch (Exception e) {
                    return -2;
                }
            }, r -> {
                busy = false;
                levelDone = r != null && r == 0;
                RoverSetupPages.append(out, levelDone ? "level: done" : "level: refused (" + r + ")");
            });
        }

        /** COMPASS_USE 1 written first (plan, backup, read back), then the heading command, then the offsets read. */
        private void compass() {
            MavSession fc = state.fc();
            if (fc == null || busy) return;
            double la, lo;
            try {
                la = lat.getText().isBlank() ? 0 : Double.parseDouble(lat.getText().trim());
                lo = lon.getText().isBlank() ? 0 : Double.parseDouble(lon.getText().trim());
            } catch (NumberFormatException e) {
                RoverSetupPages.append(out, "Lat / lon: numbers in degrees, or empty.");
                return;
            }
            int h = (Integer) heading.getValue();
            if (Dialogs.confirm(out, "The nose points at " + h + " deg (true north)?\nNo steel or cars near.", "Compass",
                    javax.swing.JOptionPane.OK_CANCEL_OPTION) != javax.swing.JOptionPane.OK_OPTION) return;
            busy = true;
            Map<String, ArduPlan.Wanted> w = new LinkedHashMap<>();
            w.put("COMPASS_USE", new ArduPlan.Wanted(1, "the compass in use (it must be, to be calibrated)"));
            RoverSetupPages.writeValues(this, state, w, out, ok -> {
                if (!ok) {
                    busy = false;
                    return;
                }
                RoverSetupPages.append(out, "COMPASS at " + h + " deg ...");
                background(() -> {
                    try {
                        int r = new RoverTools(fc).compassByHeading(h, la, lo);
                        if (r != 0) return "compass: refused (" + r + ")" + (fc.gpsFix() < 3 && la == 0 ? " - no GPS fix: give lat / lon" : "");
                        float x = fc.readParam("COMPASS_OFS_X", 1500), y = fc.readParam("COMPASS_OFS_Y", 1500), z = fc.readParam("COMPASS_OFS_Z", 1500);
                        if (x == 0 && y == 0 && z == 0) return "compass: nothing changed (offsets 0)";
                        return "compass: done, offsets " + Math.round(x) + " / " + Math.round(y) + " / " + Math.round(z);
                    } catch (Exception e) {
                        return "compass: " + e.getMessage();
                    }
                }, line -> {
                    busy = false;
                    compassDone = line.startsWith("compass: done");
                    RoverSetupPages.append(out, line);
                    if (compassDone) RoverSetupPages.append(out, "PRE-ARM CHECK: the list should be clean, the map arrow along the nose.");
                });
            });
        }

        private void compassOff() {
            if (busy || state.fc() == null) return;
            if (Dialogs.confirm(out, "Compass off for now?\nThe map arrow reads north until the rover drives with GPS.", "Compass off",
                    javax.swing.JOptionPane.OK_CANCEL_OPTION) != javax.swing.JOptionPane.OK_OPTION) return;
            busy = true;
            Map<String, ArduPlan.Wanted> w = new LinkedHashMap<>();
            w.put("COMPASS_USE", new ArduPlan.Wanted(0, "compass off until it is calibrated outdoors"));
            RoverSetupPages.writeValues(this, state, w, out, ok -> busy = false);
        }

        private void prearm() {
            MavSession fc = state.fc();
            if (fc == null || busy) return;
            RoverSetupPages.append(out, "PRE-ARM CHECK ...");
            background(() -> {
                try {
                    int r = new RoverTools(fc).prearm();
                    Thread.sleep(1500);
                    return r == 0 ? (fc.preArmOk() ? "pre-arm: clean" : "pre-arm: see the lines above") : "pre-arm: refused (" + r + ")";
                } catch (Exception e) {
                    return "pre-arm: " + e.getMessage();
                }
            }, line -> RoverSetupPages.append(out, line));
        }

        @Override
        String status() {
            if (state.fc() == null) return "A Pixhawk on USB first (PIXHAWK).";
            if (!levelDone || !compassDone) return (levelDone ? "" : "LEVEL ") + (compassDone ? "" : "COMPASS ") + "not done yet (outdoors).";
            return null;
        }
    }

    // ------------------------------------------------------------------ 8. OUTPUTS, wheels off the ground

    static final class OutputsPage extends WizardDialog.Page {
        private final RoverSetupPages.State state;
        final JTextArea out = RoverSetupPages.logArea();
        private final JLabel now = Theme.label(" ", Theme.monoFont(Font.PLAIN, 13f), Theme.TEXT);
        final JSpinner min = new JSpinner(new SpinnerNumberModel(1100, RoverTools.STEER_PWM_MIN, RoverTools.STEER_PWM_MAX, 5));
        final JSpinner centre = new JSpinner(new SpinnerNumberModel(1500, RoverTools.STEER_PWM_MIN, RoverTools.STEER_PWM_MAX, 5));
        final JSpinner max = new JSpinner(new SpinnerNumberModel(1900, RoverTools.STEER_PWM_MIN, RoverTools.STEER_PWM_MAX, 5));
        private volatile RoverTools tools;
        boolean busy;
        private int seeded = -1;

        OutputsPage(RoverSetupPages.State state) {
            this.state = state;
        }

        @Override
        String title() {
            return "Outputs - wheels OFF the ground";
        }

        @Override
        String hint() {
            return "WHEELS OFF THE GROUND, nobody near them. Each button asks first. Steering: right must steer right. Drive: "
                    + "forward must turn the wheels forward (only with both diffs at an end). Then each switch.";
        }

        @Override
        JComponent build() {
            JPanel p = new JPanel(new BorderLayout(0, 8));
            Theme.transparent(p);
            JPanel rows = WizardDialog.column();
            WizardDialog.addRow(rows, Theme.sectionTitle("STEERING"));
            WizardDialog.addRow(rows, RoverSetupPages.row(button("STEER LEFT", () -> steer(-30)), button("STEER RIGHT", () -> steer(30)),
                    button("STEERING WRONG WAY", () -> flip(state.outputs.steering(), "steering"))));
            WizardDialog.addRow(rows, RoverSetupPages.row(Theme.label("MIN", Theme.headingFont(12f), Theme.MUTED), min,
                    button("SHOW MIN", () -> show(min)), Theme.label("CENTRE", Theme.headingFont(12f), Theme.MUTED), centre,
                    button("SHOW CENTRE", () -> show(centre)), Theme.label("MAX", Theme.headingFont(12f), Theme.MUTED), max,
                    button("SHOW MAX", () -> show(max)), button("SAVE ENDS", this::saveEnds)));
            WizardDialog.addRow(rows, Theme.sectionTitle("DRIVE"));
            WizardDialog.addRow(rows, RoverSetupPages.row(button("DRIVE FORWARD 10 %", () -> drive(10)),
                    button("DRIVE WRONG WAY", () -> flip(state.outputs.throttle(), "drive"))));
            WizardDialog.addRow(rows, Theme.sectionTitle("SWITCHES"));
            WizardDialog.addRow(rows, RoverSetupPages.row(button("FRONT DIFF", () -> press(RoverPlan.RC_FRONT_DIFF, "front diff")),
                    button("REAR DIFF", () -> press(RoverPlan.RC_REAR_DIFF, "rear diff")),
                    button("LIGHTS ON", () -> lights(true)), button("LIGHTS OFF", () -> lights(false))));
            WizardDialog.addRow(rows, now);
            p.add(rows, BorderLayout.NORTH);
            p.add(new JScrollPane(out), BorderLayout.CENTER);
            return p;
        }

        private JButton button(String text, Runnable r) {
            JButton b = Theme.secondaryButton(text);
            b.addActionListener(e -> r.run());
            return b;
        }

        /** The outputs read back from now on - nothing moves. */
        @Override
        void onShow() {
            MavSession fc = state.fc();
            if (fc == null) return;
            RoverSetupPixhawkPages.withParams(this, state, out, this::seed);
            if (tools == null) {
                RoverTools t = new RoverTools(fc);
                tools = t;
                background(() -> {
                    try {
                        t.watchOutputs();
                    } catch (Exception ignored) {
                        // shown as not read
                    }
                    return null;
                }, x -> { });
            }
        }

        /** The steering's ends as the board has them, once per board. */
        private void seed() {
            Map<String, Float> p = state.params;
            if (p == null || seeded == state.board) return;
            seeded = state.board;
            int s = state.outputs.steering();
            Float a = p.get("SERVO" + s + "_MIN"), c = p.get("SERVO" + s + "_TRIM"), b = p.get("SERVO" + s + "_MAX");
            if (a != null) min.setValue(Math.round(a));
            if (c != null) centre.setValue(Math.round(c));
            if (b != null) max.setValue(Math.round(b));
        }

        /** Neutral sticks this long before the first move: ArduRover clears its radio failsafe within 0.1 s of the first. */
        static volatile long NEUTRAL_LEAD_MS = 700;

        /**
         * Leaving the page (NEXT, BACK, closing): its tools are closed - a move asked a moment ago and not yet sent is
         * refused, the neutral sticks end, nothing starts after this (review R4).
         */
        @Override
        void onHide() {
            RoverTools t = tools;
            tools = null;
            if (t != null) t.close();
        }

        @Override
        void closed() {
            onHide();
        }

        @Override
        void refresh() {
            RoverTools t = tools;
            int[] o = t == null ? null : t.outputs();
            RoverOutputs m = state.outputs;
            if (o == null) {
                now.setText("Outputs: not read");
                return;
            }
            Map<String, Float> p = state.params == null ? Map.of() : state.params;
            String blocked = RoverTools.switchesAtEnd(o, m, p);
            now.setText("<html>steer " + o[m.steering()] + "  throttle " + o[m.throttle()] + "  front diff " + o[m.frontDiff()] + "  rear diff "
                    + o[m.rearDiff()] + "  lights " + o[m.lights()]
                    + (blocked == null ? "" : "<br>THROTTLE BLOCKED: " + blocked) + "</html>");
        }

        /** A move on the wizard's worker, after WHEELS OFF THE GROUND. */
        private void move(String what, Mover m) {
            RoverTools t = tools;
            if (t == null || busy) return;
            if (!RoverSetupPages.wheelsOff(out, what)) {
                RoverSetupPages.append(out, what + ": not sent.");
                return;
            }
            busy = true;
            background(() -> {
                try {
                    if (!t.holdingNeutral()) { // no receiver: the radio failsafe refuses the motor test's arming until sticks come
                        t.holdNeutral(state.params);
                        Thread.sleep(NEUTRAL_LEAD_MS);
                    }
                    return m.run(t);
                } catch (Exception e) {
                    return what + ": " + e.getMessage();
                }
            }, line -> {
                busy = false;
                RoverSetupPages.append(out, line);
            });
        }

        interface Mover {
            String run(RoverTools t) throws Exception;
        }

        private static String ack(String what, int r) {
            return what + (r == 0 ? ": sent" : ": refused (" + r + ")");
        }

        private void steer(int pct) {
            String what = pct > 0 ? "Steer right" : "Steer left";
            move(what + " for 2 s", t -> ack(what, t.steer(pct, 2)));
        }

        private void show(JSpinner s) {
            int us = (Integer) s.getValue();
            move("Steering to " + us + " us for 3 s", t -> ack("Steering " + us, t.steerPwm(us, 3)));
        }

        private void drive(int pct) {
            Map<String, Float> p = state.params == null ? Map.of() : state.params;
            move("Wheels forward at " + pct + " % for 2 s", t -> ack("Drive " + pct + " %", t.drive(pct, 2, state.outputs, p)));
        }

        private void press(int rc, String what) {
            move("The " + what + " moves", t -> {
                t.press(rc);
                return what + ": pressed";
            });
        }

        private void lights(boolean on) {
            move("Lights " + (on ? "on" : "off"), t -> {
                t.lights(on);
                return "lights: " + (on ? "on" : "off");
            });
        }

        /** The output's direction the other way round: SERVOn_REVERSED flipped (plan, backup, read back). */
        private void flip(int output, String what) {
            Map<String, Float> p = state.params;
            if (p == null || busy) return;
            Float r = p.get("SERVO" + output + "_REVERSED");
            float to = r != null && r == 1f ? 0 : 1;
            Map<String, ArduPlan.Wanted> w = new LinkedHashMap<>();
            w.put("SERVO" + output + "_REVERSED", new ArduPlan.Wanted(to, what + " the other way round"));
            busy = true;
            RoverSetupPages.writeValues(this, state, w, out, ok -> busy = false);
        }

        private void saveEnds() {
            int a = (Integer) min.getValue(), c = (Integer) centre.getValue(), b = (Integer) max.getValue();
            if (!(a < c && c < b)) {
                RoverSetupPages.append(out, "MIN < CENTRE < MAX, please.");
                return;
            }
            if (busy) return;
            int s = state.outputs.steering();
            Map<String, ArduPlan.Wanted> w = new LinkedHashMap<>();
            w.put("SERVO" + s + "_MIN", new ArduPlan.Wanted(a, "steering's one end"));
            w.put("SERVO" + s + "_TRIM", new ArduPlan.Wanted(c, "wheels straight"));
            w.put("SERVO" + s + "_MAX", new ArduPlan.Wanted(b, "steering's other end"));
            busy = true;
            RoverSetupPages.writeValues(this, state, w, out, ok -> busy = false);
        }

        @Override
        String status() {
            return state.fc() == null ? "A Pixhawk on USB first (PIXHAWK)." : null;
        }
    }

    // ------------------------------------------------------------------ 10. CONTROLS

    static final class ControlsPage extends WizardDialog.Page {
        private final RoverSetupPages.State state;

        ControlsPage(RoverSetupPages.State state) {
            this.state = state;
        }

        @Override
        String title() {
            return "Controls";
        }

        @Override
        String hint() {
            return "How you drive it. The gamepad works as it comes; the TX16S is assigned by moving each control.";
        }

        @Override
        JComponent build() {
            JPanel p = WizardDialog.column();
            WizardDialog.addRow(p, Theme.sectionTitle("GAMEPAD (XBOX)"));
            for (String l : List.of("Right trigger forward, left trigger reverse, left stick steers.",
                    "Menu held 1 s: ARM (triggers out, steering centred). View: STOP; held 2 s: disarm.",
                    "Right stick aims the camera, LB / RB zoom, right-stick click looks forward.",
                    "A lights, X front diff, B rear diff, Y photo.")) {
                WizardDialog.addRow(p, WizardDialog.paragraph(l));
            }
            WizardDialog.addRow(p, Theme.sectionTitle("TX16S AND KEYS"));
            WizardDialog.addRow(p, WizardDialog.paragraph(de.droiddrone.pc.rover.setup.RoverSetupSteps.LATER));
            return p;
        }

        @Override
        String status() {
            return state.fc() == null ? null : "Check the pad when you drive: wheels off the ground first.";
        }
    }
}
