package de.droiddrone.rover.pi.cam;

import com.MAVLink.common.msg_command_long;
import com.MAVLink.enums.MAV_CMD;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 2, follow-ups: an absolute aim for the overwatch's SWEEP (lookAt, through the same look command, inside the
 * mount's limits, never over a pilot's recent move), and LOOK BACK / LOOK FORWARD that hold while the camera stick
 * that was already moving is still held (the pad's aims come 20 a second beside the button's own).
 */
class GimbalLookAtTest {
    private static final int LOOK = MAV_CMD.MAV_CMD_DO_GIMBAL_MANAGER_PITCHYAW;

    private final FakeMavPort port = new FakeMavPort();
    private final AtomicLong now = new AtomicLong(1_000_000);

    private GimbalControl make() {
        GimbalControl g = new GimbalControl(port, new GimbalControl.Options(), now::get);
        g.setLimits(-135, 135, -90, 25);
        return g;
    }

    private static RoverWire.Aim stick(int yaw, int pitch) {
        RoverWire.Aim a = new RoverWire.Aim();
        a.yawRate = yaw;
        a.pitchRate = pitch;
        return a;
    }

    private static RoverWire.Aim back() {
        RoverWire.Aim a = new RoverWire.Aim();
        a.lookBack = true;
        return a;
    }

    private static RoverWire.Aim forward(int yaw) {
        RoverWire.Aim a = new RoverWire.Aim();
        a.lookForward = true;
        a.yawRate = yaw;
        return a;
    }

    @Test
    void lookAtIsOneLookCommandInsideTheLimits() {
        GimbalControl g = make();
        assertTrue(g.lookAt(40, -10, 0));
        msg_command_long c = port.lastCommand(LOOK);
        assertEquals(-10f, c.param1, "pitch");
        assertEquals(40f, c.param2, "yaw against the nose");
        assertEquals(0f, c.param5, "flags 0: the vehicle's frame");
        assertTrue(g.lookAt(170, 60, 10));
        assertEquals(135f, port.lastCommand(LOOK).param2, "inside the mount's yaw limit");
        assertEquals(25f, port.lastCommand(LOOK).param1, "and its pitch limit");
        assertTrue(g.lookAt(-200, 0, 20));
        assertEquals(135f, port.lastCommand(LOOK).param2, "-200 is 160 round: the limit");
        assertFalse(g.lookAt(Double.NaN, 0, 30));
        assertEquals(0, g.pilotMoves(), "not the pilot's move");
    }

    @Test
    void aPilotsMoveWinsOverLookAt() {
        GimbalControl g = make();
        g.onAim(stick(50, 0), 0);
        assertFalse(g.lookAt(40, 0, 10), "the stick moves now");
        g.onAim(stick(0, 0), 100);
        assertFalse(g.lookAt(40, 0, 1000), "just let go: the pilot's aim stands");
        int looks = port.commands(LOOK).size();
        assertFalse(g.lookAt(40, 0, GimbalControl.PILOT_HOLDS_LOOK_AT_MS - 1), "counted from the stick's last move (0)");
        assertEquals(looks, port.commands(LOOK).size());
        assertTrue(g.lookAt(40, 0, GimbalControl.PILOT_HOLDS_LOOK_AT_MS), "long enough after it: the sweep goes on");
    }

    @Test
    void lookAtWhileLockedIsSaidNotDone() {
        GimbalControl g = new GimbalControl(new MavPort() {
            @Override
            public void send(com.MAVLink.Messages.MAVLinkMessage m) {
            }

            @Override
            public java.util.concurrent.CompletableFuture<Integer> command(msg_command_long cmd) {
                return java.util.concurrent.CompletableFuture.completedFuture(-1); // not sent: as FcMavPort when locked
            }

            @Override
            public void on(int msgId, java.util.function.Consumer<com.MAVLink.Messages.MAVLinkMessage> listener) {
            }
        }, new GimbalControl.Options(), now::get);
        g.setLimits(-135, 135, -90, 25);
        assertFalse(g.lookAt(40, 0, 0));
    }

    /** The stick moving (an aim every 50 ms), LOOK BACK pressed between: it turns, and the held stick does not undo it. */
    @Test
    void lookBackHoldsWhileTheStickThatWasMovingIsHeld() {
        GimbalControl g = make();
        long t = 0;
        for (int i = 0; i < 5; i++, t += 50) g.onAim(stick(60, 0), t);
        int rates = port.pitchYaws().size();
        g.onAim(back(), t + 10); // the screen's button, its own aim beside the pad's
        assertEquals(1, port.commands(LOOK).size());
        assertEquals(135f, port.lastCommand(LOOK).param2);
        for (int i = 0; i < 10; i++, t += 50) g.onAim(stick(60, 0), t + 50);
        assertEquals(rates, port.pitchYaws().size(), "the held stick sends no rate over the look back");
        assertFalse(g.moving(), "the camera's own turn to the back, no rate");
        g.onAim(stick(0, 0), t + 100); // centred
        g.onAim(stick(-40, 0), t + 150); // a new move: the stick's again
        assertEquals(rates + 1, port.pitchYaws().size());
        assertTrue(g.moving());
    }

    /** Let go, LOOK BACK, then a new stick move after a pause: the move works (the pad sends nothing while at rest). */
    @Test
    void justReleasedThenLookBackThenANewMove() {
        GimbalControl g = make();
        g.onAim(stick(60, 0), 0);
        g.onAim(stick(0, 0), 50); // the pad's one release aim
        int rates = port.pitchYaws().size();
        g.onAim(back(), 60);
        assertEquals(1, port.commands(LOOK).size(), "taken at once after the release");
        g.onAim(stick(30, 0), 60 + new GimbalControl.Options().watchdogMs + 50);
        assertEquals(rates + 1, port.pitchYaws().size(), "a new move after the pause turns the camera");
    }

    @Test
    void lookForwardHoldsTheSameWay() {
        GimbalControl g = make();
        g.onAim(stick(60, 0), 0);
        g.onAim(forward(60), 50); // DriveInput's way: the flag with the stick's rates
        assertEquals(1, port.commands(LOOK).size());
        int rates = port.pitchYaws().size();
        g.onAim(stick(60, 0), 100);
        g.onAim(stick(60, 0), 150);
        assertEquals(rates, port.pitchYaws().size(), "the held stick does not undo LOOK FORWARD");
    }
}
