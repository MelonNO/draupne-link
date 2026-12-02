package de.droiddrone.rover.pi.cam;

import static org.junit.jupiter.api.Assertions.*;

import com.MAVLink.common.msg_camera_settings;
import com.MAVLink.common.msg_command_long;
import com.MAVLink.common.msg_gimbal_device_attitude_status;
import com.MAVLink.common.msg_gimbal_manager_set_pitchyaw;
import com.MAVLink.enums.CAMERA_ZOOM_TYPE;
import com.MAVLink.enums.GIMBAL_DEVICE_FLAGS;
import com.MAVLink.enums.GIMBAL_MANAGER_FLAGS;
import com.MAVLink.enums.MAV_CMD;
import com.MAVLink.enums.MAV_RESULT;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

class GimbalControlTest {
    private static final int LOOK = MAV_CMD.MAV_CMD_DO_GIMBAL_MANAGER_PITCHYAW;
    private static final int REQUEST = MAV_CMD.MAV_CMD_REQUEST_MESSAGE;

    private final FakeMavPort port = new FakeMavPort();
    private final AtomicLong now = new AtomicLong(1_000_000);
    private final GimbalControl.Options opt = new GimbalControl.Options();

    private GimbalControl make() {
        return new GimbalControl(port, opt, now::get);
    }

    private static RoverWire.Aim aim(int yaw, int pitch, int zoom) {
        RoverWire.Aim a = new RoverWire.Aim();
        a.yawRate = yaw;
        a.pitchRate = pitch;
        a.zoomRate = zoom;
        return a;
    }

    private static RoverWire.Aim look(boolean forward, boolean back) {
        RoverWire.Aim a = new RoverWire.Aim();
        a.lookForward = forward;
        a.lookBack = back;
        return a;
    }

    private static double deg(float rad) {
        return Math.toDegrees(rad);
    }

    // ------------------------------------------------------------------ rates

    @Test
    void ratesScaledFromPercentWithSigns() {
        GimbalControl g = make();
        g.onAim(aim(100, -50, 0), 0);
        msg_gimbal_manager_set_pitchyaw m = port.lastPitchYaw();
        assertNotNull(m);
        assertEquals(30.0, deg(m.yaw_rate), 1e-4);
        assertEquals(-15.0, deg(m.pitch_rate), 1e-4);
        assertTrue(Float.isNaN(m.yaw) && Float.isNaN(m.pitch), "rates only: angles unset");
        assertEquals(0, m.flags, "flags 0: yaw follows the nose");
        assertEquals(1, m.target_system);
        assertEquals(1, m.target_component);
        assertTrue(m.isMavlink2);

        g.onAim(aim(-100, 100, 0), 100);
        m = port.lastPitchYaw();
        assertEquals(-30.0, deg(m.yaw_rate), 1e-4, "left is minus");
        assertEquals(30.0, deg(m.pitch_rate), 1e-4, "up is plus");
    }

    @Test
    void fullRateIsConfigurable() {
        opt.yawFullRateDegS = 60;
        opt.pitchFullRateDegS = 10;
        GimbalControl g = make();
        g.onAim(aim(50, 50, 0), 0);
        assertEquals(30.0, deg(port.lastPitchYaw().yaw_rate), 1e-4);
        assertEquals(5.0, deg(port.lastPitchYaw().pitch_rate), 1e-4);
    }

    @Test
    void yawSignFlipsSentAndReadYaw() {
        opt.yawSign = -1;
        GimbalControl g = make();
        g.onAim(aim(100, 40, 0), 0);
        assertEquals(-30.0, deg(port.lastPitchYaw().yaw_rate), 1e-4);
        assertEquals(12.0, deg(port.lastPitchYaw().pitch_rate), 1e-4, "pitch untouched");
        port.deliver(attitude(quat(0, 0, 40), 44, Float.NaN));
        assertEquals(-4000, g.getYawCd(), 1);
    }

