package de.droiddrone.pc.rover.setup;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.Parser;
import com.MAVLink.common.msg_autopilot_version;
import com.MAVLink.common.msg_command_ack;
import com.MAVLink.common.msg_command_long;
import com.MAVLink.common.msg_param_request_list;
import com.MAVLink.common.msg_param_set;
import com.MAVLink.common.msg_param_value;
import com.MAVLink.minimal.msg_heartbeat;
import de.droiddrone.pc.setup.ardu.MavSession;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * A made-up Pixhawk 6X as it may come from the factory with PX4 on it, on the far end of a {@link MavSession.Wire}:
 * PX4's heartbeat (MAV_AUTOPILOT 12) with its airframe's vehicle type (a quad, 2, or a rover airframe, 10),
 * AUTOPILOT_VERSION as PX4 fills it (PX4 1.15.4; board_version = its USB product id 0x0035, the upper 16 bits 0 - not
 * ArduPilot's board id), a few of PX4's own parameter names, every command acknowledged and kept, every PARAM_SET
 * kept. Numbers made up or PX4's own; no real board is touched.
 */
public final class MadeUpPx4Board implements MavSession.Wire {
    public static final int AUTOPILOT_PX4 = 12;
    /** PX4 1.15.4, AUTOPILOT_VERSION's numbering (major, minor, patch, 0xff = a release). */
    public static final long PX4_VERSION = (1L << 24) | (15L << 16) | (4L << 8) | 0xff;
    /** What PX4 sends as board_version: CONFIG_CDCACM_PRODUCTID, 0x0035 on the 6X. */
    public static final long BOARD_VERSION = 0x35;

    public volatile int mavType = 2, sysId = 1;
    public volatile boolean armed;
    public final List<float[]> commands = new CopyOnWriteArrayList<>();
    public final List<String> paramSets = new CopyOnWriteArrayList<>();
    private final Map<String, Float> params = new LinkedHashMap<>(Map.of("MAV_SYS_ID", 1f, "SYS_AUTOSTART", 4001f, "COM_RC_IN_MODE", 0f));
    private final BlockingQueue<byte[]> out = new LinkedBlockingQueue<>();
    private final Parser parser = new Parser();
    private volatile boolean closed;
    private final Thread beat;

    public MadeUpPx4Board() {
        beat = new Thread(() -> {
            while (!closed) {
                emit(new msg_heartbeat(0, (short) mavType, (short) AUTOPILOT_PX4, (short) (armed ? 128 | 1 : 1), (short) 3, (short) 3,
                        sysId, 1, true).pack());
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "madeUpPx4");
        beat.setDaemon(true);
        beat.start();
    }

    public boolean closed() {
        return closed;
    }

    private void emit(MAVLinkPacket p) {
        out.add(p.encodePacket());
    }

    @Override
    public void write(byte[] data) throws java.io.IOException {
        if (closed) throw new java.io.IOException("write failed");
        for (byte b : data) {
            MAVLinkPacket p = parser.mavlink_parse_char(b & 0xff);
            if (p != null) handle(MavSession.pad(p));
        }
    }

    private void handle(MAVLinkPacket p) {
        switch (p.msgid) {
            case msg_command_long.MAVLINK_MSG_ID_COMMAND_LONG -> {
                msg_command_long c = new msg_command_long(p);
                commands.add(new float[]{c.command, c.param1, c.param2, c.param3, c.param4, c.param5, c.param6, c.param7});
                emit(new msg_command_ack(c.command, (short) 0, (short) 0, 0, (short) 255, (short) 190, sysId, 1, true).pack());
                if (c.command == 512 && Math.round(c.param1) == msg_autopilot_version.MAVLINK_MSG_ID_AUTOPILOT_VERSION) {
                    short[] uid2 = new short[18];
                    for (int i = 0; i < 18; i++) uid2[i] = (short) (0x40 + i);
                    emit(new msg_autopilot_version(0, 0x0FEDCBA987654321L, PX4_VERSION, PX4_VERSION, 0, BOARD_VERSION, 0, 0, new short[8],
                            new short[8], new short[8], uid2, sysId, 1, true).pack());
                }
            }
            case msg_param_request_list.MAVLINK_MSG_ID_PARAM_REQUEST_LIST -> {
                int i = 0;
                for (Map.Entry<String, Float> e : params.entrySet()) value(e.getKey(), e.getValue(), i++);
            }
            case msg_param_set.MAVLINK_MSG_ID_PARAM_SET -> paramSets.add(new msg_param_set(p).getParam_Id());
            default -> {
            }
        }
    }

    private void value(String name, float v, int index) {
        byte[] id = new byte[16];
        byte[] b = name.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(b, 0, id, 0, Math.min(16, b.length));
        emit(new msg_param_value(v, params.size(), index, id, (short) 9, sysId, 1, true).pack());
    }

    @Override
    public int read(byte[] buf, int timeoutMs) {
        if (closed) return -1;
        byte[] chunk;
        try {
            chunk = out.poll(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            return 0;
        }
        if (chunk == null) return 0;
        int n = Math.min(buf.length, chunk.length);
        System.arraycopy(chunk, 0, buf, 0, n);
        if (n < chunk.length) out.add(java.util.Arrays.copyOfRange(chunk, n, chunk.length));
        return n;
    }

    @Override
    public void close() {
        closed = true;
        beat.interrupt();
    }
}
