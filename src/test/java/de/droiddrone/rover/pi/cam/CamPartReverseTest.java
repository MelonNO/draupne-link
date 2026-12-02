package de.droiddrone.rover.pi.cam;

import com.MAVLink.enums.MAV_CMD;
import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.PiPart;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * LOOK BACK while reversing (round 2): the throttle output in reverse for more than 0.5 s turns the camera behind, forward
 * for more than 0.5 s turns it back to the nose; the pilot's camera move wins until the next change of direction.
 */
class CamPartReverseTest {
    private static final int LOOK = MAV_CMD.MAV_CMD_DO_GIMBAL_MANAGER_PITCHYAW;

    @TempDir
    Path dir;

    private final FakeMavPort port = new FakeMavPort();
    private final AtomicLong gimbalClock = new AtomicLong(1_000_000);
    private GimbalControl gimbal;
    private FakeCamHost host;
    private CamPart part;
    private long t;

    private void make(double yawMin, double yawMax) {
        gimbal = new GimbalControl(port, new GimbalControl.Options(), gimbalClock::get);
        gimbal.setLimits(yawMin, yawMax, -90, 25);
        host = new FakeCamHost(dir);
        host.fc.throttleOnOutput2();
        host.fc.armed = true;
        host.fc.disarmedKnown = false;
        part = new CamPart(gimbal, () -> t);
        part.start(host);
    }

    /** The throttle output at us for ms, the part ticking 5 times a second. */
    private void drive(int us, long ms) {
        host.fc.servo[2] = us;
        long end = t + ms;
        while (t < end) {
            part.tick(t);
            t += 200;
        }
        part.tick(t);
    }

    private int looks() {
        return port.commands(LOOK).size();
    }

    private float lastLookYaw() {
        return port.lastCommand(LOOK).param2;
    }

    private RoverCamWire.State entry() {
        RoverWire.State s = new RoverWire.State();
        part.fill(s, t);
        return RoverCamWire.State.of(s);
    }

    private static RoverWire.Aim stick(int yaw) {
        RoverWire.Aim a = new RoverWire.Aim();
        a.yawRate = yaw;
        return a;
    }

    @Test
    void reversingLooksBackAndDrivingForwardLooksAheadAgain() {
        make(-135, 135);
        drive(1500, 1000);
        assertEquals(0, looks(), "neutral: nothing");
        drive(1300, 400);
        assertEquals(0, looks(), "reverse for 0.4 s: not yet");
        drive(1300, 400);
        assertEquals(1, looks(), "reverse for more than 0.5 s: the camera looks back");
        assertEquals(135f, lastLookYaw(), "as far as the mount turns");
        assertTrue(part.lookingBack());
        assertTrue(entry().has(RoverCamWire.FLAG_LOOKING_BACK));
        drive(1500, 5000);
        assertEquals(1, looks(), "stopped: it keeps looking back");
        drive(1700, 400);
        assertEquals(1, looks(), "forward for 0.4 s: not yet");
        drive(1700, 400);
        assertEquals(2, looks());
        assertEquals(0f, lastLookYaw(), "forward: back to the nose");
        assertFalse(part.lookingBack());
        drive(1700, 3000);
        assertEquals(2, looks(), "once per change");
    }

    @Test
    void aShortReverseDoesNothing() {
        make(-135, 135);
        drive(1300, 400);
        drive(1500, 2000);
        drive(1300, 400);
        drive(1650, 2000);
        assertEquals(0, looks());
    }

    @Test
    void thePilotsMoveWinsUntilTheNextChangeOfDirection() {
        make(-135, 135);
        drive(1300, 800);
        assertEquals(1, looks());
        gimbal.onAim(stick(40), gimbalClock.addAndGet(1000)); // the pilot turns the camera while reversing
        gimbal.onAim(stick(0), gimbalClock.addAndGet(100));
        drive(1300, 400);
        assertTrue(entry().has(RoverCamWire.FLAG_PILOT_HOLDS));
        assertFalse(entry().has(RoverCamWire.FLAG_LOOKING_BACK));
        int before = looks();
        drive(1700, 1000);
        assertEquals(before, looks(), "forward again: the camera stays where the pilot put it");
        assertFalse(entry().has(RoverCamWire.FLAG_PILOT_HOLDS), "that change of direction ends the pilot's hold");
        drive(1300, 1000);
        assertEquals(before + 1, looks(), "the next reverse looks back again");
        assertEquals(135f, lastLookYaw());
    }

