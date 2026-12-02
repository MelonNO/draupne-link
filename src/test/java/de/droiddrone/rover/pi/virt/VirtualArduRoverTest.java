package de.droiddrone.rover.pi.virt;

import static org.junit.jupiter.api.Assertions.*;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.Messages.MAVLinkMessage;
import com.MAVLink.Parser;
import com.MAVLink.common.msg_command_ack;
import com.MAVLink.common.msg_command_long;
import com.MAVLink.common.msg_gimbal_device_attitude_status;
import com.MAVLink.common.msg_mission_ack;
import com.MAVLink.common.msg_mission_count;
import com.MAVLink.common.msg_mission_item_int;
import com.MAVLink.common.msg_mission_request_int;
import com.MAVLink.common.msg_param_request_read;
import com.MAVLink.common.msg_param_value;
import com.MAVLink.common.msg_rc_channels_override;
import com.MAVLink.common.msg_set_position_target_global_int;
import com.MAVLink.minimal.msg_heartbeat;
import de.droiddrone.pc.setup.ardu.MavSession;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.pi.cam.GimbalControl;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * The made-up ArduRover against what docs/rover/SITL-FINDINGS.md and SITL instance 45 measured: its own clock, ticked
 * by hand (no waiting), each figure the measured one within the model's step.
 */
class VirtualArduRoverTest {
    long now = 1_000_000;
    final List<MAVLinkPacket> out = new ArrayList<>();
    final Parser parser = new Parser();
    VirtualArduRover fc;

    VirtualArduRover up(VirtualArduRover.Options o) {
        o.ownThread = false;
        o.clock = () -> now;
        fc = new VirtualArduRover(o);
        return fc;
    }

    VirtualArduRover up() {
        return up(new VirtualArduRover.Options());
    }

    /** Ticks every 20 ms for ms, the Pi's overrides (steer, throttle, more channels by index) going every 50 ms if given. */
    void run(long ms, int[] sticks) {
        long end = now + ms;
        long lastOv = 0;
        while (now < end) {
            now += 20;
            if (sticks != null && now - lastOv >= 50) {
                lastOv = now;
                override(sticks);
            }
            fc.tick(now);
        }
        drain();
    }

    void run(long ms) {
        run(ms, null);
    }

