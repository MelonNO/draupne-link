package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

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

/** The Pi's own disarms: found armed at start with no pilot; left in HOLD by the pilot, stopped. Never with fresh frames. */
class RoverOwnDisarmTest {
    @TempDir
    Path state;
    private FakeArduRover rover;
    private RoverPi pi;
    private RawPc pc;

    @AfterEach
    void down() {
        if (pc != null) pc.close();
        if (pi != null) pi.close();
        if (rover != null) rover.close();
    }

    private void up(long startMs, long leftMs) throws Exception {
        Files.writeString(state.resolve(RoverLock.FILE), "unlocked");
        RoverPi.Options o = new RoverPi.Options();
        o.bind = InetAddress.getLoopbackAddress();
        o.allowAnyNetwork = true; // loopback: tests and the bench only
        o.port = 0;
        o.key = "k";
        o.stateDir = state;
        o.outputs = null;
        o.startDisarmMs = startMs;
        o.leftDisarmMs = leftMs;
        pi = new RoverPi(o, rover).start();
    }

    private void pilot() throws Exception {
        pc = new RawPc(new InetSocketAddress(InetAddress.getLoopbackAddress(), pi.link().localPort()), InetAddress.getLoopbackAddress(), "k");
        long end = FcLink.now() + 5000;
        while (!pi.link().roverAware() && FcLink.now() < end) {
            if (!pi.link().inSession()) pc.connect();
            Thread.sleep(60);
            pc.hello(RoverWire.VERSION);
            Thread.sleep(60);
        }
        assertTrue(pi.link().roverAware());
    }

    private void drive(long ms) throws Exception {
        long end = FcLink.now() + ms;
        do {
            pc.sticks(1500, 1500, 1500, 1500, 2000);
            Thread.sleep(20);
        } while (FcLink.now() < end);
    }

    private long disarms() {
        return rover.commands(400).stream().filter(c -> c.param1 == 0f).count();
    }

    @Test
    void foundArmedAtStartNoPilotDisarmed() throws Exception {
        rover = new FakeArduRover();
        rover.groundspeed = 0;
        rover.armed = true;
        rover.mode = RoverRules.MODE_HOLD;
        up(1500, 60_000);
        Waits.waitFor(() -> !rover.armed, 6000, "disarmed by the Pi");
        assertTrue(rover.commands(400).stream().allMatch(c -> c.param1 == 0f && c.param2 == 0f), "a plain disarm");
    }

    @Test
    void foundArmedAtStartAPilotDrivesNoDisarm() throws Exception {
        rover = new FakeArduRover();
        rover.groundspeed = 0;
        rover.armed = true;
        rover.mode = RoverRules.MODE_MANUAL;
        up(1500, 60_000);
        pilot();
        drive(4000); // fresh frames throughout the start window and past it
        assertTrue(rover.armed);
        assertEquals(0, disarms());
    }

    @Test
    void leftInHoldDisarmedOnlyWhenStopped() throws Exception {
        rover = new FakeArduRover();
        rover.groundspeed = 1.25f; // still rolling
        rover.mode = RoverRules.MODE_MANUAL;
        up(60_000, 1500);
        pilot();
        rover.armed = true;
        drive(1500);
        // the pilot goes: HOLD after 1 s, then 1.5 s more; rolling - no disarm
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_HOLD, 3000, "HOLD");
        Thread.sleep(2500);
        assertTrue(rover.armed, "not while it rolls");
        assertEquals(0, disarms());
        rover.groundspeed = 0;
        Waits.waitFor(() -> !rover.armed, 4000, "disarmed once stopped");
    }

    @Test
    void neverWhileThePilotsFramesAreFresh() throws Exception {
        rover = new FakeArduRover();
        rover.groundspeed = 0;
        rover.mode = RoverRules.MODE_HOLD;
        up(500, 500);
        pilot();
        rover.armed = true;
        drive(5000); // armed in HOLD, stopped, both windows long past - but the pilot is there
        assertTrue(rover.armed);
        assertEquals(0, disarms());
    }
}
