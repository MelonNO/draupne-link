package de.droiddrone.pc.rover;

import de.droiddrone.rover.RoverWire;

import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** A made-up screen part joined the way every owner joins one (META-INF/services, test resources): PadMenuTest's. */
public final class TestUiPart implements RoverUiPart {
    static final AtomicInteger painted = new AtomicInteger();

    public TestUiPart() {
    }

    @Override
    public List<PadMenu.Item> menuItems(RoverDriving d) {
        return List.of(new PadMenu.Item() {
            @Override
            public String section() {
                return "TEST PART";
            }

            @Override
            public String label() {
                return "JOINED";
            }

            @Override
            public String value() {
                return "YES";
            }
        });
    }

    @Override
    public void paintOsd(Graphics2D g, Rectangle picture, RoverDriving d, RoverWire.State s) {
        painted.incrementAndGet();
    }
}
