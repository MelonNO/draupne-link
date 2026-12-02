package de.droiddrone.rover.pi.cam;

import com.MAVLink.common.msg_camera_information;
import com.MAVLink.common.msg_camera_settings;
import com.MAVLink.common.msg_command_ack;
import com.MAVLink.common.msg_gimbal_device_attitude_status;
import com.MAVLink.common.msg_statustext;
import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * PHOTO and recording on the camera's card through the Pixhawk (round 2): the commands ArduRover 4.7.3 takes, the
 * camera's state read back (CAMERA_SETTINGS' mode, its failure texts), never assumed; one record toggle at a time.
 */
class CamPartRecordTest {
    @TempDir
    Path dir;

    private final FakeMavPort port = new FakeMavPort();
    private final AtomicLong now = new AtomicLong(10_000);
    private GimbalControl gimbal;
    private FakeCamHost host;
    private CamPart part;

    private void make() {
        gimbal = new GimbalControl(port, new GimbalControl.Options(), now::get);
        host = new FakeCamHost(dir);
        host.fc.throttleOnOutput2();
        host.fc.params.put("CAM1_TYPE", 4f);
        part = new CamPart(gimbal, now::get);
        part.start(host);
    }

    private void tick(long ms) {
        long end = now.get() + ms;
        while (now.get() < end) {
            part.tick(now.get());
            now.addAndGet(100);
        }
        part.tick(now.get());
    }

    private RoverCamWire.State entry() {
        RoverWire.State s = new RoverWire.State();
        part.fill(s, now.get());
        return RoverCamWire.State.of(s);
    }

    private void cameraSays(boolean recording) {
        msg_camera_settings m = new msg_camera_settings();
        m.mode_id = (short) (recording ? 1 : 0);
        m.zoomLevel = 0;
        m.focusLevel = Float.NaN;
        host.fc.deliver(m);
    }

    private void ack(int command, int result) {
        msg_command_ack a = new msg_command_ack();
        a.command = command;
        a.result = (short) result;
        host.fc.deliver(a);
    }

    private void text(String s) {
        msg_statustext m = new msg_statustext();
        byte[] b = s.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(b, 0, m.text, 0, Math.min(b.length, m.text.length));
        host.fc.deliver(m);
    }

    private int sent(int command) {
        return host.fc.commands(command).size();
    }

    @Test
    void photoIsOneImageStartCaptureAndTheCamerasFailureIsShown() {
        make();
        assertEquals(RoverWire.RESULT_DONE, part.set(RoverCamWire.SET_PHOTO, 1, now.get()));
        assertEquals(1, sent(CamPart.CMD_IMAGE_START));
        FakeCamHost.Cmd c = host.fc.commands(CamPart.CMD_IMAGE_START).get(0);
        assertEquals(0f, c.p()[0], "camera 0: all");
        assertEquals(0f, c.p()[1], "no interval");
        assertEquals(1f, c.p()[2], "one image");
        assertEquals(RoverCamWire.RESULT_NONE, entry().photoResult, "nothing said before the Pixhawk's answer");
        ack(CamPart.CMD_IMAGE_START, 0);
        assertEquals(0, entry().photoResult);
        assertEquals(1, entry().photoAnswers);
        assertEquals(1, entry().images, "one photo the Pixhawk accepted");
        text("Mount: Siyi failed to take picture"); // the camera's own word comes after the ack
        assertEquals(4, entry().photoResult, "FAILED");
        assertEquals(2, entry().photoAnswers, "a new answer");
        assertEquals(0, entry().images, "less the camera's failure");
    }

    @Test
    void photoWhileLockedOrUnansweredIsSaidSo() {
        make();
        host.locked = true;
        assertEquals(RoverWire.RESULT_REFUSED_LOCKED, part.set(RoverCamWire.SET_PHOTO, 1, now.get()));
        assertEquals(0, sent(CamPart.CMD_IMAGE_START), "the lock lets no camera command by");
        assertEquals(RoverCamWire.RESULT_NOT_SENT, entry().photoResult);
        host.locked = false;
        assertEquals(RoverWire.RESULT_DONE, part.set(RoverCamWire.SET_PHOTO, 1, now.get()));
        tick(CamPart.ACK_MS + 200);
        assertEquals(RoverCamWire.RESULT_NO_ANSWER, entry().photoResult);
        host.fc.alive = false;
        assertEquals(RoverWire.RESULT_NO_FC, part.set(RoverCamWire.SET_PHOTO, 1, now.get()));
    }

    @Test
    void recordsFromArmingToDisarmingByTheCamerasWord() {
        make();
        tick(1000);
        cameraSays(false);
        assertTrue(entry().has(RoverCamWire.FLAG_REPORTED));
        assertFalse(entry().has(RoverCamWire.FLAG_RECORDING));
        host.fc.armed = true;
        host.fc.disarmedKnown = false;
        tick(200);
        assertEquals(1, sent(CamPart.CMD_VIDEO_START), "armed: recording asked");
        ack(CamPart.CMD_VIDEO_START, 0);
        assertFalse(entry().has(RoverCamWire.FLAG_RECORDING), "not from the ack: from the camera's word");
        cameraSays(true);
        tick(2000);
        cameraSays(true);
        RoverCamWire.State e = entry();
        assertTrue(e.has(RoverCamWire.FLAG_RECORDING));
        assertEquals(2, e.recordS, 1);
        tick(5000);
        assertEquals(1, sent(CamPart.CMD_VIDEO_START), "once");
        host.fc.armed = false;
        host.fc.disarmedKnown = true;
        cameraSays(true);
        tick(200);
        assertEquals(1, sent(CamPart.CMD_VIDEO_STOP), "disarmed: stopped");
        cameraSays(false);
        assertFalse(entry().has(RoverCamWire.FLAG_RECORDING));
        assertEquals(RoverCamWire.UNKNOWN, entry().recordS);
    }

