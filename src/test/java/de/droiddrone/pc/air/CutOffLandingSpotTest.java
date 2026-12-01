package de.droiddrone.pc.air;

import de.droiddrone.common.group.GeoLocal;
import de.droiddrone.pc.air.virt.VirtualAirspace;
import de.droiddrone.pc.air.virt.VirtualCopter;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-12-01 (Q-74, F-169; the pilot: "mark" - "a small mark at each cut-off drone's landing spot while it's on its way",
 * "don't hover here" for the lead): the group knows where each cut-off follower comes down - its last exit plan's rally
 * point - from LINK LOST until it is taken as down, or heard again. Before, nothing named it: F-169 keeps the rally points
 * off the lead when the plans are made, and a lead flown onto one later had only TRAFFIC.
 */
class CutOffLandingSpotTest {
    /** A wedge of three, its lead hovering in its band; its plans made and sent. */
    private static VirtualAirspace group() {
        VirtualAirspace a = Groups.group(3, 74);
        a.pilot = Groups.goTo(0, Groups.LEAD_N, SeparationSuiteTest.leadAlt(a));
        a.run(15);
        return a;
    }

    /** Cuts this follower off; back once the group has taken it as cut off. */
    private static GroupController.Member cut(VirtualAirspace a, String id) {
        a.setLink(id, false);
        GroupController.Member m = a.gc.members().get(id);
        for (int s = 0; m.state() != GroupController.State.LOST && s < 100; s++) a.step();
        assertEquals(GroupController.State.LOST, m.state(), "taken as cut off");
        return m;
    }

    @Test
    void aCutOffFollowersLandingSpotIsKnownUntilItIsDownAndIsWhereItComesDown() {
        VirtualAirspace a = group();
        assertTrue(a.gc.landingSpots().isEmpty(), "nobody cut off: no spot");
        String id = Groups.inPlace(a, 2).id;
        GroupController.Member m = cut(a, id);
        double[] spot = a.gc.landingSpots().get(id);
        assertNotNull(spot, "its spot while on its way: " + a.gc.landingSpots().keySet());
        assertNotNull(m.plan, "it has a plan to fly");
        assertArrayEquals(new double[]{m.plan.rallyLat, m.plan.rallyLon}, spot, 0, "its plan's rally point");
        assertEquals(1, a.gc.landingSpots().size(), "only the cut-off one's");

        VirtualCopter c = a.copters.get(id);
        for (int s = 0; s < 1200 && m.state() == GroupController.State.LOST; s++) {
            a.run(1);
            if (m.state() == GroupController.State.LOST) assertArrayEquals(spot, a.gc.landingSpots().get(id), 0, "kept, never moved, at " + a.t() + " s");
        }
        assertEquals(GroupController.State.GONE, m.state(), "taken as down: " + a.events);
        assertFalse(a.gc.landingSpots().containsKey(id), "down: no spot any more");
        assertTrue(c.landed, "it came down");
        double[] at = GeoLocal.offset(a.lat0, a.lon0, c.e, c.n);
        double off = GeoLocal.distance(at[0], at[1], spot[0], spot[1]);
        assertTrue(off < 3, "it came down where its spot was: " + off + " m off");
    }

    @Test
    void itsSpotGoesWhenItsLinkComesBack() {
        VirtualAirspace a = group();
        String id = Groups.inPlace(a, 1).id;
        GroupController.Member m = cut(a, id);
        assertTrue(a.gc.landingSpots().containsKey(id));
        a.setLink(id, true);
        for (int s = 0; m.state() == GroupController.State.LOST && s < 100; s++) a.step();
        assertNotEquals(GroupController.State.LOST, m.state(), "heard again");
        assertTrue(a.gc.landingSpots().isEmpty(), "heard again: no spot");
    }
}