    @Test
    void earthFrameYawSetsYawLock() {
        opt.earthFrameYaw = true;
        GimbalControl g = make();
        g.onAim(aim(10, 0, 0), 0);
        assertEquals(GIMBAL_MANAGER_FLAGS.GIMBAL_MANAGER_FLAGS_YAW_LOCK, port.lastPitchYaw().flags);
    }

    @Test
    void releaseSendsZeroOnceThenSilence() {
        GimbalControl g = make();
        g.onAim(aim(50, 0, 0), 0);
        g.onAim(aim(0, 0, 0), 60);
        assertEquals(2, port.pitchYaws().size());
        msg_gimbal_manager_set_pitchyaw zero = port.lastPitchYaw();
        assertEquals(0f, zero.yaw_rate);
        assertEquals(0f, zero.pitch_rate);
        g.onAim(aim(0, 0, 0), 120);
        g.onAim(aim(0, 0, 0), 180);
        g.tick(500);
        g.tick(5000);
        assertEquals(2, port.pitchYaws().size(), "nothing after the one zero");
        assertTrue(port.commands.isEmpty(), "and no command either");
        assertFalse(g.moving());
    }

    @Test
    void zeroIsNeverHeldBackByTheRateCap() {
        GimbalControl g = make();
        g.onAim(aim(10, 0, 0), 0);
        g.onAim(aim(20, 0, 0), 10); // inside the 50 ms gap: held
        assertEquals(1, port.pitchYaws().size());
        g.tick(30);
        assertEquals(1, port.pitchYaws().size());
        g.tick(50);
        assertEquals(2, port.pitchYaws().size());
        assertEquals(6.0, deg(port.lastPitchYaw().yaw_rate), 1e-4);
        g.onAim(aim(0, 0, 0), 55); // 5 ms after the last: goes at once anyway
        assertEquals(3, port.pitchYaws().size());
        assertEquals(0f, port.lastPitchYaw().yaw_rate);
        g.tick(200);
        assertEquals(3, port.pitchYaws().size(), "the held 20 % is not sent after the zero");
    }

    @Test
    void unchangedRateRefreshedOnlyEvery500ms() {
        GimbalControl g = make();
        for (int t = 0; t <= 1000; t += 50) {
            g.onAim(aim(40, 0, 0), t);
            g.tick(t + 1);
        }
        assertEquals(3, port.pitchYaws().size(), "at 0, 500 and 1000 ms");
    }

    @Test
    void watchdogStopsOnceAfter300ms() {
        GimbalControl g = make();
        g.onAim(aim(50, 50, 0), 0);
        g.tick(100);
        g.tick(300);
        assertEquals(1, port.pitchYaws().size());
        g.tick(301);
        assertEquals(2, port.pitchYaws().size());
        assertEquals(0f, port.lastPitchYaw().yaw_rate);
        assertEquals(0f, port.lastPitchYaw().pitch_rate);
        assertEquals(1, g.watchdogStops());
        g.tick(400);
        g.tick(401); // the stop again, 100 ms apart (a stop lost or refused by the lock)
        g.tick(501);
        g.tick(10_000);
        assertEquals(4, port.pitchYaws().size(), "the stop three times, then silence");
        assertEquals(0f, port.lastPitchYaw().yaw_rate);
        assertEquals(1, g.watchdogStops());
        g.onAim(aim(20, 0, 0), 10_050); // the pilot again: moves again
        assertEquals(5, port.pitchYaws().size());
    }

    @Test
    void ownTickerRunsTheWatchdog() throws Exception {
        GimbalControl g = new GimbalControl(port, opt); // the real clock
        g.start();
        try {
            g.onAim(aim(30, 0, 0));
            long until = System.currentTimeMillis() + 3000;
            while (port.pitchYaws().size() < 2 && System.currentTimeMillis() < until) Thread.sleep(10);
            assertEquals(2, port.pitchYaws().size());
            assertEquals(0f, port.lastPitchYaw().yaw_rate);
        } finally {
            g.close();
        }
    }

