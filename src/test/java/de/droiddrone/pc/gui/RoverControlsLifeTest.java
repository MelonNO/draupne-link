package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;

import static org.junit.jupiter.api.Assertions.*;

/** Review R4-6: CONTROLS never outlives its connection, and is never reused for another. Never shown. */
class RoverControlsLifeTest {
    @Test
    void closedWithItsConnectionAndNewForTheNext() throws Exception {
        RoverControlsDialogTest one = new RoverControlsDialogTest(), two = new RoverControlsDialogTest();
        one.driving.drive().onRoverState(RoverControlsDialogTest.disarmed());
        SwingUtilities.invokeAndWait(() -> {
            RoverPanel p = new RoverPanel();
            p.follow(one.driving);
            RoverControlsDialog d = p.dialogFor(one.driving);
            assertSame(d, p.dialogFor(one.driving), "the same connection: the same dialog");
            d.startLearning();
            assertTrue(one.driving.learning());
            p.follow(two.driving); // another connection
            assertFalse(d.isDisplayable(), "the old connection's dialog closed");
            assertFalse(one.driving.learning(), "its learning ended");
            RoverControlsDialog d2 = p.dialogFor(two.driving);
            assertNotSame(d, d2);
            assertSame(two.driving, d2.driving());
            p.follow(null); // disconnected
            assertFalse(d2.isDisplayable());
        });
    }
}
