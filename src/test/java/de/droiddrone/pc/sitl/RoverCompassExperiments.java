package de.droiddrone.pc.sitl;

import com.MAVLink.common.msg_attitude;
import com.MAVLink.common.msg_global_position_int;
import de.droiddrone.pc.sitl.RoverSitlExperiments.Run;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static de.droiddrone.pc.sitl.RoverSitlExperiments.PIXHAWK;
import static de.droiddrone.pc.sitl.RoverSitlExperiments.with;

/**
 * Round 2 (2026-12-02): the real rover's compass. It says "PreArm: Compass not calibrated" (COMPASS_OFS_X/Y/Z all 0,
 * one external compass), indoors with a disturbed field and no GPS fix. Reproduced here: SITL's three compasses cut to
 * the first one (COMPASS_USE2 / COMPASS_USE3 0) and its offsets zeroed (COMPASS_OFS_X/Y/Z 0); "disturbed" = SITL's
 * magnetometer given a large error of its own (SIM_MAG1_OFS_*). Logs in %LOCALAPPDATA%\DraupneRover\sitl\results\m*.log;
 * docs/rover/SITL-FINDINGS.md section "Compass". gradlew roverSitl --tests '*RoverCompassExperiments*'.
 */
@Tag("roversitl")
class RoverCompassExperiments {
    /** One compass, never calibrated (offsets 0), as the real rover. */
    static final List<String> UNCALIBRATED = with(PIXHAWK, "COMPASS_USE2 0", "COMPASS_USE3 0",
            "COMPASS_OFS_X 0", "COMPASS_OFS_Y 0", "COMPASS_OFS_Z 0");
    /** ... and a field far off (the sensor's own error ~1.5 G, as near steel indoors). */
    static final List<String> DISTURBED = with(UNCALIBRATED, "SIM_MAG1_OFS_X 300", "SIM_MAG1_OFS_Y -400", "SIM_MAG1_OFS_Z 1500");
    static final String NO_GPS = "SIM_GPS1_ENABLE 0";

    /**
     * SITL sets its own COMPASS_OFS defaults (= its simulated sensor's error, SIM_MAG1_OFS) after the defaults file, so
     * "uncalibrated" must be written as stored values: right after boot, before the EKF aligns its yaw (~5 s).
     */
    static void uncalibrate(Run r, boolean disturbed) throws Exception {
        r.set("COMPASS_USE2", 0);
        r.set("COMPASS_USE3", 0);
        if (disturbed) {
            r.set("SIM_MAG1_OFS_X", 300);
            r.set("SIM_MAG1_OFS_Y", -400);
            r.set("SIM_MAG1_OFS_Z", 1500);
        }
        r.set("COMPASS_OFS_X", 0);
        r.set("COMPASS_OFS_Y", 0);
        r.set("COMPASS_OFS_Z", 0);
    }

    @BeforeEach
    void need() {
        Assumptions.assumeTrue(RoverSitl.installed(), "ArduRover SITL not installed");
    }

    /** Each run's heading as the rover reports it (ATTITUDE yaw, GLOBAL_POSITION_INT hdg). */
    static final java.util.Map<Run, String[]> HEADINGS = new java.util.concurrent.ConcurrentHashMap<>();

    static String h(Run r) {
        String[] v = HEADINGS.getOrDefault(r, new String[]{"?", "?"});
        return "ATTITUDE yaw " + v[0] + " | GLOBAL_POSITION_INT hdg " + v[1];
    }

    static void watchHeading(Run r) throws Exception {
        String[] v = {"?", "?"};
        HEADINGS.put(r, v);
        r.fc.onPacket(p -> {
            if (p.msgid == msg_attitude.MAVLINK_MSG_ID_ATTITUDE) {
                double y = Math.toDegrees(new msg_attitude(p).yaw);
                v[0] = String.format("%.1f", (y + 360) % 360);
            } else if (p.msgid == msg_global_position_int.MAVLINK_MSG_ID_GLOBAL_POSITION_INT) {
                int hd = new msg_global_position_int(p).hdg;
                v[1] = hd == 65535 ? "unknown" : String.format("%.1f", hd / 100.0);
            }
        });
        r.fc.stream(30, 5);
        r.fc.stream(33, 5);
    }