    // ------------------------------------------------------------------ look forward / back, limits, link up

    private static void assertLook(msg_command_long c, double pitch, double yaw) {
        assertNotNull(c);
        assertEquals(pitch, c.param1, 1e-4);
        assertEquals(yaw, c.param2, 1e-4);
        assertTrue(Float.isNaN(c.param3) && Float.isNaN(c.param4), "no rates");
        assertEquals(0f, c.param5, "flags 0: against the nose");
        assertEquals(1, c.target_system);
        assertEquals(1, c.target_component);
    }

    @Test
    void lookForwardIsACommandAndNoZeroRateCancelsIt() {
        GimbalControl g = make();
        g.onAim(aim(60, 0, 0), 0);
        g.onAim(look(true, false), 60);
        assertLook(port.lastCommand(LOOK), 0, 0);
        assertEquals(MAV_RESULT.MAV_RESULT_ACCEPTED, g.lastLookResult());
        int rates = port.pitchYaws().size();
        g.onAim(look(true, false), 120); // held: not again
        g.onAim(aim(0, 0, 0), 180); // released: no zero rate (it would stop the turn)
        g.tick(1000);
        assertEquals(1, port.commands(LOOK).size());
        assertEquals(rates, port.pitchYaws().size());
    }

    @Test
    void lookBackIsRefusedOnAMountThatStopsAt80() {
        GimbalControl g = make();
        g.onAim(look(false, true), 0); // limits not known: not done
        assertEquals(0, port.commands(LOOK).size());
        assertEquals(1, g.lookBackRefused());
        g.onAim(look(false, true), 50); // held: counted once
        assertEquals(1, g.lookBackRefused());
        g.onAim(aim(0, 0, 0), 100);
        g.setLimits(-80, 80, -90, 25);
        assertFalse(g.lookBackAvailable());
        g.onAim(look(false, true), 150);
        assertEquals(0, port.commands(LOOK).size());
        assertEquals(2, g.lookBackRefused());
    }

    @Test
    void lookBackOnAMountThatTurnsAllTheWay() {
        opt.yawMinDeg = -180;
        opt.yawMaxDeg = 180;
        GimbalControl g = make();
        assertTrue(g.lookBackAvailable());
        g.onAim(look(false, true), 0);
        assertLook(port.lastCommand(LOOK), 0, 180);
        assertEquals(0, g.lookBackRefused());
    }

    @Test
    void anglesClampedToTheLimits() {
        assertEquals(80, GimbalControl.clamp(180, -80, 80));
        assertEquals(-90, GimbalControl.clamp(-120, -90, 25));
        assertEquals(25, GimbalControl.clamp(40, -90, 25));
        assertEquals(170, GimbalControl.clamp(170, Double.NaN, Double.NaN), "unknown limits: no clamp");
        // a mount whose pitch range does not include level: look-forward goes to the nearest end
        opt.pitchMinDeg = -90;
        opt.pitchMaxDeg = -10;
        GimbalControl g = make();
        g.onAim(look(true, false), 0);
        assertEquals(-10f, port.lastCommand(LOOK).param1);
    }

    @Test
    void fcLinkUpTakesTheMountFromRcTargeting() {
        port.result = MAV_RESULT.MAV_RESULT_ACCEPTED;
        GimbalControl g = make();
        assertEquals(GimbalControl.NO_RESULT, g.lastLookResult());
        g.fcLinkUp();
        assertLook(port.lastCommand(LOOK), 0, 0);
        assertEquals(MAV_RESULT.MAV_RESULT_ACCEPTED, g.lastLookResult());
        msg_command_long r = port.lastCommand(REQUEST);
        assertNotNull(r, "the zoom level asked for");
        assertEquals(msg_camera_settings.MAVLINK_MSG_ID_CAMERA_SETTINGS, (int) r.param1);
        assertFalse(g.moving());
        port.result = MAV_RESULT.MAV_RESULT_DENIED;
        g.fcLinkUp(); // the link back: again, its answer kept
        assertEquals(2, port.commands(LOOK).size());
        assertEquals(MAV_RESULT.MAV_RESULT_DENIED, g.lastLookResult());
        assertEquals(2, g.fcLinkUps());
    }

