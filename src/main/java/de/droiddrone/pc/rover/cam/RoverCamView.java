package de.droiddrone.pc.rover.cam;

import de.droiddrone.pc.map.CameraFootprint;
import de.droiddrone.rover.RoverWire;

import java.util.function.Function;

/**
 * Where a rover's camera looks, for the map's view, the pins on the video and the STANAG frame: the gimbal's yaw against
 * the nose, its pitch and zoom as ROVER_STATE says them, the rover's heading, and the camera's height over the ground
 * (the mast, a setting of this PC). Never from what the pilot asked: only what the rover reads back.
 * <p>
 * The SIYI ZR10 holds roll and pitch against the horizon (GIMBAL_DEVICE_ATTITUDE_STATUS flags: roll lock + pitch lock,
 * yaw in the vehicle's frame - measured on the rover), so the rover's own pitch and roll are left out: the camera's
 * pitch is against the horizon, its yaw against the nose. No FLAG_GIMBAL (no mount, or the gimbal went quiet or dead):
 * no view at all - better nothing on the map than a cone from old angles.
 * <p>
 * Pure, no AWT, any thread.
 */
public final class RoverCamView {
    private RoverCamView() {}

    /** The settings' keys: the camera's height over the ground (m) and its angle across the picture at 1x (deg). */
    public static final String MAST_KEY = "rover.cam.mastM", HFOV_KEY = "rover.cam.hfovDeg";
    public static final double DEFAULT_MAST_M = 1.0, MIN_MAST_M = 0.1, MAX_MAST_M = 10;
    /**
     * The ZR10 at 1x (wide end, 5.15 mm - its own CAMERA_INFORMATION on the rover), degrees across the picture. Where the
     * figure is from: docs/rover/CAMERA.md. A setting ({@link #HFOV_KEY}) when a rover's camera differs.
     */
    public static final double DEFAULT_HFOV = 61.5; // SIYI's ZR10 spec: 61.5 across at 1x, 7 at 10x
    /** The view is drawn this far at 1x; zoomed, as far times the zoom, never past CameraFootprint.MAX_RANGE_M. */
    public static final double RANGE_1X_M = 300;
    /** A ROVER_STATE older than this: no view (the rover went quiet). */
    public static final long STALE_MS = 2000;

    /** The camera's aim as the rover reads it: yaw against the nose (+ right), pitch (+ up), zoom (1 = wide). */
    public record Aim(double yawDeg, double pitchDeg, double zoomX) {}

    /** The settings of this PC for rover cameras. */
    public record Settings(double mastM, double hfov1xDeg) {
        public static final Settings DEFAULT = new Settings(DEFAULT_MAST_M, DEFAULT_HFOV);

        /** From the settings file (getString: the value or "" when missing); a value out of range is the default. */
        public static Settings of(Function<String, String> getString) {
            if (getString == null) return DEFAULT;
            return new Settings(number(getString.apply(MAST_KEY), DEFAULT_MAST_M, MIN_MAST_M, MAX_MAST_M),
                    number(getString.apply(HFOV_KEY), DEFAULT_HFOV, 5, 170));
        }
    }

    /** The settings in use on this PC: set from the settings file (CameraView.configure) and the camera row's MAST; the map's view reads them. */
    private static volatile Settings current = Settings.DEFAULT;

    public static Settings settings() {
        return current;
    }

    public static void settings(Settings s) {
        current = s == null ? Settings.DEFAULT : s;
    }

    /**
     * The tilt instruments' colours on the rover's OSD (round 3, the pilot's placeholders): pitch green below 25 degrees,
     * amber from 25 to 30, red above 30; roll 10 less (15 / 20). Settings: {@link #PITCH_AMBER_KEY} and the others.
     */
    public record Tilt(double pitchAmberDeg, double pitchRedDeg, double rollAmberDeg, double rollRedDeg) {
        public static final Tilt DEFAULT = new Tilt(25, 30, 15, 20);

