package de.droiddrone.pc.sitl;

import de.droiddrone.common.group.GeoLocal;
import de.droiddrone.pc.air.AirParams;
import de.droiddrone.pc.air.V2;
import de.droiddrone.pc.air.Wedge;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 2026-11-25 T2 / WEDGE: what the SITL gates measure of the wedge (the pilot's Q-43 - Q-60), kept apart from SITL so a
 * plain test (WedgeChecksTest) checks the measures themselves before a real-time run of 20 minutes relies on them.
 * Positions are SITL's own (MavSession.position): {lat, lon, height AMSL, height over home, vU, vE, vN}.
 */
final class WedgeChecks {
    private WedgeChecks() {
    }

    /** The protection (Q-57): 8 m sideways and 8 m in height - a loss only inside both. Before: 10 m and 9.5 m. */
    static final AirParams P = AirParams.defaults();
    /** The wedge's places, as the PC's controller lays them out with the default settings. */
    static final Wedge W = new Wedge(P);
    /** A drone this close to where it should be is there (the pilot's "within 3 m"). */
    static final double NEAR_M = 3;

    /** How far a pair is outside the protection: the more of sideways - radiusM and height - vertM; negative: a loss. */
    static double margin(double[] a, double[] b) {
        return Math.max(GeoLocal.distance(a[0], a[1], b[0], b[1]) - P.radiusM(), Math.abs(a[2] - b[2]) - P.vertM());
    }

    /** One follower in the wedge: its place number, the place the PC gives it {lat, lon, AMSL}, where it is (SITL's). */
    record Seat(String id, int n, double[] place, double[] at) {}

    /**
     * Why these followers are not in the wedge (null: they are): places 1 to n taken, one drone each; each drone within
     * tolM of its place; each place one step ({@link AirParams#layerM}) over the floor for the point and a step higher
     * each rank (Q-51, Q-54, Q-59: the two places of a rank share a height); and the places the V of {@link Wedge} turned
     * by the heading round the point: rank r backM r back, cellM r out, even places left (Q-55).
     */
    static String formedWhy(List<Seat> seats, int followers, double groundAmsl, double psiDeg, double tolM) {
        Seat point = null;
        Set<Integer> taken = new java.util.TreeSet<>();
        for (Seat s : seats) {
            if (!taken.add(s.n())) return "place " + s.n() + " twice";
            if (s.n() == 1) point = s;
        }
        Set<Integer> want = new java.util.TreeSet<>();
        for (int n = 1; n <= followers; n++) want.add(n);
        if (!taken.equals(want)) return "places " + taken + ", not " + want;
        for (Seat s : seats) {
            double h = GeoLocal.distance(s.place()[0], s.place()[1], s.at()[0], s.at()[1]), v = s.at()[2] - s.place()[2];
            if (Math.hypot(h, v) > tolM) return s.id() + " " + fmt(Math.hypot(h, v)) + " m from place " + s.n() + " (" + fmt(h) + " sideways, " + fmt(v) + " up)";
            double rankAlt = groundAmsl + P.floorM() + (Wedge.rank(s.n()) + 1) * P.layerM();
            if (Math.abs(s.place()[2] - rankAlt) > 0.5) return "place " + s.n() + " at " + fmt(s.place()[2] - groundAmsl) + " m, its rank's "
                    + fmt(rankAlt - groundAmsl) + " m";
        }
        for (Seat s : seats) { // the V, from the point's place in the wedge's own frame
            V2 off = Wedge.toLocal(new V2(GeoLocal.east(point.place()[0], point.place()[1], s.place()[0], s.place()[1]),
                    GeoLocal.north(point.place()[0], point.place()[1], s.place()[0], s.place()[1])), psiDeg);
            V2 want1 = W.at(s.n()).minus(W.at(1));
            if (off.dist(want1) > 0.5) return "place " + s.n() + " " + fmt(off.e()) + " m right / " + fmt(off.n()) + " m ahead of the point, not "
                    + fmt(want1.e()) + " / " + fmt(want1.n());
        }
        return null;
    }

    /**
     * A drone leaving straight forward at its own height (Q-47: DISCARD LEAD's new lead out of the point): from where it
     * started, in the wedge's frame at the heading then - how far it went ahead, back, to the side, up or down.
     */
    static final class Forward {
        final double lat0, lon0, alt0, psiDeg;
        double aheadM, backM, sideM, upDownM;

        Forward(double[] start, double psiDeg) {
            lat0 = start[0];
            lon0 = start[1];
            alt0 = start[2];
            this.psiDeg = psiDeg;
        }

        void sample(double[] p) {
            if (p == null) return;
            V2 l = Wedge.toLocal(new V2(GeoLocal.east(lat0, lon0, p[0], p[1]), GeoLocal.north(lat0, lon0, p[0], p[1])), psiDeg);
            aheadM = Math.max(aheadM, l.n());
            backM = Math.max(backM, -l.n());
            sideM = Math.max(sideM, Math.abs(l.e()));
            upDownM = Math.max(upDownM, Math.abs(p[2] - alt0));
        }

        /** Why this was not straight forward at its own height, at least minAheadM (null: it was). */
        String why(double minAheadM) {
            if (aheadM < minAheadM) return "only " + fmt(aheadM) + " m ahead";
            if (sideM > NEAR_M) return fmt(sideM) + " m to the side";
            if (backM > NEAR_M) return fmt(backM) + " m back";
            if (upDownM > NEAR_M) return fmt(upDownM) + " m off its height";
            return null;
        }

        @Override
        public String toString() {
            return "ahead " + fmt(aheadM) + ", back " + fmt(backM) + ", side " + fmt(sideM) + ", height " + fmt(upDownM) + " m";
        }
    }

    /**
     * A follower cut off from the PC, as the wedge has it leave (Q-47, AC-37; its exit plan's lane 0 m long): it brakes
     * where it is, holds there 2 min (and its plan's start delay), then its RTL climbs straight up where it stopped
     * (RTL_CONE_SLOPE 0) to its return height. Fed each sample: where it braked and how far it moved while holding, when
     * RTL came, how far it drifted climbing, and how close it came sideways to any other drone within the vertical
     * protection of it while climbing - "climbs through their heights".
     */
    static final class CutOff {
        /** Under this ground speed (m/s): stopped, where its brake left it. */
        static final double STILL_MS = 0.5;
        /** The climb ends this close under its return height (ArduPilot takes a point as reached within 2 m). */
        static final double TOP_M = 2.5;
        final String id;
        final long cutAt;
        final double returnAmsl;
        double[] brakeAt;
        double holdDriftM, climbDriftM, highestAmsl = Double.NaN;
        long rtlAt = -1;
        double[] rtlFrom;
        boolean climbed;
        double sideM = Double.POSITIVE_INFINITY;
        String sideWho = "";
        /** The drones it came within the vertical protection of while climbing. */
        final Set<String> crossed = new LinkedHashSet<>();

        CutOff(String id, long cutAt, double returnAmsl) {
            this.id = id;
            this.cutAt = cutAt;
            this.returnAmsl = returnAmsl;
        }

        /** me: its position; rtl: ArduPilot says RTL; others: every other drone's position by name (null: not known). */
        void sample(long now, double[] me, boolean rtl, Map<String, double[]> others) {
            if (me == null || climbed) return;
            if (rtlAt < 0 && !rtl) {
                if (brakeAt == null && now - cutAt >= 2000 && (Math.hypot(me[5], me[6]) < STILL_MS || now - cutAt >= 15_000)) brakeAt = me.clone();
                if (brakeAt != null) holdDriftM = Math.max(holdDriftM, GeoLocal.distance(brakeAt[0], brakeAt[1], me[0], me[1]));
                return;
            }
            if (rtlAt < 0) {
                rtlAt = now;
                rtlFrom = me.clone();
            }
            highestAmsl = Double.isNaN(highestAmsl) ? me[2] : Math.max(highestAmsl, me[2]);
            if (me[2] >= returnAmsl - TOP_M) {
                climbed = true;
                return;
            }
            climbDriftM = Math.max(climbDriftM, GeoLocal.distance(rtlFrom[0], rtlFrom[1], me[0], me[1]));
            for (Map.Entry<String, double[]> e : others.entrySet()) {
                double[] q = e.getValue();
                if (e.getKey().equals(id) || q == null || q[3] < 3) continue; // on the ground
                if (Math.abs(me[2] - q[2]) >= P.vertM()) continue;
                crossed.add(e.getKey());
                double h = GeoLocal.distance(me[0], me[1], q[0], q[1]);
                if (h < sideM) {
                    sideM = h;
                    sideWho = e.getKey() + " at " + fmt(q[3]) + " m, " + fmt(me[3]) + " m up";
                }
            }
        }

        /** Why its way out was not the wedge's (null: it was); holdS: its plan's hold and start delay. */
        String why(double holdS) {
            if (brakeAt == null) return id + " never stopped after the cut";
            if (holdDriftM > NEAR_M) return id + " moved " + fmt(holdDriftM) + " m while holding";
            if (rtlAt < 0) return id + ": no RTL";
            double waited = (rtlAt - cutAt) / 1000.0;
            if (waited < holdS - 2 || waited > holdS + 15) return id + ": RTL " + fmt(waited) + " s after the cut, its hold " + fmt(holdS) + " s";
            if (GeoLocal.distance(brakeAt[0], brakeAt[1], rtlFrom[0], rtlFrom[1]) > NEAR_M) return id + ": its RTL started away from where it braked";
            if (!climbed) return id + ": climbed to " + fmt(highestAmsl) + " m, not its " + fmt(returnAmsl) + " m";
            if (climbDriftM > NEAR_M) return id + " drifted " + fmt(climbDriftM) + " m climbing";
            if (sideM < P.radiusM()) return id + " " + fmt(sideM) + " m sideways from " + sideWho + " climbing";
            return null;
        }

        @Override
        public String toString() {
            return id + ": held " + fmt(holdDriftM) + " m, RTL after " + (rtlAt < 0 ? "-" : fmt((rtlAt - cutAt) / 1000.0)) + " s, climb drift "
                    + fmt(climbDriftM) + " m, nearest within the height protection " + (crossed.isEmpty() ? "none" : fmt(sideM) + " m (" + sideWho + ")");
        }
    }

    /** A cut-off follower's wait before it leaves: the phone's hold (FollowerBrain.holdMs, AC-37) and its plan's start delay, s. */
    static double holdS(de.droiddrone.common.group.ExitPlan plan) {
        return new de.droiddrone.common.group.FollowerBrain(1000).holdMs / 1000.0 + plan.startDelayS;
    }

    static String fmt(double v) {
        return String.format(java.util.Locale.ROOT, "%.1f", v);
    }
}