    // ------------------------------------------------------------------ zoom

    @Test
    void zoomStartsAndStopsOnChangeOnly() {
        GimbalControl g = make();
        g.onAim(aim(0, 0, 100), 0);
        g.onAim(aim(0, 0, 40), 50);
        assertEquals(1, port.zooms().size());
        msg_command_long z = port.zooms().get(0);
        assertEquals(CAMERA_ZOOM_TYPE.ZOOM_TYPE_CONTINUOUS, (int) z.param1);
        assertEquals(1f, z.param2);
        g.onAim(aim(0, 0, 5), 100); // inside the deadband: stop
        assertEquals(0f, port.zooms().get(1).param2);
        g.onAim(aim(0, 0, -100), 150);
        assertEquals(-1f, port.zooms().get(2).param2);
        g.onAim(aim(0, 0, 0), 200);
        assertEquals(0f, port.zooms().get(3).param2);
        assertEquals(4, port.zooms().size());
        assertEquals(0, port.pitchYaws().size(), "zoom alone sends no rate");
        assertEquals(MAV_RESULT.MAV_RESULT_ACCEPTED, g.lastZoomResult());
        assertTrue(g.cameraAnswers());
    }

    @Test
    void zoomLevelPolledWhileZoomingAndOnceAfter() {
        GimbalControl g = make();
        g.onAim(aim(0, 0, 100), 0);
        for (int t = 20; t <= 2500; t += 20) {
            g.onAim(aim(0, 0, 100), t);
            g.tick(t);
        }
        assertEquals(2, port.commands(REQUEST).size(), "at 1000 and 2000 ms");
        g.onAim(aim(0, 0, 0), 2510);
        for (int t = 2520; t <= 6000; t += 20) g.tick(t);
        assertEquals(3, port.commands(REQUEST).size(), "once after the stop");
        assertEquals(msg_camera_settings.MAVLINK_MSG_ID_CAMERA_SETTINGS, (int) port.lastCommand(REQUEST).param1);
    }

    @Test
    void watchdogStopsTheZoom() {
        GimbalControl g = make();
        g.onAim(aim(0, 0, 100), 0);
        g.tick(301);
        assertEquals(2, port.zooms().size());
        assertEquals(0f, port.zooms().get(1).param2);
        assertEquals(0, port.pitchYaws().size(), "no rate was moving: none sent");
        g.tick(401);
        g.tick(501);
        g.tick(10_000);
        assertEquals(4, port.zooms().size(), "the zoom's stop three times, then silence");
        assertEquals(0f, port.zooms().get(3).param2);
    }

    @Test
    void refusedZoomIsCountedAndNotRetriedInALoop() {
        port.result = MAV_RESULT.MAV_RESULT_UNSUPPORTED; // CAM1_TYPE = 0: no camera on the Pixhawk (ack 3)
        GimbalControl g = make();
        g.onAim(aim(0, 0, 100), 0);
        assertEquals(MAV_RESULT.MAV_RESULT_UNSUPPORTED, g.lastZoomResult());
        assertEquals(1, g.zoomRefused());
        g.onAim(aim(0, 0, 0), 50); // the stop still goes
        assertEquals(2, port.zooms().size());
        for (int t = 100; t < 4000; t += 50) g.onAim(aim(0, 0, t % 100 == 0 ? 100 : 0), t); // wiggled
        assertEquals(2, port.zooms().size(), "no start while the refusal is fresh");
        assertFalse(g.cameraAnswers());
        g.onAim(aim(0, 0, 100), 6000);
        assertEquals(3, port.zooms().size(), "tried again after the back-off");
    }

