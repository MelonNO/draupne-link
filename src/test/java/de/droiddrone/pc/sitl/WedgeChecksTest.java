package de.droiddrone.pc.sitl;

import de.droiddrone.common.group.GeoLocal;
import de.droiddrone.pc.air.V2;
import de.droiddrone.pc.air.Wedge;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25 T2 / WEDGE: the SITL gates' own measures (WedgeChecks), on made-up tracks - no SITL: the protection's margin,
 * the wedge formed or why not, straight forward at its own height, and a cut-off follower's brake, hold and straight-up
 * climb. A wrong measure would cost a real-time run of 20 minutes to find.
 */
class WedgeChecksTest {
    static final double LAT = 59.92, LON = 10.73, GROUND = 100;

    /** As MavSession.position: e / n metres from (LAT, LON), height AMSL (home at GROUND), velocity east / north. */
    static double[] pos(double e, double n, double amsl, double ve, double vn) {
        double[] ll = GeoLocal.offset(LAT, LON, e, n);
        return new double[]{ll[0], ll[1], amsl, amsl - GROUND, 0, ve, vn};
    }

    @Test
    void theMarginIsTheProtectionsEightAndEight() {
        assertEquals(0.5, WedgeChecks.margin(pos(0, 0, 150, 0, 0), pos(8.5, 0, 150, 0, 0)), 0.05, "8.5 m sideways");
        assertEquals(1, WedgeChecks.margin(pos(0, 0, 150, 0, 0), pos(3, 0, 159, 0, 0)), 0.05, "9 m in height");
        assertTrue(WedgeChecks.margin(pos(0, 0, 150, 0, 0), pos(7, 0, 157, 0, 0)) < 0, "inside both: a loss");
        assertTrue(WedgeChecks.margin(pos(0, 0, 150, 0, 0), pos(5, 0, 158.5, 0, 0)) > 0, "the cube's 9.5 m called this a loss; 8 m doesn't");
    }

    /** The wedge as the PC lays it out, turned to psi round (0, 0); each drone at its place and offM east of it. */
    static List<WedgeChecks.Seat> wedge(int followers, double psi, double offM) {
        List<WedgeChecks.Seat> out = new ArrayList<>();
        for (int n = 1; n <= followers; n++) {
            V2 w = Wedge.toWorld(WedgeChecks.W.at(n), psi);
            double alt = GROUND + WedgeChecks.W.alt(n);
            double[] place = pos(w.e(), w.n(), alt, 0, 0);
            out.add(new WedgeChecks.Seat("F" + n, n, new double[]{place[0], place[1], alt}, pos(w.e() + offM, w.n(), alt, 0, 0)));
        }
        return out;
    }

    @Test
    void theWedgeFormedOrWhyNot() {
        assertNull(WedgeChecks.formedWhy(wedge(4, 0, 1), 4, GROUND, 0, 3));
        assertNull(WedgeChecks.formedWhy(wedge(4, 135, 2.5), 4, GROUND, 135, 3), "turned: the V in its own frame");
        assertTrue(WedgeChecks.formedWhy(wedge(4, 0, 3.5), 4, GROUND, 0, 3).contains("from place"), "3.5 m off");
        assertTrue(WedgeChecks.formedWhy(wedge(3, 0, 0), 4, GROUND, 0, 3).startsWith("places"), "one place empty");
        assertNotNull(WedgeChecks.formedWhy(wedge(4, 0, 0), 4, GROUND, 90, 3), "another heading: not this V");
        // mirrored: 2 on the right, 3 on the left (Q-55: even places left)
        List<WedgeChecks.Seat> m = wedge(4, 0, 0);
        WedgeChecks.Seat two = m.get(1), three = m.get(2);
        m.set(1, new WedgeChecks.Seat("F2", 2, three.place(), three.at()));
        m.set(2, new WedgeChecks.Seat("F3", 3, two.place(), two.at()));
        assertTrue(WedgeChecks.formedWhy(m, 4, GROUND, 0, 3).startsWith("place 2"), WedgeChecks.formedWhy(m, 4, GROUND, 0, 3));
        // a place a step too high for its rank (Q-54)
        List<WedgeChecks.Seat> h = wedge(4, 0, 0);
        WedgeChecks.Seat four = h.get(3);
        double[] up = four.place().clone(), at = four.at().clone();
        up[2] += 10;
        at[2] += 10;
        h.set(3, new WedgeChecks.Seat("F4", 4, up, at));
        assertTrue(WedgeChecks.formedWhy(h, 4, GROUND, 0, 3).contains("its rank's 70.0 m"), WedgeChecks.formedWhy(h, 4, GROUND, 0, 3));
    }

    /** A way out from (0, 0) at 150 m: ahead metres along psi, side metres to its right at the end, down metres at the end. */
    static WedgeChecks.Forward way(double psi, double ahead, double side, double down, double backFirst) {
        WedgeChecks.Forward f = new WedgeChecks.Forward(pos(0, 0, 150, 0, 0), psi);
        for (double b = 0; b <= backFirst; b += 0.5) f.sample(at(psi, 0, -b, 150));
        for (double a = 0; a <= ahead + 1e-9; a += 0.5) {
            double k = a / ahead;
            f.sample(at(psi, side * k, a, 150 - down * k + 0.3 * Math.sin(a)));
        }
        return f;
    }

