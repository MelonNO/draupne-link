package de.droiddrone.pc.rover.setup;

import de.droiddrone.pc.setup.ardu.ArduFirmwareFlow;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * "Set up a new rover", step 5: the newest stable ArduRover for the board from firmware.ardupilot.org's manifest (a
 * made-up one here) - never Copter's for the same board, never a beta while a stable one is there, nothing for a board
 * the manifest lacks. The drones' pick is unchanged (the drones' own tests).
 */
class RoverFirmwarePickTest {
    static final String MANIFEST = """
            {"format-version": "1.0.0", "firmware": [
              {"board_id": 53, "vehicletype": "Copter", "format": "apj", "mav-firmware-version-type": "OFFICIAL",
               "url": "https://firmware.example/Copter/stable/Pixhawk6X/arducopter.apj"},
              {"board_id": 53, "vehicletype": "Rover", "format": "apj", "mav-firmware-version-type": "BETA",
               "url": "https://firmware.example/Rover/beta/Pixhawk6X/ardurover.apj"},
              {"board_id": 53, "vehicletype": "Rover", "format": "hex", "mav-firmware-version-type": "OFFICIAL",
               "url": "https://firmware.example/Rover/stable/Pixhawk6X/ardurover.hex"},
              {"board_id": 53, "vehicletype": "Rover", "format": "apj", "mav-firmware-version-type": "OFFICIAL",
               "url": "https://firmware.example/Rover/stable-4.7.2/Pixhawk6X/ardurover.apj"},
              {"board_id": 53, "vehicletype": "Rover", "format": "apj", "mav-firmware-version-type": "OFFICIAL",
               "url": "https://firmware.example/Rover/stable/Pixhawk6X/ardurover.apj"},
              {"board_id": 9, "vehicletype": "Rover", "format": "apj", "mav-firmware-version-type": "OFFICIAL",
               "url": "https://firmware.example/Rover/stable/fmuv3/ardurover.apj"}
            ]}""";

    @Test
    void theNewestStableArduRoverForTheBoard() {
        assertEquals("https://firmware.example/Rover/stable/Pixhawk6X/ardurover.apj", ArduFirmwareFlow.pick(MANIFEST, 53, ArduFirmwareFlow.VEHICLE_ROVER));
        assertEquals("https://firmware.example/Rover/stable/fmuv3/ardurover.apj", ArduFirmwareFlow.pick(MANIFEST, 9, "Rover"));
        assertNull(ArduFirmwareFlow.pick(MANIFEST, 1234, "Rover"), "a board the manifest lacks");
        assertEquals("https://firmware.example/Copter/stable/Pixhawk6X/arducopter.apj", ArduFirmwareFlow.pick(MANIFEST, 53, "Copter"));
    }
}
