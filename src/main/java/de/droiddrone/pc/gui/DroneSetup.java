package de.droiddrone.pc.gui;

import de.droiddrone.pc.ArmSwitch;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.gui.CheckRow.State;
import de.droiddrone.pc.gui.WizardDialog.Page;
import de.droiddrone.pc.setup.Beepers;
import de.droiddrone.pc.setup.BetaflightPlan;
import de.droiddrone.pc.setup.BetaflightUsb;
import de.droiddrone.pc.setup.CliWrite;
import de.droiddrone.pc.setup.EscCheck;
import de.droiddrone.pc.setup.GpsSearch;
import de.droiddrone.pc.setup.GpsSetup;
import de.droiddrone.pc.setup.ModeSwitch;
import de.droiddrone.pc.setup.SetupBoard;
import de.droiddrone.pc.setup.SetupConfirm;
import de.droiddrone.pc.setup.SetupPlanner;
import de.droiddrone.pc.setup.SetupPlanner.Gps;

import javax.swing.DefaultComboBoxModel;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.SpinnerNumberModel;
import java.awt.FlowLayout;
import java.awt.Font;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Drone setup: the Betaflight settings DRAUPNE Link needs - receiver mode MSP, serial_update_rate_hz and the battery's
 * cell count (6S unless the pilot changes it) - set over USB with nothing else to click; the GPS (its UART and the
 * compass, when the drone has one); the flight mode switch the pilot picks (AUX2 by default: acro, angle, GPS
 * position hold; or left as it is); ARM, PREARM, GPS rescue and the failsafe. The rows say only what the choices
 * next to them don't: what will be written, what is set, what is wrong. A second step (MotorsPage) has the motors and
 * the orientation, with a 3D drone following the real one and the guided check.
 */
final class DroneSetup {
    /**
     * Set when Drone setup wrote or changed a switch (ARM, flight modes, GPS rescue): an older radio calibration may
     * have any switch on those AUX channels, so the radio step is shown again until a calibration is saved.
     */
    static final String RADIO_REDO_KEY = "setup.radioNeedsRedo";

    private DroneSetup() {
    }

    /**
     * Drone setup's steps: Betaflight's settings, then the motors and the orientation (1.0.52: two steps, the pilot).
     * The first-time setup is made of these too (SetupWizard): a step added here is in both.
     */
    static List<Page> pages(MainWindow main) {
        BetaflightPage betaflight = new BetaflightPage(main);
        return List.of(betaflight, new MotorsPage(host(main), betaflight::board));
    }

    /** The main window as the Motors and orientation step's host. */
    private static MotorsPage.Host host(MainWindow main) {
        return new MotorsPage.Host() {
            @Override
            public boolean isLinkActive() {
                return main.isLinkActive();
            }

            @Override
            public String endLinkButton() {
                return main.endLinkButton();
            }

            @Override
            public String setting(String key) {
                return main.config().getString(key);
            }

            @Override
            public void save(Map<String, String> settings) {
                main.save(settings);
            }

            @Override
            public void motorTest(java.awt.Window owner, SetupBoard board, java.util.function.Consumer<Boolean> onClosed) {
                MotorTestDialog.open(owner, main, board, onClosed);
            }

            @Override
            public void orientationCheck(java.awt.Window owner, SetupBoard board, Runnable onPassed, java.util.function.Consumer<String> onClosed) {
                OrientationCheckDialog.open(owner, main, board, onPassed, onClosed);
            }
        };
    }

    /** SETUP &rarr; Drone setup. */
    static void open(MainWindow main) {
        new WizardDialog(main, "Drone setup", pages(main), () -> {
            main.save(Map.of("setup.droneDone", "true"));
            main.logLine("Drone setup finished.");
        }).setVisible(true);
        main.reloadSettings();
    }

    /**
     * SETUP &rarr; Set up a new drone (1.0.52): another drone with its own phone - the drone's steps, the radio when its
     * switches changed, then the phone's steps. This PC is set up already, so its steps aren't in it.
     */
    static void openNewDrone(MainWindow main) {
        List<Page> pages = new java.util.ArrayList<>();
        for (Page p : pages(main)) pages.add(p.in("DRONE"));
        pages.add(new PcSetupWizard.RadioPage(main).in("RADIO")); // skipped unless the switches need it
        for (Page p : PhoneGuideWizard.pages(main)) pages.add(p.in(p instanceof PhoneGuideWizard.ConnectPage ? "CONNECT" : "DEVICE"));
        new WizardDialog(main, "New drone", pages, () -> {
            main.save(Map.of("setup.droneDone", "true", "setup.phoneDone", "true"));
            main.logLine("New drone set up.");
        }).setVisible(true);
        main.reloadSettings();
    }

    /** The radio must be calibrated again: Drone setup changed the switches since the last calibration. */
    static boolean radioNeedsRedo(PcConfig config) {
        return "true".equalsIgnoreCase(config.getString(RADIO_REDO_KEY));
    }

    /** "Calibrate the radio again so AUX1 (ARM) and AUX2 (flight modes) are the right switches." */
    static String radioRedoText(PcConfig config) {
        ModeSwitch.Purpose[] purposes = ModeSwitch.purposes(config);
        List<String> named = new java.util.ArrayList<>();
        for (int i = 0; i < purposes.length; i++) {
            if (purposes[i] != null) named.add("AUX" + (i + 1) + " (" + purposes[i].title() + ")");
        }
        if (named.isEmpty()) return "Recalibrate the radio so each AUX is the right switch.";
        if (named.size() == 1) return "Recalibrate the radio so " + named.get(0) + " is the right switch.";
        return "Recalibrate the radio so " + String.join(", ", named.subList(0, named.size() - 1)) + " and "
                + named.get(named.size() - 1) + " are the right switches.";
    }

    /** Finds the flight controller on USB, reads the settings, fixes them, and checks they stuck. */
    static final class BetaflightPage extends Page {
        /**
         * OBSERVATION (1.0.48): whether the chosen phone's drone has a calibrated compass, as read here - its view cone
         * on the observation map says "heading approximate" until it has (the phone can't tell).
         */
        private void rememberCompass(boolean calibrated) {
            String phone = main.config().getString(de.droiddrone.pc.Names.PHONE_NAME_KEY);
            if (phone == null || phone.isBlank()) return;
            String key = de.droiddrone.pc.observe.HeadingChoice.calibratedKey(phone);
            if (Boolean.toString(calibrated).equalsIgnoreCase(main.config().getString(key))) return;
            javax.swing.SwingUtilities.invokeLater(() -> main.save(Map.of(key, Boolean.toString(calibrated))));
        }

        /** Automatic attempts at changing the settings before the page says it couldn't. */
        private static final int MAX_APPLIES = 3; // the GPS: turned on, then its modes once it answers
        /** How long to wait for the GPS to talk to Betaflight after a (re)start: it tries its baud rates first. */
        private static final long GPS_WAIT_MS = 12_000;
        /** After the CLI closes (exit or save) Betaflight restarts and its USB port is gone for a few seconds. */
        private static final long RESTART_MS = 6000;
        /** The same error this many times running: the USB link itself is stuck. */
        private static final int SAME_ERROR_LIMIT = 3;
        private static final String WITH_WRITE = "Set on <b>Confirm</b>.";

        /**
         * @param arm        Betaflight's arm switch, or null if ARM isn't on one switch
         * @param armAuxes   every AUX ARM is on (more than one isn't covered by {@link ArmSwitch})
         * @param backup     where Betaflight's settings were saved before writing, or null
         * @param ports      every port that looked like a flight controller this round
         * @param applied    the plan was written and saved (all of it: a write that stops is never saved)
         * @param refused    why a write stopped without saving (Betaflight refused a command, its echo differed, or no
         *                   backup could be made): the board is as it was; null if none
         * @param plan       what needs changing (empty: all set); written when applied
         * @param replaced   what the plan takes off the switches
         * @param board      the board's name and the craft's, for the USB row ("" if none)
         * @param battery    the battery as Betaflight sees it, or null if it couldn't be asked
         * @param receiverNow the receiver(s) on before any change, for the log and the list of changes
         * @param prearmTarget the PREARM switch chosen (AUX number, 0 = leave as it is)
         * @param prearmAuxes every AUX PREARM is on in Betaflight
         * @param boardId    the flight controller's id (SetupConfirm.boardId), or null if it couldn't be read
         */
        private record Read(String port, String version, boolean msp, int rate, int target, int cells, int cellTarget,
                            boolean applied, String error, ArmSwitch arm, java.nio.file.Path backup, List<String> ports,
                            ModeSwitch modeTarget, ModeSwitch.Plan modes, Boolean gpsFound, String rescueNote,
                            int rescueTarget, String failsafe, ModeSwitch.Failsafe failsafeTarget, boolean rescueFitted,
                            String failsafeProblem, String failsafeNote, int armTarget, String refused,
                            List<BetaflightPlan.Change> plan, List<String> replaced, String board,
                            BetaflightUsb.BatteryState battery, Set<Integer> armAuxes, String receiverNow, boolean cellsConfirmed,
                            int prearmTarget, Set<Integer> prearmAuxes, Gps gps, String boardId) {
            Read(String port, String error, int cellTarget, ModeSwitch modeTarget, int rescueTarget,
                 ModeSwitch.Failsafe failsafeTarget, int armTarget, int prearmTarget, List<String> ports, Gps gps) {
                this(port, "", false, -1, 0, -1, cellTarget, false, error, null, null, ports, modeTarget, null, null, null,
                        rescueTarget, null, failsafeTarget, false, null, null, armTarget, null, List.of(), List.of(), "", null,
                        Set.of(), "", false, prearmTarget, Set.of(), gps, null);
            }

            /** A switch (ARM, flight modes, GPS rescue) was written this round: the radio calibration may be off. */
            boolean switchesWritten() {
                return applied && modes != null && !modes.commands().isEmpty();
            }
        }
        /** Why the last write stopped without saving, shown with the port until a write goes through cleanly. */
        private String lastRefused;
        static final String CELLS_KEY = "drone.cellCount";
        /** The pilot has confirmed (or changed) the cell count: only then is it forced in Betaflight. */
        static final String CELLS_CONFIRMED_KEY = "drone.cellCountConfirmed";
        static final String MOTORS_CHECKED_KEY = "setup.motorsChecked";

        private final MainWindow main;
        private final CheckRow usb = new CheckRow("Flight controller on USB");
        /** The settings, and CONFIRM: nothing is written before the press. */
        private final Combined settings = new Combined("Betaflight settings");
        private javax.swing.JButton confirmButton;
        /**
         * Everything on the page was confirmed and is in Betaflight: the rows may be green. Off on any change. Saved as
         * the board's id (1.0.49): another flight controller isn't confirmed by it.
         */
        static final String CONFIRMED_KEY = "drone.confirmed";
        /** CONFIRM, and the confirmed state, of one board (SetupConfirm): a drone plugged in afterwards needs its own. */
        private final SetupConfirm confirm = new SetupConfirm();
        /**
         * The board the last round read (SetupConfirm.boardId), what CONFIRM is pressed for; null = none read. Set on
         * the Swing thread, read by the second step's live thread too ({@link #board()}).
         */
        private volatile String lastBoardId;

        /**
         * The flight controller this page shows, for every tool that works on it over USB (F-060 the motor test;
         * F-071 the orientation check, the compass calibration, the live view behind CALIBRATE, FIND GPS, the ESC
         * row): each opens that board and no other (SetupBoard.open).
         */
        SetupBoard board() {
            return board(chosenPort, lastFcPort, lastBoardId);
        }

        /**
         * The rule: the USB port and the id of the board the last round read - what CONFIRM is for. The id is null
         * when the board does not say it: then the port alone. A port the pilot has chosen and nothing was read on
         * yet: that port alone, never the board read on another. Null: nothing read and the port on Automatic - a
         * tool then takes only a board that is alone on USB.
         */
        static SetupBoard board(String chosenPort, String lastFcPort, String lastBoardId) {
            if (chosenPort != null && !chosenPort.equals(lastFcPort)) return new SetupBoard(chosenPort, null);
            return lastFcPort == null ? null : new SetupBoard(lastFcPort, lastBoardId);
        }
        private final Part receiver = settings.part("Receiver");
        private final Part stickDelay = settings.part("Stick delay");
        private final Part battery = settings.part("Battery");
        /** AVIONICS: GPS [No / Yes] PORT [UART3]; with Yes the COMPASS row slides out under it. */
        private final Section gpsSection = settings.section("AVIONICS");
        private final Part gps = gpsSection.part("GPS");
        private final Part compassPart = gpsSection.part("Compass");
        /** PORT [UART3] beside the GPS choice: shown with Yes. */
        private JComponent portBox;
        /**
         * The GPS answer is the default (Yes), not the pilot's: a round that finds no GPS with a battery in sets No and
         * the failsafe to Drop (the pilot's rule, 1.0.52); without a battery it asks for one first.
         */
        private boolean gpsAuto;
        private javax.swing.JComboBox<String> gpsChoice;
        private javax.swing.JComboBox<String> compassChoice;
        private javax.swing.JComboBox<String> uartChoice;
        private javax.swing.JButton calibrateCompass;
        private Fold gpsFold;
        /** The pilot's answer; shown from the evidence (a GPS rescue failsafe) until answered or read from Betaflight. */
        private volatile boolean gpsYes;
        private boolean gpsAnswered;
        private volatile boolean compassYes;
        private volatile int gpsUart = GpsSetup.DEFAULT_UART;
        /** The compass calibration has the flight controller's USB port: this page leaves it alone meanwhile. */
        private boolean compassCalOpen;
        /** FIND GPS (1.0.68): every free UART tried in turn until the GPS answers - GpsSearch. */
        private javax.swing.JButton findGps;
        /** FIND GPS pressed while a round runs: it starts when the round is over. */
        private boolean searchWanted;
        /** A search runs: the rounds wait. */
        private boolean searching;
        /** What the last search found not, kept in the GPS row until a GPS choice changes. */
        private String searchSaid;
        /** The USB port the flight controller was last read on: the search opens that one. */
        private volatile String lastFcPort;
        private final Section switches = settings.section("SWITCHES");
        private final Part armRow = switches.part("Arm");
        private final Part prearmRow = switches.part("Prearm");
        private final Part modeRow = switches.part("Flight modes");
        private final Part rescueRow = switches.part("GPS rescue");
        private Fold rescueFold;
        /** The pilot's choice; null = leave Betaflight's modes as they are. Read by the background round. */
        private volatile ModeSwitch modeSwitch;
        /** GPS rescue's own switch (AUX number, 0 = none), fitted when Betaflight's failsafe is GPS rescue. */
        private volatile int rescueAux;
        /** The ARM switch (AUX number, 0 = leave ARM as it is in Betaflight); AUX1 by default. */
        private volatile int armAux;
        private javax.swing.JComboBox<String> armChoice;
        /** The PREARM switch (AUX number, 0 = leave PREARM as it is in Betaflight); AUX3 by default. */
        private volatile int prearmAux;
        private javax.swing.JComboBox<String> prearmChoice;
        private final Section failsafeSection = settings.section("FAILSAFE");
        private final Part failsafeRow = failsafeSection.part("Failsafe");
        /**
         * ESCS (1.0.71): what each ESC runs and its own beacon - BLHeli_S kinds beep through the motors after 10 min
         * at rest, whatever Betaflight says - read through the flight controller (battery in), and BEACON OFF.
         * Not part of CONFIRM: it is the ESCs' own memory, read and written only when the pilot asks. An ESC that did
         * not answer with the battery in is red and keeps the page not done (F-080, {@link #escHold}).
         */
        private final Section escSection = settings.section("ESCS");
        private final Part escRow = escSection.part("ESC beacon");
        private javax.swing.JButton readEscs, beaconOff;
        /** Read ESCs (1) or Beacon off (2) pressed while a round runs: it starts when the round is over. */
        private int escWanted;
        /** The ESCs have the USB port: the rounds wait. */
        private boolean escBusy;
        private static final String ESC_HINT = "Battery in, props off: <b>Read ESCs</b>.";
        /**
         * F-080: ESCs that did not answer a read with the battery in, by board (saved, EscCheck.Hold.KEY) - motor 1 then
         * stayed still until the battery was unplugged. The row is red and the page not done for that board until a
         * read in which all answer.
         */
        private final EscCheck.Hold escHold = new EscCheck.Hold();
        /** The ESC row was set for a board read on this page (the first round, then another board). */
        private boolean escRowRead;
        /** The pilot's failsafe choice: GPS rescue by default (Drop without a GPS). */
        private volatile ModeSwitch.Failsafe failsafeChoice = ModeSwitch.Failsafe.KEEP;
        private javax.swing.JComboBox<ModeSwitch.Failsafe> failsafeCombo;
        private javax.swing.JComboBox<String> rescueChoice;
        private static final String MODES_OFF = "Leave as it is";
        private javax.swing.JComboBox<String> auxChoice;
        private final List<javax.swing.JComboBox<ModeSwitch.Mode>> positionChoices = new java.util.ArrayList<>();
        /** The flight controller's version line once read: modes it is too old for can't be chosen. */
        private volatile String fcVersion = "";
        private boolean revertingChoice;
        /** Which port to use; "Automatic" = the first that answers as Betaflight. */
        private final javax.swing.JComboBox<String> portChoice = new javax.swing.JComboBox<>(new String[]{AUTOMATIC});
        private static final String AUTOMATIC = "Automatic";
        private volatile String chosenPort; // null = automatic
        private JSpinner cellSpinner;
        /** The pilot's choice; read by the background round, so a change made meanwhile is noticed after it. */
        private volatile int cells;
        /** The count is the pilot's (confirmed or changed): before that Betaflight keeps what it has. */
        private volatile boolean cellsConfirmed;
        /** "Use measured: 4S": Betaflight's own count while a battery is in. */
        private javax.swing.JButton measuredCells;
        private int measured;
        /** The spinner follows a count Betaflight already forces: not the pilot's doing. */
        private boolean syncingSpinner;
        /** The same settings by hand, in Betaflight Configurator: behind the USB row's "By hand" button. */
        private String manualHtml = "";
        private javax.swing.JButton byHand;
        /** RETRY while nothing answers, READ AGAIN once the flight controller is there. */
        private javax.swing.JButton readAgain;
        /** DISCONNECT lets go of the USB port (for Betaflight Configurator); RECONNECT carries on. */
        private javax.swing.JButton disconnect;
        private boolean paused;
        private boolean busy;
        private boolean found;
        /**
         * 1.0.56, the pilot: users thought the FC wasn't connecting, as it takes a while. A port is being opened now
         * (the round's thread): the status says CONNECTING; and for a while after the page opens, "not found" is
         * still LOOKING, not a warning (Windows takes seconds to list a board just plugged in).
         */
        private volatile boolean connecting;
        private long lookingSince;
        static final long LOOKING_MS = 12_000;
        private boolean failed;
        private boolean done;
        /** Done, and everything is as it should be (the unplug line); otherwise something needs doing by hand. */
        private boolean cleanDone;
        /** The page was left (Next, Back, Close, Disconnect) while a round ran: it reads, but writes nothing. */
        private volatile boolean abandoned;
        /** What the last write took off the switches, for the rows after the check that followed. */
        private List<String> lastReplaced = List.of();
        /** When the CLI last closed: Betaflight restarts, so the port is gone for a while (not "not found"). */
        private long restartedAt;
        private String lastError;
        private int sameErrorCount;
        private int applies;
        private long nextTry;

