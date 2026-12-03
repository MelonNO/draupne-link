package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.setup.PiCard;
import de.droiddrone.pc.rover.setup.RoverSetupSteps;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import java.awt.BorderLayout;
import java.awt.GridLayout;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * "Set up a new rover", the steps that need the router and the Pi: 1 before you start, 2 router, 3 Pi card, 4 Pi
 * install, 9 camera, 11 link and bench check, 12 first drive. Their actions go through {@link RoverSetupSteps} (made-up
 * ones in the tests; "not in this build yet" until the real router and Pi parts come) - the owner may go on past a step
 * not built yet. The link check's moving steps ask WHEELS OFF THE GROUND first.
 */
final class RoverSetupPiPages {
    private RoverSetupPiPages() {
    }

    static JComponent lines(List<String> l) {
        JPanel p = WizardDialog.column();
        for (String s : l) WizardDialog.addRow(p, WizardDialog.paragraph(s));
        return p;
    }

    /** A page with one or more step buttons, their lines below; done when the step said so (or not built yet). */
    abstract static class StepPage extends WizardDialog.Page {
        final RoverSetupPages.State state;
        final JTextArea out = RoverSetupPages.logArea();
        boolean busy, done, later;

        StepPage(RoverSetupPages.State state) {
            this.state = state;
        }

        /** Runs a step on the wizard's worker; its outcome's line shown. */
        void run(String what, java.util.function.Supplier<RoverSetupSteps.Outcome> step, java.util.function.Consumer<RoverSetupSteps.Outcome> after) {
            if (busy) return;
            busy = true;
            RoverSetupPages.append(out, what + " ...");
            background(() -> {
                try {
                    return step.get();
                } catch (RuntimeException e) {
                    return RoverSetupSteps.Outcome.no(e.getMessage());
                }
            }, o -> {
                busy = false;
                if (o == null) return;
                RoverSetupPages.append(out, o.line());
                if (RoverSetupSteps.LATER.equals(o.line())) later = true;
                after.accept(o);
            });
        }

        @Override
        boolean canContinue() {
            return !busy;
        }

        @Override
        String status() {
            return done ? null : later ? "Not built yet: done by hand for now. NEXT goes on." : "Not done yet.";
        }
    }

    // ------------------------------------------------------------------ 1. BEFORE YOU START

    static final class StartPage extends WizardDialog.Page {
        @Override
        String title() {
            return "Before you start";
        }

        @Override
        String hint() {
            return "A new rover, from its router to its first drive. What is done stays done; each step can be run again.";
        }

        @Override
        JComponent build() {
            return lines(List.of("This PC on the rover's router: its Wi-Fi or a cable.", "A USB cable from this PC to the Pixhawk.",
                    "The rover on a stand, WHEELS OFF THE GROUND, battery in.", "Mission Planner closed."));
        }
    }

    // ------------------------------------------------------------------ 2. ROUTER

    static final class RouterPage extends StepPage {
        private final JPasswordField password = new JPasswordField();
        private final JTextField apn = new JTextField();

        RouterPage(RoverSetupPages.State state) {
            super(state);
        }

        @Override
        String title() {
            return "Router";
        }

        @Override
        String hint() {
            return "The rover's router, set up: CHECK asks the rover's Pi (on the router's network) whether the router, the "
                    + "internet, the camera and the Pixhawk answer - one line each, OK or what to do.";
        }

