package de.droiddrone.pc.air;

/**
 * The fleet's airspace numbers (PRD "Key numbers", areas E and K), with the pilot's choices as defaults.
 * <p>
 * The WEDGE (2026-11-25, the pilot's Q-43 - Q-60; {@link Wedge}, replacing the cube): each rank sits {@link #backM}
 * behind the one before it, {@link #cellM} further out to each side and {@link #layerM} higher (the height step).
 * Protection is 8 m sideways ({@link #radiusM}) and 8 m in height ({@link #vertM}, Q-57): the height step is no
 * longer the vertical protection - before, a loss was inside the layer spacing less half a metre. Phase A: the cell
 * 10 m (Q-56, Q-58: neighbours 14.1 m apart); the size check is the neighbours' distance, hypot(cell, back), at least
 * the radius + 5 (AC-6), and the cell at least the radius + 2. The group's edge is the wedge's hull round its places
 * and shafts ({@link Wedge#outsideEdge}); the cube's square rings (lane, hop ring, edge 56 m) went with it.
 * <p>
 * The lead's dead zone (2026-11-24, the pilot: "50 meters of dead zone from where the edge of formation and the distance
 * that is too close to the formation"): the leash and the distance kept are measured from the group's EDGE, as the
 * keep-out zone is - before, from its centre, and a square's corner reaches further than its face: off a corner the lead
 * had 12 m between the keep-out zone and the leash, and after a catch-up 7 m. Now the band from the keep-out zone (20 m)
 * to the leash (70 m) is 50 m wide all round; the group follows only when the lead is past it, and stops with the lead
 * 50 m from its edge - inside the band, 20 m short of the leash and 30 m from the keep-out zone.
 */
