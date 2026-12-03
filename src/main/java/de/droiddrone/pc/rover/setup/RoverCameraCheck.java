package de.droiddrone.pc.rover.setup;

import de.droiddrone.pc.rover.PadState;
import de.droiddrone.rover.RoverWire;

import java.util.Locale;
import java.util.function.Consumer;

/**
 * Round 8: the setup's camera checks (step 9) over the setup's link to the rover ({@link RoverBench}): PICTURE (the
 * rover's video arrives here: frames counted, the size and the rate said), AIM (a small move and back, read from the
 * rover's state), ZOOM (in and back) - the camera stick and LB / RB as the pad does it. Nothing needs the rover armed;
 * the sticks stay at rest (centred, triggers out) the whole time.
 */
public final class RoverCameraCheck implements RoverSetupSteps.Camera {
    /** The picture counted this long (twice at most: the stream may still be starting). */
    static final long PICTURE_MS = 3000;
    /** At least this many frames a second is a picture. */
    static final int MIN_FPS = 5;
    /** AIM: the camera stick's deflection (slow), the move wanted, back within (hundredths of a degree), the time for each. */
    static final float AIM_STICK = 0.35f;
    static final int AIM_MOVE_CD = 500, AIM_BACK_CD = 300;
    static final long AIM_MS = 4000;
    /** ZOOM: in by this much (tenths of times), back within this, the time for each. */
    static final int ZOOM_IN_X10 = 2, ZOOM_BACK_X10 = 1;
    static final long ZOOM_MS = 6000;

    private final RoverBench bench;

    public RoverCameraCheck(RoverBench bench) {
        this.bench = bench;
    }

    @Override
    public RoverSetupSteps.Outcome check(RoverSetupSteps.CameraCheck what, Consumer<String> log) {
        Consumer<String> say = log == null ? l -> { } : log;
        try {
            if (!bench.connected()) {
                String why = bench.connect(RoverBenchCheck.CONNECT_MS);
                if (why != null) return RoverSetupSteps.Outcome.no(why);
            }
            return switch (what) {
                case PICTURE -> picture();
                case AIM -> aim(say);
                case ZOOM -> zoom(say);
            };
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return RoverSetupSteps.Outcome.no("Stopped.");
        } finally {
            bench.pad(PadState.rest());
        }
    }

    private RoverSetupSteps.Outcome picture() throws InterruptedException {
        RoverBench.Picture p = bench.picture(PICTURE_MS);
        if (p != null && p.frames() < MIN_FPS * PICTURE_MS / 1000) p = bench.picture(PICTURE_MS); // the stream starting
        if (p == null || p.frames() < MIN_FPS * PICTURE_MS / 1000) {
            return RoverSetupSteps.Outcome.no("No picture" + (p == null ? "" : " (" + p.frames() + " frames in " + p.ms() / 1000 + " s)")
                    + ": is the camera at " + PiCard.CAMERA + " and its address in the Pi's CAMERA_URL? (ROUTER, CHECK shows whether it answers.)");
        }
        double fps = p.frames() * 1000.0 / p.ms();
        String size = p.width() > 0 ? p.width() + "x" + p.height() : "size not said";
        return RoverSetupSteps.Outcome.ok(String.format(Locale.ROOT, "Picture: %s, %.0f frames a second.", size, fps));
    }

    private RoverSetupSteps.Outcome aim(Consumer<String> say) throws InterruptedException {
        RoverWire.State s = bench.state();
        if (s == null || !s.has(RoverWire.FLAG_GIMBAL)) {
            return RoverSetupSteps.Outcome.no("The rover reports no gimbal: the camera's cable to the Pixhawk, and MNT1_TYPE (SETTINGS).");
        }
        int y0 = s.gimbalYawCd;
        say.accept("Camera right a little, then back ...");
        bench.pad(PadState.rest().with(PadState.RIGHT_X, AIM_STICK));
        boolean moved = RoverBenchCheck.until(() -> Math.abs(yaw(y0) - y0) > AIM_MOVE_CD, AIM_MS);
        bench.pad(PadState.rest());
        if (!moved) return RoverSetupSteps.Outcome.no("The gimbal did not move (" + deg(yaw(y0)) + "): its cable and its power.");
        int out = yaw(y0);
        int sign = out > y0 ? 1 : -1;
        bench.pad(PadState.rest().with(PadState.RIGHT_X, -AIM_STICK));
        boolean back = RoverBenchCheck.until(() -> (yaw(y0) - y0) * sign <= AIM_BACK_CD, AIM_MS);
        bench.pad(PadState.rest());
        Thread.sleep(400); // the last rate's stop
        int end = yaw(y0);
        if (!back || Math.abs(end - y0) > AIM_BACK_CD * 2) {
            return RoverSetupSteps.Outcome.no("The gimbal moved to " + deg(out) + " but did not come back (" + deg(end) + ").");
        }
        return RoverSetupSteps.Outcome.ok("The gimbal moved " + deg(out - y0) + " and came back (" + deg(end) + ").");
    }

    /** The gimbal's yaw as the rover reports it (centi-degrees); otherwise as it was. */
    private int yaw(int otherwise) {
        RoverWire.State s = bench.state();
        return s == null || !s.has(RoverWire.FLAG_GIMBAL) ? otherwise : s.gimbalYawCd;
    }

    private static String deg(int cd) {
        return Math.round(cd / 100.0) + " deg";
    }

    private RoverSetupSteps.Outcome zoom(Consumer<String> say) throws InterruptedException {
        RoverWire.State s = bench.state();
        int z0 = s == null ? 0 : s.zoomX10;
        if (z0 <= 0) return RoverSetupSteps.Outcome.no("The camera reports no zoom: its cable to the Pixhawk, and CAM1_TYPE (SETTINGS).");
        say.accept("Zoom in a little (RB), then back (LB) ...");
        bench.pad(PadState.rest().press(PadState.RB, true));
        boolean in = RoverBenchCheck.until(() -> zoom() >= z0 + ZOOM_IN_X10, ZOOM_MS);
        bench.pad(PadState.rest());
        int at = zoom();
        if (!in) return RoverSetupSteps.Outcome.no("The zoom did not change (" + x(at) + ").");
        bench.pad(PadState.rest().press(PadState.LB, true));
        boolean back = RoverBenchCheck.until(() -> zoom() <= z0 + ZOOM_BACK_X10, ZOOM_MS);
        bench.pad(PadState.rest());
        if (!back) return RoverSetupSteps.Outcome.no("Zoomed in to " + x(at) + " but not back (" + x(zoom()) + ").");
        return RoverSetupSteps.Outcome.ok("Zoomed in to " + x(at) + " and back to " + x(zoom()) + ".");
    }

    private int zoom() {
        RoverWire.State s = bench.state();
        return s == null ? 0 : s.zoomX10;
    }

    private static String x(int x10) {
        return x10 / 10 + "." + x10 % 10 + "x";
    }
}
