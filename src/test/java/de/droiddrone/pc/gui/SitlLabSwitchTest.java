package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** TOOLS > SITL lab (2026-11-24): what the lab's output says, and never in an installed app. */
class SitlLabSwitchTest {
    @Test
    void theLabsOutputIsReadForReadyOrWhyNot() {
        assertNull(SitlLabSwitch.said("SITL lab: 6 phone drones ...\nPreparing the lab's Android device ..."));
        assertTrue(SitlLabSwitch.said("SITL drones up\nReady. Start DRAUPNE Link as usual").startsWith("SITL lab ready"));
        assertEquals("SITL lab: did not start: java.lang.NoClassDefFoundError: X",
                SitlLabSwitch.said("x\nThe lab did not start: java.lang.NoClassDefFoundError: X"));
    }

    @Test
    void onlyInABuildFromTheSourceTree() {
        // tests run from the repository as "dev": the script is there; an installed app has a version and no script
        assertEquals("dev".equals(de.droiddrone.pc.AppInfo.version()) && SitlLabSwitch.script() != null, SitlLabSwitch.available());
    }

    @Test
    void stoppingOnlyTouchesTheLabsOwnProcesses() {
        assertTrue(SitlLabSwitch.KILL.contains("-ge 60"), "SITL instances 60 and up only (tests use lower ones)");
        assertTrue(SitlLabSwitch.KILL.contains("draupne-lab"), "the lab's own emulators");
        assertTrue(SitlLabSwitch.KILL.contains("sitl-lab"), "the lab's own Java, by its settings file");
        assertFalse(SitlLabSwitch.KILL.contains("'SitlLab'"), "never any Java whose command line names SitlLab (a test run)");
    }
}
