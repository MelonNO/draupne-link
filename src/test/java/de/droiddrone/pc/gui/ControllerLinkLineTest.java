package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 10 (the coordinator's decision, told to the pilot): with the controller card gone, what only the card said and
 * matters for flying or driving is ONE short line in the LINK card - no controller, a drone's mapping invalid or not
 * calibrated; and while the OSD is switched off (F2), the drone's warnings the OSD would show (RC OFF, ARMING BLOCKED,
 * ARM SWITCH NOT READ), so none is lost. Nothing wrong: no line.
 */
class ControllerLinkLineTest {
    /** A drone, its radio plugged in and calibrated, not connected, the OSD on. */
    private static ControllerSetupWords.LinkState fine() {
        return new ControllerSetupWords.LinkState(false, true, false, true, true, false, true, null, null, false, false);
    }

    private static String text(ControllerSetupWords.LinkState s) {
        ControllerSetupWords.Line l = ControllerSetupWords.linkLine(s);
        return l == null ? null : l.text();
    }

    @Test
    void nothingWrongNoLine() {
        assertNull(ControllerSetupWords.linkLine(fine()));
        assertNull(ControllerSetupWords.linkLine(fine().connected(true, null, null, false, false)), "connected, sticks live");
        assertNull(ControllerSetupWords.linkLine(fine().rover(true)), "a rover with a controller");
    }

    @Test
    void noControllerByTheVehiclesKind() {
        ControllerSetupWords.LinkState none = fine().controller(false);
        assertEquals("NO CONTROLLER - PLUG IN THE RADIO (USB)", text(none));
        assertEquals(Theme.BAD, ControllerSetupWords.linkLine(none).colour());
        assertEquals("NO CONTROLLER - PLUG IN THE PAD OR RADIO", text(none.rover(true)));
        assertEquals("NO CONTROLLER - PLUG IN THE RADIO (USB)", text(none.connected(true, "NO RADIO", null, false, false)),
                "connected too (the OSD says RC OFF - NO RADIO)");
        assertNull(text(none.otherDrives(true)), "the keys drive (a rover's KEYS, DEMO's keys)");
    }

    @Test
    void aDronesCalibrationAndMapping() {
        assertEquals("MAPPING INVALID - SET UP THE CONTROLLER", text(fine().mapping(false, false)));
        assertEquals(Theme.BAD, ControllerSetupWords.linkLine(fine().mapping(false, false)).colour());
        assertEquals("NOT CALIBRATED - SET UP THE CONTROLLER", text(fine().mapping(true, false)));
        assertEquals(Theme.WARN, ControllerSetupWords.linkLine(fine().mapping(true, false)).colour());
        assertNull(text(fine().mapping(true, false).rover(true)), "a rover drives with the pad's own layout");
    }

    @Test
    void withTheOsdOnItsWarningsStayThere() {
        ControllerSetupWords.LinkState s = fine().connected(true, "THROTTLE DOWN", "RXLOSS ARMSWITCH", true, false);
        assertNull(text(s), "the OSD says RC OFF, ARMING BLOCKED and ARM SWITCH NOT READ");
    }

    /** The test bench's warnings of the card, every one reachable with the OSD off. */
    @Test
    void withTheOsdOffADronesWarningsAllStillReachable() {
        ControllerSetupWords.LinkState off = fine().osd(false);
        assertEquals(OsdRenderer.rcOffText("ARM SWITCH OFF"), text(off.connected(true, "ARM SWITCH OFF", null, false, false)));
        assertEquals("RC OFF - TURN ARM OFF", text(off.connected(true, "ARM SWITCH OFF", null, false, false)));
        assertEquals("ARMING BLOCKED: RXLOSS ARMSWITCH", text(off.connected(true, null, "RXLOSS ARMSWITCH", false, false)));
        assertEquals("ARM SWITCH NOT READ - RUN DRONE SETUP", text(off.connected(true, null, null, true, false)));
        assertNull(text(off.connected(true, null, "RXLOSS", true, true)), "armed: neither (the OSD's own rule)");
        assertEquals("RC OFF - THROTTLE DOWN", text(off.connected(true, "THROTTLE DOWN", null, false, true)), "armed, sticks off: said");
        assertNull(text(off), "not connected: nothing of the FC to say");
        assertEquals("RC OFF - THROTTLE DOWN", text(off.rover(true).connected(true, "THROTTLE DOWN", null, false, false)),
                "a rover's sticks waiting, the OSD off");
        assertNull(text(off.rover(true).connected(true, null, "RXLOSS", true, false)), "a rover: no drone's arming words");
        for (ControllerSetupWords.LinkState x : new ControllerSetupWords.LinkState[]{off.connected(true, "THROTTLE DOWN", null, false, false),
                off.connected(true, null, "RXLOSS", false, false), off.connected(true, null, null, true, false)}) {
            assertEquals(Theme.WARN, ControllerSetupWords.linkLine(x).colour());
            String t = text(x);
            assertEquals(t.toUpperCase(java.util.Locale.ROOT), t, "capitals, as the OSD");
        }
    }
}
