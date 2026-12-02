package de.droiddrone.pc.rover.setup;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.Parser;
import com.MAVLink.common.msg_command_ack;
import com.MAVLink.common.msg_command_long;
import com.MAVLink.common.msg_file_transfer_protocol;
import com.MAVLink.common.msg_param_request_list;
import com.MAVLink.common.msg_param_request_read;
import com.MAVLink.common.msg_param_set;
import com.MAVLink.common.msg_param_value;
import com.MAVLink.common.msg_statustext;
import com.MAVLink.minimal.msg_heartbeat;
import de.droiddrone.pc.setup.ardu.MavSession;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * A made-up ArduRover 4.7 Pixhawk on the far end of a {@link MavSession.Wire}, for the rover setup's tests: a rover's
 * heartbeat (MAV_TYPE 10), a factory-fresh parameter list (RoverBoards) whose hidden groups show once their enable is
 * written - the network's addresses only after a restart, as may be on the real board - parameter reads and writes,
 * commands answered (and kept), MAVLink FTP on a folder tree in memory, and the switch script's lines. Names and
 * numbers are made up or ArduPilot's own; no real board is touched.
 */
public final class FakeRoverBoard implements MavSession.Wire {
    public final Map<String, Float> params = new ConcurrentHashMap<>();
    private final List<String> order = new CopyOnWriteArrayList<>();
    public final List<float[]> commands = new CopyOnWriteArrayList<>();
    /** Answers to COMMAND_LONG by command (default 0 = accepted). */
    public final Map<Integer, Integer> results = new ConcurrentHashMap<>();
    /** The card: path -> bytes; folders as path -> null. */
    public final Map<String, byte[]> files = new ConcurrentHashMap<>();
    public final List<String> folders = new CopyOnWriteArrayList<>();
    public volatile boolean armed;
    public volatile int sysId = 1, mavType = 10;
    public volatile int sets, restarts;
    /** A parameter that keeps its value whatever is set. */
    public volatile String stuck;
    /** The scripts the board runs now (names), and whether the scripts start at all (SCR_ENABLE read at the start). */
    public final List<String> running = new CopyOnWriteArrayList<>();
    private volatile boolean scripting;
    private final BlockingQueue<byte[]> out = new LinkedBlockingQueue<>();
    private final Parser parser = new Parser();
    private volatile boolean closed;
    private Thread beat;
    private final Map<String, Float> hidden = RoverBoards.hidden();

    public FakeRoverBoard() {
        for (Map.Entry<String, Float> e : RoverBoards.fresh().entrySet()) put(e.getKey(), e.getValue());
        folders.add("/APM");
        startBeat();
    }

    /** The same board on USB again (after its session closed it: a restart, a new search). */
    public synchronized FakeRoverBoard reopen() {
        if (!closed) return this;
        closed = false;
        out.clear();
        startBeat();
        return this;
    }

