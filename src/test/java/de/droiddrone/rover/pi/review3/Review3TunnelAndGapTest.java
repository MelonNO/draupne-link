package de.droiddrone.rover.pi.review3;

import static org.junit.jupiter.api.Assertions.*;

import com.MAVLink.common.msg_set_position_target_global_int;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.testing.Waits;

import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Review 3: a guided target that is no position passes the tunnel; a self-driving mode the Pixhawk took while the Pi's
 * wire was out (the drive-back script's) goes on with the pilot back. FAIL on rover-int 132c2488: they prove findings.
 */
class Review3TunnelAndGapTest {
    @TempDir
    Path state;
    private PiRig rig;

    @AfterEach
    void down() {
        if (rig != null) rig.close();
    }

    /**
     * RoverPi.tunnelRefused lets SET_POSITION_TARGET_GLOBAL_INT through when its velocity and acceleration bits say
     * "ignore" (0x1F8) - but never looks at the position bits (0x7) or the yaw / yaw-rate bits (0x400, 0x800). With
     * the position ignored and a yaw rate given, ArduRover's GUIDED takes it as "turn at this rate" (its
     * handle_set_position_target_global_int: pos_ignore, vel_ignore, acc_ignore, yaw_ignore, !yaw_rate_ignore ->
     * set_desired_turn_rate_and_speed(rate, 0)): the rover spins in place - not "a position only" as the rule says.
     */
    @Test
    void aTurnRateTargetWithNoPositionPassesTheTunnel() throws Exception {
        rig = new PiRig().up(state, -1);
        rig.armedIn(RoverRules.MODE_GUIDED);
        Thread.sleep(400);
        assertNull(rig.pi.modeRefused(RoverRules.MODE_GUIDED), "GUIDED's own conditions hold (else the test proves nothing)");
        int typeMask = 0x7 | 0x38 | 0x1C0 | 0x400; // position, velocity, acceleration and yaw ignored: a yaw RATE only
        rig.pc.tunnel(new msg_set_position_target_global_int(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1.5f, typeMask, (short) 1, (short) 1,
                (short) 6, 255, 190, true).pack().encodePacket());
        Thread.sleep(500);
        assertTrue(rig.fc.sent(86).isEmpty(), "a turn-rate target (no position) reached the Pixhawk through the tunnel");
    }

    /**
     * The Pi's wire to the Pixhawk is out long enough for the Pixhawk's own drive back (draupne-driveback.lua: RC
     * failsafe HOLD, DRV_GONE_MS, DRV_WAIT, SMART_RTL), then back - the pilot's PC connected all along, its frames fresh.
     * The rover is driving itself in SMART_RTL that nobody on the PC asked for; the rover's rule for a link that returns
     * is HOLD and stay. The Pi asks nothing: the drive back goes on under a connected pilot (whose sticks now go out as
     * neutral, the mode not being a stick mode).
     */
    @Test
    void theScriptsDriveBackGoesOnWhenThePisWireReturns() throws Exception {
        rig = new PiRig().up(state, 30);
        rig.armedIn(RoverRules.MODE_MANUAL);
        Thread.sleep(300);
        rig.fc.silent = true; // the USB out: nothing either way
        Waits.waitFor(() -> !rig.pi.fcLink().alive(), 5000, "the Pixhawk gone for the Pi");
        rig.fc.mode = RoverRules.MODE_SMART_RTL; // meanwhile the script drove it back (armed)
        Thread.sleep(500);
        long holdsBefore = rig.fc.modeAsks(RoverRules.MODE_HOLD);
        rig.fc.silent = false;
        Waits.waitFor(() -> rig.pi.fcLink().alive() && rig.pi.fcLink().mode() == RoverRules.MODE_SMART_RTL, 3000, "the wire back");
        assertTrue(rig.pi.link().roverAware(), "the pilot connected all along");
        Thread.sleep(3000);
        assertTrue(rig.fc.modeAsks(RoverRules.MODE_HOLD) > holdsBefore,
                "the Pi's wire is back and the pilot is there, yet the rover drives itself on in "
                        + RoverRules.modeName(rig.fc.mode) + " with no HOLD asked");
    }
}
