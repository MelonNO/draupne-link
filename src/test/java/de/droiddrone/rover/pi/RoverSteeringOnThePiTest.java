package de.droiddrone.rover.pi;

import de.droiddrone.rover.RoverBootWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.virt.VirtualRover;
import de.droiddrone.testing.Waits;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 11 (the pilot: "add a setting in under the rover menu that reveres the steering direction"): ROVER_SET 178 on
 * the real Pi program. A watcher's is dropped like any of its SETs (nothing written); the pilot's is written by the Pi
 * on the virtual rover's Pixhawk to the steering output found by its function, read back and said in the boot state;
 * an armed rover's is refused at once, nothing written. Loopback only.
 */
class RoverSteeringOnThePiTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    @TempDir
    Path state;
    private VirtualRover rover;
    private FakeArduRover fake;
    private RoverPi pi;
    private RawPc pc;

    @AfterEach
    void down() {
        if (pc != null) pc.close();
        if (rover != null) rover.close();
        if (pi != null) pi.close();
        if (fake != null) fake.close();
    }

    private void virtual(java.util.Map<String, Float> params) throws Exception {
        VirtualRover.Options o = new VirtualRover.Options();
        o.key = "k";
        o.name = "RoverZulu";
        o.stateDir = state;
        o.fc.params.putAll(params);
        rover = VirtualRover.start(o);
        session(rover.socketAddress(), () -> rover.pi().link().inSession());
    }

    private void session(InetSocketAddress at, java.util.function.BooleanSupplier in) throws Exception {
        pc = new RawPc(at, LOOP, "k");
        for (int i = 0; i < 30 && !in.getAsBoolean(); i++) {
            pc.connect();
            Thread.sleep(100);
        }
        Waits.waitFor(() -> pc.last() != null, 3000, "ROVER_STATE");
    }

    private RoverBootWire.Boot boot() {
        RoverWire.State s = pc.last();
        return s == null ? null : RoverBootWire.Boot.decode(s.extra(RoverBootWire.EXTRA_ID));
    }

    private void hello(RoverPi p) throws Exception {
        for (int i = 0; i < 30 && !p.link().roverAware(); i++) {
            pc.hello(RoverWire.VERSION);
            Thread.sleep(100);
        }
        assertTrue(p.link().roverAware(), "hello taken");
    }

    @Test
    void aWatchersIsDropped_thePilotsIsWrittenAndReadBack() throws Exception {
        virtual(java.util.Map.of());
        Waits.waitFor(() -> boot() != null && boot().steering() == RoverBootWire.STEERING_NORMAL, 5000, "the Pixhawk's word: normal");
        assertEquals(1, boot().steeringOutput(), "the virtual rover steers on output 1");
        pc.set(5, RoverBootWire.SET_STEERING_REVERSED, 1); // no hello: a watcher
        Thread.sleep(500);
        assertEquals(0f, rover.fc().paramNow("SERVO1_REVERSED"), "a watcher's never reaches the Pixhawk");
        assertEquals(0, boot().count(), "not even counted");

        hello(rover.pi());
        pc.set(6, RoverBootWire.SET_STEERING_REVERSED, 1);
        Waits.waitFor(() -> boot().steeringResult() == RoverBootWire.RESULT_DONE && boot().running() == RoverBootWire.JOB_NONE, 8000, "done");
        assertEquals(1f, rover.fc().paramNow("SERVO1_REVERSED"), "written on the Pixhawk");
        Waits.waitFor(() -> boot().steering() == RoverBootWire.STEERING_REVERSED, 3000, "the state says REVERSED");
        assertEquals(RoverWire.RESULT_WORKING, pc.last().lastSetResult, "answered WORKING; the end is in the boot state");

        pc.set(7, RoverBootWire.SET_STEERING_REVERSED, 0);
        Waits.waitFor(() -> boot().count() == 2 && boot().running() == RoverBootWire.JOB_NONE
                && boot().steering() == RoverBootWire.STEERING_NORMAL, 8000, "back to normal");
        assertEquals(0f, rover.fc().paramNow("SERVO1_REVERSED"));
    }

    @Test
    void steeringOnOutput2_thatOneIsWritten() throws Exception {
        virtual(java.util.Map.of("SERVO1_FUNCTION", 70f, "SERVO2_FUNCTION", 26f));
        hello(rover.pi());
        Waits.waitFor(() -> boot() != null && boot().steeringOutput() == 2, 5000, "found by its function: output 2");
        pc.set(6, RoverBootWire.SET_STEERING_REVERSED, 1);
        Waits.waitFor(() -> boot().steeringResult() == RoverBootWire.RESULT_DONE && boot().running() == RoverBootWire.JOB_NONE, 8000, "done");
        assertEquals(1f, rover.fc().paramNow("SERVO2_REVERSED"));
        assertEquals(0f, rover.fc().paramNow("SERVO1_REVERSED"), "the throttle's output untouched");
    }

    @Test
    void armed_refusedAtOnce_nothingWritten() throws Exception {
        fake = new FakeArduRover();
        RoverPi.Options o = new RoverPi.Options();
        o.bind = LOOP;
        o.allowAnyNetwork = true; // loopback: tests and the bench only
        o.port = 0;
        o.key = "k";
        o.stateDir = state;
        o.outputs = null;
        pi = new RoverPi(o, fake).start();
        Waits.waitFor(() -> pi.fcLink().alive() && pi.sticks().mapKnown(), 5000, "the Pixhawk and its map");
        session(new InetSocketAddress(LOOP, pi.link().localPort()), () -> pi.link().inSession());
        hello(pi);
        fake.armed = true;
        fake.heartbeat();
        Waits.waitFor(() -> pi.fcLink().armed(), 3000, "armed");
        int before = fake.fromPi.size();
        pc.set(10, RoverBootWire.SET_STEERING_REVERSED, 1);
        Waits.waitFor(() -> pc.last().lastSetSeq == 10, 3000, "answered");
        assertEquals(RoverWire.RESULT_REFUSED_ARMED, pc.last().lastSetResult);
        Waits.waitFor(() -> boot().steeringResult() == RoverBootWire.RESULT_REFUSED_ARMED, 3000, "said in the boot state");
        Thread.sleep(300);
        assertTrue(fake.fromPi.subList(before, fake.fromPi.size()).stream()
                .noneMatch(p -> p.msgid == com.MAVLink.common.msg_param_set.MAVLINK_MSG_ID_PARAM_SET), "no PARAM_SET to the Pixhawk");
    }
}
