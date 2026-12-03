package de.droiddrone.pc.sitl;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.pc.rover.PadState;
import de.droiddrone.rover.RoverRules;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Round 7, "Starting to reverse is too slow": how long the whole chain takes from the pad's poll that first reads a
 * trigger fully in to ArduRover's throttle output (output 2), reverse against forwards - standing still, and with the
 * other trigger let go at speed in the same poll - in MANUAL (instance 45) and SPEED (instance 46), at the throttle
 * limits 15, 40 and 100 %. ArduRover has the real rover's values ({@link RoverChainRig#REAL_DRIVING}: MOT_SLEWRATE
 * 100, ATC_ACCEL_MAX 1.0, CRUISE 2.0 m/s at 50 %).
 * <p>Per start: <b>input</b> - ArduRover's RC2 (RC_CHANNELS) at its final value: the PC, the link, the Pi, MAVLink;
 * <b>moves</b> - output 2 past 25 us of 1500 in the asked direction; <b>90 %</b> - output 2 at 90 % of its final
 * distance from 1500 (MANUAL), of the feed-forward throttle for the asked speed (SPEED: pct % of full, the real
 * rover's cruise); SPEED also <b>speed 90 %</b> - SITL's model at 90 % of the asked speed (pct % of 4 m/s; SITL's
 * model is not the real rover). Times from the PC's poll, ms; outputs and RC sampled 40 a second (+0..25 ms).
 * <p>What is OURS is asserted: the input reaches ArduRover as quickly reversing as forwards and as far (the same share
 * of its range), and the crossing in one poll goes straight over (no neutral, no wait). What is the Pixhawk's (the
 * ramps) is measured and printed, the table also in %LOCALAPPDATA%\DraupneRover\sitl\results\r7-reverse-*.log.
 * gradlew roverSitl --tests '*RoverReverseStartSitlTest.manual*' (or .speed*). A few minutes each.
 */
@Tag("roversitl")
class RoverReverseStartSitlTest {
    static final int MANUAL_INSTANCE = 45, SPEED_INSTANCE = 46;
    static final int[] LIMITS = {15, 40, 100};
    /** SPEED's top speed on the real rover: SPEED_MAX 0, so CRUISE_SPEED / CRUISE_THROTTLE x 100 = 2.0 / 50 x 100. */
    static final double TOP_MS = 4.0;
    /** RC2 as the real Pixhawk reads it: 1101 / 1500 / 1901, dead zone 30. */
    static final int RC_MIN = 1101, RC_MAX = 1901, RC_TRIM = 1500, RC_DZ = 30;
    @TempDir
    Path state;

    /** One start. Times in ms from the PC's poll; NaN: not within the watch. */
    record Start(String mode, int pct, String what, double inputMs, int rc2, double inPct, double movesMs, double out90Ms,
                 int out2End, double speed90Ms, boolean neutralBetween) {
        String row() {
            return String.format("| %-6s | %3d %% | %-28s | %5s | %4d (%+6.1f %%) | %5s | %5s | %4d | %5s |%s", mode, pct, what, ms(inputMs),
                    rc2, inPct, ms(movesMs), ms(out90Ms), out2End, ms(speed90Ms), neutralBetween ? " NEUTRAL SEEN" : "");
        }

        static String ms(double v) {
            return Double.isNaN(v) ? "-" : String.valueOf(Math.round(v));
        }
    }

    /** ArduPilot's throttle input in percent for an RC2 value (RC_Channel: the dead zone, then the side's range). */
    static double inputPct(int rc2) {
        if (rc2 > RC_TRIM + RC_DZ) return 100.0 * (rc2 - RC_TRIM - RC_DZ) / (RC_MAX - RC_TRIM - RC_DZ);
        if (rc2 < RC_TRIM - RC_DZ) return -100.0 * (RC_TRIM - RC_DZ - rc2) / (RC_TRIM - RC_DZ - RC_MIN);
        return 0;
    }

    private static double firstMs(List<RoverChainRig.Sample> l, long t0, java.util.function.Predicate<RoverChainRig.Sample> ok) {
        for (RoverChainRig.Sample s : l) if (ok.test(s)) return (s.ns() - t0) / 1e6;
        return Double.NaN;
    }

