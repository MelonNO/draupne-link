package de.droiddrone.pc.sitl;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Every ArduRover parameter name the rover's Pi program reads or writes, and the drive-back script's own, against a
 * fresh ArduRover 4.7.3 (SITL, instance 40 or 41, with a mount and tools/rover/draupne-driveback.lua so their parameters
 * exist): a typo cannot ship. gradlew roverSitl --tests '*RoverParamNamesSitlTest*' (tag roversitl). About a minute.
 */
@Tag("roversitl")
class RoverParamNamesSitlTest {
    /** The names the Pi program uses (RoverPi, RoverSticks, FcLink's readers) and the script's. */
    static List<String> used() {
        List<String> n = new ArrayList<>(List.of(
                "RCMAP_ROLL", "RCMAP_THROTTLE", "RCMAP_YAW", "RCMAP_PITCH",               // RoverSticks, RoverPi (outputs)
                "MNT1_TYPE", "MNT1_YAW_MIN", "MNT1_YAW_MAX", "MNT1_PITCH_MIN", "MNT1_PITCH_MAX", // the camera part
                "WP_SPEED", "RTL_SPEED",                                                     // the self-driving limit (round 3)
                "DRV_WAIT", "DRV_OUTS", "DRV_OUT_LO", "DRV_OUT_HI", "DRV_GONE_MS"));         // draupne-driveback.lua
        for (int c = 1; c <= 8; c++) {
            n.add("RC" + c + "_REVERSED");
            n.add("RC" + c + "_DZ");
            n.add("RC" + c + "_OPTION");
            n.add("RC" + c + "_MIN"); // SPEED's real throttle range (review 3, 9)
            n.add("RC" + c + "_MAX");
            n.add("RC" + c + "_TRIM");
            n.add("SERVO" + c + "_FUNCTION");
        }
        return n;
    }

    @Test
    void everyNameExistsInArduRover() throws Exception {
        Assumptions.assumeTrue(RoverSitl.installed(), "ArduRover SITL not installed");
        List<String> d = new ArrayList<>(RoverSitlExperiments.RECOMMENDED);
        d.add("MNT1_TYPE 1");
        try (RoverSpeedExperiments.Run r = new RoverSpeedExperiments.Run("pn-param-names", d,
                Map.of("draupne-driveback.lua", Files.readString(RoverPiDeadSitlTest.script())))) {
            r.w.await(() -> r.w.texts.stream().anyMatch(t -> t.contains("draupne-driveback.lua loaded")), 20_000);
            Set<String> all = r.fc.readAllParams(60_000).keySet();
            List<String> missing = new ArrayList<>();
            for (String name : used()) if (!all.contains(name)) missing.add(name);
            r.w.log(all.size() + " parameters; missing: " + missing);
            assertEquals(List.of(), missing, "names the Pi or the script use that ArduRover 4.7.3 does not have");
        }
    }
}
