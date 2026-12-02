package de.droiddrone.pc.sitl;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_attitude;
import com.MAVLink.common.msg_command_ack;
import com.MAVLink.common.msg_global_position_int;
import com.MAVLink.common.msg_mission_ack;
import com.MAVLink.common.msg_mission_count;
import com.MAVLink.common.msg_mission_current;
import com.MAVLink.common.msg_mission_item_int;
import com.MAVLink.common.msg_mission_item_reached;
import com.MAVLink.common.msg_mission_request;
import com.MAVLink.common.msg_mission_request_int;
import com.MAVLink.common.msg_set_position_target_global_int;
import de.droiddrone.pc.setup.ardu.MavSession;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.Consumer;

/**
 * The virtual rover (rover.pi.virt.VirtualArduRover) checked against real ArduRover 4.7.3 on SITL instance 45 ONLY:
 * the answers its model copies - which modes a disarmed / armed rover takes and with which COMMAND_ACK, the texts, a
 * GUIDED target and a two-point mission driven to their ends and the mode it is left in, SMART_RTL back, the speed and
 * turn figures of SITL's own model (a different vehicle from the real rover: noted, not copied). The real rover's
 * values of 2 Dec (RECOMMENDED + RCMAP_YAW 11, RCMAP_PITCH 12, MODE_CH 0). Results in
 * %LOCALAPPDATA%\DraupneRover\sitl\results\v*.log. gradlew roverSitl --tests '*VirtualRoverSitlCompare*'.
 */
@Tag("roversitl")
class VirtualRoverSitlCompare {
    static final int INSTANCE = 45;
    static final List<String> REAL_NOW = RoverSitlExperiments.with(RoverSitlExperiments.RECOMMENDED,
            "RCMAP_YAW 11", "RCMAP_PITCH 12", "MODE_CH 0", "RC2_REVERSED 0", "WP_SPEED 2", "WP_RADIUS 2", "CRUISE_SPEED 2",
            "CRUISE_THROTTLE 50", "TURN_RADIUS 0.9");

    static final class Run implements AutoCloseable {
        final RoverSitl sitl;
        final MavSession fc;
        final RoverWatch w;
        final RoverPi pi;
        volatile double lat, lon, yawDeg, yawRateDeg;
        volatile int missionSeq = -1, reached = -1, missionState = -1;

        Run(String name) throws Exception {
            Assumptions.assumeFalse(RoverSitl.portTaken(RoverSitl.consolePort(INSTANCE)), "instance 45 busy");
            sitl = RoverSitl.start(INSTANCE, REAL_NOW, 1.0);
            fc = sitl.fc;
            w = new RoverWatch(fc, RoverSitlExperiments.RESULTS.resolve(name + ".log"));
            w.log("started " + name + " on instance " + INSTANCE + " with " + REAL_NOW);
            pi = new RoverPi(fc);
            pi.die();
            fc.stream(0, 10);
            fc.stream(74, 10);
            fc.stream(36, 10);
            fc.stream(30, 10);
            fc.stream(33, 5);
            fc.stream(42, 2);
            fc.onPacket(p -> {
                p = MavSession.pad(p);
                switch (p.msgid) {
                    case msg_attitude.MAVLINK_MSG_ID_ATTITUDE -> {
                        msg_attitude a = new msg_attitude(p);
                        yawDeg = Math.toDegrees(a.yaw);
                        yawRateDeg = Math.toDegrees(a.yawspeed);
                    }
                    case msg_global_position_int.MAVLINK_MSG_ID_GLOBAL_POSITION_INT -> {
                        msg_global_position_int g = new msg_global_position_int(p);
                        lat = g.lat / 1e7;
                        lon = g.lon / 1e7;
                    }
                    case msg_mission_current.MAVLINK_MSG_ID_MISSION_CURRENT -> {
                        msg_mission_current c = new msg_mission_current(p);
                        missionSeq = c.seq;
                        missionState = c.mission_state;
                    }
                    case msg_mission_item_reached.MAVLINK_MSG_ID_MISSION_ITEM_REACHED -> {
                        reached = new msg_mission_item_reached(p).seq;
                        w.log("MISSION_ITEM_REACHED " + reached);
                    }
                    default -> {
                    }
                }
            });
        }

        int mode(int m) throws Exception {
            int r = fc.command(176, 1, m, 0, 0, 0, 0, 0, 2000);
            w.log("DO_SET_MODE " + de.droiddrone.rover.RoverRules.modeName(m) + " -> result " + r + " (mode now " + w.mode + ")");
            return r;
        }

