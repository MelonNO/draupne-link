package de.droiddrone.pc;

import de.droiddrone.common.DataReader;
import de.droiddrone.common.FcCommon;
import de.droiddrone.common.FcInfo;
import de.droiddrone.pc.map.CameraFootprint;
import de.droiddrone.pc.map.FlightTrack;
import de.droiddrone.pc.rover.cam.RoverCamView;
import de.droiddrone.pc.video.Klv;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The map's camera view for a rover (round 2): the same CameraView, its rover branch - the gimbal's angles from
 * ROVER_STATE on the rover's heading, the camera on its mast - and nothing changed for a drone.
 */
class CameraViewRoverTest {
    private static final double LAT = 60, LON = 10;

    /** Telemetry as a link gets it: attitude (heading), a compass on board. */
    private static FcTelemetry telemetry(double headingDeg) throws Exception {
        FcTelemetry t = new FcTelemetry();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeShort(FcCommon.MSP_ATTITUDE);
        out.writeShort(20); // roll 2.0
        out.writeShort(-50); // pitch -5.0 in Betaflight's sense (nose down +): 5 degrees nose up
        out.writeShort((int) Math.round(headingDeg) % 360);
        out.writeShort(FcCommon.MSP_STATUS);
        out.writeShort(125);
        out.writeShort(0);
        out.writeShort(1 | 4 | 8 | 32); // acc, compass, GPS, gyro
        out.writeByte(0);
        out.writeShort(10);
        out.writeByte(4);
        out.writeInt(0);
        out.writeInt(0);
        out.writeByte(0);
        out.writeShort(38);
        t.parse(new DataReader(bytes.toByteArray(), true), new FcInfo(FcInfo.FC_VARIANT_BETAFLIGHT, 4, 4, 1, 0, 1, 45, 0));
        return t;
    }

    private static FlightTrack track() {
        FlightTrack track = new FlightTrack(null);
        track.sample(new FcTelemetry.Gps(2, 12, 0, 50, -1, 0, LAT, LON, -1, 0, 1.2, System.currentTimeMillis()), false);
        return track;
    }

    private static RoverWire.State state(int yawCd, int pitchCd, int zoomX10, boolean gimbal) {
        RoverWire.State s = new RoverWire.State();
        s.gimbalYawCd = yawCd;
        s.gimbalPitchCd = pitchCd;
        s.zoomX10 = zoomX10;
        if (gimbal) s.flags |= RoverWire.FLAG_GIMBAL;
        return s;
    }

    @Test
    void aRoversViewIsItsGimbalsOnItsHeading() throws Exception {
        FcTelemetry t = telemetry(80);
        FlightTrack track = track();
        CameraView cv = new CameraView(null);
        AtomicReference<RoverWire.State> s = new AtomicReference<>(state(4000, -1000, 20, true));
        cv.setRover(() -> true, s::get);
        CameraFootprint.Pose p = cv.pose(t, track);
        assertNotNull(p);
        assertEquals(120, p.headingDeg(), 0.5, "heading 80 + the gimbal's 40 right");
        assertEquals(-10, p.tiltDeg(), 1e-9);
        assertEquals(0, p.pitchDeg(), 1e-9, "not the rover's pitch: the gimbal holds the horizon");
        assertEquals(0, p.rollDeg(), 1e-9);
        assertEquals(RoverCamView.hfovAt(RoverCamView.DEFAULT_HFOV, 2), p.hfovDeg(), 1e-9, "zoom 2x");
        assertEquals(50 + RoverCamView.DEFAULT_MAST_M, p.altM(), 1e-9, "no terrain: the GPS's height, the mast over it");
        CameraFootprint.View v = cv.compute(t, track);
        assertNotNull(v);
        assertNotNull(v.centre(), "10 degrees down from 1 m: the ground about 5.7 m out");
        double d = Math.hypot((v.centre()[0] - LAT) * 111_320, (v.centre()[1] - LON) * 111_320 * Math.cos(Math.toRadians(LAT)));
        assertEquals(1 / Math.tan(Math.toRadians(10)), d, 0.1);
        // the gimbal goes quiet: no view rather than the old angles
        s.set(state(4000, -1000, 20, false));
        assertNull(cv.pose(t, track));
        assertNull(cv.compute(t, track));
    }

    @Test
    void aDroneIsAsBefore() throws Exception {
        FcTelemetry t = telemetry(80);
        FlightTrack track = track();
        CameraFootprint.Pose drone = new CameraView(null).pose(t, track);
        CameraView cv = new CameraView(null);
        cv.setRover(() -> false, () -> state(4000, -1000, 20, true)); // connected, but it flies
        assertEquals(drone, cv.pose(t, track));
        cv.setRover(null, null);
        assertEquals(drone, cv.pose(t, track));
        assertEquals(5, drone.pitchDeg(), 1e-9, "a drone keeps its own pitch (Betaflight's sign turned: nose up +)");
        assertEquals(CameraView.DEFAULT_HFOV, drone.hfovDeg(), 1e-9);
        Klv.Frame a = new CameraView(null).klv(1000, t, track, "M", "NOR", "D1");
        Klv.Frame b = cv.klv(1000, t, track, "M", "NOR", "D1");
        assertArrayEquals(Klv.encode(a), Klv.encode(b), "a drone's STANAG bytes unchanged");
    }

    @Test
    void theStanagFrameSaysTheRoversHeadingAndTheGimbalsAngles() throws Exception {
        FcTelemetry t = telemetry(80);
        FlightTrack track = track();
        CameraView cv = new CameraView(null);
        cv.setRover(() -> true, () -> state(-3000, 0, 10, true));
        Klv.Frame f = cv.klv(1000, t, track, "M", "NOR", "RoverAlpha");
        assertEquals(80, f.headingDeg(), 0.5, "the platform: the rover");
        assertEquals(330, f.relAzimuthDeg(), 1e-9, "the sensor: 30 left of the nose");
        assertEquals(0, f.relElevationDeg(), 1e-9);
        assertTrue(Double.isNaN(f.pitchDeg()) && Double.isNaN(f.rollDeg()), "the platform's pitch and roll not sent");
        assertEquals(LAT, f.sensorLat(), 1e-9);
        assertEquals(51, f.sensorAltM(), 1e-9);
        assertNotNull(f.corners(), "a level camera still has its four corners: where the view ends");
        assertFalse(Double.isNaN(f.centreLat()), "and a centre: the middle of them");
        // no gimbal: the time and names only
        cv.setRover(() -> true, () -> state(0, 0, 10, false));
        Klv.Frame none = cv.klv(1000, t, track, "M", "NOR", "RoverAlpha");
        assertTrue(Double.isNaN(none.sensorLat()) && Double.isNaN(none.relAzimuthDeg()));
        assertNull(none.corners());
    }
}
