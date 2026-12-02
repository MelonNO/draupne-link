package de.droiddrone.pc.rover.track;

import de.droiddrone.rover.pi.cam.GimbalControl;

/**
 * Round 5 (T): the loop from where the target is in the picture to the camera's yaw and pitch rates (ROVER_AIM's
 * -100..100, as the stick gives). The picture is 150 - 300 ms old when it gets here, so the loop does not steer on the
 * picture's error as it is, which would make it swing; it uses the delay it knows (a Smith predictor with an alpha-beta
 * filter, both textbook):
 * <ul>
 *   <li>it keeps a model of where its own rates have turned the gimbal ({@link Axis#model}: the rates it gave, added up);</li>
 *   <li>a picture says where the target was when it was taken: the model's angle then (the rates had reached the gimbal
 *       {@link #COMMAND_DELAY_S} after they went) plus the picture's error - the target's bearing in the model's terms;</li>
 *   <li>an alpha-beta filter makes from those bearings the target's bearing and how fast it moves (a walker, a car, or
 *       the rover turning under it);</li>
 *   <li>the rate given is that speed (the target is followed without an error to drive it) plus {@link #KP} times the
 *       error foreseen for when this rate reaches the gimbal: the filter's bearing then, less the model's angle now.</li>
 * </ul>
 * The error is in degrees through the picture's field of view at the zoom (a pixel is fewer degrees zoomed in), so the
 * loop is the same at every zoom; a dead band of {@link #DEAD_BAND_SHARE} of the picture leaves a target near the centre
 * alone; the rate is limited (the full stick, and zoomed in {@link #MAX_FOV_PER_S} picture widths a second) and changes
 * by at most {@link #MAX_ACCEL_DEG_S2}. A gimbal that turns faster or slower than the model thinks leaves an error of
 * (1 - its factor) times the turn made during the delay, which the next pictures take out. Pure: no clock of its own, no
 * thread; one caller (the tracking thread).
 */
final class TrackSteer {
    /** The rate a full stick asks of the gimbal (the Pi's GimbalControl default, the rover's), deg/s. */
    static final double FULL_RATE_DEG_S = new GimbalControl.Options().yawFullRateDegS;
    /** From a rate leaving this PC to the gimbal turning at it: the PC's send gap (up to 50 ms), the link, the Pi, the gimbal. */
    static final double COMMAND_DELAY_S = 0.10;
    /** The picture's age when not measured, s. */
    static final double DEFAULT_PICTURE_AGE_S = 0.25;
    /** The pull towards the centre on the foreseen error, 1/s (its own time constant 0.67 s). */
    static final double KP = 1.5;
    /**
     * The alpha-beta filter on the target's bearing (a picture every 33 ms). Chosen in the simulation (TrackSteerSimTest)
     * from KP 1.5 - 2.5, BETA 0.02 - 0.08, ALPHA 0.3 - 0.5: the least lag behind a target going to and fro without a
     * second swing after a stop.
     */
    static final double ALPHA = 0.5, BETA = 0.08;
    /** Within this share of the picture's width (height) from the centre nothing is corrected (0.6 deg at 1x). */
    static final double DEAD_BAND_SHARE = 0.01;
    /** A target speed under this, deg/s, counts as standing (the box's jitter makes no creep). */
    static final double STILL_DEG_S = 0.4;
    /** Zoomed in, never faster than this many picture widths a second (and never under 4 deg/s). */
    static final double MAX_FOV_PER_S = 1.5, MIN_MAX_RATE_DEG_S = 4;
    /** The rate changes by at most this, deg/s per second. */
    static final double MAX_ACCEL_DEG_S2 = 90;

    private final Axis yaw = new Axis(), pitch = new Axis();

    /** A new lock: nothing known, the model starts at 0. */
    void reset() {
        yaw.reset();
        pitch.reset();
    }

    /** Lost: the rates go to zero at once (the gimbal stops where it is); the filter starts afresh at the next find. */
    void hold(double nowS) {
        yaw.hold(nowS);
        pitch.hold(nowS);
    }

