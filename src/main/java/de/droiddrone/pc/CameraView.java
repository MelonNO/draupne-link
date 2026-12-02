package de.droiddrone.pc;

import de.droiddrone.pc.map.CameraFootprint;
import de.droiddrone.pc.map.FlightTrack;
import de.droiddrone.pc.map.TileCache;
import de.droiddrone.pc.rover.cam.RoverCamView;
import de.droiddrone.pc.video.Klv;
import de.droiddrone.rover.RoverWire;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Where the drone's camera looks (1.0.39): the latest position, attitude and altitude with the camera's settings, as
 * a {@link CameraFootprint.View} - drawn on the map, and sent as the STANAG 4609 stream's frame centre and corners.
 * The camera's angle across the picture and its tilt on the frame are settings (camera.hfovDeg, camera.tiltDeg):
 * the phone does not say them. The height: the ground at launch from the terrain plus the flight controller's
 * barometer height over launch (steadier than the GPS's), else the GPS's height above the sea.
 */
public final class CameraView {
    public static final String HFOV_KEY = "camera.hfovDeg", TILT_KEY = "camera.tiltDeg", SHOW_KEY = "camera.viewOnMap";
    /** A phone's main camera across a 16:9 picture: about 70 degrees. */
    public static final double DEFAULT_HFOV = 70, DEFAULT_TILT = 0;
    /** Older position or attitude than this: no view (it would point the wrong way). */
    static final long STALE_MS = 3000;

    private final CameraFootprint.Terrain terrain;
    private volatile double hfovDeg = DEFAULT_HFOV, tiltDeg = DEFAULT_TILT;
    private volatile boolean invertPitch;
    private volatile double aspect = 16.0 / 9;
    /** The virtual fleet's camera (fleet.Scene.HFOV_DEG): 90 degrees across, level on the frame. */
    public static final double VIRTUAL_HFOV = 90;
    private volatile boolean virtual;

    /**
     * 1.0.70: the drone on the video is one of the virtual fleet's (DEMO): its camera's angle and tilt, not the
     * settings' - else MARK's pins, the pins on the video and the view on the map stood apart from its picture.
     */
    public void setVirtual(boolean on) {
        virtual = on;
    }

    public CameraView(TileCache cache) {
        terrain = cache == null ? null : new CameraFootprint.Terrain(cache);
    }

    /** From the settings file; values out of range fall back to the defaults. */
    public void configure(PcConfig config) {
        hfovDeg = number(config.getString(HFOV_KEY), DEFAULT_HFOV, 5, 170);
        tiltDeg = number(config.getString(TILT_KEY), DEFAULT_TILT, -90, 90);
        invertPitch = "true".equalsIgnoreCase(config.getString("osdInvertPitch"));
        RoverCamView.settings(RoverCamView.Settings.of(config::getString)); // rover: the mast's height, the camera's angle
        RoverCamView.tilt(RoverCamView.Tilt.of(config::getString)); // rover: the tilt instruments' colours
        RoverCamView.yawZone(RoverCamView.YawZone.of(config::getString)); // rover: the yaw dial's red zone
    }

    public static double number(String s, double fallback, double min, double max) {
        try {
            double v = Double.parseDouble(s.trim().replace(',', '.'));
            return v >= min && v <= max ? v : fallback;
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    public double hfovDeg() {
        return virtual ? VIRTUAL_HFOV : hfovDeg;
    }

    public double tiltDeg() {
        return virtual ? 0 : tiltDeg;
    }

    /** The picture's angle up and down, from the angle across and the picture's shape. */
    public double vfovDeg() {
        return Math.toDegrees(2 * Math.atan(Math.tan(Math.toRadians(hfovDeg() / 2)) / aspect));
    }

    /** The video's size, for the angle up and down. */
    public void setPictureSize(int width, int height) {
        if (width > 0 && height > 0) aspect = (double) width / height;
    }

    /** The camera's pose now, or null when the position, attitude or height is missing or stale. */
    public CameraFootprint.Pose pose(FcTelemetry t, FlightTrack track) {
        return pose(t, track, STALE_MS);
    }

    /**
     * The same with the position allowed to be positionStaleMs old: a drone sitting disarmed (the motion detection)
     * doesn't move, and its track may add no point for a while. The attitude must still be fresh (the heading).
     */
    public CameraFootprint.Pose pose(FcTelemetry t, FlightTrack track, long positionStaleMs) {
        if (t == null || track == null) return null;
        if (rover()) { // rover: its gimbal's aim from ROVER_STATE, the camera on its mast
            RoverLook r = roverLook(t, track, positionStaleMs);
            return r == null ? null : r.pose();
        }
        FlightTrack.Point last = track.last();
        FcTelemetry.Attitude att = t.getAttitude();
        long now = System.currentTimeMillis();
        if (last == null || att == null || now - last.timeMs() > positionStaleMs || MonoClock.ms() - att.receivedAt() > STALE_MS) return null;
        double heading = LiveHeading.of(t); // 1.0.62: without a compass the FC's yaw is drift - the phone's, or none
        if (Double.isNaN(heading)) return null;
        double ground = groundAtLaunch(track);
        FcTelemetry.Altitude baro = t.getAltitude();
        double alt;
        if (!Double.isNaN(ground) && baro != null) alt = ground + baro.meters();
        else alt = last.altM(); // the GPS's height above the sea
        double pitch = invertPitch ? att.pitchDeg() : -att.pitchDeg(); // Betaflight: nose down positive
        return new CameraFootprint.Pose(last.lat(), last.lon(), alt, heading, pitch, att.rollDeg(),
                tiltDeg(), hfovDeg(), vfovDeg());
    }

    /** The view now (see {@link #pose}), the terrain fetched round the drone as it flies; null when there is none. */
    public CameraFootprint.View compute(FcTelemetry t, FlightTrack track) {
        CameraFootprint.Pose p = pose(t, track);
        if (p == null) return null;
        if (terrain != null) terrain.around(p.lat(), p.lon());
        if (rover()) return CameraFootprint.compute(p, terrain, groundFallback(t, track, p), roverRange(p));
        return CameraFootprint.compute(p, terrain, groundFallback(t, track, p));
    }

    /**
     * The view for the map, worked out PERIOD_MS apart on a thread of its own at the lowest priority (1.0.49): its rays
     * march some 12,000 steps over the terrain, and that ran on the Swing thread every 33 ms - the thread that also
     * shows the video. The maps take the latest from here when they refresh.
     */
    public static final class Live {
        public static final long PERIOD_MS = 200;
        private final CameraView view;
        private volatile FcTelemetry telemetry;
        private volatile FlightTrack track;
        private volatile CameraFootprint.View latest;
        private java.util.concurrent.ScheduledExecutorService worker; // made at the first want (Swing thread)

        public Live(CameraView view) {
            this.view = view;
        }

        /** What to work it out from from now on; null telemetry: no view (it goes at once). Swing thread. */
        public void want(FcTelemetry t, FlightTrack track) {
            this.track = track;
            telemetry = t;
            if (t == null) {
                latest = null;
                return;
            }
            if (worker == null) {
                worker = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread th = new Thread(r, "cameraView");
                    th.setDaemon(true);
                    th.setPriority(Thread.MIN_PRIORITY);
                    return th;
                });
                worker.scheduleWithFixedDelay(this::compute, 0, PERIOD_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
            }
        }

        /** The view last worked out, or null. */
        public CameraFootprint.View latest() {
            return latest;
        }

        void compute() {
            try {
                FcTelemetry t = telemetry;
                FlightTrack tr = track;
                if (t == null) return;
                CameraFootprint.View v = view.compute(t, tr);
                if (telemetry == t) latest = v; // not one asked away meanwhile
            } catch (RuntimeException e) {
                latest = null; // never ends the thread: the next round tries again
            }
        }
    }

    /** Where the terrain isn't known: the ground at launch, else below the drone by its height over launch, else 50 m. */
    private double groundFallback(FcTelemetry t, FlightTrack track, CameraFootprint.Pose p) {
        if (rover()) return p.altM() - RoverCamView.settings().mastM(); // rover: the ground under it, the mast below the camera
        double ground = groundAtLaunch(track);
        FcTelemetry.Altitude baro = t.getAltitude();
        return !Double.isNaN(ground) ? ground : baro != null ? p.altM() - baro.meters() : p.altM() - 50;
    }

    /** A position this old still places a drone sitting disarmed (DetectionMarks). */
    public static final long SITTING_STALE_MS = 120_000;

    /**
     * The ray through picture point (u, v), -1..1 across and down the picture as the screen shows it (1.0.46, the
     * motion detection's direction on the map), from the camera's pose now; null without one.
     */
    public CameraFootprint.Ray ray(FcTelemetry t, FlightTrack track, double u, double v) {
        CameraFootprint.Pose p = pose(t, track, SITTING_STALE_MS);
        if (p == null) return null;
        if (terrain != null) terrain.around(p.lat(), p.lon());
        return CameraFootprint.ray(p, u, v, terrain, groundFallback(t, track, p));
    }

    /**
     * 1.0.70, the pins on the video: the camera's pose for them - armed, the position no older than the map's view
     * takes (the drone moves); disarmed, as old as a sitting drone's. Null without one.
     */
    public CameraFootprint.Pose pinPose(FcTelemetry t, FlightTrack track, boolean armed) {
        return pose(t, track, armed ? STALE_MS : SITTING_STALE_MS);
    }

    /** The ground's height at a point, m above the sea: the terrain's (asked for round the pose), else the fallback ground. */
    public double groundM(FcTelemetry t, FlightTrack track, CameraFootprint.Pose p, double lat, double lon) {
        if (terrain != null) terrain.around(p.lat(), p.lon());
        double h = terrain == null ? Double.NaN : terrain.heightM(lat, lon);
        return Double.isNaN(h) ? groundFallback(t, track, p) : h;
    }

    /** The terrain stands between the camera and that point ({@link CameraFootprint#hidden}); false without terrain. */
    public boolean hidden(CameraFootprint.Pose p, double lat, double lon, double groundM) {
        return CameraFootprint.hidden(p, lat, lon, groundM, terrain);
    }

    /** The camera's pose for a detection: the drone's position up to SITTING_STALE_MS old. */
    public CameraFootprint.Pose sittingPose(FcTelemetry t, FlightTrack track) {
        return pose(t, track, SITTING_STALE_MS);
    }

    /**
     * The STANAG 4609 metadata for a frame that arrived at arrivedMs (wall clock): the drone, the camera and where the
     * picture lands. Without a position or attitude only the time, names and security marking go out.
     */
    public Klv.Frame klv(long arrivedMs, FcTelemetry t, FlightTrack track, String missionId, String country) {
        return klv(arrivedMs, t, track, missionId, country, DESIGNATION);
    }

    /** As above, the platform named (1.0.65: one stream per drone, each under its drone's name). */
    public Klv.Frame klv(long arrivedMs, FcTelemetry t, FlightTrack track, String missionId, String country, String designation) {
        if (rover()) return roverKlv(arrivedMs, t, track, missionId, country, designation);
        CameraFootprint.View v = compute(t, track);
        double nan = Double.NaN;
        if (v == null) {
            return new Klv.Frame(arrivedMs * 1000, missionId, designation, SENSOR, nan, nan, nan, nan, nan, nan, nan,
                    hfovDeg(), vfovDeg(), 0, tiltDeg(), 0, nan, nan, nan, nan, null, country);
        }
        CameraFootprint.Pose p = v.pose();
        FlightTrack.Point last = track.last();
        double[][] corners = null;
        if (v.corners()[0] != null && v.corners()[1] != null && v.corners()[2] != null && v.corners()[3] != null) {
            corners = new double[4][];
            for (int i = 0; i < 4; i++) corners[i] = new double[]{v.corners()[i][0], v.corners()[i][1]};
        }
        double[] c = v.centre();
        return new Klv.Frame(arrivedMs * 1000, missionId, designation, SENSOR, p.headingDeg(), p.pitchDeg(), p.rollDeg(),
                last == null ? nan : last.speedKmh() / 3.6, p.lat(), p.lon(), p.altM(), p.hfovDeg(), p.vfovDeg(),
                0, p.tiltDeg(), 0, v.slantRangeM(), c == null ? nan : c[0], c == null ? nan : c[1], c == null ? nan : c[2],
                corners, country);
    }

    /** ST 0601's platform designation and image source sensor. */
    public static final String DESIGNATION = "DRAUPNE", SENSOR = "EO FPV";

    /** The terrain's height at the launch point, NaN when either is not known yet; kept once known (launch stays put). */
    private double groundAtLaunch(FlightTrack track) {
        FlightTrack.Point home = track.home();
        if (home == null || terrain == null) return Double.NaN;
        double[] known = launchGround;
        if (known != null && known[0] == home.lat() && known[1] == home.lon()) return known[2];
        double h = terrain.heightM(home.lat(), home.lon()); // the terrain is fetched round the drone, 5 km each way
        if (!Double.isNaN(h)) launchGround = new double[]{home.lat(), home.lon(), h};
        return h;
    }

    private volatile double[] launchGround; // {lat, lon, ground m}

    // ------------------------------------------------------------------ rover (round 2): its gimbal's view

    /**
     * Rover: the connected vehicle drives - the view is then its camera's (RoverCamView): the gimbal's yaw against the
     * nose and its pitch and zoom from ROVER_STATE, the camera the mast's height over the ground. Null: a drone, as before.
     */
    private volatile BooleanSupplier roverGround;
    private volatile Supplier<RoverWire.State> roverState = () -> null;
    private final RoverCamView.Fresh roverFresh = new RoverCamView.Fresh();

    /** Rover: where the vehicle's kind and its ROVER_STATE come from (the window, per connection); null, null: a drone. */
    public void setRover(BooleanSupplier ground, Supplier<RoverWire.State> state) {
        roverState = state == null ? () -> null : state;
        roverGround = ground;
    }

    private boolean rover() {
        BooleanSupplier g = roverGround;
        return g != null && g.getAsBoolean();
    }

    /** The rover's camera now: its pose, the rover's own heading and the aim it was made from. */
    record RoverLook(CameraFootprint.Pose pose, double roverHeadingDeg, RoverCamView.Aim aim) {}

    /** Null without a fresh ROVER_STATE with the gimbal's angles, a position or a heading. */
    RoverLook roverLook(FcTelemetry t, FlightTrack track, long positionStaleMs) {
        if (t == null || track == null) return null;
        FlightTrack.Point last = track.last();
        if (last == null || System.currentTimeMillis() - last.timeMs() > positionStaleMs) return null;
        RoverCamView.Aim aim = RoverCamView.aim(roverFresh.fresh(roverState.get(), MonoClock.ms()));
        double heading = LiveHeading.of(t);
        if (aim == null || Double.isNaN(heading)) return null;
        double ground = terrain == null ? Double.NaN : terrain.heightM(last.lat(), last.lon());
        if (Double.isNaN(ground)) ground = Double.isNaN(last.altM()) ? 0 : last.altM(); // flat: the GPS's height
        CameraFootprint.Pose p = RoverCamView.pose(last.lat(), last.lon(), ground, heading, aim, RoverCamView.settings(), aspect);
        return p == null ? null : new RoverLook(p, heading, aim);
    }

    private double roverRange(CameraFootprint.Pose p) {
        return RoverCamView.rangeM(RoverCamView.zoomOf(p.hfovDeg(), RoverCamView.settings().hfov1xDeg()));
    }

    /**
     * The STANAG frame for a rover: the platform's heading is the rover's, the sensor's azimuth and elevation are the
     * gimbal's (against the nose, and against the horizon); the platform's pitch and roll are not sent (the gimbal holds
     * them). The view's corners where the picture's corner rays end - on the ground, or where the view ends - and its
     * centre where the middle ray meets the ground, else the middle of the corners: a level camera's middle shows the sky.
     */
    private Klv.Frame roverKlv(long arrivedMs, FcTelemetry t, FlightTrack track, String missionId, String country, String designation) {
        double nan = Double.NaN;
        RoverLook r = roverLook(t, track, STALE_MS);
        if (r == null) {
            return new Klv.Frame(arrivedMs * 1000, missionId, designation, SENSOR, nan, nan, nan, nan, nan, nan, nan,
                    nan, nan, nan, nan, nan, nan, nan, nan, nan, null, country);
        }
        CameraFootprint.Pose p = r.pose();
        if (terrain != null) terrain.around(p.lat(), p.lon());
        CameraFootprint.View v = CameraFootprint.compute(p, terrain, groundFallback(t, track, p), roverRange(p));
        FlightTrack.Point last = track.last();
        double[][] corners = RoverCamView.corners(v);
        double[] c = RoverCamView.centre(v, corners);
        return new Klv.Frame(arrivedMs * 1000, missionId, designation, SENSOR, r.roverHeadingDeg(), nan, nan,
                last == null ? nan : last.speedKmh() / 3.6, p.lat(), p.lon(), p.altM(), p.hfovDeg(), p.vfovDeg(),
                RoverCamView.wrap360(r.aim().yawDeg()), r.aim().pitchDeg(), 0, v.slantRangeM(),
                c == null ? nan : c[0], c == null ? nan : c[1], c == null || c.length < 3 ? nan : c[2], corners, country);
    }
}
