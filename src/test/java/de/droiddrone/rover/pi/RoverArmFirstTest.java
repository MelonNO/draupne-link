package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import com.MAVLink.common.msg_command_long;
import com.MAVLink.common.msg_set_position_target_global_int;
import de.droiddrone.common.FcCommand;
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

/**
 * Nothing that makes the Pixhawk drive itself reaches a DISARMED rover (ArduRover 4.7.3 refuses RTL disarmed and raises
 * "Internal Errors 0x100000": every ARM refused until it restarts - builder K, SITL): GUIDED, AUTO, RTL, SMART_RTL, a
 * route's START / CONTINUE, a guided target, DO_REPOSITION - by the mode bar and by the tunnel. "arm first".
 */
class RoverArmFirstTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    @TempDir
    Path state;
    private FakeArduRover rover;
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

    private void tunnel(byte[] frame) throws Exception {
        byte[] d = new byte[frame.length + 1];
        d[0] = MavTunnel.PACKET;
        System.arraycopy(frame, 0, d, 1, frame.length);
        pc.raw(d);
    }

    @Test
    void nothingSelfDrivingWhileDisarmed() throws Exception {
        Files.writeString(state.resolve(RoverLock.FILE), "unlocked");
        rover = new FakeArduRover();
        rover.mode = RoverRules.MODE_HOLD;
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
        Waits.waitFor(() -> pi.fcLink().disarmedKnown() && pi.positionOk() && pi.speedOnPixhawk(), 8000, "disarmed, a position, the limit");
        pc = new RawPc(new InetSocketAddress(LOOP, pi.link().localPort()), LOOP, "k");
        long end = FcLink.now() + 5000;
        while (!pi.link().roverAware() && FcLink.now() < end) {
            if (!pi.link().inSession()) pc.connect();
            Thread.sleep(60);
            pc.hello(RoverWire.VERSION);
            Thread.sleep(60);
        }
        drive(1200);
        for (int m : new int[]{RoverRules.MODE_GUIDED, RoverRules.MODE_AUTO, RoverRules.MODE_RTL, RoverRules.MODE_SMART_RTL}) {
            String why = pi.modeRefused(m);
            assertNotNull(why, RoverRules.modeName(m) + " while disarmed");
            assertTrue(why.contains("arm first"), why);
            pc.raw(FcCommand.mode(m));
            drive(100);
        }
        pc.raw(FcCommand.simple(FcCommand.MISSION_START));
        drive(100);
        pc.raw(FcCommand.simple(FcCommand.CONTINUE));
        drive(100);
        tunnel(new msg_command_long(1, RoverRules.MODE_RTL, 0, 0, 0, 0, 0, 176, (short) 1, (short) 1, (short) 0, 255, 190, true).pack().encodePacket());
        tunnel(new msg_set_position_target_global_int(0, 600_001_000, 100_001_000, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xFF8, (short) 1, (short) 1,
                (short) 6, 255, 190, true).pack().encodePacket());
        tunnel(new msg_command_long(-1, 1, 0, 0, 60.0002f, 10.0002f, 0, 192, (short) 1, (short) 1, (short) 0, 255, 190, true).pack().encodePacket());
        drive(500);
        assertTrue(rover.commands(176).isEmpty(), "no mode reached the disarmed Pixhawk");
        assertTrue(rover.commands(192).isEmpty(), "no DO_REPOSITION");
        assertTrue(rover.sent(86).isEmpty(), "no guided target");
        assertTrue(rover.sent(41).isEmpty(), "no route start");
        assertEquals(RoverRules.MODE_HOLD, rover.mode);
        // HOLD and MANUAL are a disarmed rover's own (arming is in MANUAL or HOLD)
        assertNull(pi.modeRefused(RoverRules.MODE_HOLD));
        assertNull(pi.modeRefused(RoverRules.MODE_MANUAL));
    }
}
