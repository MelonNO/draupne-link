package de.droiddrone.pc.fleet;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RadialGradientPaint;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;

/**
 * The SITL lab's BTR (2026-11-25, the pilot: "the BTR should drive in the [SITL lab] ... gives a movement detection on
 * one of the drones ... crash into the BTR ... the BTR is now not moving ... the BTR now on fire"): the tour's vehicle
 * (BtrScene's model, textures and shadow) on the lab's real ground, in every lab camera - the phones' (so an overwatch
 * phone's motion detection sees it) and the PC-made video.
 * <p>
 * It waits out of sight until {@link #start}, then patrols a straight stretch across the watcher's view - from one end
 * to the other and back, a short halt at each end, its wheels turning. The first drone into it ({@link #hit}) stops it
 * where it is; the second sets it on fire (flames over the hull, smoke rising and drifting). Places in the lab's frame:
 * metres north / east of the lab's place, heights over the lab's ground (LabGround's). Thread-safe: the cameras draw
 * while the lab's controller moves it.
 */
public final class LabBtr {
    /** Its speed on the patrol (m/s, about 25 km/h), the halt at each end (s). */
    static final double SPEED_MS = 7, HALT_S = 3;
    /** How far around its box a drone counts as in it (metres), and how high over its roof. */
    static final double HIT_MARGIN_M = 1.5, HIT_OVER_ROOF_M = 2.0;
    /**
     * A drone that can go no lower (a SITL ground flat at its home) within this of that floor counts as down there. The
     * lab's drones have the lab's terrain since 2026-11-24 (2026-11-25, AG-TERRAIN: SitlLab.floor gives them no floor).
     */
    static final double FLOOR_MARGIN_M = 1.5;

    private final double aN, aE, bN, bE, lengthM;
    private final double[] size = BtrScene.size();
    private final BtrScene drawer = new BtrScene(0, 0, 0, 0);
    private final LabGround ground;
    private LabBtrLink.Phase phase = LabBtrLink.Phase.WAITING;
    private long startedAt;
    private int hits;
    /** Where it stopped (north, east, heading), once hit. */
    private double[] stoppedAt;
    private long burningSince;

    /**
     * @param ground the lab's real ground (its height under the vehicle), or null: flat at the lab's height
     * @param a,b    the stretch's ends {north, east}
     */
    public LabBtr(LabGround ground, double[] a, double[] b) {
        this.ground = ground;
        aN = a[0];
        aE = a[1];
        bN = b[0];
        bE = b[1];
        lengthM = Math.hypot(bN - aN, bE - aE);
    }

    /**
     * Its stretch for a watcher at (north, east) looking along headingDeg: across its view, centred aheadM in front of
     * it, halfM each way.
     */
    public static double[][] across(double north, double east, double headingDeg, double aheadM, double halfM) {
        double h = Math.toRadians(headingDeg);
        double cn = north + aheadM * Math.cos(h), ce = east + aheadM * Math.sin(h);
        double pn = -Math.sin(h), pe = Math.cos(h); // to the right of the view
        return new double[][]{{cn - halfM * pn, ce - halfM * pe}, {cn + halfM * pn, ce + halfM * pe}};
    }

    /** The watcher's camera over its ground: a drone standing on its legs. */
    static final double CAMERA_UP_M = 0.3;
    /**
     * The road's distances tried ahead of the watcher, farthest first. The phone's motion detection (NORMAL) on the lab's
     * 640 x 360 bench pictures, measured 2026-11-25 from the BTR setting off: 120 m never, 90 m 11 s, 70 m 7.5 s,
     * 50 m 2 s, 35 m 1.5 s.
     */
    static final double[] AHEAD_TRIES_M = {60, 50, 40, 30};
    /** The stretch's half length at most this share of its distance: its ends stay in the camera's view (90 degrees). */
    static final double HALF_PER_AHEAD = 0.7;
    /** Enough of the stretch in sight (its 21 points). */
    static final double SEEN_ENOUGH = 0.8;