        /** From the settings file; a value out of 1..89, or a red below its amber, falls back to the default pair. */
        public static Tilt of(Function<String, String> getString) {
            if (getString == null) return DEFAULT;
            double pa = number(getString.apply(PITCH_AMBER_KEY), DEFAULT.pitchAmberDeg, 1, 89);
            double pr = number(getString.apply(PITCH_RED_KEY), DEFAULT.pitchRedDeg, 1, 89);
            double ra = number(getString.apply(ROLL_AMBER_KEY), DEFAULT.rollAmberDeg, 1, 89);
            double rr = number(getString.apply(ROLL_RED_KEY), DEFAULT.rollRedDeg, 1, 89);
            if (pr < pa) {
                pa = DEFAULT.pitchAmberDeg;
                pr = DEFAULT.pitchRedDeg;
            }
            if (rr < ra) {
                ra = DEFAULT.rollAmberDeg;
                rr = DEFAULT.rollRedDeg;
            }
            return new Tilt(pa, pr, ra, rr);
        }
    }

    /**
     * The yaw dial's red zone (round 4, the pilot: "the red zone on the yaw starts on +162 and -159"): from rightDeg
     * clockwise round the back to -leftDeg. Settings {@link #YAW_RED_RIGHT_KEY}, {@link #YAW_RED_LEFT_KEY}.
     */
    public record YawZone(double rightDeg, double leftDeg) {
        public static final YawZone DEFAULT = new YawZone(162, 159);

        /** From the settings file; each 90..180, else its default. */
        public static YawZone of(Function<String, String> getString) {
            if (getString == null) return DEFAULT;
            return new YawZone(number(getString.apply(YAW_RED_RIGHT_KEY), DEFAULT.rightDeg, 90, 180),
                    number(getString.apply(YAW_RED_LEFT_KEY), DEFAULT.leftDeg, 90, 180));
        }
    }

    public static final String YAW_RED_RIGHT_KEY = "rover.osd.yawRedFromRightDeg", YAW_RED_LEFT_KEY = "rover.osd.yawRedFromLeftDeg";

    private static volatile YawZone yawZone = YawZone.DEFAULT;

    public static YawZone yawZone() {
        return yawZone;
    }

    public static void yawZone(YawZone z) {
        yawZone = z == null ? YawZone.DEFAULT : z;
    }

    public static final String PITCH_AMBER_KEY = "rover.osd.pitchAmberDeg", PITCH_RED_KEY = "rover.osd.pitchRedDeg",
            ROLL_AMBER_KEY = "rover.osd.rollAmberDeg", ROLL_RED_KEY = "rover.osd.rollRedDeg";

    private static volatile Tilt tilt = Tilt.DEFAULT;

    public static Tilt tilt() {
        return tilt;
    }

    public static void tilt(Tilt t) {
        tilt = t == null ? Tilt.DEFAULT : t;
    }

