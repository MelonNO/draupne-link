package de.droiddrone.rover.pi.cam;

import com.MAVLink.common.msg_command_long;
import com.MAVLink.common.msg_gimbal_device_attitude_status;
import com.MAVLink.common.msg_statustext;
import com.MAVLink.enums.MAV_RESULT;
import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A dead gimbal (the rover, 2 Dec 05:48: the gimbal lost power, ROVER_STATE kept FLAG_GIMBAL with 131.93 / -14.39 for
 * hours): ArduRover's SIYI driver goes on sending GIMBAL_DEVICE_ATTITUDE_STATUS with the last angles and rates, the
 * autopilot's own time and no failure flags. Told apart by the report standing still bit for bit, or by the Pixhawk's
 * "Mount: not healthy".
 */
class GimbalDeadTest {
    private final FakeMavPort port = new FakeMavPort();
    private final AtomicLong now = new AtomicLong(1_000_000);

    private GimbalControl make() {
        return new GimbalControl(port, new GimbalControl.Options(), now::get);
    }

    /** As the Pixhawk sends it: flags 44, device 1, delta_yaw NaN, the angles and rates as given. */
    private static msg_gimbal_device_attitude_status report(float[] q, float rateX, float rateY, float rateZ) {
        msg_gimbal_device_attitude_status m = new msg_gimbal_device_attitude_status();
        m.q = q.clone();
        m.flags = 44;
        m.delta_yaw = Float.NaN;
        m.delta_yaw_velocity = Float.NaN;
        m.angular_velocity_x = rateX;
        m.angular_velocity_y = rateY;
        m.angular_velocity_z = rateZ;
        m.gimbal_device_id = 1;
        return m;
    }

    private static msg_statustext text(String s) {
        msg_statustext m = new msg_statustext();
        byte[] b = s.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(b, 0, m.text, 0, Math.min(b.length, m.text.length));
        m.severity = 2;
        return m;
    }

    /** The upside-down camera turned 131.93 right of north-ish and -14.39 down, as the morning's frozen report decoded. */
    private static final float[] MORNING = GimbalControlTest.quat(180, -14.39, 180 - 131.93);

    private RoverWire.State fill(GimbalControl g) {
        RoverWire.State s = new RoverWire.State();
        g.fill(s);
        return s;
    }

    @Test
    void theMorningsFrozenReportIsDeadAfter5s() {
        GimbalControl g = make();
        for (int i = 0; i <= 4; i++) { // once a second, the same to the bit
            port.deliver(report(MORNING, 0.0012f, -0.0004f, 0.0021f));
            assertTrue(g.hasGimbal(), "still within " + GimbalControl.FROZEN_MS + " ms: " + i);
            now.addAndGet(1000);
        }
        port.deliver(report(MORNING, 0.0012f, -0.0004f, 0.0021f));
        assertFalse(g.hasGimbal(), "5 s of the same report to the bit: dead");
        assertTrue(g.gimbalDead());
        RoverWire.State s = fill(g);
        assertFalse(s.has(RoverWire.FLAG_GIMBAL), "no view from the old angles");
        assertEquals(0, s.gimbalYawCd);
        assertEquals(0, s.gimbalPitchCd);
        // it comes back: the report moves again
        port.deliver(report(MORNING, 0.0015f, -0.0004f, 0.0021f));
        assertTrue(g.hasGimbal());
        assertTrue(fill(g).has(RoverWire.FLAG_GIMBAL));
    }

    @Test
    void aLiveGimbalsReportStirs() {
        GimbalControl g = make();
        for (int i = 0; i < 30; i++) { // standing still, its rates' noise in the last digits
            port.deliver(report(MORNING, i % 2 == 0 ? 0.0012f : 0.0010f, 0, 0));
            now.addAndGet(1000);
        }
        port.deliver(report(MORNING, 0.0011f, 0, 0));
        assertTrue(g.hasGimbal());
        assertFalse(g.gimbalDead());
    }

    @Test
    void fewMessagesAreNotEnoughToCallItDead() {
        GimbalControl g = make();
        port.deliver(report(MORNING, 0, 0, 0));
        now.addAndGet(1900);
        port.deliver(report(MORNING, 0, 0, 0)); // two messages, 1.9 s apart, then nothing
        now.addAndGet(1900);
        assertTrue(g.hasGimbal(), "two alike are no proof");
        assertFalse(g.gimbalDead());
    }

    @Test
    void thePixhawksNotHealthyIsDeadUntilTheReportMoves() {
        GimbalControl g = make();
        port.deliver(report(MORNING, 0.001f, 0, 0));
        assertTrue(g.hasGimbal());
        port.deliver(text("PreArm: Mount: not healthy"));
        assertFalse(g.hasGimbal(), "the Pixhawk's own word");
        port.deliver(text("PreArm: Battery 1 below minimum")); // another pre-arm line changes nothing
        assertFalse(g.hasGimbal());
        now.addAndGet(1000);
        port.deliver(report(MORNING, 0.001f, 0, 0)); // the same report: still dead
        assertFalse(g.hasGimbal());
        port.deliver(report(MORNING, 0.002f, 0, 0)); // it moves: alive
        assertTrue(g.hasGimbal());
        port.deliver(text("PreArm: Mount: not healthy"));
        now.addAndGet(GimbalControl.NOT_HEALTHY_MS);
        port.deliver(report(MORNING, 0.002f, 0, 0));
        assertFalse(g.gimbalDead(), "35 s on, no new word: the text alone no longer counts");
    }

    @Test
    void anAcceptedZoomIsNoProofOfACameraWhileTheGimbalIsDead() {
        GimbalControl g = make();
        port.result = MAV_RESULT.MAV_RESULT_ACCEPTED;
        RoverWire.Aim a = new RoverWire.Aim();
        a.zoomRate = 100;
        g.onAim(a, 0);
        assertTrue(g.cameraAnswers(), "the Pixhawk accepts the zoom (it only writes to its serial port)");
        assertTrue(fill(g).has(RoverWire.FLAG_CAMERA));
        for (int i = 0; i <= 5; i++) {
            port.deliver(report(MORNING, 0, 0, 0));
            now.addAndGet(1000);
        }
        port.deliver(report(MORNING, 0, 0, 0));
        assertTrue(g.gimbalDead());
        assertFalse(fill(g).has(RoverWire.FLAG_CAMERA), "not set from an accepted zoom while the gimbal is dead");
        assertTrue(port.commands.stream().anyMatch(c -> c instanceof msg_command_long));
    }

    @Test
    void theCameraEntrySaysItToo() {
        GimbalControl g = make();
        CamPart part = new CamPart(g, now::get);
        part.start(new FakeCamHost(null));
        for (int i = 0; i <= 6; i++) {
            port.deliver(report(MORNING, 0, 0, 0));
            now.addAndGet(1000);
        }
        port.deliver(report(MORNING, 0, 0, 0));
        RoverWire.State s = new RoverWire.State();
        part.fill(s, now.get());
        assertTrue(RoverCamWire.State.of(s).has(RoverCamWire.FLAG_GIMBAL_FROZEN));
    }
}
