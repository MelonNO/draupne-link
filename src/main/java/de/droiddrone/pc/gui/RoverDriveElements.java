package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverOsdElement;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;

import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.Rectangle2D;
import java.util.List;
import java.util.function.Function;

/**
 * Round 3 (the pilot: "make everything OSD elements so they all can be moved"): the rover's movable OSD elements that
 * builder G places - its own (the lights, LOCKED with the hold ring, the words on the right, the link-loss banner; round
 * 4: the arm hint, no pad menu any more) and, by the coordinator's word, builder N's health and parked lines and builder I's self-driving approval.
 * Each keeps today's place as its default (its standard box, exactly) and is drawn where the driver drags it: the
 * painter moves today's drawing from its standard box to the element's box, clipped to that box (so never outside the
 * picture). The safety words - LOCKED and the hold ring, the words (THROTTLE BLOCKED, refusals, warnings), the link-loss
 * banner, the health line's warnings, the approval box, the arm hint - can be moved, never switched off ({@link
 * RoverOsdElement#alwaysOn}); the lights and the parked line may be hidden.
 */
final class RoverDriveElements {
    private RoverDriveElements() {}

    static final String LIGHTS = "roverLights", LOCK = "roverLock", WORDS = "roverWords", LINK_LOSS = "roverLinkLoss",
            HEALTH = "roverHealth", PARKED = "roverParked", APPROVAL = "roverApproval", AUTO_STATUS = "roverAutoStatus",
            ARM_HINT = "roverArmHint";
    /** Round 4: the pad menu is gone - no element under this key any more (a saved line of it is ignored). */
    static final String MENU = "roverMenu";

    /** One light's size on this picture (RoverDriveOsd's u). */
    static float u(Rectangle p) {
        return Math.max(18f, Math.min(56f, p.height / 13f));
    }

    // ------------------------------------------------------------------ today's places, exactly (the standard boxes)

    /** Round 4: right above the base OSD's ARMED, from the left (the diff light, then the lamp). */
    static Rectangle2D lightsBox(Rectangle p) {
        float u = u(p), top = RoverDriveOsd.lightsTop(p, u);
        return new Rectangle2D.Double(p.x + p.width * RoverDriveOsd.LIGHTS_LEFT - 0.1 * u, top - 0.1 * u, 2.35 * u, 1.2 * u);
    }

    static Rectangle2D lockBox(Rectangle p) {
        Rectangle l = RoverDriveOsd.lockedBox(p), h = RoverDriveOsd.holdBox(p); // round 4: the ring beside LOCKED
        double top = l.y - 2, bottom = l.y + l.height + 2;
        return new Rectangle2D.Double(l.x - 4, top, h.x + h.width + 4 - (l.x - 4), bottom - top);
    }

    static Rectangle2D wordsBox(Rectangle p) {
        float right = p.x + p.width * 0.97f, top = p.y + p.height * RoverDriveOsd.WORDS_TOP;
        double w = p.width * 0.30;
        return new Rectangle2D.Double(right - w, top, w + 6, p.y + p.height * RoverDriveOsd.WORDS_BOTTOM - top);
    }

    static Rectangle2D linkLossBox(Rectangle p) {
        int h = Math.max(24, Math.min(56, p.height / 16));
        return new Rectangle2D.Double(p.x + p.width / 3.0 + 4, p.y + Math.round(p.height * 0.68f), Math.round(p.width * 0.27f), h);
    }

    /** Round 4: the arm hint - where the pad menu was (the left third, under the battery and the camera's lights), large. */
    static Rectangle2D armHintBox(Rectangle p) {
        double x = p.x + Math.round(p.width * 0.03f), y = p.y + Math.round(p.height * 0.25f);
        return new Rectangle2D.Double(x, y, p.width * 0.29, p.height * 0.2);
    }

    static Rectangle2D healthBox(Rectangle p) {
        float size = Math.max(10f, Math.min(14f, p.height / 50f));
        double lineH = size * 1.5;
        return new Rectangle2D.Double(p.x + 2, p.y + p.height - lineH - 8, p.width * 0.58, lineH + 6);
    }

    /** Round 4: the parked line right of the base OSD's fly time and core temperature (lower left), above the health line. */
    static Rectangle2D parkedBox(Rectangle p) {
        Rectangle2D h = parkedWasBox(p);
        return new Rectangle2D.Double(p.x + p.width * 0.2, h.getY(), h.getWidth() - p.width * 0.2, h.getHeight());
    }

    /** Where N's painter draws the parked line (over the health line, from the left edge): the element moves it from there. */
    static Rectangle2D parkedWasBox(Rectangle p) {
        Rectangle2D h = healthBox(p);
        return new Rectangle2D.Double(h.getX(), h.getY() - h.getHeight() - 2, h.getWidth(), h.getHeight());
    }

