package de.droiddrone.pc.gui;

import de.droiddrone.pc.fleet.Fleet;
import de.droiddrone.pc.rover.demo.DemoRovers;
import de.droiddrone.pc.rover.track.RoverTracking;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.pi.virt.VirtualArduRover;
import de.droiddrone.rover.pi.virt.VirtualRover;

import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Rover work (K): the tour's rover steps - a virtual rover of the tour's own (DemoRovers: the real Pi program on
 * loopback, a made-up Pixhawk and camera) in a virtual fleet of its own, and the steps that walk the driver through it.
 * Round 3 (the pilot: no buttons under the video, everything from the controller or on the OSD): each step names the
 * pad's button and the key, and lights the OSD element that answers - a transparent stand-in placed over the picture
 * where RoverDriveOsd / RoverOsd draw it ({@link #spot}).
 * <p>
 * Round 11 (the pilot: "The tour brakes when the rover part"): the rover steps came after the spectator's, which leave
 * this PC watching a pilot PC - the device list is hidden while a link is up, and the mode stayed SPECTATOR (its list
 * holds pilot PCs only), so ROVERS was "not on screen" and CONTROL ROVER could never be done. Now the rover part asks
 * for what it needs first (the link ended, PILOT), its rover is made off the window's thread (DemoRovers.startLater: the
 * Pi program loads ffmpeg's natives) in a fleet of its own (no six drones borrowed for it), and the steps go on to the
 * picture, TRACK and overwatch. What the steps use of the window is {@link Screen} (MainWindow's tour methods; a made-up
 * one in the tests).
 */
class TourRover implements AutoCloseable {
    static final String FEATURE = "rovers";

    /** What the rover steps use of the window: MainWindow's tour methods (Tour.roverScreen); a made-up window in tests. */
    interface Screen {
        /** The device list (DEVICE): hidden while a link is up. */
        JComponent deviceList();

        /** CONNECT AS (PILOT, OBSERVER, SPECTATOR): hidden while a link is up. */
        JComponent modeList();

        /** PILOT UAV / CONTROL ROVER / DISCONNECT ... */
        JComponent connectButton();

        JComponent video();

        /** The menu bar with its slide-out (SETUP ... ROVER). */
        JComponent header();

        /** OVERWATCH on the LINK card. */
        JComponent overwatchButton();

        /** The device chosen in the list (its name). */
        String chosen();

        /** This PC drives (or connects to) the named device as its pilot. */
        boolean controlling(String name);

        /** Any link is up (a vehicle, or a pilot PC watched). */
        boolean linked();

        /** CONNECT AS says PILOT. */
        boolean pilotMode();

        /** The menu bar's slide-out open. */
        void openMenu();

        /** An open menu closed. */
        void closeMenus();

        void log(String line);

        /** A message box of the tour's ("No tour rover ..."). */
        void tell(String text);

        /** These names are the tour's: off this PC's lists, maps and files when it ends; the network asked for them now. */
        void traces(List<String> names);

        /** These are gone now: off this PC's lists. */
        void forget(List<String> names);

        /** The tour's own virtual fleet while its drones run (the rover joins it; never closed here); null: none. */
        Fleet tourFleet();

        /**
         * A virtual fleet of the rover's own (its key and announcement, beating; closed with the rover); null: none - with
         * mayAsk false, when it would have to ask first (the pilot's own virtual fleet open); with mayAsk true, when the
         * pilot said no.
         */
        Fleet roverFleet(boolean mayAsk);
    }

    private final Screen screen;
    /** The rover being made in DemoRovers' lane; null when not (yet, or any more). */
    private DemoRovers.Starting starting;
    private DemoRovers rovers;
    /** The fleet the rover is announced in (this part's own), closed with it. */
    private Fleet fleet;
    /** Why there is no rover (said once); null: none asked yet, or it is up. */
    private String failure;
    /** The names this part brought (traced at once: gone with the tour even if the rover never came up). */
    private List<String> traced = List.of();
    private final List<Runnable> waiting = new ArrayList<>();

    TourRover(Screen screen) {
        this.screen = screen;
    }

    /**
     * The tour's rover asked for (once; the window's thread): made in DemoRovers' lane, the window goes on at once. False:
     * no rover - with mayAsk false only when it would have to ask about the pilot's own fleet (asked later, at ROVERS).
     */
    boolean startLater(boolean mayAsk) {
        if (starting != null || rovers != null) return true;
        if (failure != null) return false;
        Fleet f = screen.tourFleet();
        if (f == null) {
            f = screen.roverFleet(mayAsk);
            if (f == null) {
                if (!mayAsk) return false;
                failure = "Close the virtual fleet first.";
                screen.log("Tour: no rover for the rover steps - " + failure);
                screen.tell("No tour rover: rover steps skipped. " + failure);
                return false;
            }
            fleet = f; // its own: closed with it
        }
        double[] at = de.droiddrone.pc.fleet.FleetLayout.launch();
        DemoRovers.Starting s = DemoRovers.startLater(f, at[0], at[1], 1, true, 0, line -> screen.log("Tour: " + line), this::made);
        starting = s;
        traced = s.names();
        screen.traces(traced);
        return true;
    }

    /** Back on the window's thread: up, or why not; the steps waiting for it go on. */
    private void made(DemoRovers.Starting s) {
        if (s != starting) return; // the tour ended meanwhile: dropped
        starting = null;
        DemoRovers r = s.take();
        if (r == null) {
            failure = s.failure() == null ? "it did not start" : s.failure();
            screen.log("Tour: the rover didn't start: " + failure);
            screen.tell("No tour rover: rover steps skipped. " + failure);
        } else {
            rovers = r;
            screen.traces(r.names());
        }
        List<Runnable> go = new ArrayList<>(waiting);
        waiting.clear();
        for (Runnable w : go) w.run();
    }

    /** done on the window's thread once the rover is up or will not come (at once when that is known now). */
    void whenUp(Runnable done) {
        if (starting == null) done.run();
        else waiting.add(done);
    }

    boolean started() {
        return rovers != null && rovers.running();
    }

    /** It won't come: asked and refused, or failed. */
    boolean failed() {
        return failure != null;
    }

    /** The tour's rover's name, or null. */
    String name() {
        DemoRovers r = rovers;
        return r == null || r.names().isEmpty() ? null : r.names().get(0);
    }

    private VirtualRover rover() {
        String n = name();
        DemoRovers r = rovers;
        return n == null || r == null ? null : r.rover(n);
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

    /** The tour's rover gone (closed off the window's thread), its fleet too; off this PC's lists now and once it is quiet. */
    @Override
    public void close() {
        DemoRovers.Starting s = starting;
        starting = null;
        DemoRovers r = rovers;
        rovers = null;
        Fleet f = fleet;
        fleet = null;
        List<String> names = traced;
        traced = List.of();
        failure = null;
        waiting.clear();
        removeSpots();
        if (s != null) s.drop(); // still being made: closed in its lane as soon as it is
        if (!names.isEmpty()) screen.forget(names);
        if (r == null && f == null) return;
        Thread t = new Thread(() -> {
            if (r != null) r.close();
            if (f != null) f.close();
            if (!names.isEmpty()) SwingUtilities.invokeLater(() -> screen.forget(names)); // after it stopped answering
        }, "tourRoverClose");
        t.setDaemon(true);
        t.start();
    }

    // ------------------------------------------------------------------ the steps

    /** Stands for the rover's name in the ROVERS step's text until it is up. */
    static final String ROVER = "the tour's rover";

    /**
     * The rover steps: what the device list needs first (no link up, PILOT), pick the rover, CONTROL ROVER, its tab, the
     * picture, then round 3's pad steps (no buttons under the video: each names the pad's button and the key and points
     * at the OSD element that answers), TRACK, DISARM, OVERWATCH (STATIC or SWEEP, round 9), DISCONNECT. A step that asks
     * for something is done when the rover's state shows it. ROVERS starts the rover; all after it are skipped without
     * it. A rover is CONTROLLED, not piloted (the pilot's words, round 3 A).
     */
    List<Tour.Step> steps() {
        BooleanSupplier none = () -> !started();
        List<Tour.Step> s = new ArrayList<>();
        // a link up (a vehicle, or a pilot PC watched): the LINK card hides the device list and CONNECT AS while it lasts
        s.add(new Tour.Step("END THE LINK", "A link is up. End it first: press it.", screen::connectButton)
                .skip(() -> !screen.linked()).waitFor(() -> !screen.linked(), "Press it", true).of(FEATURE));
        s.add(new Tour.Step("PILOT MODE", "PILOT: you drive the rover. Select it here.", screen::modeList)
                .skip(screen::pilotMode).live(screen::modeList).waitFor(screen::pilotMode, "Select PILOT", true).of(FEATURE));
        Tour.Step pick = new Tour.Step("ROVERS", "Rovers drive here too. Pick " + ROVER + ", a virtual one.", this::deviceList)
                .before(() -> startLater(true)).skip(this::failed).live(screen::deviceList)
                .waitFor(() -> name() != null && name().equalsIgnoreCase(screen.chosen()), "Pick it", true).of(FEATURE);
        pick.transition(done -> whenUp(() -> {
            if (name() != null) pick.text = pick.text.replace(ROVER, name());
            done.run();
        }));
        s.add(pick);
        s.add(new Tour.Step(de.droiddrone.pc.Words.connectButton(true), "Connects to it. Press it.", screen::connectButton).skip(none)
                .waitFor(() -> screen.controlling(name()), "Press it", true).of(FEATURE));
        s.add(new Tour.Step("ROVER", "Its settings: driving, camera, home, parked, warnings, boot, calibration.", this::roverTab)
                .before(screen::openMenu).live(screen::header).skip(none).of(FEATURE));
        s.add(new Tour.Step("THE PICTURE", "Its camera and OSD. VIDEO > OSD layout places or hides each part.", screen::video)
                .before(screen::closeMenus).live(screen::video).skip(none).of(FEATURE));
        s.add(osdStep(S_ARM, none).waitFor(this::armed, "Hold Menu", true));
        s.add(osdStep(S_DRIVE, none));
        s.add(osdStep(S_SWITCHES, none));
        s.add(osdStep(S_LIMIT, none));
        s.add(osdStep(S_CAMERA, none));
        s.add(osdStep(S_TRACK, none));
        s.add(osdStep(S_TILT, none));
        s.add(osdStep(S_DISARM, none).waitFor(() -> !armed(), "Hold Menu", true));
        s.add(new Tour.Step("OVERWATCH", "Parked and disarmed: STATIC watches one view, SWEEP turns through zones you aim with A. "
                + "Movement alerts the map window.", screen::overwatchButton).skip(none).of(FEATURE));
        s.add(new Tour.Step("DISCONNECT", "Ends the link. Press it.", screen::connectButton).skip(none)
                .waitFor(() -> !screen.linked(), "Press it", true).of(FEATURE));
        return s;
    }

    private Tour.Step osdStep(OsdStep o, BooleanSupplier none) {
        return new Tour.Step(o.title(), o.text(), osd(o.osd())).before(screen::closeMenus).live(screen::video).skip(none).of(FEATURE);
    }

    /** The device list, once the rover is up (the step is skipped as not on screen when it never comes). */
    private JComponent deviceList() {
        return started() ? screen.deviceList() : null;
    }

    /** ROVER in the menu bar: shown once a rover is chosen (RoverMenu's tick, every 0.5 s - the step tries again till then). */
    private JComponent roverTab() {
        JComponent b = button(screen.header(), "ROVER");
        return b != null && b.isVisible() ? b : null;
    }

    /** An OSD step's words and the element it lights (the offscreen pictures draw them too). */
    record OsdStep(String title, String text, Osd osd) {}

    // rounds 5 and 6, the pilot's pad table: Menu held 1 s arms a disarmed rover at once or disarms an armed one (no LOCK
    // any more); View's tap only cancels self-driving, a trigger press does too; X / B the diffs, Y the lights; D-pad
    // left / right the throttle limit, up / down the camera forward / back; left-stick click MANUAL / SPEED; A tracks,
    // right-stick click focuses; no photo or record button, no gear
    static final OsdStep S_ARM = new OsdStep("ARM", "Hold Menu 1 s: ARM. Triggers released, stick centred. The ring fills.", Osd.HOLD);
    static final OsdStep S_DRIVE = new OsdStep("DRIVE", "Right trigger forward, left back, left stick steers (keys: W S A D). Let go: it "
            + "stands. Left-stick click: MANUAL / SPEED. Warnings show here.", Osd.WARNINGS);
    static final OsdStep S_DISARM = new OsdStep("DISARM", "Hold Menu 1 s: DISARM. While it drives itself, tap View or press a "
            + "trigger to stop it.", Osd.HOLD);
    static final OsdStep S_SWITCHES = new OsdStep("SWITCHES", "X front diff, B rear diff, Y lights. A locked diff lights here. Diffs "
            + "move only when almost stopped.", Osd.LIGHTS);
    static final OsdStep S_LIMIT = new OsdStep("THROTTLE LIMIT", "D-pad left / right: down / up. It shows here for a moment.", Osd.WORDS);
    static final OsdStep S_CAMERA = new OsdStep("ROVER CAMERA", "Where it looks, 12 = ahead. Right stick aims, LB / RB zoom. D-pad up "
            + "looks forward, down back. Right-stick click focuses.", Osd.CAMERA);
    static final OsdStep S_TRACK = new OsdStep("TRACK", "A: the camera locks on what is in the middle and follows it, boxed. A again "
            + "or the right stick lets go.", Osd.TRACK);
    static final OsdStep S_TILT = new OsdStep("TILT", "The rover's pitch and roll. Amber and red warn; they never stop it.", Osd.TILT);

    /** The OSD steps in their order. */
    static final List<OsdStep> OSD_STEPS = List.of(S_ARM, S_DRIVE, S_SWITCHES, S_LIMIT, S_CAMERA, S_TRACK, S_TILT, S_DISARM);


    // ------------------------------------------------------------------ the OSD's places (round 3: no buttons, the pad)

    /** The OSD elements the rover steps point at (TRACK: the middle, where A locks). */
    enum Osd { WARNINGS, LIGHTS, WORDS, HOLD, CAMERA, TILT, TRACK }

    /**
     * Where an OSD element is drawn on the picture (RoverDriveOsd / RoverOsd draw them in these proportions; they scale
     * with the picture): the warnings box (round 6); the lights (diff, lamp); the words (
     * limit, refusals) under them; the hold ring lower right; builder L's instruments
     * lower right: the yaw ring (the camera), pitch and roll (the tilt); TRACK's lock box in the middle.
     */
    static java.awt.Rectangle spot(Osd what, java.awt.Rectangle picture) {
        java.awt.Rectangle now = spotNow(what, picture); // round 3 (G): the movable elements' places NOW
        if (now != null) return now;
        double w = picture.width, h = picture.height, x0 = picture.x, y0 = picture.y;
        double u = Math.max(18, Math.min(56, h / 13)); // RoverDriveOsd's light size
        double x, y, sw, sh;
        switch (what) {
            case WARNINGS -> { // round 6 (G): the one warnings box, at the pilot's place for it
                double share = 0.26, bw = 0.42 * w;
                x = x0 + w * RoverDriveElements.WARNINGS_X - bw / 2;
                y = y0 + h * RoverDriveElements.WARNINGS_Y - h * share / 2;
                sw = bw;
                sh = h * share;
            }
            case LIGHTS -> { // round 4 (G): above the base OSD's ARMED, lower left - RoverDriveElements' own box
                java.awt.geom.Rectangle2D b = RoverDriveElements.lightsBox(picture);
                x = b.getX();
                y = b.getY();
                sw = b.getWidth();
                sh = b.getHeight();
            }
            case WORDS -> {
                x = x0 + w * 0.62;
                y = y0 + h * 0.06 + 1.4 * u;
                sw = w * 0.35;
                sh = h * 0.2;
            }
            case HOLD -> { // round 3 (G): RoverDriveOsd's own box (round 6: the ring alone)
                java.awt.Rectangle b = RoverDriveOsd.holdBox(picture);
                x = b.x;
                y = b.y;
                sw = b.width;
                sh = b.height;
            }
            case TRACK -> { // round 11: the square A locks, under the crosshair (RoverTracking.LOCK_BOX_SHARE of the height)
                double side = RoverTracking.LOCK_BOX_SHARE * h;
                x = x0 + w / 2 - side / 2;
                y = y0 + h / 2 - side / 2;
                sw = side;
                sh = side;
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
     * Round 3 (G): where a movable rover element is now (RoverOsdItems.boxNow: the driver may have moved it) - round 6: the
     * hold ring alone, the warnings box; null: not one of them, or hidden (the defaults
     * below then).
     */
    static java.awt.Rectangle spotNow(Osd what, java.awt.Rectangle picture) {
        String key = switch (what) {
            case HOLD -> RoverDriveElements.LOCK; // round 6: the hold ring alone
            case WARNINGS -> RoverDriveElements.WARNINGS;
            case LIGHTS -> RoverDriveElements.LIGHTS;
            case WORDS -> RoverDriveElements.WORDS;
            default -> null;
        };
        java.awt.geom.Rectangle2D b = key == null ? null : RoverOsdItems.boxNow(picture, key);
        if (b == null) return null;
        java.awt.Rectangle r = b.getBounds();
        return r.intersection(picture);
    }

    /** Stands, over the video, for one OSD element: nothing drawn, no mouse; the tour lights it. On screen with its video. */
    static final class Spot extends JComponent {
        final Osd what;
        /** The video it stands over (null: on screen as any component). */
        private final JComponent video;

        Spot(Osd what) {
            this(what, null);
        }

        Spot(Osd what, JComponent video) {
            this.what = what;
            this.video = video;
            setOpaque(false);
        }

        @Override
        public boolean contains(int x, int y) {
            return false;
        }

        @Override
        public boolean isShowing() {
            return video == null ? super.isShowing() : isVisible() && getParent() != null && video.isShowing();
        }
    }

    private final java.util.Map<Osd, Spot> spots = new java.util.EnumMap<>(Osd.class);

    /** The spot for this element, put where it is drawn now (over the video, in its window's layered pane); null: no video. */
    private Supplier<JComponent> osd(Osd what) {
        return () -> {
            JComponent video = screen.video();
            if (video == null || video.getRootPane() == null) return null;
            javax.swing.JLayeredPane layer = video.getRootPane().getLayeredPane();
            Spot s = spots.get(what);
            if (s == null || s.video != video) {
                if (s != null && s.getParent() != null) s.getParent().remove(s);
                s = new Spot(what, video);
                spots.put(what, s);
            }
            if (s.getParent() != layer) layer.add(s, javax.swing.JLayeredPane.DEFAULT_LAYER);
            java.awt.Rectangle pic = video instanceof VideoView v ? v.pictureRect() : null;
            if (pic == null || pic.width <= 0) pic = new java.awt.Rectangle(0, 0, video.getWidth(), video.getHeight());
            java.awt.Rectangle r = spot(what, pic);
            java.awt.Point at = SwingUtilities.convertPoint(video, r.x, r.y, layer);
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

    // ------------------------------------------------------------------ controls by their words

    /** The first button in c whose words start with this (ROVER in the menu bar ...), or null. */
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
