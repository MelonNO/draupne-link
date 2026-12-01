package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.Messages.MAVLinkMessage;
import com.MAVLink.common.*;
import com.MAVLink.minimal.msg_heartbeat;
import de.droiddrone.pc.setup.ardu.MavSession;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The Pi's LOCK at FcLink's one choke point, message by message. */
class LockRuleTest {
    /** Every byte FcLink writes, as frames. */
    static final class RecordingWire implements MavSession.Wire {
        final List<MAVLinkPacket> written = new java.util.concurrent.CopyOnWriteArrayList<>();
        private final com.MAVLink.Parser parser = new com.MAVLink.Parser();

        @Override
        public synchronized void write(byte[] data) {
            for (byte b : data) {
                MAVLinkPacket p = parser.mavlink_parse_char(b & 0xff);
                if (p != null) written.add(p);
            }
        }

        @Override
        public int read(byte[] buf, int timeoutMs) throws java.io.IOException {
            try {
                Thread.sleep(timeoutMs);
            } catch (InterruptedException e) {
                return -1;
            }
            return 0;
        }

        @Override
        public void close() {
        }
    }

    private static MAVLinkPacket pack(MAVLinkMessage m) {
        m.isMavlink2 = true;
        return m.pack();
    }

    private static MAVLinkPacket commandLong(int command, float p1) {
        msg_command_long c = new msg_command_long();
        c.command = command;
        c.param1 = p1;
        c.target_system = 1;
        c.target_component = 1;
        return pack(c);
    }

    private static MAVLinkPacket commandInt(int command, float p1) {
        msg_command_int c = new msg_command_int();
        c.command = command;
        c.param1 = p1;
        c.target_system = 1;
        c.target_component = 1;
        return pack(c);
    }

    /** What could move or change the rover: each refused while locked. */
    static Map<String, MAVLinkPacket> moving() {
        Map<String, MAVLinkPacket> m = new LinkedHashMap<>();
        msg_rc_channels_override o = new msg_rc_channels_override();
        o.chan1_raw = 1500;
        o.chan2_raw = 1500;
        m.put("RC_CHANNELS_OVERRIDE", pack(o));
        m.put("ARM (COMMAND_LONG 400, 1)", commandLong(400, 1));
        m.put("ARM (COMMAND_INT 400, 1)", commandInt(400, 1));
        m.put("DO_SET_MODE (COMMAND_LONG)", commandLong(176, 1));
        m.put("DO_SET_MODE (COMMAND_INT)", commandInt(176, 1));
        m.put("DO_SET_SERVO", commandLong(183, 5));
        m.put("DO_REPEAT_SERVO", commandLong(184, 5));
        m.put("DO_SET_RELAY", commandLong(181, 0));
        m.put("DO_SET_ACTUATOR", commandLong(187, 1));
        m.put("DO_MOTOR_TEST", commandLong(209, 1));
        m.put("MISSION_START", commandLong(300, 0));
        m.put("DO_PAUSE_CONTINUE", commandLong(193, 1));
        m.put("DO_REPOSITION", commandInt(192, -1));
        m.put("DO_CHANGE_SPEED", commandLong(178, 1));
        m.put("DO_SET_HOME", commandLong(179, 1));
        m.put("DO_FENCE_ENABLE", commandLong(207, 1));
        m.put("PREFLIGHT_CALIBRATION", commandLong(241, 0));
        m.put("PREFLIGHT_REBOOT_SHUTDOWN", commandLong(246, 1));
        m.put("DO_SET_ROI_LOCATION", commandInt(195, 0));
        m.put("DO_MOUNT_CONTROL", commandLong(205, 10));
        m.put("DO_GIMBAL_MANAGER_PITCHYAW", commandLong(1000, 10));
        m.put("an unknown command", commandLong(31000, 1));
        msg_set_mode sm = new msg_set_mode();
        sm.custom_mode = 0;
        sm.base_mode = 1;
        m.put("SET_MODE", pack(sm));
        msg_param_set ps = new msg_param_set();
        ps.param_id = MavId.of("CRUISE_SPEED");
        ps.param_value = 5;
        m.put("PARAM_SET", pack(ps));
        msg_mission_count mc = new msg_mission_count();
        mc.count = 3;
        m.put("MISSION_COUNT", pack(mc));
        msg_mission_item_int mi = new msg_mission_item_int();
        mi.command = 16;
        m.put("MISSION_ITEM_INT", pack(mi));
        msg_mission_item mo = new msg_mission_item();
        mo.command = 16;
        m.put("MISSION_ITEM", pack(mo));
        m.put("MISSION_CLEAR_ALL", pack(new msg_mission_clear_all()));
        msg_mission_set_current cur = new msg_mission_set_current();
        cur.seq = 2;
        m.put("MISSION_SET_CURRENT", pack(cur));
        msg_mission_write_partial_list wp = new msg_mission_write_partial_list();
        wp.end_index = 2;
        m.put("MISSION_WRITE_PARTIAL_LIST", pack(wp));
        msg_set_position_target_global_int g = new msg_set_position_target_global_int();
        g.lat_int = 1;
        m.put("SET_POSITION_TARGET_GLOBAL_INT", pack(g));
        msg_set_position_target_local_ned l = new msg_set_position_target_local_ned();
        l.x = 1;
        m.put("SET_POSITION_TARGET_LOCAL_NED", pack(l));
        msg_set_attitude_target at = new msg_set_attitude_target();
        at.thrust = 0.5f;
        m.put("SET_ATTITUDE_TARGET", pack(at));
        msg_manual_control mcl = new msg_manual_control();
        mcl.x = 500;
        m.put("MANUAL_CONTROL", pack(mcl));
        msg_set_home_position sh = new msg_set_home_position();
        sh.latitude = 1;
        m.put("SET_HOME_POSITION", pack(sh));
        msg_set_gps_global_origin sg = new msg_set_gps_global_origin();
        sg.latitude = 1;
        m.put("SET_GPS_GLOBAL_ORIGIN", pack(sg));
        msg_adsb_vehicle ad = new msg_adsb_vehicle();
        ad.ICAO_address = 1;
        m.put("ADSB_VEHICLE", pack(ad));
        return m;
    }

