package de.droiddrone.pc.rover.track;

import boofcv.alg.tracker.circulant.CirculantTracker;
import boofcv.factory.interpolate.FactoryInterpolation;
import boofcv.struct.border.BorderType;
import boofcv.struct.image.GrayF64;
import boofcv.struct.image.GrayU8;
import georegression.struct.shapes.RectangleLength2D_F32;

/**
 * Round 5 (T): one target followed from picture to picture - BoofCV's circulant tracker (Henriques et al. 2012,
 * "Exploiting the circulant structure of tracking-by-detection with kernels": the tracker KCF grew from) with MOSSE's
 * failure check (Bolme et al. 2010): the correlation peak's height over its surroundings, the PSR. A clear peak: the box
 * moves there and the model learns the picture; a weak one: it moves, nothing is learnt; none (under {@link #LOST_PSR}):
 * the box stays where the target was last seen and nothing is learnt - a passing occluder would otherwise become the
 * target - and two such pictures running are LOST: every new picture is searched at that place until the peak is clear
 * again. Why this tracker and these numbers: docs/rover/TRACKING.md. Not thread-safe: the tracking thread only.
 */
final class CirculantTarget {
    /**
     * BoofCV's defaults (ConfigCirculantTracker), its search window too: padding 1 = twice the box across. A wider one
     * (padding 2) took in so much of a gravel track's pattern round a cart that the box slid off the cart with the
     * ground as the camera turned to follow it (TrackOnVirtualRoverTest, docs/rover/TRACKING.md).
     */
    static final double OUTPUT_SIGMA = 1.0 / 16, SIGMA = 0.2, LAMBDA = 0.01, LEARN_RATE = 0.075, PADDING = 1.0;
    /** The model's size, pixels a side (BoofCV's default). */
    static final int WORK = 64;
    /** The PSR at or above which the peak is clear (the model learns, a lost target is found again). */
    static final double CLEAR_PSR = 7;
    /** Under this the peak is no peak: the box holds; two pictures running and the target is lost. */
    static final double LOST_PSR = 5;
    /** Pictures in a row without a peak before LOST. */
    static final int LOST_AFTER = 2;
    /** The smallest box, pixels a side. */
    static final int MIN_SIDE = 12;

    /** Where the target is in the picture just looked at, pixels; found: a peak (clear or weak) this time. */
    record Step(boolean found, boolean lost, double cx, double cy, double side, double psr) {}

    private final Tracker tracker = new Tracker();

    /**
     * BoofCV's tracker with its learning taken out of the search: its performTracking learns every picture (whenever the
     * learning rate is not 0), a covered target's cover too. Here the search only finds the peak; the model learns
     * (performLearning, BoofCV's own) only after the PSR says the peak is clear.
     */
    static final class Tracker extends CirculantTracker<GrayU8> {
        Tracker() {
            super(OUTPUT_SIGMA, SIGMA, LAMBDA, LEARN_RATE, PADDING, WORK, 255, FactoryInterpolation.bilinearPixelS(GrayU8.class, BorderType.EXTENDED));
        }

        @Override
        public void performTracking(GrayU8 image) {
            updateTrackLocation(image); // the search alone (BoofCV's own step); no learning here
        }
    }
    private GrayU8 image;
    /** The box where the target was last clearly seen: centre and side, pixels. */
    private double goodX, goodY, goodSide;
    private int noPeakRun;
    private boolean lost, locked;

    /** Starts on whatever is in this box now (centre, side in pixels; held inside the picture). */
    void lock(GreyPicture p, double cx, double cy, double side) {
        load(p);
        double s = Math.max(MIN_SIDE, Math.min(side, Math.min(p.width(), p.height()) - 2));
        goodSide = s;
        goodX = clamp(cx, s / 2, p.width() - s / 2);
        goodY = clamp(cy, s / 2, p.height() - s / 2);
        int si = (int) Math.round(s);
        tracker.initialize(image, (int) Math.round(goodX - si / 2.0), (int) Math.round(goodY - si / 2.0), si, si);
        noPeakRun = 0;
        lost = false;
        locked = true;
    }

