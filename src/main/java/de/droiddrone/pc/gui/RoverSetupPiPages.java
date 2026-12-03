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
            return "Only for a new SD card: the Pi already runs, with SSH and Tailscale? NEXT. Else in Raspberry Pi Imager on this PC, "
                    + "as below; COPY KEY puts this PC's SSH key on the clipboard for it.";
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
            return done ? null : "Optional: NEXT when the Pi already runs."; // round 8: the Pi install takes a running Pi
        }
    }

    // ------------------------------------------------------------------ 4. PI INSTALL

    /**
     * Round 8: a Pi with a fresh Raspberry Pi OS, SSH with a user and a password, Tailscale logged in. PI (this tailnet's
     * devices, or typed), USER, PASSWORD (never saved or logged; each click's copy wiped when its step ends, the field
     * emptied after a good install and when the guide closes), ROVER NAME (the next free one), CAMERA. CHECK changes
     * nothing; INSTALL ends when the rover answers by its name. The steps run on the wizard's worker (run).
     */
    static final class PiInstallPage extends StepPage {
        private final JTextField name = new JTextField("RoverAlpha");
        private final javax.swing.JComboBox<Object> pi = new javax.swing.JComboBox<>();
        private final JTextField user = new JTextField("admin");
        private final JPasswordField password = new JPasswordField();
        private final JTextField camera = new JTextField(de.droiddrone.pc.rover.setup.PiSettings.CAMERA);

        PiInstallPage(RoverSetupPages.State state) {
            super(state);
        }

        @Override
        String title() {
            return "Pi install";
        }

        @Override
        String hint() {
            return "The Pi: Raspberry Pi OS (64-bit), SSH on, Tailscale logged in. CHECK changes nothing. INSTALL puts the rover "
                    + "program on it and waits until the rover answers by its name. The password is never saved.";
        }

        @Override
        JComponent build() {
            JPanel p = new JPanel(new BorderLayout(0, 10));
            Theme.transparent(p);
            JPanel form = new JPanel(new GridLayout(0, 2, 10, 6));
            Theme.transparent(form);
            pi.setEditable(true);
            for (String[] row : new String[][]{{"PI"}, {"USER"}, {"PASSWORD"}, {"ROVER NAME"}, {"CAMERA"}}) {
                form.add(Theme.label(row[0], Theme.headingFont(13f), Theme.MUTED));
                form.add(switch (row[0]) {
                    case "PI" -> pi;
                    case "USER" -> user;
                    case "PASSWORD" -> password;
                    case "ROVER NAME" -> name;
                    default -> camera;
                });
            }
            p.add(form, BorderLayout.NORTH);
            p.add(new JScrollPane(out), BorderLayout.CENTER);
            JButton check = Theme.secondaryButton("CHECK"), install = Theme.primaryButton("INSTALL");
            check.addActionListener(e -> {
                if (busy) return; // (a login made here is wiped by its step)
                de.droiddrone.pc.rover.setup.PiLogin login = login();
                run("Check " + login.host, () -> state.steps.pi.check(login, l -> RoverSetupPages.append(out, l)), o -> login.wipe());
            });
            install.addActionListener(e -> {
                if (busy) return;
                de.droiddrone.pc.rover.setup.PiLogin login = login();
                de.droiddrone.pc.rover.setup.PiSettings s = new de.droiddrone.pc.rover.setup.PiSettings(name.getText().trim(),
                        "", camera.getText().trim(), null);
                run("Install on " + (login.host.isEmpty() ? "the Pi" : login.host) + " as " + s.name(),
                        () -> state.steps.pi.install(login, s, l -> RoverSetupPages.append(out, l)), o -> {
                            login.wipe();
                            done = o.done();
                            if (o.done()) state.installedRover = s.name(); // the router, camera and link checks talk to this rover
                            if (done) password.setText("");
                        });
            });
            p.add(RoverSetupPages.row(check, install), BorderLayout.SOUTH);
            background(() -> new Object[]{state.steps.pi.devices(), state.steps.pi.nextName()}, r -> {
                if (r == null) return;
                @SuppressWarnings("unchecked") List<RoverSetupSteps.PiDevice> devices = (List<RoverSetupSteps.PiDevice>) r[0];
                Object typed = pi.getEditor().getItem();
                for (RoverSetupSteps.PiDevice d : devices) pi.addItem(d);
                if (typed != null && !typed.toString().isBlank()) pi.getEditor().setItem(typed);
                else if (!devices.isEmpty() && devices.get(0).online()) pi.setSelectedIndex(0);
                if ("RoverAlpha".equals(name.getText().trim()) && r[1] != null) name.setText(r[1].toString()); // never over a typed one
            });
            return p;
        }

        /** The fields as a login: the PI's address (a device from the list) or the typed text; the password's own copy. */
        private de.droiddrone.pc.rover.setup.PiLogin login() {
            Object item = pi.isEditable() ? pi.getEditor().getItem() : pi.getSelectedItem();
            String host = item instanceof RoverSetupSteps.PiDevice d ? d.address() : item == null ? "" : item.toString().trim();
            for (int i = 0; i < pi.getItemCount(); i++) { // a device's text typed or picked: its address
                if (pi.getItemAt(i) instanceof RoverSetupSteps.PiDevice d && d.toString().trim().equals(host)) host = d.address();
            }
            return new de.droiddrone.pc.rover.setup.PiLogin(host, 22, user.getText().trim(), password.getPassword());
        }

        @Override
        void closed() {
            password.setText("");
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
