package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import com.MAVLink.common.msg_mission_item;
import com.MAVLink.common.msg_mission_item_int;
import de.droiddrone.common.MavTunnel;
import de.droiddrone.common.MissionBlock;
import de.droiddrone.common.MissionItem;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.testing.Waits;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A route item reaches the Pixhawk only when it is one a DRAUPNE rover route needs (an ALLOW list): waypoints, home,
 * a wait, a speed (capped), reverse, a jump. Anything else - DO_AUX_FUNCTION (it can arm, disarm or run a script's
 * function), relays, servos, NAV_SET_YAW_SPEED (its own speed), a fence - never, by both ways a route can come: the
 * MissionBlock (uploaded on the Pi) and the MAVLink tunnel (MISSION_ITEM_INT; the old MISSION_ITEM never passes).
 */
class RoverRouteItemsTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    static final int NAV_LOITER_TIME = 19, NAV_DELAY = 93, DO_JUMP = 177, DO_SET_REVERSE = 194, DO_AUX_FUNCTION = 218,
            DO_SET_RELAY = 181, DO_REPEAT_RELAY = 182, NAV_SET_YAW_SPEED = 213, DO_GRIPPER = 211, NAV_SCRIPT_TIME = 42702,
            DO_SET_SERVO = 183, NAV_LOITER_UNLIM = 17, FENCE_POLYGON_INCLUSION = 5001;
    @TempDir
    Path state;
    private FakeArduRover rover;
    private MissionFakeWire wire;
    private RoverPi pi;
    private RawPc pc;
    private int block = 1;

    @BeforeEach
    void up() throws Exception {
        Files.writeString(state.resolve(RoverLock.FILE), "unlocked");
        rover = new FakeArduRover();
        RoverPi.Options o = new RoverPi.Options();
        o.bind = LOOP;
        o.allowAnyNetwork = true;
        o.port = 0;
        o.key = "k";
        o.stateDir = state;
        o.outputs = null;
        wire = new MissionFakeWire(rover);
        pi = new RoverPi(o, wire).start();
        Waits.waitFor(() -> pi.fcLink().alive() && pi.sticks().mapKnown(), 5000, "the Pixhawk and its map");
        pc = new RawPc(new InetSocketAddress(LOOP, pi.link().localPort()), LOOP, "k");
        long end = FcLink.now() + 5000;
        while (!pi.link().roverAware() && FcLink.now() < end) {
            if (!pi.link().inSession()) pc.connect();
            Thread.sleep(60);
            pc.hello(RoverWire.VERSION);
            Thread.sleep(60);
        }
        assertTrue(pi.link().roverAware());
    }

    @AfterEach
    void down() {
        if (pc != null) pc.close();
        if (pi != null) pi.close();
        if (wire != null) wire.close();
    }

    private static MissionItem item(int seq, int command, float p1, float p2) {
        return new MissionItem(seq, MissionItem.FRAME_MISSION, command, true, p1, p2, 0, 0, 0, 0, 0);
    }

    /** A route of home, a waypoint and this item, as a MissionBlock: true when it reached the Pixhawk. */
    private boolean blockGoes(int command, float p1, float p2) throws Exception {
        List<MissionItem> items = new ArrayList<>(List.of(MissionItem.at(0, MissionItem.NAV_WAYPOINT, 60.0, 10.0, 0),
                MissionItem.at(1, MissionItem.NAV_WAYPOINT, 60.0001, 10.0001, 0), item(2, command, p1, p2)));
        int id = block++;
        wire.route.clear();
        for (byte[] part : MissionBlock.packets(id, 0, items)) pc.raw(part);
        long end = FcLink.now() + 1500;
        while (FcLink.now() < end && wire.route.size() < 3) Thread.sleep(20);
        return wire.route.size() == 3 && wire.route.get(2).command == command;
    }

    private void tunnel(byte[] frame) throws Exception {
        byte[] d = new byte[frame.length + 1];
        d[0] = MavTunnel.PACKET;
        System.arraycopy(frame, 0, d, 1, frame.length);
        pc.raw(d);
    }

    /** The item as a MISSION_ITEM_INT through the tunnel: true when the Pixhawk got it. */
    private boolean tunnelGoes(int command, int missionType) throws Exception {
        int before = rover.sent(73).size();
        tunnel(new msg_mission_item_int(0, 0, 0, 0, 0, 0, 0, 1, command, (short) 1, (short) 1, (short) 2, (short) 0, (short) 1,
                (short) missionType, 255, 190, true).pack().encodePacket());
        Thread.sleep(250);
        return rover.sent(73).size() > before;
    }

    @Test
    void onlyTheItemsARoverRouteNeedsByTheBlock() throws Exception {
        for (int c : new int[]{NAV_LOITER_TIME, NAV_DELAY, DO_JUMP, DO_SET_REVERSE, MissionItem.NAV_RETURN_TO_LAUNCH}) {
            assertTrue(blockGoes(c, 1, 0), "allowed: " + c);
        }
        assertTrue(blockGoes(MissionItem.DO_CHANGE_SPEED, 1, 1f), "a speed under the limit");
        for (int c : new int[]{DO_AUX_FUNCTION, DO_SET_RELAY, DO_REPEAT_RELAY, NAV_SET_YAW_SPEED, DO_GRIPPER, NAV_SCRIPT_TIME,
                DO_SET_SERVO, NAV_LOITER_UNLIM, MissionItem.NAV_LAND, MissionItem.NAV_TAKEOFF, 0, 65535}) {
            assertFalse(blockGoes(c, 1, 0), "refused: " + c);
        }
    }

    @Test
    void onlyTheItemsARoverRouteNeedsThroughTheTunnel() throws Exception {
        for (int c : new int[]{MissionItem.NAV_WAYPOINT, NAV_LOITER_TIME, NAV_DELAY, DO_JUMP, DO_SET_REVERSE, MissionItem.NAV_RETURN_TO_LAUNCH}) {
            assertTrue(tunnelGoes(c, 0), "allowed: " + c);
        }
        for (int c : new int[]{DO_AUX_FUNCTION, DO_SET_RELAY, DO_REPEAT_RELAY, NAV_SET_YAW_SPEED, DO_GRIPPER, NAV_SCRIPT_TIME,
                DO_SET_SERVO, NAV_LOITER_UNLIM}) {
            assertFalse(tunnelGoes(c, 0), "refused: " + c);
        }
        assertFalse(tunnelGoes(FENCE_POLYGON_INCLUSION, 1), "no fence on a rover");
        assertFalse(tunnelGoes(DO_AUX_FUNCTION, 2), "a rally list carries rally points only");
        // the old float MISSION_ITEM (39): never - MavTunnel's own filter drops it before the Pi's rule
        int before = rover.sent(39).size();
        tunnel(new msg_mission_item(0, 0, 0, 0, 0, 0, 0, 1, DO_AUX_FUNCTION, (short) 1, (short) 1, (short) 2, (short) 0, (short) 1,
                (short) 0, 255, 190, true).pack().encodePacket());
        tunnel(new msg_mission_item(0, 0, 0, 0, 60, 10, 0, 1, MissionItem.NAV_WAYPOINT, (short) 1, (short) 1, (short) 0, (short) 0,
                (short) 1, (short) 0, 255, 190, true).pack().encodePacket());
        Thread.sleep(300);
        assertEquals(before, rover.sent(39).size(), "MISSION_ITEM never reaches the Pixhawk");
        byte[] old = new msg_mission_item().pack().encodePacket();
        assertFalse(MavTunnel.toFc(old, 0, old.length), "MavTunnel's filter itself");
        assertEquals(RoverRules.MODE_MANUAL, rover.mode);
    }
}