        BetaflightPage(MainWindow main) {
            this.main = main;
        }

        @Override
        String title() {
            return "Betaflight";
        }

        @Override
        String hint() {
            return "Battery in the drone, USB to this PC. <b>Props off.</b><br>If unsure, keep the defaults.";
        }

        /** Rank for a combined row's light: the worst part shows; INFO (nothing to do) only when all are. */
        private static int rank(State s) {
            return switch (s) {
                case BAD -> 5;
                case WARN -> 4;
                case PENDING -> 3;
                case TODO -> 2;
                case OK -> 1;
                case INFO -> 0;
            };
        }

        /**
         * Every Betaflight setting on one row: one light (the worst of them), a line per setting beside its choice, the
         * lines in sections (GPS, SWITCHES, FAILSAFE) with a small light each, and CONFIRM at the bottom.
         */
        private static final class Combined {
            final CheckRow row;
            final List<Part> parts = new java.util.ArrayList<>();
            final List<Section> sections = new java.util.ArrayList<>();
            /** At the bottom, beside CONFIRM: what it does; what is still not set after a failed write. */
            final WrappingText footerText = WrappingText.fitting("", Theme.font(Font.PLAIN, 13f), Theme.MUTED);

            Combined(String title) {
                row = new CheckRow(title);
                footerText.setVisible(false);
            }

            Part part(String label) {
                Part p = new Part(this, label);
                parts.add(p);
                return p;
            }

            Section section(String title) {
                Section s = new Section(this, title);
                sections.add(s);
                return s;
            }

            void footer(String html) {
                footerText.setHtml(html);
                footerText.setVisible(!html.isEmpty());
            }

            /**
             * Shown instead of the worst part, on the row's light and every section's: red while CONFIRM hasn't been
             * pressed (the pilot: not confirmed is red, not orange), busy while its write runs; null = the parts' own.
             */
            State override = State.BAD;

            void refresh() {
                State worst = State.INFO;
                for (Part p : parts) {
                    if (!p.hidden && rank(p.state) > rank(worst)) worst = p.state;
                }
                for (Section s : sections) {
                    s.refresh();
                    if (!s.note.isEmpty() && rank(State.WARN) > rank(worst)) worst = State.WARN;
                }
                row.set(override != null ? override : worst, "");
            }
        }

        /** A group of lines under a small heading with its own light: GPS, SWITCHES, FAILSAFE. */
        private static final class Section {
            final Combined owner;
            final String title;
            final List<Part> parts = new java.util.ArrayList<>();
            final Dot dot = new Dot();
            /** A warning under the lines (the radio calibration to redo); "" for none. */
            String note = "";
            final WrappingText noteText = WrappingText.fitting("", Theme.font(Font.PLAIN, 13f), Theme.WARN);

            Section(Combined owner, String title) {
                this.owner = owner;
                this.title = title;
                noteText.setVisible(false);
            }

            Part part(String label) {
                Part p = owner.part(label);
                parts.add(p);
                return p;
            }

            void note(String html) {
                note = html;
                noteText.setHtml(html.isEmpty() ? "" : "<b>" + html + "</b>");
                noteText.setVisible(!html.isEmpty());
                owner.refresh();
            }

            void refresh() {
                State worst = State.INFO;
                for (Part p : parts) {
                    if (!p.hidden && rank(p.state) > rank(worst)) worst = p.state;
                }
                if (!note.isEmpty() && rank(State.WARN) > rank(worst)) worst = State.WARN;
                dot.state = owner.override != null ? owner.override : worst;
                dot.repaint();
            }

            /** The heading with its light, the lines under it set in from the left, the note last. */
            JComponent build(JComponent... lines) {
                JPanel panel = new JPanel();
                panel.setLayout(new javax.swing.BoxLayout(panel, javax.swing.BoxLayout.Y_AXIS));
                panel.setOpaque(false);
                JPanel head = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
                head.setOpaque(false);
                head.add(dot);
                head.add(Theme.label(title, Theme.headingFont(13f), Theme.TEXT));
                panel.add(head);
                JPanel body = new JPanel();
                body.setLayout(new javax.swing.BoxLayout(body, javax.swing.BoxLayout.Y_AXIS));
                body.setOpaque(false);
                body.setBorder(javax.swing.BorderFactory.createEmptyBorder(0, SECTION_INSET, 0, 0));
                for (JComponent l : lines) body.add(l);
                body.add(noteText);
                for (java.awt.Component c : body.getComponents()) {
                    if (c instanceof JComponent j) j.setAlignmentX(javax.swing.JComponent.LEFT_ALIGNMENT);
                }
                panel.add(body);
                for (java.awt.Component c : panel.getComponents()) {
                    if (c instanceof JComponent j) j.setAlignmentX(javax.swing.JComponent.LEFT_ALIGNMENT);
                }
                return panel;
            }
        }

        /** The lines of a section sit this far in from its heading's light. */
        private static final int SECTION_INSET = 18;

        /** A section's light: a small disc (a ring while still to confirm) in the state's colour. */
        private static final class Dot extends JComponent {
            State state = State.PENDING;

            Dot() {
                setPreferredSize(new java.awt.Dimension(12, 12));
            }

            @Override
            protected void paintComponent(java.awt.Graphics graphics) {
                java.awt.Graphics2D g = Theme.smooth((java.awt.Graphics2D) graphics.create());
                java.awt.Color c = switch (state) {
                    case OK -> Theme.OK;
                    case WARN -> Theme.WARN;
                    case BAD -> Theme.BAD;
                    case INFO, TODO -> Theme.MUTED;
                    case PENDING -> Theme.LINE;
                };
                g.setColor(c);
                if (state == State.TODO) {
                    g.setStroke(new java.awt.BasicStroke(1.8f));
                    g.drawOval(1, 1, getWidth() - 3, getHeight() - 3);
                } else {
                    g.fillOval(0, 0, getWidth() - 1, getHeight() - 1);
                }
                g.dispose();
            }
        }

        /**
         * One setting's line in a combined row; set like a row of its own. With a cell, its text shows there (beside
         * its choice, coloured by its state) instead of in the row's text.
         */
        private static final class Part {
            final Combined owner;
            final String label;
            State state = State.PENDING;
            String text = "";
            /** Not shown, and not counted (GPS rescue without a GPS). */
            boolean hidden;
            WrappingText cell;

            Part(Combined owner, String label) {
                this.owner = owner;
                this.label = label;
            }

            Part set(State state, String text) {
                this.state = state;
                this.text = text;
                if (cell != null) {
                    String color = switch (state) {
                        case BAD -> Theme.BAD_HEX;
                        case WARN -> Theme.WARN_HEX;
                        case OK -> Theme.OK_HEX;
                        case TODO -> Theme.TEXT_HEX;
                        case PENDING, INFO -> Theme.MUTED_HEX;
                    };
                    cell.setHtml(text.isEmpty() ? "" : "<span style='color:" + color + "'>" + text + "</span>");
                    if (cell.isVisible() == text.isEmpty()) { // nothing to say: no empty line (under the flight modes)
                        cell.setVisible(!text.isEmpty());
                        if (cell.getParent() instanceof JComponent parent) parent.revalidate();
                    }
                }
                owner.refresh();
                return this;
            }
        }

        /** Label width of a switch line, so the choices line up in columns. */
        private static final int LINE_LABEL_W = 104;

        /**
         * A switch's line: its label and choices on the left, its state beside them in the rest of the width (wrapping
         * when it is a long one).
         */
        private static JComponent line(Part part, String label, JComponent... choices) {
            return line(part, label, false, choices);
        }

        /** @param below the state under the choices, across the width, for a line whose choices fill it (the flight modes) */
        private static JComponent line(Part part, String label, boolean below, JComponent... choices) {
            JPanel line = new JPanel(new java.awt.BorderLayout(10, 0));
            line.setOpaque(false);
            // below (the flight modes): label and lists side by side, the lists wrapping under each other when narrow
            // (FlowWrap) - the lists start where every other line's do (1.0.52)
            JPanel left = new JPanel(below ? new java.awt.BorderLayout(8, 0) : new FlowLayout(FlowLayout.LEFT, 8, 2));
            left.setOpaque(false);
            javax.swing.JLabel l = Theme.label(label, Theme.headingFont(12f), Theme.MUTED);
            if (below) { // the lists have small headings over them: the label on the lists' line, not between
                left.setBorder(javax.swing.BorderFactory.createEmptyBorder(2, 8, 2, 0));
                l.setBorder(javax.swing.BorderFactory.createEmptyBorder(l.getFontMetrics(Theme.headingFont(11f)).getHeight() + 5, 0, 0, 0));
                l.setVerticalAlignment(javax.swing.SwingConstants.TOP);
            }
            l.setPreferredSize(new java.awt.Dimension(LINE_LABEL_W, l.getPreferredSize().height));
            if (below) {
                left.add(l, java.awt.BorderLayout.WEST);
                left.add(choices[0], java.awt.BorderLayout.CENTER);
            } else {
                left.add(l);
                for (JComponent c : choices) left.add(c);
            }
            part.cell = WrappingText.fitting("", Theme.font(Font.PLAIN, 13f), Theme.MUTED);
            if (below) {
                line.add(left, java.awt.BorderLayout.NORTH);
                part.cell.setBorder(javax.swing.BorderFactory.createEmptyBorder(2, LINE_LABEL_W + 16, 4, 0)); // under the lists
                line.add(part.cell, java.awt.BorderLayout.SOUTH);
            } else {
                line.add(left, java.awt.BorderLayout.WEST);
                part.cell.setBorder(javax.swing.BorderFactory.createEmptyBorder(6, 0, 0, 0));
                line.add(part.cell, java.awt.BorderLayout.CENTER);
            }
            return line;
        }

        /** An AUX choice: "Leave as it is" / "None", AUX1 ... AUX8, all the same width. */
        private static javax.swing.JComboBox<String> auxCombo(String none) {
            String[] items = new String[ModeSwitch.MAX_AUX + 1];
            items[0] = none;
            for (int i = 1; i <= ModeSwitch.MAX_AUX; i++) items[i] = "AUX" + i;
            javax.swing.JComboBox<String> c = new javax.swing.JComboBox<>(items);
            c.setPrototypeDisplayValue(MODES_OFF);
            return c;
        }

        @Override
        JComponent build() {
            JPanel col = WizardDialog.column();
            cells = savedCells();
            cellsConfirmed = "true".equalsIgnoreCase(main.config().getString(CELLS_CONFIRMED_KEY));
            cellSpinner = new JSpinner(new SpinnerNumberModel(cells, BetaflightPlan.MIN_CELLS, BetaflightPlan.MAX_CELLS, 1));
            cellSpinner.setFont(Theme.headingFont(16f));
            ((JSpinner.DefaultEditor) cellSpinner.getEditor()).getTextField().setColumns(2);
            cellSpinner.addChangeListener(e -> cellsChanged((Integer) cellSpinner.getValue()));
            cellSpinner.setToolTipText("Cell count of this drone's packs");
            measuredCells = Theme.secondaryButton("Use measured");
            measuredCells.addActionListener(e -> cellSpinner.setValue(measured));
            measuredCells.setToolTipText("Cell count of the battery plugged in now");
            measuredCells.setVisible(false);
            confirm.restore(main.config().getString(CONFIRMED_KEY));
            confirmButton = Theme.primaryButton("Confirm");
            confirmButton.setFont(Theme.headingFont(12.5f));
            confirmButton.setBorder(javax.swing.BorderFactory.createEmptyBorder(8, 16, 8, 16));
            confirmButton.addActionListener(e -> confirmNow());
            confirmButton.setToolTipText("Write these settings to the flight controller (backed up first)");
            confirmButton.setVisible(!confirm.confirmed());
            confirmButton.setEnabled(false);
            // the card: the link's settings, then GPS, SWITCHES and FAILSAFE as sections, CONFIRM at the bottom
            JPanel card = new JPanel();
            card.setLayout(new javax.swing.BoxLayout(card, javax.swing.BoxLayout.Y_AXIS));
            card.setOpaque(false);
            JPanel link = new JPanel(); // the link's own settings, set in like the sections' lines so every label lines up
            link.setLayout(new javax.swing.BoxLayout(link, javax.swing.BoxLayout.Y_AXIS));
            link.setOpaque(false);
            link.setBorder(javax.swing.BorderFactory.createEmptyBorder(0, SECTION_INSET, 0, 0));
            link.add(line(receiver, "RECEIVER"));
            link.add(line(stickDelay, "STICK DELAY"));
            link.add(line(battery, "BATTERY", cellSpinner, Theme.label("S", Theme.headingFont(14f), Theme.TEXT), measuredCells));
            for (java.awt.Component c : link.getComponents()) {
                if (c instanceof JComponent j) j.setAlignmentX(javax.swing.JComponent.LEFT_ALIGNMENT);
            }
            card.add(link);
            card.add(javax.swing.Box.createVerticalStrut(8));
            JComponent gpsChoice = gpsChoices();
            JComponent compassLine = compassLine();
            JComponent gpsLine = line(gps, "GPS", gpsChoice, portBox, findGps);
            card.add(gpsSection.build(gpsLine, compassLine));
            card.add(javax.swing.Box.createVerticalStrut(8));
            rescueFold = new Fold(line(rescueRow, "GPS RESCUE", rescueChoices()), gpsYes);
            rescueRow.hidden = !gpsYes;
            card.add(switches.build(line(modeRow, "FLIGHT MODES", true, modeChoices()), line(armRow, "ARM", armChoices()),
                    line(prearmRow, "PREARM", prearmChoices()), rescueFold));
            card.add(javax.swing.Box.createVerticalStrut(8));
            card.add(failsafeSection.build(line(failsafeRow, "SIGNAL LOST", failsafeChoices())));
            card.add(javax.swing.Box.createVerticalStrut(8));
            readEscs = Theme.secondaryButton("Read ESCs");
            readEscs.setToolTipText("Reads each ESC's firmware and beacon through the flight controller. Battery in, props off. No motor turns; the ESCs restart after (their start-up tones)");
            readEscs.addActionListener(e -> escsNow(false));
            readEscs.setEnabled(false);
            beaconOff = Theme.secondaryButton("Beacon off");
            beaconOff.setToolTipText("Sets each ESC's Beacon Delay to Infinite: no motor beeps at rest. Writes the ESCs (old settings kept in a file)");
            beaconOff.addActionListener(e -> escsNow(true));
            beaconOff.setVisible(false);
            card.add(escSection.build(line(escRow, "ESCS", readEscs, beaconOff)));
            escRow.set(State.INFO, ESC_HINT);
            escHold.restore(main.config().getString(EscCheck.Hold.KEY)); // shown once a round says which board it is
            card.add(javax.swing.Box.createVerticalStrut(10));
            alsoSetsText.setVisible(false); // Q-003: above CONFIRM, what it also writes that no row shows
            card.add(alsoSetsText);
            JPanel bottom = new JPanel(new java.awt.BorderLayout(14, 0));
            bottom.setOpaque(false);
            settings.footerText.setBorder(javax.swing.BorderFactory.createEmptyBorder(6, 0, 0, 0));
            bottom.add(settings.footerText, java.awt.BorderLayout.CENTER);
            JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
            buttons.setOpaque(false);
            buttons.add(confirmButton);
            bottom.add(buttons, java.awt.BorderLayout.EAST);
            card.add(bottom);
            for (java.awt.Component c : card.getComponents()) { // all at the left edge
                if (c instanceof JComponent j) j.setAlignmentX(javax.swing.JComponent.LEFT_ALIGNMENT);
            }
            settings.row.addBelow(card);
            portChoice.setToolTipText("The flight controller's USB port");
            portChoice.addActionListener(e -> {
                Object c = portChoice.getSelectedItem();
                String chosen = c == null || AUTOMATIC.equals(c) ? null : c.toString();
                if (java.util.Objects.equals(chosen, chosenPort)) return;
                chosenPort = chosen;
                done = false;
                nextTry = 0;
            });
            TacticalCombo.install(portChoice);
            usb.addComponent(portChoice);
            portChoice.setVisible(false); // shown once more than one port is found
            byHand = usb.addAction("By hand", this::showByHand);
            byHand.setToolTipText("The same settings in Betaflight Configurator");
            readAgain = usb.addAction("Retry", this::checkModesAgain);
            readAgain.setToolTipText("Read the flight controller again");
            disconnect = usb.addAction("Disconnect", this::togglePaused);
            disconnect.setToolTipText("Free the USB port (e.g. for Betaflight Configurator)");
            WizardDialog.addRow(col, usb);
            WizardDialog.addRow(col, settings.row);
            showManual();
            usb.set(State.PENDING, "Searching...");
            receiver.set(State.PENDING, "");
            stickDelay.set(State.PENDING, "");
            battery.set(cellsConfirmed ? State.PENDING : State.INFO, "");
            ArmSwitch known = ArmSwitch.parse(main.config().getString(ArmSwitch.KEY));
            armRow.set(State.PENDING, armAux > 0 || known == null ? "" : describe(known));
            prearmRow.set(State.PENDING, "");
            showGpsChoice();
            showModeChoice();
            showRescueChoice();
            showFailsafeChoice();
            showConfirmState();
            return col;
        }