        @Override
        JComponent build() {
            JPanel p = new JPanel(new BorderLayout(0, 10));
            Theme.transparent(p);
            JPanel form = new JPanel(new GridLayout(0, 2, 10, 6));
            Theme.transparent(form);
            form.add(Theme.label("ADMIN PASSWORD (one for all rovers)", Theme.headingFont(13f), Theme.MUTED));
            form.add(password);
            form.add(Theme.label("APN (empty: the SIM's own)", Theme.headingFont(13f), Theme.MUTED));
            form.add(apn);
            JButton check = Theme.primaryButton("CHECK"), confirm = Theme.secondaryButton("CONFIRM");
            // round 8: a router this PC does not set up - its fields and CONFIRM greyed, the reason said, never pretended
            String refused = state.steps.router.setUpRefused();
            JPanel top = new JPanel(new BorderLayout(0, 6));
            Theme.transparent(top);
            top.add(form, BorderLayout.CENTER);
            if (refused != null) {
                password.setEnabled(false);
                apn.setEnabled(false);
                confirm.setEnabled(false);
                confirm.setToolTipText(refused);
                RoverSetupPages.append(out, refused); // the page's first line
            }
            p.add(top, BorderLayout.NORTH);
            p.add(new JScrollPane(out), BorderLayout.CENTER);
            check.addActionListener(e -> run("Router check", () -> state.steps.router.check(l -> RoverSetupPages.append(out, l)),
                    o -> done = o.done()));
            confirm.addActionListener(e -> confirm());
            p.add(RoverSetupPages.row(check, confirm), BorderLayout.SOUTH);
            for (String l : state.steps.router.plan("")) RoverSetupPages.append(out, l);
            return p;
        }

        private void confirm() {
            if (state.steps.router.setUpRefused() != null) return; // greyed: never applied
            char[] pw = password.getPassword();
            if (pw.length < 8) {
                RoverSetupPages.append(out, "The admin password: 8 characters or more.");
                return;
            }
            String a = apn.getText().trim();
            run("Router setup", () -> state.steps.router.apply(pw, a, l -> RoverSetupPages.append(out, l)), o -> {
                java.util.Arrays.fill(pw, '\0');
                done = o.done();
            });
        }
    }

    // ------------------------------------------------------------------ 3. PI CARD

    static final class PiCardPage extends StepPage {
        private final JTextField name = new JTextField("RoverAlpha");
        private final JTextArea imager = RoverSetupPages.logArea();
        private volatile String key;

        PiCardPage(RoverSetupPages.State state) {
            super(state);
        }

        @Override
        String title() {
            return "Pi card";
        }

        @Override
        String hint() {
            return "In Raspberry Pi Imager on this PC, as below. COPY KEY puts this PC's SSH key on the clipboard for it.";
        }

