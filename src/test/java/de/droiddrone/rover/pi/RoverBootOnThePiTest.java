package de.droiddrone.rover.pi;

import de.droiddrone.rover.RoverBootWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.testing.Waits;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 9, section B: ROVER > BOOT's requests reach the Pi program's boot part (BootPart joined in RoverPi) from the
 * pilot's session only - a watcher's LEVEL is dropped like any of its SETs - and the Pi answers an armed rover's at once
 * with REFUSED_ARMED, nothing sent to the Pixhawk. The real Pi program on loopback with the made-up ArduRover.
 */
class RoverBootOnThePiTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    @TempDir
    Path state;
    private FakeArduRover rover;
    private RoverPi pi;
    private RawPc pc;

    private void up() throws Exception {
        rover = new FakeArduRover();
        for (String n : new String[]{"INS_ACCOFFS_X", "INS_ACCOFFS_Y", "INS_ACCOFFS_Z", "COMPASS_USE", "COMPASS_OFS_X", "COMPASS_OFS_Y", "COMPASS_OFS_Z"})
            rover.params.put(n, 0f); // never levelled, the compass off and never calibrated
        RoverPi.Options o = new RoverPi.Options();
        o.bind = LOOP;
        o.allowAnyNetwork = true; // loopback: tests and the bench only
        o.port = 0;
        o.key = "k";
        o.stateDir = state;
        o.outputs = null;
        pi = new RoverPi(o, rover).start();
        Waits.waitFor(() -> pi.fcLink().alive() && pi.sticks().mapKnown(), 5000, "the Pixhawk and its map");
        pc = new RawPc(new InetSocketAddress(LOOP, pi.link().localPort()), LOOP, "k");
        for (int i = 0; i < 30 && !pi.link().inSession(); i++) {
            pc.connect();
            Thread.sleep(100);
        }
        Waits.waitFor(() -> pc.last() != null, 3000, "ROVER_STATE");
    }

    @AfterEach
    void down() {
        if (pc != null) pc.close();
        if (pi != null) pi.close();
        if (rover != null) rover.close();
    }

    private RoverBootWire.Boot boot() {
        RoverWire.State s = pc.last();
        return s == null ? null : RoverBootWire.Boot.decode(s.extra(RoverBootWire.EXTRA_ID));
    }

    private void hello() throws Exception {
        for (int i = 0; i < 30 && !pi.link().roverAware(); i++) {
            pc.hello(RoverWire.VERSION);
            Thread.sleep(100);
        }
        assertTrue(pi.link().roverAware(), "hello taken");
    }

    @Test
    void aWatchersLevelIsDropped_thePilotsRuns() throws Exception {
        up();
        assertNotNull(boot(), "the boot part's state in ROVER_STATE");
        pc.set(5, RoverBootWire.SET_LEVEL, 0); // no hello: a watcher
        Thread.sleep(500);
        assertTrue(rover.commands(241).isEmpty(), "a watcher's LEVEL never reaches the Pixhawk");
        assertEquals(0, boot().count(), "not even counted");
        hello();
        pc.set(6, RoverBootWire.SET_LEVEL, 0);
        Waits.waitFor(() -> rover.commands(241).size() == 1, 5000, "the pilot's LEVEL at the Pixhawk");
        assertEquals(4, Math.round(rover.commands(241).get(0).param5), "never calibrated: the simple accelerometer calibration");
        Waits.waitFor(() -> boot().running() == RoverBootWire.JOB_NONE && boot().levelResult() == RoverBootWire.RESULT_DONE, 10_000, "LEVEL done");
        assertEquals(RoverWire.RESULT_WORKING, pc.last().lastSetResult, "answered WORKING; the end is in the boot state");
    }

    @Test
    void anArmedRoversRequestsAreRefusedAtOnce() throws Exception {
        rover = null;
        up();
        hello();
        rover.armed = true;
        rover.heartbeat();
        Waits.waitFor(() -> pi.fcLink().armed(), 3000, "armed");
        pc.set(10, RoverBootWire.SET_LEVEL, 0);
        Waits.waitFor(() -> pc.last().lastSetSeq == 10, 3000, "answered");
        assertEquals(RoverWire.RESULT_REFUSED_ARMED, pc.last().lastSetResult);
        pc.set(11, RoverBootWire.SET_COMPASS, 900);
        Waits.waitFor(() -> pc.last().lastSetSeq == 11, 3000, "answered");
        assertEquals(RoverWire.RESULT_REFUSED_ARMED, pc.last().lastSetResult);
        Thread.sleep(300);
        assertTrue(rover.commands(241).isEmpty() && rover.commands(42006).isEmpty(), "nothing to the Pixhawk");
    }
}
