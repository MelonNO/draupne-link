package de.droiddrone.rover.pi.cam;

import com.MAVLink.common.msg_camera_settings;
import com.MAVLink.enums.MAV_RESULT;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 5, the pilot: "The ZR10 specifies 10X zoom however I am not able to zoom this far." What was ours: the zoom
 * read back on the 10x scale until the camera named its model (the optical end, 31 % of ArduPilot's 30x hybrid range,
 * then showed as 3.8x), and a zoom command the Pixhawk did not answer in time held every new zoom start back for 5 s.
 */
class ZoomReachTest {
    @TempDir
    Path dir;

    private final FakeMavPort port = new FakeMavPort();
    private final AtomicLong now = new AtomicLong(1_000_000);

    private static RoverWire.Aim zoom(int rate) {
        RoverWire.Aim a = new RoverWire.Aim();
        a.zoomRate = rate;
        return a;
    }

    @Test
    void theOpticalEndReadsTenTimesBeforeTheCameraNamesItsModel() {
        GimbalControl g = new GimbalControl(port, new GimbalControl.Options(), now::get);
        CamPart part = new CamPart(g, now::get);
        part.start(new FakeCamHost(dir)); // the rover's camera is a ZR10: its scale until it says otherwise
        msg_camera_settings s = new msg_camera_settings();
        s.zoomLevel = (10 - 1) / 29f * 100; // ArduPilot: 100 % is the ZR10's 30x hybrid end
        s.focusLevel = Float.NaN;
        port.deliver(s);
        assertEquals(100, g.getZoomX10(), "the optical end: 10.0x, not 3.8x");
        s.zoomLevel = 100;
        port.deliver(s);
        assertEquals(300, g.getZoomX10(), "the hybrid end: 30.0x");
    }

    @Test
    void aZoomTheFlightControllerDidNotAnswerDoesNotHoldTheNextOneBack() {
        GimbalControl g = new GimbalControl(port, new GimbalControl.Options(), now::get);
        port.result = -1; // no COMMAND_ACK within the port's second (a busy link), not a refusal
        g.onAim(zoom(100), 0);
        g.onAim(zoom(0), 100);
        port.result = MAV_RESULT.MAV_RESULT_ACCEPTED;
        g.onAim(zoom(100), 200); // RB again at once
        assertEquals(3, port.zooms().size(), "the start goes: only the Pixhawk's own refusal holds starts back");
        assertEquals(1f, port.zooms().get(2).param2);
        assertEquals(0, g.zoomRefused());
    }
}
