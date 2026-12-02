package de.droiddrone.pc.sitl;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_mission_ack;
import com.MAVLink.common.msg_mission_count;
import com.MAVLink.common.msg_mission_item_int;
import com.MAVLink.common.msg_mission_request;
import com.MAVLink.common.msg_mission_request_int;
import com.MAVLink.common.msg_mission_request_list;
import com.MAVLink.common.msg_set_position_target_global_int;
import de.droiddrone.common.MissionItem;
import de.droiddrone.common.MissionUpload;
import de.droiddrone.pc.setup.ardu.MavSession;
import de.droiddrone.rover.RoverRules;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * What ArduRover 4.7.3 honours as the speed of the modes it drives itself in (GUIDED, AUTO, RTL, SMART_RTL) and in
 * SPEED (ACRO): WP_SPEED, RTL_SPEED, DO_CHANGE_SPEED before and after the mode change, DO_REPOSITION's speed, SPEED_MAX.
 * Measurements, few asserts; logs in %LOCALAPPDATA%\DraupneRover\sitl\results\s*.log. Instances 40 and 41 only.
 * gradlew roverSitl --tests '*RoverSpeedExperiments*' (tag roversitl, never in the normal suite). Real time.
 */
@Tag("roversitl")
class RoverSpeedExperiments {
    static final Path RESULTS = RoverSitlExperiments.RESULTS;
    static final double NORTH_M = 1 / 111_320.0, EAST_M = 1 / (111_320.0 * Math.cos(Math.toRadians(RoverSitl.LAT)));

    /** Instances this class has given out and not yet closed (two runs side by side must not pick the same one). */
    private static final java.util.Set<Integer> CLAIMED = new java.util.HashSet<>();

    /** Instance 40 or 41, waiting up to 10 minutes for one to come free (runs side by side take turns). */
    static int instance() throws InterruptedException {
        long end = System.currentTimeMillis() + 600_000;
        while (true) {
            synchronized (RoverSpeedExperiments.class) {
                for (int n = 40; n <= 41; n++) {
                    if (!CLAIMED.contains(n) && !RoverSitl.portTaken(RoverSitl.consolePort(n))) {
                        CLAIMED.add(n);
                        return n;
                    }
                }
            }
            if (System.currentTimeMillis() > end) throw new IllegalStateException("instances 40 - 41 both busy");
            Thread.sleep(1000);
        }
    }

    static synchronized void release(int n) {
        CLAIMED.remove(n);
    }

    @BeforeEach
    void need() {
        Assumptions.assumeTrue(RoverSitl.installed(), "ArduRover SITL not installed");
    }

    /** One simulator on instance 40 or 41, its watcher and the stand-in Pi (heartbeat + neutral overrides). */
    static final class Run implements AutoCloseable {
        final RoverSitl sitl;
        final MavSession fc;
        final RoverWatch w;
        final RoverPi pi;

        Run(String name, List<String> defaults) throws Exception {
            this(name, defaults, java.util.Map.of());
        }

        /** With Lua scripts on the simulated board (name -> source). */
        Run(String name, List<String> defaults, java.util.Map<String, String> lua) throws Exception {
            int n = instance();
            try {
                sitl = RoverSitl.start(n, defaults, 1.0, List.of(), lua);
            } catch (Exception e) {
                release(n);
                throw e;
            }
            fc = sitl.fc;
            w = new RoverWatch(fc, RESULTS.resolve(name + ".log"));
            w.log("started " + name + ": instance " + sitl.instance + ", defaults " + defaults);
            pi = new RoverPi(fc);
            fc.stream(0, 10);
            fc.stream(74, 10);
            fc.stream(36, 10);
            fc.stream(1, 2);
            fc.stream(33, 5);
        }

        int mode(int m) throws Exception {
            int r = fc.command(176, 1, m, 0, 0, 0, 0, 0, 2000);
            w.log("DO_SET_MODE " + RoverRules.modeName(m) + " -> " + r);
            return r;
        }

        int speed(float ms) throws Exception {
            int r = fc.command(178, 1, ms, -1, 0, 0, 0, 0, 2000);
            w.log("DO_CHANGE_SPEED " + ms + " m/s -> " + r);
            return r;
        }

        float param(String name) throws Exception {
            float v = fc.readParam(name, 2000);
            w.log("param " + name + " = " + v);
            return v;
        }

        void set(String name, float v) throws Exception {
            w.log("set " + name + " " + v + " -> " + fc.setParam(name, v, 3000));
        }