    /**
     * One start: still (or the other trigger held {@code atSpeedMs} first), then the trigger in the asked direction fully
     * in - in one poll with the other let go - and watched {@code watchMs}.
     */
    private static Start start(RoverChainRig r, boolean speedMode, int pct, int dir, boolean fromOther, long atSpeedMs,
                               long watchMs) throws InterruptedException {
        r.stop();
        if (fromOther) r.hold(RoverChainRig.trigger(-dir, 0f), atSpeedMs);
        else r.hold(PadState.rest(), 500);
        long t0 = r.pad(RoverChainRig.trigger(dir, 0f));
        Thread.sleep(watchMs);
        List<RoverChainRig.Sample> rc = RoverChainRig.since(r.rcs, t0), out = RoverChainRig.since(r.outs, t0),
                v = RoverChainRig.since(r.speeds, t0);
        assertFalse(rc.isEmpty() || out.isEmpty() || v.isEmpty(), "ArduRover's readings came");
        int rc2 = rc.get(rc.size() - 1).b(), out2 = out.get(out.size() - 1).b();
        double inputMs = firstMs(rc, t0, s -> Math.abs(s.b() - rc2) <= 2);
        boolean neutral = false;
        for (RoverChainRig.Sample s : rc) {
            if (s.ns() - t0 >= inputMs * 1e6) break;
            if (fromOther && Math.abs(s.b() - RoverRules.NEUTRAL_US) <= 2) neutral = true;
        }
        double movesMs = firstMs(out, t0, s -> (s.b() - 1500) * dir >= 25);
        // MANUAL: the output's own end; SPEED: the feed-forward throttle for the asked speed (pct % of full, 4 us a percent)
        int asked = speedMode ? 4 * pct : Math.abs(out2 - 1500);
        double out90Ms = firstMs(out, t0, s -> (s.b() - 1500) * dir >= 0.9 * asked);
        double target = TOP_MS * pct / 100.0;
        double speed90Ms = speedMode ? firstMs(v, t0, s -> s.a() * dir >= 900 * target) : Double.NaN;
        String what = (dir > 0 ? "RT (forwards)" : "LT (reverse)") + (fromOther ? ", other let go at speed" : ", from still");
        Start st = new Start(speedMode ? "SPEED" : "MANUAL", pct, what, inputMs, rc2, inputPct(rc2), movesMs, out90Ms, out2,
                speed90Ms, neutral);
        System.out.println("SITL reverse: " + st.row());
        return st;
    }

    private void measure(int instance, boolean speedMode) throws Exception {
        Assumptions.assumeTrue(RoverSitl.installed(), "ArduRover SITL not installed");
        Assumptions.assumeFalse(RoverSitl.portTaken(RoverSitl.consolePort(instance)), "SITL instance " + instance + " is in use");
        List<Start> all = new ArrayList<>();
        try (RoverChainRig r = new RoverChainRig(instance, RoverChainRig.REAL_DRIVING, state)) {
            r.armInManual();
            if (speedMode) r.speedMode();
            int n0 = r.outs.size();
            Thread.sleep(2000);
            System.out.println("SITL reverse: outputs read " + (r.outs.size() - n0) / 2.0 + " a second");
            for (int pct : LIMITS) {
                r.limit(pct);
                double target = TOP_MS * pct / 100.0;
                // at speed: MANUAL's ramp is done in 1 s at most; SPEED's asked speed is reached at 1 m/s/s
                long atSpeed = speedMode ? Math.round(target * 1000) + 1500 : 2000;
                long watch = speedMode ? Math.min(11_000, Math.round(2 * target * 1000) + 2500) : 2500;
                all.add(start(r, speedMode, pct, +1, false, 0, watch));
                all.add(start(r, speedMode, pct, -1, false, 0, watch));
                all.add(start(r, speedMode, pct, -1, true, atSpeed, watch));
                all.add(start(r, speedMode, pct, +1, true, atSpeed, watch));
            }
            r.stop();
        }
        String head = "| mode | limit | start | input ms | RC2 (input %) | moves ms | 90 % ms | out2 end | speed 90 % ms |";
        List<String> lines = new ArrayList<>(List.of(head));
        for (Start s : all) lines.add(s.row());
        lines.forEach(l -> System.out.println("SITL reverse table: " + l));
        try {
            Files.createDirectories(RoverSitlExperiments.RESULTS);
            Files.write(RoverSitlExperiments.RESULTS.resolve("r7-reverse-" + (speedMode ? "speed" : "manual") + ".log"), lines,
                    StandardCharsets.UTF_8);
        } catch (IOException e) {
            System.out.println("SITL reverse: table not saved: " + e);
        }
        // OURS: per limit, reverse reaches ArduRover's input as quickly as forwards, as far, and straight over
        for (int i = 0; i < all.size(); i += 4) {
            Start fs = all.get(i), rs = all.get(i + 1), ra = all.get(i + 2), fa = all.get(i + 3);
            for (Start s : List.of(fs, rs, ra, fa)) {
                assertTrue(s.inputMs() <= 150, "the chain to ArduRover's input within 150 ms: " + s.row());
                assertFalse(s.neutralBetween(), "the crossing goes straight over, no neutral between: " + s.row());
                if (!speedMode) assertFalse(Double.isNaN(s.out90Ms()), "MANUAL: the output reached 90 % in the watch: " + s.row());
            }
            assertEquals(fs.inPct(), -rs.inPct(), 1.0, "the same share of ArduRover's range reversing as forwards: " + fs.row() + " / " + rs.row());
            assertTrue(rs.inputMs() <= fs.inputMs() + 60, "reverse's input not later than forwards' (from still): " + fs.row() + " / " + rs.row());
            assertTrue(ra.inputMs() <= fa.inputMs() + 60, "reverse's input not later than forwards' (crossing): " + fa.row() + " / " + ra.row());
        }
    }

    @Test
    void manualReverseAgainstForwards() throws Exception {
        measure(MANUAL_INSTANCE, false);
    }

    @Test
    void speedReverseAgainstForwards() throws Exception {
        measure(SPEED_INSTANCE, true);
    }
}