        int arm(boolean on) throws Exception {
            int r = fc.command(400, on ? 1 : 0, 0, 0, 0, 0, 0, 0, 3000);
            w.log((on ? "ARM" : "DISARM") + " -> result " + r);
            return r;
        }

        void armManual() throws Exception {
            pi.steer = 1500;
            pi.throttle = 1500;
            pi.revive();
            Thread.sleep(1500);
            mode(0);
            long end = System.currentTimeMillis() + 60_000;
            while (!fc.armedFlag() && System.currentTimeMillis() < end) {
                if (arm(true) == 0) break;
                Thread.sleep(2000);
            }
            w.await(fc::armedFlag, 2000);
        }

        double distTo(double la, double lo) {
            double dn = (la - lat) * 111_320, de = (lo - lon) * 111_320 * Math.cos(Math.toRadians(lat));
            return Math.hypot(dn, de);
        }

        /** Uploads home + these points (lat, lon pairs) as NAV_WAYPOINTs; the final MISSION_ACK type. */
        int upload(double... ll) throws Exception {
            int n = 1 + ll.length / 2;
            int[] ack = {-1};
            Consumer<MAVLinkPacket> l = p -> {
                p = MavSession.pad(p);
                int seq = -1;
                if (p.msgid == msg_mission_request_int.MAVLINK_MSG_ID_MISSION_REQUEST_INT) seq = new msg_mission_request_int(p).seq;
                else if (p.msgid == msg_mission_request.MAVLINK_MSG_ID_MISSION_REQUEST) seq = new msg_mission_request(p).seq;
                else if (p.msgid == msg_mission_ack.MAVLINK_MSG_ID_MISSION_ACK) {
                    synchronized (ack) {
                        ack[0] = new msg_mission_ack(p).type;
                        ack.notifyAll();
                    }
                }
                if (seq < 0) return;
                msg_mission_item_int it = new msg_mission_item_int();
                it.seq = seq;
                it.target_system = (short) fc.fcSysId();
                it.target_component = 1;
                it.frame = 3;
                it.command = 16;
                it.autocontinue = 1;
                it.x = seq == 0 ? (int) Math.round(lat * 1e7) : (int) Math.round(ll[(seq - 1) * 2] * 1e7);
                it.y = seq == 0 ? (int) Math.round(lon * 1e7) : (int) Math.round(ll[(seq - 1) * 2 + 1] * 1e7);
                it.isMavlink2 = true;
                it.sysid = MavSession.GCS_SYSID;
                it.compid = 191;
                try {
                    fc.send(it.pack());
                } catch (java.io.IOException ignored) {
                    // the request is repeated
                }
            };
            fc.onPacket(l);
            msg_mission_count c = new msg_mission_count();
            c.count = n;
            c.target_system = (short) fc.fcSysId();
            c.target_component = 1;
            c.isMavlink2 = true;
            c.sysid = MavSession.GCS_SYSID;
            c.compid = 191;
            fc.send(c.pack());
            synchronized (ack) {
                long end = System.currentTimeMillis() + 10_000;
                while (ack[0] < 0 && System.currentTimeMillis() < end) ack.wait(200);
            }
            fc.removePacketListener(l);
            w.log("mission of " + n + " uploaded: MISSION_ACK " + ack[0]);
            return ack[0];
        }

        void guidedTo(double la, double lo) throws Exception {
            msg_set_position_target_global_int t = new msg_set_position_target_global_int();
            t.lat_int = (int) Math.round(la * 1e7);
            t.lon_int = (int) Math.round(lo * 1e7);
            t.coordinate_frame = 6;
            t.type_mask = 0b0000_1111_1111_1000; // position only
            t.target_system = (short) fc.fcSysId();
            t.target_component = 1;
            t.isMavlink2 = true;
            t.sysid = MavSession.GCS_SYSID;
            t.compid = 191;
            fc.send(t.pack());
        }

        @Override
        public void close() {
            pi.close();
            sitl.close();
        }
    }