    /** I's self-driving status lines: low in the middle, under the link-loss banner, where nothing else is. */
    static Rectangle2D autoStatusBox(Rectangle p) {
        return new Rectangle2D.Double(p.x + p.width / 3.0 + 4, p.y + p.height * 0.755, Math.round(p.width * 0.27f), p.height * 0.125);
    }

    static Rectangle2D approvalBox(Rectangle p) {
        float size = Math.max(11f, p.height / 38f);
        double w = Math.min(p.width * 0.36, size * 19), x = p.x + Math.round(p.width * 0.03f), y = p.y + Math.round(p.height * 0.555f);
        return new Rectangle2D.Double(x - 2, y - 2, w + 4, p.y + p.height * 0.94 - y + 4);
    }

    // ------------------------------------------------------------------ the elements

    static List<RoverOsdElement> all() {
        return List.of(
                element(LIGHTS, "Rover: lights", "Diff lock (front / rear / both) and the lamp.", lightsBox(REF), RoverDriveElements::lightsBox,
                        (g, p, c) -> RoverDriveOsd.paintLights(g, p, c.preview() ? sample() : state(c),
                                c.driving() != null && (c.driving().drive().sets().pending(RoverWire.FRONT_DIFF)
                                        || c.driving().drive().sets().pending(RoverWire.REAR_DIFF)), System.currentTimeMillis()), true),
                element(LOCK, "Rover: LOCKED and the hold ring", "LOCKED until unlocked; the ring of a Menu / View hold. Always on.",
                        lockBox(REF), RoverDriveElements::lockBox, (g, p, c) -> {
                            RoverWire.State s = c.preview() ? sample() : state(c);
                            if (s != null && s.has(RoverWire.FLAG_LOCKED)) RoverDriveOsd.paintLocked(g, p);
                            DriveInput.Hold h = c.preview() ? new DriveInput.Hold("UNLOCK", 0.6f) : c.driving() == null ? null : c.driving().drive().hold();
                            RoverDriveOsd.paintHold(g, p, h);
                        }, false),
                element(WORDS, "Rover: words", "THROTTLE BLOCKED, the throttle limit for 3 s after a change, DRIVE BACK, keys or "
                                + "radio driving, warnings, refusals. Always on.",
                        wordsBox(REF), RoverDriveElements::wordsBox, (g, p, c) -> {
                            List<RoverDriveOsd.Line> l = c.preview() ? List.of(new RoverDriveOsd.Line("THROTTLE 40 %", Theme.TEXT),
                                    new RoverDriveOsd.Line("NO GPS", Theme.WARN),
                                    new RoverDriveOsd.Line("ARM refused: centre steering", Theme.BAD))
                                    : c.driving() == null ? List.of() : WORDS_STATE.lines(c.driving(), state(c), c.driving().drive().now());
                            RoverDriveOsd.paintText(g, p, l);
                        }, false),
                element(LINK_LOSS, "Rover: link lost", "What the rover does without its link, and its countdown. Always on.",
                        linkLossBox(REF), RoverDriveElements::linkLossBox,
                        (g, p, c) -> RoverOsd.paintBanner(g, p, c.preview() ? sampleLinkLoss() : c.state()), false),
                element(ARM_HINT, "Rover: not armed", "The throttle asked of a rover that is not armed: hold Menu to arm "
                                + "(to unlock when LOCKED). Always on.", armHintBox(REF), RoverDriveElements::armHintBox, (g, p, c) -> {
                            DriveInput.ArmHint h = c.preview() ? DriveInput.ArmHint.NOT_ARMED
                                    : c.driving() == null ? null : c.driving().drive().armHint(c.driving().drive().now());
                            String who = c.preview() || c.driving() == null ? "Pad" : c.driving().drive().armHintSource();
                            RoverDriveOsd.paintArmHint(g, armHintBox(p), h, who);
                        }, false),
                element(HEALTH, "Rover: health", "The Pi, the mobile network, the video; faults in the warning colour. Always on.",
                        healthBox(REF), RoverDriveElements::healthBox,
                        (g, p, c) -> RoverOsd.paintHealth(g, p, c.preview() ? sampleHealth() : c.state()), false),
                element(PARKED, "Rover: parked", "Overwatch, sweep, alerts, saved views.", parkedBox(REF), RoverDriveElements::parkedBox,
                        RoverDriveElements::parkedWasBox,
                        (g, p, c) -> RoverParkUi.paintLine(g, p, c.preview() ? "watching, sweeping 2 of 4 · 1 alert"
                                : de.droiddrone.pc.rover.park.RoverParkText.osdLine(c.state())), true),
                element(AUTO_STATUS, "Rover: self-driving", "What the self-driving does now (route, HOME, why it stopped). Always on.",
                        autoStatusBox(REF), RoverDriveElements::autoStatusBox, (g, p, c) -> {
                            List<RoverAutoOsd.Line> l;
                            if (c.preview()) l = List.of(new RoverAutoOsd.Line("ROUTE 3 OF 7 - 120 m", false),
                                    new RoverAutoOsd.Line("HOME: no position", true));
                            else {
                                RoverAutoUi ui = RoverAutoUi.current();
                                l = ui == null ? List.of() : ui.osdLines();
                            }
                            RoverAutoOsd.paintLinesIn(g, autoStatusBox(p), l, Math.max(11f, p.height / 38f));
                        }, false));
    }