        /** GPS [No / Yes]: in the GPS row. Not asked yet: Yes when the saved choices want a GPS (a GPS rescue failsafe). */
        private JComponent gpsChoices() {
            Boolean saved = GpsSetup.parseYesNo(main.config().getString(GpsSetup.GPS_KEY));
            // not answered yet: Yes by default, and the rounds look for the GPS (gpsAuto)
            gpsAnswered = true;
            gpsAuto = saved == null;
            gpsYes = saved == null || saved;
            compassYes = Boolean.TRUE.equals(GpsSetup.parseYesNo(main.config().getString(GpsSetup.COMPASS_KEY)));
            gpsUart = GpsSetup.parseUart(main.config().getString(GpsSetup.UART_KEY));
            gpsChoice = new javax.swing.JComboBox<>(new String[]{"No", "Yes"});
            gpsChoice.setToolTipText("Drone has GPS: enables GPS, GPS rescue and position hold");
            gpsChoice.setSelectedIndex(gpsYes ? 1 : 0);
            TacticalCombo.install(gpsChoice);
            gpsChoice.addActionListener(e -> {
                if (revertingChoice) return;
                boolean yes = gpsChoice.getSelectedIndex() == 1;
                if (yes != gpsYes || gpsAuto) {
                    gpsAuto = false; // the pilot's own answer from now on
                    choiceChanged();
                    setGps(yes, true, true);
                }
            });
            JPanel port = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
            port.setOpaque(false);
            port.add(Theme.label("PORT", Theme.headingFont(12f), Theme.MUTED));
            uartChoice = new javax.swing.JComboBox<>(uartItems(List.of()));
            uartChoice.setToolTipText("UART the GPS is wired to (RX-TX, TX-RX); usually UART3");
            uartChoice.setSelectedItem("UART" + gpsUart);
            TacticalCombo.install(uartChoice);
            uartChoice.addActionListener(e -> uartChoiceChanged());
            port.add(uartChoice);
            port.setVisible(gpsYes);
            portBox = port;
            findGps = Theme.secondaryButton("Find GPS");
            findGps.setToolTipText("Tries each free UART until the GPS answers (battery in, props off). "
                    + "Writes and saves Betaflight, about 20 s a port");
            findGps.addActionListener(e -> findGpsNow());
            findGps.setEnabled(false);
            return gpsChoice;
        }

        /** COMPASS [No / Yes] [Calibrate compass]: its own row under GPS, sliding out with Yes. */
        private JComponent compassLine() {
            compassChoice = new javax.swing.JComboBox<>(new String[]{"No", "Yes"});
            compassChoice.setToolTipText("Compass on the GPS or board, for heading and GPS rescue. "
                    + "Calibrate once, away from metal");
            compassChoice.setSelectedIndex(compassYes ? 1 : 0);
            TacticalCombo.install(compassChoice);
            compassChoice.addActionListener(e -> compassChoiceChanged());
            calibrateCompass = Theme.secondaryButton("Calibrate compass");
            calibrateCompass.setToolTipText("Turn the drone round every axis for 30 s (USB, props off)");
            calibrateCompass.addActionListener(e -> calibrateCompassNow());
            calibrateCompass.setVisible(compassYes);
            calibrateCompass.setEnabled(false);
            compassPart.hidden = !gpsYes;
            gpsFold = new Fold(line(compassPart, "COMPASS", compassChoice, calibrateCompass), gpsYes);
            return gpsFold;
        }

        /** "UART1" ... as the board has them (UART1-6 until Betaflight has said), the chosen one always among them. */
        private String[] uartItems(List<Integer> fromFc) {
            List<Integer> uarts = new java.util.ArrayList<>(fromFc);
            if (uarts.isEmpty()) for (int i = 1; i <= GpsSetup.UARTS_OFFERED; i++) uarts.add(i);
            if (!uarts.contains(gpsUart)) uarts.add(gpsUart);
            uarts.sort(null);
            return uarts.stream().map(u -> "UART" + u).toArray(String[]::new);
        }

        /** The UART list follows the board once read, keeping the choice. */
        private void showUarts(List<Integer> fromFc) {
            String[] items = uartItems(fromFc);
            DefaultComboBoxModel<String> model = (DefaultComboBoxModel<String>) uartChoice.getModel();
            boolean same = model.getSize() == items.length;
            for (int i = 0; same && i < items.length; i++) same = items[i].equals(model.getElementAt(i));
            if (same) return;
            revertingChoice = true;
            uartChoice.setModel(new DefaultComboBoxModel<>(items));
            uartChoice.setSelectedItem("UART" + gpsUart);
            revertingChoice = false;
        }

        /**
         * The GPS answer: the details slide out (or away) under the row, GPS RESCUE under the switches, the GPS modes
         * and the GPS rescue failsafe come and go from their lists (a GPS choice without a GPS becomes Angle / Leave as it is).
         * @param save the pilot's own answer (not the evidence, nor Betaflight's)
         */
        private void setGps(boolean yes, boolean save, boolean animate) {
            gpsYes = yes;
            if (save) searchSaid = null;
            if (save) {
                gpsAnswered = true;
                main.save(Map.of(GpsSetup.GPS_KEY, yes ? "yes" : "no"));
            }
            if (gpsChoice.getSelectedIndex() != (yes ? 1 : 0)) {
                revertingChoice = true;
                gpsChoice.setSelectedIndex(yes ? 1 : 0);
                revertingChoice = false;
            }
            gpsFold.setShown(yes, animate);
            portBox.setVisible(yes);
            compassPart.hidden = !yes;
            rescueFold.setShown(yes, animate);
            rescueRow.hidden = !yes;
            settings.refresh();
            calibrateCompass.setVisible(yes && compassYes);
            offerGpsModes(yes);
            offerGpsFailsafe(yes);
            showGpsChoice();
            showManual();
            if (!found || failed) return;
            done = false;
            applies = 0;
            nextTry = 0;
        }

        /** The flight mode switch as it was with a GPS, kept while the answer is No so Yes brings it back. */
        static final String MODES_WITH_GPS_KEY = "drone.modeSwitchWithGps";

        /**
         * The GPS modes are on the position lists only with a GPS; a GPS mode chosen without one becomes Angle (and the
         * switch as it was is remembered: Yes again puts it back). The same switch stays, so the radio needs no redo.
         */
        private void offerGpsModes(boolean gps) {
            ModeSwitch current = modeSwitch == null ? ModeSwitch.DEFAULT : modeSwitch;
            ModeSwitch wanted = gps ? current : withoutGps(current);
            if (gps) { // the switch from before the No, if nothing was changed since
                ModeSwitch kept = ModeSwitch.parse(main.config().getString(MODES_WITH_GPS_KEY));
                if (kept != null && !main.config().getString(MODES_WITH_GPS_KEY).isEmpty() && withoutGps(kept).equals(current)) wanted = kept;
            } else if (!wanted.equals(current)) {
                main.save(Map.of(MODES_WITH_GPS_KEY, current.format()));
            }
            // F-086: shown and written as this board's Betaflight can fly it; saved as chosen (the next drone may have it)
            ModeSwitch shown = ModeSwitch.forVersion(wanted, fcVersion);
            showPositions(gps, shown);
            if (modeSwitch == null) return;
            if (!wanted.equals(ModeSwitch.parse(main.config().getString(ModeSwitch.KEY)))) main.save(Map.of(ModeSwitch.KEY, wanted.format()));
            if (shown.equals(modeSwitch)) return;
            modeSwitch = shown;
            choiceChanged();
            showModeChoice();
            showManual();
            if (!found || failed) return;
            done = false;
            applies = 0;
            nextTry = 0;
        }

        /** The switch with every GPS mode replaced by Angle. */
        private static ModeSwitch withoutGps(ModeSwitch m) {
            ModeSwitch.Mode[] p = m.positions();
            for (int i = 0; i < 3; i++) if (p[i].needsGps) p[i] = ModeSwitch.Mode.ANGLE;
            return new ModeSwitch(m.aux(), p[0], p[1], p[2]);
        }

        private static final String POSITION_TIP = "Mode in this position";

        /**
         * F-086: the position lists offer what this board can fly - no GPS modes without a GPS, none its Betaflight is
         * too old for (the reason is the lists' hint) - and show this switch.
         */
        private void showPositions(boolean gps, ModeSwitch shown) {
            ModeSwitch.Mode[] items = ModeSwitch.offered(gps, fcVersion);
            String tip = positionTip(fcVersion);
            revertingChoice = true;
            for (int i = 0; i < 3; i++) {
                var c = positionChoices.get(i);
                boolean same = c.getModel().getSize() == items.length;
                for (int k = 0; same && k < items.length; k++) same = items[k] == c.getModel().getElementAt(k);
                if (!same) c.setModel(new DefaultComboBoxModel<>(items));
                c.setSelectedItem(shown.positions()[i]);
                c.setToolTipText(tip);
            }
            revertingChoice = false;
        }

        /** A position list's hint: what it is, and why it lacks a mode on this board ("GPS position hold needs Betaflight 2025.12 ..."). */
        static String positionTip(String version) {
            String why = ModeSwitch.notOffered(version);
            return why == null ? POSITION_TIP : POSITION_TIP + ". " + why;
        }

        /**
         * F-086: the board's Betaflight is known (another board, or the first read): the lists offer what it can fly, and
         * a mode it is too old for becomes Angle on the switch shown and written - not saved, the pilot's next drone may
         * have it. The round that follows reads again for that switch; CONFIRM stays as it was - no choice was changed.
         */
        private void fitModesToBoard() {
            ModeSwitch chosen = ModeSwitch.parse(main.config().getString(ModeSwitch.KEY));
            ModeSwitch shown = chosen == null ? null : ModeSwitch.forVersion(gpsYes ? chosen : withoutGps(chosen), fcVersion);
            showPositions(gpsYes, shown != null ? shown : ModeSwitch.forVersion(ModeSwitch.DEFAULT, fcVersion));
            enablePositions();
            if (java.util.Objects.equals(shown, modeSwitch)) return;
            modeSwitch = shown;
            showModeChoice();
            showManual();
        }

        /** GPS rescue is on the failsafe list only with a GPS; chosen without one it becomes Drop (the pilot's default). */
        private void offerGpsFailsafe(boolean gps) {
            ModeSwitch.Failsafe[] items = gps ? ModeSwitch.Failsafe.values()
                    : new ModeSwitch.Failsafe[]{ModeSwitch.Failsafe.KEEP, ModeSwitch.Failsafe.DROP};
            revertingChoice = true;
            if (failsafeCombo.getModel().getSize() != items.length) failsafeCombo.setModel(new DefaultComboBoxModel<>(items));
            failsafeCombo.setSelectedItem(gps || failsafeChoice != ModeSwitch.Failsafe.GPS_RESCUE ? failsafeChoice : ModeSwitch.Failsafe.DROP);
            revertingChoice = false;
            failsafeChoiceChanged();
        }

        private void compassChoiceChanged() {
            if (revertingChoice) return;
            boolean yes = compassChoice.getSelectedIndex() == 1;
            if (yes == compassYes) return;
            compassYes = yes;
            main.save(Map.of(GpsSetup.COMPASS_KEY, yes ? "yes" : "no"));
            choiceChanged();
            calibrateCompass.setVisible(gpsYes && yes);
            showGpsChoice();
            showManual();
            if (!found || failed) return;
            done = false;
            applies = 0;
            nextTry = 0;
        }

        private void uartChoiceChanged() {
            if (revertingChoice) return;
            Object item = uartChoice.getSelectedItem();
            int uart = item == null ? gpsUart : GpsSetup.parseUart(item.toString());
            if (uart == gpsUart) return;
            gpsUart = uart;
            searchSaid = null;
            main.save(Map.of(GpsSetup.UART_KEY, Integer.toString(uart)));
            choiceChanged();
            showGpsChoice();
            showManual();
            if (!found || failed) return;
            done = false;
            applies = 0;
            nextTry = 0;
        }

        private void showGpsChoice() {
            gps.set(gpsYes ? State.PENDING : State.OK, "");
            compassPart.set(gpsYes && compassYes ? State.PENDING : State.OK, "");
        }

        /** CALIBRATE COMPASS: the calibration window takes the USB port; the page reads again once it is closed. */
        private void calibrateCompassNow() {
            if (main.isLinkActive()) {
                compassPart.set(State.WARN, main.endLinkButton() + " first: runs over USB, on the bench.");
                return;
            }
            compassCalOpen = true;
            compassPart.set(State.PENDING, "Compass calibration open.");
            CompassCalibrationDialog.open(javax.swing.SwingUtilities.getWindowAncestor(usb), main, board(), () -> {
                compassCalOpen = false;
                nextTry = System.currentTimeMillis() + 1500; // the calibration lets go of the port first
                done = false;
                applies = 0;
            });
        }

        /** A small heading over a choice, the two left-aligned: for the flight mode positions side by side. */
        private static JComponent stacked(String heading, JComponent choice) {
            JPanel stack = new JPanel();
            stack.setLayout(new javax.swing.BoxLayout(stack, javax.swing.BoxLayout.Y_AXIS));
            stack.setOpaque(false);
            javax.swing.JLabel l = Theme.label(heading, Theme.headingFont(11f), Theme.MUTED);
            l.setAlignmentX(javax.swing.JComponent.LEFT_ALIGNMENT);
            choice.setAlignmentX(javax.swing.JComponent.LEFT_ALIGNMENT);
            stack.add(l);
            stack.add(javax.swing.Box.createVerticalStrut(2));
            stack.add(choice);
            return stack;
        }

