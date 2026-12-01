package de.droiddrone.pc.air;

import de.droiddrone.pc.air.virt.VirtualAirspace;
import de.droiddrone.pc.air.virt.VirtualCopter;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-24, the pilot: "by default there is 50 meters of dead zone from where the edge of formation and the distance
 * that is too close to the formation. Basically the master should be able to move 50 meters from and to the formation
 * without the formation moving." The band runs from the keep-out zone (20 m from the group's edge) to the leash (70 m),
 * off a face and off a corner alike; past it the group follows and stops with the lead 50 m from its edge. 2026-11-25
 * WEDGE: the edge is the wedge's hull plus a protection radius - the band the same ahead of the point, off an arm and
 * behind it; past the leash the wedge turns its point to the lead as it follows.
 * <p>
 * The lead moves slowly here: coming at the group fast, it is given way to early on purpose (AC-34 looks 5 s of the
 * lead's speed ahead) - that is the keep-out zone's safety, not the dead zone's.
 */
class DeadZoneTest {
    @ParameterizedTest
    @CsvSource({"0, 1", "1, 0", "0.7071, 0.7071", "-0.7071, -0.7071"})
    void theLeadMovesInItsDeadZoneWithoutTheGroupMoving(double ue, double un) {
        for (int n : new int[]{2, 8}) {
            VirtualAirspace a = Groups.group(n, 3);
            AirParams p = a.params;
            assertEquals(50, p.deadZoneM(), 1e-9);
            V2 dir = new V2(ue, un).unit();
            double u = Groups.GROUND + Groups.leadAgl(p, n);
            VirtualCopter lead = a.copters.get("LEAD");
            V2 mid = dir.times(radiusAt(a, dir, p.keepOutM() + p.deadZoneM() / 2));
            lead.e = mid.e(); // the lead in the middle of its band in this direction before the group forms
            lead.n = mid.n();
            lead.maxSpeed = 1.5;
            a.pilot = Groups.goTo(mid.e(), mid.n(), u);
            a.run(30);
            V2 c0 = a.gc.centre();
            // from 10 m outside the keep-out zone to 2 m inside the leash: 38 m of the 50 m band, there and back
            double near = radiusAt(a, dir, p.keepOutM() + 10), far = radiusAt(a, dir, p.leashM() - 2);
            for (double r : new double[]{near, far, near}) {
                V2 to = c0.plus(dir.times(r));
                a.pilot = Groups.goTo(to.e(), to.n(), u);
                a.run(45);
            }
            double moved = a.gc.centre().dist(c0);
            assertTrue(moved < 2, n + " followers, (" + ue + ", " + un + "): the group stayed put - moved " + moved + " m");
            assertEquals(0, a.events.stream().filter(x -> x.contains(" TRAFFIC:")).count(), "no TRAFFIC in the dead zone: " + a.events); // F-206's words
        }
    }

    @ParameterizedTest
    @CsvSource({"0, 1", "0.7071, 0.7071"})
    void pastTheLeashTheGroupFollowsAndStopsWithTheLeadInTheBand(double ue, double un) {
        VirtualAirspace a = Groups.group(8, 5);
        AirParams p = a.params;
        V2 dir = new V2(ue, un).unit();
        VirtualCopter lead = a.copters.get("LEAD");
        V2 mid = dir.times(radiusAt(a, dir, p.keepOutM() + p.deadZoneM() / 2));
        lead.e = mid.e();
        lead.n = mid.n();
        double u = Groups.GROUND + Groups.leadAgl(p, 8);
        a.pilot = Groups.goTo(mid.e(), mid.n(), u);
        a.run(30);
        V2 c0 = a.gc.centre();
        V2 to = c0.plus(dir.times(radiusAt(a, dir, p.leashM() + 60)));
        a.pilot = Groups.goTo(to.e(), to.n(), u);
        a.run(150);
        assertTrue(a.gc.centre().dist(c0) > 20, "it followed");
        double out = a.gc.outsideEdge(lead.pos().minus(a.gc.centre()));
        assertEquals(p.keepM(), out, 3, "it stopped with the lead its keeping distance from its edge");
        assertTrue(out > p.keepOutM() && out < p.leashM(), "inside the dead zone: no stop-and-go");
    }

    /** How far from the centre, in this direction, a point is this far from the group's edge. */
    private static double radiusAt(VirtualAirspace a, V2 dir, double fromEdge) {
        return Groups.radiusAt(a.gc, dir, fromEdge);
    }
}