    /** What only reads or keeps the link: passes while locked. */
    static Map<String, MAVLinkPacket> reading() {
        Map<String, MAVLinkPacket> m = new LinkedHashMap<>();
        m.put("HEARTBEAT", pack(new msg_heartbeat(0, (short) 6, (short) 8, (short) 0, (short) 4, (short) 3)));
        msg_param_request_read r = new msg_param_request_read();
        r.param_id = MavId.of("RCMAP_ROLL");
        r.param_index = -1;
        m.put("PARAM_REQUEST_READ", pack(r));
        m.put("PARAM_REQUEST_LIST", pack(new msg_param_request_list()));
        m.put("MISSION_REQUEST_LIST", pack(new msg_mission_request_list()));
        m.put("MISSION_REQUEST_INT", pack(new msg_mission_request_int()));
        msg_request_data_stream ds = new msg_request_data_stream();
        ds.req_message_rate = 4;
        ds.start_stop = 1;
        m.put("REQUEST_DATA_STREAM", pack(ds));
        m.put("SET_MESSAGE_INTERVAL", commandLong(511, 30));
        m.put("REQUEST_MESSAGE", commandLong(512, 148));
        m.put("REQUEST_MESSAGE (COMMAND_INT)", commandInt(512, 148));
        m.put("DISARM (COMMAND_LONG 400, 0)", commandLong(400, 0));
        return m;
    }

    @Test
    void everyMessageThatCouldMoveTheRoverIsRefusedWhileLockedAndCounted(@TempDir Path state) {
        RecordingWire wire = new RecordingWire();
        RoverLock lock = new RoverLock(state);
        assertTrue(lock.locked(), "no lock file: locked");
        FcLink fc = new FcLink(wire, lock); // not started: only what the test sends goes out
        List<String> leaked = new ArrayList<>();
        int n = 0;
        for (Map.Entry<String, MAVLinkPacket> e : moving().entrySet()) {
            int before = wire.written.size();
            boolean sent = fc.send(e.getValue());
            if (sent || wire.written.size() != before) leaked.add(e.getKey());
            n++;
            assertEquals(n, fc.refusedByLock(), e.getKey() + " counted");
        }
        assertEquals(List.of(), leaked, "messages the lock let through");
        assertEquals(0, wire.written.size());
        // the Pi's own ways out: the same choke point
        assertFalse(fc.sendOverride(new int[18]));
        assertFalse(fc.setMode(4));
        assertFalse(fc.armDisarm(true));
        assertFalse(fc.commandNoWait(183, 5, 1900, 0, 0, 0, 0, 0));
        assertEquals(0, wire.written.size());
        assertTrue(fc.refusedByLock(msg_rc_channels_override.MAVLINK_MSG_ID_RC_CHANNELS_OVERRIDE) >= 2);
    }

