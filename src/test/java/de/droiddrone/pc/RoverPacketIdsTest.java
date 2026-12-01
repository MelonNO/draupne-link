package de.droiddrone.pc;

import de.droiddrone.common.UdpCommon;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover work (2026-12-01): the rover packets' codes (RoverWire 0x48 - 0x4A) share no code with any other packet on the
 * link's port (PacketIdsTest's list - PacketIds itself lives with the phone app and is not changed), and go unnumbered.
 * And a link with no session sends none of them.
 */
class RoverPacketIdsTest {
    @Test
    void theRoverCodesAreFreeAndUnnumbered() throws Exception {
        Map<String, Byte> codes = PacketIdsTest.pcCodes();
        for (byte id : new byte[]{RoverWire.ROVER_STATE, RoverWire.ROVER_AIM, RoverWire.ROVER_SET}) {
            assertFalse(codes.containsValue(id), "0x" + Integer.toHexString(id) + " is taken: " + codes);
            assertFalse(UdpCommon.isPacketNumbered(id));
        }
    }

    @Test
    void noSessionNoRoverPackets() throws Exception {
        ControlLink l = new RcSessionTest.NoLink().link;
        l.setRoverNamed(true);
        assertFalse(l.sendRover(RoverWire.ROVER_SET, new RoverWire.Set(1, RoverWire.SET_HELLO, RoverWire.VERSION).encode()));
        assertFalse(l.sendRover(RoverWire.ROVER_STATE, new byte[30]), "only AIM and SET go to the rover");
        assertFalse(l.roverHelloAnswered());
        assertFalse(l.isGroundVehicle(), "a rover's name, its FC not known yet: not counted as driving");
        assertNull(l.getRoverState());
    }
}
