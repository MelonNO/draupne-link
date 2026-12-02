package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Round 4 (the pilot): a rover's OSD has no mAh/km and no video text at the bottom middle; a drone keeps both. */
class RoverOsdRound4Test {
    @Test
    void aRoverLosesMahPerKmAndTheVideoStatsADroneKeepsThem() {
        OsdLayout drone = OsdLayout.defaults();
        OsdLayout rover = OsdLayout.forGround(drone);
        for (OsdElement e : new OsdElement[]{OsdElement.EFFICIENCY, OsdElement.DEBUG}) {
            assertFalse(rover.isOn(e), e + " off for a rover");
            assertEquals(OsdLayout.defaults().isOn(e), drone.isOn(e), e + ": a drone's as it was");
        }
        // switched on by the pilot for a drone: still off for a rover
        OsdLayout droneOn = drone.with(OsdElement.DEBUG, new OsdLayout.Placement(true, OsdElement.DEBUG.defaultX, OsdElement.DEBUG.defaultY))
                .with(OsdElement.EFFICIENCY, new OsdLayout.Placement(true, OsdElement.EFFICIENCY.defaultX, OsdElement.EFFICIENCY.defaultY));
        assertTrue(droneOn.isOn(OsdElement.DEBUG) && droneOn.isOn(OsdElement.EFFICIENCY), "a drone shows them when on");
        assertFalse(OsdLayout.forGround(droneOn).isOn(OsdElement.DEBUG));
        assertFalse(OsdLayout.forGround(droneOn).isOn(OsdElement.EFFICIENCY));
    }
}
