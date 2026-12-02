package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.PadMenu;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverUiPart;
import de.droiddrone.pc.rover.cam.RoverCamControl;
import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.rover.RoverWire;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.Ellipse2D;
import java.awt.geom.RoundRectangle2D;
import java.util.List;
import java.util.Locale;

/**
 * The rover camera's part of the screen (round 3; the camera row under the video went): its pad-menu items under CAMERA -
 * LOOK FORWARD, LOOK BACK, REC, REC WHEN ARMED, BACK WHEN REVERSING - and its OSD lights in the style of the rover's others (a dark tile, the
 * size of the gear's): REC with its time while the camera says it records, NO CARD when it says so, a short PHOTO
 * flash with the count after a photo (red when the camera said it failed), the zoom while zoomed in, and the newest bad
 * answer in words for 4 s.
 * Upper left, out of the picture's middle; scaled with it. Joined through RoverUiPart (META-INF/services).
 */
public final class RoverCamUi implements RoverUiPart {
    public RoverCamUi() {
    }

    static final String SECTION = "CAMERA";

    // ------------------------------------------------------------------ the movable OSD elements (round 3)

    /**
     * The pilot's three dials (yaw, pitch, roll) and the camera's lights (REC, PHOTO, zoom and the newest bad answer, one
     * element), each movable, sized and hidden in SETTINGS > OSD.
     */
    @Override
    public List<de.droiddrone.pc.rover.RoverOsdElement> osdElements() {
        List<de.droiddrone.pc.rover.RoverOsdElement> l = new java.util.ArrayList<>(RoverInstruments.elements());
        l.add(LIGHTS);
        l.add(RoverCrosshair.ELEMENT); // round 4: the crosshair
        return l;
    }

    /** The lights' row: a tile's height is 0.8 of the rover lights' unit; room for REC, PHOTO and the zoom across. */
    static final double LIGHTS_ASPECT = 9.0;
    static final String LIGHTS_KEY = "roverCamLights";

    /** Today's place exactly: from the upper left, the rover lights' row height (unit() px, 18..56). */
    static java.awt.geom.Rectangle2D lightsStandardBox(Rectangle picture) {
        float u = unit(picture), h = u * 0.8f;
        return new java.awt.geom.Rectangle2D.Double(picture.x + picture.width * 0.03, picture.y + picture.height * 0.06 + u * 0.1, h * LIGHTS_ASPECT, h);
    }

    static final de.droiddrone.pc.rover.RoverOsdElement LIGHTS = new de.droiddrone.pc.rover.RoverOsdElement(LIGHTS_KEY,
            "Rover: camera lights", "REC with its time, a PHOTO flash with the count, the zoom while zoomed in, and the camera's newest bad answer.",
            true, 0.03, 0.06 + 0.1 / 13 * 1.0, 0.8 / 13, LIGHTS_ASPECT, true, RoverCamUi::lightsStandardBox, RoverCamUi::paintLightsElement);

    /** The lights' element: from the connection's camera (live) or a sample (the OSD editor). */
    static void paintLightsElement(Graphics2D g, java.awt.geom.Rectangle2D box, de.droiddrone.pc.rover.RoverOsdElement.Context c) {
        if (c.preview()) {
            RoverCamWire.State rec = new RoverCamWire.State();
            rec.flags = RoverCamWire.FLAG_REPORTED | RoverCamWire.FLAG_RECORDING;
            rec.recordS = 83;
            paintLightsAt(g, box, rec, new RoverCamControl.Flash(true, 12), null, 25);
            return;
        }
        RoverDriving d = c.driving();
        if (d == null) return;
        long now = d.drive().now();
        RoverWire.State fresh = d.drive().freshState(now);
        RoverCamWire.State cam = RoverCamControl.cam(fresh);
        RoverCamControl control = d.cam();
        control.onState(cam, now); // the answers and the PHOTO flash follow the rover's state
        paintLightsAt(g, box, cam, control.photoFlash(now), control.answer(now), fresh == null ? 0 : fresh.zoomX10);
    }

    // ------------------------------------------------------------------ the pad menu

    @Override
    public List<PadMenu.Item> menuItems(RoverDriving d) {
        return List.of(new Look(d, false), new Look(d, true), new Rec(d),
                new Switch(d, "REC WHEN ARMED", RoverCamWire.FLAG_RECORD_WHEN_ARMED, RoverCamWire.SET_RECORD_WHEN_ARMED),
                new Switch(d, "BACK WHEN REVERSING", RoverCamWire.FLAG_BACK_WHEN_REVERSING, RoverCamWire.SET_BACK_WHEN_REVERSING));
    }

    /** The camera's entry in the rover's fresh state, or null. */
    static RoverCamWire.State cam(RoverDriving d) {
        RoverWire.State s = d == null ? null : d.drive().freshState();
        return RoverCamControl.cam(s);
    }

    /**
     * LOOK FORWARD / LOOK BACK from the menu (a driver with no pad stick click and no keys has no other way to them): A
     * turns the camera. LOOK BACK only on a mount that turns far enough (the rover's camera entry says it).
     */
    static final class Look implements PadMenu.Item {
        private final RoverDriving d;
        private final boolean back;