        @Override
        JComponent build() {
            JPanel p = new JPanel(new BorderLayout(0, 10));
            Theme.transparent(p);
            JPanel form = new JPanel(new GridLayout(0, 2, 10, 6));
            Theme.transparent(form);
            form.add(Theme.label("ROVER NAME", Theme.headingFont(13f), Theme.MUTED));
            form.add(name);
            name.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
                public void insertUpdate(javax.swing.event.DocumentEvent e) {
                    show();
                }

                public void removeUpdate(javax.swing.event.DocumentEvent e) {
                    show();
                }

                public void changedUpdate(javax.swing.event.DocumentEvent e) {
                    show();
                }
            });
            p.add(form, BorderLayout.NORTH);
            p.add(new JScrollPane(imager), BorderLayout.CENTER);
            JButton copy = Theme.primaryButton("COPY KEY");
            copy.addActionListener(e -> copy());
            p.add(RoverSetupPages.row(copy), BorderLayout.SOUTH);
            show();
            background(() -> state.steps.pi.publicKey(), k -> {
                key = k;
                show();
            });
            return p;
        }

        private void show() {
            imager.setText(String.join("\n", PiCard.imagerLines(name.getText())) + "\n"
                    + (key == null ? "This PC has no SSH key yet (ssh-keygen -t ed25519 makes one)." : "This PC's key: " + key.substring(0, Math.min(24, key.length())) + "..."));
        }

        private void copy() {
            String k = key;
            if (k == null) return;
            ClipboardCopy.copy(k, imager, null, () -> { // through the app's one clipboard door, tried again while busy
                done = true;
                RoverSetupPages.append(imager, "Key copied.");
            }, () -> RoverSetupPages.append(imager, ClipboardCopy.BUSY));
        }

        @Override
        String status() {
            return key == null ? "No SSH key on this PC yet." : done ? null : "COPY KEY, paste it in Imager.";
        }
    }

    // ------------------------------------------------------------------ 4. PI INSTALL

    static final class PiInstallPage extends StepPage {
        private final JTextField name = new JTextField("RoverAlpha");

        PiInstallPage(RoverSetupPages.State state) {
            super(state);
        }

        @Override
        String title() {
            return "Pi install";
        }

        @Override
        String hint() {
            return "Finds the Pi on the router, then installs Tailscale (its login link shows here), the rover software, the "
                    + "power-cut-proof system and the clock wake-up. The Pi then answers by its name.";
        }

        @Override
        JComponent build() {
            JPanel p = new JPanel(new BorderLayout(0, 10));
            Theme.transparent(p);
            p.add(RoverSetupPages.row(Theme.label("ROVER NAME", Theme.headingFont(13f), Theme.MUTED), name), BorderLayout.NORTH);
            p.add(new JScrollPane(out), BorderLayout.CENTER);
            JButton find = Theme.secondaryButton("FIND PI"), install = Theme.primaryButton("INSTALL");
            find.addActionListener(e -> run("Pi", () -> state.steps.pi.find(), o -> { }));
            install.addActionListener(e -> {
                String n = name.getText().trim();
                run("Install on " + n, () -> state.steps.pi.install(n, l -> RoverSetupPages.append(out, l)), o -> done = o.done());
            });
            p.add(RoverSetupPages.row(find, install), BorderLayout.SOUTH);
            return p;
        }
    }

    // ------------------------------------------------------------------ 9. CAMERA

    static final class CameraPage extends StepPage {
        final Set<RoverSetupSteps.CameraCheck> passed = EnumSet.noneOf(RoverSetupSteps.CameraCheck.class);
        private final javax.swing.JComboBox<String> mount = new javax.swing.JComboBox<>(new String[]{"Hanging (upside down)", "Upright"});
        private final javax.swing.JSpinner mast = new javax.swing.JSpinner(new javax.swing.SpinnerNumberModel(1.0, 0.2, 5.0, 0.1));

        CameraPage(RoverSetupPages.State state) {
            super(state);
        }

        @Override
        String title() {
            return "Camera";
        }

        @Override
        String hint() {
            return "Over the rover's link, nothing armed: the picture arriving here, the gimbal moving a little and back, zoom in "
                    + "and back. How it is mounted and how high.";
        }

        @Override
        JComponent build() {
            JPanel p = new JPanel(new BorderLayout(0, 10));
            Theme.transparent(p);
            JPanel form = new JPanel(new GridLayout(0, 2, 10, 6));
            Theme.transparent(form);
            form.add(Theme.label("MOUNTED", Theme.headingFont(13f), Theme.MUTED));
            form.add(mount);
            form.add(Theme.label("MAST HEIGHT (m)", Theme.headingFont(13f), Theme.MUTED));
            form.add(mast);
            p.add(form, BorderLayout.NORTH);
            p.add(new JScrollPane(out), BorderLayout.CENTER);
            JPanel buttons = RoverSetupPages.row();
            for (RoverSetupSteps.CameraCheck c : RoverSetupSteps.CameraCheck.values()) {
                JButton b = Theme.secondaryButton(c.name());
                b.addActionListener(e -> run(c.name(), () -> state.steps.camera.check(c, l -> RoverSetupPages.append(out, l)), o -> {
                    if (o.done()) passed.add(c);
                    done = passed.size() == RoverSetupSteps.CameraCheck.values().length;
                }));
                buttons.add(b);
            }
            p.add(buttons, BorderLayout.SOUTH);
            return p;
        }
    }

    // ------------------------------------------------------------------ 11. LINK AND BENCH CHECK

    static final class LinkPage extends StepPage {
        final Set<RoverSetupSteps.LinkStep> passed = EnumSet.noneOf(RoverSetupSteps.LinkStep.class);

        LinkPage(RoverSetupPages.State state) {
            super(state);
        }

        @Override
        String title() {
            return "Link check - wheels OFF the ground";
        }

        @Override
        String hint() {
            return "WHEELS OFF THE GROUND. This PC drives the rover over its link, as you will: connect, arm, steer and drive a "
                    + "little, cut the link (the wheels stop), stop the Pi (the wheels stop), disarm. A failed step centres the "
                    + "sticks and disarms; so does closing this page.";
        }

        @Override
        JComponent build() {
            JPanel p = new JPanel(new BorderLayout(0, 10));
            Theme.transparent(p);
            p.add(new JScrollPane(out), BorderLayout.CENTER);
            JPanel buttons = RoverSetupPages.row();
            for (RoverSetupSteps.LinkStep s : RoverSetupSteps.LinkStep.values()) {
                JButton b = Theme.secondaryButton(s.words.toUpperCase(java.util.Locale.ROOT));
                b.addActionListener(e -> step(s));
                buttons.add(b);
            }
            p.add(buttons, BorderLayout.SOUTH);
            state.steps.link.pilot(this::ask); // a step's question to the pilot (STOP THE PI: did the wheels stop?)
            return p;
        }

        /** A step's yes / no question, on Swing's thread whoever asks (the steps run on the wizard's worker). */
        private boolean ask(String question) {
            if (javax.swing.SwingUtilities.isEventDispatchThread()) return confirm(question);
            boolean[] yes = {false};
            try {
                javax.swing.SwingUtilities.invokeAndWait(() -> yes[0] = confirm(question));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (java.lang.reflect.InvocationTargetException e) {
                return false;
            }
            return yes[0];
        }

        private boolean confirm(String question) {
            return Dialogs.confirm(out, question, "Link check", javax.swing.JOptionPane.YES_NO_OPTION) == javax.swing.JOptionPane.YES_OPTION;
        }

        /** The guide closes (any way, mid-step too): the sticks centred, the rover disarmed, the link let go - off Swing's thread. */
        @Override
        void closed() {
            RoverSetupSteps.Link l = state.steps.link;
            Thread t = new Thread(l::close, "roverSetupLinkClose");
            t.setDaemon(true);
            t.start();
        }

        private void step(RoverSetupSteps.LinkStep s) {
            if (s == RoverSetupSteps.LinkStep.DISARM && busy) { // DISARM wins over a step that runs
                RoverSetupPages.append(out, "DISARM now.");
                RoverSetupSteps.Link l = state.steps.link;
                Thread t = new Thread(l::abort, "roverSetupDisarm");
                t.setDaemon(true);
                t.start();
                return;
            }
            if (s.moves && !RoverSetupPages.wheelsOff(out, s.words)) {
                RoverSetupPages.append(out, s.words + ": not started.");
                return;
            }
            run(s.words, () -> state.steps.link.run(s, l -> RoverSetupPages.append(out, l)), o -> {
                if (o.done()) passed.add(s);
                done = passed.size() == RoverSetupSteps.LinkStep.values().length;
            });
        }
    }

    // ------------------------------------------------------------------ 12. FIRST DRIVE

    static final class FirstDrivePage extends WizardDialog.Page {
        @Override
        String title() {
            return "First drive";
        }

        @Override
        String hint() {
            return "On the ground, yours: somewhere open, slowly first.";
        }

        @Override
        JComponent build() {
            return lines(List.of("Drive a straight line in SPEED mode: it learns its throttle for a speed.",
                    "Turn full left and full right: its turning circle.", "Set the two speed limits: by hand, and self-driving.",
                    "Battery warnings are warnings only: it never stops by itself."));
        }
    }
}
