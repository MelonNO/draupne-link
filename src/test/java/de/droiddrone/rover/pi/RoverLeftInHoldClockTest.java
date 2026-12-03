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

/**
 * Round 4, builder G's stand pass: after a 2.5 s link cut the PC comes back in a new session, and before its first
 * frame the Pi disarmed ("left in HOLD 44 s with no pilot") - the clock counted from the program's start, because the
 * new session forgets the old one's last frame. The clock starts when the pilot's frames stop, any fresh frame of a
 * rover-aware pilot resets it (a held trigger too), and it never fires within leftDisarmMs of the last frame.
 */
class RoverLeftInHoldClockTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    static final long LEFT_MS = 3000;
    @TempDir
    Path state;
    private FakeArduRover rover;
    private MissionFakeWire wire;
    private RoverPi pi;
    private volatile RawPc pc;
    private volatile int throttle = 1500;
    private volatile boolean sending;
    private Thread radio;

    private void up() throws Exception {
        Files.writeString(state.resolve(RoverPi.LIMIT_FILE), "100");
        rover = new FakeArduRover();
        rover.groundspeed = 0;
        rover.mode = RoverRules.MODE_HOLD;
        rover.armed = true;
        wire = new MissionFakeWire(rover);
        rover.params.put("RC2_DZ", 30f);
        wire.gps = true;
        RoverPi.Options o = new RoverPi.Options();
        o.bind = LOOP;
        o.allowAnyNetwork = true;
        o.port = 0;
        o.key = "k";
        o.stateDir = state;
        o.outputs = null;
        o.leftDisarmMs = LEFT_MS;
        pi = new RoverPi(o, wire).start();
        Waits.waitFor(() -> pi.fcLink().alive() && pi.sticks().mapKnown(), 5000, "the Pixhawk and its map");
        session();
        radio = new Thread(() -> {
            while (true) {
                try {
                    if (sending) pc.sticks(1500, 1500, 1500, throttle, 1000, 1500, 1500, 1500);
                    Thread.sleep(20);
                } catch (Exception e) {
                    return;
                }
            }
        });
        radio.setDaemon(true);
        radio.start();
    }

    /** A new session of the pilot's PC (a new port, as after a link cut), rover-aware; no frames yet. */
    private void session() throws Exception {
        RawPc old = pc;
        pc = new RawPc(new InetSocketAddress(LOOP, pi.link().localPort()), LOOP, "k");
        if (old != null) old.close();
        int sessions = pi.link().sessions();
        long end = FcLink.now() + 5000;
        while ((pi.link().sessions() == sessions || !pi.link().roverAware()) && FcLink.now() < end) {
            pc.connect();
            Thread.sleep(60);
            pc.hello(RoverWire.VERSION);
            Thread.sleep(60);
        }
        assertTrue(pi.link().roverAware() && pi.link().sessions() > sessions, "the new session");
    }

    @AfterEach
    void down() {
        if (radio != null) radio.interrupt();
        if (pc != null) pc.close();
        if (pi != null) pi.close();
        if (wire != null) wire.close();
    }

    private long disarms() {
        return rover.commands(400).stream().filter(c -> c.param1 == 0f).count();
    }

    /** Driving in MANUAL, the program running longer than leftDisarmMs; then the frames stop: link-loss HOLD. */
    private long drivingThenCut() throws Exception {
        sending = true;
        rover.heartbeat();
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_MANUAL, 3000, "MANUAL, centred");
        throttle = 1600;
        Thread.sleep(LEFT_MS + 1500); // the program now older than the clock
        sending = false;
        long lastFrame = FcLink.now();
        // round 11 (G1): the cut silences the PC, not only its frames - a PC still talking holds its session until it is
        // closed (Takeover.SAME_IP_SILENT_MS, 2 s of silence while armed), and the new one came in only ~4 s after the
        // last frame: at the Pi's rightful left-in-HOLD DISARM, which the check below then raced
        RawPc cut = pc;
        pc = null;
        cut.close();
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_HOLD, 3000, "the link-loss HOLD");
        return lastFrame;
    }

    @Test
    void aNewSessionBeforeItsFirstFrameDoesNotStartTheClockAtTheProgramsStart() throws Exception {
        up();
        long lastFrame = drivingThenCut();
        while (FcLink.now() - lastFrame < 2000) Thread.sleep(20); // the cut
        session(); // back in a new session; its first frame not yet
        while (FcLink.now() - lastFrame < 3200) Thread.sleep(20);
        assertEquals(0, disarms(), "not within leftDisarmMs of the last frame");
        assertTrue(rover.armed);
        sending = true; // the trigger still held
        Thread.sleep(LEFT_MS + 2000);
        assertEquals(0, disarms(), "a held trigger is a pilot who is there");
        assertTrue(rover.armed);
        assertEquals(RoverRules.MODE_HOLD, rover.mode, "the held trigger keeps HOLD");
    }

    @Test
    void nobodyComesBackItFiresAfterLeftDisarmMsFromTheLastFrameNotBefore() throws Exception {
        up();
        long lastFrame = drivingThenCut();
        while (FcLink.now() - lastFrame < 1500) Thread.sleep(20);
        session(); // a session with no frames at all
        Waits.waitFor(() -> disarms() > 0, LEFT_MS + 4000, "DISARM, left with no pilot");
        long at = FcLink.now() - lastFrame;
        assertTrue(at >= LEFT_MS, "fired " + at + " ms after the last frame");
    }
}
