package de.droiddrone.bench;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P1 (2026-11-25, SITL flights pressing the buttons): census keys made canonical, and the flight controls' inventory
 * matched against them - with keys as the bench's runs of 2026-11-25 wrote them.
 */
class CensusCanonTest {
    private static List<String> ids(String rawKey) {
        return CensusCanon.rowsOf(CensusCanon.key(rawKey), CensusCanon.inventory()).stream().map(r -> r.id).toList();
    }

    @Test
    void droneNamesCountsHeightsAndTimersGo() {
        assertEquals("Mark OUT OF ACTION: <drone>", CensusCanon.words("Mark OUT OF ACTION: MobileAlpha"));
        assertEquals("Mark OUT OF ACTION: <drone>", CensusCanon.words("Mark OUT OF ACTION: MobileX-ray"));
        assertEquals("<drone> VIRTUAL - online", CensusCanon.words("MobileX-ray VIRTUAL - online"));
        assertEquals("START: # FOLLOW <drone>", CensusCanon.words("START: 0 FOLLOW ALPHA"));
        assertEquals("Add pin here (<drone>)", CensusCanon.words("Add pin here (Alpha)"));
        assertEquals("TAKE CONTROL: <drone>", CensusCanon.words("TAKE CONTROL: Sitl3"));
        assertEquals(CensusCanon.words("REGAINING CONTROL IN 0:04"), CensusCanon.words("REGAINING CONTROL IN 4:48"));
        assertEquals("DISPATCH # marked drone here (# m above ground)", CensusCanon.words("DISPATCH 1 marked drone here (60 m above ground)"));
        assertEquals("GUIDED POINT HERE: <drone> @ # M", CensusCanon.words("GUIDED POINT HERE: MobileZulu @ 40 M"));
        assertEquals("UPDATE #", CensusCanon.words("UPDATE 2.3.0"));
        assertEquals("JDialog \"Mark <drone> OUT OF ACTION while armed?\"", CensusCanon.words("JDialog \"Mark MobileBravo OUT OF ACTION while armed?\""));
        assertEquals("PILOT UAV", CensusCanon.words("  PILOT   UAV "));
        assertEquals("D-AREAS", CensusCanon.words("D-AREAS"));
        assertEquals("+#", CensusCanon.words("+5"));
        assertEquals("-#", CensusCanon.words("-5"));
        assertEquals("", CensusCanon.words(null));
    }

    @Test
    void aGreyedRowStaysARowOfItsOwn() {
        assertNotEquals(CensusCanon.words("AUTOLAUNCH (40 M)"), CensusCanon.words("AUTOLAUNCH (40 M) (no GPS fix)"));
        assertEquals("AUTOLAUNCH (# M) (no GPS fix)", CensusCanon.words("AUTOLAUNCH (40 M) (no GPS fix)"));
        assertEquals(List.of("fleet.autolaunch"), ids("MapWindow\tmenu row\tAUTOLAUNCH (40 M)"));
        assertEquals(List.of("fleet.autolaunch"), ids("MapWindow\tmenu row\tAUTOLAUNCH (60 M)"));
        assertEquals(List.of("fleet.autolaunch.greyed"), ids("MapWindow\tmenu row\tAUTOLAUNCH (40 M) (no GPS fix)"));
        assertEquals(List.of("fleet.mark.greyed"), ids("MapWindow\tmenu row\tSAFE TO AUTOLAUNCH, ADD TO RESERVE (no GPS fix)"));
        assertEquals(List.of("place.guided-point.greyed"), ids("MainWindow\tmenu row\tGUIDED POINT HERE (disarmed)"));
    }

    @Test
    void aKeyKeepsItsKind() {
        assertEquals("MapWindow\tmenu row\tTAKE CONTROL: <drone>", CensusCanon.key("MapWindow\tmenu row\tTAKE CONTROL: MobileZulu"));
        assertEquals("no tabs #", CensusCanon.key("no tabs 7"));
    }