    static double number(String s, double fallback, double min, double max) {
        try {
            double v = Double.parseDouble(s.trim().replace(',', '.'));
            return v >= min && v <= max ? v : fallback;
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    /** The aim in a ROVER_STATE; null without one (no state, or no FLAG_GIMBAL). Zoom unknown (0) is taken as 1x. */
    public static Aim aim(RoverWire.State s) {
        if (s == null || !s.has(RoverWire.FLAG_GIMBAL)) return null;
        double zoom = s.zoomX10 >= 10 ? s.zoomX10 / 10.0 : 1;
        return new Aim(s.gimbalYawCd / 100.0, s.gimbalPitchCd / 100.0, zoom);
    }

    /** The angle across the picture at this zoom: the 1x angle's tangent divided by the zoom. */
    public static double hfovAt(double hfov1xDeg, double zoomX) {
        double z = zoomX >= 1 ? zoomX : 1;
        return Math.toDegrees(2 * Math.atan(Math.tan(Math.toRadians(hfov1xDeg / 2)) / z));
    }

    /** The angle up and down from the angle across and the picture's shape (width / height). */
    public static double vfov(double hfovDeg, double aspect) {
        double a = aspect > 0 ? aspect : 16.0 / 9;
        return Math.toDegrees(2 * Math.atan(Math.tan(Math.toRadians(hfovDeg / 2)) / a));
    }

    /** How far the view is drawn at this zoom. */
    public static double rangeM(double zoomX) {
        return Math.min(CameraFootprint.MAX_RANGE_M, RANGE_1X_M * Math.max(1, zoomX));
    }

    /** The zoom a picture this wide is at, from the 1x angle (hfovAt turned back); 1 at most as wide. */
    public static double zoomOf(double hfovDeg, double hfov1xDeg) {
        double t = Math.tan(Math.toRadians(hfovDeg / 2));
        return t > 0 ? Math.max(1, Math.tan(Math.toRadians(hfov1xDeg / 2)) / t) : 1;
    }

    /**
     * The view's four corners for STANAG, upper left, upper right, lower right, lower left ({lat, lon}): where the
     * picture's corner ray meets the ground, or where the outline ends it (sky, or ground past the view's range - a
     * level camera's upper corners). Null when the view has no full outline.
     */
    public static double[][] corners(CameraFootprint.View v) {
        if (v == null || v.outline() == null || v.outline().size() < 4 || v.outline().size() % 4 != 0) return null;
        int per = v.outline().size() / 4;
        double[][] out = new double[4][];
        for (int i = 0; i < 4; i++) {
            double[] hit = v.corners() == null ? null : v.corners()[i];
            double[] at = hit != null ? hit : v.outline().get(i * per);
            if (at == null || Double.isNaN(at[0]) || Double.isNaN(at[1])) return null;
            out[i] = new double[]{at[0], at[1]};
        }
        return out;
    }

    /** The view's centre: where the middle ray meets the ground ({lat, lon, height}), else the corners' middle ({lat, lon, NaN}); null without. */
    public static double[] centre(CameraFootprint.View v, double[][] corners) {
        if (v != null && v.centre() != null) return v.centre();
        if (corners == null) return null;
        double lat = 0, lon = 0;
        for (double[] k : corners) {
            lat += k[0] / 4;
            lon += k[1] / 4;
        }
        return new double[]{lat, lon, Double.NaN};
    }

    /** Degrees into 0..360. */
    public static double wrap360(double deg) {
        double d = deg % 360;
        return d < 0 ? d + 360 : d;
    }

    /**
     * The camera's pose: at (lat, lon), mastM over the ground at groundM (m above the sea), looking along the rover's
     * heading turned by the gimbal's yaw, tilted by its pitch; pitch and roll of the frame 0 (the gimbal holds them).
     * Null without a heading or an aim.
     */
    public static CameraFootprint.Pose pose(double lat, double lon, double groundM, double roverHeadingDeg, Aim aim,
                                            Settings s, double aspect) {
        if (aim == null || Double.isNaN(roverHeadingDeg) || Double.isNaN(lat) || Double.isNaN(lon)) return null;
        Settings set = s == null ? Settings.DEFAULT : s;
        double hfov = hfovAt(set.hfov1xDeg(), aim.zoomX());
        double ground = Double.isNaN(groundM) ? 0 : groundM;
        return new CameraFootprint.Pose(lat, lon, ground + set.mastM(), wrap360(roverHeadingDeg + aim.yawDeg()), 0, 0,
                aim.pitchDeg(), hfov, vfov(hfov, aspect));
    }

    /**
     * When the rover's state last came: the link makes a new State for each ROVER_STATE, so a new object is a new
     * report. Thread-safe.
     */
    public static final class Fresh {
        private RoverWire.State seen;
        private long seenAt;

        /** The state if it came within {@link #STALE_MS} of now (ms, any monotonic clock), else null. */
        public synchronized RoverWire.State fresh(RoverWire.State s, long now) {
            if (s == null) {
                seen = null;
                return null;
            }
            if (s != seen) {
                seen = s;
                seenAt = now;
            }
            return now - seenAt <= STALE_MS ? s : null;
        }
    }
}
