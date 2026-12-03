package de.droiddrone.pc.sitl;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.rover.RoverRules;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Round 7, the bench step for the ESC's neutral band (wheels off the ground): the one MAVLink command it rests on, tried
 * on ArduRover 4.7.3 with the real rover's values and the Pi program running as on the rover (SITL instance 44) -
 * MAV_CMD_DO_MOTOR_TEST (209): param1 1 = the throttle, param2 1 = a PWM value, param3 the value (us), param4 the
 * seconds. What it does: the throttle output at exactly that value for that long, ArduRover arming itself for it and
 * disarming after; the steering output stays at 1500; nothing of the Pi's is needed for it or gets in its way.
 * gradlew roverSitl --tests '*RoverEscBandBenchSitlTest*'. About two minutes.
 */
@Tag("roversitl")
class RoverEscBandBenchSitlTest {
    static final int INSTANCE = 44;
    @TempDir
    Path state;

    /** Output 2 seen during the test, ms since the command's answer. */
    record Seen(int ack, int out2Min, int out2Max, int out1Max, boolean armedDuring, long backAtMs, boolean disarmedAfter) {}

    private static Seen motorTest(RoverChainRig r, int pwm, int seconds) throws Exception {
        long t0 = System.nanoTime();
        int ack = r.sitl.fc.command(209, 1, 1, pwm, seconds, 0, 0, 0, 3000);
        int min = 9999, max = 0, s1 = 0;
        boolean armed = false;
        long back = -1;
        long end = System.currentTimeMillis() + seconds * 1000L + 2500;
        while (System.currentTimeMillis() < end) {
            long ms = (System.nanoTime() - t0) / 1_000_000;
            int o2 = r.out2;
            if (ms > 300 && ms < seconds * 1000L - 200) { // well inside the test
                min = Math.min(min, o2);
                max = Math.max(max, o2);
                s1 = Math.max(s1, Math.abs(r.out1 - 1500));
                armed |= r.armed;
            }
            if (ms > seconds * 1000L && back < 0 && Math.abs(o2 - 1500) <= 2) back = ms;
            Thread.sleep(20);
        }
        Seen s = new Seen(ack, min, max, s1, armed, back, !r.armed);
        System.out.println("SITL motor test " + pwm + " us " + seconds + " s: " + s + " - ArduRover said "
                + r.texts.subList(Math.max(0, r.texts.size() - 4), r.texts.size()));
        return s;
    }

    @Test
    void theMotorTestHoldsTheThrottleOutputAtAValueWithThePiRunning() throws Exception {
        Assumptions.assumeTrue(RoverSitl.installed(), "ArduRover SITL not installed");
        Assumptions.assumeFalse(RoverSitl.portTaken(RoverSitl.consolePort(INSTANCE)), "SITL instance 44 is in use");
        try (RoverChainRig r = new RoverChainRig(INSTANCE, RoverChainRig.REAL_DRIVING, state)) {
            assertTrue(r.sitl.awaitPreArm(90_000), "pre-arm: " + r.texts);
            Thread.sleep(1000);
            assertFalse(r.armed, "disarmed before");
            int disarmsBefore = r.pi.sticks().disarmAsked();
            for (int pwm : List.of(1540, 1460)) {
                Seen s = motorTest(r, pwm, 2);
                assertEquals(0, s.ack(), "DO_MOTOR_TEST accepted: " + s);
                assertEquals(pwm, s.out2Min(), 2, "output 2 held at the value: " + s);
                assertEquals(pwm, s.out2Max(), 2, "output 2 held at the value: " + s);
                assertTrue(s.out1Max() <= 2, "steering stays at 1500: " + s);
                assertTrue(s.backAtMs() > 0, "output 2 back at 1500 after the test: " + s);
                assertTrue(s.disarmedAfter(), "disarmed after the test: " + s);
                Thread.sleep(1500);
            }
            assertEquals(disarmsBefore, r.pi.sticks().disarmAsked(), "the Pi asked no DISARM in the way");
            assertTrue(r.mode == RoverRules.MODE_HOLD || r.mode == RoverRules.MODE_MANUAL, "mode " + RoverRules.modeName(r.mode));
        }
    }
}
