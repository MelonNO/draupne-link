package de.droiddrone.pc.gui;

import de.droiddrone.pc.AppPaths;
import de.droiddrone.pc.rover.setup.RoverOutputs;
import de.droiddrone.pc.rover.setup.RoverSetupSteps;
import de.droiddrone.pc.rover.setup.RoverTools;
import de.droiddrone.pc.setup.ardu.ArduFirmware;
import de.droiddrone.pc.setup.ardu.ArduFirmwareFlow;
import de.droiddrone.pc.setup.ardu.ArduUsb;
import de.droiddrone.pc.setup.ardu.MavSession;
import de.droiddrone.rover.RoverRules;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Font;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * SETUP &gt; Set up a new rover: the design's twelve steps on {@link WizardDialog}, built like the drones'
 * ArduSetupPages. The Pixhawk's pages work on USB now (PIXHAWK and its firmware, SETTINGS, SWITCH SCRIPT, CALIBRATE,
 * OUTPUTS - wheels off the ground, CONTROLS); the router's, the Pi's, the camera's and the link check's run their steps
 * through {@link RoverSetupSteps}, whose real router and Pi parts come later. Every writing step shows its plan, saves
 * a backup, writes on CONFIRM and reads back; every step that moves something says WHEELS OFF THE GROUND and asks
 * first; nothing moves when a page opens. All work on the wizard's workers, never Swing's thread.
 */
final class RoverSetupPages {
    private RoverSetupPages() {
    }

    /** What the pages share: the Pixhawk found, its parameters, the rover's wiring, the steps behind the Pi pages. */
    static final class State {
        volatile ArduUsb.Found found;
        volatile Map<String, Float> params;
        /** One more each time a Pixhawk is found (a search, a restart): a page's "written" belongs to one. */
        volatile int board;
        volatile RoverOutputs outputs = RoverOutputs.REAL;
        /** A setting ArduRover reads only at its start was written: RESTART PIXHAWK before the rover is used. */
        volatile boolean restartOwed;
        /** The router's, the Pi's, the camera's and the link's steps. */
        volatile RoverSetupSteps steps = RoverSetupSteps.later();
        /** The rover the Pi install of this run found by its name (null: none yet - the device chosen in the window counts). */
        volatile String installedRover;
        /**
         * The board's identity (its chip id from AUTOPILOT_VERSION) when it was found: after RESTART PIXHAWK only the same
         * board is worked on (review R4). In memory only, never logged or shown.
         */
        volatile de.droiddrone.pc.rover.setup.BoardId id;
        /** Tests only: where backups go (null: the drones' backups folder). */
        volatile Path backupDirForTest;

        MavSession fc() {
            ArduUsb.Found f = found;
            return f == null ? null : f.session();
        }

        void use(ArduUsb.Found f) {
            params = null;
            id = null;
            board++;
            found = f;
        }

        void close() {
            MavSession s = fc();
            if (s != null) s.close();
            found = null;
            params = null;
        }

        /** The Pixhawk's heartbeat says ArduRover (a ground vehicle, ArduPilot - round 8: a PX4 rover is none). */
        boolean isRover() {
            return de.droiddrone.pc.rover.setup.RoverSetupWriter.isArduRover(fc());
        }

        Path backups() throws java.io.IOException {
            Path t = backupDirForTest;
            return t != null ? t : AppPaths.arduPilotBackupsDir();
        }

        /** null: the board found after a restart is the one before (a rover, the same chip id); else why it is refused. */
        static String notTheSame(de.droiddrone.pc.rover.setup.BoardId before, MavSession now) throws InterruptedException {
            String again = " Nothing is done on it: plug in this rover's Pixhawk, then PIXHAWK, SEARCH AGAIN.";
            if (!de.droiddrone.pc.rover.setup.RoverSetupWriter.isArduRover(now)) return "Not the same Pixhawk: a board that is no rover's answered." + again;
            de.droiddrone.pc.rover.setup.BoardId after = de.droiddrone.pc.rover.setup.BoardId.read(now);
            boolean same = before == null ? after == null : before.same(after);
            return same ? null : "Not the same Pixhawk after the restart." + again;
        }

