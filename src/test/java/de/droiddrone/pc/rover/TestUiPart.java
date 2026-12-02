package de.droiddrone.pc.rover;

import de.droiddrone.rover.RoverWire;

import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.util.concurrent.atomic.AtomicInteger;

/** A made-up screen part joined the way every owner joins one (META-INF/services, test resources). */
public final class TestUiPart implements RoverUiPart {
    static final AtomicInteger painted = new AtomicInteger();

    public TestUiPart() {
    }

    @Override
    public void paintOsd(Graphics2D g, Rectangle picture, RoverDriving d, RoverWire.State s) {
        painted.incrementAndGet();
    }
}
