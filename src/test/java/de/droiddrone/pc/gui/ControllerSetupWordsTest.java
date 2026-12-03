package de.droiddrone.pc.gui;

import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.rover.RoverDriving;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 10 (the pilot: "Remove the controller UI from the bottom of the main screen, create an item called 'set up the
 * controller'"): what SETUP > Set up the controller offers, what it locks and why (CALIBRATE's words of today), what a
 * choice stores (today's keys: the radio's name, the rover's AUTO / PAD / RADIO), and the one LINK-card line that keeps
 * what only the card said.
 */
class ControllerSetupWordsTest {
    static final Joystick.Info TX16S = new Joystick.Info(0, "TX16S Joystick", "guid-radio");
    static final Joystick.Info PAD = new Joystick.Info(1, "Xbox Controller", "guid-pad");

    @Test
    void autoFirstThenEveryControllerWindowsSeesByName() {
        List<ControllerSetupWords.Choice> c = ControllerSetupWords.choices(List.of(TX16S, PAD), PAD);
        assertEquals(3, c.size());
        assertEquals(ControllerSetupWords.AUTO, c.get(0).key());
        assertNull(c.get(0).device());
        assertEquals("TX16S Joystick", c.get(1).key());
        assertEquals(ControllerSetupWords.Kind.RADIO, c.get(1).kind());
        assertEquals(ControllerSetupWords.Kind.PAD, c.get(2).kind());
        assertFalse(c.get(1).inUse());
        assertTrue(c.get(2).inUse(), "the one read now");
        assertEquals("XBOX CONTROLLER - PAD - IN USE", c.get(2).label());
        assertEquals("TX16S JOYSTICK - RADIO", c.get(1).label());
        assertEquals("AUTO", c.get(0).label());
        assertEquals(List.of(ControllerSetupWords.AUTO), ControllerSetupWords.choices(List.of(), null).stream()
                .map(ControllerSetupWords.Choice::key).toList(), "nothing plugged in: AUTO alone");
    }

    @Test
    void theChoiceShownIsTheOneKept() {
        assertEquals(ControllerSetupWords.AUTO, ControllerSetupWords.chosenKey("TX16S Joystick", null), "rover.input never set: AUTO");
        assertEquals(ControllerSetupWords.AUTO, ControllerSetupWords.chosenKey("TX16S Joystick", "auto"));
        assertEquals("TX16S Joystick", ControllerSetupWords.chosenKey("TX16S Joystick", "RADIO"));
        assertEquals("Xbox Controller", ControllerSetupWords.chosenKey("Xbox Controller", "PAD"));
        assertEquals(ControllerSetupWords.AUTO, ControllerSetupWords.chosenKey("", "PAD"), "no name kept: AUTO");
    }

    @Test
    void aChoiceIsKeptUnderTodaysKeys() {
        List<Joystick.Info> seen = List.of(PAD, TX16S);
        List<ControllerSetupWords.Choice> c = ControllerSetupWords.choices(seen, null);
        ControllerSetupWords.Choice auto = c.get(0), pad = c.get(1), radio = c.get(2);
        assertEquals(Map.of(RoverDriving.PICK_KEY, "AUTO", MainWindow.JOYSTICK_KEY, "TX16S Joystick"), ControllerSetupWords.stores(auto, seen),
                "AUTO: the rover as today's rule, a drone the radio plugged in");
        assertEquals(TX16S, ControllerSetupWords.selects(auto, seen));
        assertEquals(Map.of(RoverDriving.PICK_KEY, "PAD", MainWindow.JOYSTICK_KEY, "Xbox Controller"), ControllerSetupWords.stores(pad, seen));
        assertEquals(PAD, ControllerSetupWords.selects(pad, seen));
        assertEquals(Map.of(RoverDriving.PICK_KEY, "RADIO", MainWindow.JOYSTICK_KEY, "TX16S Joystick"), ControllerSetupWords.stores(radio, seen));
        assertEquals(TX16S, ControllerSetupWords.selects(radio, seen));
        List<Joystick.Info> padOnly = List.of(PAD);
        ControllerSetupWords.Choice autoPadOnly = ControllerSetupWords.choices(padOnly, null).get(0);
        assertEquals(Map.of(RoverDriving.PICK_KEY, "AUTO"), ControllerSetupWords.stores(autoPadOnly, padOnly), "no radio: the radio's choice stays");
        assertNull(ControllerSetupWords.selects(autoPadOnly, padOnly));
        for (ControllerSetupWords.Choice x : c)
            assertEquals(RoverDriving.Pick.valueOf(ControllerSetupWords.stores(x, seen).get(RoverDriving.PICK_KEY)),
                    RoverDriving.Pick.parse(ControllerSetupWords.stores(x, seen).get(RoverDriving.PICK_KEY)), "read back as stored");
    }

    @Test
    void theChoiceIsLockedWhileConnectedAsTheCardsListWas() {
        assertNull(ControllerSetupWords.selectLock(false, "STOP"));
        assertEquals("Locked while connected: STANDBY MODE first", ControllerSetupWords.selectLock(true, "STANDBY MODE").reason());
    }

    @Test
    void calibrateForADroneIsLockedAsCalibrateWas() {
        assertNull(ControllerSetupWords.droneLock(false, "STOP", true));
        ControllerSetupWords.Lock linked = ControllerSetupWords.droneLock(true, "STANDBY MODE", true);
        assertEquals("CALIBRATE IS LOCKED", linked.title());
        assertEquals("Connected: STANDBY MODE first. No sticks may reach the drone while calibrating.", linked.reason());
        assertEquals("CALIBRATE IS LOCKED", ControllerSetupWords.droneLock(true, "STOP", false).title(), "connected first");
        ControllerSetupWords.Lock none = ControllerSetupWords.droneLock(false, "STOP", false);
        assertEquals("NO CONTROLLER", none.title());
        assertEquals("Plug the radio in by USB, choose 'USB Joystick (HID)' on it, then CALIBRATE again.", none.reason());
    }

    @Test
    void calibrateForARoverIsLockedAsCalibrateRoverWas() {
        assertNull(ControllerSetupWords.roverLock(false, false, false, true), "no link: this PC's controller");
        assertNull(ControllerSetupWords.roverLock(true, true, true, true), "a rover connected and known disarmed");
        ControllerSetupWords.Lock armed = ControllerSetupWords.roverLock(true, true, false, true);
        assertEquals("DISARM FIRST", armed.title());
        assertEquals("The rover is armed (or not heard): disarm it, then CALIBRATE FOR A ROVER.", armed.reason());
        ControllerSetupWords.Lock drone = ControllerSetupWords.roverLock(true, false, false, true);
        assertEquals("CALIBRATE IS LOCKED", drone.title());
        assertEquals(RoverCalibration.DRONE_NOT_ROVER, drone.reason());
        assertEquals("NO CONTROLLER", ControllerSetupWords.roverLock(false, false, false, false).title());
    }

    @Test
    void itsStateInPlainWords() {
        assertEquals("PLUGGED IN", ControllerSetupWords.plugged(true));
        assertEquals("NOT PLUGGED IN", ControllerSetupWords.plugged(false));
        assertEquals("DRONE: CALIBRATED", ControllerSetupWords.droneState(true, true));
        assertEquals("DRONE: NOT CALIBRATED", ControllerSetupWords.droneState(true, false));
        assertEquals("DRONE: MAPPING INVALID", ControllerSetupWords.droneState(false, false));
        assertEquals("ROVER: CALIBRATED", ControllerSetupWords.roverState(true));
        assertEquals("ROVER: NOT CALIBRATED", ControllerSetupWords.roverState(false));
    }

    @Test
    void calibratedForARoverByItsKind() {
        Map<String, String> s = new HashMap<>();
        assertFalse(ControllerSetupWords.roverCalibrated(PAD, s::get));
        assertFalse(ControllerSetupWords.roverCalibrated(TX16S, s::get));
        s.put(de.droiddrone.pc.rover.PadCalibrationWizard.KEY, "something learnt");
        assertTrue(ControllerSetupWords.roverCalibrated(PAD, s::get), "a pad: its calibration saved");
        assertFalse(ControllerSetupWords.roverCalibrated(TX16S, s::get), "a radio: its own controls, not the pad's");
        assertFalse(ControllerSetupWords.roverCalibrated(null, s::get));
        s.clear();
        s.put(de.droiddrone.pc.rover.PadLayout.key(PAD), "some layout");
        assertTrue(ControllerSetupWords.roverCalibrated(PAD, s::get), "a pad: its own layout kept (round 10's remap)");
        assertFalse(ControllerSetupWords.roverCalibrated(new Joystick.Info(2, "Xbox Controller", "another-pad"), s::get), "another pad: not this one's layout");
    }
}