        void armManual() throws Exception {
            sitl.awaitReady(90_000);
            pi.steer = 1500;
            pi.throttle = 1500;
            Thread.sleep(1500);
            mode(RoverRules.MODE_MANUAL);
            long end = System.currentTimeMillis() + 60_000;
            while (!fc.armedFlag() && System.currentTimeMillis() < end) {
                if (fc.command(400, 1, 0, 0, 0, 0, 0, 0, 3000) == 0) break;
                Thread.sleep(2000);
            }
            w.await(fc::armedFlag, 2000);
            w.log("armed " + fc.armedFlag());
        }

        /** The highest ground speed seen in [skipMs, ms) from now, m/s. */
        double maxSpeed(long ms, long skipMs) throws InterruptedException {
            long t0 = System.currentTimeMillis();
            double max = 0;
            while (System.currentTimeMillis() - t0 < ms) {
                if (System.currentTimeMillis() - t0 >= skipMs) max = Math.max(max, w.speed);
                Thread.sleep(50);
            }
            return max;
        }

        void phase(String what, long ms, long skipMs) throws InterruptedException {
            double m = maxSpeed(ms, skipMs);
            w.log(String.format("RESULT %s: max ground speed %.2f m/s (%.1f km/h) over %d..%d ms", what, m, m * 3.6, skipMs, ms));
        }

        void stop() throws Exception {
            mode(RoverRules.MODE_HOLD);
            w.await(() -> w.speed < 0.2, 15_000);
        }

        void target(double northM, double eastM) throws Exception {
            double[] p = fc.position();
            int lat = (int) Math.round((p[0] + northM * NORTH_M) * 1e7), lon = (int) Math.round((p[1] + eastM * EAST_M) * 1e7);
            fc.send(new msg_set_position_target_global_int(0, lat, lon, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xFF8, (short) fc.fcSysId(), (short) 1,
                    (short) 6, MavSession.GCS_SYSID, MavSession.GCS_COMPID, true).pack());
            w.log("guided target " + northM + " m north, " + eastM + " m east");
        }

        int reposition(float speed, double northM, double eastM) throws Exception {
            double[] p = fc.position();
            int lat = (int) Math.round((p[0] + northM * NORTH_M) * 1e7), lon = (int) Math.round((p[1] + eastM * EAST_M) * 1e7);
            int r = fc.commandInt(192, speed, 1, lat, lon, 0, 6, 2000);
            w.log("DO_REPOSITION speed " + speed + " -> " + r);
            return r;
        }

        /** A route: home, then waypoints given as {north m, east m} from here, then items as they are. */
        boolean upload(List<MissionItem> items) throws Exception {
            MissionUpload[] u = new MissionUpload[1];
            Consumer<MAVLinkPacket> l = p -> {
                long now = System.currentTimeMillis();
                MissionUpload up = u[0];
                if (up == null) return;
                switch (p.msgid) {
                    case msg_mission_request_int.MAVLINK_MSG_ID_MISSION_REQUEST_INT -> up.onRequest(new msg_mission_request_int(p).seq, now);
                    case msg_mission_request.MAVLINK_MSG_ID_MISSION_REQUEST -> up.onRequest(new msg_mission_request(p).seq, now);
                    case msg_mission_ack.MAVLINK_MSG_ID_MISSION_ACK -> up.onAck(new msg_mission_ack(p).type, now);
                    case msg_mission_count.MAVLINK_MSG_ID_MISSION_COUNT -> up.onCount(new msg_mission_count(p).count, now);
                    case msg_mission_item_int.MAVLINK_MSG_ID_MISSION_ITEM_INT -> {
                        msg_mission_item_int m = new msg_mission_item_int(p);
                        up.onItem(new MissionItem(m.seq, m.frame, m.command, m.autocontinue != 0, m.param1, m.param2, m.param3, m.param4,
                                m.x, m.y, m.z), now);
                    }
                    default -> {
                    }
                }
            };
            fc.onPacket(l);
            short t = (short) fc.fcSysId();
            u[0] = new MissionUpload(items, new MissionUpload.Link() {
                void out(MAVLinkPacket p) {
                    try {
                        fc.send(p);
                    } catch (Exception ignored) {
                        // a retry
                    }
                }

                @Override
                public void sendCount(int count) {
                    out(new msg_mission_count(count, t, (short) 1, (short) 0, 0L, MavSession.GCS_SYSID, MavSession.GCS_COMPID, true).pack());
                }

                @Override
                public void sendItem(MissionItem m) {
                    out(new msg_mission_item_int(m.param1, m.param2, m.param3, m.param4, m.x, m.y, m.z, m.seq, m.command, t, (short) 1,
                            (short) m.frame, (short) 0, (short) (m.autocontinue ? 1 : 0), (short) 0, MavSession.GCS_SYSID, MavSession.GCS_COMPID, true).pack());
                }

                @Override
                public void sendRequestList() {
                    out(new msg_mission_request_list(t, (short) 1, (short) 0, MavSession.GCS_SYSID, MavSession.GCS_COMPID, true).pack());
                }

                @Override
                public void sendRequest(int seq) {
                    out(new msg_mission_request_int(seq, t, (short) 1, (short) 0, MavSession.GCS_SYSID, MavSession.GCS_COMPID, true).pack());
                }

                @Override
                public void sendAck(int type) {
                    out(new msg_mission_ack(t, (short) 1, (short) type, (short) 0, 0L, MavSession.GCS_SYSID, MavSession.GCS_COMPID, true).pack());
                }
            });
            u[0].start(System.currentTimeMillis());
            long end = System.currentTimeMillis() + 15_000;
            while (!u[0].done() && !u[0].failed() && System.currentTimeMillis() < end) {
                u[0].tick(System.currentTimeMillis());
                Thread.sleep(50);
            }
            fc.removePacketListener(l);
            w.log("route of " + items.size() + " items: " + (u[0].done() ? "uploaded" : "FAILED " + u[0].reason()));
            return u[0].done();
        }

