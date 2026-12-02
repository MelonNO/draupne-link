package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.setup.MavFtp;
import de.droiddrone.pc.rover.setup.RoverOutputs;
import de.droiddrone.pc.rover.setup.RoverPlan;
import de.droiddrone.pc.rover.setup.RoverSetupWriter;
import de.droiddrone.pc.rover.setup.SwitchScript;
import de.droiddrone.pc.setup.ardu.ArduPlan;
import de.droiddrone.pc.setup.ardu.MavSession;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextArea;
import javax.swing.SpinnerNumberModel;
import java.awt.BorderLayout;
import java.awt.GridLayout;
import java.util.List;
import java.util.Map;

/** "Set up a new rover", steps 6 and 6b: the Pixhawk's SETTINGS (RoverPlan) and the SWITCH SCRIPT, on USB. */
final class RoverSetupPixhawkPages {
    private RoverSetupPixhawkPages() {
    }

    /** Reads the Pixhawk's parameters once a page needs them (on the wizard's worker), then runs then. */
    static void withParams(WizardDialog.Page page, RoverSetupPages.State state, JTextArea out, Runnable then) {
        if (state.params != null) {
            then.run();
            return;
        }
        MavSession fc = state.fc();
        if (fc == null) return;
        out.setText("Reading its parameters ...\n");
        page.background(() -> {
            try {
                state.params = fc.readAllParams(30_000);
                return null;
            } catch (Exception e) {
                return e.getMessage();
            }
        }, failure -> {
            if (failure != null) out.setText("Couldn't read: " + failure + "\n");
            else then.run();
        });
    }

    /** Said on the page and asked before anything that starts the switch script (review R4): it starts with all off. */
    static final String SWITCHES_MOVE = "The diffs and gear will move to OFF (the switch script starts with all off).";

    /** "The diffs and gear will move to OFF" asked: true only on the owner's OK. No wheel turns, but they are moving parts. */
    static boolean switchesMayMove(JComponent near) {
        return Dialogs.confirm(near, SWITCHES_MOVE + "\nHands away from the diffs and the gearbox.", "Diffs and gear",
                javax.swing.JOptionPane.OK_CANCEL_OPTION) == javax.swing.JOptionPane.OK_OPTION;
    }

    // ------------------------------------------------------------------ 6. SETTINGS

    static final class SettingsPage extends WizardDialog.Page {
        private final RoverSetupPages.State state;
        private final JSpinner sysId = new JSpinner(new SpinnerNumberModel(1, 1, 250, 1));
        private final JComboBox<String> cells = new JComboBox<>(new String[]{"4S Li-ion", "6S Li-ion"});
        private final JSpinner capacity = new JSpinner(new SpinnerNumberModel(3300, 500, 100_000, 100));
        private final JComboBox<String> monitor = new JComboBox<>(new String[]{"Digital (Holybro)", "Analog"});
        private final JSpinner gimbal = new JSpinner(new SpinnerNumberModel(1, 1, 8, 1));
        private final JSpinner autoKmh = new JSpinner(new SpinnerNumberModel(6.0, 1.0, 25.0, 0.5));
        private final JComboBox<String> wiring = new JComboBox<>(new String[]{"Rover: 1 steer, 2 throttle", "Simulator: throttle on 3"});
        final JTextArea plan = RoverSetupPages.logArea();
        private final JButton confirm = Theme.primaryButton("CONFIRM");
        private final JButton restart = Theme.secondaryButton("RESTART PIXHAWK");
        List<ArduPlan.Change> changes = List.of();
        List<String> blocking = List.of();
        boolean written, writing, restarting;
        private int seenBoard = -1;
        private boolean seeded;

        SettingsPage(RoverSetupPages.State state) {
            this.state = state;
        }

        @Override
        String title() {
            return "Pixhawk settings";
        }

        @Override
        String hint() {
            return "Its id in the fleet, the battery, the gimbal's port, the self-driving speed. The plan shows every change; "
                    + "CONFIRM saves a backup, writes and reads back each one. Then RESTART PIXHAWK: the diffs and gear move to OFF.";
        }

        @Override
        JComponent build() {
            JPanel p = new JPanel(new BorderLayout(0, 10));
            Theme.transparent(p);
            JPanel form = new JPanel(new GridLayout(0, 2, 10, 6));
            Theme.transparent(form);
            String[] labels = {"FLEET ID (1-250, one per rover)", "BATTERY", "PACK (mAh)", "POWER MODULE", "GIMBAL ON SERIAL", "SELF-DRIVING (km/h)", "WIRING"};
            JComponent[] boxes = {sysId, cells, capacity, monitor, gimbal, autoKmh, wiring};
            for (int i = 0; i < labels.length; i++) {
                form.add(Theme.label(labels[i], Theme.headingFont(13f), Theme.MUTED));
                form.add(boxes[i]);
            }
            for (JSpinner s : new JSpinner[]{sysId, capacity, gimbal, autoKmh}) s.addChangeListener(e -> replan());
            for (JComboBox<?> c : new JComboBox<?>[]{cells, monitor, wiring}) c.addActionListener(e -> replan());
            p.add(form, BorderLayout.NORTH);
            p.add(new JScrollPane(plan), BorderLayout.CENTER);
            confirm.addActionListener(e -> write());
            restart.addActionListener(e -> restart());
            confirm.setEnabled(false);
            p.add(RoverSetupPages.row(confirm, restart), BorderLayout.SOUTH);
            return p;
        }

