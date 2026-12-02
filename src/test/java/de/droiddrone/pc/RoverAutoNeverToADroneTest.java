package de.droiddrone.pc;

import de.droiddrone.common.FcCommand;
import de.droiddrone.common.MissionBlock;
import de.droiddrone.common.MissionItem;
import de.droiddrone.common.MissionUpload;
import de.droiddrone.pc.air.virt.VirtualFleetPhone;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.util.List;

import static de.droiddrone.testing.Waits.waitFor;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover round 2: the self-driving controls' three new ways out of ControlLink (sendRoverAuto, sendRoverTunnel,
 * sendRoverMissionBlock) never send to a drone - its link (a virtual ArduPilot drone's phone on loopback) refuses each,
 * while the drone's own ways (sendFcCommand, sendMissionBlock) work as before.
 */
class RoverAutoNeverToADroneTest {
    private VirtualFleetPhone phone;
    private ControlLink link;

    @AfterEach
    void down() {
        if (link != null) link.close();
        if (phone != null) phone.close();
    }

    @Test
    void aDronesLinkTakesNoneOfTheRoversWays() throws Exception {
        PcConfig config = PcConfig.defaults();
        phone = new VirtualFleetPhone("Virt", 60.0, 10.0, 0, 0, 0, 60, config.getKey());
        link = new ControlLink(config, InetAddress.getLoopbackAddress(), phone.address().getPort(), 0);
        link.start();
        waitFor(() -> link.isConnected() && link.getFcInfo() != null
                && link.getTelemetry().getPhonePcBuild() >= ControlLink.FC_COMMAND_MIN_PC_BUILD, 15_000, "the drone's session up");
        assertFalse(link.isGroundVehicle());
        assertFalse(link.sendRoverAuto(FcCommand.mode(de.droiddrone.rover.RoverRules.MODE_GUIDED)), "a rover's GUIDED number to a drone");
        assertFalse(link.sendRoverAuto(FcCommand.simple(FcCommand.MISSION_START)));
        com.MAVLink.common.msg_command_int reposition = new com.MAVLink.common.msg_command_int(-1, 1, 0, 0, 600_001_000, 100_000_000, 0,
                192, (short) 1, (short) 1, (short) 6, (short) 0, (short) 0, 255, 190, true);
        assertFalse(link.sendRoverTunnel(reposition.pack().encodePacket()));
        List<MissionItem> items = List.of(MissionItem.at(0, MissionItem.NAV_WAYPOINT, 60.0, 10.0, 0),
                MissionItem.at(1, MissionItem.NAV_WAYPOINT, 60.001, 10.0, 50));
        for (byte[] p : MissionBlock.packets(9, MissionUpload.TYPE_MISSION, items)) assertFalse(link.sendRoverMissionBlock(p));
        // the drone's own ways, as before
        assertTrue(link.sendFcCommand(FcCommand.mode(ArduModes.LOITER)));
        for (byte[] p : MissionBlock.packets(10, MissionUpload.TYPE_MISSION, items)) assertTrue(link.sendMissionBlock(p));
    }
}