    @Test
    void neverASecondToggleBeforeTheCameraSaidWhatTheFirstDid() {
        make();
        cameraSays(false);
        assertEquals(RoverWire.RESULT_DONE, part.set(RoverCamWire.SET_RECORD, 1, now.get()));
        assertEquals(1, sent(CamPart.CMD_VIDEO_START));
        now.addAndGet(500);
        cameraSays(true);
        assertEquals(RoverWire.RESULT_DONE, part.set(RoverCamWire.SET_RECORD, 0, now.get()));
        assertEquals(0, sent(CamPart.CMD_VIDEO_STOP), "within 3 s of the start: it waits");
        tick(2000);
        cameraSays(true);
        assertEquals(0, sent(CamPart.CMD_VIDEO_STOP));
        tick(1000);
        assertEquals(1, sent(CamPart.CMD_VIDEO_STOP), "then it goes");
        cameraSays(false);
        tick(4000);
        cameraSays(false);
        assertEquals(1, sent(CamPart.CMD_VIDEO_STOP));
        // already so: nothing goes (the camera's one command is a toggle)
        assertEquals(RoverWire.RESULT_DONE, part.set(RoverCamWire.SET_RECORD, 0, now.get()));
        tick(4000);
        assertEquals(1, sent(CamPart.CMD_VIDEO_STOP));
        assertEquals(RoverWire.RESULT_BAD_VALUE, part.set(RoverCamWire.SET_RECORD, 5, now.get()));
    }

    @Test
    void theSwitchOffRecordsNothingAtArming() {
        make();
        part.set(RoverCamWire.SET_RECORD_WHEN_ARMED, 0, now.get());
        cameraSays(false);
        host.fc.armed = true;
        host.fc.disarmedKnown = false;
        tick(1000);
        assertEquals(0, sent(CamPart.CMD_VIDEO_START));
        assertFalse(entry().has(RoverCamWire.FLAG_RECORD_WHEN_ARMED));
    }

    @Test
    void theCamerasStateIsAskedEverySecondAndLockedToo() {
        make();
        host.fc.params.remove("CAM1_TYPE");
        tick(3000);
        assertEquals(0, sent(CamPart.CMD_REQUEST_MESSAGE), "no camera on the Pixhawk known: nothing asked");
        host.fc.params.put("CAM1_TYPE", 4f);
        host.locked = true;
        tick(3000);
        long settings = host.fc.commands(CamPart.CMD_REQUEST_MESSAGE).stream().filter(c -> c.p()[0] == CamPart.MSG_CAMERA_SETTINGS).count();
        assertTrue(settings >= 3 && settings <= 4, "once a second: " + settings);
        assertTrue(host.fc.commands(CamPart.CMD_REQUEST_MESSAGE).stream().anyMatch(c -> c.p()[0] == CamPart.MSG_CAMERA_INFORMATION));
        tick(CamPart.REPORT_FRESH_MS + 500);
        cameraSays(true);
        assertTrue(entry().has(RoverCamWire.FLAG_REPORTED));
        now.addAndGet(CamPart.REPORT_FRESH_MS + 1);
        assertFalse(entry().has(RoverCamWire.FLAG_REPORTED), "no word for 3 s: not known");
        assertFalse(entry().has(RoverCamWire.FLAG_RECORDING));
    }

    @Test
    void theModelSetsTheZoomScaleAndNoCardIsSaid() {
        make();
        msg_camera_information i = new msg_camera_information();
        byte[] name = "ZR10".getBytes(StandardCharsets.US_ASCII);
        for (int k = 0; k < name.length; k++) i.model_name[k] = name[k];
        host.fc.deliver(i);
        assertEquals("ZR10", part.model());
        msg_camera_settings z = new msg_camera_settings();
        z.zoomLevel = 100;
        z.focusLevel = Float.NaN;
        port.deliver(z); // the gimbal's own listener
        assertEquals(300, gimbal.getZoomX10(), "ZR10: 100 % is 30x (ArduRover's scale), not 10x");
        z.zoomLevel = (10 - 1) / 29f * 100;
        port.deliver(z);
        assertEquals(100, gimbal.getZoomX10(), "the optical end, 10x");
        assertEquals(6, CamPart.zoomMaxFor("A8"));
        assertEquals(0, CamPart.zoomMaxFor("something"));
        text("Siyi: recording NO CARD!");
        assertTrue(entry().has2(RoverCamWire.FLAG2_NO_CARD));
        cameraSays(true);
        assertFalse(entry().has2(RoverCamWire.FLAG2_NO_CARD), "recording: a card is there");
    }

    @Test
    void aDeadGimbalsRecordingWordIsNotKnown() {
        make();
        msg_gimbal_device_attitude_status a = new msg_gimbal_device_attitude_status();
        a.q = GimbalControlTest.quat(180, -10, 170);
        a.flags = 44;
        a.delta_yaw = Float.NaN;
        a.delta_yaw_velocity = Float.NaN;
        a.gimbal_device_id = 1;
        for (int k = 0; k <= 6; k++) {
            port.deliver(a);
            cameraSays(true);
            now.addAndGet(1000);
        }
        port.deliver(a);
        cameraSays(true);
        RoverCamWire.State e = entry();
        assertTrue(e.has(RoverCamWire.FLAG_GIMBAL_FROZEN));
        assertFalse(e.has(RoverCamWire.FLAG_REPORTED), "the Pixhawk's copy of a dead camera's state is no word");
        assertFalse(e.has(RoverCamWire.FLAG_RECORDING));
    }
}
