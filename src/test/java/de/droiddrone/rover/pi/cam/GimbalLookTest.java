package de.droiddrone.rover.pi.cam;

import com.MAVLink.common.msg_command_long;
import com.MAVLink.common.msg_gimbal_manager_set_pitchyaw;
import com.MAVLink.enums.GIMBAL_MANAGER_FLAGS;
import com.MAVLink.enums.MAV_CMD;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 2: the camera follows the nose, LOOK BACK on a mount that turns far enough, the reversing rule's own looks, and
 * how the pilot's moves are counted for it.
 */
class GimbalLookTest {
    private static final int LOOK = MAV_CMD.MAV_CMD_DO_GIMBAL_MANAGER_PITCHYAW;

    private final FakeMavPort port = new FakeMavPort();
    private final AtomicLong now = new AtomicLong(1_000_000);
    private final GimbalControl.Options opt = new GimbalControl.Options();

    private GimbalControl make() {
        return new GimbalControl(port, opt, now::get);
    }

    private static RoverWire.Aim aim(int yaw, int pitch, int zoom) {
        RoverWire.Aim a = new RoverWire.Aim();
        a.yawRate = yaw;
        a.pitchRate = pitch;
        a.zoomRate = zoom;
        return a;
    }

    private static RoverWire.Aim look(boolean forward, boolean back) {
        RoverWire.Aim a = new RoverWire.Aim();
        a.lookForward = forward;
        a.lookBack = back;
        return a;
    }

    /**
     * "Camera follows the nose": every aim goes in the vehicle's frame - the rate stream without YAW_LOCK, the look
     * commands with flags 0 - so ArduPilot keeps the yaw against the nose and the camera turns with the rover.
     */
    @Test
    void theCameraFollowsTheNoseByDefault() {
        GimbalControl g = make();
        g.onAim(aim(50, 20, 0), 0);
        msg_gimbal_manager_set_pitchyaw m = port.lastPitchYaw();
        assertEquals(0, m.flags & GIMBAL_MANAGER_FLAGS.GIMBAL_MANAGER_FLAGS_YAW_LOCK, "no yaw lock: yaw against the nose");
        g.onAim(aim(0, 0, 0), 50);
        g.onAim(look(true, false), 100);
        msg_command_long c = port.lastCommand(LOOK);
        assertEquals(0f, c.param5, "look command: flags 0");
        g.setLimits(-135, 135, -90, 25);
        g.onAim(look(false, true), 500);
        assertEquals(0f, port.lastCommand(LOOK).param5);
        assertFalse(opt.earthFrameYaw, "the default");
    }

    @Test
    void lookBackGoesAsFarAsTheMountTurns() {
        GimbalControl g = make();
        g.setLimits(-135, 135, -90, 25);
        assertTrue(g.lookBackAvailable());
        assertEquals(135, g.lookBackYaw(), 1e-9);
        g.onAim(look(false, true), 0);
        assertEquals(135f, port.lastCommand(LOOK).param2, "180 is past the end: as far as it turns");
        assertEquals(0f, port.lastCommand(LOOK).param1, "level");
        assertEquals(0, g.lookBackRefused());
        // a mount that turns further one way: that way
        g.setLimits(-160, 80, -90, 25);
        assertEquals(-160, g.lookBackYaw(), 1e-9);
        g.setLimits(-80, 80, -90, 25);
        assertFalse(g.lookBackAvailable(), "the rover's mount as set last night: 80 either way is no look back");
        assertTrue(Double.isNaN(g.lookBackYaw()));
        g.setLimits(-119, 119, -90, 25);
        assertFalse(g.lookBackAvailable());
        assertEquals(135, GimbalControl.reachDeg(-135, 135));
        assertEquals(0, GimbalControl.reachDeg(Double.NaN, Double.NaN));
    }

    /** A held button counts as let go once no aim came for the watchdog's time: a second press later turns it again. */
    @Test
    void aSecondLookForwardAfterAPauseTurnsTheCameraAgain() {
        GimbalControl g = make();
        g.onAim(look(true, false), 0);
        assertEquals(1, port.commands(LOOK).size());
        g.onAim(look(true, false), 100); // held: not again
        assertEquals(1, port.commands(LOOK).size());
        g.onAim(look(true, false), 1000); // pressed again after a pause (the screen's button sends one aim)
        assertEquals(2, port.commands(LOOK).size());
        g.setLimits(-135, 135, -90, 25);
        g.onAim(look(false, true), 2000);
        g.onAim(look(false, true), 3000);
        assertEquals(4, port.commands(LOOK).size(), "LOOK BACK the same");
    }

    @Test
    void theReversingRulesOwnLooks() {
        GimbalControl g = make();
        assertFalse(g.autoLook(true), "limits not known: no look back");
        assertEquals(0, port.commands(LOOK).size());
        g.setLimits(-135, 135, -90, 25);
        assertTrue(g.autoLook(true));
        assertEquals(135f, port.lastCommand(LOOK).param2);
        assertEquals(0f, port.lastCommand(LOOK).param1, "level: the way behind, not the ground");
        assertTrue(g.autoLook(false));
        assertEquals(0f, port.lastCommand(LOOK).param2);
        assertEquals(0, g.pilotMoves(), "the rule's own looks are not the pilot's");
    }

    @Test
    void thePilotsMovesAreCounted() {
        GimbalControl g = make();
        assertEquals(0, g.pilotMoves());
        g.onAim(aim(0, 0, 0), 0);
        assertEquals(0, g.pilotMoves(), "an all-zero aim moves nothing");
        g.onAim(aim(0, 0, 100), 50);
        assertEquals(0, g.pilotMoves(), "zoom does not turn the camera");
        g.onAim(aim(30, 0, 0), 100);
        int after = g.pilotMoves();
        assertTrue(after > 0);
        g.onAim(aim(0, 0, 0), 150);
        assertEquals(after, g.pilotMoves());
        g.onAim(look(true, false), 200);
        assertTrue(g.pilotMoves() > after, "LOOK FORWARD is the pilot's");
    }
}
