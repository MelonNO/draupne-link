package de.droiddrone.pc.rover.cam;

import de.droiddrone.pc.map.CameraFootprint;
import de.droiddrone.pc.map.RadioHorizon;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Where a rover's camera looks: the gimbal's yaw on the rover's heading, its pitch, its zoom, the mast's height. */
class RoverCamViewTest {
    private static final double LAT = 60, LON = 10;
    private static final RadioHorizon.Terrain FLAT = (lat, lon) -> 0;

    private static RoverWire.State state(int yawCd, int pitchCd, int zoomX10, boolean gimbal) {
        RoverWire.State s = new RoverWire.State();
        s.gimbalYawCd = yawCd;
        s.gimbalPitchCd = pitchCd;
        s.zoomX10 = zoomX10;
        if (gimbal) s.flags |= RoverWire.FLAG_GIMBAL;
        return s;
    }

    private static double northM(double lat) {
        return (lat - LAT) * 111_320.0;
    }

    private static double eastM(double lon) {
        return (lon - LON) * 111_320.0 * Math.cos(Math.toRadians(LAT));
    }

    @Test
    void noGimbalNoView() {
        assertNull(RoverCamView.aim(null));
        assertNull(RoverCamView.aim(state(1000, 0, 10, false)), "FLAG_GIMBAL clear: the angles are old or none");
        assertNull(RoverCamView.pose(LAT, LON, 0, 90, null, null, 16.0 / 9));
        RoverCamView.Aim a = RoverCamView.aim(state(0, 0, 10, true));
        assertNull(RoverCamView.pose(LAT, LON, 0, Double.NaN, a, null, 16.0 / 9), "no heading: no view");
    }

    @Test
    void theGimbalsYawTurnsTheRoversHeading() {
        RoverCamView.Aim a = RoverCamView.aim(state(3000, -1250, 0, true));
        assertEquals(30, a.yawDeg(), 1e-9);
        assertEquals(-12.5, a.pitchDeg(), 1e-9);
        assertEquals(1, a.zoomX(), 1e-9, "zoom unknown (0): 1x");
        CameraFootprint.Pose p = RoverCamView.pose(LAT, LON, 100, 350, a, RoverCamView.Settings.DEFAULT, 16.0 / 9);
        assertEquals(20, p.headingDeg(), 1e-9, "350 + 30, wrapped");
        assertEquals(-12.5, p.tiltDeg(), 1e-9, "the gimbal's pitch is the camera's tilt");
        assertEquals(0, p.pitchDeg(), 1e-9, "the gimbal holds pitch and roll against the horizon");
        assertEquals(0, p.rollDeg(), 1e-9);
        assertEquals(101, p.altM(), 1e-9, "the ground plus the mast (1.0 m)");
        assertEquals(RoverCamView.DEFAULT_HFOV, p.hfovDeg(), 1e-9);
        RoverCamView.Aim back = RoverCamView.aim(state(-17000, 0, 10, true));
        assertEquals(210, RoverCamView.pose(LAT, LON, 0, 20, back, null, 1.5).headingDeg(), 1e-9, "20 - 170 = 210");
    }

    @Test
    void zoomNarrowsThePictureAndReachesFurther() {
        assertEquals(62, RoverCamView.hfovAt(62, 1), 1e-9);
        double h10 = RoverCamView.hfovAt(62, 10);
        assertEquals(Math.toDegrees(2 * Math.atan(Math.tan(Math.toRadians(31)) / 10)), h10, 1e-9);
        assertTrue(h10 > 6.5 && h10 < 7.5, "about 7 degrees at 10x: " + h10);
        assertEquals(10, RoverCamView.zoomOf(h10, 62), 1e-9);
        assertEquals(1, RoverCamView.zoomOf(80, 62), 1e-9, "never below 1x");
        assertEquals(300, RoverCamView.rangeM(1), 1e-9);
        assertEquals(1500, RoverCamView.rangeM(5), 1e-9);
        assertEquals(CameraFootprint.MAX_RANGE_M, RoverCamView.rangeM(30), 1e-9);
        RoverCamView.Aim z = RoverCamView.aim(state(0, 0, 55, true));
        assertEquals(5.5, z.zoomX(), 1e-9);
        CameraFootprint.Pose p = RoverCamView.pose(LAT, LON, 0, 0, z, null, 16.0 / 9);
        assertEquals(RoverCamView.hfovAt(RoverCamView.DEFAULT_HFOV, 5.5), p.hfovDeg(), 1e-9);
        assertEquals(RoverCamView.vfov(p.hfovDeg(), 16.0 / 9), p.vfovDeg(), 1e-9);
    }