        RoverPlan.Choices choices() {
            RoverOutputs o = wiring.getSelectedIndex() == 1 ? RoverOutputs.SIMULATOR : RoverOutputs.REAL;
            state.outputs = o;
            return new RoverPlan.Choices((Integer) sysId.getValue(), cells.getSelectedIndex() == 1 ? 6 : 4, (Integer) capacity.getValue(), o,
                    (Integer) gimbal.getValue(), monitor.getSelectedIndex() == 1 ? RoverPlan.BATT_ANALOG : RoverPlan.BATT_DIGITAL,
                    (Double) autoKmh.getValue());
        }

        @Override
        void onShow() {
            if (seenBoard != state.board) {
                seenBoard = state.board;
                written = false;
                changes = List.of();
            }
            RoverSetupPixhawkPages.withParams(this, state, plan, this::seedThenPlan);
        }

        /** The boxes once from what the board has (its id, pack), then the plan. */
        private void seedThenPlan() {
            Map<String, Float> now = state.params;
            if (now != null && !seeded) {
                seeded = true;
                Float id = now.get("MAV_SYSID"), cap = now.get("BATT_CAPACITY");
                if (id != null && id >= 1 && id <= 250) sysId.setValue(Math.round(id));
                if (cap != null && cap >= 500) capacity.setValue(Math.round(cap / 100) * 100);
            }
            replan();
        }

        void replan() {
            Map<String, Float> now = state.params;
            if (now == null || writing) return;
            RoverPlan.Choices c = choices();
            changes = RoverPlan.plan(c, now);
            blocking = RoverPlan.blocking(changes);
            plan.setText("");
            RoverSetupPages.append(plan, RoverPlan.summary(c));
            List<String> lines = RoverPlan.lines(changes);
            if (lines.isEmpty()) RoverSetupPages.append(plan, "Nothing to change.");
            for (String l : lines) RoverSetupPages.append(plan, l);
            RoverSetupPages.append(plan, "Compass and level: on CALIBRATE.");
            // a restart owed: it first (what waits for it shows only after one; a second CONFIRM would write nothing)
            confirm.setEnabled(!writing && !restarting && !state.restartOwed && blocking.isEmpty()
                    && changes.stream().anyMatch(ArduPlan.Change::writable));
        }

        private void write() {
            MavSession fc = state.fc();
            if (fc == null || writing || changes.isEmpty() || !blocking.isEmpty()) return;
            writing = true;
            confirm.setEnabled(false);
            restart.setEnabled(false);
            RoverSetupPages.append(plan, "--- writing");
            List<ArduPlan.Change> todo = changes;
            int board = state.board;
            background(() -> {
                RoverSetupWriter.Result r;
                try {
                    r = new RoverSetupWriter(fc, l -> RoverSetupPages.append(plan, l)).write(todo, state.backups(), java.time.LocalDateTime.now());
                } catch (Exception e) {
                    return new RoverSetupWriter.Result(null, List.of(), e.getMessage(), List.of());
                }
                if (r.ok() && board == state.board) {
                    try {
                        state.params = fc.readAllParams(30_000);
                    } catch (Exception ignored) {
                        // the next plan reads again
                    }
                }
                return r;
            }, r -> {
                writing = false;
                restart.setEnabled(true);
                if (r == null) {
                    confirm.setEnabled(true);
                    return;
                }
                if (r.ok()) {
                    if (board == state.board) {
                        written = true;
                        if (r.restartOwed()) state.restartOwed = true;
                        replan();
                    }
                    RoverSetupPages.append(plan, "Done: " + r.written().size() + " written, each read back. Backup: " + r.backup().getFileName());
                    if (r.restartOwed()) RoverSetupPages.append(plan, "RESTART PIXHAWK now: ArduRover uses some of these only after a restart.");
                    log("Rover setup: " + r.written().size() + " settings written, backup " + r.backup().getFileName());
                } else {
                    confirm.setEnabled(true);
                    RoverSetupPages.append(plan, "STOPPED: " + r.failure());
                    log("Rover setup stopped: " + r.failure());
                }
            });
        }

        private void restart() {
            if (restarting || writing || state.fc() == null) return;
            if (!switchesMayMove(plan)) { // a restart starts the switch script again
                RoverSetupPages.append(plan, "Restart: not done.");
                return;
            }
            restarting = true;
            restart.setEnabled(false);
            confirm.setEnabled(false);
            RoverSetupPages.append(plan, "Restarting ...");
            background(state::restart, failure -> {
                restarting = false;
                restart.setEnabled(true);
                seenBoard = state.board; // the same rover, found again: what was written stays written
                if (failure != null) RoverSetupPages.append(plan, failure);
                else replan();
            });
        }