    boolean locked() {
        return locked;
    }

    /** The next picture: where the target is now, or that it is (still) lost. */
    Step step(GreyPicture p) {
        if (!locked) throw new IllegalStateException("not locked");
        if (image == null || image.width != p.width() || image.height != p.height()) {
            // another stream size (the weak link's small stream, a restart): the same view, the box scaled with it
            double kx = p.width() / (double) image.width, ky = p.height() / (double) image.height;
            boolean wasLost = lost;
            lock(p, goodX * kx, goodY * ky, goodSide * Math.min(kx, ky));
            lost = wasLost;
            return new Step(!lost, lost, goodX, goodY, goodSide, CLEAR_PSR);
        }
        load(p);
        tracker.performTracking(image);
        double psr = psr(tracker.getResponse());
        RectangleLength2D_F32 r = tracker.getTargetLocation();
        double cx = r.x0 + r.width / 2.0, cy = r.y0 + r.height / 2.0;
        if (psr >= CLEAR_PSR || (!lost && psr >= LOST_PSR)) {
            noPeakRun = 0;
            lost = false;
            goodX = cx;
            goodY = cy;
            if (psr >= CLEAR_PSR) tracker.performLearning(image);
            return new Step(true, false, cx, cy, goodSide, psr);
        }
        // no peak (or a weak one while lost): the box goes back to where the target was last seen, nothing learnt
        place(goodX, goodY, goodSide);
        if (++noPeakRun >= LOST_AFTER) lost = true;
        return new Step(false, lost, goodX, goodY, goodSide, psr);
    }

    /**
     * The zoom changed by this factor (new / old): what was at distance d from the picture's centre is now at k * d, and
     * k times as big. The model is kept (it is drawn to its own size from whatever box it is given).
     */
    void zoomed(double k, int width, int height) {
        if (!locked || !(k > 0) || Math.abs(k - 1) < 1e-3 || image == null) return;
        double pcx = image.width / 2.0, pcy = image.height / 2.0;
        double s = Math.max(MIN_SIDE, Math.min(goodSide * k, Math.min(image.width, image.height) - 2));
        goodSide = s;
        goodX = clamp(pcx + (goodX - pcx) * k, s / 2, image.width - s / 2);
        goodY = clamp(pcy + (goodY - pcy) * k, s / 2, image.height - s / 2);
        place(goodX, goodY, goodSide);
    }

    private void place(double cx, double cy, double side) {
        int si = (int) Math.round(side);
        tracker.setTrackLocation((int) Math.round(cx - si / 2.0), (int) Math.round(cy - si / 2.0), si, si);
    }

    private void load(GreyPicture p) {
        if (image == null || image.width != p.width() || image.height != p.height()) image = new GrayU8(p.width(), p.height());
        System.arraycopy(p.grey(), 0, image.data, 0, p.width() * p.height());
    }

    private static double clamp(double v, double lo, double hi) {
        return hi < lo ? (lo + hi) / 2 : Math.max(lo, Math.min(hi, v));
    }

    /** MOSSE's peak-to-sidelobe ratio: (peak - mean) / deviation of the response outside an 11 x 11 window round the peak. */
    static double psr(GrayF64 r) {
        int px = 0, py = 0;
        double peak = Double.NEGATIVE_INFINITY;
        for (int y = 0; y < r.height; y++) {
            for (int x = 0; x < r.width; x++) {
                double v = r.unsafe_get(x, y);
                if (v > peak) {
                    peak = v;
                    px = x;
                    py = y;
                }
            }
        }
        double sum = 0, sq = 0;
        int n = 0;
        for (int y = 0; y < r.height; y++) {
            for (int x = 0; x < r.width; x++) {
                if (Math.abs(x - px) <= 5 && Math.abs(y - py) <= 5) continue;
                double v = r.unsafe_get(x, y);
                sum += v;
                sq += v * v;
                n++;
            }
        }
        if (n == 0) return 0;
        double mean = sum / n, sd = Math.sqrt(Math.max(1e-12, sq / n - mean * mean));
        return (peak - mean) / sd;
    }
}