        /** SWITCH [AUX2] LOW [Acro] MIDDLE [Angle] HIGH [GPS position hold], each name over its list: saved, written like the rest. */
        private JComponent modeChoices() {
            modeSwitch = ModeSwitch.parse(main.config().getString(ModeSwitch.KEY));
            // no gap before the first list: SWITCH lines up with the ARM / PREARM / GPS RESCUE lists below (1.0.52)
            JPanel row = new JPanel();
            row.setLayout(new FlowWrap(8, 4));
            row.setOpaque(false);
            auxChoice = auxCombo(MODES_OFF);
            auxChoice.setToolTipText("3-position flight mode switch (AUX2 = channel 6 by default). "
                    + "Switches map to AUX in the radio step.");
            auxChoice.setSelectedIndex(modeSwitch == null ? 0 : modeSwitch.aux());
            TacticalCombo.install(auxChoice);
            row.add(stacked("SWITCH", auxChoice));
            ModeSwitch shown = modeSwitch == null ? ModeSwitch.DEFAULT : modeSwitch;
            String[] names = {"LOW", "MIDDLE", "HIGH"};
            for (int i = 0; i < 3; i++) { // the position's name over its list: LOW, MIDDLE, HIGH side by side
                javax.swing.JComboBox<ModeSwitch.Mode> c = new javax.swing.JComboBox<>(ModeSwitch.Mode.values());
                c.setPrototypeDisplayValue(ModeSwitch.Mode.POS_HOLD);
                c.setSelectedItem(shown.positions()[i]);
                c.setToolTipText(POSITION_TIP);
                TacticalCombo.install(c);
                c.addActionListener(e -> modeChoiceChanged());
                positionChoices.add(c);
                row.add(stacked(names[i], c));
            }
            auxChoice.addActionListener(e -> modeChoiceChanged());
            enablePositions();
            if (!gpsYes) offerGpsModes(false);
            return row;
        }

        /** FAILSAFE [Leave as it is]: in the failsafe row. */
        private JComponent failsafeChoices() {
            String savedFailsafe = main.config().getString(ModeSwitch.Failsafe.KEY);
            // not chosen yet: GPS rescue with a GPS, else Drop (the pilot's defaults)
            failsafeChoice = savedFailsafe == null || savedFailsafe.isBlank()
                    ? (gpsYes ? ModeSwitch.Failsafe.GPS_RESCUE : ModeSwitch.Failsafe.DROP)
                    : ModeSwitch.Failsafe.parse(savedFailsafe);
            failsafeCombo = new javax.swing.JComboBox<>(ModeSwitch.Failsafe.values());
            failsafeCombo.setToolTipText("What Betaflight does on lasting signal loss (failsafe stage 2)");
            failsafeCombo.setSelectedItem(failsafeChoice);
            TacticalCombo.install(failsafeCombo);
            failsafeCombo.addActionListener(e -> failsafeChoiceChanged());
            if (!gpsYes) offerGpsFailsafe(false);
            return failsafeCombo;
        }

        /** [AUX1]: the arm switch. */
        private JComponent armChoices() {
            armAux = ModeSwitch.parseArmAux(main.config().getString(ModeSwitch.ARM_KEY));
            armChoice = auxCombo(MODES_OFF);
            armChoice.setToolTipText("ARM switch (up = armed). "
                    + "ARM on other switches is removed.");
            armChoice.setSelectedIndex(armAux);
            TacticalCombo.install(armChoice);
            armChoice.addActionListener(e -> armChoiceChanged());
            return armChoice;
        }

        /** [AUX3]: the prearm switch. */
        private JComponent prearmChoices() {
            prearmAux = ModeSwitch.parsePrearmAux(main.config().getString(ModeSwitch.PREARM_KEY));
            prearmChoice = auxCombo(MODES_OFF);
            prearmChoice.setToolTipText("Must be up before ARM arms, so a knocked ARM switch does nothing. "
                    + "PREARM elsewhere is removed.");
            prearmChoice.setSelectedIndex(prearmAux);
            TacticalCombo.install(prearmChoice);
            prearmChoice.addActionListener(e -> prearmChoiceChanged());
            return prearmChoice;
        }

        /** [AUX4]: up = GPS rescue, as the failsafe does - only when Betaflight's failsafe is GPS rescue. */
        private JComponent rescueChoices() {
            rescueAux = ModeSwitch.parseRescueAux(main.config().getString(ModeSwitch.RESCUE_KEY));
            rescueChoice = auxCombo("None");
            rescueChoice.setToolTipText("Manual GPS rescue switch (up = rescue); with GPS rescue failsafe");
            rescueChoice.setSelectedIndex(rescueAux);
            TacticalCombo.install(rescueChoice);
            rescueChoice.addActionListener(e -> rescueChoiceChanged());
            return rescueChoice;
        }

        /**
         * A switch choice changed: an older radio calibration may have any switch on that AUX (see RADIO_REDO_KEY), so
         * the first-time setup shows the radio step again. No warning here: the pilot asked for none.
         */
        private void switchChanged() {
            main.save(Map.of(RADIO_REDO_KEY, "true"));
        }

        private void armChoiceChanged() {
            int aux = armChoice.getSelectedIndex();
            if (aux == armAux) return;
            armAux = aux;
            main.save(Map.of(ModeSwitch.ARM_KEY, aux == 0 ? ModeSwitch.OFF : Integer.toString(aux)));
            choiceChanged();
            armRow.set(State.PENDING, "");
            switchChanged();
            showManual();
            if (!found || failed) return;
            done = false;
            applies = 0;
            nextTry = 0;
        }

        private void prearmChoiceChanged() {
            int aux = prearmChoice.getSelectedIndex();
            if (aux == prearmAux) return;
            prearmAux = aux;
            main.save(Map.of(ModeSwitch.PREARM_KEY, aux == 0 ? ModeSwitch.OFF : Integer.toString(aux)));
            choiceChanged();
            prearmRow.set(State.PENDING, "");
            switchChanged();
            showManual();
            if (!found || failed) return;
            done = false;
            applies = 0;
            nextTry = 0;
        }

        private void rescueChoiceChanged() {
            if (revertingChoice) return;
            int aux = rescueChoice.getSelectedIndex();
            if (aux == rescueAux) return;
            String tooOld = ModeSwitch.Mode.GPS_RESCUE.tooOld(fcVersion);
            if (aux > 0 && tooOld != null) { // this flight controller's Betaflight is too old: not allowed
                revertingChoice = true;
                rescueChoice.setSelectedIndex(rescueAux);
                revertingChoice = false;
                rescueRow.set(State.WARN, tooOld);
                return;
            }
            rescueAux = aux;
            main.save(Map.of(ModeSwitch.RESCUE_KEY, aux == 0 ? ModeSwitch.OFF : Integer.toString(aux)));
            choiceChanged();
            showRescueChoice();
            switchChanged();
            showManual();
            if (!found || failed) return;
            done = false;
            applies = 0;
            nextTry = 0;
        }

        private void failsafeChoiceChanged() {
            if (revertingChoice) return;
            ModeSwitch.Failsafe f = (ModeSwitch.Failsafe) failsafeCombo.getSelectedItem();
            if (f == null || f == failsafeChoice) return;
            String tooOld = ModeSwitch.Mode.GPS_RESCUE.tooOld(fcVersion);
            if (f == ModeSwitch.Failsafe.GPS_RESCUE && tooOld != null) { // too old a Betaflight: not allowed
                revertingChoice = true;
                failsafeCombo.setSelectedItem(failsafeChoice);
                revertingChoice = false;
                failsafeRow.set(State.WARN, tooOld);
                return;
            }
            failsafeChoice = f;
            main.save(Map.of(ModeSwitch.Failsafe.KEY, f.name()));
            choiceChanged();
            showFailsafeChoice();
            showManual();
            if (!found || failed) return;
            done = false;
            applies = 0;
            nextTry = 0;
        }

        private void showFailsafeChoice() {
            failsafeRow.set(State.PENDING, "");
        }

        private void showRescueChoice() {
            rescueRow.set(rescueAux == 0 ? State.INFO : State.PENDING, rescueAux == 0 ? "None." : "");
        }

        private void enablePositions() {
            for (var c : positionChoices) c.setEnabled(auxChoice.getSelectedIndex() > 0);
        }

        private void modeChoiceChanged() {
            if (revertingChoice) return;
            enablePositions();
            int aux = auxChoice.getSelectedIndex();
            ModeSwitch m = aux == 0 ? null : new ModeSwitch(aux, (ModeSwitch.Mode) positionChoices.get(0).getSelectedItem(),
                    (ModeSwitch.Mode) positionChoices.get(1).getSelectedItem(), (ModeSwitch.Mode) positionChoices.get(2).getSelectedItem());
            if (java.util.Objects.equals(m, modeSwitch)) return;
            // a mode this flight controller's Betaflight is too old for can't be picked
            for (int i = 0; m != null && i < 3; i++) {
                ModeSwitch.Mode chosen = m.positions()[i];
                ModeSwitch old = modeSwitch == null ? ModeSwitch.DEFAULT : modeSwitch;
                String tooOld = chosen.tooOld(fcVersion);
                if (tooOld != null && chosen != old.positions()[i]) {
                    revertingChoice = true;
                    positionChoices.get(i).setSelectedItem(old.positions()[i]);
                    revertingChoice = false;
                    modeRow.set(State.WARN, tooOld);
                    return;
                }
            }
            modeSwitch = m;
            main.save(Map.of(ModeSwitch.KEY, m == null ? ModeSwitch.OFF : m.format()));
            choiceChanged();
            showModeChoice();
            switchChanged();
            showManual();
            if (!found || failed) return; // written as soon as the flight controller is there
            done = false;
            applies = 0;
            nextTry = 0;
        }

        /** After plugging the battery in (some boards only power the GPS from it), or fixing its wiring. */
        private void checkModesAgain() {
            if (!found || busy) return;
            done = false;
            applies = 0;
            nextTry = 0;
            usb.set(State.PENDING, "Reading Betaflight" + (gpsYes ? " and GPS (up to " + GPS_WAIT_MS / 1000 + " s)..." : "..."));
        }

        /** CONFIRM: every setting on the page (the cell count too) goes to Betaflight now; the rows go green once it is all there. */
        private void confirmNow() {
            if (lastBoardId == null) return; // no board read (or its id unknown): nothing to confirm for
            confirm.press(lastBoardId); // this board only: one plugged in afterwards needs its own CONFIRM
            confirmButton.setVisible(false);
            showAlsoSets("");
            if (!cellsConfirmed) {
                cellsConfirmed = true;
                main.save(Map.of(CELLS_KEY, Integer.toString(cells), CELLS_CONFIRMED_KEY, "true"));
            }
            settings.footer("Writing...");
            showConfirmState();
            done = false;
            applies = 0;
            nextTry = 0;
            wizard.update();
        }

        private void showModeChoice() {
            modeRow.set(modeSwitch == null ? State.INFO : State.PENDING, modeSwitch == null ? "Left as it is." : "");
        }

        private int savedCells() {
            try {
                int n = Integer.parseInt(main.config().getString(CELLS_KEY));
                if (n >= BetaflightPlan.MIN_CELLS && n <= BetaflightPlan.MAX_CELLS) return n;
            } catch (NumberFormatException ignored) {
                // not chosen yet
            }
            return BetaflightPlan.DEFAULT_CELLS;
        }

        /** A new count: remembered, and written to the flight controller again (it may already have the old one). */
        private void cellsChanged(int n) {
            if (n == cells) return;
            cells = n;
            if (syncingSpinner) { // Betaflight's own forced count shown, not the pilot's choice - and BY HAND names it (F-088)
                showManual();
                return;
            }
            cellsConfirmed = true; // touched: the pilot's count
            measuredCells.setVisible(measured > 0 && measured != cells);
            main.save(Map.of(CELLS_KEY, Integer.toString(n), CELLS_CONFIRMED_KEY, "true"));
            choiceChanged();
            showManual();
            if (!found || failed) return; // written as soon as the flight controller is there
            done = false;
            applies = 0;
            nextTry = 0;
            battery.set(State.PENDING, "");
        }

        /** A choice changed: the page is no longer confirmed - CONFIRM comes back, the rows leave green. */
        private void choiceChanged() {
            showAlsoSets(""); // what CONFIRM also sets is said again by the next read, for the choices as they are now
            if (!confirm.confirmed() && !confirm.armed()) return;
            confirm.clear();
            main.save(Map.of(CONFIRMED_KEY, confirm.saved()));
            if (confirmButton != null) confirmButton.setVisible(true);
            showConfirmState();
        }

        /**
         * The settings' lights: red until CONFIRM, busy while its write runs, then the settings' own (green when all is set).
         * I-005: grey while the page only waits for the flight controller - red is for what failed or wants the pilot.
         */
        private void showConfirmState() {
            settings.override = confirmLight(confirm.confirmed(), confirm.armed(), found && !failed);
            settings.refresh();
        }

        /** The settings' light by CONFIRM and the board: null = the settings' own. */
        static State confirmLight(boolean confirmed, boolean armed, boolean boardRead) {
            return confirmed ? null : armed || !boardRead ? State.PENDING : State.BAD;
        }

        /** OK once the page is confirmed; until then a setting that is right still shows as to do. */
        private State okState() {
            return confirm.confirmed() ? State.OK : State.TODO;
        }

        /** The manual way, for a drone without USB to this PC (and for whatever couldn't be set by itself). */
        private void showByHand() {
            showManual(); // F-088: as the page is now - the count it writes is the one Betaflight forces, once read
            javax.swing.JLabel text = new javax.swing.JLabel("<html><div style='width:520px'>" + manualHtml + "</div></html>");
            text.setFont(Theme.font(java.awt.Font.PLAIN, 14f));
            Dialogs.message(javax.swing.SwingUtilities.getWindowAncestor(usb), text,
                    "Betaflight settings by hand", javax.swing.JOptionPane.INFORMATION_MESSAGE);
        }

        /** The "By hand" button stands out while something needs doing that way. */
        private void markByHand(boolean needed) {
            if (byHand != null) byHand.setText(needed ? "BY HAND (NEEDED)" : "BY HAND"); // F-043: in capitals, as the button was made (Theme.secondaryButton)
        }

        private void showManual() {
            manualHtml = manual(cells, gpsYes, gpsUart, compassYes, armAux, prearmAux, modeSwitch, failsafeChoice, rescueAux);
        }

        /**
         * BY HAND's words: the page's settings for Betaflight Configurator. F-088: {@code cells} is the count the page
         * writes - Betaflight's own forced count once read, which it showed in the battery row while BY HAND still named
         * the spinner's 6 from before the read (its words were made then and not again).
         */
        static String manual(int cells, boolean gpsYes, int gpsUart, boolean compassYes, int arm, int prearm, ModeSwitch m,
                             ModeSwitch.Failsafe failsafeChoice, int rescueAux) {
            int rescue = gpsYes ? rescueAux : 0;
            return ("In Betaflight Configurator: "
                    + "<b>Receiver</b> tab > Receiver Mode <b>MSP RX input</b> > Save. "
                    + "<b>CLI</b> tab > <b>set serial_update_rate_hz = 2000</b> (1000 on F411 boards), "
                    + "<b>set force_battery_cell_count = " + cells + "</b> > <b>save</b>."
                    + (!gpsYes ? "" : " <b>Ports</b> tab: Sensor input <b>GPS</b> on UART" + gpsUart + " > Save. <b>Configuration</b> tab: "
                    + "<b>GPS</b> on" + (compassYes ? ", <b>Magnetometer</b> on" : "") + " > Save."
                    + (compassYes ? " <b>Setup</b> tab: <b>Calibrate Magnetometer</b>." : ""))
                    + (arm == 0 ? "" : " <b>Modes</b> tab: <b>ARM</b> on AUX" + arm + " 1700-2100.")
                    + (prearm == 0 ? "" : " <b>Modes</b> tab: <b>PREARM</b> on AUX" + prearm + " 1700-2100.")
                    + (m == null ? "" : " <b>Modes</b> tab: on AUX" + m.aux() + ", " + modeRanges(m) + " > Save.")
                    + (failsafeChoice == ModeSwitch.Failsafe.KEEP ? "" : " <b>Failsafe</b> tab: Stage 2 procedure <b>"
                    + failsafeChoice.title + "</b>.")
                    + (rescue == 0 ? "" : " With the failsafe on GPS rescue: <b>GPS RESCUE</b> on AUX" + rescue + " 1700-2100.")
                    + " <b>Modes</b> tab: <b>BEEPER</b> on AUX" + ModeSwitch.BEEPER_AUX + " 1700-2100 alone (the BEEPER button). <b>CLI</b> tab: "
                    + "<b>beeper -ALL</b>, then <b>beeper " + String.join("</b>, <b>beeper ", Beepers.KEEP) + "</b>, <b>beacon RX_SET</b> > <b>save</b>.");
        }

