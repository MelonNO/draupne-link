package de.droiddrone.pc.gui;

import de.droiddrone.pc.fleet.Fleet;
import de.droiddrone.pc.fleet.TourScenario;
import de.droiddrone.pc.fleet.VirtualFleet;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JLayeredPane;
import javax.swing.JPanel;
import javax.swing.JRootPane;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Point;
import java.util.List;

/**
 * DEMO mode (2026-11-10, the pilot: "a DEMO mode where the main purpose is to use it to demo what capabilities this SW
 * has ... reuse as much of the TOUR as possible"): every virtual drone with its scene up at once, nothing dimmed and
 * nothing in the way - the pilot shows PILOT, OBSERVER and SPECTATOR mode as they like, a real phone's feed too.
 * <ul>
 * <li>At the start, in one virtual fleet: the tour's six with their scenes ({@link TourFinale#startShowcase}), and a
 * virtual pilot PC flying ({@link TourSpectator}) that observes three of the six when asked. The six take varied modes
 * a few seconds in (STANDBY, DEEP SLEEP, idle; batteries vary for every virtual drone), and are OBSERVATION's chosen
 * drones - one observed here is woken at once. Watching it as
 * SPECTATOR brings a card ({@link Card}) that switches it to observing and back - the card takes no other click.</li>
 * <li>FLEET MANAGEMENT gets a strip ({@link #strip}): SET UP SCENARIO puts out the tour's four - three overwatching,
 * one asleep - with their camera views, flights and units on the map; once the overwatch has settled, START SCENARIO
 * sets off what comes (the pilot: not named - a surprise for the viewers); the alert, CONNECT and the flight as any.
 * A crash leaves everything as it is. SCENARIO AGAIN: the four anew, the rest stays.</li>
 * <li>The wedge (2026-11-26, Q-99 flyable demo; the pilot: "The demo must make it possible to fly with all the drones",
 * "Movement detection also needs to be possible to demonstrate, and all the other features"): up to ten virtual
 * ArduPilot drones in the same fleet ({@link WedgeDemo}), flown with this window's own CONNECT, radio and fleet logic.
 * 2026-11-27 Q-99 demo, shared world (the pilot: "make all the drones be in a shared world so they all can call
 * reserves", "Remove the already spawned wedge ... let other drones be called to demonstrate the wedge", "keep all
 * drones around the airport"): all on the ground in a row by the launch point the six and the scenario stand round, on
 * one ground with them (every DEMO drone says its height above the sea on WedgeDrones.GROUND), each marked SAFE TO
 * AUTOLAUNCH. The pilot flies one and builds the wedge round it with CALL RESERVE. They take the drone names left once
 * DEMO's own drones have theirs - the six, the virtual pilot PC's, the scenario's four (Fleet.expectOwn). Its card on
 * the map: RESTART, END.</li>
 * <li>SETUP > End demo ({@link #close}): every demo drone, flight, unit, mark and setting it left goes, as the tour's
 * clean-up does ({@link TourHost#cleanUp}).</li>
 * </ul>
 * Not with the pilot's own virtual fleet running (both would write the one announcement file), nor with the tour.
 */
final class DemoMode implements AutoCloseable {
    static final String PREFIX = "Demo: ";
    /** After SET UP: the four take their modes this much later (the PHONE list and the map know them by then). */
    static final long PLACE_AFTER_MS = 3000;

    /** Where the scenario is: nothing out, the four out, overwatch settling, ready, running. */
    enum Stage { NONE, SETTING_UP, SETTLING, READY, RUNNING }

    private final MainWindow main;
    private Fleet fleet;
    private final TourFinale parts;
    private final TourSpectator otherPilot;
    private final Timer tick = new Timer(500, e -> tick());
    private Stage stage = Stage.NONE;
    private long setUpAt, placedAt;
    private final JPanel strip = new JPanel(new BorderLayout(8, 0));
    private final JButton scenarioButton = Theme.primaryButton("Set up scenario");
    private final Card card = new Card();

