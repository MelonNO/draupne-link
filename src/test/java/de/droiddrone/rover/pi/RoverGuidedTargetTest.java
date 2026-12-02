package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import com.MAVLink.common.msg_set_position_target_global_int;
import de.droiddrone.common.MavTunnel;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.testing.Waits;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A guided target passes the tunnel only as a position: latitude and longitude, nothing else (review 3, 8). */
class RoverGuidedTargetTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    @TempDir
    Path state;
    private MissionFakeWire wire;
    private RoverPi pi;
    private RawPc pc;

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

    private void target(int lat, int lon, float yawRate, int mask) throws Exception {
        byte[] f = new msg_set_position_target_global_int(0, lat, lon, 0, 0, 0, 0, 0, 0, 0, 0, yawRate, mask, (short) 1, (short) 1, (short) 6,
                255, 190, true).pack().encodePacket();
        byte[] d = new byte[f.length + 1];
        d[0] = MavTunnel.PACKET;
        System.arraycopy(f, 0, d, 1, f.length);
        pc.raw(d);
    }

    @Test
    void onlyAPosition() throws Exception {
        Files.writeString(state.resolve(RoverLock.FILE), "unlocked");
        FakeArduRover rover = new FakeArduRover();
        rover.mode = RoverRules.MODE_HOLD;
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
        drive(1200);
        int rest = 0x8 | 0x10 | 0x20 | 0x40 | 0x80 | 0x100 | 0x400 | 0x800;
        target(0, 0, 1.5f, 0x7 | 0x38 | 0x1C0 | 0x400); // a yaw rate only
        target(600_001_000, 100_001_000, 1.5f, 0x38 | 0x1C0 | 0x400); // a place AND a yaw rate
        target(600_001_000, 100_001_000, 0, 0x38 | 0x1C0 | 0x800); // a place and a yaw
        target(0, 0, 0, rest); // a "place" of 0 / 0
        drive(400);
        assertTrue(rover.sent(86).isEmpty(), "none of them");
        target(600_001_000, 100_001_000, 0, rest); // latitude and longitude, nothing else
        target(600_001_000, 100_001_000, 0, rest | 0x4); // the height ignored too
        drive(400);
        assertEquals(2, rover.sent(86).size(), "a position only");
    }
}
