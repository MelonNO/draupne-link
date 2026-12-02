package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import com.MAVLink.common.msg_command_int;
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
 * DO_REPOSITION through the tunnel as ArduRover 4.7.3 takes it (builder I, SITL: COMMAND_INT only; with a positive speed
 * it enters GUIDED and then answers FAILED): no speed (-1, or not a number) stays "no speed" - the rover drives at
 * WP_SPEED, under the limit; only a positive speed above the self-driving speed is capped.
 */
class RoverRepositionTest {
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

    private void repo(float speed) throws Exception {
        byte[] f = new msg_command_int(speed, 1, 0, 0, 600_002_000, 100_002_000, 0, 192, (short) 1, (short) 1, (short) 6, (short) 0, (short) 0,
                255, 190, true).pack().encodePacket();
        byte[] d = new byte[f.length + 1];
        d[0] = MavTunnel.PACKET;
        System.arraycopy(f, 0, d, 1, f.length);
        pc.raw(d);
    }

    @Test
    void noSpeedStaysNoSpeedAPositiveOneIsCapped() throws Exception {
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
        repo(Float.NaN);
        drive(300);
        repo(-1);
        drive(300);
        repo(9f);
        drive(300);
        repo(0.5f);
        drive(300);
        assertEquals(4, wire.repositions.size());
        assertEquals(-1f, wire.repositions.get(0).param1, "not a number: no speed");
        assertEquals(-1f, wire.repositions.get(1).param1, "no speed");
        assertEquals(pi.drive().autoCruiseMs(), wire.repositions.get(2).param1, 1e-3, "above: capped");
        assertEquals(0.5f, wire.repositions.get(3).param1, 1e-6, "under: as asked");
    }
}