        Look(RoverDriving d, boolean back) {
            this.d = d;
            this.back = back;
        }

        @Override
        public String section() {
            return SECTION;
        }

        @Override
        public String label() {
            return back ? "LOOK BACK" : "LOOK FORWARD";
        }

        @Override
        public String value() {
            if (!back) return "";
            RoverCamWire.State c = cam(d);
            return c != null && !c.has(RoverCamWire.FLAG_LOOK_BACK_OK) && c.yawReachDeg > 0 ? "MOUNT " + c.yawReachDeg + "°" : "";
        }

        @Override
        public boolean enabled() {
            RoverWire.State s = d.drive().freshState();
            if (s == null || !(s.has(RoverWire.FLAG_GIMBAL) || s.has(RoverWire.FLAG_CAMERA))) return false;
            RoverCamWire.State c = RoverCamControl.cam(s);
            return !back || c != null && c.has(RoverCamWire.FLAG_LOOK_BACK_OK);
        }

        @Override
        public void act() {
            if (back) d.cam().lookBack();
            else d.drive().lookForward();
        }
    }

    /** REC: A starts or stops; its value the camera's own word ("01:23", OFF, NO CARD, ?). */
    static final class Rec implements PadMenu.Item {
        private final RoverDriving d;

        Rec(RoverDriving d) {
            this.d = d;
        }

        @Override
        public String section() {
            return SECTION;
        }

        @Override
        public String label() {
            return "REC";
        }

        @Override
        public String value() {
            if (d.cam().pending(RoverCamWire.SET_RECORD)) return "...";
            return recValue(cam(d));
        }

        @Override
        public boolean enabled() {
            RoverWire.State s = d.drive().freshState();
            return s != null && RoverCamControl.cam(s) != null && !s.has(RoverWire.FLAG_LOCKED); // the lock refuses it
        }

        @Override
        public void act() {
            d.cam().record(!RoverCamControl.recording(cam(d)));
        }
    }

    /** The REC line's value: "01:23" while recording, OFF, NO CARD, ? (the camera said nothing, or looks dead). */
    static String recValue(RoverCamWire.State c) {
        String w = RoverCamControl.recordingWords(c);
        if (w.startsWith("REC ") && !w.equals("REC ?")) return w.substring(4);
        if (w.equals("REC")) return "ON";
        if (w.equals("NOT RECORDING")) return "OFF";
        if (w.equals("REC ?")) return "?";
        return w; // NO CARD
    }

    /** A switch kept on the rover: ON / OFF as the rover says, "..." on its way; left off, right on, A the other. */
    static final class Switch implements PadMenu.Item {
        private final RoverDriving d;
        private final String label;
        private final int flag, item;

        Switch(RoverDriving d, String label, int flag, int item) {
            this.d = d;
            this.label = label;
            this.flag = flag;
            this.item = item;
        }

        @Override
        public String section() {
            return SECTION;
        }

        @Override
        public String label() {
            return label;
        }

        @Override
        public String value() {
            if (d.cam().pending(item)) return "...";
            RoverCamWire.State c = cam(d);
            return c == null ? "?" : c.has(flag) ? "ON" : "OFF";
        }

        @Override
        public boolean enabled() {
            return cam(d) != null;
        }

        @Override
        public boolean left() {
            set(false);
            return true;
        }

        @Override
        public boolean right() {
            set(true);
            return true;
        }

        @Override
        public void act() {
            RoverCamWire.State c = cam(d);
            set(c == null || !c.has(flag));
        }

        private void set(boolean on) {
            if (item == RoverCamWire.SET_RECORD_WHEN_ARMED) d.cam().recordWhenArmed(on);
            else d.cam().backWhenReversing(on);
        }
    }

    // ------------------------------------------------------------------ the OSD lights

    @Override
    public void paintOsd(Graphics2D g, Rectangle picture, RoverDriving d, RoverWire.State s) {
        // round 3: the lights are a movable OSD element now (LIGHTS): the layout system draws them where the driver put them
    }

    /** One light's size on this picture: the size of the rover's other lights (the gear's tile is 0.8 of it). */
    static float unit(Rectangle picture) {
        return Math.max(18f, Math.min(56f, picture.height / 13f));
    }

    /**
     * The lights from the upper left: REC (time) or NO CARD, then a PHOTO flash; under them the newest bad answer.
     * @return what was drawn, for the tests
     */
    static List<String> paintLights(Graphics2D g0, Rectangle picture, RoverCamWire.State c, RoverCamControl.Flash flash, String answer) {
        return paintLights(g0, picture, c, flash, answer, 0);
    }

    /** As above, with the zoom as the rover reads it (zoomX10; shown while zoomed in, 1.0x and unknown not). */
    static List<String> paintLights(Graphics2D g0, Rectangle picture, RoverCamWire.State c, RoverCamControl.Flash flash, String answer,
                                    int zoomX10) {
        return paintLightsAt(g0, lightsStandardBox(picture), c, flash, answer, zoomX10);
    }

