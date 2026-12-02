package de.droiddrone.pc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Rover round 3, the pilot's order of 2 Dec: the far end's word and the role's word, from one place. */
class WordsTest {
    @Test
    void theFarEndIsADeviceOnThePilotRolesScreensAndADroneElsewhere() {
        assertEquals("device", Words.far(true));
        assertEquals("drone", Words.far(false));
    }

    @Test
    void aRoverIsARoverInEveryRole() {
        assertEquals("rover", Words.far(true, true));
        assertEquals("rover", Words.far(false, true));
        assertEquals("device", Words.far(true, false));
        assertEquals("drone", Words.far(false, false));
        assertEquals("flight", Words.trip(false));
        assertEquals("drive", Words.trip(true));
        assertEquals("Drive", Words.capital(Words.trip(true)));
        assertEquals("Device", Words.capital(Words.far(true, false)));
    }

    @Test
    void aDroneKeepsEveryPilotWord() {
        assertEquals("PILOT MODE", Words.modeTitle(false));
        assertEquals("Pilot - fly the drone", Words.roleItem(false));
        assertEquals("PILOT UAV", Words.connectButton(false));
        assertEquals("pilot", Words.person(false));
        assertEquals("Pilot link", Words.linkName(false));
        assertEquals("PILOT", Words.role(false));
        String text = "MobileAlpha (PCAlpha) is already the pilot. PILOT UAV brings it back; the pilot link opens.";
        assertSame(text, Words.forVehicle(text, false), "a drone's text is the very same");
    }

    @Test
    void aRoverIsControlledByADriver() {
        assertEquals("CONTROL MODE", Words.modeTitle(true));
        assertEquals("Control - drive the rover", Words.roleItem(true));
        assertEquals("CONTROL ROVER", Words.connectButton(true));
        assertEquals("driver", Words.person(true));
        assertEquals("Control link", Words.linkName(true));
        assertEquals("CONTROL", Words.role(true));
    }

    @Test
    void aDronesTextReadsInARoversWords() {
        assertEquals("CONTROL ROVER", Words.forVehicle("PILOT UAV", true));
        assertEquals("CONTROL MODE", Words.forVehicle("PILOT MODE", true));
        assertEquals("Control link lost", Words.forVehicle("Pilot link lost", true));
        assertEquals("ARMED - NO DRIVER", Words.forVehicle("ARMED - NO PILOT", true));
        assertEquals("ANOTHER PC IS IN CONTROL - YOUR STICKS NOT SENT", Words.forVehicle("ANOTHER PC IS PILOT - YOUR STICKS NOT SENT", true));
        assertEquals("RoverAlpha (PCBravo) is already in control.", Words.forVehicle("RoverAlpha (PCBravo) is already the pilot.", true));
        assertEquals("Connected: DISCONNECT first, then CONTROL ROVER on RoverAlpha.",
                Words.forVehicle("Connected: DISCONNECT first, then PILOT UAV on RoverAlpha.", true));
        assertEquals("The driver stopped it.", Words.forVehicle("The pilot stopped it.", true));
        assertEquals("Control - drive the rover", Words.forVehicle(Words.roleItem(false), true));
        assertEquals("YOU ARE NOT IN CONTROL: PCBravo is in control. This PC is a spectator - sticks not sent.",
                Words.forVehicle("YOU ARE NOT FLYING: PCBravo is the pilot. This PC is a spectator - sticks not sent.", true));
        assertEquals("Not in control - another PC drives it", Words.forVehicle("Not flying - another PC is the pilot", true));
        assertEquals("To drive: the other PC disconnects, then DISCONNECT, then CONTROL ROVER here.",
                Words.forVehicle("To fly: the other PC disconnects, then STANDBY MODE, then PILOT UAV here.", true));
    }

    @Test
    void arduPilotAndTheAutopilotAreNoPilots() {
        assertEquals("ArduPilot refused: the driver must wait", Words.forVehicle("ArduPilot refused: the pilot must wait", true));
        assertEquals("AUTOPILOT", Words.forVehicle("AUTOPILOT", true));
        assertEquals("Autopilot: hold. ArduPilot", Words.forVehicle("Autopilot: hold. ArduPilot", true));
        assertEquals("pilots", Words.forVehicle("pilots", true), "a word of its own only");
        assertNull(Words.forVehicle(null, true));
    }
}