public record AirParams(
        double cellM,          // E11: spacing inside the group - the wedge's step out to the side a rank (Q-56)
        double layerM,         // K1: vertical spacing of layers
        double radiusM,        // K2: horizontal protection radius
        double keepOutM,       // K15: lead's minimum distance from the group's edge
        double leashM,         // E12: lead distance from the group's edge that starts the group moving
        double keepM,          // E10: distance from the group's edge it stops at from the lead (its catch-up's end)
        double floorM,         // E1: follower floor (the wedge's under-layer) above the ground
        double moveCapMs,      // K17: group speed while a move inside the group goes on, and a move's own speed in it
        double catchUpMs,      // FL-12: the group's top speed following the lead (the lead's own top, FleetSpeeds.LEAD_TOP_MS)
        double accelMs2,       // the group's acceleration limit (AC-18): under the drones' own (3 m/s2), so they keep up
        long lostWaitMs,       // AC-37: one drone cut off: the group moves away after this
        double lostMoveM,      // K16: how far it moves away
        long holdMs,           // AC-37: a cut-off follower's hold before its exit plan
        long refreshMs,        // K20: exit plans refreshed at least this often
        long leadSilentMs,     // E7: the lead silent this long: a follower takes over
        long orderCheckMs,     // AC-30: the battery order is checked at least this often
        long transitWaitMs,    // AC-29: waited this long for the next area: the other way round
        double ceilingM,       // K21 / AC-13: highest layer above ground; NaN: no ceiling
        double brakeMs2,       // the group's braking when it must stop or give way: the drones' own (AC-40, AC-19)
        double backM,          // WEDGE (Q-58): how far back each rank sits behind the one before it
        double vertM,          // WEDGE (Q-57): vertical protection - closer in height than this AND inside radiusM is a loss
        double wayInMs         // Q-98 (2026-11-26): a reserve's (a rejoin's) way to the wedge, outside the leash of its hull
) {
    /** The wedge's rank step back, when the settings don't say (Q-58: 10 m). */
    public static final double DEFAULT_BACK_M = 10;
    /** Vertical protection, when the settings don't say (Q-57: 8 m). */
    public static final double DEFAULT_VERT_M = 8;
    /**
     * A reserve's way in, when the settings don't say, m/s (2026-11-26, Q-98: 18; before, the catch-up's 15 - F-186). Far
     * from the wedge, in its own approach layer: the group's shape and its follow rule are not in it.
     */
    public static final double DEFAULT_WAY_IN_MS = 18;

    /** The settings before the wedge (no backM, vertM): those two at their defaults. */
    public AirParams(double cellM, double layerM, double radiusM, double keepOutM, double leashM, double keepM, double floorM,
                     double moveCapMs, double catchUpMs, double accelMs2, long lostWaitMs, double lostMoveM, long holdMs,
                     long refreshMs, long leadSilentMs, long orderCheckMs, long transitWaitMs, double ceilingM, double brakeMs2) {
        this(cellM, layerM, radiusM, keepOutM, leashM, keepM, floorM, moveCapMs, catchUpMs, accelMs2, lostWaitMs, lostMoveM,
                holdMs, refreshMs, leadSilentMs, orderCheckMs, transitWaitMs, ceilingM, brakeMs2, DEFAULT_BACK_M, DEFAULT_VERT_M);
    }

    /** The settings before Q-98 (no wayInMs): the way in at its default. */
    public AirParams(double cellM, double layerM, double radiusM, double keepOutM, double leashM, double keepM, double floorM,
                     double moveCapMs, double catchUpMs, double accelMs2, long lostWaitMs, double lostMoveM, long holdMs,
                     long refreshMs, long leadSilentMs, long orderCheckMs, long transitWaitMs, double ceilingM, double brakeMs2,
                     double backM, double vertM) {
        this(cellM, layerM, radiusM, keepOutM, leashM, keepM, floorM, moveCapMs, catchUpMs, accelMs2, lostWaitMs, lostMoveM,
                holdMs, refreshMs, leadSilentMs, orderCheckMs, transitWaitMs, ceilingM, brakeMs2, backM, vertM, DEFAULT_WAY_IN_MS);
    }

    public static AirParams defaults() {
        // 2026-11-24: leash 70 / keep 50 from the edge (the 50 m dead zone). Catch-up stays 15 m/s, moves inside the group
        // 8. The pilot asked for a formation at 70 km/h (19.4 m/s); a catch-up of 22 kept the lead's speed with 4
        // followers but not 12 (the group half speed: a follower off its cell), and lost separation in normal flight
        // (seeded random cases), after the PC went (PcNetworkLossTest) and gave TRAFFIC catching up with a hovering lead -
        // the group's follow rule and ORCA (followers 20 m apart may close at ~1 m/s) need work first. FormationSpeedTest
        // holds the target, disabled. The proofs' own faults found on the way are fixed (FleetSpeeds, PLAN_DRIFT_M)
        // 2026-11-25 WEDGE: protection 8 m sideways and 8 m in height (Q-57, the pilot: 8, not the cube's 10 / 9.5);
        // ranks 10 m back (Q-58) and 10 m out to the side (Q-56, the pilot's change; phase A: was the cube's 20)
        // 2026-11-26 (Q-98, the pilot: "Make the movement quicker"): the group 10 m/s while moves go on (was 8), a
        // reserve's way in 18 m/s (wayInMs; was the catch-up's 15). The lab's joins (16:34 - 16:39) spent most of their
        // 2:45 - 4 min behind these: a group formed round a reserve 1 km from its lead followed it at 8 m/s (the moves'
        // cap: two more reserves were on their way), 165 s for 1 km. A move's own way brakes in time, at accelMs2
        // (GroupController.safeVelocities): without, at 12 m/s the wave ran 10 m off its way. Not the pilot's 12: with the
        // group at 12 a mover that must fall back relative to it by under 1.4 m/s (its last 2 - 4 m to a point) never got
        // there in the model, which flies GUIDED about 12 % over the velocity asked - the wave after a drone's own way home
        // stalled 3.5 min (OwnWayHomeTest), a reserve never reached its place (SeparationSuiteTest's moves while
        // following); at 10 both went through as at 8. The group's catch-up stays 15:
        // at 18 its followers trailed their places 12.9 m in a 180-degree turn (WedgeMovesTest's bound 12; 22 lost
        // separation, above). A group that may stop or come down any moment and the steps away from a cut-off or
        // climbing drone keep the old 8 (GroupController.CAREFUL_MS); the lead stays at 15 (FleetSpeeds.LEAD_TOP_MS)
        // 2026-11-30 (Q-98's follow-up, the pilot's "moves in the group 12 m/s"): 12. The 12 % was the model's own, not
        // ArduPilot's - VirtualCopter set its GUIDED target a step ahead before it measured the place error, so it flew
        // 1.12 x the velocity asked and a mover asked to fall back 1.2 m/s at 12 m/s hung 2.0 - 2.4 m short of its point.
        // Measured at the same moment it flies what it is asked, and the moves close at 12 (WedgeMovesTest). Joins are
        // not quicker for it: while reserves come in the group follows at this cap and they gain on it at 18 - 12 m/s, not 18 - 10
        // (the lab's two reserves in the model: 110 s at 10, 116 s at 12, 112 s with the shorter waits at the shaft)
        return new AirParams(10, 10, 8, 20, 70, 50, 40, 12, 15, 2, 30_000, 20, 120_000, 10_000, 30_000, 300_000, 20_000, Double.NaN, 3,
                DEFAULT_BACK_M, DEFAULT_VERT_M, DEFAULT_WAY_IN_MS);
    }

    public AirParams withFloor(double floor) {
        return new AirParams(cellM, layerM, radiusM, keepOutM, leashM, keepM, floor, moveCapMs, catchUpMs, accelMs2, lostWaitMs,
                lostMoveM, holdMs, refreshMs, leadSilentMs, orderCheckMs, transitWaitMs, ceilingM, brakeMs2, backM, vertM, wayInMs);
    }

    public AirParams withCeiling(double ceiling) {
        return new AirParams(cellM, layerM, radiusM, keepOutM, leashM, keepM, floorM, moveCapMs, catchUpMs, accelMs2, lostWaitMs,
                lostMoveM, holdMs, refreshMs, leadSilentMs, orderCheckMs, transitWaitMs, ceiling, brakeMs2, backM, vertM, wayInMs);
    }

    /** The lead's dead zone: from the keep-out zone out to the leash, where it moves without the group moving. */
    public double deadZoneM() {
        return leashM - keepOutM;
    }

    /** Kept beyond the keep-out zone by the group's stop at least (so a hovering lead is no TRAFFIC). */
    public static final double KEEP_MARGIN_M = 5;

    /**
     * 2026-12-01 (Q-111): ArduPilot's own avoidance on every DRAUPNE drone (Drone setup's AVD_F_DIST_XY / AVD_F_DIST_Z,
     * ArduPlan; the kinematic model's lead, VirtualAirspace) stops a drone this far outside the protection
     * ({@link #radiusM} / {@link #vertM}), not at it. The separation checks stay at the protection. The pilot asked 12 /
     * 12 (4 m each way). Measured in the model - every FC given the others as TRAFFIC once a second, AP_Avoidance's
     * closest approach 5 s ahead - AVD_F_DIST_Z over the wedge's 10 m height step stops followers in plain FOLLOW
     * GROUP (12 / 12: 40 and 91 stops in 350 s with 8 and 16 followers; 2 and 4 at 8 / 8), and each metre of
     * AVD_F_DIST_XY over 8 adds stops on the wedge's moves, which keep 10 m (Wedge.clearSideM). So 2 m sideways (10 m)
     * and none in height (8 m): the night's seeds 125 and 270 green (a lead stopped short of a cut-off follower whose
     * predicted place was 2.5 m off), at a few more stops on moves (a wave 5 against 2, a join while following 2 against
     * 0, three DISCARDs 42 against 31). Before, 8 / 8: the protection itself.
     */
    public static final double AVOID_MARGIN_XY_M = 2, AVOID_MARGIN_Z_M = 0;

    /** 2026-12-01 (Q-111): ArduPilot's AVD_F_DIST_XY, m: the protection radius and {@link #AVOID_MARGIN_XY_M}. */
    public double avoidXyM() {
        return radiusM + AVOID_MARGIN_XY_M;
    }

    /** 2026-12-01 (Q-111): ArduPilot's AVD_F_DIST_Z, m: the vertical protection and {@link #AVOID_MARGIN_Z_M}. */
    public double avoidZM() {
        return vertM + AVOID_MARGIN_Z_M;
    }

    /**
     * AC-35 / FL-9: the settings that don't fit together, in plain words, or null when they do. Says the smallest
     * values that work. AC-6 for the wedge (2026-11-25): the nearest neighbours - a rank apart on one arm, hypot(cell,
     * back) - at least the radius + 5; and the cell at least the radius + 2, the clearance the wedge's moves keep (the
     * BACK shaft stands on the keel a cell from the next rank's places: Wedge's proof). The smallest cell in whole metres.
     */
    public String sizeProblem() {
        StringBuilder s = new StringBuilder();
        double need = radiusM + 5;
        if (Math.hypot(cellM, backM) < need - 1e-9 || cellM < radiusM + 2 - 1e-9) {
            double min = Math.max(radiusM + 2, Math.ceil(Math.sqrt(Math.max(0, need * need - backM * backM)) - 1e-9));
            s.append("Cell size at least ").append(fmt(Math.ceil(min - 1e-9))).append(" m (AC-6). ");
        }
        double minKeep = keepOutM + KEEP_MARGIN_M; // from the edge, as the keep-out zone
        if (keepM < minKeep) s.append("Distance from the lead at least ").append(fmt(minKeep)).append(" m (AC-35). ");
        if (leashM < Math.max(keepM, minKeep) + 10) s.append("Leash at least ").append(fmt(Math.max(keepM, minKeep) + 10)).append(" m (E12). ");
        if (floorM < 10) s.append("Floor at least 10 m (FL-14). ");
        return s.length() == 0 ? null : s.toString().trim();
    }

    private static String fmt(double v) {
        return v == Math.rint(v) ? Long.toString(Math.round(v)) : String.format(java.util.Locale.ROOT, "%.1f", v);
    }
}
