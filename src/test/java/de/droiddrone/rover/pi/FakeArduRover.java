package de.droiddrone.rover.pi;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.Parser;
import com.MAVLink.common.msg_attitude;
import com.MAVLink.common.msg_autopilot_version;
import com.MAVLink.common.msg_command_ack;
import com.MAVLink.common.msg_command_long;
import com.MAVLink.common.msg_param_request_read;
import com.MAVLink.common.msg_param_value;
import com.MAVLink.common.msg_rc_channels_override;
import com.MAVLink.common.msg_servo_output_raw;
import com.MAVLink.common.msg_sys_status;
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
 * A made-up ArduRover Pixhawk on the other end of a {@link MavSession.Wire}, as ArduRover 4.7 answers a ground
 * station: heartbeats (MAV_TYPE 10, ArduPilot, system 1), parameters on request, AUTOPILOT_VERSION 4.7.3 on
 * REQUEST_MESSAGE, DO_SET_MODE and COMPONENT_ARM_DISARM taken and acknowledged, every message from the Pi kept for
 * the test to look at. No physics: the mode and armed flag are what it was told.
 */
final class FakeArduRover implements MavSession.Wire {
    static final int SYSID = 1;
    final Map<String, Float> params = new ConcurrentHashMap<>(Map.of("RCMAP_ROLL", 1f, "RCMAP_THROTTLE", 2f, "RCMAP_PITCH", 7f, "RCMAP_YAW", 4f,
            "RC1_REVERSED", 0f, "RC2_REVERSED", 0f, "RC3_OPTION", 0f, "RC4_OPTION", 0f, "RC5_OPTION", 0f, "RC6_OPTION", 0f));
    final List<MAVLinkPacket> fromPi = new CopyOnWriteArrayList<>();
    /** Each message from the Pi with the time it came (monotonic ms), same order as fromPi. */
    final List<long[]> fromPiAt = new CopyOnWriteArrayList<>();
    volatile int mode = 0; // MANUAL
    volatile boolean armed;
    /** Arming answers this (0 accepted); the vehicle arms only when 0. */
    volatile int armResult = 0;
    /** Modes it refuses (DENIED, the mode unchanged). */
    final java.util.Set<Integer> refusedModes = ConcurrentHashMap.newKeySet();
    volatile long heartbeatMs = 200;
    /** Its ground speed (VFR_HUD), m/s - the bench's walk stands it still (0) so a diff may be moved. */
    volatile float groundspeed = 1.25f;
    volatile boolean answerParams = true;

    {
        for (int i = 1; i <= 8; i++) params.put("SERVO" + i + "_FUNCTION", i == 1 ? 26f : i == 2 ? 70f : 0f);
    }
    /** Its outputs 1-8 as SERVO_OUTPUT_RAW says them. */
    volatile int[] servo = {1500, 1500, 1100, 1900, 1000, 1500, 0, 0};
    /** Says nothing at all (a Pixhawk rebooting, its USB out). */
    volatile boolean silent;
    /** Override frames whose steering or throttle channel (by RCMAP) was not a stick value 1000..2000 - 0 above all. */
    final java.util.concurrent.atomic.AtomicInteger badStickFields = new java.util.concurrent.atomic.AtomicInteger();
    private final BlockingQueue<byte[]> toPi = new LinkedBlockingQueue<>();
    private final Parser parser = new Parser();
    private volatile boolean open = true;
    private int seq;
    private final Thread beat;

    FakeArduRover() {
        beat = new Thread(this::beatLoop, "fakeArduRover");
        beat.setDaemon(true);
        beat.start();
    }