        /** RESTART PIXHAWK: it restarts, is found again on USB and its parameters read; null, or why not. */
        String restart() {
            MavSession fc = fc();
            if (fc == null) return "No Pixhawk.";
            try {
                de.droiddrone.pc.rover.setup.BoardId before = id != null ? id : de.droiddrone.pc.rover.setup.BoardId.read(fc);
                new RoverTools(fc).reboot();
                close();
                Thread.sleep(restartWaitMs);
                long end = de.droiddrone.pc.MonoClock.ms() + 20_000;
                ArduUsb.Found f = null;
                while (f == null && de.droiddrone.pc.MonoClock.ms() < end) {
                    f = de.droiddrone.pc.rover.setup.RoverUsb.find().found(); // round 8: its second USB port is the same board
                    if (f == null) Thread.sleep(1000);
                }
                if (f == null) return "Not back yet: PIXHAWK, SEARCH AGAIN.";
                String other = notTheSame(before, f.session());
                if (other != null) { // a board swapped on the cable meanwhile: not taken, nothing done on it
                    f.session().close();
                    return other;
                }
                use(f);
                id = before;
                params = f.session().readAllParams(30_000);
                restartOwed = false;
                return null;
            } catch (Exception e) {
                return "Restart: " + e.getMessage();
            }
        }
    }

    /** The wait after a restart before the Pixhawk is looked for again (tests: shorter). */
    static volatile long restartWaitMs = 6000;

    /** SETUP &rarr; Set up a new rover. */
    static void open(MainWindow main) {
        State state = new State();
        // round 8: the Pi install for real - SSH with the Pi's password, this PC's link key and port, found by its name
        state.steps = state.steps.withPi(de.droiddrone.pc.rover.setup.SshPi.forApp(() -> main.config().getKey(), () -> main.config().getPort(),
                main.names(), () -> main.nameService().scanSoon()));
        // round 8: the router check (through the rover's Pi), the camera check and the link / bench check for real, on a
        // link of the setup's own to the rover the Pi install found (else the rover chosen in the window)
        state.steps = de.droiddrone.pc.rover.setup.RoverSetupLive.with(state.steps, main.config(),
                de.droiddrone.pc.rover.setup.RoverSetupLive.appTarget(main.config(), main.names(), () -> state.installedRover),
                line -> javax.swing.SwingUtilities.invokeLater(() -> main.logLine(line)));
        WizardDialog w = create(main, state, pages(state), () -> main.logLine("Rover setup finished."));
        w.setVisible(true);
        state.close();
    }

    /** The design's steps in order (1 to 12, with the switch script after the settings). */
    static List<WizardDialog.Page> pages(State state) {
        return List.of(new RoverSetupPiPages.StartPage(), new RoverSetupPiPages.RouterPage(state), new RoverSetupPiPages.PiCardPage(state),
                new RoverSetupPiPages.PiInstallPage(state), new PixhawkPage(state), new RoverSetupPixhawkPages.SettingsPage(state),
                new RoverSetupPixhawkPages.ScriptPage(state), new RoverSetupBenchPages.CalibratePage(state),
                new RoverSetupBenchPages.OutputsPage(state), new RoverSetupPiPages.CameraPage(state), new RoverSetupBenchPages.ControlsPage(state),
                new RoverSetupPiPages.LinkPage(state), new RoverSetupPiPages.FirstDrivePage());
    }