    /**
     * Its stretch where the watcher's camera sees it (2026-11-25: across(...) put it 120 m ahead whatever the ground did;
     * at Rena that is 16 m down the slope off the airfield, out of sight of a drone standing there - its overwatch saw
     * nothing at all). The farthest of AHEAD_TRIES_M with SEEN_ENOUGH of the stretch in sight, else the one with most.
     * {a, b, {aheadM, seenShare}}. Ground null: across at the first distance.
     */
    public static double[][] seenStretch(LabGround ground, double north, double east, double headingDeg, double halfM) {
        return seenStretch(ground == null ? null : ground::heightAt, north, east, headingDeg, halfM);
    }

    /** As above on any ground: heightAt(north, east), metres. */
    static double[][] seenStretch(java.util.function.DoubleBinaryOperator heightAt, double north, double east, double headingDeg, double halfM) {
        if (heightAt == null) {
            double[][] s = across(north, east, headingDeg, AHEAD_TRIES_M[0], Math.min(halfM, AHEAD_TRIES_M[0] * HALF_PER_AHEAD));
            return new double[][]{s[0], s[1], {AHEAD_TRIES_M[0], 1}};
        }
        double[][] best = null;
        double bestSeen = -1, bestAhead = 0;
        for (double ahead : AHEAD_TRIES_M) {
            double[][] s = across(north, east, headingDeg, ahead, Math.min(halfM, ahead * HALF_PER_AHEAD));
            double seen = seenShare(heightAt, north, east, s[0], s[1]);
            if (seen >= SEEN_ENOUGH) return new double[][]{s[0], s[1], {ahead, seen}};
            if (seen > bestSeen) {
                bestSeen = seen;
                best = s;
                bestAhead = ahead;
            }
        }
        return new double[][]{best[0], best[1], {bestAhead, bestSeen}};
    }

    /** The share of the stretch a-b (21 points) where the BTR's upper half is in sight from a camera on the ground at (north, east). */
    static double seenShare(java.util.function.DoubleBinaryOperator heightAt, double north, double east, double[] a, double[] b) {
        double here = heightAt.applyAsDouble(north, east), camZ = here + CAMERA_UP_M, tall = BtrScene.size()[2];
        int seen = 0, points = 21;
        for (int i = 0; i < points; i++) {
            double f = i / (points - 1.0);
            double pn = a[0] + f * (b[0] - a[0]), pe = a[1] + f * (b[1] - a[1]);
            double dist = Math.hypot(pn - north, pe - east);
            double targetZ = drawnGround(heightAt.applyAsDouble(pn, pe), here, dist) + tall * 0.6;
            boolean clear = true;
            for (double d = 1; d < dist - 4 && clear; d += 2) {
                double t = d / dist;
                double lineZ = camZ + t * (targetZ - camZ);
                if (heightAt.applyAsDouble(north + t * (pn - north), east + t * (pe - east)) >= lineZ) clear = false;
            }
            if (clear) seen++;
        }
        return seen / (double) points;
    }

    /**
     * The ground a camera draws under the vehicle: within PLANE_M LabGround draws it flat at the camera's own spot's
     * height, and that plane hides whatever is lower - so there it stands on the plane (2026-11-25: a road down a slope
     * put it in no camera at all, the watcher's overwatch saw nothing). Farther off, its own.
     */
    static double drawnGround(double under, double cameraGround, double distM) {
        return distM <= LabGround.PLANE_M ? Math.max(under, cameraGround) : under;
    }

    public synchronized LabBtrLink.Phase phase() {
        return phase;
    }

    public synchronized int hits() {
        return hits;
    }

    /** It sets off on its patrol (again from the start; a stopped or burning one stays as it is). */
    public synchronized void start(long nowMs) {
        if (phase != LabBtrLink.Phase.WAITING && phase != LabBtrLink.Phase.DRIVING) return;
        phase = LabBtrLink.Phase.DRIVING;
        startedAt = nowMs;
    }

    /** Back out of sight, unhurt. */
    public synchronized void reset() {
        phase = LabBtrLink.Phase.WAITING;
        hits = 0;
        stoppedAt = null;
    }

    /** {north, east, heading degrees, metres driven} now; null while it waits out of sight. */
    public synchronized double[] pose(long nowMs) {
        if (phase == LabBtrLink.Phase.WAITING) return null;
        if (stoppedAt != null) return stoppedAt.clone();
        return patrol(nowMs - startedAt);
    }

