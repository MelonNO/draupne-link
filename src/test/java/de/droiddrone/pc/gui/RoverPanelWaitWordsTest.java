package de.droiddrone.pc.gui;

import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;

import static org.junit.jupiter.api.Assertions.*;

/** DRIVE BACK's wait in seconds reads "30 s", not "30 S" (the button style capitalises plain text). Offscreen. */
class RoverPanelWaitWordsTest {
    @Test
    void secondsInLowerCase() throws Exception {
        RoverPanelSettingsTest t = new RoverPanelSettingsTest();
        SwingUtilities.invokeAndWait(() -> {
            RoverPanel p = new RoverPanel();
            RoverDriveWire.State d = new RoverDriveWire.State();
            d.waitS = 30;
            RoverWire.State s = RoverPanelSettingsTest.state(d);
            t.driving.drive().onRoverState(s);
            p.follow(t.driving);
            assertEquals("DRIVE BACK: 30 s", p.driveBackText());
            assertTrue(p.driveBackButtonText().contains("DRIVE BACK: 30 s"), p.driveBackButtonText());
            d.waitS = 120;
            t.driving.drive().onRoverState(RoverPanelSettingsTest.state(d));
            p.follow(t.driving);
            assertEquals("DRIVE BACK: 2 min", p.driveBackText());
            d.waitS = RoverDriveWire.WAIT_NEVER;
            t.driving.drive().onRoverState(RoverPanelSettingsTest.state(d));
            p.follow(t.driving);
            assertEquals("DRIVE BACK: OFF", p.driveBackText());
        });
    }
}