    /** v1: the modes a disarmed and an armed rover take, and the texts; GUIDED, AUTO, SMART_RTL driven to their ends. */
    @Test
    void v1_modesMissionGuidedSmartRtl() throws Exception {
        Assumptions.assumeTrue(RoverSitl.installed(), "ArduRover SITL not installed");
        try (Run r = new Run("v1-virtual-rover-compare")) {
            List<String> texts = r.w.texts;
            r.w.mark();
            r.sitl.awaitReady(90_000);
            r.w.log("ready: fix " + r.fc.gpsFix() + " mode " + r.w.mode + " at " + r.lat + "," + r.lon);
            r.pi.revive();
            Thread.sleep(2000);
            r.w.log("disarmed, Pi sending 1500/1500:");
            for (int m : new int[]{1, 3, 5, 10, 15, 0, 4}) r.mode(m); // RTL (11) disarmed raised an internal error that blocks arming (runs 1, 2): not here
            r.armManual();
            r.w.log("armed=" + r.fc.armedFlag() + " mode " + r.w.mode);
            for (int m : new int[]{1, 10, 11, 12, 15, 4}) r.mode(m);
            // speed and turn of SITL's own model
            r.mode(0);
            r.pi.throttle = 1650;
            Thread.sleep(3000);
            r.w.log("MANUAL 1650 3 s: speed " + r.w.speed + " " + r.w.outputs(3));
            r.pi.throttle = 1900;
            Thread.sleep(3000);
            r.w.log("MANUAL 1900 3 s: speed " + r.w.speed);
            r.pi.throttle = 1650;
            Thread.sleep(2000);
            r.pi.steer = 1900;
            Thread.sleep(1500);
            r.w.log("MANUAL 1650 + steering 1900: speed " + r.w.speed + " yaw rate " + r.yawRateDeg + " deg/s");
            r.pi.steer = 1700;
            Thread.sleep(1500);
            r.w.log("MANUAL 1650 + steering 1700: speed " + r.w.speed + " yaw rate " + r.yawRateDeg + " deg/s");
            r.pi.steer = 1500;
            r.pi.throttle = 1500;
            r.w.mark();
            r.w.await(() -> r.w.speed < 0.3, 10_000);
            r.w.log("neutral: below 0.3 m/s after " + r.w.since() + " ms");
            // GUIDED to a point 25 m north-east of here
            double gLat = r.lat + 18 / 111_320.0, gLon = r.lon + 18 / (111_320.0 * Math.cos(Math.toRadians(r.lat)));
            r.mode(15);
            r.guidedTo(gLat, gLon);
            r.w.mark();
            r.w.await(() -> r.distTo(gLat, gLon) < 2.5 && r.w.speed < 0.3, 40_000);
            r.w.log("GUIDED: " + String.format("%.1f", r.distTo(gLat, gLon)) + " m from the target after " + r.w.since()
                    + " ms, speed " + r.w.speed + ", mode " + r.w.mode);
            Thread.sleep(3000);
            r.w.log("GUIDED 3 s later: mode " + r.w.mode + " speed " + r.w.speed + " dist " + String.format("%.1f", r.distTo(gLat, gLon)));
            // a two-point mission
            double aLat = r.lat + 20 / 111_320.0, aLon = r.lon, bLat = aLat, bLon = r.lon - 20 / (111_320.0 * Math.cos(Math.toRadians(r.lat)));
            r.mode(4);
            r.upload(aLat, aLon, bLat, bLon);
            r.w.mark();
            r.mode(10);
            r.w.await(() -> r.w.mode != 10, 60_000);
            r.w.log("AUTO ended after " + r.w.since() + " ms: mode " + r.w.mode + " reached " + r.reached + " mission seq " + r.missionSeq
                    + " state " + r.missionState + " dist to last " + String.format("%.1f", r.distTo(bLat, bLon)));
            Thread.sleep(1500);
            r.w.log("mode " + r.w.mode + " speed " + r.w.speed);
            // SMART_RTL back along the path
            r.w.mark();
            r.mode(12);
            r.w.await(() -> r.w.speed < 0.2 && r.w.since() > 5000, 90_000);
            Thread.sleep(2000);
            r.w.log("SMART_RTL after " + r.w.since() + " ms: mode " + r.w.mode + " speed " + r.w.speed + " at " + r.lat + "," + r.lon);
            r.mode(11);
            r.w.mark();
            r.w.await(() -> r.w.speed < 0.2 && r.w.since() > 3000, 60_000);
            r.w.log("RTL after " + r.w.since() + " ms: mode " + r.w.mode + " speed " + r.w.speed);
            r.mode(4);
            r.arm(false);
            Thread.sleep(1000);
            r.w.log("disarmed: SMART_RTL asked (the first run: Internal Errors 0x100000, then no arming)");
            r.mode(12);
            Thread.sleep(1000);
            r.arm(true);
            r.w.log("texts seen: " + texts);
        }
    }
}