    @Test
    void theMastsHeightSetsWhereTheLowerEdgeMeetsTheGround() {
        // looking 30 degrees down from 1 m: the middle of the picture meets flat ground 1.73 m ahead
        RoverCamView.Aim a = RoverCamView.aim(state(0, -3000, 10, true));
        CameraFootprint.Pose p = RoverCamView.pose(LAT, LON, 0, 0, a, new RoverCamView.Settings(1.0, 62), 16.0 / 9);
        CameraFootprint.View v = CameraFootprint.compute(p, FLAT, 0, RoverCamView.rangeM(1));
        assertNotNull(v.centre());
        assertEquals(Math.sqrt(3), northM(v.centre()[0]), 0.05);
        assertEquals(0, eastM(v.centre()[1]), 0.05);
        // from a 2 m mast twice as far
        p = RoverCamView.pose(LAT, LON, 0, 0, a, new RoverCamView.Settings(2.0, 62), 16.0 / 9);
        v = CameraFootprint.compute(p, FLAT, 0, RoverCamView.rangeM(1));
        assertEquals(2 * Math.sqrt(3), northM(v.centre()[0]), 0.05);
        // turned 90 right on a rover heading north: east of it
        a = RoverCamView.aim(state(9000, -3000, 10, true));
        p = RoverCamView.pose(LAT, LON, 0, 0, a, new RoverCamView.Settings(1.0, 62), 16.0 / 9);
        v = CameraFootprint.compute(p, FLAT, 0, RoverCamView.rangeM(1));
        assertEquals(Math.sqrt(3), eastM(v.centre()[1]), 0.05);
        assertEquals(0, northM(v.centre()[0]), 0.05);
    }

    @Test
    void aLevelCamerasViewEndsAtItsRangeAndStanagStillGetsCornersAndACentre() {
        RoverCamView.Aim a = RoverCamView.aim(state(0, 0, 10, true));
        CameraFootprint.Pose p = RoverCamView.pose(LAT, LON, 0, 0, a, null, 16.0 / 9);
        CameraFootprint.View v = CameraFootprint.compute(p, FLAT, 0, RoverCamView.rangeM(1));
        assertNull(v.centre(), "level: the middle ray meets no ground in range");
        assertNull(v.corners()[0], "the upper corners show sky");
        double[][] corners = RoverCamView.corners(v);
        assertNotNull(corners);
        assertEquals(4, corners.length);
        assertTrue(northM(corners[0][0]) > 200, "upper left ends at the range: " + northM(corners[0][0]));
        assertTrue(northM(corners[3][0]) < 10, "lower left meets the ground near the rover: " + northM(corners[3][0]));
        double[] c = RoverCamView.centre(v, corners);
        assertNotNull(c);
        assertTrue(Double.isNaN(c[2]), "no ground height for a made-up centre");
        assertNull(RoverCamView.corners(null));
        assertNull(RoverCamView.centre(null, null));
    }

    @Test
    void settingsFromTheFileWithDefaultsForNonsense() {
        RoverCamView.Settings s = RoverCamView.Settings.of(Map.of(RoverCamView.MAST_KEY, "1,6", RoverCamView.HFOV_KEY, "70")::get);
        assertEquals(1.6, s.mastM(), 1e-9);
        assertEquals(70, s.hfov1xDeg(), 1e-9);
        s = RoverCamView.Settings.of(k -> "");
        assertEquals(RoverCamView.DEFAULT_MAST_M, s.mastM(), 1e-9);
        assertEquals(RoverCamView.DEFAULT_HFOV, s.hfov1xDeg(), 1e-9);
        s = RoverCamView.Settings.of(Map.of(RoverCamView.MAST_KEY, "40", RoverCamView.HFOV_KEY, "abc")::get);
        assertEquals(RoverCamView.DEFAULT_MAST_M, s.mastM(), 1e-9, "40 m is no mast");
        assertEquals(RoverCamView.DEFAULT_HFOV, s.hfov1xDeg(), 1e-9);
    }

    @Test
    void aStateGoesStaleWhenNoNewOneComes() {
        RoverCamView.Fresh f = new RoverCamView.Fresh();
        RoverWire.State s = state(0, 0, 10, true);
        assertSame(s, f.fresh(s, 1000));
        assertSame(s, f.fresh(s, 1000 + RoverCamView.STALE_MS));
        assertNull(f.fresh(s, 1001 + RoverCamView.STALE_MS), "the same report for over 2 s: the rover went quiet");
        RoverWire.State next = state(0, 0, 10, true);
        assertSame(next, f.fresh(next, 5000), "a new report");
        assertNull(f.fresh(null, 5001));
    }
}