        List<MissionItem> route(double[][] northEast, MissionItem... more) {
            double[] p = fc.position();
            List<MissionItem> items = new ArrayList<>();
            items.add(MissionItem.at(0, MissionItem.NAV_WAYPOINT, p[0], p[1], 0));
            for (MissionItem m : more) items.add(m.withSeq(items.size()));
            for (double[] ne : northEast) {
                items.add(new MissionItem(items.size(), 3, MissionItem.NAV_WAYPOINT, true, 0, 0, 0, 0,
                        (int) Math.round((p[0] + ne[0] * NORTH_M) * 1e7), (int) Math.round((p[1] + ne[1] * EAST_M) * 1e7), 0));
            }
            return items;
        }

        @Override
        public void close() {
            pi.close();
            sitl.close();
            release(sitl.instance);
        }
    }

    /**
     * s1: GUIDED and AUTO with WP_SPEED 4 m/s: the speed they drive at; DO_CHANGE_SPEED 1 m/s after the change into the
     * mode, before it (in HOLD), and whether it outlives a mode change; DO_REPOSITION's own speed.
     */
    @Test
    void s1_guidedAndAuto() throws Exception {
        try (Run r = new Run("s1-guided-auto-speed", RoverSitlExperiments.RECOMMENDED)) {
            for (String p : List.of("WP_SPEED", "RTL_SPEED", "CRUISE_SPEED", "CRUISE_THROTTLE", "SPEED_MAX", "WP_ACCEL", "ATC_ACCEL_MAX",
                    "MIS_RESTART", "SRTL_POINTS", "SRTL_ACCURACY")) {
                r.param(p);
            }
            r.set("WP_SPEED", 4);
            r.armManual();
            // GUIDED, no speed asked: WP_SPEED
            r.mode(RoverRules.MODE_GUIDED);
            r.target(400, 0);
            r.phase("GUIDED, WP_SPEED 4, nothing else", 12_000, 6_000);
            r.speed(1.0f);
            r.phase("GUIDED after DO_CHANGE_SPEED 1.0 in it", 10_000, 4_000);
            r.target(-400, 0);
            r.phase("GUIDED, a new target after DO_CHANGE_SPEED 1.0", 10_000, 4_000);
            r.stop();
            r.mode(RoverRules.MODE_GUIDED);
            r.target(400, 0);
            r.phase("GUIDED entered again after HOLD (DO_CHANGE_SPEED 1.0 before)", 10_000, 5_000);
            r.stop();
            r.speed(1.0f);
            r.mode(RoverRules.MODE_GUIDED);
            r.target(-400, 0);
            r.phase("GUIDED entered after DO_CHANGE_SPEED 1.0 in HOLD", 10_000, 5_000);
            r.stop();
            r.mode(RoverRules.MODE_GUIDED);
            r.reposition(1.0f, 400, 0);
            r.phase("GUIDED by DO_REPOSITION at 1.0", 10_000, 5_000);
            r.stop();
            // AUTO
            r.upload(r.route(new double[][]{{300, 0}, {300, 300}, {0, 300}, {0, 0}}));
            r.mode(RoverRules.MODE_AUTO);
            r.phase("AUTO, WP_SPEED 4, nothing else", 12_000, 6_000);
            r.speed(1.0f);
            r.phase("AUTO after DO_CHANGE_SPEED 1.0 in it", 10_000, 4_000);
            r.stop();
            r.mode(RoverRules.MODE_AUTO);
            r.phase("AUTO entered again after HOLD", 10_000, 5_000);
            r.stop();
            r.speed(1.0f);
            r.mode(RoverRules.MODE_AUTO);
            r.phase("AUTO entered after DO_CHANGE_SPEED 1.0 in HOLD", 10_000, 5_000);
            r.stop();
            // a route's own DO_CHANGE_SPEED 3.0 after a DO_CHANGE_SPEED 1.0 command
            r.upload(r.route(new double[][]{{300, 0}, {300, 300}}, new MissionItem(0, 2, 178, true, 1, 3.0f, -1, 0, 0, 0, 0)));
            r.mode(RoverRules.MODE_AUTO);
            r.speed(1.0f);
            r.phase("AUTO, route item DO_CHANGE_SPEED 3.0 first, then a command 1.0", 10_000, 4_000);
            r.stop();
            // WP_SPEED itself
            r.set("WP_SPEED", 1.0f);
            r.mode(RoverRules.MODE_AUTO);
            r.phase("AUTO with WP_SPEED 1.0 (the route's item 3.0 runs first? MIS_RESTART decides)", 10_000, 5_000);
            r.stop();
            r.mode(RoverRules.MODE_GUIDED);
            r.target(400, 0);
            r.phase("GUIDED with WP_SPEED 1.0", 10_000, 5_000);
            r.stop();
        }
    }

