package de.droiddrone.rover.pi.cam;

import com.MAVLink.common.msg_gimbal_device_attitude_status;
import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 6, the pilot: "When the gimbal is not rotated after a while, the arrow for the gimbal direction disappears,
 * make it always be there." A gimbal whose report stands still is not a dead one: the yaw dial's line and the map's
 * view cone stay, drawn from the last angles the rover reports.
 */
class GimbalStillTest {
    private final FakeMavPort port = new FakeMavPort();
    private final AtomicLong now = new AtomicLong(1_000_000);

    private static msg_gimbal_device_attitude_status still() {
        msg_gimbal_device_attitude_status m = new msg_gimbal_device_attitude_status();
        m.q = GimbalControlTest.quat(0, -10, 30);
        m.flags = 44;
        m.delta_yaw = Float.NaN;
        m.delta_yaw_velocity = Float.NaN;
        m.gimbal_device_id = 1;
        return m;
    }

    @Test
    void aGimbalNotMovedForAMinuteKeepsItsLine() {
        GimbalControl g = new GimbalControl(port, new GimbalControl.Options(), now::get);
        CamPart part = new CamPart(g, now::get);
        for (int i = 0; i <= 60; i++) { // once a second, the same to the bit: it simply is not moved
            port.deliver(still());
            now.addAndGet(1000);
        }
        port.deliver(still());
        assertTrue(g.hasGimbal(), "a still gimbal is a gimbal");
        assertFalse(g.gimbalDead());
        RoverWire.State s = new RoverWire.State();
        g.fill(s);
        assertTrue(s.has(RoverWire.FLAG_GIMBAL), "the yaw dial's line and the view cone stay");
        assertEquals(3000, s.gimbalYawCd, 50);
        part.fill(s, now.get());
        assertFalse(RoverCamWire.State.of(s).has(RoverCamWire.FLAG_GIMBAL_FROZEN));
    }
}