    private void startBeat() {
        beat = new Thread(() -> {
            while (!closed) {
                emit(new msg_heartbeat(4, (short) mavType, (short) 3, (short) (armed ? 128 | 1 : 1), (short) 3, (short) 3, sysId, 1, true).pack());
                tick();
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "fakeRoverBoard");
        beat.setDaemon(true);
        beat.start();
    }

    /** The outputs 1-16 now (index = output). */
    public final int[] outputs = new int[17];
    /** The switch script's switches: front diff, rear diff (on, latched, high since ms). */
    private final boolean[] on = new boolean[2], latched = new boolean[2];
    private final long[] since = new long[2];
    private static final int[] SWITCH_RC = {3, 4}, SWITCH_FN = {94, 95};
    /** Every override frame that came (8 channels each). */
    public final List<int[]> overrides = new CopyOnWriteArrayList<>();
    /** Motor tests: {order, type, value, seconds}. */
    public final List<float[]> motorTests = new CopyOnWriteArrayList<>();
    private volatile long testUntil;
    private volatile int testOutput, testValue;

    /** Ten times a second, after the heartbeat: the outputs as ArduRover would set them, streamed. */
    void tick() {
        int[] o = new int[17];
        for (int n = 1; n <= 16; n++) {
            Float f = params.get("SERVO" + n + "_FUNCTION");
            int fn = f == null ? 0 : Math.round(f);
            Float trim = params.get("SERVO" + n + "_TRIM");
            o[n] = fn == 26 || fn == 70 ? (trim == null ? 1500 : Math.round(trim)) : 0;
            for (int i = 0; i < SWITCH_RC.length; i++) {
                if (fn == SWITCH_FN[i] && running.contains(SwitchScript.NAME)) o[n] = switchEnd(n, on[i]);
            }
            if (fn == 55) o[n] = rc5;
        }
        if (de.droiddrone.pc.MonoClock.ms() < testUntil) o[testOutput] = testValue;
        synchronized (outputs) {
            System.arraycopy(o, 0, outputs, 0, 17);
        }
        emit(new com.MAVLink.common.msg_servo_output_raw(0, o[1], o[2], o[3], o[4], o[5], o[6], o[7], o[8], (short) 0, o[9], o[10], o[11],
                o[12], o[13], o[14], o[15], o[16], sysId, 1, true).pack());
    }

    private int switchEnd(int n, boolean isOn) {
        Float mn = params.get("SERVO" + n + "_MIN"), mx = params.get("SERVO" + n + "_MAX"), rev = params.get("SERVO" + n + "_REVERSED");
        int off = mn == null ? 1100 : Math.round(mn), onUs = mx == null ? 1900 : Math.round(mx);
        if (rev != null && rev == 1) {
            int t = off;
            off = onUs;
            onUs = t;
        }
        return isOn ? onUs : off;
    }

    private volatile int rc5;

    private void put(String name, float v) {
        if (!params.containsKey(name)) order.add(name);
        params.put(name, v);
    }

    synchronized void emit(MAVLinkPacket p) {
        out.add(p.encodePacket());
    }

    public void text(String t) {
        emit(new msg_statustext((short) 6, t.getBytes(StandardCharsets.US_ASCII), 0, (short) 0, sysId, 1, true).pack());
    }

    /** A restart: what waits for one shows, the scripts start again if SCR_ENABLE is on. */
    public void restart() {
        restarts++;
        if (on("NET_ENABLE")) for (Map.Entry<String, Float> e : RoverBoards.netAddressDefaults().entrySet()) if (!params.containsKey(e.getKey())) put(e.getKey(), e.getValue());
        scripting = on("SCR_ENABLE");
        startScripts();
    }

    private boolean on(String name) {
        Float v = params.get(name);
        return v != null && v != 0;
    }

    void startScripts() {
        running.clear();
        if (!scripting) return;
        for (String f : files.keySet()) {
            if (f.startsWith(SwitchScript.CARD_DIR + "/") && f.endsWith(".lua")) {
                String n = f.substring(SwitchScript.CARD_DIR.length() + 1);
                running.add(n);
                if (n.equals(SwitchScript.NAME)) text(SwitchScript.READY);
            }
        }
    }

    @Override
    public void write(byte[] data) throws java.io.IOException {
        if (closed) throw new java.io.IOException("write failed");
        for (byte b : data) {
            MAVLinkPacket p = parser.mavlink_parse_char(b & 0xff);
            if (p != null) handle(MavSession.pad(p));
        }
    }

    void handle(MAVLinkPacket p) {
        switch (p.msgid) {
            case msg_param_request_list.MAVLINK_MSG_ID_PARAM_REQUEST_LIST -> {
                List<String> names = new ArrayList<>(order);
                for (int i = 0; i < names.size(); i++) value(names.get(i), i, names.size());
            }
            case msg_param_request_read.MAVLINK_MSG_ID_PARAM_REQUEST_READ -> {
                msg_param_request_read r = new msg_param_request_read(p);
                List<String> names = new ArrayList<>(order);
                if (r.param_index >= 0) {
                    if (r.param_index < names.size()) value(names.get(r.param_index), r.param_index, names.size());
                } else if (params.containsKey(r.getParam_Id())) {
                    value(r.getParam_Id(), names.indexOf(r.getParam_Id()), names.size());
                }
            }
            case msg_param_set.MAVLINK_MSG_ID_PARAM_SET -> {
                msg_param_set s = new msg_param_set(p);
                String n = s.getParam_Id();
                sets++;
                if (!params.containsKey(n)) return; // ArduPilot says nothing for a name it hasn't
                if (!n.equals(stuck)) params.put(n, s.param_value);
                if (s.param_value != 0) { // an enable on: its group shows (the network's addresses after a restart)
                    for (Map.Entry<String, Float> h : hidden.entrySet()) {
                        String en = RoverPlan.shownBy(h.getKey());
                        if (n.equals(en) || n.equals("NET_ENABLE") && en != null && en.startsWith("NET_")) {
                            if (!params.containsKey(h.getKey())) put(h.getKey(), h.getValue());
                        }
                    }
                }
                List<String> names = new ArrayList<>(order);
                value(n, names.indexOf(n), names.size());
            }
            case msg_command_long.MAVLINK_MSG_ID_COMMAND_LONG -> {
                msg_command_long c = new msg_command_long(p);
                commands.add(new float[]{c.command, c.param1, c.param2, c.param3, c.param4, c.param5, c.param6, c.param7});
                int result = results.getOrDefault(c.command, 0);
                emit(new msg_command_ack(c.command, (short) result, (short) 0, 0, (short) 255, (short) 190, sysId, 1, true).pack());
                if (result == 0) command(c);
            }
            case msg_file_transfer_protocol.MAVLINK_MSG_ID_FILE_TRANSFER_PROTOCOL -> ftp(new msg_file_transfer_protocol(p));
            default -> other(p);
        }
    }

    /** Its identity as AUTOPILOT_VERSION says it: the chip's id (made up) and the board id (53, a Pixhawk 6X). */
    public volatile long uid = 0x0123456789ABCDEFL;
    public volatile int boardId = 53;

    /** An accepted command's effect. */
    void command(msg_command_long c) {
        if (c.command == 512 && Math.round(c.param1) == com.MAVLink.common.msg_autopilot_version.MAVLINK_MSG_ID_AUTOPILOT_VERSION) {
            short[] uid2 = new short[18];
            for (int i = 0; i < 8; i++) uid2[i] = (short) (uid >>> (8 * i) & 0xff);
            emit(new com.MAVLink.common.msg_autopilot_version(0, uid, 0x04070300L, 0, 0, (long) boardId << 16, 0, 0, new short[8], new short[8],
                    new short[8], uid2, sysId, 1, true).pack());
        }
        if (c.command == RoverTools.MAV_CMD_DO_MOTOR_TEST) {
            motorTests.add(new float[]{c.param1, c.param2, c.param3, c.param4});
            int fn = Math.round(c.param1) == RoverTools.TEST_THROTTLE ? 70 : 26;
            for (int n = 1; n <= 16; n++) {
                Float f = params.get("SERVO" + n + "_FUNCTION");
                if (f != null && Math.round(f) == fn) testOutput = n;
            }
            testValue = Math.round(c.param2) == RoverTools.TYPE_PWM ? Math.round(c.param3) : 1500 + Math.round(c.param3 * 4);
            testUntil = de.droiddrone.pc.MonoClock.ms() + Math.round(c.param4 * 1000);
        }
        if (c.command == RoverTools.MAV_CMD_FIXED_MAG_CAL_YAW && on("COMPASS_USE")) {
            params.put("COMPASS_OFS_X", 4.8f + c.param1 / 100);
            params.put("COMPASS_OFS_Y", 13.3f);
            params.put("COMPASS_OFS_Z", -18f);
        }
        if (c.command == SwitchScript.MAV_CMD_SCRIPTING && Math.round(c.param1) == SwitchScript.SCRIPTING_RESTART) startScripts();
        if (c.command == 246 && Math.round(c.param1) == 1) restart();
    }

    /** SET_MODE messages that came (custom mode each): a setup page asks none. */
    public final List<Long> setModes = new CopyOnWriteArrayList<>();

    /** RC overrides from system 255: the switch script's channels and the lights' pass-through. */
    void other(MAVLinkPacket p) {
        if (p.msgid == com.MAVLink.common.msg_set_mode.MAVLINK_MSG_ID_SET_MODE) setModes.add(new com.MAVLink.common.msg_set_mode(p).custom_mode);
        if (p.msgid != com.MAVLink.common.msg_rc_channels_override.MAVLINK_MSG_ID_RC_CHANNELS_OVERRIDE || p.sysid != 255) return;
        com.MAVLink.common.msg_rc_channels_override o = new com.MAVLink.common.msg_rc_channels_override(p);
        int[] ch = {o.chan1_raw, o.chan2_raw, o.chan3_raw, o.chan4_raw, o.chan5_raw, o.chan6_raw, o.chan7_raw, o.chan8_raw};
        overrides.add(ch);
        long now = de.droiddrone.pc.MonoClock.ms();
        if (ch[4] != 65535 && ch[4] != 0) rc5 = ch[4];
        if (!running.contains(SwitchScript.NAME)) return;
        for (int i = 0; i < SWITCH_RC.length; i++) {
            int pwm = ch[SWITCH_RC[i] - 1];
            if (pwm == 65535) continue;
            if (latched[i]) {
                if (pwm < 1600) latched[i] = false;
            } else if (pwm > 1800) {
                if (since[i] == 0) since[i] = now;
                else if (now - since[i] >= 60) {
                    latched[i] = true;
                    on[i] = !on[i];
                    since[i] = 0;
                }
            } else {
                since[i] = 0;
            }
        }
    }

    // ------------------------------------------------------------------ MAVLink FTP

    private final Map<Integer, String> sessions = new ConcurrentHashMap<>();
    /** Requests answered (opcode each), for the tests. */
    public final List<Integer> ftpOps = new CopyOnWriteArrayList<>();
    /** Every n-th FTP answer lost on the way (0: none) - the client asks again. */
    public volatile int dropFtpEvery;
    private int ftpCount;

    private void ftp(msg_file_transfer_protocol m) {
        short[] pl = m.payload;
        int seq = (pl[0] & 0xff) | (pl[1] & 0xff) << 8, session = pl[2] & 0xff, op = pl[3] & 0xff, size = pl[4] & 0xff;
        long offset = (pl[8] & 0xffL) | (pl[9] & 0xffL) << 8 | (pl[10] & 0xffL) << 16 | (pl[11] & 0xffL) << 24;
        byte[] data = new byte[size];
        for (int i = 0; i < size && i < 239; i++) data[i] = (byte) pl[12 + i];
        String path = new String(data, StandardCharsets.US_ASCII);
        ftpOps.add(op);
        byte[] reply;
        int rSession = session;
        boolean ack = true;
        switch (op) {
            case MavFtp.RESET, MavFtp.TERMINATE -> {
                if (op == MavFtp.RESET) sessions.clear(); else sessions.remove(session);
                reply = new byte[0];
            }
            case MavFtp.LIST -> {
                if (!folders.contains(path)) {
                    ack = false;
                    reply = new byte[]{MavFtp.NOT_FOUND};
                    break;
                }
                List<String> entries = new ArrayList<>();
                for (String f : folders) if (parent(f).equals(path)) entries.add("D" + f.substring(path.length() + 1));
                for (Map.Entry<String, byte[]> f : files.entrySet()) {
                    if (parent(f.getKey()).equals(path)) entries.add("F" + f.getKey().substring(path.length() + 1) + "\t" + f.getValue().length);
                }
                java.util.Collections.sort(entries);
                if (offset >= entries.size()) {
                    ack = false;
                    reply = new byte[]{MavFtp.EOF};
                    break;
                }
                StringBuilder sb = new StringBuilder();
                for (int i = (int) offset; i < entries.size() && sb.length() + entries.get(i).length() + 1 < 239; i++) sb.append(entries.get(i)).append('\0');
                reply = sb.toString().getBytes(StandardCharsets.US_ASCII);
            }
            case MavFtp.MKDIR -> {
                if (folders.contains(path)) {
                    ack = false;
                    reply = new byte[]{MavFtp.FAIL_ERRNO, MavFtp.ERRNO_EXISTS};
                } else if (!folders.contains(parent(path))) {
                    ack = false;
                    reply = new byte[]{MavFtp.FAIL_ERRNO, MavFtp.ERRNO_NOT_FOUND};
                } else {
                    folders.add(path);
                    reply = new byte[0];
                }
            }
            case MavFtp.CREATE -> {
                if (!folders.contains(parent(path))) {
                    ack = false;
                    reply = new byte[]{MavFtp.FAIL_ERRNO, MavFtp.ERRNO_NOT_FOUND};
                    break;
                }
                files.put(path, new byte[0]);
                rSession = sessions.size() + 1;
                sessions.put(rSession, path);
                reply = new byte[0];
            }
            case MavFtp.OPEN_RO -> {
                byte[] f = files.get(path);
                if (f == null) {
                    ack = false;
                    reply = new byte[]{MavFtp.FAIL_ERRNO, MavFtp.ERRNO_NOT_FOUND};
                    break;
                }
                rSession = sessions.size() + 1;
                sessions.put(rSession, path);
                reply = new byte[]{(byte) f.length, (byte) (f.length >> 8), (byte) (f.length >> 16), 0};
            }
            case MavFtp.WRITE -> {
                String f = sessions.get(session);
                byte[] old = files.get(f);
                byte[] grown = java.util.Arrays.copyOf(old, Math.max(old.length, (int) offset + size));
                System.arraycopy(data, 0, grown, (int) offset, size);
                files.put(f, grown);
                reply = new byte[0];
            }
            case MavFtp.READ -> {
                byte[] f = files.get(sessions.get(session));
                if (offset >= f.length) {
                    ack = false;
                    reply = new byte[]{MavFtp.EOF};
                    break;
                }
                reply = java.util.Arrays.copyOfRange(f, (int) offset, (int) Math.min(f.length, offset + size));
            }
            case MavFtp.REMOVE -> {
                if (files.remove(path) == null) {
                    ack = false;
                    reply = new byte[]{MavFtp.FAIL_ERRNO, MavFtp.ERRNO_NOT_FOUND};
                } else {
                    reply = new byte[0];
                }
            }
            default -> {
                ack = false;
                reply = new byte[]{7};
            }
        }
        if (dropFtpEvery > 0 && ++ftpCount % dropFtpEvery == 0) return; // lost: asked again with the same number
        short[] r = new short[251];
        int s = (seq + 1) & 0xffff;
        r[0] = (short) (s & 0xff);
        r[1] = (short) (s >> 8);
        r[2] = (short) rSession;
        r[3] = (short) (ack ? MavFtp.ACK : MavFtp.NAK);
        r[4] = (short) reply.length;
        r[5] = (short) op;
        for (int i = 0; i < 4; i++) r[8 + i] = (short) (offset >> (8 * i) & 0xff);
        for (int i = 0; i < reply.length; i++) r[12 + i] = (short) (reply[i] & 0xff);
        emit(new msg_file_transfer_protocol((short) 0, (short) 255, (short) 190, r, sysId, 1, true).pack());
    }

    private static String parent(String path) {
        int i = path.lastIndexOf('/');
        return i <= 0 ? (i == 0 ? "/" : "") : path.substring(0, i);
    }

    private void value(String name, int index, int count) {
        emit(new msg_param_value(params.get(name), count, index, id16(name), (short) 9, sysId, 1, true).pack());
    }

    private static byte[] id16(String name) {
        byte[] id = new byte[16];
        byte[] b = name.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(b, 0, id, 0, Math.min(16, b.length));
        return id;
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