    static double[] at(double psi, double right, double ahead, double amsl) {
        V2 w = Wedge.toWorld(new V2(right, ahead), psi);
        return pos(w.e(), w.n(), amsl, 0, 0);
    }

    @Test
    void straightForwardAtItsOwnHeightOrWhyNot() {
        assertNull(way(30, 28, 1, 0.5, 0).why(25), way(30, 28, 1, 0.5, 0).toString());
        assertNull(way(200, 28, -2.5, 0, 1).why(25), "the other way round: still forward along its heading");
        assertTrue(way(30, 28, 5, 0, 0).why(25).contains("to the side"));
        assertTrue(way(30, 10, 0, 0, 0).why(25).startsWith("only"));
        assertTrue(way(30, 28, 0, 4, 0).why(25).contains("off its height"));
        assertTrue(way(30, 28, 0, 0, 4).why(25).contains("back"));
        WedgeChecks.Forward wrong = new WedgeChecks.Forward(pos(0, 0, 150, 0, 0), 0);
        for (double a = 0; a <= 28; a += 0.5) wrong.sample(at(90, 0, a, 150)); // east, the wedge facing north
        assertNotNull(wrong.why(25), "sideways out of the point is no forward exit");
    }

    /**
     * A cut-off follower: braking 2 s from 2 m/s, holding at (0, 2) with 0.3 m of wander until holdEndS, then RTL up to
     * topAmsl at 2.5 m/s (its return height 195 m), drifting east driftM over 45 m of climb.
     */
    static WedgeChecks.CutOff cutOff(double holdEndS, double driftM, double topAmsl, Map<String, double[]> others) {
        long t0 = 1_000_000, t = t0;
        WedgeChecks.CutOff w = new WedgeChecks.CutOff("F1", t0, 195);
        for (; t < t0 + 2000; t += 250) {
            double s = (t - t0) / 1000.0;
            w.sample(t, pos(0, 2 * s - s * s / 2, 150, 0, 2 - s), false, others);
        }
        for (; t < t0 + Math.round(holdEndS * 1000); t += 250) {
            double dt = t - t0 - 2000;
            w.sample(t, pos(0.3 * Math.sin(dt / 7000.0), 2 + 0.3 * Math.sin(dt / 5000.0), 150, 0.1, 0), false, others);
        }
        for (double alt = 150; alt <= topAmsl; alt += 0.625, t += 250) {
            w.sample(t, pos(driftM * (alt - 150) / 45, 2, alt, 0, 0), true, others);
        }
        return w;
    }

    static Map<String, double[]> others() {
        Map<String, double[]> o = new LinkedHashMap<>();
        o.put("F2", pos(-10, -8, 160, 0, 0)); // the rank behind: 14.1 m sideways, a step up
        o.put("F4", pos(-20, -18, 170, 0, 0));
        o.put("Lead", pos(20, 42, 180, 0, 0));
        o.put("R1", pos(1, 2, 100.5, 0, 0)); // on the ground under it: no one to keep clear of
        return o;
    }

    @Test
    void aCutOffFollowerBrakesHoldsAndClimbsStraightUpOrWhyNot() {
        WedgeChecks.CutOff ok = cutOff(120, 1, 196, others());
        assertTrue(ok.climbed, ok.toString());
        assertNull(ok.why(120), ok.toString());
        assertEquals(Set.of("F2", "F4", "Lead"), ok.crossed, "climbed through their heights; not R1 on the ground");
        assertEquals(Math.hypot(10, 10), ok.sideM, 0.3, ok.toString());
        assertEquals(2, GeoLocal.north(LAT, LON, ok.brakeAt[0], ok.brakeAt[1]), 0.1, "braked 2 m on");
        assertTrue(ok.holdDriftM < 1, ok.toString());

        assertTrue(cutOff(120, 5, 196, others()).why(120).contains("drifted"), "5 m drift climbing");
        assertTrue(cutOff(60, 1, 196, others()).why(120).contains("RTL 60.0 s"), "left before its hold's end");
        assertTrue(cutOff(120, 1, 180, others()).why(120).contains("climbed to"), "never at its return height");
        Map<String, double[]> near = others();
        near.put("F3", pos(6, 2, 165, 0, 0)); // 6 m sideways, within 8 m of its height on the way up
        assertTrue(cutOff(120, 0, 196, near).why(120).contains("m sideways from F3"), cutOff(120, 0, 196, near).toString());
        assertEquals(135, WedgeChecks.holdS(new de.droiddrone.common.group.ExitPlan(0, 1, 0, 15, 90, LAT, LON, 150)), 1e-9,
                "the phone's 2 min hold and the plan's start delay");
    }
}