    /** Arms (MANUAL, Pi at 1500/1500), drives 3 s at 1650, HOLD, disarms; logs each step. */
    static void armAndDrive(Run r) throws Exception {
        r.pi.steer = 1500;
        r.pi.throttle = 1500;
        r.mode(0);
        r.sleep(300);
        int a = r.arm(true);
        r.sleep(800);
        r.w.log("arm in MANUAL -> " + a + ", armed " + r.fc.armedFlag() + ", heading: " + h(r));
        if (!r.fc.armedFlag()) return;
        r.pi.throttle = 1650;
        r.pi.steer = 1650;
        r.sleep(4000);
        r.w.log("drove 4 s at 1650, steering 1650: " + r.w.outputs(2) + " speed " + r.w.speed + " mode " + r.w.mode + ", heading: " + h(r));
        r.mode(4);
        r.sleep(1500);
        r.w.log("HOLD: mode " + r.w.mode + " " + r.w.outputs(2) + " speed " + r.w.speed);
        r.pi.throttle = 1500;
        r.pi.steer = 1500;
        r.arm(false);
    }

    /** 1. Reproduce "Compass not calibrated", skip only the compass check (ARMING_SKIPCHK 4), the others still work. */
    @Test
    void m1_notCalibratedSkip() throws Exception {
        try (Run r = new Run("m1-compass-not-calibrated-skip", with(UNCALIBRATED, NO_GPS))) {
            uncalibrate(r, false);
            watchHeading(r);
            r.pi.revive();
            r.sleep(25_000);
            r.prearm();
            r.mode(0);
            r.arm(true);
            r.set("ARMING_SKIPCHK", 4);
            r.sleep(1500);
            r.prearm();
            armAndDrive(r);
            r.sleep(1000);
            r.w.log("other checks still on: throttle 1650 held, arm");
            r.mode(0);
            r.pi.throttle = 1650;
            r.sleep(400);
            r.arm(true);
            r.pi.throttle = 1500;
            r.pi.steer = 1800;
            r.sleep(400);
            r.w.log("steering 1800 held, arm");
            r.arm(true);
            r.pi.steer = 1500;
            r.pi.die();
            r.sleep(3000);
            r.w.log("Pi silent 3 s, arm (RC failsafe)");
            r.arm(true);
            r.pi.revive();
            r.sleep(1000);
            r.w.log("ARMING_SKIPCHK read back " + r.fc.readParam("ARMING_SKIPCHK", 2000));
        }
    }

    /** 2a. Compass skipped, COMPASS_USE 1, a disturbed and uncalibrated compass, no GPS: anything else in the way? */
    @Test
    void m2_disturbedNoGps() throws Exception {
        try (Run r = new Run("m2-disturbed-no-gps-skip4", with(DISTURBED, NO_GPS, "ARMING_SKIPCHK 4"))) {
            uncalibrate(r, true);
            watchHeading(r);
            r.pi.revive();
            r.sleep(25_000);
            r.prearm();
            armAndDrive(r);
            r.prearm();
        }
    }

    /** 2b. The same outdoors: GPS on. */
    @Test
    void m3_disturbedGps() throws Exception {
        try (Run r = new Run("m3-disturbed-gps-skip4", with(DISTURBED, "ARMING_SKIPCHK 4"))) {
            uncalibrate(r, true);
            watchHeading(r);
            r.pi.revive();
            r.sitl.awaitReady(90_000);
            r.sleep(15_000);
            r.w.log("GPS fix " + r.fc.gpsFix() + ", heading: " + h(r));
            r.prearm();
            armAndDrive(r);
            r.sleep(2000);
            r.w.log("after the drive, heading: " + h(r));
            r.prearm();
            r.w.log("with ARMING_SKIPCHK 0 now:");
            r.set("ARMING_SKIPCHK", 0);
            r.sleep(1500);
            r.prearm();
        }
    }

    /** 2c. Outdoors, GPS on, uncalibrated but not disturbed (offsets 0, the sensor's own error small). */
    @Test
    void m3b_uncalibratedGps() throws Exception {
        try (Run r = new Run("m3b-uncalibrated-gps-skip4", with(UNCALIBRATED, "ARMING_SKIPCHK 4"))) {
            uncalibrate(r, false);
            watchHeading(r);
            r.pi.revive();
            r.sitl.awaitReady(90_000);
            r.sleep(15_000);
            r.prearm();
            armAndDrive(r);
        }
    }

    /** 3. The compass off (COMPASS_USE 0), EK3_SRC1_YAW 1 (compass) or 8 (GSF), with and without GPS. */
    static void compassOff(String name, List<String> defaults, boolean gps) throws Exception {
        compassOff(name, defaults, gps, 0);
    }

