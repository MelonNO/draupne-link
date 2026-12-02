package de.droiddrone.pc.rover;

import de.droiddrone.rover.RoverWire;

import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.util.List;
import java.util.ServiceLoader;

/**
 * A part of the rover's screen built apart from the window (round 3): its pad-menu items and its OSD painter, joined
 * without a line in MainWindow or VideoView. Joining takes two lines: the part's class {@code implements RoverUiPart}
 * (public, with a public no-argument constructor), and its name on one line of
 * {@code src/main/resources/META-INF/services/de.droiddrone.pc.rover.RoverUiPart}. Found once (ServiceLoader).
 */
public interface RoverUiPart {
    /** This part's pad-menu items for this connection (asked once, when the connection's driving is made). */
    default List<PadMenu.Item> menuItems(RoverDriving d) {
        return List.of();
    }

    /**
     * Draws this part's OSD over the picture (window thread, each frame; quick, never throwing - a part that throws is
     * skipped for that frame). Out of the picture's centre; scaled with it.
     * @param s the rover's newest state (null: none yet)
     */
    default void paintOsd(Graphics2D g, Rectangle picture, RoverDriving d, RoverWire.State s) {
    }

    /**
     * This part's movable OSD elements (round 3): each one listed, dragged, shown / hidden and sized in SETTINGS > OSD and
     * saved per PC like a drone's; the layout system draws it where the driver put it. Asked once. An element drawn here
     * is not drawn again in {@link #paintOsd}.
     */
    default List<RoverOsdElement> osdElements() {
        return List.of();
    }

    /** Every part on the class path, found once. */
    static List<RoverUiPart> all() {
        return Parts.ALL;
    }

    final class Parts {
        private Parts() {}

        static final List<RoverUiPart> ALL = load();

        private static List<RoverUiPart> load() {
            List<RoverUiPart> l = new java.util.ArrayList<>();
            try {
                for (RoverUiPart p : ServiceLoader.load(RoverUiPart.class)) l.add(p);
            } catch (java.util.ServiceConfigurationError e) {
                System.err.println("RoverUiPart: " + e.getMessage()); // a broken entry: the rest still join
            }
            return List.copyOf(l);
        }
    }
}
