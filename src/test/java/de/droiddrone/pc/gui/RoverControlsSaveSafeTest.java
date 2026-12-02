package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.RadioControls;
import de.droiddrone.pc.rover.RoverSettings;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;

import static org.junit.jupiter.api.Assertions.*;

/** Review R4-4: CONTROLS' SAVE only with the radio at rest as learnt - ARM reading OFF, the throttle at STOP. Never shown. */
class RoverControlsSaveSafeTest {
    @Test
    void saveOnlyWithArmOffAndTheThrottleCentred() throws Exception {
        RoverControlsDialogTest t = new RoverControlsDialogTest();
        RoverSettings settings = RoverSettings.inMemory();
        settings.radio(RadioControls.parse("steer=a0+;throttle=a2+;arm=a4+"));
        t.driving.settings(settings);
        t.driving.drive().onRoverState(RoverControlsDialogTest.disarmed());
        SwingUtilities.invokeAndWait(() -> {
            RoverControlsDialog d = new RoverControlsDialog(null, t.driving);
            try {
                t.axes[2] = 0;
                t.axes[4] = 1f; // ARM reads ARMED
                t.radio(d);
                assertFalse(d.saveEnabled());
                assertEquals("now ARMED", d.rowNow(2));
                t.axes[4] = -1f;
                t.axes[2] = 0.5f; // throttle up
                t.radio(d);
                assertFalse(d.saveEnabled(), "throttle not at the centre");
                assertEquals("now FORWARD", d.rowNow(1));
                t.axes[2] = 0f;
                t.radio(d);
                assertTrue(d.saveEnabled());
                assertEquals("now OFF", d.rowNow(2));
            } finally {
                d.dispose();
            }
        });
    }
}
