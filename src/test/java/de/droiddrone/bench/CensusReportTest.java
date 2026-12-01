package de.droiddrone.bench;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P1 (2026-11-25, SITL flights pressing the buttons): gradlew benchCensus's report, on made-up census files of two
 * runs - a lab scene, a made-up drones' scene, a failed lab scene without a lab's mark, a file of the bench before P1.
 */
class CensusReportTest {
    @TempDir
    Path tmp;

    private static final List<CensusCanon.Row> INVENTORY = CensusCanon.parse(List.of(
            "id\twindow\twords\tsafety\texpected scene",
            "link.pilot-uav\tMainWindow\tPILOT UAV\tS\tevery lab scene",
            "fleet.mark\tMainWindow|MapWindow\tSAFE TO AUTOLAUNCH, ADD TO RESERVE\tS\tLabFleetScenario",
            "fleet.take-control\tMainWindow|MapWindow\tTAKE CONTROL: *\tS\tL4 LabDispatchScenario",
            "radio.arm\tRadio\tswitch ARM up\tS\tLabFlying.armByHand",
            "radio.call-reserve\tRadio\tbutton CALL RESERVE\tS\tLabMoreScenario",
            "link.lost\tMainWindow\tLOST DRONE\tS\tL9 (needs P4)",
            "calibrate.next\tCalibrationDialog\tNEXT\tS\tnone planned (radio calibration doesn't fit)",
            "modebar.loiter\tMainWindow\tLOI\tS\tL2 LabRouteScenario",
            "map.coverage\tMainWindow|MapWindow\tCOVERAGE\t-\tnone planned"));

    private static void census(Path run, String file, String header, String... lines) throws Exception {
        Path dir = Files.createDirectories(run.resolve("census"));
        StringBuilder s = new StringBuilder();
        if (header != null) s.append(header).append('\n');
        for (String l : lines) s.append(l).append('\n');
        Files.writeString(dir.resolve(file), s.toString(), StandardCharsets.UTF_8);
    }

    private Path[] twoRuns() throws Exception {
        Path a = Files.createDirectories(tmp.resolve("final-lab-1")), b = Files.createDirectories(tmp.resolve("final-ui-1"));
        census(a, "lab-take-over-100.tsv", "# scene=lab-take-over class=LabFleetScenario method=takeOver tag=lab result=passed",
                "used air\tMainWindow\tbutton\tPILOT UAV",
                "used ground\tMapWindow\tmenu row\tSAFE TO AUTOLAUNCH, ADD TO RESERVE",
                "used air\tMapWindow\tmenu row\tTAKE CONTROL: MobileZulu",
                "used air\tRadio\tswitch\tARM up",
                "used air\tMapWindow\tbutton\tA NEW BUTTON 3",
                "seen\tMainWindow\tbutton\tLOI");
        census(a, "lab-reserve-100.tsv", "# scene=lab-reserve class=LabMoreScenario method=reserve tag=lab,night result=failed (1 problem)",
                "used\tRadio\tbutton\tCALL RESERVE",
                "used\tMainWindow\tbutton\tPILOT UAV");
        census(a, "census-99.tsv", null, "used\tMainWindow\tbutton\tLOI"); // the bench before P1: left out
        census(b, "lost-armed-200.tsv", "# scene=lost-armed class=LostArmedScenario method=lost tag=ui result=passed",
                "used\tMainWindow\tbutton\tLOST DRONE",
                "used\tMainWindow\tbutton\tPILOT UAV",
                "used\tMapWindow\tbutton\tGCS SEARCH",
                "seen\tCalibrationDialog\tbutton\tNEXT");
        return new Path[]{a, b};
    }