    @Test
    void zoomReadBack() {
        GimbalControl g = make();
        assertEquals(0, g.getZoomX10(), "unknown before the first answer");
        msg_camera_settings s = new msg_camera_settings();
        s.zoomLevel = 0;
        s.focusLevel = Float.NaN;
        port.deliver(s);
        assertEquals(10, g.getZoomX10(), "wide: 1.0x");
        s.zoomLevel = 2.76f; // measured after 1 s zooming in
        port.deliver(s);
        assertEquals(12, g.getZoomX10());
        s.zoomLevel = 50;
        port.deliver(s);
        assertEquals(55, g.getZoomX10());
        s.zoomLevel = 100;
        port.deliver(s);
        assertEquals(100, g.getZoomX10(), "the ZR10's optical 10x");
        s.zoomLevel = Float.NaN;
        port.deliver(s); // unknown: ignored, the last stands
        assertEquals(100, g.getZoomX10());
        now.addAndGet(60_000);
        assertEquals(100, g.getZoomX10(), "polled only around zooming: the level does not go stale");
        assertEquals(0, GimbalControl.zoomX10FromPercent(-1, 10));
        assertEquals(10 + 290, GimbalControl.zoomX10FromPercent(100, 30));
    }

    // ------------------------------------------------------------------ attitude read-back

    /** ZYX (yaw, pitch, roll) in degrees to a MAVLink quaternion w, x, y, z. */
    static float[] quat(double rollDeg, double pitchDeg, double yawDeg) {
        double r = Math.toRadians(rollDeg) / 2, p = Math.toRadians(pitchDeg) / 2, y = Math.toRadians(yawDeg) / 2;
        double cr = Math.cos(r), sr = Math.sin(r), cp = Math.cos(p), sp = Math.sin(p), cy = Math.cos(y), sy = Math.sin(y);
        return new float[]{
                (float) (cr * cp * cy + sr * sp * sy),
                (float) (sr * cp * cy - cr * sp * sy),
                (float) (cr * sp * cy + sr * cp * sy),
                (float) (cr * cp * sy - sr * sp * cy)};
    }

    private static msg_gimbal_device_attitude_status attitude(float[] q, int flags, float deltaYaw) {
        msg_gimbal_device_attitude_status m = new msg_gimbal_device_attitude_status();
        m.q = q;
        m.flags = flags;
        m.delta_yaw = deltaYaw;
        m.delta_yaw_velocity = Float.NaN;
        m.gimbal_device_id = 1;
        return m;
    }

    @Test
    void quaternionMaths() {
        double[] e = GimbalControl.eulerDeg(new float[]{1, 0, 0, 0});
        assertArrayEquals(new double[]{0, 0, 0}, e, 1e-9);
        e = GimbalControl.eulerDeg(quat(0, 0, 90));
        assertEquals(90, e[2], 1e-3, "yaw right is plus");
        e = GimbalControl.eulerDeg(quat(0, 20, 0));
        assertEquals(20, e[1], 1e-3, "pitch up is plus");
        e = GimbalControl.eulerDeg(quat(0, -45, 30));
        assertEquals(-45, e[1], 1e-3);
        assertEquals(30, e[2], 1e-3);
        e = GimbalControl.eulerDeg(quat(0, 0, 190));
        assertEquals(-170, e[2], 1e-3, "past 180 comes back as minus");
        e = GimbalControl.eulerDeg(quat(180, -17.7, 151.3));
        assertEquals(180, Math.abs(e[0]), 1e-3);
        assertEquals(-17.7, e[1], 1e-3);
        assertEquals(151.3, e[2], 1e-3);
        e = GimbalControl.eulerDeg(quat(0, -90, 40));
        assertEquals(-90, e[1], 1e-2);
        assertTrue(Double.isNaN(e[2]), "straight down: yaw undefined");
        assertNull(GimbalControl.eulerDeg(new float[]{0, 0, 0, 0}));
        assertNull(GimbalControl.eulerDeg(new float[]{Float.NaN, 0, 0, 0}));
        float[] scaled = quat(0, 10, -30);
        for (int i = 0; i < 4; i++) scaled[i] *= 2; // not normalised: still read
        assertEquals(-30, GimbalControl.eulerDeg(scaled)[2], 1e-3);
    }