        /** "ANGLE 1300-1700, POS HOLD 1700-2100" for the manual way, named as Betaflight Configurator's Modes tab does. */
        private static String modeRanges(ModeSwitch m) {
            String[] ranges = {"900-1300", "1300-1700", "1700-2100"};
            List<String> parts = new java.util.ArrayList<>();
            for (int i = 0; i < 3; i++) {
                if (m.positions()[i] != ModeSwitch.Mode.ACRO) parts.add("<b>" + m.positions()[i].configuratorName + "</b> " + ranges[i]);
            }
            return parts.isEmpty() ? "nothing (acro throughout)" : String.join(", ", parts);
        }

        private static final String PAUSED_TEXT = "USB port free. Press <b>Reconnect</b> to continue.";

        /** DISCONNECT / RECONNECT: the rounds stop, so the USB port is free; a round in progress finishes its read first. */
        private void togglePaused() {
            paused = !paused;
            disconnect.setText(paused ? "RECONNECT" : "DISCONNECT"); // F-043: capitals, as made
            if (paused) {
                abandoned = true; // a round still running reads, but writes nothing
                confirm.letGo(); // 2026-11-20: what is done to the board meanwhile (Configurator) is not written over at RECONNECT
                found = false;
                failed = false;
                done = false;
                markByHand(false);
                calibrateCompass.setEnabled(false);
                usb.set(busy ? State.PENDING : State.INFO, busy ? "Finishing read, then freeing the port..." : PAUSED_TEXT);
                for (Part p : new Part[]{receiver, stickDelay, battery}) p.set(State.PENDING, "");
                showConfirmState(); // I-005: the board let go - the settings wait, grey
            } else {
                abandoned = false;
                applies = 0;
                nextTry = 0;
                usb.set(State.PENDING, "Searching...");
            }
            wizard.update();
        }

        @Override
        void onShow() {
            abandoned = paused;
            if (!found) lookingSince = System.currentTimeMillis();
        }

        /** No FC found this round: {state, text} - still LOOKING for a while after the page opens, then the warning. */
        static String[] notFound(long now, long restartedAt, long lookingSince) {
            if (now - restartedAt < RESTART_MS) return new String[]{"PENDING", "Betaflight restarts..."};
            if (now - lookingSince < LOOKING_MS) return new String[]{"PENDING", "Looking for the FC. Plug in its USB."};
            return new String[]{"WARN", "Not found. Use a USB <b>data</b> cable. Windows doesn't see it? "
                    + "Install the STM32 VCP driver (ImpulseRC Driver Fixer)."};
        }

        /** From the round's thread: what it does now, on the USB row while nothing else has been said. */
        private void progress(String text) {
            javax.swing.SwingUtilities.invokeLater(() -> {
                if (!busy || paused) return;
                usb.set(State.PENDING, text);
                wizard.update();
            });
        }

        @Override
        void onHide() {
            abandoned = true; // a round still running may read, but must not write
        }

        @Override
        void closed() {
            de.droiddrone.pc.setup.RestingSticks.stop(); // the port is let go: Betaflight's own beeping is back
        }

        @Override
        void refresh() {
            if (searchWanted && !busy && !searching && !paused) {
                startSearch();
                return;
            }
            if (escWanted != 0 && !busy && !searching && !paused) {
                startEscs();
                return;
            }
            // the motor test or the compass calibration may have the port, however it was opened (Check now or SETTINGS)
            if (paused || MotorTestDialog.isOpen() || compassCalOpen || CompassCalibrationDialog.isOpen()
                    || OrientationCheckDialog.isOpen() || searching || escBusy
                    || busy || done || System.currentTimeMillis() < nextTry) return;
            busy = true;
            String writeFor = applies < MAX_APPLIES ? confirm.armedFor() : null; // the board CONFIRM was pressed for
            int cellTarget = cells;
            boolean cellsOk = cellsConfirmed;
            ModeSwitch modeTarget = modeSwitch;
            Boolean gpsTarget = gpsAnswered ? gpsYes : null;
            int rescueTarget = gpsYes ? rescueAux : 0;
            ModeSwitch.Failsafe failsafeTarget = gpsYes || failsafeChoice != ModeSwitch.Failsafe.GPS_RESCUE ? failsafeChoice : ModeSwitch.Failsafe.KEEP;
            int armTarget = armAux;
            int prearmTarget = prearmAux;
            Gps gpsWanted = Gps.none(gpsTarget, gpsUart, compassYes);
            background(() -> work(writeFor, cellTarget, cellsOk, modeTarget, rescueTarget, failsafeTarget, armTarget, prearmTarget, gpsWanted), this::show);
        }

        /**
         * One round: find the FC, read the settings, and change them in the same CLI session if needed.
         * @param writeFor the board CONFIRM was pressed for: only that board is written to; null = read only
         */
        private Read work(String writeFor, int cellTarget, boolean cellsOk, ModeSwitch modeTarget, int rescueTarget,
                          ModeSwitch.Failsafe failsafeTarget, int armTarget, int prearmTarget, Gps gpsWanted) {
            List<BetaflightUsb.Port> all = BetaflightUsb.findFlightControllers();
            if (all.isEmpty()) return null;
            List<String> names = all.stream().map(BetaflightUsb.Port::systemName).toList();
            String chosen = chosenPort;
            List<BetaflightUsb.Port> ports = chosen == null ? all : all.stream().filter(p -> p.systemName().equals(chosen)).toList();
            if (ports.isEmpty()) {
                return new Read(chosen, chosen + " not plugged in - pick another port or Automatic.", cellTarget, modeTarget,
                        rescueTarget, failsafeTarget, armTarget, prearmTarget, names, gpsWanted);
            }
            // each port that looks like one, not just the first: a GPS or ESC adapter may come first. Asked over MSP
            // first (no restart, nothing written); only Betaflight gets the CLI
            String why = null;
            for (BetaflightUsb.Port port : ports) {
                if (!found) progress("FC on " + port.systemName() + ". Connecting...");
                connecting = !found;
                try (BetaflightUsb fc = BetaflightUsb.open(port)) {
                    if (!found) progress("Connected. Reading Betaflight...");
                    String firmware = fc.firmware();
                    if (!firmware.startsWith("BTFL")) {
                        why = port.systemName() + " runs <b>" + firmwareName(firmware) + "</b>, not Betaflight. "
                                + "Flash Betaflight with Betaflight Configurator. Nothing changed.";
                        continue;
                    }
                    return work(fc, port, writeFor, cellTarget, cellsOk, modeTarget, rescueTarget, failsafeTarget, armTarget, prearmTarget, names, gpsWanted);
                } catch (IOException e) {
                    why = port.systemName() + ": " + e.getMessage();
                } finally {
                    connecting = false;
                }
            }
            return new Read(ports.get(0).systemName(), why, cellTarget, modeTarget, rescueTarget, failsafeTarget, armTarget, prearmTarget, names, gpsWanted);
        }

        private Read work(BetaflightUsb fc, BetaflightUsb.Port port, String writeFor, int cellTarget, boolean cellsOk, ModeSwitch modeTarget,
                          int rescueTarget, ModeSwitch.Failsafe failsafeTarget, int armTarget, int prearmTarget, List<String> ports, Gps gpsWanted) {
            try {
                // which board this is, over MSP before anything else: CONFIRM pressed for another one writes nothing here
                String boardId = boardId(fc);
                de.droiddrone.pc.setup.RestingSticks.feedRound(fc); // 1.0.73: no lost-link beeping while this round reads
                boolean mayApply = writeFor != null && writeFor.equals(boardId);
                if (writeFor != null && !mayApply) main.logLine("Betaflight: not the confirmed flight controller - nothing written.");
                java.util.Set<Integer> modesOffered = null; // over MSP, before the CLI: which modes this board has
                try {
                    modesOffered = fc.boxIds();
                } catch (IOException e) {
                    // unknown: every chosen mode is written
                }
                BetaflightUsb.BatteryState batteryNow = null;
                try {
                    batteryNow = fc.batteryState();
                } catch (IOException e) {
                    // an old Betaflight without it
                }
                int featureMask = fc.featureMask();
                boolean gpsOnFc = BetaflightPlan.hasGps(featureMask);
                boolean magFound = false;
                try {
                    magFound = GpsSetup.magInStatus(fc.msp(101 /* MSP_STATUS */, null));
                } catch (IOException e) {
                    // not known
                }
                // a GPS wanted: is one there? Only asked while Betaflight's GPS is on (else it is turned on first)
                Boolean gpsFound = null;
                if (gpsWanted.wanted() && gpsOnFc) {
                    try {
                        gpsFound = fc.waitForGps(GPS_WAIT_MS);
                    } catch (IOException e) {
                        // not known: GPS modes wait
                    }
                }
                // the receiver, over MSP and before the CLI (see BetaflightPlan): the CLI's save below stores it
                boolean mspRx = BetaflightPlan.isMspReceiver(featureMask);
                String receiverNow = BetaflightPlan.receiverNames(featureMask);
                boolean switchRx = !mspRx && mayApply && !abandoned;
                enterCli(fc, switchRx, featureMask);
                SetupPlanner.Result r = SetupPlanner.plan(fc::command, new SetupPlanner.Fc(modesOffered, featureMask, magFound, gpsFound),
                        new SetupPlanner.Wanted(cellTarget, cellsOk, modeTarget, rescueTarget, failsafeTarget, armTarget, prearmTarget, gpsWanted));
                if (r.compassRead() != null) rememberCompass(r.compassRead());
                // ARM's switch is saved for the sticks - after a write, from Betaflight's modes as written, not as they
                // were before ARM moved
                String aux = r.aux();
                List<BetaflightPlan.Change> plan = r.plan();
                boolean apply = mayApply && !plan.isEmpty() && r.version().startsWith("Betaflight"); // never INAV & co.
                java.nio.file.Path backup = null;
                String refused = null;
                boolean saved = false;
                if (apply && abandoned) { // the page was left meanwhile: nothing is written behind the pilot's back
                    fc.exitCli();
                    saveModes(aux);
                    main.logLine("Betaflight: page left while reading - nothing written.");
                } else if (apply) {
                    // all or nothing: no backup, no write; a command not taken as sent leaves the CLI without saving
                    String diff = fc.command("diff all", 20_000); // what it was, before anything changes
                    if (switchRx) diff = BetaflightPlan.restoreReceiver(diff, featureMask); // but for the receiver, already switched
                    if (!CliWrite.usableBackup(diff)) main.logLine("Betaflight's \"diff all\" didn't come back whole: " + brief(diff));
                    backup = CliWrite.usableBackup(diff) ? backup(diff, r.version()) : null;
                    if (backup == null) {
                        refused = "Backup failed (see log): nothing written.";
                    } else {
                        List<String> commands = new java.util.ArrayList<>();
                        for (BetaflightPlan.Change c : plan) commands.addAll(c.commands());
                        CliWrite.Result written = CliWrite.run(fc::command, commands, main::logLine);
                        if (written.complete()) {
                            fc.saveAndReboot();
                            saved = true;
                            // the ARM switch as written now, for the sticks (RcSession) - not as read before it moved
                            saveModes(written.auxAfter().isEmpty() ? aux : written.auxAfter());
                            main.logLine("Betaflight: " + plan.stream().map(BetaflightPlan.Change::description).collect(Collectors.joining("; "))
                                    + ". Its settings before: " + backup);
                        } else {
                            refused = written.stopped() + ". Nothing saved: flight controller unchanged.";
                        }
                    }
                    if (!saved) {
                        fc.exitCli(); // "exit": Betaflight drops every change since the CLI opened (the receiver's too) and restarts
                        saveModes(aux);
                        main.logLine("Betaflight: write stopped, nothing saved - " + refused);
                    }
                } else {
                    saveModes(aux);
                    fc.exitCli(); // Betaflight restarts (nothing changed, or the receiver only in RAM) - which also clears a stale "MSP" arming block
                }
                return new Read(port.systemName(), r.version(), mspRx, BetaflightPlan.serialRate(r.rate()),
                        BetaflightPlan.targetSerialRate(r.version()), BetaflightPlan.forcedCells(r.forced()), cellTarget, saved, null, r.arm(),
                        backup, ports, modeTarget, r.modes(), gpsFound, null, rescueTarget, r.failsafe(), failsafeTarget, r.rescueFailsafe(),
                        r.failsafeProblem(), null, armTarget, refused, plan, r.replaced(), r.board(), batteryNow,
                        ModeSwitch.armAuxes(aux), receiverNow, cellsOk, prearmTarget, ModeSwitch.prearmAuxes(aux), r.gps(), boardId);
            } catch (IOException e) {
                return new Read(port.systemName(), e.getMessage(), cellTarget, modeTarget, rescueTarget, failsafeTarget, armTarget, prearmTarget, ports, gpsWanted);
            }
        }

        /**
         * CONFIRM's receiver switch (over MSP: the CLI hears none), then the CLI - the switch only once the board said
         * it is not armed, with arming blocked (F-078: it was sent to an armed board, before any check).
         */
        static void enterCli(BetaflightUsb fc, boolean switchRx, int featureMask) throws IOException {
            fc.enterCli(switchRx ? () -> fc.setFeatureMask(BetaflightPlan.mspReceiverMask(featureMask)) : null);
        }

        /**
         * The USB row after a read that failed: why, and what to do - the same error again and again says replug,
         * but not for an armed board (F-078: replugging doesn't disarm it; the page reads again once it is disarmed).
         */
        static String readProblem(String error, int sameErrorCount) {
            return error + (sameErrorCount >= SAME_ERROR_LIMIT && !BetaflightUsb.ARMED.equals(error)
                    ? "<br><b>Replug the drone's USB.</b>"
                    : "<br>Retrying, or press <b>Retry</b>.");
        }

        /** A CLI reply's first line, short, for the log; "(ok)" when Betaflight printed nothing. */
        static String brief(String reply) {
            return CliWrite.brief(reply);
        }

        /**
         * Where ARM is, saved for the sticks (they wait for it to be off: RcSession; not covered leaves the last), and
         * whether BEEPER sits alone on its channel (RcSession drives it only then) - from Betaflight's "aux" output.
         */
        private void saveModes(String aux) {
            ArmSwitch arm = ArmSwitch.fromCli(aux);
            if (arm != null) main.save(Map.of(ArmSwitch.KEY, arm.format()));
            main.save(Map.of(de.droiddrone.pc.RcSession.BEEPER_KEY, Boolean.toString(de.droiddrone.pc.RcSession.beeperSetUp(aux))));
        }

        /**
         * The board's id over MSP (MSP_UID, else MSP_BOARD_INFO): what CONFIRM belongs to; null if neither answers -
         * then nothing is written. Read in one place (SetupConfirm), so the motor test knows the board by the same id.
         */
        private static String boardId(BetaflightUsb fc) {
            return SetupConfirm.boardId(fc);
        }

        /** MSP's four-letter firmware id as a name: INAV, ArduPilot, Cleanflight ... */
        static String firmwareName(String variant) {
            return switch (variant) {
                case "INAV" -> "INAV";
                case "ARDU" -> "ArduPilot";
                case "CLFL" -> "Cleanflight";
                case "BAFL" -> "Baseflight";
                case "EMUF" -> "EmuFlight";
                case "" -> "something that doesn't answer MSP";
                default -> variant;
            };
        }

        /** Betaflight's "diff all" into Documents\DRAUPNE Link\Betaflight backups; null (and logged) if it can't be saved. */
        private java.nio.file.Path backup(String diff, String version) {
            try {
                String stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss"));
                java.nio.file.Path file = de.droiddrone.pc.AppPaths.betaflightBackupsDir().resolve("betaflight-" + stamp + ".txt");
                java.nio.file.Files.writeString(file, "# " + version + "\n# saved by DRAUPNE Link before Drone setup changed it. "
                        + "To go back: paste this into Betaflight Configurator's CLI tab, then type save.\n\n" + diff + "\n");
                return file;
            } catch (IOException e) {
                main.logLine("Betaflight backup failed: " + e.getMessage());
                return null;
            }
        }