    @Test
    void rowsMatchByWindowWordsAndKind() {
        List<CensusCanon.Row> rows = CensusCanon.parse(List.of(
                "# a comment",
                "id\twindow\twords\tsafety\texpected scene",
                "",
                "a.call\tMainWindow|MapWindow\tbutton CALL RESERVE\tS\tL11",
                "a.lead-call\tMapWindow\tmenu row CALL RESERVE\tS\t",
                "a.go\tRouteWindow\tGO\tS\tL1",
                "a.any\t*\tkey F2|key F3\t-\tL14",
                "a.take\t\tTAKE CONTROL: *\tS\tLabFleetScenario"));
        assertEquals(5, rows.size());
        CensusCanon.Row call = CensusCanon.byId(rows, "A.CALL");
        assertTrue(call.safety);
        assertEquals("L11", call.expected);
        assertTrue(call.matches("MapWindow\tbutton\tCALL RESERVE"));
        assertTrue(call.matches("mainwindow\tbutton\tcall reserve")); // no regard to case
        assertFalse(call.matches("MapWindow\tmenu row\tCALL RESERVE"));
        assertFalse(call.matches("RouteWindow\tbutton\tCALL RESERVE"));
        assertTrue(CensusCanon.byId(rows, "a.lead-call").matches("MapWindow\tmenu row\tCALL RESERVE"));
        assertTrue(CensusCanon.byId(rows, "a.go").matches("RouteWindow\tbutton\tGO"));
        assertFalse(CensusCanon.byId(rows, "a.go").matches("RouteWindow\tbutton\tGO TO"));
        assertTrue(CensusCanon.byId(rows, "a.any").matches("WizardDialog\tkey\tF#"));
        assertTrue(CensusCanon.byId(rows, "a.take").matches(CensusCanon.key("MapWindow\tmenu row\tTAKE CONTROL: MobileAlpha")));
        assertFalse(CensusCanon.byId(rows, "a.take").matches("not a key"));
        assertTrue(CensusCanon.matchesPress("Radio switch ARM up", "Radio\tswitch\tARM up"));
        assertTrue(CensusCanon.matchesPress("switch ARM up", "Radio\tswitch\tARM up"));
        assertTrue(CensusCanon.matchesPress("ARM up", "Radio\tswitch\tARM up"));
        assertFalse(CensusCanon.matchesPress("ARM", "Radio\tswitch\tARM up"));
        assertTrue(CensusCanon.matchesPress("Radio\tARM*", "Radio\tswitch\tARM up"));
        assertFalse(CensusCanon.matchesPress("MainWindow\tARM*", "Radio\tswitch\tARM up"));
    }

    @Test
    void aBrokenInventoryLineIsSaid() {
        assertThrows(IllegalArgumentException.class, () -> CensusCanon.parse(List.of("x\tMainWindow\tGO\tmaybe\t")));
        assertThrows(IllegalArgumentException.class, () -> CensusCanon.parse(List.of("x\tMainWindow\tGO\tS\t", "x\tMapWindow\tGO\t-\t")));
        assertThrows(IllegalArgumentException.class, () -> CensusCanon.parse(List.of("x\tMainWindow")));
    }

    @Test
    void theInventoryReadsWholeAndItsIdsAreItsOwn() {
        List<CensusCanon.Row> rows = CensusCanon.inventory();
        assertTrue(rows.size() > 150, "rows: " + rows.size());
        Set<String> ids = new HashSet<>();
        for (CensusCanon.Row r : rows) {
            assertTrue(ids.add(r.id), r.id);
            assertFalse(r.words.isBlank(), r.id);
            assertFalse(r.expected.isBlank(), r.id + ": the scene expected to press it, or why none does");
        }
        assertTrue(rows.stream().filter(r -> r.safety).count() > 60);
    }