    @Test
    void upsideDownMountRuleOnTheMeasuredCases() {
        // measured on the rover (commanded -> Euler decode); the rule: |roll| > 90 -> yaw = wrap180(180 - yaw)
        double[][] cases = { // roll, pitch, yaw -> yaw against the nose, pitch
                {180, -17.7, 151.3, 28.7, -17.7}, // commanded pitch -20 / yaw +30
                {180, 0, 179, 1, 0},              // at rest, ahead and level
                {180, -2.2, 178.3, 1.7, -2.2},    // back to 0 / 0
                {180, -24.8, 122.8, 57.2, -24.8}, // after a pitch rate down and a yaw rate right
        };
        for (double[] c : cases) {
            double[] yp = GimbalControl.mountYawPitch(c[0], c[1], c[2]);
            assertEquals(c[3], yp[0], 1e-9, "yaw of " + c[2]);
            assertEquals(c[4], yp[1], 1e-9);
            // through the quaternion as the Pixhawk sends it
            double[] e = GimbalControl.eulerDeg(quat(c[0], c[1], c[2]));
            yp = GimbalControl.mountYawPitch(e[0], e[1], e[2]);
            assertEquals(c[3], yp[0], 1e-3);
            assertEquals(c[4], yp[1], 1e-3);
        }
        assertEquals(-1, GimbalControl.mountYawPitch(-180, 0, -179)[0], 1e-9, "roll -180 is upside down too");
        assertEquals(-170, GimbalControl.mountYawPitch(180, 0, -10)[0], 1e-9, "wrapped into -180..180");
        assertEquals(30, GimbalControl.mountYawPitch(0.5, 0, 30)[0], 1e-9, "upright: as reported");
        assertTrue(Double.isNaN(GimbalControl.mountYawPitch(180, -90, Double.NaN)[0]));
    }

    @Test
    void attitudeAsTheRoverSendsIt() {
        // flags 44 = roll lock + pitch lock + yaw in vehicle frame, device 1, delta_yaw NaN; the camera upside down
        assertEquals(44, GIMBAL_DEVICE_FLAGS.GIMBAL_DEVICE_FLAGS_ROLL_LOCK | GIMBAL_DEVICE_FLAGS.GIMBAL_DEVICE_FLAGS_PITCH_LOCK
                | GIMBAL_DEVICE_FLAGS.GIMBAL_DEVICE_FLAGS_YAW_IN_VEHICLE_FRAME);
        GimbalControl g = make();
        assertFalse(g.hasGimbal());
        port.deliver(attitude(new float[]{0.0009f, 0.011f, 0.9999f, 0.0f}, 44, Float.NaN)); // measured at rest
        assertTrue(g.hasGimbal());
        assertTrue(g.isYawKnown());
        assertTrue(g.getYawCd() >= 50 && g.getYawCd() <= 200, "about +1 deg: " + g.getYawCd());
        assertEquals(10, g.getPitchCd(), 15);
        port.deliver(attitude(quat(180, -17.7, 151.3), 44, Float.NaN));
        RoverWire.State s = new RoverWire.State();
        g.fill(s);
        assertTrue(s.has(RoverWire.FLAG_GIMBAL));
        assertEquals(2870, s.gimbalYawCd, 1);
        assertEquals(-1770, s.gimbalPitchCd, 1);
        assertEquals(0, s.zoomX10);
        // an upright mount, near identity
        port.deliver(attitude(quat(0.2, -1.0, 0.5), 44, Float.NaN));
        assertEquals(50, g.getYawCd(), 1);
        assertEquals(-100, g.getPitchCd(), 1);
        // vehicle frame even with yaw lock set beside it
        port.deliver(attitude(quat(0, 0, 60), 44 | GIMBAL_DEVICE_FLAGS.GIMBAL_DEVICE_FLAGS_YAW_LOCK, Float.NaN));
        assertEquals(6000, g.getYawCd(), 1);
    }