    /** s2: RTL and SMART_RTL after a drive away: RTL_SPEED, WP_SPEED, DO_CHANGE_SPEED in them. */
    @Test
    void s2_rtlAndSmartRtl() throws Exception {
        try (Run r = new Run("s2-rtl-smartrtl-speed", RoverSitlExperiments.RECOMMENDED)) {
            r.set("WP_SPEED", 4);
            r.armManual();
            // away along a bent path (GUIDED, recorded by SmartRTL)
            r.mode(RoverRules.MODE_GUIDED);
            r.target(120, 0);
            r.w.await(() -> false, 32_000);
            r.target(120, 80);
            r.w.await(() -> false, 25_000);
            r.stop();
            r.mode(RoverRules.MODE_RTL);
            r.phase("RTL, RTL_SPEED 0, WP_SPEED 4", 10_000, 5_000);
            r.speed(1.0f);
            r.phase("RTL after DO_CHANGE_SPEED 1.0 in it", 8_000, 4_000);
            r.stop();
            r.set("RTL_SPEED", 1.5f);
            r.mode(RoverRules.MODE_RTL);
            r.phase("RTL, RTL_SPEED 1.5", 8_000, 4_000);
            r.stop();
            r.set("RTL_SPEED", 0);
            r.mode(RoverRules.MODE_SMART_RTL);
            r.phase("SMART_RTL, RTL_SPEED 0, WP_SPEED 4", 10_000, 5_000);
            r.speed(1.0f);
            r.phase("SMART_RTL after DO_CHANGE_SPEED 1.0 in it", 8_000, 4_000);
            r.stop();
            r.set("RTL_SPEED", 1.5f);
            r.mode(RoverRules.MODE_SMART_RTL);
            r.phase("SMART_RTL, RTL_SPEED 1.5", 8_000, 4_000);
            r.stop();
            r.set("RTL_SPEED", 0);
            r.set("WP_SPEED", 1.0f);
            r.mode(RoverRules.MODE_SMART_RTL);
            r.phase("SMART_RTL, WP_SPEED 1.0", 8_000, 4_000);
            r.stop();
            r.mode(RoverRules.MODE_RTL);
            r.phase("RTL, WP_SPEED 1.0", 8_000, 4_000);
            r.stop();
        }
    }
    /** The speed's profile over ms: printed every 0.5 s with its max and the mean of the last 5 s. */
    static double profile(Run r, String what, long ms) throws InterruptedException {
        long t0 = System.currentTimeMillis(), next = t0;
        double max = 0, sum = 0;
        int n = 0;
        StringBuilder b = new StringBuilder();
        while (System.currentTimeMillis() - t0 < ms) {
            double v = r.w.speed;
            max = Math.max(max, v);
            if (System.currentTimeMillis() - t0 >= ms - 5000) {
                sum += v;
                n++;
            }
            if (System.currentTimeMillis() >= next) {
                b.append(String.format(" %.2f", v));
                next += 500;
            }
            Thread.sleep(50);
        }
        r.w.log(String.format("RESULT %s: max %.2f m/s (%.1f km/h), last 5 s %.2f | %s", what, max, max * 3.6, n == 0 ? 0 : sum / n, b));
        return max;
    }

