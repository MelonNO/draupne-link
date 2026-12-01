package de.droiddrone.pc.air;

/**
 * Fleet PRD FL-9: the group designer's checks. The shape is the WEDGE's (2026-11-25, {@link Wedge}: the point lowest,
 * two places a rank behind it, each rank a height step higher, Q-54); the pilot sets the cell size (the step out to the
 * side a rank), the height step, the keep-out, the leash and the distance kept from the lead, the floor and the
 * ceiling. The size check is AC-35 ({@link AirParams#sizeProblem}), the layer check AC-13: the top rank, the over-layer
 * one step above it and the reserves' approach layers above that stay under the ceiling. Without GNSS (camera, UWB) is
 * stage 2.
 */
public final class GroupDesign {
    private GroupDesign() {
    }

    /**
     * The ceiling when none is set: 160 m above the ground (2026-11-25 WEDGE, Q-60, the pilot: room for 20 followers -
     * the wedge climbs a step a rank; before, 120 m).
     */
    public static final double DEFAULT_CEILING_M = 160;
    /** Height steps never smaller than this: the vertical protection and its margin (AC-9: 10 m; Q-57: 8 + 2). */
    public static final double MIN_LAYER_M = 10;

    /** The settings with the designer's numbers, the rest as they were. */
    public static AirParams with(AirParams p, double cellM, double layerM, double keepOutM, double leashM, double keepM,
                                 double floorM, double ceilingM) {
        return new AirParams(cellM, layerM, p.radiusM(), keepOutM, leashM, keepM, floorM, p.moveCapMs(), p.catchUpMs(), p.accelMs2(),
                p.lostWaitMs(), p.lostMoveM(), p.holdMs(), p.refreshMs(), p.leadSilentMs(), p.orderCheckMs(), p.transitWaitMs(), ceilingM,
                p.brakeMs2(), p.backM(), p.vertM(), p.wayInMs());
    }

    /** Ranks for this many followers: the point alone, then two places a rank (Q-55). */
    public static int ranks(int followers) {
        return Wedge.lastRank(followers) + 1;
    }

    /** The ceiling in force: the set one, else {@link #DEFAULT_CEILING_M}. */
    public static double ceiling(AirParams p) {
        return Double.isNaN(p.ceilingM()) ? DEFAULT_CEILING_M : p.ceilingM();
    }

    /**
     * The highest the group flies above the ground: its over-layer (the under-layer at the floor, the point a step over
     * it, a step a rank, the over-layer a step over the top rank), then one approach layer for each reserve on its way
     * (AC-5). With the default ceiling (160 m, Q-60) and floor (40 m): 20 followers fit - and a 21st, who shares rank 10.
     */
    public static double topM(AirParams p, int followers, int reserves) {
        return reserves <= 0 ? overM(p, followers) : approachM(p, followers, reserves - 1);
    }

    /** The top rank above the ground: the point a step over the floor (Q-51), each rank a step higher (Q-54). */
    public static double topRankM(AirParams p, int followers) {
        return p.floorM() + ranks(followers) * p.layerM();
    }

    /** The over-layer above the ground: a step over the top rank (re-orders cross it; {@link Wedge#overAlt}). */
    public static double overM(AirParams p, int followers) {
        return topRankM(p, followers) + p.layerM();
    }

    /**
     * AC-5: the k-th reserve's approach layer (0: the first) above the ground - a step over the over-layer (two over
     * the top rank, as the cube's were two over its top layer), one more for each reserve on its way before it. The one
     * rule for the designer's check (AC-13) and the group's own approach layers (GroupController.approachAlt).
     *
     * @param followers the wedge's size as its moves are built for it: the highest place taken, not counting the places
     *                  promised to reserves still on their way (so 19 and a reserve fit under 160 m: its approach at 160)
     */
    public static double approachM(AirParams p, int followers, int k) {
        return overM(p, followers) + (1 + Math.max(0, k)) * p.layerM();
    }

    /** Whether a height above the ground is under the ceiling in force (an approach layer before it is given out). */
    public static boolean underCeiling(AirParams p, double heightM) {
        return heightM <= ceiling(p) + 1e-6;
    }

    /** AC-13 and the layer spacing, in plain words; null when it fits. */
    public static String layerProblem(AirParams p, int followers, int reserves) {
        StringBuilder s = new StringBuilder();
        double step = Math.max(MIN_LAYER_M, p.vertM() + 2); // the wedge's moves keep vertM + 2 m from a rank by its step
        if (p.layerM() < step - 1e-9) s.append("Height steps at least ").append(Math.round(step)).append(" m. ");
        double top = topM(p, followers, reserves), ceiling = ceiling(p);
        if (!underCeiling(p, top)) {
            s.append("Top ").append(Math.round(top)).append(" m, over the ceiling of ").append(Math.round(ceiling))
                    .append(" m: fewer drones, a lower floor or smaller steps (AC-13). ");
        }
        return s.length() == 0 ? null : s.toString().trim();
    }

    /** Every check: the sizes (AC-35) and the layers (AC-13); null when all fit. */
    public static String problems(AirParams p, int followers, int reserves) {
        String size = p.sizeProblem(), layer = layerProblem(p, followers, reserves);
        if (size == null) return layer;
        return layer == null ? size : size + " " + layer;
    }
}
