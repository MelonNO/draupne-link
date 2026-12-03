package de.droiddrone.rover.pi.cam;

import com.MAVLink.common.msg_camera_settings;
import com.MAVLink.common.msg_command_long;
import com.MAVLink.enums.CAMERA_ZOOM_TYPE;
import com.MAVLink.enums.MAV_CMD;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 9 (R3): a sweep's zone keeps its zoom - the camera's zoom read back as the Pixhawk says it (percent of its range),
 * set back with the same SET_CAMERA_ZOOM as the pilot's rate zoom (its range form: nothing new reaches the Pixhawk that
 * can move the rover); and the pilot's hand-over at the last zone: his aiming no longer holds the sweep's first look
 * back for 30 s. The pilot's own zoom and stick still win.
 */
class GimbalZoneTest {
    private final FakeMavPort port = new FakeMavPort();
    private final AtomicLong now = new AtomicLong(100_000);

    private GimbalControl gimbal() {
        return new GimbalControl(port, new GimbalControl.Options(), now::get);
    }

    @Test
    void theZoomIsReadAsAPercentAndSetBackWithTheRangeZoom() {
        GimbalControl g = gimbal();
        assertTrue(Double.isNaN(g.getZoomPct()), "not known before the camera says it");
        msg_camera_settings s = new msg_camera_settings();
        s.zoomLevel = 37.5f;
        port.deliver(s);
        assertEquals(37.5, g.getZoomPct(), 1e-6);
        assertTrue(g.zoomTo(80));
        msg_command_long z = port.lastCommand(MAV_CMD.MAV_CMD_SET_CAMERA_ZOOM);
        assertEquals(CAMERA_ZOOM_TYPE.ZOOM_TYPE_RANGE, (int) z.param1);
        assertEquals(80f, z.param2, 1e-6);
        assertTrue(g.zoomTo(140));
        assertEquals(100f, port.lastCommand(MAV_CMD.MAV_CMD_SET_CAMERA_ZOOM).param2, 1e-6, "inside the range");
        assertFalse(g.zoomTo(Double.NaN));
        // the pilot zooms: the zone's zoom waits (his wins)
        RoverWire.Aim in = new RoverWire.Aim();
        in.zoomRate = 60;
        g.onAim(in, now.get());
        int before = port.zooms().size();
        assertFalse(g.zoomTo(10), "not over the pilot's zoom");
        assertEquals(before, port.zooms().size());
    }

    @Test
    void theHandOverLetsTheSweepsFirstLookGoAtOnce() {
        GimbalControl g = gimbal();
        RoverWire.Aim turn = new RoverWire.Aim();
        turn.yawRate = 50;
        g.onAim(turn, now.get());
        g.onAim(new RoverWire.Aim(), now.addAndGet(100)); // let go
        assertFalse(g.lookAt(30, -5, now.addAndGet(500)), "the pilot moved it half a second ago: held back");
        g.handOver();
        assertTrue(g.lookAt(30, -5, now.addAndGet(10)), "handed over: the first zone at once");
        int looks = port.commands(MAV_CMD.MAV_CMD_DO_GIMBAL_MANAGER_PITCHYAW).size();
        assertTrue(looks >= 1);
        g.onAim(turn, now.addAndGet(10)); // the pilot turns it again
        assertFalse(g.lookAt(-20, 0, now.addAndGet(100)), "his stick wins again");
    }
}
