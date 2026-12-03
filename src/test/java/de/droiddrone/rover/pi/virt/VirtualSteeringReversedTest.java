package de.droiddrone.rover.pi.virt;

import com.MAVLink.common.msg_param_set;
import de.droiddrone.rover.RoverRules;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 11 (ROVER > BOOT > STEERING REVERSED): the made-up ArduRover mirrors its steering output when that output's
 * SERVOn_REVERSED is 1, as ArduRover does (RoverSteerSignSitlTest: output 1 mirrored about 1500, SITL's servo the normal
 * way round turns left) - so DEMO, the tour and the tests can try the switch without hardware. The input (RC1) is not
 * touched; the steering output is found by its function, also when it is not output 1.
 */
class VirtualSteeringReversedTest {
    final VirtualArduRoverTest h = new VirtualArduRoverTest();

    void set(String name, float value) {
        byte[] id = new byte[16];
        byte[] b = name.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(b, 0, id, 0, b.length);
        h.send(new msg_param_set(value, (short) 1, (short) 1, id, (short) 9, 255, 1, true), 255);
        h.drain();
    }

    void armedManual(VirtualArduRover.Options o) {
        h.up(o);
        h.run(4000, new int[]{1500, 1500});
        assertEquals(0, h.mode(RoverRules.MODE_MANUAL));
        assertEquals(0, h.arm(), String.valueOf(h.fc.texts()));
    }

    @Test
    void reversed_theSteeringOutputMirrored_itTurnsLeftWithTheStickRight_andBack() {
        armedManual(new VirtualArduRover.Options());
        h.run(1500, new int[]{1900, 1700});
        VirtualArduRover.Snapshot normal = h.s();
        assertTrue(normal.servo()[0] > 1700, "stick right: output 1 above 1500 " + normal.servo()[0]);
        assertTrue(normal.yawRateDegS() > 10, "turns right: " + normal.yawRateDegS());

        set("SERVO1_REVERSED", 1);
        assertEquals(1f, h.fc.paramNow("SERVO1_REVERSED"));
        h.run(1500, new int[]{1900, 1700});
        VirtualArduRover.Snapshot rev = h.s();
        assertEquals(3000 - normal.servo()[0], rev.servo()[0], 2, "output 1 mirrored about 1500");
        assertEquals(normal.rcIn()[1], rev.rcIn()[1], "RC1, the input, unchanged");
        assertTrue(rev.yawRateDegS() < -10, "the same stick: it now turns left " + rev.yawRateDegS());

        set("SERVO1_REVERSED", 0);
        h.run(1500, new int[]{1900, 1700});
        assertTrue(h.s().servo()[0] > 1700 && h.s().yawRateDegS() > 10, "back: right again " + h.s().yawRateDegS());
    }

    @Test
    void steeringOnOutput2_itsOwnReversedCounts() {
        VirtualArduRover.Options o = new VirtualArduRover.Options();
        o.params.put("SERVO1_FUNCTION", 70f);
        o.params.put("SERVO2_FUNCTION", 26f);
        armedManual(o);
        set("SERVO1_REVERSED", 1); // the throttle's output: not the steering
        h.run(1500, new int[]{1900, 1700});
        assertTrue(h.s().yawRateDegS() > 10, "output 1 is not the steering: still right " + h.s().yawRateDegS());
        set("SERVO1_REVERSED", 0);
        set("SERVO2_REVERSED", 1);
        h.run(1500, new int[]{1900, 1700});
        assertTrue(h.s().servo()[1] < 1300, "output 2 mirrored " + h.s().servo()[1]);
        assertTrue(h.s().yawRateDegS() < -10, "the steering's output reversed: left " + h.s().yawRateDegS());
    }
}