    /**
     * One picture's correction.
     * @param ex          the target's centre right of the picture's centre, a share of the width (-0.5 .. 0.5)
     * @param ey          below the centre, a share of the height
     * @param hfovDeg     the picture's angle across at the zoom now; vfovDeg up and down
     * @param pictureAgeS how old the picture is, s (<= 0: not known)
     * @param nowS        now, s (any steady clock)
     * @return {yaw, pitch} in ROVER_AIM's -100..100 (+ right, up)
     */
    int[] update(double ex, double ey, double hfovDeg, double vfovDeg, double pictureAgeS, double nowS) {
        double age = pictureAgeS > 0 ? Math.min(1.0, pictureAgeS) : DEFAULT_PICTURE_AGE_S;
        double maxRate = Math.min(FULL_RATE_DEG_S, Math.max(MIN_MAX_RATE_DEG_S, MAX_FOV_PER_S * hfovDeg));
        int y = yaw.step(angle(ex, hfovDeg), DEAD_BAND_SHARE * hfovDeg, nowS - age, nowS, maxRate);
        int p = pitch.step(-angle(ey, vfovDeg), DEAD_BAND_SHARE * vfovDeg, nowS - age, nowS, maxRate);
        return new int[]{y, p};
    }

    /** A share of the picture from its centre as degrees, through the lens's angle (not linear at the edges). */
    static double angle(double share, double fovDeg) {
        return Math.toDegrees(Math.atan(2 * share * Math.tan(Math.toRadians(fovDeg) / 2)));
    }

    static int percent(double degS) {
        return (int) Math.max(-100, Math.min(100, Math.round(degS / FULL_RATE_DEG_S * 100)));
    }

    /** The rates given last, deg/s: {yaw, pitch}. */
    double[] rates() {
        return new double[]{yaw.u, pitch.u};
    }

    /** The target's speed as the filter has it, deg/s: {yaw, pitch}. */
    double[] targetSpeed() {
        return new double[]{yaw.v, pitch.v};
    }

    /** One axis: the model of the gimbal, the filter on the target, the rate. */
    static final class Axis {
        private static final int HISTORY = 128;
        private final double[] histT = new double[HISTORY], histA = new double[HISTORY];
        private int count, head;
        /** The model's angle now (the rates given, added up), deg; when it was last moved on, s (NaN: never). */
        double model;
        private double modelT = Double.NaN;
        /** The rate given now, deg/s (as sent: whole percents). */
        double u;
        /** The filter: the target's bearing in the model's terms (deg) at {@link #seenT}, and its speed (deg/s). */
        double bearing, v;
        private double seenT;
        private boolean started;

        void reset() {
            count = head = 0;
            model = 0;
            modelT = Double.NaN;
            u = 0;
            started = false;
            v = 0;
        }

        void hold(double nowS) {
            advance(nowS);
            u = 0;
            started = false;
            v = 0;
        }

        private void advance(double nowS) {
            if (!Double.isNaN(modelT) && nowS > modelT) model += u * (nowS - modelT);
            modelT = nowS;
            histT[head] = nowS;
            histA[head] = model;
            head = (head + 1) % HISTORY;
            count = Math.min(HISTORY, count + 1);
        }

        /** The model's angle at time t: between two entries the rate was steady, so a straight line; the oldest before them. */
        double modelAt(double t) {
            if (count == 0) return model;
            int oldest = (head - count + HISTORY) % HISTORY;
            if (t <= histT[oldest]) return histA[oldest];
            for (int k = 1; k < count; k++) {
                int i = (oldest + k - 1) % HISTORY, j = (oldest + k) % HISTORY;
                if (t <= histT[j]) {
                    double span = histT[j] - histT[i];
                    return span <= 0 ? histA[j] : histA[i] + (histA[j] - histA[i]) * (t - histT[i]) / span;
                }
            }
            return model;
        }

        int step(double eDeg, double band, double takenS, double nowS, double maxRate) {
            double since = Double.isNaN(modelT) ? 0.033 : Math.max(0.02, Math.min(0.1, nowS - modelT));
            advance(nowS);
            double seen = modelAt(takenS - COMMAND_DELAY_S) + eDeg; // where the target was, in the model's terms
            if (!started) {
                bearing = seen;
                v = 0;
                seenT = takenS;
                started = true;
            } else {
                double dt = Math.max(1e-3, takenS - seenT);
                double predicted = bearing + v * dt;
                double r = seen - predicted;
                bearing = predicted + ALPHA * r;
                v = Math.max(-2 * maxRate, Math.min(2 * maxRate, v + BETA * r / dt));
                seenT = takenS;
            }
            double ahead = bearing + v * (nowS + COMMAND_DELAY_S - seenT); // where it will be when this rate acts
            double e = ahead - model;
            double eb = Math.abs(e) <= band ? 0 : e - Math.signum(e) * band;
            double follow = Math.abs(v) < STILL_DEG_S ? 0 : v;
            double want = Math.max(-maxRate, Math.min(maxRate, follow + KP * eb));
            double step = MAX_ACCEL_DEG_S2 * since;
            want = Math.max(u - step, Math.min(u + step, want));
            int pct = percent(want);
            u = pct * FULL_RATE_DEG_S / 100.0;
            return pct;
        }
    }
}