    static WizardDialog create(java.awt.Window owner, State state, List<WizardDialog.Page> pages, Runnable finished) {
        WizardDialog w = new WizardDialog(owner, "Set up a new rover", pages, finished);
        w.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosed(java.awt.event.WindowEvent e) {
                state.close();
            }
        });
        return w;
    }

    /** The plan or a page's lines, read-only, mono. */
    static JTextArea logArea() {
        return ArduSetupPages.logArea();
    }

    static void append(JTextArea a, String line) {
        ArduSetupPages.append(a, line);
    }

    /** "WHEELS OFF THE GROUND?" before anything moves: true only on the owner's OK. */
    static boolean wheelsOff(JComponent near, String what) {
        return Dialogs.confirm(near, "WHEELS OFF THE GROUND?\n" + what + "\nNobody near the wheels.", "Wheels off the ground",
                javax.swing.JOptionPane.OK_CANCEL_OPTION) == javax.swing.JOptionPane.OK_OPTION;
    }

    /**
     * A few values written as every setup write is: the plan's lines shown, a backup saved, each written and read back
     * (RoverSetupWriter), the state's parameters updated. done gets true when all are on the board.
     */
    static void writeValues(WizardDialog.Page page, State state, Map<String, de.droiddrone.pc.setup.ardu.ArduPlan.Wanted> wanted,
                            JTextArea out, java.util.function.Consumer<Boolean> done) {
        MavSession fc = state.fc();
        Map<String, Float> now = state.params;
        if (fc == null || now == null) {
            append(out, "No Pixhawk read yet.");
            done.accept(false);
            return;
        }
        List<de.droiddrone.pc.setup.ardu.ArduPlan.Change> plan = de.droiddrone.pc.rover.setup.RoverPlan.changes(wanted, now);
        if (plan.isEmpty()) {
            append(out, "Already so.");
            done.accept(true);
            return;
        }
        for (String l : de.droiddrone.pc.rover.setup.RoverPlan.lines(plan)) append(out, l);
        page.background(() -> {
            try {
                de.droiddrone.pc.rover.setup.RoverSetupWriter.Result r = new de.droiddrone.pc.rover.setup.RoverSetupWriter(fc, l -> append(out, l))
                        .write(plan, state.backups(), java.time.LocalDateTime.now());
                if (r.ok()) {
                    Map<String, Float> p = new java.util.HashMap<>(now);
                    for (de.droiddrone.pc.setup.ardu.ArduPlan.Change c : plan) if (r.written().contains(c.name())) p.put(c.name(), c.to());
                    state.params = p;
                }
                return r.ok() ? null : r.failure();
            } catch (Exception e) {
                return e.getMessage();
            }
        }, failure -> {
            append(out, failure == null ? "Written and read back." : "STOPPED: " + failure);
            done.accept(failure == null);
        });
    }

    static JPanel row(JComponent... items) {
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        Theme.transparent(row);
        for (JComponent c : items) row.add(c);
        return row;
    }

    // ------------------------------------------------------------------ 5. PIXHAWK (USB) and its firmware

    /**
     * A firmware write asked for: the board (its port, the port's name, its system id), ArduPilot's board id (-1: read
     * from its bootloader), a file (null: the newest stable ArduRover for the board), and whether it is the deliberate
     * MAKE THIS BOARD A ROVER of a board that runs other firmware.
     */
    record FlashRequest(String port, String portName, int sysId, int boardId, Path file, boolean makeRover) {
    }

    /** Step 5: the Pixhawk on USB, ArduRover on it - the newest stable for the board, or a file, on a click only. */
    static final class PixhawkPage extends WizardDialog.Page {
        /** Writes the firmware (the tests: a made-up one); null, or why not. On the wizard's worker. */
        interface Flasher {
            String flash(FlashRequest r, State state, MavSession fc, java.util.function.Consumer<String> say) throws Exception;
        }

        static final Flasher REAL_FLASHER = PixhawkPage::realFlash;
        static volatile Flasher flasher = REAL_FLASHER;

        private final State state;
        /** A new rover's board that runs other firmware (a factory Pixhawk): the deliberate way, apart from the refusal. */
        private final JPanel makePanel = new JPanel(new java.awt.GridLayout(0, 1, 0, 6));
        private final JLabel makeWhich = Theme.label(" ", Theme.font(Font.PLAIN, 14f), Theme.TEXT);
        private final javax.swing.JCheckBox sure = new javax.swing.JCheckBox("This is the new rover's Pixhawk, not a drone's");
        private final JButton make = Theme.secondaryButton("MAKE THIS BOARD A ROVER");
        private volatile de.droiddrone.pc.rover.setup.BoardInfo info;
        private final JLabel result = Theme.label(" ", Theme.font(Font.BOLD, 15f), Theme.MUTED);
        private final JButton again = Theme.secondaryButton("SEARCH AGAIN");
        private final JButton newest = Theme.secondaryButton("NEWEST ARDUROVER");
        private final JButton file = Theme.secondaryButton("FIRMWARE FILE...");
        /** Round 8: what the pilot does next where the app can't (Mission Planner's way), the silent ports. */
        final JTextArea steps = new JTextArea();
        /** Round 8: the search's ports (silent, in use); and the headline of a board let go (PX4: Mission Planner needs its port). */
        private volatile de.droiddrone.pc.rover.setup.RoverUsb.Search seen;
        private volatile String letGo;
        private boolean searching;
        private volatile boolean flashing;

        PixhawkPage(State state) {
            this.state = state;
        }

        @Override
        String title() {
            return "Pixhawk";
        }

        @Override
        String hint() {
            return "Pixhawk on this PC by USB. Mission Planner closed. NEWEST ARDUROVER writes ArduRover for this board.";
        }

        @Override
        JComponent build() {
            JPanel p = new JPanel(new BorderLayout(0, 12));
            Theme.transparent(p);
            again.addActionListener(e -> search());
            newest.addActionListener(e -> flash(true));
            file.addActionListener(e -> flash(false));
            sure.setOpaque(false);
            sure.addActionListener(e -> buttons());
            make.addActionListener(e -> make());
            Theme.transparent(makePanel);
            makePanel.add(Theme.label("A NEW ROVER'S PIXHAWK WITH OTHER FIRMWARE", Theme.headingFont(13f), Theme.MUTED));
            makePanel.add(makeWhich);
            makePanel.add(sure);
            makePanel.add(row(make));
            buttons();
            steps.setEditable(false);
            steps.setLineWrap(true);
            steps.setWrapStyleWord(true);
            steps.setOpaque(false);
            steps.setFont(Theme.font(Font.PLAIN, 13f));
            steps.setForeground(Theme.TEXT);
            JPanel middle = new JPanel(new BorderLayout(0, 8));
            Theme.transparent(middle);
            middle.add(row(again, newest, file), BorderLayout.NORTH);
            middle.add(steps, BorderLayout.CENTER);
            p.add(result, BorderLayout.NORTH);
            p.add(middle, BorderLayout.CENTER);
            p.add(makePanel, BorderLayout.SOUTH);
            return p;
        }

        /** The steps area's lines (on Swing's thread). */
        private void steps(List<String> lines) {
            steps.setText(String.join("\n", lines));
        }

        /** Firmware only onto a board that already runs ArduRover: never a drone's (R4, 2 Dec - one may be on this USB). */
        private void buttons() {
            boolean idle = !searching && !flashing;
            again.setEnabled(idle);
            newest.setEnabled(idle && state.isRover());
            file.setEnabled(idle && state.isRover());
            boolean other = state.found != null && !state.isRover();
            makePanel.setVisible(other);
            sure.setEnabled(idle && other);
            make.setEnabled(idle && other && sure.isSelected());
        }

        /** "COM5 - its name, system id 1, now ArduPilot 4.6.3, quad" */
        private String boardName(ArduUsb.Found b, MavSession fc) {
            de.droiddrone.pc.rover.setup.BoardInfo i = info;
            return b.port().systemName() + " - " + b.port().description() + ", system id " + fc.fcSysId() + (i == null ? "" : ", now " + i.describe());
        }

        /**
         * MAKE THIS BOARD A ROVER: a board that runs other firmware (often a flying one, as a factory Pixhawk) - only with
         * the tick, never when armed, asked once more with the board's name; then the newest ArduRover for it.
         */
        void make() {
            MavSession fc = state.fc();
            ArduUsb.Found b = state.found;
            if (flashing || fc == null || b == null || state.isRover()) return;
            if (!sure.isSelected()) {
                result.setText("Tick \"This is the new rover's Pixhawk\" first.");
                return;
            }
            if (fc.armed()) {
                result.setText("Armed, or not known: nothing done. Firmware only disarmed.");
                return;
            }
            String name = boardName(b, fc);
            if (Dialogs.confirm(result, "Make this board a rover?\n" + name + "\nIts firmware is replaced by the newest ArduRover, its settings are lost."
                    + "\nOnly the new rover's own Pixhawk - never a drone's.", "Make this board a rover",
                    javax.swing.JOptionPane.OK_CANCEL_OPTION, javax.swing.JOptionPane.WARNING_MESSAGE) != javax.swing.JOptionPane.OK_OPTION) return;
            de.droiddrone.pc.rover.setup.BoardInfo i = info;
            run(new FlashRequest(b.port().systemName(), b.port().description(), fc.fcSysId(), i == null ? -1 : i.boardId(), null, true), fc);
        }

        /** What the page says of a board that is no rover's: a drone's (anything that flies), or another kind. */
        static String notARover(int mavType) {
            if (RoverRules.isGround(mavType)) return null;
            if (mavType == 12) return "A submarine's board (type 12): nothing is done to it here.";
            return "This is a drone's board. Use ArduPilot drone setup.";
        }

        @Override
        void onShow() {
            if (state.found == null) search();
        }

        /** No board spoke: one with no firmware, or sitting in its bootloader, says nothing - how to go on. */
        static final String NOTHING_HEARD = "No ArduPilot heard on USB. No firmware, only its bootloader, or a PX4 that says "
                + "nothing: put ArduRover on it with Mission Planner first, then SEARCH AGAIN.";

        void search() {
            if (searching || flashing) return;
            searching = true;
            sure.setSelected(false); // the tick is for one board, once
            info = null;
            seen = null;
            letGo = null;
            steps(List.of());
            state.close();
            buttons();
            result.setText("Listening on USB ...");
            result.setForeground(Theme.MUTED);
            background(() -> {
                try {
                    de.droiddrone.pc.rover.setup.RoverUsb.Search s = de.droiddrone.pc.rover.setup.RoverUsb.find();
                    seen = s;
                    ArduUsb.Found f = s.found();
                    if (f == null) return NOTHING_HEARD;
                    state.use(f);
                    state.id = de.droiddrone.pc.rover.setup.BoardId.read(f.session()); // in memory only
                    de.droiddrone.pc.rover.setup.BoardInfo i = de.droiddrone.pc.rover.setup.BoardInfo.read(f.session());
                    info = i;
                    if (f.session().autopilot() != de.droiddrone.pc.rover.setup.BoardInfo.AUTOPILOT_ARDUPILOT) {
                        // round 8: PX4 (a factory Pixhawk 6X) - the app can't write ArduRover through its bootloader: the port
                        // is let go at once, Mission Planner needs it
                        letGo = de.droiddrone.pc.rover.setup.PixhawkWords.px4(i.firmware(), f.port().systemName());
                        state.close();
                    }
                    return null;
                } catch (Exception e) {
                    return e.getMessage();
                }
            }, failure -> {
                searching = false;
                buttons();
                ArduUsb.Found f = state.found;
                de.droiddrone.pc.rover.setup.RoverUsb.Search s = seen;
                List<String> mp = de.droiddrone.pc.rover.setup.PixhawkWords.MISSION_PLANNER;
                if (letGo != null) {
                    result.setText(letGo);
                    result.setForeground(Theme.WARN);
                    steps(mp);
                } else if (f == null) {
                    result.setText(failure == null ? "Not found." : failure);
                    result.setForeground(Theme.WARN);
                    if (NOTHING_HEARD.equals(failure) && s != null) {
                        List<String> l = new java.util.ArrayList<>(de.droiddrone.pc.rover.setup.PixhawkWords.ports(s.silent(), s.busy()));
                        if (l.isEmpty()) l.add("No port seen at all: check the cable (the Pixhawk's own USB-C).");
                        l.addAll(mp);
                        steps(l);
                    }
                } else if (state.isRover()) {
                    result.setText("ArduRover on " + f.port().systemName() + ", id " + f.session().fcSysId());
                    result.setForeground(Theme.OK);
                    de.droiddrone.pc.rover.setup.BoardInfo i = info;
                    if (i != null && i.olderThan(4, 7)) steps(List.of(de.droiddrone.pc.rover.setup.PixhawkWords.older(i.firmware())));
                    log("Rover setup: Pixhawk on " + f.port().systemName());
                } else {
                    result.setText(notARover(f.session().mavType()));
                    result.setForeground(Theme.WARN);
                    makeWhich.setText(boardName(f, f.session()));
                    List<String> l = new java.util.ArrayList<>(List.of(de.droiddrone.pc.rover.setup.PixhawkWords.MAKE_OR_MISSION_PLANNER));
                    l.addAll(mp);
                    steps(l);
                }
            });
        }

        /** The firmware read (newest from the list, or a file), confirmed, the board to its bootloader, written. */
        void flash(boolean fromList) {
            MavSession fc = state.fc();
            if (flashing || fc == null) return;
            if (!state.isRover()) { // never a drone's board, not even asked
                result.setText(notARover(fc.mavType()));
                return;
            }
            if (fc.armed()) {
                result.setText("Armed, or not known: firmware only disarmed.");
                return;
            }
            Path picked = null;
            if (!fromList) {
                javax.swing.JFileChooser c = new javax.swing.JFileChooser();
                c.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("ArduPilot firmware (.apj)", "apj"));
                if (c.showOpenDialog(result) != javax.swing.JFileChooser.APPROVE_OPTION) return;
                picked = c.getSelectedFile().toPath();
            }
            ArduUsb.Found board = state.found;
            String which = board.port().systemName() + " - " + board.port().description() + ", system id " + fc.fcSysId();
            String what = picked == null ? "the newest ArduRover" : "ArduRover from " + picked.getFileName();
            if (Dialogs.confirm(result, "Write " + what + " onto this board?\n" + which + "\nDon't unplug it until it says Done.", "Firmware",
                    javax.swing.JOptionPane.OK_CANCEL_OPTION) != javax.swing.JOptionPane.OK_OPTION) return;
            run(new FlashRequest(board.port().systemName(), board.port().description(), fc.fcSysId(), -1, picked, false), fc);
        }

        /** The write, on the wizard's worker, through {@link #flasher}. */
        private void run(FlashRequest r, MavSession fc) {
            flashing = true;
            buttons();
            background(() -> {
                try {
                    String failure = flasher.flash(r, state, fc, this::say);
                    if (failure == null) log("Rover setup: firmware written on " + r.port());
                    return failure;
                } catch (Exception e) {
                    return "Firmware: " + e.getMessage();
                }
            }, failure -> {
                flashing = false;
                if (failure != null) { // round 8: the port let go (Mission Planner needs it), its way said
                    state.close();
                    List<String> l = new java.util.ArrayList<>(List.of("Stopped. Unplug the Pixhawk, plug it in again, then:"));
                    l.addAll(de.droiddrone.pc.rover.setup.PixhawkWords.MISSION_PLANNER);
                    steps(l);
                }
                buttons();
                result.setText(failure == null ? "Done. SEARCH AGAIN once it has restarted." : failure);
                result.setForeground(failure == null ? Theme.OK : Theme.WARN);
            });
        }

        private void say(String s) {
            javax.swing.SwingUtilities.invokeLater(() -> result.setText(s));
        }

        /**
         * The real write: the firmware (a file, or the newest stable ArduRover for ArduPilot's board id), the board
         * checked again (the same session; disarmed; an ArduRover - or, MAKE THIS BOARD A ROVER, any), restarted into its
         * bootloader, written (ArduFirmware.upload refuses firmware for another board id, as its bootloader says it). A
         * board whose firmware gives no ArduPilot board id (PX4) is asked in its bootloader before the download.
         */
        static String realFlash(FlashRequest r, State state, MavSession fc, java.util.function.Consumer<String> say) throws Exception {
            int id = r.boardId() >= 0 ? r.boardId() : ArduFirmwareFlow.boardId(fc);
            if (state.fc() != fc || fc.armed()) return "The board changed, or armed: nothing written.";
            if (!r.makeRover() && !RoverRules.isGround(fc.mavType())) return "The board changed: nothing written.";
            byte[] fromFile = r.file() == null ? null : java.nio.file.Files.readAllBytes(r.file());
            ArduFirmware.Apj fw = fromFile == null ? null : ArduFirmware.parseApj(fromFile);
            java.net.http.HttpClient http = java.net.http.HttpClient.newBuilder().followRedirects(java.net.http.HttpClient.Redirect.NORMAL).build();
            if (fw == null && id >= 0) fw = newest(id, http, say);
            if (fw == null && id >= 0) return "No ArduRover for board " + id + ".";
            if (fw != null && id >= 0 && id != fw.boardId()) return "This firmware is for board " + fw.boardId() + ", this one is " + id + ".";
            say.accept("Restarting into the bootloader ...");
            java.util.Set<String> before = ArduFirmwareFlow.portsNow();
            ArduFirmwareFlow.rebootToBootloader(fc);
            state.close();
            try (ArduFirmwareFlow.SerialWire w = ArduFirmwareFlow.findBootloader(15_000, r.port(), before)) {
                if (fw == null) { // its id from the bootloader itself, then the newest for it
                    int bl = ArduFirmwareFlow.bootloaderBoardId(w);
                    fw = newest(bl, http, say);
                    if (fw == null) return "No ArduRover for board " + bl + ": flash it with Mission Planner.";
                }
                ArduFirmware.upload(w, fw, say);
            }
            return null;
        }

        private static ArduFirmware.Apj newest(int id, java.net.http.HttpClient http, java.util.function.Consumer<String> say) throws Exception {
            say.accept("Looking up ArduRover for board " + id + " ...");
            String url = ArduFirmwareFlow.latest(id, ArduFirmwareFlow.VEHICLE_ROVER, http);
            if (url == null) return null;
            say.accept("Downloading ...");
            return ArduFirmware.parseApj(ArduFirmwareFlow.download(url, http));
        }

        /** NEXT once the search is over: the board taken AND its identity read (the restart's check needs it). */
        @Override
        boolean canContinue() {
            return !flashing && !searching && state.isRover();
        }

        @Override
        String status() {
            if (state.found == null && letGo != null) return de.droiddrone.pc.rover.setup.PixhawkWords.PX4_STATUS;
            if (state.found == null) return "A Pixhawk on USB first.";
            MavSession fc = state.fc();
            return state.isRover() || fc == null ? null : notARover(fc.mavType());
        }
    }
}
