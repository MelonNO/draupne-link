package de.droiddrone.pc.gui;

import de.droiddrone.pc.fleet.Fleet;
import de.droiddrone.pc.rover.demo.DemoRovers;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.virt.VirtualArduRover;
import de.droiddrone.rover.pi.virt.VirtualRover;

import javax.swing.AbstractButton;
import javax.swing.JComponent;
import java.awt.Component;
import java.awt.Container;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Rover work (K): the tour's rover steps - a virtual rover of the tour's own (DemoRovers: the real Pi program on
 * loopback, a made-up Pixhawk and camera) in the tour's fleet, and the steps that walk the driver through it. Round 3
 * (the pilot: no buttons under the video, everything from the controller or on the OSD): each step names the pad's
 * button and the key, and lights the OSD element that answers - a transparent stand-in placed over the picture where
 * RoverDriveOsd / RoverOsd draw it ({@link #spot}).
 */
final class TourRover implements AutoCloseable {
    static final String FEATURE = "rovers";

    private final MainWindow main;
    private final Supplier<Fleet> fleet;
    private DemoRovers rovers;
    private boolean tried;

    TourRover(MainWindow main, Supplier<Fleet> fleet) {
        this.main = main;
        this.fleet = fleet;
    }

    /** The tour's rover up in the tour's fleet (once; Swing thread); false when there is no fleet or it can't start. */
    boolean start() {
        if (rovers != null) return true;
        if (tried) return false;
        tried = true;
        Fleet f = fleet.get();
        if (f == null) return false;
        try {
            double[] at = de.droiddrone.pc.fleet.FleetLayout.launch();
            rovers = new DemoRovers(f, at[0], at[1], 1, true, 0, line -> main.logLine("Tour: " + line));
            main.tourHost().begin(rovers.names());
            main.tourScanNames();
            return true;
        } catch (java.io.IOException | RuntimeException e) {
            main.logLine("Tour: the rover didn't start: " + e.getMessage());
            return false;
        }
    }

    boolean started() {
        return rovers != null && rovers.running();
    }

    /** The tour's rover's name, or null. */
    String name() {
        DemoRovers r = rovers;
        return r == null || r.names().isEmpty() ? null : r.names().get(0);
    }

    private VirtualRover rover() {
        String n = name();
        return n == null ? null : rovers.rover(n);
    }

    boolean unlocked() {
        VirtualRover r = rover();
        return r != null && !r.state().has(RoverWire.FLAG_LOCKED);
    }

    boolean armed() {
        VirtualRover r = rover();
        return r != null && r.fc().snapshot().armed();
    }

    boolean stopped() {
        VirtualRover r = rover();
        if (r == null) return false;
        VirtualArduRover.Snapshot s = r.fc().snapshot();
        return s.mode() == RoverRules.MODE_HOLD && Math.abs(s.speedMs()) < 0.1;
    }

    /** The tour's rover gone: off this PC's lists now; its traces go with the tour's at the end. */
    @Override
    public void close() {
        DemoRovers r = rovers;
        rovers = null;
        if (r == null) return;
        List<String> names = r.names();
        r.close();
        removeSpots();
        main.tourHost().forget(names);
    }

    // ------------------------------------------------------------------ the steps

    /** Stands for the rover's name in the first step's text until it is up. */
    static final String ROVER = "the tour's rover";

    /**
     * The rover steps, after the spectator's (they use the main window's device list and its connect button as the
     * drone steps do), round 3: no buttons under the video - each step names the pad's button (and the key) and points
     * at the OSD element that answers. Pick, CONTROL ROVER, UNLOCK, ARM, drive, STOP, the switches, the camera, the pad
     * menu, DISCONNECT. A step that asks for something is done when the rover's state shows it. The first starts the
     * rover; all are skipped without it. A rover is CONTROLLED, not piloted (the pilot's words, round 3 A).
     */
    List<Tour.Step> steps() {
        BooleanSupplier none = () -> !started();
        Tour.Step pick = new Tour.Step("ROVERS", "Rovers drive here too. Pick " + ROVER + ", a virtual one.", main::tourPhoneCombo)
                .needsShowcase().skip(() -> !start()).live(main::tourPhoneCombo)
                .waitFor(() -> name() != null && name().equalsIgnoreCase(main.tourChosenPhone()), "Pick it", true).of(FEATURE);
        pick.before(() -> {
            if (name() != null) pick.text = pick.text.replace(ROVER, name());
        });
        return List.of(pick,
                new Tour.Step(de.droiddrone.pc.Words.connectButton(true), "Connects to it. Press it.", main::tourConnectButton).skip(none)
                        .waitFor(() -> main.tourFlying(name()), "Press it", true).of(FEATURE),
                new Tour.Step(S_UNLOCK.title(), S_UNLOCK.text(), osd(S_UNLOCK.osd()))
                        .live(main::tourVideo).skip(none).waitFor(this::unlocked, "Hold Menu", true).of(FEATURE),
                new Tour.Step(S_ARM.title(), S_ARM.text(), osd(S_ARM.osd()))
                        .live(main::tourVideo).skip(none).waitFor(this::armed, "Hold Menu", true).of(FEATURE),
                new Tour.Step(S_DRIVE.title(), S_DRIVE.text(), osd(S_DRIVE.osd()))
                        .live(main::tourVideo).skip(none).of(FEATURE),
                new Tour.Step(S_STOP.title(), S_STOP.text(), osd(S_STOP.osd()))
                        .live(main::tourVideo).skip(none)
                        .waitFor(this::stoppedOrDisarmed, "Press View", true).of(FEATURE),
                new Tour.Step(S_SWITCHES.title(), S_SWITCHES.text(), osd(S_SWITCHES.osd()))
                        .live(main::tourVideo).skip(none).of(FEATURE),
                new Tour.Step(S_CAMERA.title(), S_CAMERA.text(), osd(S_CAMERA.osd()))
                        .live(main::tourVideo).skip(none).of(FEATURE),
                new Tour.Step(S_TILT.title(), S_TILT.text(), osd(S_TILT.osd()))
                        .live(main::tourVideo).skip(none).of(FEATURE),
                new Tour.Step(S_MENU.title(), S_MENU.text(), osd(S_MENU.osd()))
                        .live(main::tourVideo).skip(none).of(FEATURE),
                new Tour.Step("DISCONNECT", "Ends the link. Press it.", main::tourConnectButton).skip(none)
                        .waitFor(() -> !main.tourConnected(), "Press it", true).of(FEATURE));
    }

    /** An OSD step's words and the element it lights (the offscreen pictures draw them too). */
    record OsdStep(String title, String text, Osd osd) {}

    static final OsdStep S_UNLOCK = new OsdStep("UNLOCK", "A rover starts LOCKED: nothing moves it. Hold Menu 1 s (keys: hold Enter).", Osd.LOCKED);
    static final OsdStep S_ARM = new OsdStep("ARM", "Hold Menu 1 s again: ARM, then MANUAL. Triggers released, stick centred. The ring fills.", Osd.HOLD);
    static final OsdStep S_DRIVE = new OsdStep("DRIVE", "Right trigger forward, left back, left stick steers (keys: W S A D). Mode, limit and "
            + "refusals show here.", Osd.WORDS);
    static final OsdStep S_STOP = new OsdStep("STOP", "View: STOP, it holds (keys: Space). Hold View 2 s: DISARM; disarmed, 2 s more: LOCK. "
            + "After a STOP, hold Menu: GO.", Osd.HOLD);
    static final OsdStep S_SWITCHES = new OsdStep("SWITCHES", "X front diff, B rear diff, Y gear, A lights. A locked diff lights here. Diffs and gear "
            + "move only when almost stopped.", Osd.LIGHTS);
    static final OsdStep S_CAMERA = new OsdStep("ROVER CAMERA", "Where it looks, 12 = ahead. Right stick aims, LB / RB zoom, stick "
            + "click looks forward. D-pad down looks back, right takes a photo.", Osd.CAMERA);
    static final OsdStep S_TILT = new OsdStep("TILT", "The rover's pitch and roll. Amber and red warn; they never stop it.", Osd.TILT);
    static final OsdStep S_MENU = new OsdStep("PAD MENU", "D-pad left (keys: M): limits, DRIVE BACK, recording, HOME. Up / down moves, left / "
            + "right changes, B closes.", Osd.MENU);

    /** The OSD steps in their order. */
    static final List<OsdStep> OSD_STEPS = List.of(S_UNLOCK, S_ARM, S_DRIVE, S_STOP, S_SWITCHES, S_CAMERA, S_TILT, S_MENU);

    /** STOP shows: armed in HOLD, or disarmed (View held). */
    boolean stoppedOrDisarmed() {
        VirtualRover r = rover();
        if (r == null) return false;
        VirtualArduRover.Snapshot s = r.fc().snapshot();
        return !s.armed() || s.mode() == RoverRules.MODE_HOLD;
    }

    // ------------------------------------------------------------------ the OSD's places (round 3: no buttons, the pad)

    /** The OSD elements the rover steps point at. */
    enum Osd { LOCKED, LIGHTS, WORDS, HOLD, MENU, CAMERA, TILT }

    /**
     * Where an OSD element is drawn on the picture (RoverDriveOsd / RoverOsd draw them in these proportions; they scale
     * with the picture): LOCKED large, top right of the middle; the lights (diff, gear, lamp) top right; the words (mode,
     * limit, refusals) under them; the hold ring lower right; the pad menu on the left third; builder L's instruments
     * lower right: the yaw ring (the camera), pitch and roll (the tilt).
     */
    static java.awt.Rectangle spot(Osd what, java.awt.Rectangle picture) {
        java.awt.Rectangle now = spotNow(what, picture); // round 3 (G): the movable elements' places NOW
        if (now != null) return now;
        double w = picture.width, h = picture.height, x0 = picture.x, y0 = picture.y;
        double u = Math.max(18, Math.min(56, h / 13)); // RoverDriveOsd's light size
        double ring = Math.max(24, Math.min(64, h / 11)); // its hold ring
        double x, y, sw, sh;
        switch (what) {
            case LOCKED -> { // round 3 (G): top middle - RoverDriveOsd's own box
                java.awt.Rectangle b = RoverDriveOsd.lockedBox(picture);
                x = b.x;
                y = b.y;
                sw = b.width;
                sh = b.height;
            }
            case LIGHTS -> {
                sw = 3.6 * u;
                x = x0 + w * 0.97 - sw;
                y = y0 + h * 0.06;
                sh = u;
            }
            case WORDS -> {
                x = x0 + w * 0.62;
                y = y0 + h * 0.06 + 1.4 * u;
                sw = w * 0.35;
                sh = h * 0.2;
            }
            case HOLD -> { // round 3 (G): right under LOCKED - RoverDriveOsd's own box
                java.awt.Rectangle b = RoverDriveOsd.holdBox(picture);
                x = b.x;
                y = b.y;
                sw = b.width;
                sh = b.height;
            }
            case MENU -> {
                x = x0 + w * 0.03;
                y = y0 + h * 0.145; // round 3 (G): under L's REC / PHOTO lights
                sw = w * 0.24; // its width follows its words, at most a third: about this with every part's items
                sh = h * 0.55;
            }
            default -> { // CAMERA: L's yaw instrument; TILT: its pitch and roll beside it (RoverInstruments.layout)
                double[][] at = RoverInstruments.layout(picture);
                double bh = at[0][2], bw = bh * RoverInstruments.BOX_W / RoverInstruments.BOX_H;
                boolean camera = what == Osd.CAMERA;
                x = camera ? at[0][0] : at[1][0];
                y = at[0][1];
                sw = camera ? bw : 2 * bw;
                sh = bh;
            }
        }
        double m = 0.15 * u; // a margin: the strokes, the edges' smoothing and the dark halos are the element's too
        java.awt.Rectangle r = new java.awt.Rectangle((int) Math.round(x - m), (int) Math.round(y - m), (int) Math.round(sw + 2 * m),
                (int) Math.round(sh + 2 * m));
        return r.intersection(picture);
    }

    /**
     * Round 3 (G): where a movable rover element is now (RoverOsdItems.boxNow: the driver may have moved it) - LOCKED the
     * top of the LOCKED-and-ring element, the hold ring its lower part; null: not one of them, or hidden (the defaults
     * below then).
     */
    static java.awt.Rectangle spotNow(Osd what, java.awt.Rectangle picture) {
        String key = switch (what) {
            case LOCKED, HOLD -> RoverDriveElements.LOCK;
            case LIGHTS -> RoverDriveElements.LIGHTS;
            case WORDS -> RoverDriveElements.WORDS;
            case MENU -> RoverDriveElements.MENU;
            default -> null;
        };
        java.awt.geom.Rectangle2D b = key == null ? null : RoverOsdItems.boxNow(picture, key);
        if (b == null) return null;
        java.awt.Rectangle r = b.getBounds();
        if (what == Osd.LOCKED || what == Osd.HOLD) { // the element's two parts, as their standard boxes share it
            java.awt.geom.Rectangle2D std = RoverDriveElements.lockBox(picture);
            java.awt.Rectangle locked = RoverDriveOsd.lockedBox(picture);
            int split = (int) Math.round(locked.y + locked.height + 2 - std.getY());
            r = what == Osd.LOCKED ? new java.awt.Rectangle(r.x, r.y, r.width, split) : new java.awt.Rectangle(r.x, r.y + split, r.width, r.height - split);
        }
        return r.intersection(picture);
    }

    /** Stands, over the video, for one OSD element: nothing drawn, no mouse; the tour lights it. */
    static final class Spot extends JComponent {
        final Osd what;

        Spot(Osd what) {
            this.what = what;
            setOpaque(false);
        }

        @Override
        public boolean contains(int x, int y) {
            return false;
        }
    }

    private final java.util.Map<Osd, Spot> spots = new java.util.EnumMap<>(Osd.class);

    /** The spot for this element, put where it is drawn now (over the video, in its window's layered pane); null: no video. */
    private Supplier<JComponent> osd(Osd what) {
        return () -> {
            JComponent video = main.tourVideo();
            if (!(video instanceof VideoView v) || video.getRootPane() == null) return null;
            javax.swing.JLayeredPane layer = video.getRootPane().getLayeredPane();
            Spot s = spots.computeIfAbsent(what, Spot::new);
            if (s.getParent() != layer) layer.add(s, javax.swing.JLayeredPane.DEFAULT_LAYER);
            java.awt.Rectangle pic = v.pictureRect();
            if (pic == null || pic.width <= 0) pic = new java.awt.Rectangle(0, 0, video.getWidth(), video.getHeight());
            java.awt.Rectangle r = spot(what, pic);
            java.awt.Point at = javax.swing.SwingUtilities.convertPoint(video, r.x, r.y, layer);
            s.setBounds(at.x, at.y, r.width, r.height);
            return s;
        };
    }

    private void removeSpots() {
        for (Spot s : spots.values()) {
            java.awt.Container p = s.getParent();
            if (p != null) {
                p.remove(s);
                p.repaint();
            }
        }
        spots.clear();
    }

    // ------------------------------------------------------------------ the rover panel's controls, by their words

    /** The first button in c whose words start with this (UNLOCK, STOP, GO, FRONT DIFF ...), or null. */
    static JComponent button(Component c, String startsWith) {
        if (c instanceof AbstractButton b && b.getText() != null && b.getText().toUpperCase(java.util.Locale.ROOT).startsWith(startsWith)) return b;
        if (c instanceof Container k) {
            for (Component x : k.getComponents()) {
                JComponent found = button(x, startsWith);
                if (found != null) return found;
            }
        }
        return null;
    }

}
