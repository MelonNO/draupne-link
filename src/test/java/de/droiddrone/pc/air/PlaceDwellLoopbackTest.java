package de.droiddrone.pc.air;

import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.air.virt.VirtualFleetPhone;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-26 (F-222, the lab's run lab-1710: a group formed round a reserve still on its launch climb, "RESERVE ARRIVED"
 * a second later, 6 m over its place): on the wire, the GroupLink's word of how long a follower has stood in its place
 * (inPlaceForMs) - none while it is IN_CELL by the group's word but metres off its place's height, two seconds once it
 * has held there. A virtual phone on loopback (the phone's fleet role, a kinematic copter climbing slowly); real time,
 * about 20 s.
 */
class PlaceDwellLoopbackTest {
    static final double LAT = 60.0, LON = 10.0, GROUND = 0;
    private final List<VirtualFleetPhone> phones = new ArrayList<>();
    private GroupLink link;

    @AfterEach
    void close() {
        if (link != null) link.close();
        for (VirtualFleetPhone p : phones) p.close();
    }

    private VirtualFleetPhone phone(String id, double e, double n, double alt) throws Exception {
        VirtualFleetPhone p = new VirtualFleetPhone(id, LAT, LON, GROUND, e, n, alt, "DD");
        phones.add(p);
        link.phone(id, p.address());
        return p;
    }

    /** One look at the group, on its lock (never in the middle of a tick): F1's state, how far off its place, its dwell. */
    private record Look(GroupController.State state, double offH, double offV, long inPlaceMs) {}

    private Look look(String id) {
        synchronized (link) {
            GroupController g = link.controller();
            GroupController.Member m = g == null ? null : g.members().get(id);
            double[] p = g == null ? null : g.cellPlace(id);
            // before its first report in the group (lastAlt 0, the ground here): nothing known of where it is
            if (m == null || p == null || m.lastAlt < 1) return new Look(m == null ? null : m.state, Double.NaN, Double.NaN, link.inPlaceForMs(id, MonoClock.ms()));
            return new Look(m.state, m.lastPos.dist(new V2(p[0], p[1])), m.lastAlt - p[2], link.inPlaceForMs(id, MonoClock.ms()));
        }
    }

    @Test
    void inItsPlaceByTheGroupsWordButMetresOffItIsNotStandingThere() throws Exception {
        link = new GroupLink("DD", new GroupLink.Listener() {
            public void event(String text) {
            }

            public void newLead(String drone) {
            }
        });
        VirtualFleetPhone lead = phone("Lead", 0, 80, 100);
        synchronized (lead.copter) {
            lead.copter.pilot(0, 80, 100);
        }
        VirtualFleetPhone f1 = phone("F1", 0, 0, 45); // under its place: formed round it, it climbs there slowly
        synchronized (f1.copter) {
            f1.copter.climb = 1.5;
            f1.copter.descent = 1.5;
        }
        List<String> all = List.of("Lead", "F1");
        link.track(all);
        long until = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < until && all.stream().anyMatch(d -> link.status(d) == null)) Thread.sleep(50);
        assertNull(link.form("Lead", List.of("F1"), GROUND), "formed");
        boolean offButInCell = false;
        Look steady = null;
        List<String> seen = new ArrayList<>();
        until = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < until) {
            Look k = look("F1");
            if (seen.size() < 400) seen.add(k.toString());
            boolean inBand = k.offH() < GroupController.REACHED_H_M && Math.abs(k.offV()) < GroupController.REACHED_V_M;
            if (k.state() == GroupController.State.IN_CELL && !Double.isNaN(k.offV()) && !inBand) {
                offButInCell = true;
                assertEquals(-1, k.inPlaceMs(), "IN_CELL " + Math.round(k.offH()) + " m aside, " + Math.round(k.offV())
                        + " m in height: not standing in its place");
            }
            if (k.inPlaceMs() >= 0) assertTrue(inBand, "standing in its place only within its band: " + k);
            if (k.inPlaceMs() >= PlaceDwell.STEADY_MS) {
                steady = k;
                break;
            }
            Thread.sleep(100);
        }
        assertTrue(offButInCell, "the group's IN_CELL came while it was still off its place (its climb): " + seen);
        assertNotNull(steady, "it stood in its place two seconds in the end: " + seen);
    }
}