    private void beatLoop() {
        while (open) {
            heartbeat();
            int[] o = servo;
            out(new msg_servo_output_raw(0, o[0], o[1], o[2], o[3], o[4], o[5], o[6], o[7], (short) 0, 0, 0, 0, 0, 0, 0, 0, 0, SYSID, 1, true).pack());
            out(new msg_attitude(0, 0.01f, -0.02f, (float) Math.toRadians(90), 0, 0, 0, SYSID, 1, true).pack());
            out(new msg_vfr_hud(0, groundspeed, 0, 0, (short) 90, 30, SYSID, 1, true).pack());
            out(new msg_sys_status(0, 0, 0, 0, 12400, (short) -1, 0, 0, 0, 0, 0, 0, (byte) 80, 0, 0, 0, SYSID, 1, true).pack());
            try {
                Thread.sleep(heartbeatMs);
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
        long now = FcLink.now();
        for (byte b : data) {
            MAVLinkPacket p = parser.mavlink_parse_char(b & 0xff);
            if (p == null) continue;
            p = MavSession.pad(p);
            fromPi.add(p);
            fromPiAt.add(new long[]{now});
            if (p.msgid == msg_rc_channels_override.MAVLINK_MSG_ID_RC_CHANNELS_OVERRIDE) {
                int[] f = fields(new msg_rc_channels_override(p));
                int st = Math.round(params.getOrDefault("RCMAP_ROLL", 1f)), th = Math.round(params.getOrDefault("RCMAP_THROTTLE", 3f));
                if (f[st - 1] < 1000 || f[st - 1] > 2000 || f[th - 1] < 1000 || f[th - 1] > 2000) badStickFields.incrementAndGet();
            }
            if (silent) continue;
            answer(p);
        }
    }

    private void answer(MAVLinkPacket p) {
        if (p.msgid == msg_param_request_read.MAVLINK_MSG_ID_PARAM_REQUEST_READ && answerParams) {
            String id = new msg_param_request_read(p).getParam_Id().trim();
            Float v = params.get(id);
            if (v != null) {
                byte[] name = new byte[16];
                byte[] b = id.getBytes(StandardCharsets.US_ASCII);
                System.arraycopy(b, 0, name, 0, b.length);
                out(new msg_param_value(v, params.size(), 0, name, (short) 9, SYSID, 1, true).pack());
            }
        } else if (p.msgid == msg_command_long.MAVLINK_MSG_ID_COMMAND_LONG) {
            msg_command_long c = new msg_command_long(p);
            int result = 0;
            switch (c.command) {
                case 512 -> {
                    if (Math.round(c.param1) == msg_autopilot_version.MAVLINK_MSG_ID_AUTOPILOT_VERSION) {
                        msg_autopilot_version v = new msg_autopilot_version();
                        v.flight_sw_version = (4L << 24) | (7L << 16) | (3L << 8);
                        v.sysid = SYSID;
                        v.compid = 1;
                        v.isMavlink2 = true;
                        out(v.pack());
                    }
                }
                case 176 -> {
                    int m = Math.round(c.param2);
                    if (refusedModes.contains(m)) result = 2;
                    else mode = m;
                }
                case 400 -> {
                    if (c.param1 == 1f) {
                        result = armResult;
                        if (result == 0) armed = true;
                    } else {
                        armed = false;
                    }
                }
                default -> {
                }
            }
            out(new msg_command_ack(c.command, (short) result, (short) 0, 0, (short) 255, (short) 1, SYSID, 1, true).pack());
            if (c.command == 176 || c.command == 400) heartbeat(); // ArduPilot's heartbeat shows it soon after
        }
    }

    // ------------------------------------------------------------------ what the Pi sent

    List<MAVLinkPacket> sent(int msgId) {
        return fromPi.stream().filter(p -> p.msgid == msgId).toList();
    }

    List<msg_command_long> commands(int command) {
        return sent(msg_command_long.MAVLINK_MSG_ID_COMMAND_LONG).stream().map(msg_command_long::new).filter(c -> c.command == command).toList();
    }

    List<msg_rc_channels_override> overrides() {
        return sent(msg_rc_channels_override.MAVLINK_MSG_ID_RC_CHANNELS_OVERRIDE).stream().map(msg_rc_channels_override::new).toList();
    }

    msg_rc_channels_override lastOverride() {
        List<msg_rc_channels_override> o = overrides();
        return o.isEmpty() ? null : o.get(o.size() - 1);
    }

    static int[] fields(msg_rc_channels_override o) {
        return new int[]{o.chan1_raw, o.chan2_raw, o.chan3_raw, o.chan4_raw, o.chan5_raw, o.chan6_raw, o.chan7_raw, o.chan8_raw,
                o.chan9_raw, o.chan10_raw, o.chan11_raw, o.chan12_raw, o.chan13_raw, o.chan14_raw, o.chan15_raw, o.chan16_raw,
                o.chan17_raw, o.chan18_raw};
    }

    // ------------------------------------------------------------------ the wire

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