    @Test
    void theRunsKeysFindTheirRows() {
        // as the census of 2026-11-25's runs wrote them
        assertEquals(List.of("link.pilot-uav"), ids("MainWindow\tbutton\tPILOT UAV"));
        assertEquals(List.of("link.phone"), ids("MainWindow\tlist\t(The phone to fly: every phone with DRAUPNE Flight open on Tailscale)"));
        assertEquals(List.of("link.standby"), ids("MainWindow\tbutton\tSTANDBY MODE"));
        assertEquals(List.of("fleet.row.standby"), ids("MapWindow\tbutton\tSTANDBY"));
        assertEquals(List.of("link.standby.confirm"), ids("JDialog \"Standby mode while armed?\"\tbutton\tStandby mode"));
        assertEquals(List.of("link.standby.keep"), ids("JDialog \"Standby mode - armed?\"\tbutton\tKeep flying"));
        assertEquals(List.of("link.close.confirm"), ids("JDialog \"Close DRAUPNE Link while armed?\"\tbutton\tClose DRAUPNE Link"));
        assertEquals(List.of("fleet.out-of-action.confirm"), ids("JDialog \"Mark MobileAlpha OUT OF ACTION while armed?\"\tbutton\tMark MobileAlpha OUT OF ACTION"));
        assertEquals(List.of("fleet.out-of-action"), ids("MapWindow\tmenu row\tMark OUT OF ACTION: MobileCharlie"));
        assertEquals(List.of("fleet.take-control"), ids("MapWindow\tmenu row\tTAKE CONTROL: MobileZulu"));
        assertEquals(List.of("place.dispatch"), ids("MapWindow\tmenu row\tDISPATCH 2 marked drones here (60 m above ground)"));
        assertEquals(List.of("place.guided-point"), ids("MapWindow\tmenu row\tGUIDED POINT HERE: MobileAlpha"));
        assertEquals(List.of("place.guided-height"), ids("MainWindow\tmenu row\tGUIDED HEIGHT: 60 M..."));
        assertEquals(List.of("group.call-reserve"), ids("MapWindow\tbutton\tCALL RESERVE"));
        assertEquals(List.of("fleet.lead.call-reserve"), ids("MapWindow\tmenu row\tCALL RESERVE"));
        assertEquals(List.of("fleet.lead.call-reserve.greyed"), ids("MapWindow\tmenu row\tCALL RESERVE (no group yet)"));
        assertEquals(List.of("group.start"), ids("MapWindow\tbutton\tSTART: 0 FOLLOW BRAVO"));
        assertEquals(List.of("group.floor-down"), ids("MapWindow\tbutton\t-5"));
        assertEquals(List.of("group.floor-up"), ids("MapWindow\tbutton\t+5"));
        assertEquals(List.of("modebar.go"), ids("MainWindow\tbutton\tGO"));
        assertEquals(List.of("route.go"), ids("RouteWindow\tbutton\tGO"));
        assertEquals(List.of("map.go-to"), ids("MapWindow\tbutton\tGO TO"));
        assertEquals(List.of("map.follow"), ids("MapWindow\tbutton\tFOLLOW: ON"));
        assertEquals(List.of("tools.record-video"), ids("MainWindow\tmenu row\tRECORD VIDEO Every armed flight, to Videos"));
        assertEquals(List.of("tools.video"), ids("MainWindow\tmenu row\tVIDEO AUTO picks by the link"));
        assertEquals(List.of(), ids("MainWindow\tbutton\tVIDEO"));
        assertEquals(List.of("tools.osd"), ids("MainWindow\tmenu row\tOSD The HUD over the video (F2)"));
        assertEquals(List.of("tools.osd-key"), ids("MainWindow\tkey\tF2"));
        assertEquals(List.of("tools.stanag-streams"), ids("MainWindow\tmenu row\tSTANAG 4609 STREAMS One per drone, for ATAK, QGIS, VLC. On a weak link..."));
        assertEquals(List.of("calibrate.axis"), ids("CalibrationDialog\ttick box\tAUX5"));
        assertEquals(List.of("find.copy"), ids("FindDroneDialog\tbutton\tCOPY MGRS"));
        assertEquals(List.of("view.pin"), ids("DroneViewWindow\ttoggle\tPIN"));
        assertEquals(List.of("ardu.motors"), ids("WizardDialog\tbutton\tC"));
        assertEquals(List.of("motortest.stop-all"), ids("MotorTestDialog\tkey\tSPACE"));
        assertEquals(List.of("radio.arm"), ids("Radio\tswitch\tARM up"));
        assertEquals(List.of("radio.disarm"), ids("Radio\tswitch\tARM low"));
        assertEquals(List.of("radio.mode-low"), ids("Radio\tswitch\tMODE low"));
        assertEquals(List.of("radio.call-reserve"), ids("Radio\tbutton\tCALL RESERVE"));
        assertEquals(List.of("radio.discard-lead"), ids("Radio\tbutton\tDISCARD LEAD"));
        assertEquals(List.of("radio.unplugged"), ids("Radio\tcable\tunplugged"));
        assertEquals(List.of("route.drag-point"), ids("MapWindow\tdrag\tMapView"));
        assertEquals(List.of(), ids("StanagDialog\tfield\t127.0.0.1:15000"));
        // found as drift in those runs, rows since
        assertEquals(List.of("map.pop-out"), ids("MainWindow\tbutton\tPOP OUT MAP"));
        assertEquals(List.of("map.map-tools.tools"), ids("MapWindow\tbutton\tTOOLS"));
        assertEquals(List.of(), ids("MainWindow\tbutton\tTOOLS"));
        assertEquals(List.of("place.height-asked"), ids("JDialog \"Input\"\tfield\t35"));
        assertEquals(List.of("map.go-to.go"), ids("JDialog \"Go to position\"\tbutton\tGo and pin"));
    }
}