    static void compassOff(String name, List<String> defaults, boolean gps, int headingDeg) throws Exception {
        try (Run r = new Run(name, defaults, List.of(), java.util.Map.of(), headingDeg)) {
            r.w.log("the rover stands facing " + headingDeg + " deg true");
            uncalibrate(r, true);
            watchHeading(r);
            r.pi.revive();
            if (gps) r.sitl.awaitReady(90_000);
            r.sleep(gps ? 15_000 : 25_000);
            r.w.log("before moving, heading: " + h(r) + ", GPS fix " + r.fc.gpsFix());
            r.prearm();
            armAndDrive(r);
            r.sleep(2000);
            r.w.log("after the drive, heading: " + h(r));
            r.prearm();
        }
    }

    @Test
    void m4_compassOffYaw1NoGps() throws Exception {
        compassOff("m4-compass-use-0-yaw-1-no-gps", with(DISTURBED, NO_GPS, "COMPASS_USE 0"), false);
    }

    @Test
    void m5_compassOffYaw1Gps() throws Exception {
        compassOff("m5-compass-use-0-yaw-1-gps", with(DISTURBED, "COMPASS_USE 0"), true);
    }

    @Test
    void m4h_compassOffNoGpsFacing120() throws Exception {
        compassOff("m4h-compass-use-0-no-gps-facing-120", with(DISTURBED, NO_GPS, "COMPASS_USE 0"), false, 120);
    }

    @Test
    void m5h_compassOffGpsFacing120() throws Exception {
        compassOff("m5h-compass-use-0-gps-facing-120", with(DISTURBED, "COMPASS_USE 0"), true, 120);
    }

    @Test
    void m3h_disturbedSkip4GpsFacing120() throws Exception {
        compassOff("m3h-compass-use-1-skip-4-disturbed-gps-facing-120", with(DISTURBED, "ARMING_SKIPCHK 4"), true, 120);
    }

    @Test
    void m6_compassOffYaw8NoGps() throws Exception {
        compassOff("m6-compass-use-0-yaw-8-no-gps", with(DISTURBED, NO_GPS, "COMPASS_USE 0", "EK3_SRC1_YAW 8"), false);
    }

    @Test
    void m7_compassOffYaw8Gps() throws Exception {
        compassOff("m7-compass-use-0-yaw-8-gps", with(DISTURBED, "COMPASS_USE 0", "EK3_SRC1_YAW 8"), true);
    }

    /** 4. "Gyros inconsistent" after the simple accelerometer calibration (PREFLIGHT_CALIBRATION param5 = 4). */
    @Test
    void m8_gyrosAfterSimpleAccelCal() throws Exception {
        try (Run r = new Run("m8-gyros-after-simple-accel-cal", with(PIXHAWK, NO_GPS))) {
            r.pi.revive();
            r.w.log("pre-arm passes before: " + r.sitl.awaitPreArm(90_000));
            r.w.mark();
            int c = r.fc.command(241, 0, 0, 0, 0, 4, 0, 0, 10_000);
            r.w.log("PREFLIGHT_CALIBRATION p5=4 -> " + c);
            long firstOk = -1;
            for (int i = 0; i < 60; i++) {
                r.fc.command(401, 0, 0, 0, 0, 0, 0, 0, 1000);
                r.sleep(1000);
                if (r.fc.preArmOk() && firstOk < 0) {
                    firstOk = r.w.since();
                    r.w.log("pre-arm bit OK again");
                }
                if (firstOk >= 0 && r.w.since() - firstOk > 5000) break;
            }
            r.mode(0);
            r.arm(true);
            r.arm(false);
        }
    }