    /** The lights from the box's upper left, a tile as high as the box; the bad answer under them. */
    static List<String> paintLightsAt(Graphics2D g0, java.awt.geom.Rectangle2D box, RoverCamWire.State c, RoverCamControl.Flash flash,
                                      String answer, int zoomX10) {
        List<String> drawn = new java.util.ArrayList<>();
        Graphics2D g = Theme.smooth((Graphics2D) g0.create());
        try {
            float h = (float) box.getHeight(), u = h / 0.8f;
            float x = (float) box.getX(), y = (float) box.getY();
            float left = x;
            boolean dead = c != null && c.has(RoverCamWire.FLAG_GIMBAL_FROZEN);
            if (RoverCamControl.recording(c)) {
                String t = c.recordS == RoverCamWire.UNKNOWN ? "REC" : String.format(Locale.ROOT, "REC %02d:%02d", c.recordS / 60, c.recordS % 60);
                x += tile(g, x, y, h, t, Theme.TEXT, RED_DOT) + u * 0.25f;
                drawn.add(t);
            } else if (c != null && !dead && c.has(RoverCamWire.FLAG_REPORTED) && c.has2(RoverCamWire.FLAG2_NO_CARD)) {
                x += tile(g, x, y, h, "NO CARD", AMBER, null) + u * 0.25f;
                drawn.add("NO CARD");
            }
            if (flash != null) {
                String t = flash.good() ? (flash.count() == RoverCamWire.UNKNOWN ? "PHOTO" : "PHOTO " + flash.count()) : "PHOTO !";
                x += tile(g, x, y, h, t, flash.good() ? Theme.TEXT : Theme.BAD, flash.good() ? CAMERA_GREEN : CAMERA_RED) + u * 0.25f;
                drawn.add(t);
            }
            if (zoomX10 > 10) { // the zoom (the old line under the picture said it; the instruments do not)
                String t = String.format(Locale.ROOT, "%.1fx", zoomX10 / 10.0);
                tile(g, x, y, h, t, Theme.TEXT, null);
                drawn.add(t);
            }
            if (answer != null && RoverCamControl.bad(answer)) {
                g.setFont(Theme.headingFont(Math.max(11f, h * 0.42f)));
                FontMetrics fm = g.getFontMetrics();
                float ax = left, ay = y + h + u * 0.2f;
                java.awt.Rectangle clip = g.getClipBounds();
                if (clip != null && ay + fm.getHeight() + 2 > clip.getMaxY()) ay = y - u * 0.2f - fm.getHeight() - 2; // at the bottom: over the tiles
                g.setColor(new Color(0, 0, 0, 150));
                g.fill(new RoundRectangle2D.Float(ax, ay, fm.stringWidth(answer) + h * 0.4f, fm.getHeight() + 2, 6, 6));
                g.setColor(Theme.BAD);
                g.drawString(answer, ax + h * 0.2f, ay + fm.getAscent() + 1);
                drawn.add(answer);
            }
        } finally {
            g.dispose();
        }
        return drawn;
    }

    static final Color AMBER = new Color(255, 176, 0), RED = new Color(0xff3b30);
    private static final int RED_DOT = 1, CAMERA_GREEN = 2, CAMERA_RED = 3;

    /** A dark tile h high: a mark (a red dot, a camera) and the words; returns its width. */
    private static float tile(Graphics2D g, float x, float y, float h, String words, Color c, Integer mark) {
        g.setFont(Theme.headingFont(h * 0.45f));
        FontMetrics fm = g.getFontMetrics();
        float markW = mark == null ? 0 : h * 0.62f;
        float w = h * 0.3f + markW + fm.stringWidth(words) + h * 0.3f;
        g.setColor(new Color(0, 0, 0, 140));
        g.fill(new RoundRectangle2D.Float(x, y, w, h, h * 0.25f, h * 0.25f));
        float mx = x + h * 0.3f, cy = y + h / 2;
        if (mark != null && mark == RED_DOT) {
            float r = h * 0.2f;
            g.setColor(RED);
            g.fill(new Ellipse2D.Float(mx, cy - r, 2 * r, 2 * r));
        } else if (mark != null) {
            g.setColor(mark == CAMERA_GREEN ? Theme.OK : Theme.BAD);
            g.setStroke(new BasicStroke(Math.max(1.2f, h * 0.06f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            float bw = h * 0.46f, bh = h * 0.32f;
            g.draw(new RoundRectangle2D.Float(mx, cy - bh / 2, bw, bh, h * 0.08f, h * 0.08f)); // the camera's body
            float lr = bh * 0.32f;
            g.draw(new Ellipse2D.Float(mx + bw / 2 - lr, cy - lr, 2 * lr, 2 * lr)); // its lens
            g.fill(new RoundRectangle2D.Float(mx + bw * 0.12f, cy - bh / 2 - h * 0.07f, bw * 0.28f, h * 0.08f, 2, 2)); // its top
        }
        g.setColor(c);
        g.drawString(words, mx + markW, y + (h + fm.getAscent()) / 2 - fm.getDescent() / 2f);
        return w;
    }
}
