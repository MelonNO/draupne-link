package de.droiddrone.pc.sitl;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.minimal.msg_heartbeat;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.setup.ardu.MavSession;
import de.droiddrone.rover.RoverRules;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Rover round 2, an experiment on ArduRover 4.7.3 SITL (instance 43, else 44): which DO_REPOSITION ArduRover takes for
 * click-to-go - with and without a speed, frame relative / global, COMMAND_INT / COMMAND_LONG - and what GUIDED then does
 * with a SET_POSITION_TARGET_GLOBAL_INT. Prints "SITL:" lines; asserts nothing about the answers (the findings).
 * gradlew roverSitl --tests '*RoverGuidedSitlExperiment*'.
 */
@Tag("roversitl")
class RoverGuidedSitlExperiment {
    private volatile int mode = -1;
    private volatile boolean armed;
    private final List<String> texts = new CopyOnWriteArrayList<>();

    private void seen(MAVLinkPacket p) {
        if (p.msgid == 0) {
            msg_heartbeat h = new msg_heartbeat(p);
            if (h.type != 6) {
                mode = (int) h.custom_mode;
                armed = (h.base_mode & 128) != 0;
            }
        }
    }

    private volatile double speed, max;

    /** HOLD, and standing still. */
    private void stand(MavSession fc) throws Exception {
        fc.command(176, 1, RoverRules.MODE_HOLD, 0, 0, 0, 0, 0, 2000);
        waitFor(() -> mode == RoverRules.MODE_HOLD && speed < 0.1, 15_000);
        Thread.sleep(500);
    }

    private static void say(String s) {
        System.out.println("SITL: " + s);
    }

    private void waitFor(java.util.function.BooleanSupplier ok, long ms) throws InterruptedException {
        long end = MonoClock.ms() + ms;
        while (!ok.getAsBoolean() && MonoClock.ms() < end) Thread.sleep(50);
    }

