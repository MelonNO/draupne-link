package de.droiddrone.pc.sitl;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.pc.rover.PadState;
import de.droiddrone.rover.RoverRules;

import java.nio.file.Path;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Round 7, "Steering is backwards" (SITL instance 44 only): the software's sign through the whole chain - the pad's
 * left stick through the PC (PadMapper, DriveInput, ControlLink), the Pi program and ArduRover with the real rover's
 * values ({@link RoverChainRig#REAL_DRIVING}, PILOT_STEER_TYPE 0) - with SITL's rover model as the judge of where the
 * rover goes:
 * <ul>
 *   <li>stick right driving forwards: RC1 above 1500, output 1 above 1500, the heading grows (turns right) - MANUAL and
 *       SPEED;</li>
 *   <li>stick right reversing: as a car - the wheels still to the right (output 1 above 1500), so the nose swings left
 *       (the heading falls) - MANUAL and SPEED;</li>
 *   <li>{@code SERVO1_REVERSED 1} written while driving: RC1 and what the Pi sends are unchanged, output 1 is mirrored
 *       about 1500 (3000 - the old value), the Pi does not take it as a change of its stick map (no HOLD) and the rover
 *       stays armed in MANUAL. SITL's model has its servo mounted the normal way, so here the rover now turns LEFT - on the
 *       real rover, whose servo sits the other way round, the same mirrored output turns it right.</li>
 * </ul>
 * gradlew roverSitl --tests '*RoverSteerSignSitlTest*' (tag roversitl, never in the normal suite). About two minutes.
 */
@Tag("roversitl")
class RoverSteerSignSitlTest {
    static final int INSTANCE = 44;
    /** Left stick this far right (0..1), the trigger this far in: a steady turn, not SITL's model spinning on the spot. */
    static final float RIGHT = 0.5f, TRIGGER = 0.6f;
    @TempDir
    Path state;

    /** What one turn showed. */
    record Turn(double yawDeg, double speedMs, int rc1, int sent1, int out1) {}

    private static Turn turn(RoverChainRig r, int dir, long ms) throws InterruptedException {
        r.pad(RoverChainRig.trigger(dir, TRIGGER, RIGHT));
        Thread.sleep(1000); // moving, the wheels turned
        double y0 = r.yawSum;
        for (long end = System.currentTimeMillis() + ms; System.currentTimeMillis() < end; Thread.sleep(250)) {
            System.out.printf("SITL sign trace: %s RC1 %d out1 %d out2 %d heading %.1f (turned %.1f) %.2f m/s%n",
                    RoverRules.modeName(r.mode), r.rc1, r.out1, r.out2, r.yawDeg, r.yawSum - y0, r.fwdMs);
        }
        int[] sent = r.pi.sticks().lastSent();
        Turn t = new Turn(r.yawSum - y0, r.fwdMs, r.rc1, sent == null ? -1 : sent[0], r.out1);
        r.stop();
        System.out.println("SITL sign: " + (dir > 0 ? "forwards" : "reversing") + ", stick right " + RIGHT + " in "
                + RoverRules.modeName(r.mode) + ": " + t);
        return t;
    }

    @Test
    void stickRightTurnsRightForwardsSteersLikeACarReversingAndServo1ReversedFlipsOnlyTheOutput() throws Exception {
        Assumptions.assumeTrue(RoverSitl.installed(), "ArduRover SITL not installed");
        Assumptions.assumeFalse(RoverSitl.portTaken(RoverSitl.consolePort(INSTANCE)), "SITL instance 44 is in use");
        try (RoverChainRig r = new RoverChainRig(INSTANCE, RoverChainRig.REAL_DRIVING, state)) {
            r.armInManual();
            r.limit(40);

            Turn mf = turn(r, +1, 2000);
            assertTrue(mf.speedMs() > 0.5, "MANUAL forwards: moving forwards " + mf);
            assertTrue(mf.rc1() > 1550 && mf.sent1() > 1550, "MANUAL forwards: stick right reaches ArduRover above 1500 " + mf);
            assertTrue(mf.out1() > 1550, "MANUAL forwards: output 1 above 1500 (SERVO1_REVERSED 0) " + mf);
            assertTrue(mf.yawDeg() > 20, "MANUAL forwards, stick right: the heading grows (turns right) " + mf);

            Turn mr = turn(r, -1, 2000);
            assertTrue(mr.speedMs() < -0.5, "MANUAL reversing: moving backwards " + mr);
            assertEquals(mf.rc1(), mr.rc1(), 2, "the same stick, the same RC1 " + mr);
            assertTrue(mr.out1() > 1550, "MANUAL reversing, stick right: the wheels still right, as a car " + mr);
            assertTrue(mr.yawDeg() < -20, "MANUAL reversing, stick right: the nose swings left (heading falls), as a car " + mr);

            r.speedMode();
            Turn sf = turn(r, +1, 2000);
            assertTrue(sf.speedMs() > 0.3, "SPEED forwards: moving forwards " + sf);
            assertTrue(sf.rc1() > 1550, "SPEED forwards: stick right above 1500 " + sf);
            assertTrue(sf.yawDeg() > 20, "SPEED forwards, stick right: the heading grows (turns right) " + sf);
            Turn sr = turn(r, -1, 2000);
            assertTrue(sr.speedMs() < -0.3, "SPEED reversing: moving backwards " + sr);
            assertTrue(sr.yawDeg() < -20, "SPEED reversing, stick right: the nose swings left, as a car " + sr);

            // back to MANUAL (the click at rest), then the coordinator's fix on the Pixhawk: SERVO1_REVERSED 1
            r.hold(PadState.rest().press(PadState.LEFT_THUMB, true), 100);
            r.hold(PadState.rest(), 100);
            de.droiddrone.testing.Waits.waitFor(() -> r.mode == RoverRules.MODE_MANUAL, 5000, "MANUAL again", r.texts);
            Thread.sleep(300);
            assertEquals(1f, r.sitl.fc.setParam("SERVO1_REVERSED", 1f, 3000), 0.01f, "SERVO1_REVERSED 1 written");
            Turn rf = turn(r, +1, 2000);
            assertEquals(mf.rc1(), rf.rc1(), 2, "SERVO1_REVERSED 1: RC1 (the input) unchanged " + rf);
            assertEquals(mf.sent1(), rf.sent1(), 2, "SERVO1_REVERSED 1: what the Pi sends unchanged " + rf);
            assertEquals(3000 - mf.out1(), rf.out1(), 3, "SERVO1_REVERSED 1: output 1 mirrored about 1500 " + rf + " (before " + mf + ")");
            assertTrue(rf.yawDeg() < -20, "SERVO1_REVERSED 1 on SITL's normally mounted servo: it now turns left " + rf);
            assertFalse(r.pi.sticks().mapChanged(), "SERVO1_REVERSED is not the Pi's stick map: no HOLD for it");
            assertTrue(r.armed && r.mode == RoverRules.MODE_MANUAL, "still armed in MANUAL: " + RoverRules.modeName(r.mode));
            System.out.println("SITL sign: proven - forwards right " + mf + ", reversing " + mr + ", SPEED " + sf + " / " + sr
                    + ", SERVO1_REVERSED 1 " + rf);
        }
    }
}