        /** "Set." when the switch arms up, as the plan writes it; else where Betaflight really arms. */
        private String describe(ArmSwitch a) {
            String position = ModeSwitch.armedPosition(a);
            return position.equals("up") ? setText() : "Arms " + position + ".";
        }

        /** "Set." once confirmed; before that the ring alone says it is still to confirm. */
        private String setText() {
            return confirm.confirmed() ? "Set." : "";
        }

        /** The port list: Automatic plus every port found, keeping the choice. */
        private void showPorts(List<String> ports) {
            if (ports == null) return;
            java.util.List<String> items = new java.util.ArrayList<>();
            items.add(AUTOMATIC);
            items.addAll(ports);
            if (chosenPort != null && !items.contains(chosenPort)) items.add(chosenPort);
            javax.swing.DefaultComboBoxModel<String> model = (javax.swing.DefaultComboBoxModel<String>) portChoice.getModel();
            boolean same = model.getSize() == items.size();
            for (int i = 0; same && i < items.size(); i++) same = items.get(i).equals(model.getElementAt(i));
            if (same) return;
            model.removeAllElements();
            items.forEach(model::addElement);
            model.setSelectedItem(chosenPort == null ? AUTOMATIC : chosenPort);
        }

        private void show(Read r) {
            busy = false;
            showAlsoSets(""); // said again below (showChanges), from this read's plan - never from an older one
            long now = System.currentTimeMillis();
            if (paused) { // DISCONNECT came while this round ran: it is over, the port is free
                usb.set(State.INFO, PAUSED_TEXT);
                wizard.update();
                return;
            }
            found = r != null;
            failed = r != null && r.error() != null;
            markByHand(r == null);
            readAgain.setText(r == null || r.error() != null ? "RETRY" : "READ AGAIN"); // F-043: capitals, as made
            calibrateCompass.setEnabled(found && !failed);
            findGps.setEnabled(found && !failed && !searching && !searchWanted);
            readEscs.setEnabled(found && !failed && !escBusy && escWanted == 0);
            beaconOff.setEnabled(readEscs.isEnabled());
            confirmButton.setEnabled(found && !failed && r.boardId() != null); // CONFIRM is for a board known by its id
            if (r == null || r.error() != null) showConfirmState(); // I-005: nothing read - the settings wait, grey
            if (r == null) {
                nextTry = now + 1500;
                String[] said = notFound(now, restartedAt, lookingSince);
                usb.set(State.valueOf(said[0]), said[1]);
                receiver.set(State.PENDING, "");
                stickDelay.set(State.PENDING, "");
                return;
            }
            showPorts(r.ports());
            portChoice.setVisible(r.ports() != null && r.ports().size() > 1 || chosenPort != null);
            if (r.error() != null) {
                nextTry = now + 2000;
                sameErrorCount = r.error().equals(lastError) ? sameErrorCount + 1 : 1;
                lastError = r.error();
                usb.set(State.BAD, readProblem(r.error(), sameErrorCount));
                return;
            }
            lastError = null;
            sameErrorCount = 0;
            lastFcPort = r.port();
            restartedAt = now; // the CLI was open and is closed now: Betaflight restarts
            if (!r.version().isEmpty() && !r.version().equals(fcVersion)) { // F-086: what this board's Betaflight can fly
                fcVersion = r.version();
                fitModesToBoard(); // a switch changed by it is read for again below (the target differs)
            }
            // the first board read here, or another drone: its ESCs are not read yet on this page - red if held (F-080)
            if ((!escRowRead || r.boardId() != null && !r.boardId().equals(lastBoardId)) && !escBusy && escWanted == 0) {
                escRowRead = true;
                beaconOff.setVisible(false);
                showEscIdle(r.boardId());
            }
            lastBoardId = r.boardId();
            // 1.0.72: while this window is open the board read is kept quiet - resting sticks over USB, so Betaflight
            // doesn't take its receiver (the phone, not plugged in here) as lost and beep (RestingSticks)
            de.droiddrone.pc.setup.RestingSticks.hold(lastFcPort, lastBoardId, main::logLine);
            // CONFIRM, and the green rows, belong to the board they were given for: another one plugged in needs its own
            if (r.boardId() != null && confirm.seen(r.boardId())) main.save(Map.of(CONFIRMED_KEY, confirm.saved()));
            // F-089: "feature GPS" refused as "unavailable": this board's Betaflight is built without a GPS - said so, short
            if (GpsSetup.notBuilt(r.refused())) gpsNotBuiltOn = r.boardId();
            if (r.applied() || r.refused() != null) lastRefused = GpsSetup.notBuilt(r.refused()) ? NO_GPS_BUILT : r.refused();
            if (r.refused() != null) { // the write stopped and nothing was saved: the page says why, CONFIRM again
                confirm.clear();
                main.save(Map.of(CONFIRMED_KEY, confirm.saved()));
            }
            if (r.applied() && r.modes() != null) lastReplaced = r.modes().replaced();
            if (r.switchesWritten()) switchChanged();
            String usbText = "<b>" + r.port() + "</b>" + (r.version().isEmpty() ? "" : " - " + BetaflightPlan.shortVersion(r.version()))
                    + (r.board().isEmpty() ? "" : " - " + r.board())
                    + (r.backup() == null ? "" : "<br>Backup: " + r.backup())
                    + (lastRefused == null ? "" : "<br><b>Nothing written:</b> " + lastRefused);
            usb.set(lastRefused == null ? State.OK : State.WARN, usbText);
            showMeasured(r.battery());
            if (!r.gps().uarts().isEmpty()) showUarts(r.gps().uarts());
            if (r.gps().target() == null) { // not asked yet: Betaflight's answer, and the lists follow it
                setGps(r.gps().onFc(), true, true);
                return;
            }
            if (r.applied()) {
                applies++;
                nextTry = now + 4000; // then read again, to check the settings stuck
                settings.footer("Saved. Restarting, then checking...");
                receiver.set(State.PENDING, "");
                if (r.modes() != null && !r.modes().blocked().isEmpty() && r.modeTarget() != null) {
                    modeRow.set(State.PENDING, "Restarting, then GPS check (up to " + GPS_WAIT_MS / 1000 + " s)...");
                }
                if (r.gps().wanted()) gps.set(State.PENDING, "Restarting, then GPS check...");
                stickDelay.set(State.PENDING, "");
                battery.set(State.PENDING, "");
                return;
            }
            Boolean gpsNow = gpsAnswered ? gpsYes : null;
            ModeSwitch.Failsafe failsafeNow = gpsYes || failsafeChoice != ModeSwitch.Failsafe.GPS_RESCUE ? failsafeChoice : ModeSwitch.Failsafe.KEEP;
            if (r.cellTarget() != cells || r.cellsConfirmed() != cellsConfirmed || !java.util.Objects.equals(r.modeTarget(), modeSwitch)
                    || r.rescueTarget() != (gpsYes ? rescueAux : 0) || r.failsafeTarget() != failsafeNow || r.armTarget() != armAux
                    || r.prearmTarget() != prearmAux || !java.util.Objects.equals(r.gps().target(), gpsNow)
                    || r.gps().uart() != gpsUart || r.gps().compass() != compassYes) {
                // changed meanwhile: write it
                applies = 0;
                nextTry = 0;
                return;
            }
            done = true;
            // nothing is written before CONFIRM: the rows say what it would set. Everything there after it: confirmed
            if (confirm.armed() && r.plan().isEmpty() && !confirm.confirmed()) {
                confirm.done(confirm.armedFor());
                main.save(Map.of(CONFIRMED_KEY, confirm.saved()));
            } else if (!confirm.armed() && confirm.confirmed() && !r.plan().isEmpty()) {
                confirm.clear(); // changed since (Configurator, a reflash): not as confirmed any more - CONFIRM again
                main.save(Map.of(CONFIRMED_KEY, confirm.saved()));
            }
            showConfirmState();
            boolean pendingWrite = pendingWrite(confirm.armed(), confirm.confirmed());
            showChanges(r, pendingWrite);
            ModeSwitch.Plan armPlan = r.modes();
            if (r.armTarget() > 0 && armPlan != null && armPlan.armProblem() != null) {
                armRow.set(State.WARN, armPlan.armProblem());
            } else if (r.armTarget() > 0 && (r.arm() == null || r.arm().channel() - 3 != r.armTarget())) {
                armRow.set(pendingWrite ? State.TODO : State.BAD, pendingWrite ? WITH_WRITE + SetupPlanner.takenOff(r.replaced())
                        : "Not set - use the Modes tab (<b>By hand</b>).");
            } else if (r.arm() == null) {
                armRow.set(State.WARN, r.armAuxes().size() > 1
                        ? "On several switches - pick one."
                        : "On no switch - can't arm. Choose one (usually AUX1).");
            } else {
                armRow.set(okState(), describe(r.arm()) + (r.armTarget() > 0 ? SetupPlanner.takenOff(lastReplaced) : ""));
            }
            boolean prearmOnIt = r.prearmAuxes().contains(r.prearmTarget());
            if (r.prearmTarget() > 0 && armPlan != null && armPlan.prearmProblem() != null) {
                prearmRow.set(State.WARN, armPlan.prearmProblem());
            } else if (r.prearmTarget() > 0 && !prearmOnIt) {
                prearmRow.set(pendingWrite ? State.TODO : State.BAD, pendingWrite ? WITH_WRITE
                        : "Not set - use the Modes tab (<b>By hand</b>).");
            } else if (r.prearmTarget() > 0) {
                prearmRow.set(r.prearmAuxes().size() > 1 ? State.WARN : okState(), r.prearmAuxes().size() > 1
                        ? "Set, but PREARM is on several switches - pick one." : setText());
            } else if (r.prearmAuxes().isEmpty()) {
                prearmRow.set(State.INFO, "None: ARM alone arms.");
            } else {
                List<String> on = new java.util.ArrayList<>();
                for (int a : r.prearmAuxes()) on.add("AUX" + a);
                prearmRow.set(okState(), "On " + String.join(", ", on) + ", left as it is.");
            }
            // BEEPER never goes where ARM or PREARM is: the pilot moves that switch first, BEEPER isn't written till then
            String beeperProblem = armPlan == null ? null : armPlan.beeperProblem();
            if (beeperProblem != null) (beeperProblem.startsWith("PREARM") ? prearmRow : armRow).set(State.WARN, beeperProblem);
            receiver.set(r.msp() ? okState() : pendingWrite ? State.TODO : State.BAD, r.msp() ? "MSP RX input."
                    : pendingWrite ? "MSP RX input - now " + r.receiverNow() + ". " + WITH_WRITE
                    : "Could not set it - see <b>By hand</b>.");
            if (r.rate() < 0) {
                stickDelay.set(State.WARN, "Needs Betaflight 4.2+ for least stick delay.");
            } else if (r.rate() >= r.target()) {
                stickDelay.set(okState(), "serial_update_rate_hz " + r.rate() + ".");
            } else if (pendingWrite) {
                stickDelay.set(State.TODO, "serial_update_rate_hz " + r.rate() + " -> " + r.target() + ". " + WITH_WRITE);
            } else {
                stickDelay.set(State.BAD, "Could not set it (" + r.rate() + ") - see <b>By hand</b>.");
            }
            boolean cellsWrong = showCells(r, pendingWrite);
            boolean gpsWrong = showGps(r, pendingWrite);
            boolean modesWrong = showModes(r, pendingWrite);
            modesWrong |= showRescue(r, pendingWrite);
            modesWrong |= showFailsafe(r, pendingWrite);
            boolean byHandNeeded = !pendingWrite && (!r.msp() || (r.rate() >= 0 && r.rate() < r.target()) || cellsWrong || gpsWrong || modesWrong);
            markByHand(byHandNeeded);
            notSet = notSetRows(); // F-087: done only when every row is set
            cleanDone = confirm.confirmed() && r.plan().isEmpty() && notSet.isEmpty() && !byHandNeeded && lastRefused == null && beeperProblem == null
                    && escHold.on(r.boardId()).isEmpty(); // F-080: not done while an ESC of it did not answer
            if (cleanDone) usb.set(State.OK, usbText + "<br><b>Done - unplug the drone.</b>");
        }

        /**
         * F-087: nothing is written for these choices yet - the rows say what CONFIRM would set. Not once a CONFIRM wrote
         * them all: SetupConfirm.done spends the CONFIRM (1.0.71), and "not armed" alone then read as "not written yet" -
         * a row not as chosen (GPS rescue: "No GPS found") no longer kept the page from "Betaflight set up".
         */
        static boolean pendingWrite(boolean armed, boolean confirmed) {
            return !armed && !confirmed;
        }

        /** The rows that say their setting is not as chosen (WARN, BAD), by name; the ESC row is no setting of CONFIRM's. */
        private List<String> notSetRows() {
            List<String> out = new java.util.ArrayList<>();
            for (Part p : settings.parts) {
                if (!p.hidden && p != escRow && (p.state == State.WARN || p.state == State.BAD)) out.add(p.label);
            }
            return out;
        }

        /** F-087: the step's status line while rows are not set, red: "Not set: GPS, GPS rescue." */
        static String notSetStatus(List<String> rows) {
            return rows.isEmpty() ? "Not set - see the rows." : "Not set: " + String.join(", ", rows) + ".";
        }

        /** The rows the last round found not set (F-087); empty when all are. */
        private List<String> notSet = List.of();

        /**
         * Above CONFIRM, in the page's small grey text (Q-003: the maintainer's answer): what its press also writes
         * that no row shows - "Also sets: battery warnings, beepers, arm without GPS fix". Only while CONFIRM is there
         * to be pressed, and only the parts the round just read would really write (SetupPlanner.alsoSets: from the
         * plan's own commands); "" for no line.
         */
        static String alsoSets(List<BetaflightPlan.Change> plan, boolean confirmShown) {
            return confirmShown ? SetupPlanner.alsoSets(plan) : "";
        }

        private final WrappingText alsoSetsText = WrappingText.fitting("", Theme.font(Font.PLAIN, 13f), Theme.MUTED);

        private void showAlsoSets(String line) {
            alsoSetsText.setHtml(line);
            alsoSetsText.setVisible(!line.isEmpty());
        }

        /** CONFIRM and its line under the settings: before the press; what is left after the last try. */
        private void showChanges(Read r, boolean pendingWrite) {
            confirmButton.setVisible(pendingWrite && !confirm.confirmed());
            showAlsoSets(alsoSets(r.plan(), confirmButton.isVisible()));
            if (confirm.confirmed()) {
                settings.footer("");
            } else if (pendingWrite && lastRefused != null) {
                settings.footer("<b>Nothing was written</b> - " + lastRefused + "<br>Fix it, then <b>Confirm</b> again.");
            } else if (pendingWrite) {
                settings.footer("<b>Confirm</b> writes it (backup first).");
            } else if (r.plan().isEmpty()) {
                settings.footer("");
            } else {
                String list = r.plan().stream().map(c -> "&bull; " + c.description()).collect(Collectors.joining("<br>"));
                settings.footer("Still not set:<br>" + list + "<br>See <b>By hand</b>.");
            }
        }

        /** The battery line. @return true if the count is not as the pilot's (confirmed) choice */
        private boolean showCells(Read r, boolean pendingWrite) {
            if (r.cells() < 0) {
                battery.set(State.WARN, "Not in this Betaflight - it counts cells itself.");
                return false;
            }
            if (!r.cellsConfirmed()) {
                if (r.cells() > 0 && main.config().getString(CELLS_KEY).isEmpty() && r.cells() != cells) {
                    syncingSpinner = true; // show the count Betaflight already forces, as the one to confirm
                    cellSpinner.setValue(r.cells());
                    syncingSpinner = false;
                }
                // 2026-11-20 (a reader of this code): CONFIRM forces the count shown - also the spinner's 6 that nobody
                // chose, while this line said only that Betaflight counts the cells itself. Now it says what it sets
                battery.set(State.INFO, r.cells() > 0 ? "Betaflight forces <b>" + r.cells() + "S</b> now."
                        : "Betaflight counts cells itself. <b>Confirm</b> sets <b>" + cells + "S</b>.");
                return false;
            }
            if (r.cells() == r.cellTarget()) {
                battery.set(okState(), setText());
                return false;
            }
            if (pendingWrite) {
                battery.set(State.TODO, "Betaflight " + (r.cells() == 0 ? "counts itself" : "forces " + r.cells() + "S") + " now. " + WITH_WRITE);
                return false;
            }
            battery.set(State.BAD, "Could not set it (" + r.cells() + ") - see <b>By hand</b>.");
            return true;
        }