    /** I's approval box where I put it (left column, under the menu); the editor's sample in the preview. */
    private static void paintApproval(Graphics2D g, Rectangle p, RoverOsdElement.Context c) {
        RoverAutoOsd.Approval a;
        if (c.preview()) {
            a = new RoverAutoOsd.Approval("HOME", List.<String[]>of(new String[]{"WAY", "its own track back"},
                    new String[]{"SPEED", "6 km/h"}), null, 0.4);
        } else {
            RoverAutoUi ui = RoverAutoUi.current();
            a = ui == null ? null : ui.osdApproval();
        }
        if (a == null) return;
        Graphics2D r = (Graphics2D) g.create();
        try {
            r.translate(p.x, p.y);
            RoverAutoOsd.paint(r, p.width, p.height, List.of(), a);
        } finally {
            r.dispose();
        }
    }

    /** The picture the shares are measured on (as a drone element's). */
    static final Rectangle REF = new Rectangle(0, 0, 1280, 720);
    private static final RoverDriveOsd WORDS_STATE = new RoverDriveOsd();

    /** Draws today's element on a picture, as before (the standard place). */
    interface OldPainter {
        void paint(Graphics2D g, Rectangle picture, RoverOsdElement.Context c);
    }

    /**
     * An element from today's painter: its default place and shares from its standard box on a 1280 x 720 picture; its
     * painter shifts today's drawing from the standard box to the element's box and clips it there.
     */
    static RoverOsdElement element(String key, String title, String help, Rectangle2D ref, Function<Rectangle, Rectangle2D> standard,
                                   OldPainter old, boolean hideable) {
        return element(key, title, help, ref, standard, standard, old, hideable);
    }

    /** As above; drawnAt: where the old painter draws (its default place moved away from there: round 4). */
    static RoverOsdElement element(String key, String title, String help, Rectangle2D ref, Function<Rectangle, Rectangle2D> standard,
                                   Function<Rectangle, Rectangle2D> drawnAt, OldPainter old, boolean hideable) {
        double cx = ref.getCenterX() / REF.width;
        double x = cx < 1 / 3.0 ? ref.getX() / REF.width : cx > 2 / 3.0 ? ref.getMaxX() / REF.width : cx;
        if (x > 1 / 3.0 && cx < 1 / 3.0) x = Math.min(x, 1 / 3.0 - 1e-6); // the placement's third must be the box's
        double heightShare = ref.getHeight() / REF.height, aspect = ref.getWidth() / ref.getHeight();
        RoverOsdElement e = new RoverOsdElement(key, title, help, true, x, ref.getY() / REF.height, heightShare, aspect, false, standard,
                (g, box, c) -> {
                    Rectangle2D std = drawnAt.apply(c.picture());
                    Graphics2D r = (Graphics2D) g.create();
                    try {
                        r.clip(box);
                        r.translate(box.getX() - std.getX(), box.getY() - std.getY());
                        old.paint(r, c.picture(), c);
                    } finally {
                        r.dispose();
                    }
                });
        return hideable ? e : e.alwaysOn();
    }

    private static RoverWire.State state(RoverOsdElement.Context c) {
        RoverDriving d = c.driving();
        return d == null ? c.state() : d.drive().freshState();
    }

    // ------------------------------------------------------------------ the editor's samples

    static RoverWire.State sample() {
        RoverWire.State s = new RoverWire.State();
        s.flags = RoverWire.FLAG_FC_LINK | RoverWire.FLAG_LOCKED;
        s.aux[RoverWire.FRONT_DIFF] = RoverWire.POS_ON;
        s.aux[RoverWire.REAR_DIFF] = RoverWire.POS_ON;
        s.aux[RoverWire.GEAR] = RoverWire.POS_OFF;
        s.aux[RoverWire.LIGHTS] = RoverWire.POS_ON;
        return s;
    }

    static RoverWire.State sampleLinkLoss() {
        RoverWire.State s = sample();
        RoverDriveWire.State d = new RoverDriveWire.State();
        d.phase = RoverDriveWire.PHASE_WAITING;
        d.waitS = 30;
        d.leftS = 21;
        s.extras.put(RoverDriveWire.EXTRA_ID, d.encode());
        return s;
    }

    static RoverWire.State sampleHealth() {
        RoverWire.State s = sample();
        s.piTempC = 52;
        s.extras.put(RoverParkWire.EXTRA_HEALTH, new RoverParkWire.Health(0, 9000, 10, 900, 100).encode());
        return s;
    }
}
