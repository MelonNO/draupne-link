package de.droiddrone.pc.air;

import de.droiddrone.pc.air.virt.VirtualAirspace;
import de.droiddrone.pc.air.virt.VirtualCopter;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25 (test day, AG-FLEET): FOLLOW GROUP's followers lost mid-group, in the kinematic model (simulated time) -
 * what the group keeps of them afterwards. Names made up.
 */
class GroupTestDayTest {
    private static boolean has(VirtualAirspace a, String event) {
        return a.events.stream().anyMatch(e -> e.contains(event));
    }

    /**
     * A follower a rank back whose pack drains fast. 2026-11-25 WEDGE (Q-46): nobody is under anybody - at 3 % it lands
     * straight down its own column; before, a drone over the cube's bottom row left for a shaft in time (AC-24, at 7 % or
     * 90 s of its drain ahead).
     */
    private static String upperDrainer(VirtualAirspace a) {
        return Groups.inPlace(a, 2).id;
    }

    /** Down straight under its place: within a few metres of it. */
    private static void downUnderItsPlace(VirtualAirspace a, String id, double[] place) {
        VirtualCopter c = a.copters.get(id);
        assertTrue(c.landed, id + " down: " + a.events);
        assertEquals(place[0], c.e, 4, id + " straight down its column (east)");
        assertEquals(place[1], c.n, 4, id + " straight down its column (north)");
    }

    @Test
    void aFollowerDrainingFastLandsStraightDownAtThreePercent() {
        VirtualAirspace a = Groups.group(12, 67);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, a.copters.get("LEAD").u);
        a.run(3);
        String id = upperDrainer(a);
        double[] place = a.gc.cellPlace(id);
        a.copters.get(id).battery = 40;
        a.copters.get(id).drainPerS = 0.5;
        a.run(60);
        assertFalse(has(a, "LAND 3% " + id), "not before 3 %: " + a.events);
        a.run(60);
        assertTrue(has(a, "LAND 3% " + id), "40 % at 0.5 %/s: 3 % after 74 s " + a.events);
        a.run(60);
        downUnderItsPlace(a, id, place);
        assertTrue(a.separated(), Groups.describe(a));
    }

    /**
     * The same after one report without its battery (255: the phone didn't know it a moment - its FC's telemetry gap).
     * Before, that report made the pack's drain rate "not a number" for good: it never counted as near its 3 %.
     */
    @Test
    void oneReportWithoutItsBatteryChangesNothing() {
        VirtualAirspace a = Groups.group(12, 67);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, a.copters.get("LEAD").u);
        a.run(3);
        String id = upperDrainer(a);
        double[] place = a.gc.cellPlace(id);
        a.copters.get(id).battery = Double.NaN; // its report: battery not known
        a.run(0.5);
        a.copters.get(id).battery = 40;
        a.copters.get(id).drainPerS = 0.5;
        a.run(60);
        assertTrue(a.gc.members().get(id).drainPerS > 0.3, "its drain rate known again: " + a.gc.members().get(id).drainPerS);
        a.run(120);
        assertTrue(has(a, "LAND 3% " + id), "40 % at 0.5 %/s " + a.events);
        downUnderItsPlace(a, id, place);
    }

    /** A follower that lands (3 %) leaves the group: its cell and its count go. */
    @Test
    void aFollowerThatLandsLeavesTheGroup() {
        VirtualAirspace a = Groups.group(12, 65);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, a.copters.get("LEAD").u);
        a.run(3);
        a.copters.get("F03").battery = 2;
        a.run(180);
        assertTrue(a.copters.get("F03").landed, a.events.toString());
        assertFalse(a.gc.members().containsKey("F03"), () -> "landed: no member any more " + a.gc.members().get("F03").state());
    }

    /**
     * AC-37: a follower cut off flies its exit plan home and lands there; its link comes back on the ground (near the
     * pilot): it is no member any more - its airspace by the group no longer held. Before, it stayed a GONE member for
     * good, the area where it was cut off held ("held:F03") for as long as the group flew.
     */
    @Test
    void aFollowerHeardAgainAfterItLandedAtHomeLeavesTheGroup() {
        VirtualAirspace a = Groups.group(12, 66);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, a.copters.get("LEAD").u);
        a.run(3);
        a.setLink("F03", false);
        for (int i = 0; i < 9000 && !a.copters.get("F03").landed; i++) a.step();
        assertTrue(a.copters.get("F03").landed, "home by its exit plan " + a.events);
        a.setLink("F03", true);
        a.run(5);
        assertFalse(a.gc.members().containsKey("F03"), () -> "down: no member any more " + a.gc.members().get("F03").state() + " " + a.events);
    }

    /**
     * AC-38: a follower left behind (cut off over 30 s) and heard again rejoins like a reserve - and is no longer a drone
     * left behind: whatever ends its flight later (landing, DISCARD LEAD taking it out of the group) ends its membership.
     * Before, its "gone by" time from the link loss stayed on it, and a GONE member with one is kept for good.
     */
    @Test
    void aFollowerBackAfterTheGroupMovedAwayIsNoLongerLeftBehind() {
        VirtualAirspace a = Groups.group(12, 65);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, a.copters.get("LEAD").u);
        a.run(3);
        a.setLink("F03", false);
        a.run(40);
        assertTrue(a.gc.members().get("F03").goneBy > 0, "left behind");
        a.setLink("F03", true);
        a.run(10);
        assertTrue(has(a, "REJOIN F03"), a.events.toString());
        assertTrue(a.gc.members().get("F03").goneBy < 0, "back: not left behind any more");
    }

    /**
     * AC-37 / AC-38: a follower cut off for over 30 s (the group moves away from it), heard again (it rejoins like a
     * reserve), later lands at 3 %: it leaves the group like any follower that lands. Before, the "left behind" time it
     * had from its link loss stayed on it - it stayed a member, GONE, for good: counted in the GROUP's number, its
     * airspace held, and a GUIDED POINT for it refused as "flies in the group".
     */
    @Test
    void aFollowerBackAfterTheGroupMovedAwayLeavesTheGroupWhenItLands() {
        VirtualAirspace a = Groups.group(12, 65);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, a.copters.get("LEAD").u);
        a.run(3);
        a.setLink("F03", false);
        a.run(40);
        assertTrue(has(a, "MOVE AWAY FROM F03"), a.events.toString());
        a.setLink("F03", true);
        a.run(90);
        assertTrue(has(a, "REJOIN F03"), a.events.toString());
        a.copters.get("F03").battery = 2;
        a.run(180);
        assertTrue(a.copters.get("F03").landed, a.events.toString());
        assertFalse(a.gc.members().containsKey("F03"), () -> "landed: no member any more " + a.gc.members().get("F03").state() + " " + a.events);
    }
}