    @Test
    void attitudeGoesStaleAfter2s() {
        GimbalControl g = make();
        port.deliver(attitude(quat(0, 5, 20), 44, Float.NaN));
        RoverWire.State s = new RoverWire.State();
        s.flags = RoverWire.FLAG_CAMERA; // the video side's
        g.fill(s);
        assertTrue(s.has(RoverWire.FLAG_GIMBAL));
        now.addAndGet(GimbalControl.ATTITUDE_STALE_MS + 1);
        assertFalse(g.hasGimbal());
        g.fill(s);
        assertFalse(s.has(RoverWire.FLAG_GIMBAL));
        assertTrue(s.has(RoverWire.FLAG_CAMERA), "never cleared here");
        assertEquals(0, s.gimbalYawCd);
    }

    @Test
    void earthFrameYawTurnedAgainstTheNose() {
        GimbalControl g = make();
        port.deliver(attitude(quat(0, 0, 100), GIMBAL_DEVICE_FLAGS.GIMBAL_DEVICE_FLAGS_YAW_IN_EARTH_FRAME, (float) Math.toRadians(30)));
        assertTrue(g.isYawKnown());
        assertEquals(7000, g.getYawCd(), 1);
        // across the wrap: earth -170, rover heading +170 -> 20 to the right
        port.deliver(attitude(quat(0, 0, -170), GIMBAL_DEVICE_FLAGS.GIMBAL_DEVICE_FLAGS_YAW_IN_EARTH_FRAME, (float) Math.toRadians(170)));
        assertEquals(2000, g.getYawCd(), 1);
        // old style (yaw lock, neither frame flag): delta_yaw ignored, no heading -> unknown
        port.deliver(attitude(quat(0, 0, 100), GIMBAL_DEVICE_FLAGS.GIMBAL_DEVICE_FLAGS_YAW_LOCK, (float) Math.toRadians(30)));
        assertFalse(g.isYawKnown());
        assertEquals(0, g.getYawCd());
    }

    @Test
    void earthFrameYawWithTheRoversHeading() {
        opt.vehicleHeadingCd = () -> 9000;
        GimbalControl g = make();
        port.deliver(attitude(quat(0, 0, 100), GIMBAL_DEVICE_FLAGS.GIMBAL_DEVICE_FLAGS_YAW_LOCK, Float.NaN));
        assertTrue(g.isYawKnown());
        assertEquals(1000, g.getYawCd(), 1);
        port.deliver(attitude(quat(0, 0, 100), GIMBAL_DEVICE_FLAGS.GIMBAL_DEVICE_FLAGS_YAW_IN_EARTH_FRAME, Float.NaN));
        assertEquals(1000, g.getYawCd(), 1, "NaN delta_yaw: the heading instead");
    }

    @Test
    void straightDownKeepsTheLastYaw() {
        GimbalControl g = make();
        port.deliver(attitude(quat(180, -30, 155), 44, Float.NaN));
        assertEquals(2500, g.getYawCd(), 1);
        port.deliver(attitude(quat(180, -90, 0), 44, Float.NaN));
        assertEquals(-9000, g.getPitchCd(), 2);
        assertEquals(2500, g.getYawCd(), 1);
        assertTrue(g.isYawKnown());
    }

    @Test
    void yawWrap() {
        assertEquals(17999, GimbalControl.wrapCd(17999));
        assertEquals(-18000, GimbalControl.wrapCd(18000));
        assertEquals(17999, GimbalControl.wrapCd(-18001));
        assertEquals(5, GimbalControl.wrapCd(36005));
        assertEquals(-17900, GimbalControl.wrapCd(18100));
        assertEquals(0, GimbalControl.wrapCd(-36000));
    }
}
