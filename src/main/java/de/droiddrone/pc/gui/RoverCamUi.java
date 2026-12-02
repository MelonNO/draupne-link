package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverUiPart;
import de.droiddrone.pc.rover.cam.RoverCamControl;
import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.rover.RoverWire;

import java.awt.Color;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.Ellipse2D;
import java.awt.geom.RoundRectangle2D;
import java.util.List;
import java.util.Locale;

/**
 * The rover camera's part of the screen (round 3; the camera row under the video went; round 4: no pad menu) - its OSD
 * lights in the style of the rover's others (a dark tile, the
 * size of the gear's): REC with its time while the camera says it records, NO CARD when it says so, a short FOCUS
 * after the right-stick click (round 5; the PHOTO flash went with PHOTO), the zoom, and the newest bad answer in words
 * for 4 s.
 * Upper left, out of the picture's middle; scaled with it. Joined through RoverUiPart (META-INF/services).
 */
public final class RoverCamUi implements RoverUiPart {
    public RoverCamUi() {
    }

    static final String SECTION = "CAMERA";

    // ------------------------------------------------------------------ the movable OSD elements (round 3)

    /**
     * The pilot's three dials (yaw, pitch, roll) and the camera's lights (REC, FOCUS, zoom and the newest bad answer, one
     * element), each movable, sized and hidden in SETTINGS > OSD.
     */
    @Override
    public List<de.droiddrone.pc.rover.RoverOsdElement> osdElements() {
        List<de.droiddrone.pc.rover.RoverOsdElement> l = new java.util.ArrayList<>(RoverInstruments.elements());
        l.add(LIGHTS);
        l.add(RoverCrosshair.ELEMENT); // round 4: the crosshair
        return l;
    }

    /** The lights' row: a tile's height is 0.8 of the rover lights' unit; room for REC, FOCUS and the zoom across. */
    static final double LIGHTS_ASPECT = 9.0;
    static final String LIGHTS_KEY = "roverCamLights";
    /** Round 4: the row's top, under the base OSD's battery (fraction of the height). */
    static final double LIGHTS_TOP = 0.17;

    /** Today's place exactly: from the upper left, the rover lights' row height (unit() px, 18..56). */
    static java.awt.geom.Rectangle2D lightsStandardBox(Rectangle picture) {
        float u = unit(picture), h = u * 0.8f;
        // round 4 (G, the composite over the base OSD): under the base OSD's battery (to 0.16 of the height)
        return new java.awt.geom.Rectangle2D.Double(picture.x + picture.width * 0.03, picture.y + picture.height * LIGHTS_TOP + u * 0.1, h * LIGHTS_ASPECT, h);
    }

    static final de.droiddrone.pc.rover.RoverOsdElement LIGHTS = new de.droiddrone.pc.rover.RoverOsdElement(LIGHTS_KEY,
            "Rover: camera lights", "REC with its time, FOCUS after the right-stick click, the zoom, and the camera's newest bad answer.",
            true, 0.03, LIGHTS_TOP + 0.1 / 13 * 1.0, 0.8 / 13, LIGHTS_ASPECT, true, RoverCamUi::lightsStandardBox, RoverCamUi::paintLightsElement);

    /** The lights' element: from the connection's camera (live) or a sample (the OSD editor). */
    static void paintLightsElement(Graphics2D g, java.awt.geom.Rectangle2D box, de.droiddrone.pc.rover.RoverOsdElement.Context c) {
        if (c.preview()) {
            RoverCamWire.State rec = new RoverCamWire.State();
            rec.flags = RoverCamWire.FLAG_REPORTED | RoverCamWire.FLAG_RECORDING;
            rec.recordS = 83;
            paintLightsAt(g, box, rec, true, null, 25);
            return;
        }
        RoverDriving d = c.driving();
        if (d == null) return;
        long now = d.drive().now();
        RoverWire.State fresh = d.drive().freshState(now);
        RoverCamWire.State cam = RoverCamControl.cam(fresh);
        RoverCamControl control = d.cam();
        control.onState(cam, now); // the answers follow the rover's state
        paintLightsAt(g, box, cam, control.focusing(now), control.answer(now), fresh == null ? 0 : fresh.zoomX10);
    }

    // ------------------------------------------------------------------ no pad menu (round 4)
    // The pad menu went (the pilot): REC WHEN ARMED and BACK WHEN REVERSING are in TOOLS > Rover settings (builder M,
    // through RoverCamControl's recordWhenArmed / backWhenReversing); LOOK FORWARD, LOOK BACK and FOCUS are pad buttons
    // (builder G's table: D-pad UP / DOWN, the right-stick click). Round 5: no PHOTO, no REC by hand.

    /** The camera's entry in the rover's fresh state, or null. */
    static RoverCamWire.State cam(RoverDriving d) {
        RoverWire.State s = d == null ? null : d.drive().freshState();
        return RoverCamControl.cam(s);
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
     * The lights from the upper left: REC (time) or NO CARD, then FOCUS; under them the newest bad answer.
     * @return what was drawn, for the tests
     */
    static List<String> paintLights(Graphics2D g0, Rectangle picture, RoverCamWire.State c, boolean focus, String answer) {
        return paintLights(g0, picture, c, focus, answer, 0);
    }

    /** As above, with the zoom as the rover reads it (zoomX10; shown while zoomed in, 1.0x and unknown not). */
    static List<String> paintLights(Graphics2D g0, Rectangle picture, RoverCamWire.State c, boolean focus, String answer,
                                    int zoomX10) {
        return paintLightsAt(g0, lightsStandardBox(picture), c, focus, answer, zoomX10);
    }

    /** The lights from the box's upper left, a tile as high as the box; the bad answer under them. */
    static List<String> paintLightsAt(Graphics2D g0, java.awt.geom.Rectangle2D box, RoverCamWire.State c, boolean focus,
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
            if (focus) { // round 5: the right-stick click's autofocus, for a moment
                x += tile(g, x, y, h, FOCUS, Theme.TEXT, null) + u * 0.25f;
                drawn.add(FOCUS);
            }
            if (zoomX10 >= 10) { // round 5: the zoom whenever the camera has said it, 1.0 x too, as "n.n x"
                String t = zoomWords(zoomX10);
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
    static final String FOCUS = "FOCUS";

    /** The zoom as the camera reports it: "1.0 x" .. "30.0 x" (round 5, the pilot's "n.n x"). */
    static String zoomWords(int zoomX10) {
        return String.format(Locale.ROOT, "%.1f x", zoomX10 / 10.0);
    }
    private static final int RED_DOT = 1;

    /** A dark tile h high: a mark (REC's red dot) and the words; returns its width. */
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
        }
        g.setColor(c);
        g.drawString(words, mx + markW, y + (h + fm.getAscent()) / 2 - fm.getDescent() / 2f);
        return w;
    }
}
