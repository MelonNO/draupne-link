package de.droiddrone.pc.rover.track;

import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.Locale;
import java.util.function.DoubleUnaryOperator;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 5 (T): the steering loop in a simulation with the real delays - a picture every 33 ms that reaches the loop 150 or
 * 300 ms after it was taken, with 0.1 deg of jitter in the box; the rates sent 20 a second (DriveInput's cap), 50 ms to
 * the Pi, the gimbal reaching a new rate in about 80 ms and turning 0.7 to 1.4 times as fast as the loop assumes - and a
 * target that stands off the centre, moves, goes to and fro, or that the rover turns away from. No oscillation, and the
 * target back near the centre in a stated time.
 */
class TrackSteerSimTest {
    static final double HFOV_1X = 61.5;
    static final double STEP = 0.001;

    /** The error (target bearing - gimbal, deg) every ms, and the most ROVER_AIM rates sent in any one second. */
    record Trace(double[] err, int mostSendsInASecond) {
        double at(double t) {
            return err[Math.min(err.length - 1, (int) Math.round(t / STEP))];
        }

        /** The largest |error| from t0 to t1. */
        double worst(double t0, double t1) {
            double w = 0;
            for (int i = (int) (t0 / STEP); i < Math.min(err.length, (int) (t1 / STEP)); i++) w = Math.max(w, Math.abs(err[i]));
            return w;
        }

        /** The largest error of the other sign than `sign` from t0 on (past the centre). */
        double past(double t0, double sign) {
            double w = 0;
            for (int i = (int) (t0 / STEP); i < err.length; i++) if (Math.signum(err[i]) == -sign) w = Math.max(w, Math.abs(err[i]));
            return w;
        }

        /** Times the error changes sign from t0 on, counting only swings of more than `hyst` deg each way. */
        int crossings(double t0, double hyst) {
            int n = 0;
            double sign = 0;
            for (int i = (int) (t0 / STEP); i < err.length; i++) {
                if (Math.abs(err[i]) < hyst) continue;
                double s = Math.signum(err[i]);
                if (sign != 0 && s != sign) n++;
                sign = s;
            }
            return n;
        }

        /** From when on (after t0) |error| stays within band to the end; -1 never. */
        double settled(double t0, double band) {
            double from = -1;
            for (int i = (int) (t0 / STEP); i < err.length; i++) {
                if (Math.abs(err[i]) <= band) {
                    if (from < 0) from = i * STEP;
                } else from = -1;
            }
            return from;
        }
    }

    /** `seconds` of tracking: target(t) is the target's bearing against the rover's nose, deg; the gimbal starts at 0. */
    static Trace run(double hfov, double pictureAgeS, double gimbalGain, DoubleUnaryOperator target, double seconds) {
        double vfov = Math.toDegrees(2 * Math.atan(Math.tan(Math.toRadians(hfov / 2)) * 9 / 16));
        TrackSteer steer = new TrackSteer();
        java.util.Random jitter = new java.util.Random(5);
        int n = (int) Math.round(seconds / STEP) + 1;
        double[] err = new double[n];
        double gimbal = 0, gimbalRate = 0;
        ArrayDeque<double[]> pictures = new ArrayDeque<>(); // {taken at, error seen}
        ArrayDeque<double[]> wire = new ArrayDeque<>(); // {reaches the Pi at, pct}
        ArrayDeque<Double> sends = new ArrayDeque<>();
        int most = 0;
        double nextPicture = 0, nextSend = 0;
        int heldPct = 0, piPct = 0;
        for (int k = 0; k < n; k++) {
            double t = k * STEP;
            double e = target.applyAsDouble(t) - gimbal;
            err[k] = e;
            if (t >= nextPicture - 1e-9) { // the camera takes a picture; the box jitters by about 0.1 deg
                pictures.add(new double[]{t, e + jitter.nextGaussian() * 0.1 * hfov / HFOV_1X});
                nextPicture += 1 / 30.0;
            }
            while (!pictures.isEmpty() && pictures.peek()[0] + pictureAgeS <= t + 1e-9) { // it reaches the tracker
                double[] p = pictures.poll();
                double ex = Math.tan(Math.toRadians(p[1])) / (2 * Math.tan(Math.toRadians(hfov / 2)));
                heldPct = steer.update(ex, 0, hfov, vfov, pictureAgeS, t)[0];
            }
            if (t >= nextSend - 1e-9) { // DriveInput: at most one ROVER_AIM per 50 ms
                wire.add(new double[]{t + 0.05, heldPct});
                sends.add(t);
                while (sends.peek() < t - 0.999) sends.poll(); // the sends within one second
                most = Math.max(most, sends.size());
                nextSend += 0.05;
            }
            while (!wire.isEmpty() && wire.peek()[0] <= t) piPct = (int) wire.poll()[1];
            double want = piPct / 100.0 * TrackSteer.FULL_RATE_DEG_S * gimbalGain;
            gimbalRate += (want - gimbalRate) * STEP / 0.08;
            gimbal += gimbalRate * STEP;
        }
        return new Trace(err, most);
    }

    private static String label(String what, double age, double gain) {
        return String.format(Locale.ROOT, "%s, %3.0f ms old, gimbal x%.1f", what, age * 1000, gain);
    }

    private static void say(String what, String figures) {
        System.out.printf(Locale.ROOT, "%-46s %s%n", what, figures);
    }

    private final java.util.List<String> failed = new java.util.ArrayList<>();

    private void check(boolean ok, String what) {
        if (!ok) failed.add(what);
    }

    @org.junit.jupiter.api.AfterEach
    void allChecked() {
        assertTrue(failed.isEmpty(), String.join(System.lineSeparator(), failed));
    }

    static final double[] AGES = {0.15, 0.30};
    static final double[] GAINS = {0.7, 1.0, 1.4};

    @Test
    void aTargetTenDegreesOffComesToTheCentreWithoutSwinging() {
        for (double age : AGES) {
            for (double gain : GAINS) {
                Trace tr = run(HFOV_1X, age, gain, t -> 10, 8);
                double past = tr.past(0, 1), settled = tr.settled(0, 1.5);
                say(label("10 deg off, 1x", age, gain), String.format(Locale.ROOT, "past the centre %.2f deg, crossings %d, within 1.5 deg from %.2f s",
                        past, tr.crossings(0, 0.3), settled));
                check(tr.crossings(0, 0.3) <= 1, "swings (" + label("", age, gain) + ")");
                check(past < 1.0, "goes past by " + past + " (" + label("", age, gain) + ")");
                check(settled >= 0 && settled < 3.0, "within 1.5 deg only from " + settled + " s" + " (" + label("", age, gain) + ")");
                check(tr.mostSendsInASecond() <= 20, "ROVER_AIM " + tr.mostSendsInASecond() + " a second" + " (" + label("", age, gain) + ")");
            }
        }
    }

    @Test
    void zoomedInTenTimesTheSameShareOfThePictureStaysCalm() {
        double hfov10 = Math.toDegrees(2 * Math.atan(Math.tan(Math.toRadians(HFOV_1X / 2)) / 10)); // 6.9 deg across
        for (double age : AGES) {
            for (double gain : GAINS) {
                Trace tr = run(hfov10, age, gain, t -> 2, 8); // 2 deg: 30 % of the picture off the centre
                double past = tr.past(0, 1), settled = tr.settled(0, 0.25);
                say(label("2 deg off, 10x", age, gain), String.format(Locale.ROOT, "past the centre %.2f deg, crossings %d, within 0.25 deg from %.2f s",
                        past, tr.crossings(0, 0.05), settled));
                check(tr.crossings(0, 0.05) <= 1, "swings (" + label("", age, gain) + ")");
                check(past < 0.4, "goes past by " + past + " (" + label("", age, gain) + ")");
                check(settled >= 0 && settled < 4, "within 0.25 deg only from " + settled + " s" + " (" + label("", age, gain) + ")");
            }
        }
    }

    @Test
    void aMovingTargetIsFollowedWithASmallError() {
        for (double age : AGES) {
            for (double gain : GAINS) {
                // a target crossing at 5 deg/s (a walker 30 m away), starting 3 deg off
                Trace tr = run(HFOV_1X, age, gain, t -> 3 + 5 * t, 10);
                double worst = tr.worst(3, 10);
                say(label("crossing at 5 deg/s, 1x", age, gain), String.format(Locale.ROOT, "largest %.2f deg, after 3 s at most %.2f deg",
                        tr.worst(0, 10), worst));
                check(worst < 1.5, "lags " + worst + " deg after 3 s" + " (" + label("", age, gain) + ")");
                // to and fro: +/- 15 deg, once in 12 s (up to 7.9 deg/s)
                Trace s = run(HFOV_1X, age, gain, t -> 15 * Math.sin(2 * Math.PI * t / 12), 24);
                double sw = s.worst(4, 24);
                say(label("to and fro +/-15 deg in 12 s, 1x", age, gain), String.format(Locale.ROOT, "after 4 s at most %.2f deg", sw));
                check(sw < 5, "lags " + sw + " deg" + " (" + label("", age, gain) + ")");
            }
        }
    }

    @Test
    void theRoverTurningAwayIsCaughtUpAndTheStopTakenCalmly() {
        for (double age : AGES) {
            for (double gain : GAINS) {
                // the rover turns right at 10 deg/s for 3 s, then drives straight: the target swings left against the nose
                Trace tr = run(HFOV_1X, age, gain, t -> -10 * Math.min(t, 3), 10);
                double during = tr.worst(0, 3), past = tr.past(3, -1), settled = tr.settled(3, 1.5);
                say(label("rover turns 10 deg/s for 3 s, 1x", age, gain), String.format(Locale.ROOT,
                        "largest while turning %.2f deg, past after the stop %.2f deg, within 1.5 deg from %.2f s", during, past, settled));
                check(during < 0.15 * HFOV_1X, "the target went " + during + " deg off" + " (" + label("", age, gain) + ")");
                check(past < 7, "swings past by " + past + " deg after the stop" + " (" + label("", age, gain) + ")");
                check(tr.crossings(3, 0.3) <= 1, "swings after the stop" + " (" + label("", age, gain) + ")");
                check(settled >= 0 && settled < 6.5, "within 1.5 deg only from " + settled + " s" + " (" + label("", age, gain) + ")");
            }
        }
    }
}
