package de.droiddrone.pc.sitl;

import de.droiddrone.rover.RoverRules;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The rover gate against real ArduRover (SITL, {@link RoverSitl}), loaded with the real Pixhawk's values
 * ({@link RoverSitlExperiments#PIXHAWK}: no RC receiver, throttle on RC channel 2): it says it is a ground rover
 * (MAV_TYPE 10), arms by command while the Pi's RC_CHANNELS_OVERRIDE holds steering and throttle at 1500, drives on a
 * throttle override of 1650 in MANUAL, stops on 1500, and stops in HOLD (4). Skipped where the SITL build is missing.
 * gradlew roverSitl --tests '*RoverSitlGateTest*' (tag roversitl, never in the normal suite). About a minute.
 */
@Tag("roversitl")
class RoverSitlGateTest {
    private final List<String> texts = new CopyOnWriteArrayList<>();

    private void until(BooleanSupplier ok, long ms, String what) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            if (ok.getAsBoolean()) return;
            Thread.sleep(50);
        }
        fail("waited " + ms + " ms for: " + what + " - ArduRover said: " + texts.subList(Math.max(0, texts.size() - 12), texts.size()));
    }

    @Test
    void roverArmsDrivesAndStops() throws Exception {
        Assumptions.assumeTrue(RoverSitl.installed(), "ArduRover SITL not installed");
        try (RoverSitl sitl = RoverSitl.start(RoverSitlExperiments.instance(), RoverSitlExperiments.PIXHAWK);
             RoverPi pi = new RoverPi(sitl.fc)) {
            var fc = sitl.fc;
            fc.onText(texts::add);
            AtomicInteger mavType = new AtomicInteger(-1);
            float[] speed = {0};
            fc.onPacket(p -> {
                if (p.msgid == 0) {
                    var h = new com.MAVLink.minimal.msg_heartbeat(p);
                    if (h.type != 6) mavType.set(h.type);
                } else if (p.msgid == 74) {
                    speed[0] = new com.MAVLink.common.msg_vfr_hud(p).groundspeed;
                }
            });
            until(() -> mavType.get() >= 0, 5000, "a heartbeat");
            assertTrue(RoverRules.isGround(mavType.get()), "MAV_TYPE " + mavType.get());
            assertEquals(RoverRules.MAV_TYPE_GROUND_ROVER, mavType.get());
            sitl.awaitReady(90_000);
            fc.stream(74, 10); // VFR_HUD
            fc.stream(0, 10); // HEARTBEAT: mode and armed within 0.1 s
            // the Pi: heartbeats, steering (ch1) and throttle (ch2, RCMAP_THROTTLE 2) at 1500
            pi.steerCh = 1;
            pi.throttleCh = 2;
            pi.steer = 1500;
            pi.throttle = 1500;
            pi.revive();
            assertTrue(sitl.awaitPreArm(60_000), "pre-arm checks: " + texts);
            assertEquals(0, fc.command(176, 1, RoverRules.MODE_MANUAL, 0, 0, 0, 0, 0, 2000), "MANUAL");
            until(() -> fc.customMode() == RoverRules.MODE_MANUAL, 2000, "MANUAL");
            assertEquals(0, fc.command(400, 1, 0, 0, 0, 0, 0, 0, 3000), "arm by command: " + texts);
            until(fc::armedFlag, 2000, "armed");
            Thread.sleep(1000);
            assertTrue(speed[0] < 0.3, "standing at 1500: " + speed[0]);
            pi.throttle = 1650;
            until(() -> speed[0] > 1.5, 8000, "ground speed rising on 1650");
            pi.throttle = 1500;
            until(() -> speed[0] < 0.3, 15_000, "stopped on 1500 (" + speed[0] + " m/s)");
            pi.throttle = 1650;
            until(() -> speed[0] > 1.5, 8000, "moving again on 1650");
            assertEquals(0, fc.command(176, 1, RoverRules.MODE_HOLD, 0, 0, 0, 0, 0, 2000), "HOLD");
            until(() -> fc.customMode() == RoverRules.MODE_HOLD, 2000, "HOLD");
            until(() -> speed[0] < 0.3, 15_000, "stopped in HOLD with 1650 still sent (" + speed[0] + " m/s)");
            pi.throttle = 1500;
            assertEquals(0, fc.command(400, 0, 0, 0, 0, 0, 0, 0, 3000), "disarm");
        }
    }
}