    @Test
    void everyControlIsPressedInTheAirOnTheGroundWithMadeUpDronesOrNever() throws Exception {
        Path[] runs = twoRuns();
        CensusReport.Report r = CensusReport.build(List.of(runs), INVENTORY, CensusReport.SITL_TAGS);
        assertEquals(3, r.sheets);
        assertEquals(2, r.sitlSheets);
        assertEquals(1, r.older);
        assertEquals(CensusReport.SITL_AIR, r.row("link.pilot-uav").status());
        assertEquals(Set.of("LabFleetScenario.takeOver"), r.row("link.pilot-uav").air);
        assertEquals(Set.of("LabMoreScenario.reserve (failed (1 problem)) (air not known)"), r.row("link.pilot-uav").ground);
        assertEquals(Set.of("LostArmedScenario.lost"), r.row("link.pilot-uav").madeUp);
        assertEquals(CensusReport.SITL_GROUND, r.row("fleet.mark").status());
        assertEquals(CensusReport.SITL_AIR, r.row("fleet.take-control").status());
        assertEquals(CensusReport.SITL_AIR, r.row("radio.arm").status());
        assertEquals(CensusReport.SITL_GROUND, r.row("radio.call-reserve").status());
        assertEquals(CensusReport.MADE_UP, r.row("link.lost").status());
        assertEquals(CensusReport.NEVER, r.row("calibrate.next").status());
        assertEquals(CensusReport.NEVER, r.row("modebar.loiter").status()); // seen in a lab scene, never pressed
        // drift: a key pressed in SITL the inventory does not know; rows no census has seen
        assertEquals(Set.of("MapWindow\tbutton\tA NEW BUTTON #"), r.driftSitl.keySet());
        assertEquals(Set.of("MapWindow\tbutton\tGCS SEARCH"), r.driftMadeUp.keySet());
        assertEquals(List.of("map.coverage"), r.neverSeen().stream().map(t -> t.row.id).toList());
        // the same with the SITL tags said otherwise: nothing is a SITL flight
        CensusReport.Report none = CensusReport.build(List.of(runs), INVENTORY, Set.of("sitl"));
        assertEquals(CensusReport.MADE_UP, none.row("link.pilot-uav").status());
    }

    @Test
    void thePageSaysTheGapsFirst() throws Exception {
        CensusReport.Report r = CensusReport.build(List.of(twoRuns()), INVENTORY, CensusReport.SITL_TAGS);
        String html = r.html();
        int gaps = html.indexOf("Never pressed in a SITL flight: safety-critical (3)"), all = html.indexOf("Every flight control (9)");
        assertTrue(gaps > 0 && all > gaps, "the gaps above the whole table");
        int lost = html.indexOf("link.lost"), drift = html.indexOf("<h2>Drift</h2>");
        assertTrue(lost > gaps && lost < drift, "LOST DRONE (made-up only) among the safety gaps");
        assertTrue(html.contains("L9 (needs P4)"), "with the scene expected to press it");
        assertTrue(html.contains("Never pressed in a SITL flight: the rest (1)"));
        assertTrue(html.contains("Safety-critical, pressed in SITL only on the ground (2)"));
        assertTrue(html.contains("A NEW BUTTON #"));
        assertFalse(html.contains("<script"));
        List<String> tsv = r.tsv().lines().toList();
        assertTrue(tsv.get(0).startsWith("# DRAUPNE flight census"));
        assertTrue(tsv.contains("link.lost\tMainWindow\tLOST DRONE\tS\tmade-up only\t\t\tLostArmedScenario.lost\tL9 (needs P4)"), tsv.toString());
        assertTrue(tsv.contains("radio.arm\tRadio\tswitch ARM up\tS\tSITL air\tLabFleetScenario.takeOver\t\t\tLabFlying.armByHand"), tsv.toString());
        assertTrue(tsv.stream().anyMatch(l -> l.startsWith("-\tMapWindow button A NEW BUTTON #\t")), tsv.toString());
    }

    @Test
    void theMainWritesBothFilesIntoTheFirstRun() throws Exception {
        Path[] runs = twoRuns();
        CensusReport.main(new String[]{runs[0] + "," + runs[1]});
        assertTrue(Files.size(runs[0].resolve("flight-census.html")) > 1000);
        String tsv = Files.readString(runs[0].resolve("flight-census.tsv"), StandardCharsets.UTF_8);
        assertTrue(tsv.contains("\nlink.pilot-uav\tMainWindow\tPILOT UAV\tS\tSITL air\t"), tsv); // the real inventory
        assertFalse(Files.exists(runs[1].resolve("flight-census.html")));
        assertEquals(List.of(runs[0], runs[1]), CensusReport.runs(runs[0] + " ; " + runs[1] + ","));
    }
}