        /** "Use measured: 4S" while a battery is in and Betaflight's own count differs from the spinner. */
        private void showMeasured(BetaflightUsb.BatteryState b) {
            measured = b != null && b.present() ? b.cells() : 0;
            measuredCells.setText("Use measured: " + measured + "S");
            measuredCells.setVisible(measured > 0 && measured != cells);
        }

        /**
         * F-089: the board whose Betaflight answered "feature GPS" with "unavailable" - built without a GPS (null: none
         * seen). Its GPS row says so while GPS is Yes, and the stopped write is said in short words, not as the CLI's.
         */
        private String gpsNotBuiltOn;
        static final String NO_GPS_BUILT = "this Betaflight has no GPS (built without it): answer <b>No</b> under GPS.";
        static final String GPS_NOT_IN_BUILD = "Not in this Betaflight (built without GPS). Answer <b>No</b>.";

        /** The GPS row after a round that changed nothing. @return true if the GPS or the compass is not as chosen */
        private boolean showGps(Read r, boolean pendingWrite) {
            Gps g = r.gps();
            if (!g.wanted()) {
                gps.set(okState(), "");
                compassPart.set(okState(), "");
                return false;
            }
            if (r.boardId() != null && r.boardId().equals(gpsNotBuiltOn)) { // F-089: no GPS can be set on this board
                gps.set(State.BAD, GPS_NOT_IN_BUILD);
                showCompass(g, pendingWrite);
                return true;
            }
            List<String> lines = new java.util.ArrayList<>();
            State worst = okState();
            boolean wrong = false;
            if (g.gpsPending()) {
                if (pendingWrite) {
                    lines.add(WITH_WRITE + (g.portNote().isEmpty() ? "" : " " + Character.toUpperCase(g.portNote().charAt(0)) + g.portNote().substring(1) + ".")
                            + (gpsAuto ? " Looked for after." : ""));
                    worst = State.TODO;
                } else {
                    lines.add("Could not set it - the Ports tab (see <b>By hand</b>).");
                    worst = State.BAD;
                    wrong = true;
                }
            } else if (Boolean.TRUE.equals(r.gpsFound())) {
                lines.add("GPS found.");
                gpsAuto = false; // there: Yes stays
            } else if (gpsAuto && (r.battery() == null || !r.battery().present())) {
                lines.add("No GPS yet. <b>Connect the battery</b>, then <b>Read again</b>.");
                worst = State.WARN;
            } else if (gpsAuto && Boolean.FALSE.equals(r.gpsFound())) { // a battery in, and still no GPS: none fitted
                noGpsFound();
                return false;
            } else if (searchSaid != null) {
                lines.add(searchSaid);
                worst = State.WARN;
            } else {
                lines.add("No GPS on " + g.portNow() + ": check wiring (RX-TX, TX-RX), or <b>Find GPS</b>. Battery in, then <b>Read again</b>.");
                worst = State.WARN;
            }
            gps.set(worst, String.join("<br>", lines));
            showCompass(g, pendingWrite);
            return wrong || (g.compass() && g.compassPending() && !pendingWrite);
        }

        /** The COMPASS row after a round that changed nothing. */
        private void showCompass(Gps g, boolean pendingWrite) {
            if (!g.compass()) {
                compassPart.set(okState(), "");
            } else if (g.compassPending()) {
                compassPart.set(pendingWrite ? State.TODO : State.BAD, pendingWrite ? WITH_WRITE : "Could not set it - see <b>By hand</b>.");
            } else if (!g.magFound()) {
                compassPart.set(State.WARN, "None found.");
            } else if (g.calibrated()) {
                compassPart.set(okState(), "Found, calibrated.");
            } else {
                compassPart.set(State.TODO, "Found. <b>Calibrate</b> before GPS rescue flights.");
            }
        }

        /**
         * GPS on by default, and none answered with a battery in: no GPS fitted. The choices become No and Drop, as if
         * picked (the pilot's rule, 1.0.52); CONFIRM again writes the failsafe.
         */
        private void noGpsFound() {
            gpsAuto = false;
            main.logLine("Drone setup: no GPS found (battery in) - GPS No, failsafe Drop.");
            choiceChanged();
            setGps(false, true, true);
            if (failsafeChoice != ModeSwitch.Failsafe.DROP) failsafeCombo.setSelectedItem(ModeSwitch.Failsafe.DROP);
            gps.set(State.INFO, "No GPS found: set to No. Failsafe: Drop. On another UART? <b>Find GPS</b>.");
        }

        /** READ ESCS / BEACON OFF: over USB, on the bench; when the round running now is over. */
        private void escsNow(boolean silence) {
            if (escBusy || escWanted != 0) return;
            if (main.isLinkActive()) {
                escRow.set(State.WARN, main.endLinkButton() + " first: runs over USB, on the bench.");
                return;
            }
            if (MotorTestDialog.isOpen() || compassCalOpen || CompassCalibrationDialog.isOpen() || OrientationCheckDialog.isOpen() || searching || searchWanted) {
                escRow.set(State.WARN, "Close the window using USB first.");
                return;
            }
            if (silence && Dialogs.confirm(javax.swing.SwingUtilities.getWindowAncestor(usb),
                    "Switch the ESCs' own beacon off?\nWrites each ESC's settings (the old ones are kept in a file).\n"
                            + "Battery in, props off. Don't unplug until it says done.", "ESC beacon",
                    javax.swing.JOptionPane.OK_CANCEL_OPTION, javax.swing.JOptionPane.WARNING_MESSAGE) != javax.swing.JOptionPane.OK_OPTION) return;
            escWanted = silence ? 2 : 1;
            readEscs.setEnabled(false);
            beaconOff.setEnabled(false);
            escRow.set(State.PENDING, silence ? "Switching the beacon off... don't unplug." : "Reading the ESCs...");
            if (!busy) startEscs();
        }

        private void startEscs() {
            boolean silence = escWanted == 2;
            escWanted = 0;
            escBusy = true;
            busy = true;
            SetupBoard target = board(); // the board on the page now: its ESCs, no other board's
            java.nio.file.Path keep = de.droiddrone.pc.AppPaths.dataDir().resolve("esc-backup");
            background(() -> EscCheck.run(() -> escBoard(target), silence, keep, main::logLine), this::escsDone);
        }

        /**
         * F-080: the step's status line while an ESC of the board did not answer its last read - instead of
         * "Betaflight set up": Drone setup is not ready. Null when none is held.
         */
        static String escStatus(List<Integer> held) {
            return held.isEmpty() ? null : EscCheck.plain(EscCheck.silentLine(held));
        }

        /** The ESC row before a read on this page: red with F-080's words while the board's ESCs are held. {state, html} */
        static String[] escIdle(List<Integer> held) {
            return held.isEmpty() ? new String[]{"INFO", ESC_HINT} : new String[]{"BAD", EscCheck.silentLine(held)};
        }

        private void showEscIdle(String boardId) {
            String[] idle = escIdle(escHold.on(boardId));
            escRow.set(State.valueOf(idle[0]), idle[1]);
        }

        /**
         * The flight controller whose ESCs are read or written: the board the last round read, and no other (F-071:
         * its port was opened whatever board was on it - any port, when none was known). Why not, as the row says it.
         */
        static BetaflightUsb escBoard(SetupBoard target) throws IOException {
            return SetupBoard.open(target);
        }

        private void escsDone(EscCheck.Result r) {
            escBusy = false;
            busy = false;
            nextTry = System.currentTimeMillis() + 3000; // the ESCs start again; then the page reads on
            done = false;
            readEscs.setEnabled(found && !failed);
            beaconOff.setEnabled(found && !failed);
            escRowRead = true;
            if (r == null) {
                beaconOff.setVisible(false);
                List<Integer> held = escHold.on(lastBoardId);
                escRow.set(State.BAD, "Reading the ESCs failed (see log)." + (held.isEmpty() ? "" : "<br>" + EscCheck.silentLine(held)));
                return;
            }
            // F-080: held for this board while an ESC did not answer, let go by a read in which all answer
            String board = r.board() != null ? r.board() : lastBoardId;
            if (escHold.after(board, r)) main.save(Map.of(EscCheck.Hold.KEY, escHold.saved()));
            String[] row = EscCheck.row(r, escHold.on(board));
            beaconOff.setVisible(r.canSilence());
            escRow.set(State.valueOf(row[0]), row[1]);
        }

        /** FIND GPS: over USB, on the bench; when the round running now is over. */
        private void findGpsNow() {
            if (searching || searchWanted) return;
            if (main.isLinkActive()) {
                gps.set(State.WARN, main.endLinkButton() + " first: runs over USB, on the bench.");
                return;
            }
            if (MotorTestDialog.isOpen() || compassCalOpen || CompassCalibrationDialog.isOpen() || OrientationCheckDialog.isOpen()) {
                gps.set(State.WARN, "Close the window using USB first.");
                return;
            }
            searchWanted = true;
            findGps.setEnabled(false);
            gps.set(State.PENDING, "Finding the GPS...");
            if (!busy) startSearch();
        }

        private void startSearch() {
            searchWanted = false;
            searching = true;
            busy = true;
            searchSaid = null;
            SetupBoard target = board(); // the board on the page now: after each restart that one again, no other
            GpsSearch search = new GpsSearch(() -> gpsBoard(target), (diff, version) -> backup(diff, version),
                    line -> javax.swing.SwingUtilities.invokeLater(() -> {
                        if (searching) gps.set(State.PENDING, line);
                    }), main::logLine, () -> abandoned);
            background(search::run, this::searchDone);
        }

        /**
         * The flight controller the search writes its tries to, opened again after each restart: the board the last
         * round read, and no other (F-071: its port was opened whatever Betaflight board was on it - any port, when
         * none was known).
         */
        static GpsSearch.Board gpsBoard(SetupBoard target) throws IOException {
            return GpsSearch.of(SetupBoard.open(target));
        }

        private void searchDone(GpsSearch.Result r) {
            searching = false;
            busy = false;
            long now = System.currentTimeMillis();
            restartedAt = now; // Betaflight restarts after the last write
            nextTry = now + 3000;
            done = false;
            applies = 0;
            gpsAuto = false; // looked for on purpose: what it found (or not) is the answer, not a guess
            findGps.setEnabled(found && !failed);
            if (r == null) {
                gps.set(State.BAD, "The search failed (see log).");
                return;
            }
            if (r.found()) {
                searchSaid = null;
                if (r.foundUart() != gpsUart) {
                    gpsUart = r.foundUart();
                    main.save(Map.of(GpsSetup.UART_KEY, Integer.toString(gpsUart)));
                    List<Integer> listed = new java.util.ArrayList<>();
                    DefaultComboBoxModel<String> model = (DefaultComboBoxModel<String>) uartChoice.getModel();
                    for (int i = 0; i < model.getSize(); i++) listed.add(GpsSetup.parseUart(model.getElementAt(i)));
                    revertingChoice = true;
                    uartChoice.setModel(new DefaultComboBoxModel<>(uartItems(listed)));
                    uartChoice.setSelectedItem("UART" + gpsUart);
                    revertingChoice = false;
                }
                if (!gpsYes) {
                    choiceChanged();
                    setGps(true, true, true);
                }
                showManual();
                gps.set(State.OK, "GPS found on UART" + r.foundUart() + ". Saved in Betaflight.");
                return;
            }
            StringBuilder said = new StringBuilder();
            if (r.problem() != null) {
                said.append(r.problem());
            } else {
                said.append("No GPS on ").append(String.join(", ", r.tried().stream().map(u -> "UART" + u).toList()))
                        .append(". Ports as before. Check wiring (RX-TX, TX-RX)")
                        .append(Boolean.FALSE.equals(r.battery()) ? ", <b>battery in</b>." : ".");
            }
            if (!r.skipped().isEmpty()) said.append("<br>Left alone: ").append(String.join(", ", r.skipped())).append(".");
            searchSaid = said.toString();
            gps.set(State.WARN, searchSaid);
        }

        /** The failsafe row after a round that changed nothing. @return true if it is not as chosen */
        private boolean showFailsafe(Read r, boolean pendingWrite) {
            ModeSwitch.Failsafe f = r.failsafeTarget();
            String now = r.failsafe() == null || r.failsafe().isEmpty() ? null : r.failsafe();
            if (f == ModeSwitch.Failsafe.KEEP) {
                failsafeRow.set(State.INFO, (now == null ? "" : "Now <b>" + now + "</b>.") + (r.failsafeNote() == null ? "" : "<br>" + r.failsafeNote()));
                return false;
            }
            if (r.failsafeProblem() != null) {
                failsafeRow.set(State.WARN, "Not changed (" + (now == null ? "?" : now) + "): " + r.failsafeProblem());
                return true;
            }
            if (now == null || !now.equals(f.value)) {
                failsafeRow.set(pendingWrite ? State.TODO : State.BAD, pendingWrite ? "Now " + (now == null ? "?" : now) + ". " + WITH_WRITE
                        : "Not set - use Betaflight Configurator's Failsafe tab.");
                return !pendingWrite;
            }
            String text = setText() + (Boolean.TRUE.equals(r.gpsFound()) && f == ModeSwitch.Failsafe.GPS_RESCUE ? " GPS found." : "");
            failsafeRow.set(r.failsafeNote() == null ? okState() : State.WARN, r.failsafeNote() == null ? text : text + "<br>" + r.failsafeNote());
            return false;
        }

        /** The rescue switch row after a round that changed nothing. @return true if it is not as chosen */
        private boolean showRescue(Read r, boolean pendingWrite) {
            // remembered for the radio calibration: it names AUX4 (or whichever) GPS rescue only when it is fitted
            main.save(Map.of(ModeSwitch.RESCUE_FITTED_KEY, Boolean.toString(r.rescueTarget() > 0 && r.rescueFitted())));
            int aux = r.rescueTarget();
            if (aux == 0) {
                showRescueChoice();
                return false;
            }
            if (!r.rescueFitted()) {
                String now = r.failsafe() == null ? "" : r.failsafe().replaceAll("(?s).*=\\s*", "").trim();
                rescueRow.set(State.INFO, "Not fitted: the failsafe is " + (now.isEmpty() ? "not GPS rescue" : now)
                        + (r.failsafeTarget() == ModeSwitch.Failsafe.GPS_RESCUE ? " (see the failsafe row)." : " - choose <b>GPS rescue</b> under FAILSAFE."));
                return false;
            }
            ModeSwitch.Plan p = r.modes();
            if (p == null) return false;
            if (p.rescueProblem() != null) {
                rescueRow.set(State.WARN, p.rescueProblem());
                return true;
            }
            if (!p.commands().isEmpty()) {
                rescueRow.set(pendingWrite ? State.TODO : State.BAD, pendingWrite ? WITH_WRITE
                        : "Not set - Modes tab: GPS RESCUE on AUX" + aux + " 1700-2100.");
                return !pendingWrite;
            }
            StringBuilder text = new StringBuilder(setText());
            List<String> replaced = lastReplaced.stream().filter(x -> x.endsWith("AUX" + aux)).toList();
            if (!replaced.isEmpty()) text.append(" Taken off that switch: ").append(String.join(", ", replaced)).append('.');
            rescueRow.set(okState(), text.toString());
            return false;
        }

        /** The flight mode row after a round that changed nothing. @return true if they are not as chosen */
        private boolean showModes(Read r, boolean pendingWrite) {
            ModeSwitch m = r.modeTarget();
            ModeSwitch.Plan p = r.modes();
            if (m == null || p == null) {
                showModeChoice();
                return false;
            }
            if (p.problem() != null) {
                modeRow.set(State.WARN, p.problem());
                return true;
            }
            if (!p.empty().isEmpty()) { // F-086: a position whose mode can't be written here, and none on the board: red, never "set"
                modeRow.set(State.BAD, positionsWithoutMode(p.empty()));
                return true;
            }
            if (!p.isSet()) {
                modeRow.set(pendingWrite ? State.TODO : State.BAD, pendingWrite ? WITH_WRITE + SetupPlanner.takenOff(r.replaced()) + keptLines(p.kept())
                        : "Not set - use the Modes tab (<b>By hand</b>).");
                return !pendingWrite;
            }
            // F-086: a position whose chosen mode can't be written here keeps what the board flies there, said in short;
            // what can't be had elsewhere (GPS rescue's own switch) is that row's, not this one's
            boolean partly = !p.kept().isEmpty();
            StringBuilder text = new StringBuilder(partly ? "Partly set." : setText());
            text.append(SetupPlanner.takenOff(lastReplaced)).append(keptLines(p.kept()));
            if (r.rescueNote() != null) text.append("<br>").append(r.rescueNote());
            if (!p.elsewhere().isEmpty()) {
                text.append("<br>Other modes, unchanged: ").append(String.join(", ", p.elsewhere())).append('.');
            }
            // a mode on two switches that nothing here takes off (the switch left as it is, or the write refused)
            boolean doubled = !p.doubled().isEmpty() && p.commands().isEmpty();
            if (doubled) {
                text.append("<br>On several switches: ").append(String.join("; ", p.doubled()))
                        .append(" - put each on one.");
            }
            boolean warn = partly || doubled;
            modeRow.set(warn ? State.WARN : okState(), text.toString());
            return false;
        }

