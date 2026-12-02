package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 4, the pilot's order: "Fleet demo, demo, SITL Lab, BTR scenario, Virtual fleet, RC check and hardware video
 * encoding can all be put hidden in a new tab called developer this is only shown when developer tab is enbled, and this
 * can only be enabled once advanced is enebled."
 */
class DeveloperMenuTest {
    @Test
    void theDeveloperMenuIsOnOnlyWithAdvanced() {
        assertTrue(MainWindow.developerOn(true, "true"));
        assertFalse(MainWindow.developerOn(false, "true"), "Advanced off: never, whatever the file says");
        assertFalse(MainWindow.developerOn(true, null), "off by default");
        assertFalse(MainWindow.developerOn(true, "false"));
        assertEquals("developerMenu", MainWindow.DEVELOPER_KEY);
    }

    @Test
    void developerIsShownWhileOnOrWhileADemoOrTheLabRuns() {
        assertTrue(MainWindow.developerShown(true, false, false));
        assertFalse(MainWindow.developerShown(false, false, false), "hidden by default");
        assertTrue(MainWindow.developerShown(false, true, false), "a demo running can always be ended (End demo is there)");
        assertTrue(MainWindow.developerShown(false, false, true), "the SITL lab running can always be stopped");
    }
}