    @Test
    void aMoveWhileTheChangeIsBeingConfirmedCancelsItsTurn() {
        make(-135, 135);
        drive(1300, 200);
        gimbal.onAim(stick(-30), gimbalClock.addAndGet(1000)); // the pilot aims as the rover starts to reverse
        drive(1300, 2000);
        assertEquals(0, looks(), "the pilot's move wins: no look back over it");
        assertTrue(entry().has(RoverCamWire.FLAG_PILOT_HOLDS));
        drive(1700, 1000);
        assertEquals(0, looks(), "it never looked back: nothing to return from");
    }

    @Test
    void reversedOutputDisarmedLockedAndASwitchedOffRule() {
        make(-135, 135);
        host.fc.params.put("SERVO2_REVERSED", 1f);
        drive(1700, 1000);
        assertEquals(1, looks(), "SERVO2_REVERSED: 1700 on the output is reverse");
        drive(1300, 1000);
        assertEquals(2, looks());
        host.fc.params.put("SERVO2_REVERSED", 0f);
        host.fc.armed = false;
        drive(1300, 2000);
        assertEquals(2, looks(), "disarmed: no direction");
        host.fc.armed = true;
        host.locked = true;
        drive(1300, 1000);
        assertEquals(2, looks(), "locked: nothing goes");
        host.locked = false;
        drive(1700, 1000);
        assertEquals(PiPart.NOT_MINE, part.set(RoverWire.SET_THROTTLE_LIMIT, 50, t));
        assertEquals(RoverWire.RESULT_BAD_VALUE, part.set(RoverCamWire.SET_BACK_WHEN_REVERSING, 2, t));
        assertEquals(RoverWire.RESULT_DONE, part.set(RoverCamWire.SET_BACK_WHEN_REVERSING, 0, t));
        assertFalse(entry().has(RoverCamWire.FLAG_BACK_WHEN_REVERSING));
        int before = looks();
        drive(1300, 1000);
        assertEquals(before, looks(), "switched off: no look back");
    }

    @Test
    void theSwitchesAreKeptOverARestart() throws Exception {
        make(-135, 135);
        assertTrue(part.backWhenReversing() && part.recordWhenArmed(), "both on to start");
        part.set(RoverCamWire.SET_BACK_WHEN_REVERSING, 0, t);
        part.set(RoverCamWire.SET_RECORD_WHEN_ARMED, 0, t);
        assertTrue(Files.exists(dir.resolve(CamPart.FILE)));
        CamPart again = new CamPart(gimbal, () -> t);
        again.start(host);
        assertFalse(again.backWhenReversing());
        assertFalse(again.recordWhenArmed());
        again.set(RoverCamWire.SET_RECORD_WHEN_ARMED, 1, t);
        CamPart third = new CamPart(gimbal, () -> t);
        third.start(host);
        assertTrue(third.recordWhenArmed());
        assertFalse(third.backWhenReversing());
    }

    @Test
    void aMountThatStopsAt80CannotLookBack() {
        make(-80, 80);
        drive(1300, 1000);
        assertEquals(0, looks());
        assertEquals(1, part.backRefused(), "counted");
        RoverCamWire.State e = entry();
        assertFalse(e.has(RoverCamWire.FLAG_LOOK_BACK_OK));
        assertEquals(80, e.yawReachDeg);
        drive(1700, 1000);
        assertEquals(0, looks(), "nothing to return from");
    }

    @Test
    void theThrottleIsFoundByItsFunctionAndReadAgainstItsTrim() {
        make(-135, 135);
        assertTrue(host.fc.requested.contains("SERVO2_FUNCTION"));
        host.fc.params.put("SERVO2_TRIM", 1520f);
        host.fc.servo[2] = 1495; // 25 under the trim: inside the band
        assertEquals(0, part.direction(host.fc));
        host.fc.servo[2] = 1480;
        assertEquals(-1, part.direction(host.fc));
        host.fc.servo[2] = 0; // not known
        assertEquals(0, part.direction(host.fc));
        // a skid steer: the two throttles' mean
        host.fc.params.put("SERVO2_FUNCTION", 0f);
        host.fc.params.put("SERVO3_FUNCTION", 73f);
        host.fc.params.put("SERVO4_FUNCTION", 74f);
        host.fc.params.put("SERVO3_REVERSED", 0f);
        host.fc.params.put("SERVO4_REVERSED", 0f);
        host.fc.params.put("SERVO3_TRIM", 1500f);
        host.fc.params.put("SERVO4_TRIM", 1500f);
        host.fc.servo[3] = 1300;
        host.fc.servo[4] = 1600; // turning on the spot backwards a little: mean 1450
        assertEquals(-1, part.direction(host.fc));
        host.fc.servo[4] = 1700; // on the spot: mean 1500
        assertEquals(0, part.direction(host.fc));
        assertTrue(host.fc.requested.contains("SERVO3_TRIM"));
    }
}
