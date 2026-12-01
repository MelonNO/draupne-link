package de.droiddrone.pc.gui;

import de.droiddrone.common.FleetProtocol;
import de.droiddrone.pc.Names;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Q-2 (2026-11-25, the pilot): a drone its pilot left on purpose in the air shows UNATTENDED on the map while its phone
 * holds it - and SENT HOME once its phone sent it home (10 minutes, or the low battery warning). Before, its line said
 * ARMED - NO PILOT, as for any armed drone nobody flies.
 */
class UnattendedOnMapTest {
    private static Names.Position at(Boolean armed, boolean flown, int flags) {
        return new Names.Position(true, 59.9, 10.7, 1, armed, flown, "", 0, Double.NaN, 5, flags);
    }

    @Test
    void theMapSaysUnattendedWhileItsPhoneHoldsIt() {
        assertEquals("UNATTENDED", MainWindow.activeDoing(at(true, false, FleetProtocol.Flight.UNATTENDED), null));
        assertEquals("UNATTENDED - SENT HOME (RTL)",
                MainWindow.activeDoing(at(true, false, FleetProtocol.Flight.UNATTENDED | FleetProtocol.Flight.SENT_HOME), null));
        assertEquals("ARMED - NO PILOT", MainWindow.activeDoing(at(true, false, 0), null), "an older phone, or a link lost without a word");
        assertEquals("ARMED - FLOWN BY PCALPHA", MainWindow.activeDoing(at(true, true, FleetProtocol.Flight.UNATTENDED), "PCALPHA"),
                "flown again: attended");
        assertEquals("IDLE", MainWindow.activeDoing(at(false, false, FleetProtocol.Flight.UNATTENDED), null), "landed and disarmed");
    }
}
