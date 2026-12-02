package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import com.MAVLink.common.msg_command_long;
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
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A negative or non-finite speed never reaches the Pixhawk (ArduRover drives a negative DO_CHANGE_SPEED in REVERSE, its
 * size uncapped - builder I): refused in a route item (the MissionBlock and the tunnel's MISSION_ITEM_INT) and in the
 * tunnel's DO_CHANGE_SPEED. Reverse is asked only by DO_SET_REVERSE.
 */
class RoverNegativeSpeedTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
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
        rover.mode = RoverRules.MODE_GUIDED;
        rover.armed = true;
        wire = new MissionFakeWire(rover);
        wire.gps = true;
        RoverPi.Options o = new RoverPi.Options();
        o.bind = LOOP;
        o.allowAnyNetwork = true;
        o.port = 0;
        o.key = "k";
        o.stateDir = state;
        o.outputs = null;
        pi = new RoverPi(o, wire).start();
        Waits.waitFor(() -> pi.fcLink().armed() && pi.positionOk() && pi.speedOnPixhawk(), 8000, "armed, a position, the limit");
        pc = new RawPc(new InetSocketAddress(LOOP, pi.link().localPort()), LOOP, "k");
        long end = FcLink.now() + 5000;
        while (!pi.link().roverAware() && FcLink.now() < end) {
            if (!pi.link().inSession()) pc.connect();
            Thread.sleep(60);
            pc.hello(RoverWire.VERSION);
            Thread.sleep(60);
        }
    }

    @AfterEach
    void down() {
        if (pc != null) pc.close();
        if (pi != null) pi.close();
        if (wire != null) wire.close();
    }

    private void drive(long ms) throws Exception {
        long end = FcLink.now() + ms;
        do {
            pc.sticks(1500, 1500, 1500, 1500, 1000, 1500, 1500, 1500);
            Thread.sleep(20);
        } while (FcLink.now() < end);
    }

    private boolean blockGoes(float speed) throws Exception {
        List<MissionItem> items = List.of(MissionItem.at(0, MissionItem.NAV_WAYPOINT, 60.0, 10.0, 0),
                new MissionItem(1, 2, 178, true, 1, speed, -1, 0, 0, 0, 0), MissionItem.at(2, MissionItem.NAV_WAYPOINT, 60.0001, 10.0001, 0));
        wire.route.clear();
        for (byte[] part : MissionBlock.packets(block++, 0, items)) pc.raw(part);
        long end = FcLink.now() + 1500;
        while (FcLink.now() < end && wire.route.size() < 3) drive(40);
        return wire.route.size() == 3;
    }

    private void tunnel(byte[] frame) throws Exception {
        byte[] d = new byte[frame.length + 1];
        d[0] = MavTunnel.PACKET;
        System.arraycopy(frame, 0, d, 1, frame.length);
        pc.raw(d);
    }

    @Test
    void negativeOrNonFiniteSpeedsNeverGo() throws Exception {
        drive(1200);
        assertTrue(blockGoes(1f), "a plain speed goes");
        for (float bad : new float[]{-1f, -2f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY}) {
            assertFalse(blockGoes(bad), "route item speed " + bad);
        }
        int items = rover.sent(73).size(), speeds = rover.commands(178).size();
        for (float bad : new float[]{-1f, -3f, Float.NaN, Float.POSITIVE_INFINITY}) {
            tunnel(new msg_mission_item_int(1, bad, -1, 0, 0, 0, 0, 1, 178, (short) 1, (short) 1, (short) 2, (short) 0, (short) 1, (short) 0,
                    255, 190, true).pack().encodePacket());
            tunnel(new msg_command_long(1, bad, -1, 0, 0, 0, 0, 178, (short) 1, (short) 1, (short) 0, 255, 190, true).pack().encodePacket());
            drive(150);
        }
        drive(300);
        assertEquals(items, rover.sent(73).size(), "no such route item through the tunnel");
        assertTrue(rover.commands(178).stream().skip(speeds).allMatch(c -> c.param2 >= 0 && Float.isFinite(c.param2)),
                "no such DO_CHANGE_SPEED: " + rover.commands(178).stream().skip(speeds).map(c -> c.param2).toList());
    }
}
