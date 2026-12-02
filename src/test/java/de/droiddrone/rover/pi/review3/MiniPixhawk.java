package de.droiddrone.rover.pi.review3;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.Parser;
import com.MAVLink.common.msg_command_ack;
import com.MAVLink.common.msg_command_long;
import com.MAVLink.common.msg_global_position_int;
import com.MAVLink.common.msg_gps_raw_int;
import com.MAVLink.common.msg_param_request_read;
import com.MAVLink.common.msg_param_set;
import com.MAVLink.common.msg_param_value;
import com.MAVLink.common.msg_vfr_hud;
import com.MAVLink.minimal.msg_heartbeat;
import de.droiddrone.pc.setup.ardu.MavSession;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Review 3: a small made-up ArduRover Pixhawk for the review's tests (the package's own fakes are package-private):
 * heartbeats 10 a second with the mode and armed flag it is told, VFR_HUD, a 3D fix and a position when {@link #gps},
 * parameters by name, PARAM_SET kept and echoed, DO_SET_MODE and COMPONENT_ARM_DISARM taken and acknowledged, and every
 * message from the Pi kept. {@link #silent}: it says nothing (its USB out).
 */
final class MiniPixhawk implements MavSession.Wire {
    static final int SYSID = 1;
    final Map<String, Float> params = new ConcurrentHashMap<>();
    final List<MAVLinkPacket> fromPi = new CopyOnWriteArrayList<>();
    volatile int mode = 0;
    volatile boolean armed;
    volatile boolean gps = true;
    volatile boolean silent;
    /** When true, DO_SET_MODE is acknowledged but the heartbeat keeps the old mode (a refused change). */
    volatile boolean ignoreModes;
    volatile float groundspeed;
    private final BlockingQueue<byte[]> toPi = new LinkedBlockingQueue<>();
    private final Parser parser = new Parser();
    private volatile boolean open = true;
    private int seq;
    private final Thread beat;

    MiniPixhawk() {
        Object[] v = {"RCMAP_ROLL", 1, "RCMAP_THROTTLE", 2, "RCMAP_PITCH", 7, "RCMAP_YAW", 4, "RC1_REVERSED", 0, "RC2_REVERSED", 0,
                "WP_SPEED", 2, "RTL_SPEED", 0, "SPEED_MAX", 0, "CRUISE_SPEED", 2, "CRUISE_THROTTLE", 50};
        for (int i = 0; i < v.length; i += 2) params.put((String) v[i], ((Number) v[i + 1]).floatValue());
        beat = new Thread(this::beatLoop, "review3MiniPixhawk");
        beat.setDaemon(true);
        beat.start();
    }

    private void beatLoop() {
        while (open) {
            heartbeat();
            out(new msg_vfr_hud(0, groundspeed, 0, 0, (short) 90, 30, SYSID, 1, true).pack());
            if (gps) {
                out(new msg_gps_raw_int(0L, 600_000_000, 100_000_000, 10_000, 100, 100, 0, 0, (short) 3, (short) 12, 0, 0L, 0L, 0L, 0L, 0,
                        SYSID, 1, true).pack());
                out(new msg_global_position_int(0, 600_000_000, 100_000_000, 10_000, 0, (short) 0, (short) 0, (short) 0, 9000,
                        SYSID, 1, true).pack());
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    void heartbeat() {
        out(new msg_heartbeat(mode, (short) 10, (short) 3, (short) ((armed ? 128 : 0) | 1), (short) 4, (short) 3, SYSID, 1, true).pack());
    }

    synchronized void out(MAVLinkPacket p) {
        if (silent) return;
        p.seq = seq++ & 0xff;
        toPi.add(p.encodePacket());
    }

    @Override
    public void write(byte[] data) {
        for (byte b : data) {
            MAVLinkPacket p = parser.mavlink_parse_char(b & 0xff);
            if (p == null) continue;
            p = MavSession.pad(p);
            fromPi.add(p);
            if (silent) continue;
            answer(p);
        }
    }

    private void answer(MAVLinkPacket p) {
        if (p.msgid == msg_param_request_read.MAVLINK_MSG_ID_PARAM_REQUEST_READ) {
            String id = new msg_param_request_read(p).getParam_Id().trim();
            Float v = params.get(id);
            if (v != null) paramValue(id, v);
        } else if (p.msgid == msg_param_set.MAVLINK_MSG_ID_PARAM_SET) {
            msg_param_set ps = new msg_param_set(p);
            String id = ps.getParam_Id().trim();
            params.put(id, ps.param_value);
            paramValue(id, ps.param_value);
        } else if (p.msgid == msg_command_long.MAVLINK_MSG_ID_COMMAND_LONG) {
            msg_command_long c = new msg_command_long(p);
            int result = 0;
            if (c.command == 176) {
                if (!ignoreModes) mode = Math.round(c.param2);
            } else if (c.command == 400) {
                armed = c.param1 == 1f;
            }
            out(new msg_command_ack(c.command, (short) result, (short) 0, 0, (short) 255, (short) 1, SYSID, 1, true).pack());
            if (c.command == 176 || c.command == 400) heartbeat();
        }
    }

    private void paramValue(String id, float v) {
        byte[] name = new byte[16];
        byte[] b = id.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(b, 0, name, 0, Math.min(16, b.length));
        out(new msg_param_value(v, params.size(), 0, name, (short) 9, SYSID, 1, true).pack());
    }

    /** DO_SET_MODE asks of this mode from the Pi so far. */
    long modeAsks(int m) {
        return commands(176).stream().filter(c -> Math.round(c.param2) == m).count();
    }

    List<msg_command_long> commands(int command) {
        return fromPi.stream().filter(p -> p.msgid == msg_command_long.MAVLINK_MSG_ID_COMMAND_LONG).map(msg_command_long::new)
                .filter(c -> c.command == command).toList();
    }

    List<MAVLinkPacket> sent(int msgId) {
        return fromPi.stream().filter(p -> p.msgid == msgId).toList();
    }

    @Override
    public int read(byte[] buf, int timeoutMs) throws java.io.IOException {
        if (!open) return -1;
        try {
            byte[] first = toPi.poll(timeoutMs, TimeUnit.MILLISECONDS);
            if (first == null) return open ? 0 : -1;
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            b.write(first);
            byte[] more;
            while (b.size() < buf.length - 300 && (more = toPi.poll()) != null) b.write(more);
            byte[] all = b.toByteArray();
            int n = Math.min(all.length, buf.length);
            System.arraycopy(all, 0, buf, 0, n);
            return n;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return -1;
        }
    }

    @Override
    public void close() {
        open = false;
        beat.interrupt();
    }
}