    /** Where the patrol has it after ms: there and back, a halt at each end. */
    double[] patrol(long ms) {
        double leg = lengthM / SPEED_MS + HALT_S;
        double t = Math.max(0, ms / 1000.0) % (2 * leg);
        boolean back = t >= leg;
        double tl = back ? t - leg : t;
        double s = Math.min(lengthM, tl * SPEED_MS);
        double f = lengthM <= 0 ? 0 : s / lengthM;
        double n, e, heading;
        if (!back) {
            n = aN + (bN - aN) * f;
            e = aE + (bE - aE) * f;
            heading = Math.toDegrees(Math.atan2(bE - aE, bN - aN));
        } else {
            n = bN + (aN - bN) * f;
            e = bE + (aE - bE) * f;
            heading = Math.toDegrees(Math.atan2(aE - bE, aN - bN));
        }
        double driven = Math.floor(ms / 1000.0 / (2 * leg)) * 2 * lengthM + (back ? lengthM + s : s);
        return new double[]{n, e, heading, driven};
    }

    /** The ground's height under a place (over the lab's ground). */
    double groundAt(double north, double east) {
        return ground == null ? 0 : ground.heightAt(north, east);
    }

    /**
     * Whether a drone at (north, east, alt over the lab's ground) is in the vehicle: inside its box and a margin, and no
     * higher than a little over its roof - or as low as it can go (floorAlt: its SITL's flat ground, over the lab's
     * ground; NaN: none, its SITL ground is the lab's), so a drone whose simulated ground is above the real one still
     * reaches it.
     */
    public synchronized boolean touches(double north, double east, double alt, double floorAlt, long nowMs) {
        double[] q = pose(nowMs);
        if (q == null) return false;
        double h = Math.toRadians(q[2]);
        double dn = north - q[0], de = east - q[1];
        double x = dn * Math.cos(h) + de * Math.sin(h), y = -dn * Math.sin(h) + de * Math.cos(h);
        if (Math.abs(x) > size[0] / 2 + HIT_MARGIN_M || Math.abs(y) > size[1] / 2 + HIT_MARGIN_M) return false;
        double over = alt - groundAt(q[0], q[1]);
        return over <= size[2] + HIT_OVER_ROOF_M || !Double.isNaN(floorAlt) && alt <= floorAlt + FLOOR_MARGIN_M;
    }

    /** A drone flew into it: the first stops it there, the second sets it on fire. Returns the hits so far. */
    public synchronized int hit(long nowMs) {
        double[] q = pose(nowMs);
        if (q == null) return hits;
        hits++;
        stoppedAt = q;
        if (hits == 1) phase = LabBtrLink.Phase.STOPPED;
        else if (phase != LabBtrLink.Phase.BURNING) {
            phase = LabBtrLink.Phase.BURNING;
            burningSince = nowMs;
        }
        return hits;
    }

    // ------------------------------------------------------------------ the picture

    /**
     * Into a picture of the lab's ground already drawn (the depth buffer Raster3D's: 1 / distance): the vehicle on the
     * real ground under it, hidden behind what is nearer; burning, its flames and smoke.
     */
    void draw(BufferedImage img, float[] depth, Scene.View v, long nowMs) {
        double[] q;
        LabBtrLink.Phase ph;
        long fireFrom;
        synchronized (this) {
            q = pose(nowMs);
            ph = phase;
            fireFrom = burningSince;
        }
        if (q == null) return;
        double g = groundAt(q[0], q[1]);
        if (ground != null) g = drawnGround(g, ground.heightAt(v.north(), v.east()), Math.hypot(q[0] - v.north(), q[1] - v.east()));
        // the vehicle stands on flat ground at height zero in its own drawing: the camera put that much lower instead
        Scene.View shifted = new Scene.View(v.north(), v.east(), v.alt() - g, v.rollDeg(), v.pitchDeg(), v.headingDeg());
        Scene.Camera cam = new Scene.Camera(shifted, img.getWidth(), img.getHeight());
        boolean seen = visible(cam, depth, img.getWidth(), img.getHeight(), q[0], q[1], size[2] / 2);
        drawer.renderVehicleAt(img, shifted, q, depth, seen);
        if (ph == LabBtrLink.Phase.BURNING) fire(img, depth, cam, q, nowMs - fireFrom);
    }