        @Override
        boolean canContinue() {
            return !writing && !restarting && state.params != null && !state.restartOwed && blocking.isEmpty()
                    && changes.stream().allMatch(c -> c.missing() && !c.writable());
        }

        @Override
        String status() {
            if (state.fc() == null) return "A Pixhawk on USB first (PIXHAWK).";
            if (!blocking.isEmpty()) return "Update ArduRover first (PIXHAWK): " + blocking.get(0) + " is not on it.";
            if (state.restartOwed) return "RESTART PIXHAWK: some settings work only after a restart.";
            return canContinue() ? null : "CONFIRM writes the plan.";
        }
    }

    // ------------------------------------------------------------------ 6b. SWITCH SCRIPT

    static final class ScriptPage extends WizardDialog.Page {
        private final RoverSetupPages.State state;
        final JTextArea out = RoverSetupPages.logArea();
        private final JButton confirm = Theme.primaryButton("CONFIRM");
        private final JButton restart = Theme.secondaryButton("RESTART PIXHAWK");
        private volatile SwitchScript.Plan plan;
        boolean running, busy;

        ScriptPage(RoverSetupPages.State state) {
            this.state = state;
        }

        @Override
        String title() {
            return "Switch script";
        }

        @Override
        String hint() {
            return "The script on the Pixhawk's SD card that moves the diffs and the gear. CONFIRM writes it and reads it back; "
                    + "another script driving them is saved on this PC and taken off the card. When it starts, the diffs and gear move to OFF.";
        }

        @Override
        JComponent build() {
            JPanel p = new JPanel(new BorderLayout(0, 10));
            Theme.transparent(p);
            confirm.addActionListener(e -> install());
            restart.addActionListener(e -> restart());
            confirm.setEnabled(false);
            p.add(new JScrollPane(out), BorderLayout.CENTER);
            p.add(RoverSetupPages.row(confirm, restart), BorderLayout.SOUTH);
            return p;
        }

        @Override
        void onShow() {
            look();
        }

        /** The card read: what installing would do. */
        void look() {
            MavSession fc = state.fc();
            if (fc == null || busy) return;
            busy = true;
            confirm.setEnabled(false);
            RoverSetupPages.append(out, "Reading the card ..."); // the lines before stay: what was done shows
            background(() -> {
                try {
                    plan = SwitchScript.plan(new MavFtp(fc));
                    return null;
                } catch (Exception e) {
                    return e.getMessage();
                }
            }, failure -> {
                busy = false;
                SwitchScript.Plan p = plan;
                if (failure != null || p == null) {
                    RoverSetupPages.append(out, "Couldn't read the card: " + failure);
                    return;
                }
                for (String l : p.lines()) RoverSetupPages.append(out, l);
                RoverSetupPages.append(out, SWITCHES_MOVE);
                if (!scriptingOn()) RoverSetupPages.append(out, "BLOCKED: scripting is off - SETTINGS (SCR_ENABLE 1), then RESTART PIXHAWK.");
                confirm.setEnabled(scriptingOn() && !p.done());
                if (p.done() && scriptingOn() && !state.restartOwed) running = true;
            });
        }

        private boolean scriptingOn() {
            Map<String, Float> p = state.params;
            Float v = p == null ? null : p.get("SCR_ENABLE");
            return v != null && v == 1f;
        }

        private void install() {
            MavSession fc = state.fc();
            SwitchScript.Plan p = plan;
            if (fc == null || p == null || busy) return;
            if (!switchesMayMove(out)) {
                RoverSetupPages.append(out, "Not written.");
                return;
            }
            busy = true;
            confirm.setEnabled(false);
            RoverSetupPages.append(out, "--- writing");
            background(() -> {
                try {
                    return SwitchScript.install(fc, new MavFtp(fc), p, state.backups(), l -> RoverSetupPages.append(out, l), 8000);
                } catch (Exception e) {
                    return new SwitchScript.Result(e.getMessage(), List.of(), false);
                }
            }, r -> {
                busy = false;
                if (r == null) return;
                if (!r.ok()) {
                    RoverSetupPages.append(out, "STOPPED: " + r.failure());
                    confirm.setEnabled(true);
                    return;
                }
                running = r.ready();
                RoverSetupPages.append(out, r.ready() ? "Done: the script runs." : "Written. Not running yet: RESTART PIXHAWK.");
                log("Rover setup: switch script " + (r.ready() ? "running" : "written"));
                look();
            });
        }

        private void restart() {
            if (busy || state.fc() == null) return;
            if (!switchesMayMove(out)) {
                RoverSetupPages.append(out, "Restart: not done.");
                return;
            }
            busy = true;
            restart.setEnabled(false);
            RoverSetupPages.append(out, "Restarting ...");
            background(state::restart, failure -> {
                busy = false;
                restart.setEnabled(true);
                if (failure != null) RoverSetupPages.append(out, failure);
                else look();
            });
        }

        @Override
        boolean canContinue() {
            return running && !busy;
        }

        @Override
        String status() {
            if (state.fc() == null) return "A Pixhawk on USB first (PIXHAWK).";
            return running ? null : "CONFIRM puts the script on the card.";
        }
    }
}