    /** 5. MAV_CMD_FIXED_MAG_CAL_YAW (42006): the large-vehicle compass calibration from a known heading. */
    @Test
    void m9_fixedMagCalYaw() throws Exception {
        try (Run r = new Run("m9-fixed-mag-cal-yaw", UNCALIBRATED)) {
            uncalibrate(r, false);
            watchHeading(r);
            r.pi.revive();
            r.sitl.awaitReady(90_000);
            r.sleep(10_000);
            r.w.log("the simulated rover faces north (SITL --home heading 0); its sensor error SIM_MAG1_OFS = 5 13 -18 (SITL's own)");
            r.prearm();
            ofs(r);
            int a = r.fc.command(42006, 0, 0, 0, 0, 0, 0, 0, 5000);
            r.w.log("FIXED_MAG_CAL_YAW yaw 0, mask 0, lat/lon 0 (= use the GPS) -> " + a);
            r.sleep(1000);
            ofs(r);
            r.prearm();
            r.mode(0);
            r.arm(true);
            r.arm(false);
            r.sleep(3000);
            r.w.log("heading now: " + h(r));
            // a wrong heading given: 90 deg off
            int b = r.fc.command(42006, 90, 0, 0, 0, 0, 0, 0, 5000);
            r.w.log("FIXED_MAG_CAL_YAW yaw 90 (wrong by 90) -> " + b);
            r.sleep(1000);
            ofs(r);
            r.sleep(5000);
            r.w.log("heading after the wrong one: " + h(r));
            r.prearm();
            // right again, with the place given instead of the GPS
            int c = r.fc.command(42006, 0, 0, (float) RoverSitl.LAT, (float) RoverSitl.LON, 0, 0, 0, 5000);
            r.w.log("FIXED_MAG_CAL_YAW yaw 0, lat/lon given -> " + c);
            r.sleep(1000);
            ofs(r);
            r.sleep(5000);
            r.w.log("heading: " + h(r));
        }
    }

    /** 5b. The same with no GPS (place given / not given) and with a disturbed field (offsets beyond COMPASS_OFFS_MAX). */
    @Test
    void m10_fixedMagCalYawNoGpsAndDisturbed() throws Exception {
        try (Run r = new Run("m10-fixed-mag-cal-yaw-no-gps-disturbed", with(DISTURBED, NO_GPS))) {
            uncalibrate(r, true);
            r.pi.revive();
            r.sleep(25_000);
            int a = r.fc.command(42006, 0, 0, 0, 0, 0, 0, 0, 5000);
            r.w.log("no GPS, FIXED_MAG_CAL_YAW yaw 0, lat/lon 0 -> " + a);
            int b = r.fc.command(42006, 0, 0, (float) RoverSitl.LAT, (float) RoverSitl.LON, 0, 0, 0, 5000);
            r.w.log("no GPS, FIXED_MAG_CAL_YAW yaw 0, lat/lon given -> " + b);
            r.sleep(1000);
            ofs(r);
            r.prearm();
            r.mode(0);
            r.arm(true);
            r.arm(false);
        }
    }

    /** 5c. The morning's order: with COMPASS_USE 0 the fixed-yaw calibration skips the compass; COMPASS_USE 1 first. */
    @Test
    void m11_fixedYawWithCompassOff() throws Exception {
        try (Run r = new Run("m11-fixed-yaw-compass-use-0", with(UNCALIBRATED, "COMPASS_USE 0"), List.of(), java.util.Map.of(), 120)) {
            uncalibrate(r, false);
            watchHeading(r);
            r.pi.revive();
            r.sitl.awaitReady(90_000);
            r.sleep(8000);
            r.w.log("facing 120 deg true; COMPASS_USE " + r.fc.readParam("COMPASS_USE", 2000) + ", heading " + h(r));
            int a = r.fc.command(42006, 120, 0, 0, 0, 0, 0, 0, 5000);
            r.w.log("FIXED_MAG_CAL_YAW 120 with COMPASS_USE 0 -> " + a);
            r.sleep(1000);
            ofs(r);
            r.set("COMPASS_USE", 1);
            r.sleep(1000);
            r.prearm();
            int b = r.fc.command(42006, 120, 0, 0, 0, 0, 0, 0, 5000);
            r.w.log("FIXED_MAG_CAL_YAW 120 with COMPASS_USE 1 -> " + b);
            r.sleep(1000);
            ofs(r);
            r.sleep(8000);
            r.prearm();
            r.w.log("heading 8 s later: " + h(r));
            r.mode(0);
            r.arm(true);
            r.arm(false);
        }
    }

    static void ofs(Run r) throws Exception {
        r.w.log(String.format("COMPASS_OFS_X/Y/Z = %.1f %.1f %.1f, COMPASS_OFFS_MAX %.0f", r.fc.readParam("COMPASS_OFS_X", 2000),
                r.fc.readParam("COMPASS_OFS_Y", 2000), r.fc.readParam("COMPASS_OFS_Z", 2000), r.fc.readParam("COMPASS_OFFS_MAX", 2000)));
    }
}