    /** A point in front of what is drawn (the depth buffer), on the picture. */
    private static boolean visible(Scene.Camera cam, float[] depth, int w, int h, double n, double e, double u) {
        double[] k = cam.cam(n, e, u);
        if (k[2] < 0.5) return false;
        int x = (int) Math.round(cam.cx + cam.f * k[0] / k[2]), y = (int) Math.round(cam.cy + cam.f * k[1] / k[2]);
        if (x < 0 || y < 0 || x >= w || y >= h) return true; // off the picture: the vehicle's own clipping decides
        return depth == null || depth[y * w + x] <= 1 / k[2] * 1.03f;
    }

    /** Flames over the hull and smoke rising downwind, flickering with time. */
    private void fire(BufferedImage img, float[] depth, Scene.Camera cam, double[] q, long burningMs) {
        int w = img.getWidth(), h = img.getHeight();
        Graphics2D g = img.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            double t = burningMs / 1000.0, roof = size[2];
            // smoke first (behind the flames): puffs rising from the roof, growing, drifting with the wind, fading
            for (int i = 11; i >= 0; i--) {
                double age = ((t * 0.12 + i / 12.0) % 1.0); // 0 at the roof .. 1 high up, ~8 s each
                double up = roof + 1 + age * 34, drift = age * 14;
                double n = q[0] + drift * 0.6, e = q[1] + drift * 0.8 + Math.sin(t * 0.5 + i) * 0.6 * age * 4;
                double r = 1.2 + age * 7;
                int a = (int) Math.round(150 * (1 - age) * Math.min(1, t / 2));
                int grey = (int) (40 + 40 * age);
                blob(g, cam, depth, w, h, n, e, up, r, new Color(grey, grey, grey, Math.max(0, a)), new Color(grey, grey, grey, 0));
            }
            // flames: a few tongues on the hull, flickering
            for (int i = 0; i < 7; i++) {
                double flick = 0.6 + 0.4 * Math.abs(Math.sin(t * (7 + i) + i * 1.7));
                double along = (i - 3) * size[0] / 9, side = Math.sin(i * 2.3) * size[1] / 4;
                double hd = Math.toRadians(q[2]);
                double n = q[0] + along * Math.cos(hd) - side * Math.sin(hd), e = q[1] + along * Math.sin(hd) + side * Math.cos(hd);
                double up = roof * 0.8 + flick * 1.4;
                double r = (0.7 + 0.6 * flick) * (i % 2 == 0 ? 1.0 : 0.8);
                blob(g, cam, depth, w, h, n, e, up, r, new Color(255, 236, 140, 235), new Color(255, 90, 10, 0));
            }
        } finally {
            g.dispose();
        }
    }

    /** A soft round blob of radius r metres at a place, drawn where it isn't hidden (its centre against the depth). */
    private static void blob(Graphics2D g, Scene.Camera cam, float[] depth, int w, int h, double n, double e, double u, double r,
                             Color inner, Color outer) {
        double[] k = cam.cam(n, e, u);
        if (k[2] < 0.5) return;
        double sx = cam.cx + cam.f * k[0] / k[2], sy = cam.cy + cam.f * k[1] / k[2];
        double sr = Math.max(1.5, cam.f * r / k[2]);
        if (sx + sr < 0 || sy + sr < 0 || sx - sr > w || sy - sr > h) return;
        int x = (int) Math.round(sx), y = (int) Math.round(sy);
        if (depth != null && x >= 0 && y >= 0 && x < w && y < h && depth[y * w + x] > 1 / k[2] * 1.05f) return; // behind a hill
        g.setPaint(new RadialGradientPaint(new Point2D.Double(sx, sy), (float) sr, new float[]{0f, 1f}, new Color[]{inner, outer}));
        g.fill(new Ellipse2D.Double(sx - sr, sy - sr, 2 * sr, 2 * sr));
    }
}