    /**
     * s3: a route BACKWARDS (DO_SET_REVERSE 1) at WP_SPEED = the self-driving speed of 6 km/h (RoverDrive.CRUISE_SHARE):
     * reverse overshoots more than forwards. -Dshare=0.85 for the old share.
     */
    @Test
    void s3_reverseRoute() throws Exception {
        double share = Double.parseDouble(System.getProperty("share", String.valueOf(de.droiddrone.rover.pi.RoverDrive.CRUISE_SHARE)));
        java.util.List<String> d = new java.util.ArrayList<>(RoverSitlExperiments.RECOMMENDED);
        d.add("WP_SPEED " + (float) (6 / 3.6 * share));
        try (Run r = new Run("s3-reverse-route", d)) {
            for (String p : List.of("ATC_SPEED_P", "ATC_SPEED_I", "ATC_SPEED_D", "ATC_SPEED_FF", "ATC_ACCEL_MAX", "ATC_DECEL_MAX", "CRUISE_SPEED",
                    "CRUISE_THROTTLE", "MOT_THR_MAX", "WP_ACCEL")) {
                r.param(p);
            }
            r.armManual();
            r.w.await(() -> r.w.texts.stream().anyMatch(t -> t.contains("is using GPS")), 60_000);
            r.upload(r.route(new double[][]{{60, 0}}));
            r.mode(RoverRules.MODE_AUTO);
            profile(r, "AUTO forwards", 20_000);
            r.stop();
            Thread.sleep(1000);
            r.upload(r.route(new double[][]{{-60, 0}}, new MissionItem(0, 2, 194, true, 1, 0, 0, 0, 0, 0, 0)));
            r.mode(RoverRules.MODE_AUTO);
            profile(r, "AUTO backwards (DO_SET_REVERSE 1)", 20_000);
            r.stop();
            Thread.sleep(1000);
            r.upload(r.route(new double[][]{{-60, 0}}, new MissionItem(0, 2, 194, true, 1, 0, 0, 0, 0, 0, 0)));
            r.mode(RoverRules.MODE_AUTO);
            Thread.sleep(300);
            r.speed((float) (6 / 3.6 * share));
            double back = profile(r, "AUTO backwards, then DO_CHANGE_SPEED at the share " + share, 20_000);
            r.stop();
            org.junit.jupiter.api.Assertions.assertTrue(back <= 6 / 3.6 + 0.03, "backwards over the 6 km/h limit: " + back);
        }
    }
    /** s4: GUIDED and a SET_POSITION_TARGET_GLOBAL_INT with only a yaw RATE (position, velocity, acceleration, yaw ignored). */
    @Test
    void s4_yawRateOnlyTarget() throws Exception {
        try (Run r = new Run("s4-yaw-rate-target", RoverSitlExperiments.RECOMMENDED)) {
            r.armManual();
            r.w.await(() -> r.w.texts.stream().anyMatch(t -> t.contains("is using GPS")), 60_000);
            r.fc.stream(30, 10); // ATTITUDE
            double[] yaw = {Double.NaN};
            r.fc.onPacket(p -> {
                if (p.msgid == 30) yaw[0] = Math.toDegrees(new com.MAVLink.common.msg_attitude(p).yaw);
            });
            long end = System.currentTimeMillis() + 30_000;
            while (r.w.mode != RoverRules.MODE_GUIDED && System.currentTimeMillis() < end) {
                r.mode(RoverRules.MODE_GUIDED);
                Thread.sleep(1000);
            }
            Thread.sleep(1000);
            double y0 = yaw[0];
            int mask = 0x7 | 0x38 | 0x1C0 | 0x400;
            long t0 = System.currentTimeMillis();
            double maxSpeed = 0;
            while (System.currentTimeMillis() - t0 < 6000) {
                r.fc.send(new msg_set_position_target_global_int(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1.5f, mask, (short) r.fc.fcSysId(), (short) 1,
                        (short) 6, MavSession.GCS_SYSID, MavSession.GCS_COMPID, true).pack());
                maxSpeed = Math.max(maxSpeed, r.w.speed);
                Thread.sleep(200);
            }
            double turned = ((yaw[0] - y0) % 360 + 540) % 360 - 180;
            r.w.log(String.format("RESULT yaw-rate-only target 1.5 rad/s for 6 s in GUIDED: heading %.1f -> %.1f deg (turned %.1f), max ground speed %.2f m/s, mode %s",
                    y0, yaw[0], turned, maxSpeed, RoverRules.modeName(r.w.mode)));
            r.stop();
        }
    }
}