    void drain() {
        byte[] buf = new byte[65536];
        try {
            while (fc.queued() > 0) {
                int n = fc.read(buf, 0);
                for (int i = 0; i < n; i++) {
                    MAVLinkPacket p = parser.mavlink_parse_char(buf[i] & 0xff);
                    if (p != null) out.add(MavSession.pad(p));
                }
            }
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    void send(MAVLinkMessage m, int sysid) {
        m.sysid = sysid;
        m.compid = 1;
        m.isMavlink2 = true;
        fc.write(m.pack().encodePacket());
    }

    /** {steer, throttle} on channels 1 and 2, then channels 3.. as given; every other channel "ignore". */
    void override(int... ch) {
        overrideFrom(255, ch);
    }

    void overrideFrom(int sysid, int... ch) {
        int[] f = new int[18];
        java.util.Arrays.fill(f, 0xFFFF);
        System.arraycopy(ch, 0, f, 0, Math.min(18, ch.length));
        send(new msg_rc_channels_override(f[0], f[1], f[2], f[3], f[4], f[5], f[6], f[7], (short) 1, (short) 1, f[8], f[9], f[10],
                f[11], f[12], f[13], f[14], f[15], f[16], f[17], sysid, 1, true), sysid);
    }

    int command(int cmd, float p1, float p2, float p3, float p4, float p5, float p6, float p7) {
        drain();
        int before = out.size();
        msg_command_long c = new msg_command_long();
        c.command = cmd;
        c.param1 = p1;
        c.param2 = p2;
        c.param3 = p3;
        c.param4 = p4;
        c.param5 = p5;
        c.param6 = p6;
        c.param7 = p7;
        c.target_system = 1;
        c.target_component = 1;
        send(c, 255);
        drain();
        for (int i = before; i < out.size(); i++) {
            MAVLinkPacket p = out.get(i);
            if (p.msgid == msg_command_ack.MAVLINK_MSG_ID_COMMAND_ACK && new msg_command_ack(p).command == cmd) return new msg_command_ack(p).result;
        }
        return -1;
    }

    int mode(int m) {
        return command(176, 1, m, 0, 0, 0, 0, 0);
    }

    int arm() {
        return command(400, 1, 0, 0, 0, 0, 0, 0);
    }

    VirtualArduRover.Snapshot s() {
        return fc.snapshot();
    }

    /** Booted, the Pi's centred overrides flowing, past the GPS's position: armed in MANUAL. */
    void armedManual() {
        up();
        run(4000, new int[]{1500, 1500});
        assertEquals(0, mode(RoverRules.MODE_MANUAL));
        assertEquals(0, arm(), String.valueOf(fc.texts()));
        assertTrue(s().armed());
    }

    @Test
    void bootsInitialisingThenManualThenHoldByItsOwnRadioFailsafe() {
        up();
        run(1000);
        assertEquals(RoverRules.MODE_INITIALISING, s().mode(), "measured: 16 for about 1.1 s");
        run(200);
        assertEquals(RoverRules.MODE_MANUAL, s().mode(), "INITIAL_MODE 0 at ArduPilot Ready");
        assertTrue(fc.texts().contains("ArduPilot Ready"));
        run(900);
        assertEquals(RoverRules.MODE_MANUAL, s().mode());
        run(200);
        assertEquals(RoverRules.MODE_HOLD, s().mode(), "measured: Radio Failsafe 1.0 s after ArduPilot Ready -> HOLD");
        assertTrue(fc.texts().contains("Radio Failsafe"));
        assertEquals(4, arm(), "no RC yet");
        assertTrue(fc.texts().contains("Arm: Radio failsafe on"));
    }

    @Test
    void overridesFromAnotherSystemAreIgnoredAndAreNoRcInput() {
        up();
        run(3000);
        for (int i = 0; i < 40; i++) {
            overrideFrom(200, 1500, 1500);
            run(50);
        }
        assertEquals(0, s().rcIn()[1], "measured: system 200's overrides ignored silently");
        assertEquals(4, arm());
        run(500, new int[]{1500, 1500});
        assertEquals(1500, s().rcIn()[2]);
        assertTrue(fc.texts().contains("Radio Failsafe Cleared"));
    }

    @Test
    void armingRefusesSticksOffCentreAndArmsCentredForcedArmSkipsAll() {
        up();
        run(4000, new int[]{1500, 1650});
        assertEquals(4, arm());
        assertTrue(fc.texts().contains("Arm: Throttle (RC2) is not neutral"), String.valueOf(fc.texts()));
        run(200, new int[]{1800, 1500});
        assertEquals(4, arm());
        assertTrue(fc.texts().contains("Arm: Roll (RC1) is not neutral"));
        run(200, new int[]{1520, 1520}); // inside RC1/RC2_DZ 30
        assertEquals(0, arm());
        assertEquals(0, command(400, 0, 0, 0, 0, 0, 0, 0));
        run(200, new int[]{1500, 1650});
        assertEquals(0, command(400, 1, 21196, 0, 0, 0, 0, 0), "the forced arm arms anyway (the Pi never sends it)");
        assertTrue(s().armed());
    }

    @Test
    void manualDrivesTurnsAndCoastsToAStopNeverSideways() {
        armedManual();
        double h0 = s().headingDeg();
        run(4000, new int[]{1500, 1900});
        assertEquals(VirtualArduRover.TOP_SPEED_MS, s().speedMs(), 0.5, "full throttle: about 25 km/h");
        assertEquals(h0, s().headingDeg(), 0.01, "straight");
        run(1000, new int[]{1900, 1650});
        assertTrue(s().yawRateDegS() > 20, "turns right with steering right: " + s().yawRateDegS());
        run(300, new int[]{1500, 1500});
        double v = s().speedMs();
        run(3000, new int[]{1500, 1500});
        assertTrue(v > 1 && s().speedMs() < 0.05, "coasts to a stop at neutral: " + v + " -> " + s().speedMs());
        run(2000, new int[]{1500, 1100});
        assertTrue(s().speedMs() < -2, "reverse: " + s().speedMs());
    }

    @Test
    void thePiDyingStopsTheThrottleThenHoldsAndHoldStaysWhenItComesBack() {
        armedManual();
        run(2000, new int[]{1500, 1650});
        assertTrue(s().servo()[1] > 1600);
        long cut = now;
        long neutralAt = 0, holdAt = 0;
        while (now - cut < 3000) {
            run(20);
            if (neutralAt == 0 && s().servo()[1] <= 1505) neutralAt = now - cut;
            if (holdAt == 0 && s().mode() == RoverRules.MODE_HOLD) holdAt = now - cut;
        }
        assertEquals(850, neutralAt, 120, "measured with RC_FS_TIMEOUT 0.5: throttle output 1500 after 0.84 - 0.91 s");
        assertEquals(1520, holdAt, 80, "measured with FS_TIMEOUT 1.0: HOLD after 1.52 s");
        run(2000, new int[]{1500, 1500});
        assertEquals(RoverRules.MODE_HOLD, s().mode(), "HOLD latches when the Pi is back");
    }

    @Test
    void aThrottleReleasedWithZeroKeepsTheLastValueAndTheRoverDriving() {
        armedManual();
        run(1500, new int[]{1500, 1650});
        run(3000, new int[]{1500, 0}); // k1: steering still sent, throttle "released"
        assertEquals(1650, s().rcIn()[2], "measured: RC2 keeps 1650");
        assertEquals(RoverRules.MODE_MANUAL, s().mode());
        assertTrue(s().speedMs() > 1);
        run(600, new int[]{1500, 900}); // k3: below FS_THR_VALUE 910 is a stop, never full reverse
        assertTrue(s().rcFailsafe());
        assertTrue(s().servo()[1] <= 1500);
    }

    @Test
    void theLuaScriptTogglesOnAPressOf60msOnceAndLightsPassThrough() {
        up();
        run(3000, new int[]{1500, 1500, 1000, 1000, 0, 1000});
        assertEquals(1100, s().servo()[2], "front diff starts off (SERVO3_MIN)");
        assertEquals(0, s().servo()[4], "lights: no pulses until RC5 was sent");
        run(40, new int[]{1500, 1500, 1900, 1000, 0, 1000});
        run(100, new int[]{1500, 1500, 1000, 1000, 0, 1000});
        assertEquals(1100, s().servo()[2], "a 40 ms press is no press");
        run(200, new int[]{1500, 1500, 1900, 1000, 0, 1000});
        assertEquals(1900, s().servo()[2], "a press of 60 ms and more toggles");
        run(500, new int[]{1500, 1500, 1900, 1000, 0, 1000});
        assertEquals(1900, s().servo()[2], "held: once");
        run(100, new int[]{1500, 1500, 1500, 1000, 0, 1000});
        run(200, new int[]{1500, 1500, 1900, 1000, 0, 1000});
        assertEquals(1100, s().servo()[2], "1500 (below the script's 1600) re-armed it: the next press flips it back");
        run(100, new int[]{1500, 1500, 1000, 1000, 0, 1000});
        run(200, new int[]{1500, 1500, 1000, 1900, 0, 1900});
        assertEquals(1900, s().servo()[3], "rear diff");
        assertEquals(0, s().servo()[5], "round 4: no gear servo - RC6 high does nothing, output 6 unused");
        run(100, new int[]{1500, 1500, 1000, 1000, 1900, 1000});
        assertEquals(1900, s().servo()[4], "lights follow RC5");
        run(3000);
        assertEquals(1900, s().servo()[4], "and hold it when the Pi is silent");
        assertEquals(4, command(183, 3, 1500, 0, 0, 0, 0, 0), "DO_SET_SERVO on a script output: refused");
    }

    @Test
    void selfDrivingModesNeedAPositionAutoAMissionAndRtlDisarmedBreaksArming() {
        VirtualArduRover.Options o = new VirtualArduRover.Options();
        o.gps = false;
        up(o);
        run(4000, new int[]{1500, 1500});
        assertEquals(4, mode(RoverRules.MODE_GUIDED), "no position");
        assertEquals(0, mode(RoverRules.MODE_MANUAL));
        assertEquals(0, arm(), "MANUAL arms without GPS");
        up();
        run(4000, new int[]{1500, 1500});
        for (int m : new int[]{RoverRules.MODE_ACRO, RoverRules.MODE_STEERING, RoverRules.MODE_LOITER, RoverRules.MODE_GUIDED}) {
            assertEquals(0, mode(m), "measured: taken disarmed with a position: " + m);
        }
        assertEquals(4, mode(RoverRules.MODE_AUTO), "measured");
        assertTrue(fc.texts().contains("No Mission. Can't set AUTO."));
        assertEquals(0, mode(RoverRules.MODE_MANUAL));
        assertEquals(4, mode(RoverRules.MODE_RTL), "measured: refused disarmed");
        assertTrue(fc.texts().contains("Internal Errors 0x100000"));
        assertEquals(4, arm(), "measured: every arming refused after it");
        assertTrue(fc.texts().contains("Arm: Internal errors 0x100000 l:239 flow_of_ctrl"));
        assertEquals(0, command(246, 1, 0, 0, 0, 0, 0, 0), "a restart clears it");
        run(5000, new int[]{1500, 1500});
        assertEquals(0, mode(RoverRules.MODE_MANUAL));
        assertEquals(0, arm(), String.valueOf(fc.texts()));
    }

    @Test
    void guidedDrivesToTheTargetAndStopsThereInGuided() {
        armedManual();
        VirtualArduRover.Snapshot a = s();
        assertEquals(0, mode(RoverRules.MODE_GUIDED));
        msg_set_position_target_global_int t = new msg_set_position_target_global_int();
        t.lat_int = (int) Math.round((a.lat() + 20 / 111_320.0) * 1e7);
        t.lon_int = (int) Math.round((a.lon() + 15 / (111_320.0 * Math.cos(Math.toRadians(a.lat())))) * 1e7);
        t.type_mask = 0b0000_1111_1111_1000;
        t.target_system = 1;
        send(t, 255);
        run(30_000, new int[]{1500, 1500});
        VirtualArduRover.Snapshot b = s();
        double dn = (b.lat() - a.lat()) * 111_320, de = (b.lon() - a.lon()) * 111_320 * Math.cos(Math.toRadians(a.lat()));
        assertEquals(25, Math.hypot(dn, de), 2.5, "at the target within WP_RADIUS");
        assertEquals(RoverRules.MODE_GUIDED, b.mode(), "stays in GUIDED");
        assertEquals(0, b.speedMs(), 0.05);
    }

    @Test
    void aMissionUploadsRunsInAutoAndEndsInHoldThenSmartRtlDrivesBack() {
        armedManual();
        VirtualArduRover.Snapshot a = s();
        double[][] pts = {{a.lat(), a.lon()}, {a.lat() + 20 / 111_320.0, a.lon()}, {a.lat() + 20 / 111_320.0, a.lon() - 20 / (111_320.0 * Math.cos(Math.toRadians(a.lat())))}};
        msg_mission_count c = new msg_mission_count();
        c.count = pts.length;
        c.target_system = 1;
        send(c, 255);
        for (int guard = 0; guard < 20; guard++) {
            drain();
            MAVLinkPacket req = null, ack = null;
            for (MAVLinkPacket p : out) {
                if (p.msgid == msg_mission_request_int.MAVLINK_MSG_ID_MISSION_REQUEST_INT) req = p;
                if (p.msgid == msg_mission_ack.MAVLINK_MSG_ID_MISSION_ACK) ack = p;
            }
            if (ack != null) {
                assertEquals(0, new msg_mission_ack(ack).type);
                break;
            }
            out.clear();
            assertNotNull(req, "the item asked for");
            int seq = new msg_mission_request_int(req).seq;
            msg_mission_item_int it = new msg_mission_item_int();
            it.seq = seq;
            it.command = 16;
            it.frame = 3;
            it.x = (int) Math.round(pts[seq][0] * 1e7);
            it.y = (int) Math.round(pts[seq][1] * 1e7);
            it.target_system = 1;
            send(it, 255);
        }
        assertEquals(3, s().missionItems());
        assertEquals(0, mode(RoverRules.MODE_AUTO));
        run(60_000, new int[]{1500, 1500});
        assertEquals(RoverRules.MODE_AUTO, s().mode(), "measured (MIS_DONE_BEHAVE 0): it stays in AUTO at the end ...");
        assertFalse(s().missionRunning());
        assertEquals(0, s().speedMs(), 0.05, "... stopped");
        assertTrue(fc.texts().contains("Mission Complete"));
        assertTrue(fc.texts().contains("Reached waypoint #2"));
        assertEquals(0, mode(RoverRules.MODE_SMART_RTL));
        run(60_000, new int[]{1500, 1500});
        VirtualArduRover.Snapshot b = s();
        double dn = (b.lat() - a.lat()) * 111_320, de = (b.lon() - a.lon()) * 111_320 * Math.cos(Math.toRadians(a.lat()));
        assertTrue(Math.hypot(dn, de) < 3, "back where it was armed: " + Math.hypot(dn, de));
        assertEquals(RoverRules.MODE_SMART_RTL, b.mode());
        assertEquals(0, command(400, 0, 0, 0, 0, 0, 0, 0));
        assertTrue(fc.texts().contains("Throttle disarmed"));
        assertEquals(0, mode(RoverRules.MODE_SMART_RTL), "measured: taken disarmed after a drive ...");
        assertEquals(4, arm(), "... and then no arming in it");
        assertTrue(fc.texts().contains("Arm: Mode not armable"));
    }

    @Test
    void theGimbalAnswersAsTheHangingZr10AndZooms() {
        up();
        run(3000, new int[]{1500, 1500});
        assertEquals(0, command(1000, -20, 30, Float.NaN, Float.NaN, 0, 0, 0));
        run(1500, new int[]{1500, 1500});
        msg_gimbal_device_attitude_status last = null;
        command(511, 285, 100_000, 0, 0, 0, 0, 0);
        run(300, new int[]{1500, 1500});
        for (MAVLinkPacket p : out) if (p.msgid == msg_gimbal_device_attitude_status.MAVLINK_MSG_ID_GIMBAL_DEVICE_ATTITUDE_STATUS) last = new msg_gimbal_device_attitude_status(p);
        assertNotNull(last);
        assertEquals(44, last.flags);
        double[] e = GimbalControl.eulerDeg(last.q);
        double[] yp = GimbalControl.mountYawPitch(e[0], e[1], e[2]);
        assertEquals(30, yp[0], 0.5, "the Pi's own decoding reads the yaw against the nose");
        assertEquals(-20, yp[1], 0.5);
        assertEquals(0, command(1000, 0, 100, Float.NaN, Float.NaN, 0, 0, 0));
        run(2000, new int[]{1500, 1500});
        assertEquals(80, s().gimbalYawDeg(), 0.01, "MNT1_YAW_MAX");
        assertEquals(0, command(531, 1, 1, 0, 0, 0, 0, 0));
        run(2000, new int[]{1500, 1500});
        assertEquals(0, command(531, 1, 0, 0, 0, 0, 0, 0));
        assertEquals(50, s().zoomPct(), 3);
    }

    @Test
    void parametersByNameAsThePiReadsThem() {
        up();
        run(1500);
        msg_param_request_read r = new msg_param_request_read();
        r.setParam_Id("RCMAP_THROTTLE");
        r.param_index = -1;
        r.target_system = 1;
        send(r, 255);
        drain();
        msg_param_value v = null;
        for (MAVLinkPacket p : out) if (p.msgid == msg_param_value.MAVLINK_MSG_ID_PARAM_VALUE) v = new msg_param_value(p);
        assertNotNull(v);
        assertEquals("RCMAP_THROTTLE", v.getParam_Id().trim());
        assertEquals(2f, v.param_value);
        MAVLinkPacket hb = null;
        for (MAVLinkPacket p : out) if (p.msgid == msg_heartbeat.MAVLINK_MSG_ID_HEARTBEAT) hb = p;
        assertNotNull(hb);
        assertEquals(10, new msg_heartbeat(hb).type);
        assertEquals(3, new msg_heartbeat(hb).autopilot);
    }
}