        /** F-086: "<br>High keeps ANGLE: GPS position hold needs Betaflight 2025.12 or newer - this one is 4.4." a line each; "" for none. */
        static String keptLines(List<String> kept) {
            StringBuilder sb = new StringBuilder();
            for (String k : kept) sb.append("<br>").append(Character.toUpperCase(k.charAt(0))).append(k.substring(1));
            return sb.toString();
        }

        /** F-086: the flight mode row for positions left with no mode: "<b>High has no mode</b>: why ... Choose another mode there." */
        static String positionsWithoutMode(List<String> empty) {
            StringBuilder sb = new StringBuilder();
            for (String e : empty) {
                int colon = e.indexOf(':');
                sb.append(sb.length() > 0 ? "<br>" : "").append("<b>").append(Character.toUpperCase(e.charAt(0))).append(e, 1, colon).append("</b>")
                        .append(e.substring(colon));
            }
            return sb.append("<br>Choose another mode there.").toString();
        }

        @Override
        String status() {
            if (paused) return busy ? "Finishing read, then freeing the port..." : "USB port free - press Reconnect.";
            if (busy && found) return "Reading Betaflight...";
            if (done) {
                String escs = escStatus(escHold.on(lastBoardId));
                if (escs != null) { // F-080: not ready - before any "set up"
                    wizard.setStatusColor(Theme.BAD);
                    return escs;
                }
                if (cleanDone) return "Betaflight set up - unplug the drone.";
                if (!confirm.armed() && !confirm.confirmed()) return "Set everything, then Confirm.";
                wizard.setStatusColor(Theme.BAD); // F-087: the rows that are not set, by name
                return notSetStatus(notSet);
            }
            if (connecting) return "Connecting to the FC...";
            if (!found) return "Waiting for the flight controller.";
            if (failed) return "Waiting - close Betaflight Configurator, then Retry.";
            return "Setting up Betaflight...";
        }

        @Override
        boolean canContinue() {
            return !(busy && found); // a round reads (and may write) for up to half a minute: not left halfway
        }
    }

    /**
     * The second drone step (1.0.52, the pilot: Betaflight's step in two): the motors, and the orientation in the
     * page itself - a 3D drone following Betaflight's attitude while the page is shown, and CHECK IT for the guided
     * check that sets the board alignment and the compass itself.
     */
    static final class MotorsPage extends Page {
        /** What this step asks of the app: the main window in the app; a stand-in in tests, which have none. */
        interface Host {
            /** The drone link is open: what runs over USB waits for STANDBY MODE. */
            boolean isLinkActive();

            /** I-010: the LINK card's button that ends the link, as it reads now (STOP until the link is up). */
            default String endLinkButton() {
                return MainWindow.endLinkButton(false);
            }

            /** A saved setting, or null. */
            String setting(String key);

            void save(Map<String, String> settings);

            /**
             * Opens the motor test for this flight controller (null: none was read - then only a board that is
             * alone on USB); onClosed once its window is closed, with whether a motor was turned in it.
             */
            void motorTest(java.awt.Window owner, SetupBoard board, java.util.function.Consumer<Boolean> onClosed);

            /**
             * Opens the guided orientation check for this flight controller (null: as for the motor test); onClosed
             * once its window is closed and has let go of the USB port - with a line when closing put the compass's
             * old alignment back (a compass search left half way, Q-001), else with null.
             */
            void orientationCheck(java.awt.Window owner, SetupBoard board, Runnable onPassed, java.util.function.Consumer<String> onClosed);
        }

        private final Host main;
        /**
         * The flight controller Drone setup's first step read: what the motor test, the orientation check and this
         * step's own live view (and so CALIBRATE) work on, and no other board (F-060, F-071).
         */
        private final java.util.function.Supplier<SetupBoard> board;
        private final CheckRow level = new CheckRow("Accelerometer");
        private final CheckRow motors = new CheckRow("Motors and props");
        private final CheckRow orientation = new CheckRow("Orientation");
        /** Made with the page's rows (F-084: its model is read on a thread of its own as the guide opens). */
        private DroneModelView model;
        /** The model's box: as big as the page leaves (1.0.52, the pilot: "it does not utilise the window's size"). */
        private final JPanel modelBox = new JPanel(new java.awt.BorderLayout()) {
            @Override
            public java.awt.Dimension getPreferredSize() {
                javax.swing.JViewport vp = (javax.swing.JViewport) javax.swing.SwingUtilities.getAncestorOfClass(javax.swing.JViewport.class, this);
                int h = vp == null ? 260 : vp.getHeight() - OTHER_ROWS_PX;
                return new java.awt.Dimension(420, Math.max(240, Math.min(1400, h)));
            }
        };
        /** The page's other rows and gaps above and below the model (measured at 100 %, scaled with the font). */
        private static final int OTHER_ROWS_PX = Math.round(250 * Theme.font(Font.PLAIN, 13f).getSize2D() / 13f);
        /** The flight controller the live thread has open now, or null: the only one CALIBRATE can be for. */
        private volatile BetaflightUsb liveFc;
        /**
         * CALIBRATE pressed, for this connection: set on the Swing thread, done by the live thread (it owns the port:
         * MSP_ACC_CALIBRATION). Never kept for a board that comes later (F-063: pressed with no board it waited
         * without limit and was done on the next one plugged in - perhaps held in a hand, and saved as "flat").
         */
        private volatile BetaflightUsb levelFor;
        private static final String LEVEL_LOST = "Flight controller lost: not calibrated. <b>Calibrate</b> again.";
        private final javax.swing.JLabel reading = Theme.label(" ", Theme.font(Font.PLAIN, 13f), Theme.MUTED);
        private volatile boolean shown;
        private Thread live;

        /** @param board the flight controller Drone setup's first step last read (BetaflightPage.board); asked from the live thread too */
        MotorsPage(Host main, java.util.function.Supplier<SetupBoard> board) {
            this.main = main;
            this.board = board;
        }

        /** As the guide opens: the 3D model read in the background, ready for this step (F-084). */
        @Override
        void prepare() {
            DroneModelView.preload();
        }

        @Override
        String title() {
            return "Motors and orientation";
        }

        @Override
        String hint() {
            return "<b>Props off.</b> Drone flat, then CALIBRATE. Tilt it: the model must follow.";
        }

        @Override
        JComponent build() {
            JPanel col = WizardDialog.column();
            level.addPrimaryAction("Calibrate", this::calibrateLevel);
            level.setToolTipText("Betaflight's level: drone flat and still");
            WizardDialog.addRow(col, level);
            level.set(State.INFO, "Drone flat and still, then <b>Calibrate</b>.");
            motors.addAction("Already checked", this::motorsAlreadyChecked);
            motors.addPrimaryAction("Check now", this::checkMotorsNow);
            motors.setToolTipText("Motor places, directions and props");
            WizardDialog.addRow(col, motors);
            orientation.addPrimaryAction("Wrong? Check it", this::checkOrientationNow);
            orientation.setToolTipText("Guided check: sets board alignment and compass");
            JPanel view = new JPanel(new java.awt.BorderLayout(0, 4));
            view.setOpaque(false);
            modelBox.setOpaque(false);
            model = new DroneModelView();
            modelBox.add(model, java.awt.BorderLayout.CENTER);
            view.add(modelBox, java.awt.BorderLayout.CENTER);
            view.add(reading, java.awt.BorderLayout.SOUTH);
            orientation.addBelow(view);
            WizardDialog.addRow(col, orientation);
            boolean checkedBefore = "true".equalsIgnoreCase(main.setting(BetaflightPage.MOTORS_CHECKED_KEY));
            motors.set(checkedBefore ? State.OK : State.INFO, checkedBefore ? "Checked." : "Not sure? <b>Check now</b>.");
            orientation.set(State.INFO, "Moves differently? <b>Check it</b>.");
            // the window resized: the model takes the new room
            col.addHierarchyBoundsListener(new java.awt.event.HierarchyBoundsAdapter() {
                @Override
                public void ancestorResized(java.awt.event.HierarchyEvent e) {
                    modelBox.revalidate();
                }
            });
            return col;
        }

        @Override
        void onShow() {
            shown = true;
            if (live == null) {
                live = new Thread(this::follow, "orientation-live");
                live.setDaemon(true);
                live.start();
            }
        }

        @Override
        void onHide() {
            shown = false;
        }

        /** While the page is shown and nothing else has the port: Betaflight's attitude onto the model, 20 a second. */
        private void follow() {
            BetaflightUsb fc = null;
            int startHeading = -1;
            boolean opened = false; // the guide was on screen: once it isn't any more, this thread ends
            boolean calibrating = false; // between MSP_ACC_CALIBRATION and the reading after it
            try {
                while (true) {
                    boolean displayable = wizard != null && wizard.isDisplayable();
                    if (opened && !displayable) break;
                    opened |= displayable;
                    boolean busy = !shown || MotorTestDialog.isOpen() || OrientationCheckDialog.isOpen()
                            || CompassCalibrationDialog.isOpen() || main.isLinkActive();
                    try {
                        if (busy) {
                            if (fc != null) {
                                fc.close();
                                fc = null;
                                liveFc = null;
                                javax.swing.SwingUtilities.invokeLater(model::clear);
                            }
                            levelNotDone();
                            Thread.sleep(300);
                            continue;
                        }
                        if (fc == null) {
                            levelNotDone(); // asked of a board that is gone: never done on the one that opens next
                            // the board the first step read, no other (F-071): what the model follows is what CALIBRATE levels
                            fc = OrientationCheckDialog.openBetaflight(board.get(), SetupBoard.BACK_AND_READ_AGAIN, (s, text) -> javax.swing.SwingUtilities.invokeLater(() -> {
                                reading.setText(text.replace("<br>", " ").replaceAll("<[^>]+>", ""));
                                model.clear();
                            }));
                            if (fc == null) {
                                Thread.sleep(1500);
                                continue;
                            }
                            startHeading = -1;
                            liveFc = fc;
                        }
                        BetaflightUsb wish = levelFor;
                        if (wish != null && wish != fc) {
                            levelNotDone();
                        } else if (wish != null) {
                            levelFor = null;
                            calibrating = true;
                            calibrate(fc);
                            calibrating = false;
                        }
                        de.droiddrone.pc.setup.Orientation.Attitude a = de.droiddrone.pc.setup.Orientation.parse(
                                fc.msp(de.droiddrone.pc.setup.Orientation.MSP_ATTITUDE, null));
                        if (a != null) {
                            if (startHeading < 0) startHeading = a.headingDeg();
                            double yaw = a.headingDeg() - startHeading;
                            javax.swing.SwingUtilities.invokeLater(() -> {
                                model.setAttitude(a.rollDeg(), a.pitchDeg(), yaw);
                                reading.setText("Betaflight: " + de.droiddrone.pc.setup.Orientation.describe(a.rollDeg(), a.pitchDeg()));
                            });
                        }
                        Thread.sleep(50);
                    } catch (IOException | RuntimeException e) {
                        if (fc != null) fc.close();
                        fc = null;
                        liveFc = null;
                        levelNotDone();
                        if (calibrating) { // lost in the middle of it: the row must not go on saying "Calibrating"
                            calibrating = false;
                            javax.swing.SwingUtilities.invokeLater(() -> level.set(State.WARN, LEVEL_LOST));
                        }
                        Thread.sleep(1500);
                    }
                }
            } catch (InterruptedException ignored) {
                // closing
            } finally {
                if (fc != null) fc.close();
                liveFc = null;
                live = null;
            }
        }

        /** The live thread: a calibration asked of a flight controller that is no longer the one open is dropped, and said. */
        private void levelNotDone() {
            if (levelFor == null) return;
            levelFor = null;
            javax.swing.SwingUtilities.invokeLater(() -> level.set(State.WARN, LEVEL_LOST));
        }

        /**
         * CALIBRATE: done by the live thread, which has the port open - on the flight controller that is open at the
         * press, and no other. With none open nothing is kept to be done later: the row says so at once.
         */
        private void calibrateLevel() {
            if (main.isLinkActive()) {
                level.set(State.WARN, main.endLinkButton() + " first: runs over USB, on the bench.");
                return;
            }
            BetaflightUsb open = liveFc;
            if (open == null) {
                boolean otherCheck = MotorTestDialog.isOpen() || OrientationCheckDialog.isOpen() || CompassCalibrationDialog.isOpen();
                level.set(State.WARN, otherCheck ? "Close the other check first, then <b>Calibrate</b>."
                        : "No flight controller: not calibrated. USB to this PC, then <b>Calibrate</b>.");
                return;
            }
            levelFor = open;
            level.set(State.PENDING, "Calibrating. Keep it still...");
        }

        /**
         * MSP_ACC_CALIBRATION, Betaflight's ~2 s of samples, then flat must read flat (within 3 degrees). Not on an
         * armed board (F-079): Betaflight answers OK then and calibrates nothing, and the row said "Calibrated".
         */
        private void calibrate(BetaflightUsb fc) throws IOException, InterruptedException {
            if (fc.armed()) {
                javax.swing.SwingUtilities.invokeLater(() -> level.set(State.WARN, BetaflightUsb.ARMED));
                return;
            }
            fc.msp(MSP_ACC_CALIBRATION, null);
            Thread.sleep(2500);
            de.droiddrone.pc.setup.Orientation.Attitude a = de.droiddrone.pc.setup.Orientation.parse(
                    fc.msp(de.droiddrone.pc.setup.Orientation.MSP_ATTITUDE, null));
            boolean flat = a != null && Math.abs(a.rollDeg()) <= 3 && Math.abs(a.pitchDeg()) <= 3;
            javax.swing.SwingUtilities.invokeLater(() -> {
                if (flat) level.set(State.OK, "Calibrated: reads flat.");
                else level.set(State.WARN, a == null ? "No answer. <b>Calibrate</b> again."
                        : "Not flat after it (" + de.droiddrone.pc.setup.Orientation.describe(a.rollDeg(), a.pitchDeg())
                        + "). Flat surface, <b>Calibrate</b> again.");
            });
        }

        /** Betaflight's MSP_ACC_CALIBRATION: levels the accelerometer where the drone sits (saved by Betaflight itself). */
        static final int MSP_ACC_CALIBRATION = 205;

        private void motorsAlreadyChecked() {
            main.save(Map.of(BetaflightPage.MOTORS_CHECKED_KEY, "true"));
            motors.set(State.OK, "Checked.");
        }

        private void checkMotorsNow() {
            if (main.isLinkActive()) {
                motors.set(State.WARN, main.endLinkButton() + " first: runs over USB, on the bench.");
                return;
            }
            motors.set(State.PENDING, "Motor test open.");
            // F-060: for the board the first step read (its port and id) - not the first board that answers - and
            // "Checked." only when a motor was turned: closing the window untouched said it too
            main.motorTest(javax.swing.SwingUtilities.getWindowAncestor(motors), board.get(), turned -> {
                if (turned) {
                    motorsAlreadyChecked();
                } else if ("true".equalsIgnoreCase(main.setting(BetaflightPage.MOTORS_CHECKED_KEY))) {
                    motors.set(State.OK, "Checked."); // an earlier check stands
                } else {
                    motors.set(State.INFO, "No motor turned. <b>Check now</b>.");
                }
            });
        }

        /** CHECK IT: the guided check takes the USB port (the live view lets go of it meanwhile). */
        private void checkOrientationNow() {
            if (main.isLinkActive()) {
                orientation.set(State.WARN, main.endLinkButton() + " first: runs over USB, on the bench.");
                return;
            }
            orientation.set(State.PENDING, "Check open.");
            boolean[] passed = {false};
            main.orientationCheck(javax.swing.SwingUtilities.getWindowAncestor(orientation), board.get(), () -> {
                passed[0] = true;
                orientation.set(State.OK, "Checked: correct.");
            }, putBack -> {
                // closed half way through its compass search: the old alignment is back (or could not be), said here
                if (putBack != null) orientation.set(State.WARN, putBack + " <b>Check it</b> before flying.");
                else if (!passed[0]) orientation.set(State.WARN, "Not finished. <b>Check it</b> before flying.");
            });
        }
    }
}