    @Test
    void whichRepositionArduRoverTakes() throws Exception {
        Assumptions.assumeTrue(RoverSitl.installed(), "ArduRover SITL not installed");
        int n = RoverSitl.portTaken(RoverSitl.consolePort(43)) ? 44 : 43;
        try (RoverSitl sitl = RoverSitl.start(n, RoverSitlExperiments.RECOMMENDED)) {
            MavSession fc = sitl.fc;
            fc.onPacket(this::seen);
            fc.onText(texts::add);
            fc.stream(0, 10);
            try (RoverPi pi = new RoverPi(fc)) {
                sitl.awaitReady(60_000);
                waitFor(() -> texts.stream().anyMatch(t -> t.contains("is using GPS")), 90_000);
                long end = MonoClock.ms() + 90_000;
                while (!armed && MonoClock.ms() < end) {
                    int r = fc.command(400, 1, 0, 0, 0, 0, 0, 0, 2000);
                    if (r != 0) Thread.sleep(2000);
                    waitFor(() -> armed, 1000);
                }
                say("armed " + armed + " in " + RoverRules.modeName(mode) + "; texts " + texts.subList(Math.max(0, texts.size() - 5), texts.size()));
                double[] at = fc.position();
                int lat = (int) Math.round((at[0] + 20 / 111_320.0) * 1e7), lon = (int) Math.round(at[1] * 1e7);
                Object[][] variants = {
                        {"INT frame 6 z 0, speed 1.67", 1.67f, 6, 0f, true},
                        {"INT frame 6 z 0, speed -1", -1f, 6, 0f, true},
                        {"INT frame 6 z 0, speed 0", 0f, 6, 0f, true},
                        {"INT frame 0 (global) z 100, speed -1", -1f, 0, 100f, true},
                        {"INT frame 5 (global int) z 100, speed 1.67", 1.67f, 5, 100f, true},
                        {"LONG speed 1.67", 1.67f, 6, 0f, false},
                };
                for (Object[] v : variants) {
                    fc.command(176, 1, RoverRules.MODE_HOLD, 0, 0, 0, 0, 0, 2000);
                    waitFor(() -> mode == RoverRules.MODE_HOLD, 2000);
                    int before = texts.size();
                    int r = (Boolean) v[4]
                            ? fc.commandInt(192, (Float) v[1], 1, lat, lon, (Float) v[3], (Integer) v[2], 3000)
                            : fc.command(192, (Float) v[1], 1, 0, 0, (float) (lat / 1e7), (float) (lon / 1e7), 0, 3000);
                    Thread.sleep(1500);
                    say("DO_REPOSITION " + v[0] + ": result " + r + ", mode " + RoverRules.modeName(mode) + ", texts "
                            + texts.subList(before, texts.size()));
                }
                say("WP_SPEED " + fc.readParam("WP_SPEED", 2000) + ", RTL_SPEED " + fc.readParam("RTL_SPEED", 2000) + ", CRUISE_SPEED "
                        + fc.readParam("CRUISE_SPEED", 2000));
                fc.stream(74, 10);
                fc.onPacket(pk -> {
                    if (pk.msgid == 74) {
                        double v = new com.MAVLink.common.msg_vfr_hud(pk).groundspeed;
                        speed = v;
                        if (v > max) max = v;
                    }
                });
                // A: the place without a speed, then DO_CHANGE_SPEED 1.67 m/s
                int lat2 = (int) Math.round((at[0] + 60 / 111_320.0) * 1e7);
                stand(fc);
                max = 0;
                int r1 = fc.commandInt(192, -1, 1, lat2, lon, 0, 6, 3000);
                int r2 = fc.command(178, 1, 1.67f, -1, 0, 0, 0, 0, 3000);
                Thread.sleep(10_000);
                say("A: DO_REPOSITION (no speed) " + r1 + ", then DO_CHANGE_SPEED 1.67: " + r2 + "; fastest " + Math.round(max * 36) / 10.0
                        + " km/h, now " + Math.round(speed * 36) / 10.0 + " km/h, mode " + RoverRules.modeName(mode));
                // B: DO_CHANGE_SPEED first (in HOLD), then the place without a speed
                stand(fc);
                max = 0;
                int r3 = fc.command(178, 1, 1.67f, -1, 0, 0, 0, 0, 3000);
                int r4 = fc.commandInt(192, -1, 1, (int) Math.round((at[0] + 100 / 111_320.0) * 1e7), lon, 0, 6, 3000);
                Thread.sleep(10_000);
                say("B: DO_CHANGE_SPEED in HOLD " + r3 + ", then DO_REPOSITION (no speed) " + r4 + "; fastest " + Math.round(max * 36) / 10.0
                        + " km/h, now " + Math.round(speed * 36) / 10.0 + " km/h");
                // C: no speed at all (WP_SPEED)
                stand(fc);
                max = 0;
                int r5 = fc.commandInt(192, -1, 1, (int) Math.round((at[0] + 140 / 111_320.0) * 1e7), lon, 0, 6, 3000);
                Thread.sleep(10_000);
                say("C: DO_REPOSITION (no speed) " + r5 + " alone; fastest " + Math.round(max * 36) / 10.0 + " km/h");
                // D: RTL, then DO_CHANGE_SPEED 1.67
                stand(fc);
                max = 0;
                int r6 = fc.command(176, 1, RoverRules.MODE_RTL, 0, 0, 0, 0, 0, 2000);
                Thread.sleep(300);
                int r7 = fc.command(178, 1, 1.67f, -1, 0, 0, 0, 0, 3000);
                Thread.sleep(10_000);
                say("D: RTL " + r6 + ", then DO_CHANGE_SPEED 1.67: " + r7 + "; fastest " + Math.round(max * 36) / 10.0 + " km/h, now "
                        + Math.round(speed * 36) / 10.0 + " km/h, mode " + RoverRules.modeName(mode));
                // E: RTL alone
                stand(fc);
                max = 0;
                fc.command(176, 1, RoverRules.MODE_RTL, 0, 0, 0, 0, 0, 2000);
                Thread.sleep(8000);
                say("E: RTL alone: fastest " + Math.round(max * 36) / 10.0 + " km/h, mode " + RoverRules.modeName(mode));
                fc.command(176, 1, RoverRules.MODE_HOLD, 0, 0, 0, 0, 0, 2000);
                fc.command(400, 0, 0, 0, 0, 0, 0, 0, 2000);
            }
        }
    }
}
