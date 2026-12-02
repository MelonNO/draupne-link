package de.droiddrone.pc.rover;

import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.rover.RoverWire;

import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.Rectangle2D;
import java.util.function.Function;

/**
 * A movable OSD element of the rover's (round 3, the pilot: "make everything OSD elements so they all can be moved"): a
 * thing on a ground vehicle's video that SETTINGS > OSD lists, the driver drags, shows or hides and - if {@link #sized} -
 * makes small, normal or large, saved per PC as {@code osd.<key> = on|off,x,y[,size]} like the drone's elements. Never on
 * a drone's video. A {@link RoverUiPart} declares its elements ({@link RoverUiPart#osdElements()}); the OSD layout system
 * keeps where each is and calls its painter with its box there.
 *
 * <p>The place: x is the box's left edge, centre or right edge by the third of the picture it is in (as a drone
 * element's), y the box's top, both shares of the picture; the box is {@link #heightShare} of the picture's height,
 * {@link #aspect} times as wide as high, times the size (0.8, 1, 1.3). A {@link #standardBox} gives the box at the default
 * place exactly (a minimum size in pixels, say) - while the element stands there it is drawn just there. The box never
 * leaves the picture.
 *
 * @param key         the settings key's last part (unique; never one of the drone's)
 * @param title       its name in the OSD editor ("Rover: camera yaw")
 * @param help        one line about it
 * @param defaultOn   shown until the driver hides it
 * @param x           the default place across (see above)
 * @param y           the default place down: the box's top
 * @param heightShare the box's height, a share of the picture's (when no standard box says it)
 * @param aspect      width over height of the box, pixels
 * @param sized       small / normal / large offered
 * @param standardBox the box at the default place and size for a picture (null: from the shares)
 * @param painter     draws it into its box
 */
public record RoverOsdElement(String key, String title, String help, boolean defaultOn, double x, double y, double heightShare,
                              double aspect, boolean sized, Function<Rectangle, Rectangle2D> standardBox, Painter painter,
                              boolean hideable) {

    /** A hideable element (the driver may switch it off). */
    public RoverOsdElement(String key, String title, String help, boolean defaultOn, double x, double y, double heightShare,
                           double aspect, boolean sized, Function<Rectangle, Rectangle2D> standardBox, Painter painter) {
        this(key, title, help, defaultOn, x, y, heightShare, aspect, sized, standardBox, painter, true);
    }

    /**
     * Round 3 (G): a safety element - LOCKED and the hold ring, THROTTLE BLOCKED, the link-loss banner, refusals and
     * warnings: it can be MOVED, never switched off (always on whatever the editor or a saved line says).
     */
    public RoverOsdElement alwaysOn() {
        return new RoverOsdElement(key, title, help, true, x, y, heightShare, aspect, sized, standardBox, painter, false);
    }

    /** Draws an element into its box (window thread; quick; never throwing - one that throws is skipped for the frame). */
    public interface Painter {
        void paint(Graphics2D g, Rectangle2D box, Context c);
    }

    /**
     * What a painter has: the connection's driving (null in the OSD editor's preview), the rover's newest state (null:
     * none), the link's telemetry (null: none), the flight controller lost, the editor's preview (draw sample values),
     * now (monotonic ms), and the picture.
     */
    public record Context(RoverDriving driving, RoverWire.State state, FcTelemetry telemetry, boolean fcLost, boolean preview,
                          long nowMs, Rectangle picture) {}
}
