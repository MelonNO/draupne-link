package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.rover.RoverWire;
import de.droiddrone.testing.Waits;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The rover's own packets (ROVER_STATE, ROVER_SET) and its name, from a PC made of the link's own parts. */
class RoverPiPacketTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    static final String KEY = "rover-test-key";
    @TempDir
    Path state;
    private FakeArduRover rover;
    private RoverPi pi;
    private RawPc pc;

    private void up() throws Exception {
        rover = new FakeArduRover();
        RoverPi.Options o = new RoverPi.Options();
        o.bind = LOOP;
        o.allowAnyNetwork = true; // loopback: tests and the bench only
        o.port = 0;
        o.key = KEY;
        o.stateDir = state;
        o.outputs = null; // the switched outputs: RoverPiPartsTest
        o.name = "RoverBravo";
        pi = new RoverPi(o, rover).start();
        Waits.waitFor(() -> pi.fcLink().alive(), 5000, "the Pixhawk");
        pc = new RawPc(new InetSocketAddress(LOOP, pi.link().localPort()), LOOP, KEY);
    }

    @AfterEach
    void down() {
        if (pc != null) pc.close();
        if (pi != null) pi.close();
        if (rover != null) rover.close();
    }

    @Test
    void roverStateFiveTimesASecondWithWhatThePiKnows() throws Exception {
        up();
        pc.connect();
        Waits.waitFor(() -> pi.link().inSession() && pc.last() != null, 5000, "a session and its first ROVER_STATE");
        Waits.waitFor(() -> pc.last().servoUs[3] == 1900, 3000, "the Pixhawk's outputs");
        int n0 = pc.states().size();
        Thread.sleep(1000);
        int n = pc.states().size() - n0;
        assertTrue(n >= 4 && n <= 7, "5 a second: " + n);
        RoverWire.State s = pc.last();
        assertFalse(s.has(RoverWire.FLAG_LOCKED), "never LOCKED (the lock is gone: round 6)");
        assertTrue(s.has(RoverWire.FLAG_FC_LINK));
        assertFalse(s.has(RoverWire.FLAG_ARMED));
        assertFalse(s.has(RoverWire.FLAG_THROTTLE_BLOCKED));
        assertArrayEquals(new int[]{1500, 1500, 1100, 1900, 1000, 1500}, s.servoUs);
        assertEquals(40, s.throttleLimitPct, "40 % when the state folder keeps none");
        assertEquals(0xFFFF, s.stickAgeMs, "no stick frame yet");
        assertEquals(RoverPi.ROVER_SW, s.roverSw);
        pi.addStateFiller(st -> {
            st.flags |= RoverWire.FLAG_CAMERA;
            st.zoomX10 = 20;
        });
        Waits.waitFor(() -> pc.last().has(RoverWire.FLAG_CAMERA) && pc.last().zoomX10 == 20, 2000, "a part's own fields");
    }

    @Test
    void roverSetAnswersInTheStateAndARepeatIsNotDoneTwice() throws Exception {
        up();
        AtomicInteger auxCalls = new AtomicInteger();
        pi.auxPort((item, value, now) -> {
            auxCalls.incrementAndGet();
            return item == RoverWire.LIGHTS ? RoverWire.RESULT_DONE : RoverWire.RESULT_DID_NOT_MOVE;
        });
        connectWithHello();

        pc.set(1, RoverWire.SET_THROTTLE_LIMIT, 60);
        Waits.waitFor(() -> pc.last().lastSetSeq == 1, 2000, "seq 1 answered");
        assertEquals(RoverWire.RESULT_DONE, pc.last().lastSetResult);
        assertEquals(60, pc.last().throttleLimitPct);
        assertEquals(60, pi.sticks().limitPct());
        Waits.waitFor(() -> RoverPi.readLimit(state) == 60, 2000, "kept in the state folder");

        // round 6: the rover lock is gone - ROVER_SET 32 is an unknown item, no lock file, never FLAG_LOCKED
        pc.set(2, RoverWire.SET_LOCK, 0);
        Waits.waitFor(() -> pc.last().lastSetSeq == 2, 2000, "seq 2 answered");
        assertEquals(RoverWire.RESULT_UNKNOWN_ITEM, pc.last().lastSetResult);
        assertFalse(pc.last().has(RoverWire.FLAG_LOCKED));
        assertFalse(Files.exists(state.resolve("rover-lock")), "no lock file written");

        pc.set(3, RoverWire.LIGHTS, 1);
        pc.set(3, RoverWire.LIGHTS, 1);
        pc.set(3, RoverWire.LIGHTS, 1);
        Waits.waitFor(() -> pc.last().lastSetSeq == 3, 2000, "seq 3 answered");
        assertEquals(RoverWire.RESULT_DONE, pc.last().lastSetResult);
        Thread.sleep(300);
        assertEquals(1, auxCalls.get(), "a repeat of the same seq is answered, not done again");

        pc.set(4, 99, 1);
        Waits.waitFor(() -> pc.last().lastSetSeq == 4, 2000, "seq 4 answered");
        assertEquals(RoverWire.RESULT_UNKNOWN_ITEM, pc.last().lastSetResult);

        rover.armed = true;
        Waits.waitFor(() -> pi.fcLink().armed(), 3000, "armed");
        pc.set(5, RoverWire.SET_LOCK, 1);
        Waits.waitFor(() -> pc.last().lastSetSeq == 5, 2000, "seq 5 answered");
        assertEquals(RoverWire.RESULT_UNKNOWN_ITEM, pc.last().lastSetResult);
        assertFalse(pc.last().has(RoverWire.FLAG_LOCKED));
        assertTrue(pc.last().has(RoverWire.FLAG_ARMED));
    }

    @Test
    void withoutAnAuxPartTheSwitchedOutputsAreUnknownItems() throws Exception {
        up();
        connectWithHello();
        pc.set(7, RoverWire.FRONT_DIFF, 1);
        Waits.waitFor(() -> pc.last().lastSetSeq == 7, 2000, "answered");
        assertEquals(RoverWire.RESULT_UNKNOWN_ITEM, pc.last().lastSetResult);
    }

    @Test
    void theRoverAnswersItsNameAsKindTwoAndTakesTheMastersName() throws Exception {
        up();
        pc.raw(RawPc.nameQuery(KEY));
        Waits.waitFor(() -> !pc.names.isEmpty(), 3000, "a NAME_REPLY");
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(pc.names.get(0), 1, pc.names.get(0).length - 1));
        assertEquals(KEY, in.readUTF());
        assertEquals(PiLink.NAME_KIND_ROVER, in.readUnsignedByte());
        assertEquals("RoverBravo", in.readUTF());
        assertEquals(RoverPi.DEVICE, in.readUTF());
        assertEquals(RoverPi.VERSION, in.readUTF());
        assertEquals(1, in.readUnsignedByte(), "the position block");
        assertEquals(0, in.readUnsignedByte(), "no GPS fix: no position, the reply all the same");
        pc.raw(RawPc.nameQuery("another key"));
        // the master PC names it (it asked first, the Pixhawk is disarmed): kept in the state folder
        pc.raw(RawPc.nameAssign(KEY, "RoverCharlie"));
        Waits.waitFor(() -> "RoverCharlie".equals(pi.name()), 3000, "the new name");
        assertEquals("RoverCharlie", Files.readString(state.resolve(RoverPi.NAME_FILE)).trim());
        Thread.sleep(200);
        assertEquals(2, pc.names.size(), "another key: no answer");
    }

    /** Connected, and said hello until the Pi takes this PC for a rover's pilot. */
    private void connectWithHello() throws Exception {
        pc.connect();
        Waits.waitFor(() -> pi.link().inSession() && pc.last() != null, 5000, "a session and its first ROVER_STATE");
        for (int i = 0; i < 30 && !pi.link().roverAware(); i++) {
            pc.hello(RoverWire.VERSION);
            Thread.sleep(100);
        }
        assertTrue(pi.link().roverAware(), "hello taken");
    }
}