    @Test
    void theTunnelsFramesGoThroughTheSameChokePoint(@TempDir Path state) {
        RecordingWire wire = new RecordingWire();
        FcLink fc = new FcLink(wire, new RoverLock(state));
        for (Map.Entry<String, MAVLinkPacket> e : moving().entrySet()) {
            byte[] f = e.getValue().encodePacket();
            assertFalse(fc.sendFrame(f, 0, f.length), e.getKey());
        }
        assertEquals(0, wire.written.size());
        for (Map.Entry<String, MAVLinkPacket> e : reading().entrySet()) {
            byte[] f = e.getValue().encodePacket();
            assertTrue(fc.sendFrame(f, 0, f.length), e.getKey());
        }
        assertEquals(reading().size(), wire.written.size());
    }

    private static MAVLinkPacket forced(boolean arm, boolean asInt) {
        if (asInt) {
            msg_command_int c = new msg_command_int();
            c.command = 400;
            c.param1 = arm ? 1 : 0;
            c.param2 = LockRule.FORCE_MAGIC;
            return pack(c);
        }
        msg_command_long c = new msg_command_long();
        c.command = 400;
        c.param1 = arm ? 1 : 0;
        c.param2 = LockRule.FORCE_MAGIC;
        return pack(c);
    }

    @Test
    void theForceMagicNeverGoesOutLockedOrNot(@TempDir Path state) {
        RecordingWire wire = new RecordingWire();
        RoverLock lock = new RoverLock(state);
        FcLink fc = new FcLink(wire, lock);
        for (boolean locked : new boolean[]{true, false}) {
            lock.set(locked);
            for (boolean arm : new boolean[]{true, false}) {
                for (boolean asInt : new boolean[]{false, true}) {
                    MAVLinkPacket p = forced(arm, asInt);
                    assertFalse(fc.send(p), "forced " + (arm ? "arm" : "disarm") + (locked ? " locked" : " unlocked"));
                    byte[] f = p.encodePacket();
                    assertFalse(fc.sendFrame(f, 0, f.length));
                    assertTrue(LockRule.neverAllowed(p));
                }
            }
        }
        assertEquals(0, wire.written.size());
        lock.set(false);
        assertTrue(fc.armDisarm(true), "the Pi's own ARM: no force");
        assertEquals(0f, new msg_command_long(MavSession.pad(wire.written.get(0))).param2);
    }

    @Test
    void readsAndTheLinksOwnMessagesPassWhileLocked(@TempDir Path state) {
        RecordingWire wire = new RecordingWire();
        FcLink fc = new FcLink(wire, new RoverLock(state));
        for (Map.Entry<String, MAVLinkPacket> e : reading().entrySet()) assertTrue(fc.send(e.getValue()), e.getKey());
        assertEquals(reading().size(), wire.written.size());
        assertEquals(0, fc.refusedByLock());
        assertTrue(fc.armDisarm(false), "DISARM is never held back");
    }

    @Test
    void unlockedEverythingGoesAndTheLockFileDecides(@TempDir Path state) throws Exception {
        RecordingWire wire = new RecordingWire();
        RoverLock lock = new RoverLock(state);
        assertTrue(lock.set(false));
        assertEquals("unlocked", Files.readString(state.resolve(RoverLock.FILE)).trim());
        FcLink fc = new FcLink(wire, lock);
        for (Map.Entry<String, MAVLinkPacket> e : moving().entrySet()) assertTrue(fc.send(e.getValue()), e.getKey());
        assertEquals(moving().size(), wire.written.size());
        assertFalse(new RoverLock(state).locked(), "kept across a restart");
        lock.set(true);
        assertTrue(new RoverLock(state).locked());
        Files.writeString(state.resolve(RoverLock.FILE), "whatever");
        assertTrue(new RoverLock(state).locked(), "anything but 'unlocked' is locked");
        Files.writeString(state.resolve(RoverLock.FILE), "");
        assertTrue(new RoverLock(state).locked());
        assertTrue(new RoverLock(null).locked());
    }

    /** A 16-byte MAVLink id. */
    static final class MavId {
        static byte[] of(String s) {
            byte[] id = new byte[16];
            byte[] b = s.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            System.arraycopy(b, 0, id, 0, b.length);
            return id;
        }
    }
}
