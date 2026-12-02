package de.droiddrone.pc.sitl;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.rover.RoverRules;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * THE PI DIES and the Pixhawk alone drives back: ArduRover 4.7.3 (SITL, instances 40 - 41) with the recommended
 * failsafe values (RC_FS_TIMEOUT 0.5, FS_TIMEOUT 1.0, FS_ACTION 2) and tools/rover/draupne-driveback.lua. The stand-in
 * Pi (heartbeat + overrides) stops at once: the rover stops and holds by its own RC failsafe, waits DRV_WAIT, then
 * SMART_RTL at WP_SPEED; DRV_WAIT 0 = it only holds; the Pi back during the wait = no drive back; an output in
 * DRV_OUTS not at an end = it holds. Logs in %LOCALAPPDATA%\DraupneRover\sitl\results\pd-*.log.
 * gradlew roverSitl --tests '*RoverPiDeadSitlTest*' (tag roversitl). About four minutes.
 */
@Tag("roversitl")
class RoverPiDeadSitlTest {
    /** The script in the repo, found from the test's working folder upwards. */
    static Path script() {
        for (Path d = Path.of(System.getProperty("user.dir")).toAbsolutePath(); d != null; d = d.getParent()) {
            Path f = d.resolve("tools").resolve("rover").resolve("draupne-driveback.lua");
            if (Files.isRegularFile(f)) return f;
        }
        throw new IllegalStateException("tools/rover/draupne-driveback.lua not found from " + System.getProperty("user.dir"));
    }
    /** The self-driving cruise of 6 km/h at 85 % (RoverDrive.CRUISE_SHARE): what the Pi keeps in WP_SPEED. */
    static final float WP = (float) (6 / 3.6 * de.droiddrone.rover.pi.RoverDrive.CRUISE_SHARE);

    static long now() {
        return System.currentTimeMillis();
    }

    /** Away by hand in MANUAL (a bend, about 50 m), then the stand-in Pi still sending 1500/1500. */
    static void driveAway(RoverSpeedExperiments.Run r) throws Exception {
        r.mode(RoverRules.MODE_MANUAL);
        r.pi.steer = 1500;
        r.pi.throttle = 1700;
        Thread.sleep(8000);
        r.pi.steer = 1750;
        Thread.sleep(2500);
        r.pi.steer = 1500;
        Thread.sleep(4000);
        r.w.log(String.format("away by hand: %.2f m/s", r.w.speed));
    }

    /** The Pi dies driving at speed: when the throttle output (3, SITL's) is neutral, when HOLD shows, ms after. */
    static long[] die(RoverSpeedExperiments.Run r) throws Exception {
        r.pi.throttle = 1700;
        Thread.sleep(1000);
        long t0 = now();
        r.pi.die();
        r.w.log("the Pi DIES at " + String.format("%.2f m/s", r.w.speed));
        long neutral = -1, hold = -1;
        long end = t0 + 6000;
        while (now() < end && (neutral < 0 || hold < 0)) {
            if (neutral < 0 && Math.abs(r.w.servo[2] - 1500) <= 5) neutral = now() - t0;
            if (hold < 0 && r.w.mode == RoverRules.MODE_HOLD) hold = now() - t0;
            Thread.sleep(10);
        }
        r.w.log("throttle output neutral after " + neutral + " ms, HOLD after " + hold + " ms");
        return new long[]{neutral, hold, t0};
    }

    /** The Pi back, HOLD, stopped. */
    static void revive(RoverSpeedExperiments.Run r) throws Exception {
        r.pi.steer = 1500;
        r.pi.throttle = 1500;
        r.pi.revive();
        Thread.sleep(1500);
        r.stop();
    }

    @Test
    void piDeadTheRoverStopsWaitsAndDrivesBackItself() throws Exception {
        Assumptions.assumeTrue(RoverSitl.installed(), "ArduRover SITL not installed");
        List<String> d = new ArrayList<>(RoverSitlExperiments.RECOMMENDED);
        d.addAll(List.of("WP_SPEED " + WP, "RTL_SPEED 0", "SCR_HEAP_SIZE 204800"));
        try (RoverSpeedExperiments.Run r = new RoverSpeedExperiments.Run("pd-pi-dead-drive-back", d,
                Map.of("draupne-driveback.lua", Files.readString(script())))) {
            assertTrue(r.w.await(() -> r.w.texts.stream().anyMatch(t -> t.contains("draupne-driveback.lua loaded")), 20_000) >= 0,
                    "the script loaded: " + r.w.texts);
            assertEquals(0f, r.param("DRV_WAIT"), "off until the Pi writes it");
            r.set("DRV_OUTS", 0); // SITL drives on output 3 (the real front diff's): no switched outputs to check here
            r.armManual();
            assertTrue(r.fc.armedFlag(), "armed: " + r.w.texts);
            r.w.await(() -> r.w.texts.stream().anyMatch(t -> t.contains("is using GPS")), 60_000);

            // 1. off (DRV_WAIT 0): it stops and holds, nothing more
            driveAway(r);
            long[] t = die(r);
            Thread.sleep(12_000);
            r.w.log("DRV_WAIT 0: mode " + r.w.mode + " 12 s after HOLD");
            assertEquals(RoverRules.MODE_HOLD, r.w.mode, "off: it only holds");
            assertTrue(t[1] > 0 && t[1] < 2500, "HOLD after " + t[1] + " ms");
            revive(r);

            // 2. on (DRV_WAIT 8): stop, hold, 8 s, SMART_RTL at WP_SPEED, home
            r.set("DRV_WAIT", 8);
            driveAway(r);
            t = die(r);
            long holdAt = t[2] + t[1];
            assertTrue(r.w.await(() -> r.w.mode == RoverRules.MODE_SMART_RTL || r.w.mode == RoverRules.MODE_RTL, 15_000) >= 0,
                    "drove back by itself: " + r.w.texts.subList(Math.max(0, r.w.texts.size() - 6), r.w.texts.size()));
            long backAfter = now() - holdAt;
            r.w.log("driving back (" + RoverRules.modeName(r.w.mode) + ") " + backAfter + " ms after HOLD");
            assertTrue(backAfter >= 7800 && backAfter < 10_000, "after the wait: " + backAfter);
            double max = r.maxSpeed(15_000, 0);
            r.w.log(String.format("RESULT the Pi dead, driving back: max %.2f m/s (WP_SPEED %.2f, the limit %.2f)", max, WP, 6 / 3.6));
            assertTrue(max <= 6 / 3.6 + 0.03, "under the limit: " + max);
            assertTrue(max > WP * 0.6, "it drove: " + max);
            revive(r);

            // 3. on, the Pi back during the wait: no drive back
            driveAway(r);
            die(r);
            Thread.sleep(4000);
            r.pi.steer = 1500;
            r.pi.throttle = 1500;
            r.pi.revive();
            Thread.sleep(10_000);
            r.w.log("the Pi back during the wait: mode " + r.w.mode);
            assertEquals(RoverRules.MODE_HOLD, r.w.mode, "the Pi back: it stays in HOLD (the Pi's own rule from there)");
            r.stop();

            // 4. on, an output of the mask not at an end (output 4: a script output nobody drives, 0): it holds
            r.set("DRV_OUTS", 8);
            driveAway(r);
            die(r);
            Thread.sleep(12_000);
            r.w.log("output 4 not at an end: mode " + r.w.mode);
            assertEquals(RoverRules.MODE_HOLD, r.w.mode, "an output not at an end: it holds");
            assertTrue(r.w.texts.stream().anyMatch(x -> x.contains("not at an end")), "said why");
            revive(r);
        }
    }
}
