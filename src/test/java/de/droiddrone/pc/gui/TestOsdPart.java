package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.RoverOsdElement;
import de.droiddrone.pc.rover.RoverUiPart;

import java.awt.Rectangle;
import java.awt.geom.Rectangle2D;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** A made-up rover screen part with two movable OSD elements, for the hooks' tests (joined in the test resources). */
public final class TestOsdPart implements RoverUiPart {
    static final AtomicInteger painted = new AtomicInteger();
    static volatile Rectangle2D lastBox;
    static volatile RoverOsdElement.Context lastContext;

    public TestOsdPart() {
    }

    static final RoverOsdElement DIAL = new RoverOsdElement("testDial", "Test: dial", "A made-up dial.", true, 0.9, 0.1, 0.2, 1.0, true,
            null, (g, box, c) -> {
                painted.incrementAndGet();
                lastBox = box;
                lastContext = c;
            });
    /** With a standard box of its own at the default place (a minimum size in pixels). */
    static final RoverOsdElement TILE = new RoverOsdElement("testTile", "Test: tile", "A made-up tile.", false, 0.05, 0.05, 0.1, 3.0, false,
            (Rectangle p) -> new Rectangle2D.Double(p.x + 10, p.y + 10, 300, 100), (g, box, c) -> painted.incrementAndGet());
    /** A drone's key: left out. */
    static final RoverOsdElement CLASH = new RoverOsdElement("battery", "Test: clash", "", true, 0.5, 0.5, 0.1, 1, false, null,
            (g, box, c) -> painted.incrementAndGet());

    @Override
    public List<RoverOsdElement> osdElements() {
        return List.of(DIAL, TILE, CLASH);
    }
}
