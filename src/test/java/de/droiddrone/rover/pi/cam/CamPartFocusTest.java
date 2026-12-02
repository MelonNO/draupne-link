package de.droiddrone.rover.pi.cam;

import com.MAVLink.common.msg_command_ack;
import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 5, the pilot: "the right joystick press to be autofocus, in the center of the screen" - ArduRover 4.7.3's
 * camera driver takes MAV_CMD_SET_CAMERA_FOCUS (532) with p1 FOCUS_TYPE_AUTO (4) and has the SIYI focus automatically
 * (AUTO_FOCUS, the picture's centre); the answer as the Pixhawk gives it, in the camera's entry.
 */
class CamPartFocusTest {
    @TempDir
    Path dir;

    private final AtomicLong now = new AtomicLong(1000);

    @Test
    void autofocusIsSetCameraFocusAutoAndItsAnswerIsInTheEntry() {
        FakeCamHost host = new FakeCamHost(dir);
        CamPart part = new CamPart(null, now::get);
        part.start(host);
        assertEquals(RoverWire.RESULT_DONE, part.set(RoverCamWire.SET_FOCUS, 1, now.get()));
        FakeCamHost.Cmd c = host.fc.commands(CamPart.CMD_SET_FOCUS).get(0);
        assertEquals(532, c.command());
        assertEquals(4f, c.p()[0], "FOCUS_TYPE_AUTO");
        RoverWire.State s = new RoverWire.State();
        part.fill(s, now.get());
        assertEquals(RoverCamWire.RESULT_NONE, RoverCamWire.State.of(s).focusResult, "nothing said before the Pixhawk's answer");
        msg_command_ack a = new msg_command_ack();
        a.command = 532;
        a.result = 0;
        host.fc.deliver(a);
        part.fill(s, now.get());
        RoverCamWire.State e = RoverCamWire.State.of(s);
        assertEquals(0, e.focusResult);
        assertEquals(1, e.focusAnswers);
        assertArrayEquals(e.encode(), RoverCamWire.State.decode(e.encode()).encode(), "the entry's longer form round-trips");
        // an older 12-byte entry still reads: no focus answer
        byte[] old = java.util.Arrays.copyOf(e.encode(), 12);
        assertEquals(RoverCamWire.RESULT_NONE, RoverCamWire.State.decode(old).focusResult);
    }

    @Test
    void theLockDecidesAndAnUnsentFocusIsSaid() {
        FakeCamHost host = new FakeCamHost(dir);
        CamPart part = new CamPart(null, now::get);
        part.start(host);
        host.locked = true; // the made-up lock lets only reads by (H decides whether 532 passes the real one)
        assertEquals(RoverWire.RESULT_REFUSED_LOCKED, part.set(RoverCamWire.SET_FOCUS, 1, now.get()));
        RoverWire.State s = new RoverWire.State();
        part.fill(s, now.get());
        assertEquals(RoverCamWire.RESULT_NOT_SENT, RoverCamWire.State.of(s).focusResult);
        host.locked = false;
        part.set(RoverCamWire.SET_FOCUS, 1, now.get());
        now.addAndGet(CamPart.ACK_MS + 100);
        part.tick(now.get());
        part.fill(s, now.get());
        assertEquals(RoverCamWire.RESULT_NO_ANSWER, RoverCamWire.State.of(s).focusResult);
    }
}
