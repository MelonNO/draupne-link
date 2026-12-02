package de.droiddrone.pc.sitl;

import de.droiddrone.rover.RoverRules;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Which mode requests ArduRover 4.7.3 refuses, and which of those raise an internal error (after which it refuses every
 * ARM until it restarts): each of GUIDED, AUTO, ACRO, LOITER, STEERING, SMART_RTL, RTL asked disarmed and armed, before
 * and after the EKF uses the GPS; ARM tried after each. Logs: %LOCALAPPDATA%\DraupneRover\sitl\results\mr-*.log.
 * gradlew roverSitl --tests '*RoverModeRefusalExperiments*' -ProverParallel=2 (instances 40, 41).
 */
@Tag("roversitl")
class RoverModeRefusalExperiments {
    static final int[] MODES = {RoverRules.MODE_GUIDED, RoverRules.MODE_AUTO, RoverRules.MODE_ACRO, RoverRules.MODE_LOITER,
            RoverRules.MODE_STEERING, RoverRules.MODE_SMART_RTL, RoverRules.MODE_RTL};

    @BeforeEach
    void need() {
        Assumptions.assumeTrue(RoverSitl.installed(), "ArduRover SITL not installed");
    }

    /** Each mode asked, its answer, any internal error said meanwhile; HOLD after each; ARM tried at the end (disarmed runs). */
    static void askAll(RoverSpeedExperiments.Run r, String when) throws Exception {
        for (int m : MODES) {
            int before = r.w.texts.size();
            int res = r.mode(m);
            Thread.sleep(1500);
            List<String> said = new ArrayList<>(r.w.texts.subList(before, r.w.texts.size()));
            boolean internal = said.stream().anyMatch(t -> t.toLowerCase().contains("internal error"));
            r.w.log(String.format("RESULT %s: %s -> %d, mode now %s, internal error %s, said %s", when, RoverRules.modeName(m), res,
                    RoverRules.modeName(r.w.mode), internal ? "YES" : "no", said));
            r.mode(RoverRules.MODE_HOLD);
            Thread.sleep(500);
        }
    }

    static void tryArm(RoverSpeedExperiments.Run r, String when) throws Exception {
        r.mode(RoverRules.MODE_MANUAL);
        int a = r.fc.command(400, 1, 0, 0, 0, 0, 0, 0, 3000);
        Thread.sleep(500);
        r.w.log("RESULT " + when + ": ARM -> " + a + ", armed " + r.fc.armedFlag() + ", said "
                + r.w.texts.subList(Math.max(0, r.w.texts.size() - 3), r.w.texts.size()));
        if (r.fc.armedFlag()) r.fc.command(400, 0, 0, 0, 0, 0, 0, 0, 3000);
        Thread.sleep(500);
    }

    @Test
    void mr1_disarmed() throws Exception {
        try (RoverSpeedExperiments.Run r = new RoverSpeedExperiments.Run("mr1-disarmed", RoverSitlExperiments.RECOMMENDED)) {
            r.sitl.awaitReady(90_000);
            Thread.sleep(2000); // the stand-in Pi's overrides taken (it sends from the start)
            askAll(r, "disarmed, EKF not on GPS yet");
            tryArm(r, "after the disarmed requests, EKF not on GPS yet");
            r.w.await(() -> r.w.texts.stream().anyMatch(t -> t.contains("is using GPS")), 60_000);
            askAll(r, "disarmed, EKF on GPS");
            tryArm(r, "after the disarmed requests, EKF on GPS");
        }
    }

    @Test
    void mr2_armed() throws Exception {
        try (RoverSpeedExperiments.Run r = new RoverSpeedExperiments.Run("mr2-armed", RoverSitlExperiments.RECOMMENDED)) {
            r.armManual();
            boolean gps = r.w.texts.stream().anyMatch(t -> t.contains("is using GPS"));
            askAll(r, "armed, EKF " + (gps ? "on GPS" : "not on GPS yet"));
            r.fc.command(400, 0, 0, 0, 0, 0, 0, 0, 3000);
            tryArm(r, "armed requests done");
            r.armManual();
            r.w.await(() -> r.w.texts.stream().anyMatch(t -> t.contains("is using GPS")), 60_000);
            askAll(r, "armed, EKF on GPS");
            r.fc.command(400, 0, 0, 0, 0, 0, 0, 0, 3000);
            tryArm(r, "after all");
        }
    }
}
