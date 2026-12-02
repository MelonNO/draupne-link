package de.droiddrone.rover.pi.cam;

import com.MAVLink.common.msg_camera_information;
import com.MAVLink.common.msg_camera_settings;
import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.PiPart;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 6, the pilot: "Make the recording button and photo button the same for rover as it is on drones" - no photo and
 * no recording on the camera's card any more (the PC records the picture and takes stills as for a drone). What stays
 * of the round-2 part: the camera's model sets the zoom scale, CAMERA_SETTINGS is asked once a second for the zoom.
 */
class CamPartNoCardTest {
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

    @Test
    @SuppressWarnings("deprecation")
    void photoRecordAndRecordWhenArmedAreNoLongerThisPartsAndArmingRecordsNothing() {
        make();
        assertEquals(PiPart.NOT_MINE, part.set(RoverCamWire.SET_PHOTO, 1, now.get()), "the Pi answers: unknown item");
        assertEquals(PiPart.NOT_MINE, part.set(RoverCamWire.SET_RECORD, 1, now.get()));
        assertEquals(PiPart.NOT_MINE, part.set(RoverCamWire.SET_RECORD_WHEN_ARMED, 1, now.get()));
        host.fc.armed = true;
        tick(3000);
        host.fc.armed = false;
        tick(3000);
        assertEquals(0, host.fc.commands(2000).size(), "no IMAGE_START_CAPTURE");
        assertEquals(0, host.fc.commands(2500).size() + host.fc.commands(2501).size(), "no VIDEO_START / STOP at arming or disarming");
        RoverCamWire.State e = entry();
        assertFalse(e.has(RoverCamWire.FLAG_RECORD_WHEN_ARMED));
        assertFalse(e.has(1) || e.has(2), "the card's REC flags are never set");
        byte[] wire = e.encode();
        assertEquals(0, wire[1], "the reserved bytes say 'none' to an older PC");
        assertEquals((byte) 0xFF, wire[2]);
        assertEquals((byte) RoverCamWire.RESULT_NONE, wire[6]);
        assertEquals((byte) RoverCamWire.RESULT_NONE, wire[8]);
    }

    @Test
    void theModelSetsTheZoomScale() {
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
    }

    @Test
    void theZoomLevelIsAskedEverySecondOnceThereIsACamera() {
        make();
        host.fc.params.remove("CAM1_TYPE");
        tick(3000);
        assertEquals(0, host.fc.commands(CamPart.CMD_REQUEST_MESSAGE).size(), "no camera on the Pixhawk known: nothing asked");
        host.fc.params.put("CAM1_TYPE", 4f);
        tick(3000);
        long settings = host.fc.commands(CamPart.CMD_REQUEST_MESSAGE).stream().filter(c -> c.p()[0] == CamPart.MSG_CAMERA_SETTINGS).count();
        assertTrue(settings >= 3 && settings <= 4, "once a second: " + settings);
        assertTrue(host.fc.commands(CamPart.CMD_REQUEST_MESSAGE).stream().anyMatch(c -> c.p()[0] == CamPart.MSG_CAMERA_INFORMATION));
    }
}