    DemoMode(MainWindow main) {
        this.main = main;
        parts = new TourFinale(main, () -> fleet, PREFIX);
        // it observes three of the six (the pilot: no drones without anything to see; three more were also over the
        // fleet's 12 with the scenario's four: "at most 12 virtual drones" at SET UP SCENARIO)
        otherPilot = new TourSpectator(main, () -> fleet, PREFIX, parts::forOtherPilot);
        strip.setOpaque(false);
        strip.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, Theme.LINE),
                BorderFactory.createEmptyBorder(0, 0, 8, 0)));
        JLabel tag = Theme.label("DEMO", Theme.headingFont(12f), Theme.WARN);
        strip.add(tag, BorderLayout.WEST);
        scenarioButton.setFont(Theme.headingFont(11f));
        scenarioButton.setFocusable(false);
        scenarioButton.addActionListener(e -> pressed());
        strip.add(scenarioButton, BorderLayout.CENTER);
        // 2026-11-26 Q-99 demo: the presenter controls - the wedge's ArduPilot drones in them too (Q-99 flyable demo)
        strip.add(DemoControls.button(() -> fleet, WedgeDemo.controls(() -> wedge)), BorderLayout.EAST);
        refreshStrip();
    }

    /** Everything up (Swing thread); false (said why) when it can't. */
    boolean start() {
        if (!VirtualFleet.announcedNow().isEmpty()) {
            // the SITL lab runs (its drones in the one announcement file): its BTR scenario instead of the tour's (2026-11-25)
            if (de.droiddrone.pc.fleet.LabBtrLink.labAlive(System.currentTimeMillis())) {
                LabBtrScenario.open(main);
                return false;
            }
            Dialogs.message(main, "Close the virtual fleet first.", "Demo", javax.swing.JOptionPane.INFORMATION_MESSAGE);
            return false;
        }
        fleet = new Fleet(main.config(), VirtualFleet.file(), line -> SwingUtilities.invokeLater(() -> main.logLine(PREFIX + line)));
        // 2026-11-27 Q-99 demo, shared world: one ground for every DEMO drone, the wedge's - its six, the scenario's four
        // and the virtual pilot PC's drone say their heights above the sea on it, as the ArduPilot drones beside them
        fleet.setGroundAmsl(de.droiddrone.pc.fleet.WedgeDrones.GROUND);
        // 2026-11-27 Q-99 demo, shared world (the pilot's window, 08:12:18: the wedge took the names before the virtual
        // pilot PC's drone, which came up nameless): DEMO's own drones first - the wedge takes the names left
        fleet.expectOwn(this::ownDrones);
        fleet.startHeartbeat();
        if (!parts.startShowcase()) {
            String why = parts.refused();
            fleet.close();
            fleet = null;
            Dialogs.message(main, "Demo not started. " + (why == null ? "" : why), "Demo", javax.swing.JOptionPane.INFORMATION_MESSAGE);
            return false;
        }
        otherPilot.start();
        main.tourScanNames();
        // OBSERVATION finds the six (the pilot: "no drones show at all" - the set chosen before, gone or other drones)
        observeSetBefore = main.tourObserveSet();
        main.demoObserve(parts.showcaseNames());
        startedAt = System.currentTimeMillis();
        sixPlaced = false;
        tick.start();
        // 2026-11-26 (Q-99 flyable demo): the wedge's drones in the same fleet; DEMO goes on without them. 2026-11-27 Q-99
        // demo, shared world: on the ground by the launch point, with the six and the scenario (WedgeDemo.Host.place)
        WedgeDemo w = new WedgeDemo(main.wedgeHost(() -> fleet));
        wedge = w.start() ? w : null;
        startRovers(); // rover work (K): two virtual rovers beside the drones (made in their own lane: roversMade)
        main.logLine("DEMO: six drones with scenes and a virtual pilot PC are up. FLEET in the map window: the scenario."
                // 2026-11-27 Q-99 demo, shared world: the real count (as many as names were free), on the ground now
                + (wedge != null && wedge.running() ? " The wedge: " + wedge.drones().names().size() + " ArduPilot drones on the ground." : ""));
        return true;
    }

    /**
     * 2026-11-27 Q-99 demo, shared world: how many drones of its own DEMO's fleet will have - its six, the virtual pilot
     * PC's drone (unless that part failed), the scenario's four. The wedge's names are claimed past theirs.
     */
    private int ownDrones() {
        return parts.showcaseNames().size() + (otherPilot.failed() ? 0 : 1) + TourScenario.PLACES.size();
    }

    // ------------------------------------------------------------------ rover work (K): DEMO's virtual rovers

    /** DEMO's virtual rovers (the real Pi program on loopback, a made-up Pixhawk and camera), or null: not up. */
    private volatile de.droiddrone.pc.rover.demo.DemoRovers rovers;

    /** DEMO's rovers while they are being made (their lane), or null. */
    private volatile de.droiddrone.pc.rover.demo.DemoRovers.Starting roversStarting;

    /**
     * Two virtual rovers south of the wedge's row, on DEMO's one ground, each with its camera - the same safety as the
     * wedge (DemoGate): not up while a link to a real vehicle or PC is open; while they are up (or coming) the window
     * opens none. Made off the window's thread (the real-window suite of 3 Dec: their Pi programs' camera natives froze it
     * 1.2 - 1.3 s); they come back in roversMade.
     */
    private void startRovers() {
        if (main.wedgeHost(() -> fleet).realLinked()) {
            main.logLine(PREFIX + "rovers held back: " + DemoGate.REAL_LINKED);
            return;
        }
        double[] at = de.droiddrone.pc.fleet.WedgeDrones.rowPlace(de.droiddrone.pc.fleet.FleetLayout.launch());
        de.droiddrone.pc.rover.demo.DemoRovers.Starting s = de.droiddrone.pc.rover.demo.DemoRovers.startLater(fleet, at[0], at[1],
                de.droiddrone.pc.rover.demo.DemoRovers.COUNT, true, de.droiddrone.pc.fleet.WedgeDrones.GROUND,
                line -> SwingUtilities.invokeLater(() -> main.logLine(PREFIX + line)), this::roversMade);
        roversStarting = s;
        // their traces go with DEMO's at its end - noted now, before they are up: also when End demo drops them coming
        if (!s.names().isEmpty()) main.tourHost().begin(s.names());
    }

    /** The window's thread: DEMO's rovers made - kept while this DEMO still waits for them and no real link is open. */
    private void roversMade(de.droiddrone.pc.rover.demo.DemoRovers.Starting s) {
        if (s != roversStarting) return; // End demo came first: dropped, closed in their lane
        roversStarting = null;
        if (main.wedgeHost(() -> fleet).realLinked()) {
            s.drop();
            main.logLine(PREFIX + "rovers held back: " + DemoGate.REAL_LINKED);
            return;
        }
        de.droiddrone.pc.rover.demo.DemoRovers r = s.take();
        if (r == null) {
            main.logLine(PREFIX + "rovers not started: " + s.failure());
            return;
        }
        rovers = r; // their traces: noted at the start (startRovers)
        main.tourScanNames();
    }

    /** DEMO's rovers are up or being made (the window opens no link to a real vehicle meanwhile: DemoGate). */
    boolean roversUp() {
        de.droiddrone.pc.rover.demo.DemoRovers r = rovers;
        return r != null && r.running() || roversStarting != null;
    }

    de.droiddrone.pc.rover.demo.DemoRovers rovers() {
        return rovers;
    }

    /** 2026-11-26 (Q-99 flyable demo): the wedge's part, or null (not up); the radio's thread reads it (its keys). */
    private volatile WedgeDemo wedge;

    /** The wedge's drones are up (the window's fleet logic takes their level ground meanwhile). */
    boolean wedgeUp() {
        WedgeDemo w = wedge;
        return w != null && w.running();
    }

    WedgeDemo wedge() {
        return wedge;
    }

    /** FLEET MANAGEMENT's strip. */
    JComponent strip() {
        return strip;
    }

    Stage stage() {
        return stage;
    }

    /** The virtual pilot PC's name (null until chosen). */
    String otherPilot() {
        return otherPilot.pilotName();
    }

    /** The scenario's button: SET UP, START, AGAIN. */
    void pressed() {
        switch (stage) {
            case NONE -> setUp();
            case READY -> {
                parts.driveIn();
                stage = Stage.RUNNING;
                main.logLine(PREFIX + "scenario started.");
            }
            case RUNNING -> { // the four anew; the six, the pilot PC and a crash elsewhere stay
                parts.closeScenario();
                stage = Stage.NONE;
                setUp();
            }
            default -> {
            }
        }
        refreshStrip();
    }

    private void setUp() {
        if (!parts.start()) {
            Dialogs.message(main, "Scenario not set up. " + (parts.refused() == null ? "" : parts.refused()), "Demo",
                    javax.swing.JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        stage = Stage.SETTING_UP;
        setUpAt = System.currentTimeMillis();
        main.tourScanNames();
        MapWindow w = main.mapWindow();
        if (w != null) {
            double[] c = parts.centre();
            w.map().panTo(c[0], c[1]);
        }
        main.logLine(PREFIX + "scenario set up: three drones overwatching, one asleep.");
    }

    /** OBSERVATION's chosen drones before the demo, put back at its end. */
    private String observeSetBefore;
    private long startedAt;
    private boolean sixPlaced;
    private final java.util.Random variety = new java.util.Random();

    /**
     * This PC observes these: the six among them woken now, as a real phone is at its check-in - the demo doesn't
     * wait minutes for one (standby ones too, which a real phone refuses until woken).
     */
    List<String> observing(java.util.Collection<String> phones) {
        return parts.wakeShowcase(phones);
    }

    private void tick() {
        long now = System.currentTimeMillis();
        if (!sixPlaced && now - startedAt >= PLACE_AFTER_MS) { // the PHONE list and the map know them by now
            sixPlaced = true;
            List<String> said = parts.placeShowcaseModes(variety);
            if (!said.isEmpty()) main.logLine(PREFIX + String.join(", ", said) + ".");
        }
        if (stage == Stage.SETTING_UP && now - setUpAt >= PLACE_AFTER_MS) {
            parts.placeModes();
            placedAt = now;
            stage = Stage.SETTLING;
        } else if (stage == Stage.SETTLING && now - placedAt >= TourScenario.DRIVE_IN_AFTER_MS) {
            stage = Stage.READY; // the detection's strict first seconds over: what comes is found
        }
        refreshStrip();
        card.refresh();
    }

    /** The button as the stage says. */
    private void refreshStrip() {
        String text;
        String tip;
        boolean on = true;
        switch (stage) {
            case SETTING_UP -> {
                text = "Setting up...";
                tip = "The four drones go to their modes";
                on = false;
            }
            case SETTLING -> {
                long left = Math.max(0, TourScenario.DRIVE_IN_AFTER_MS - (System.currentTimeMillis() - placedAt));
                text = "Ready in " + (left + 999) / 1000 + " s";
                tip = "Overwatch settles first";
                on = false;
            }
            case READY -> {
                text = "Start scenario";
                tip = "It begins in the first overwatch drone's view";
            }
            case RUNNING -> {
                text = "Scenario again";
                tip = "The four drones anew; everything else stays";
            }
            default -> {
                text = "Set up scenario";
                tip = "Four drones out: three overwatching, one asleep, with their views and flights";
            }
        }
        String t = text.toUpperCase(java.util.Locale.ROOT);
        if (!t.equals(scenarioButton.getText())) scenarioButton.setText(t);
        scenarioButton.setToolTipText(tip);
        scenarioButton.setEnabled(on);
    }

    /** Everything it brought gone (SETUP > End demo; the window closing). */
    @Override
    public void close() {
        tick.stop();
        card.hideCard();
        WedgeDemo w = wedge; // Q-99: its group, link, marks and drones first - its names and settings go with the rest below
        wedge = null;
        if (w != null) w.close();
        de.droiddrone.pc.rover.demo.DemoRovers.Starting coming = roversStarting; // still being made: closed once made
        roversStarting = null;
        if (coming != null) coming.drop();
        de.droiddrone.pc.rover.demo.DemoRovers r = rovers; // rover work (K): before the clean-up below takes their traces
        rovers = null;
        if (r != null) r.close();
        otherPilot.close();
        parts.close(); // the six, the four, their traces and settings (TourHost.cleanUp), flights and units
        if (observeSetBefore != null) main.tourRestoreObserveSet(observeSetBefore);
        observeSetBefore = null;
        Fleet f = fleet;
        fleet = null;
        stage = Stage.NONE;
        if (f != null) {
            Thread t = new Thread(f::close, "demoFleetClose"); // after the pilot PC's own close thread has begun
            t.setDaemon(true);
            t.start();
        }
        main.logLine("DEMO ended: its drones and what they left are gone.");
    }

    // ------------------------------------------------------------------ the spectator's card

    /**
     * While this PC watches the virtual pilot PC: a small card over the video's corner - who flies or observes, and the
     * switch between them. It takes only its own clicks (the pilot: "a pop up ... that does not limit any button
     * presses").
     */
    private final class Card extends JPanel {
        private final JLabel line = Theme.label(" ", Theme.headingFont(12f), Theme.TEXT);
        private final JButton toggle = Theme.secondaryButton("Switch to observation");

        Card() {
            super(new BorderLayout(10, 6));
            setBackground(Theme.PANEL_2);
            setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Theme.WARN, 1),
                    BorderFactory.createEmptyBorder(8, 10, 8, 10)));
            add(Theme.label("DEMO - ANOTHER PILOT", Theme.headingFont(10f), Theme.WARN), BorderLayout.NORTH);
            add(line, BorderLayout.CENTER);
            toggle.setFont(Theme.headingFont(11f));
            toggle.setFocusable(false);
            toggle.addActionListener(e -> {
                if (otherPilot.observing()) otherPilot.flyAgain();
                else otherPilot.observe();
                refresh();
            });
            add(toggle, BorderLayout.SOUTH);
        }

        void refresh() {
            String pilot = otherPilot.pilotName();
            if (pilot == null || !main.demoWatching(pilot)) {
                hideCard();
                return;
            }
            JRootPane root = main.getRootPane();
            JLayeredPane layer = root.getLayeredPane();
            if (getParent() != layer) layer.add(this, JLayeredPane.PALETTE_LAYER);
            boolean observing = otherPilot.observing();
            line.setText(pilot + (observing ? " OBSERVES" : " FLIES"));
            String t = (observing ? "Back to flying" : "Switch to observation").toUpperCase(java.util.Locale.ROOT);
            if (!t.equals(toggle.getText())) toggle.setText(t);
            Dimension d = getPreferredSize();
            JComponent video = main.tourVideoArea();
            Point at = SwingUtilities.convertPoint(video, 12, 12, layer);
            setBounds(at.x, at.y, Math.max(260, d.width), d.height);
            revalidate();
            repaint();
        }

        void hideCard() {
            if (getParent() == null) return;
            java.awt.Container p = getParent();
            p.remove(this);
            p.repaint();
        }
    }

    /** For tests: the card on the window now. */
    boolean cardShown() {
        return card.getParent() != null;
    }
}
