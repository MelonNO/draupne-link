package de.droiddrone.rover.pi;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.Parser;
import com.MAVLink.common.msg_autopilot_version;
import com.MAVLink.common.msg_command_ack;
import com.MAVLink.common.msg_command_long;
import com.MAVLink.common.msg_gps_raw_int;
import com.MAVLink.common.msg_param_request_read;
import com.MAVLink.common.msg_param_value;
import com.MAVLink.common.msg_rc_channels_override;
import com.MAVLink.common.msg_servo_output_raw;
import com.MAVLink.common.msg_vfr_hud;
import com.MAVLink.minimal.msg_heartbeat;
import de.droiddrone.common.FcInfo;
import de.droiddrone.pc.setup.ardu.MavSession;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * The Pi's MAVLink link to the rover's Pixhawk (ArduRover) over a {@link MavSession.Wire}: USB serial, UDP or TCP
 * ({@link FcWires}). The Pi is the Pixhawk's ground station, as the phone is a drone's:
 * <ul>
 *   <li>source system {@value #GCS_SYSID}, component {@value #GCS_COMPID} - the phone's (Mavlink.java: the PC's Config
 *       gives mavlinkGcsSysId 255, its componentId is 1). ArduPilot takes RC_CHANNELS_OVERRIDE only from its ground
 *       station's system id: MAV_GCS_SYSID (4.7; SYSID_MYGCS before) must be 255, its default.</li>
 *   <li>Every message is addressed to the system id of the Pixhawk's own heartbeat (a heartbeat of a type other than a
 *       ground station's and an autopilot other than INVALID: MavlinkSniff.isFlightController), component 1; messages
 *       of other systems are ignored.</li>
 *   <li>A ground station heartbeat once a second (ArduPilot's GCS failsafe, FS_GCS_ENABLE, fires when the Pi stops).</li>
 *   <li>The telemetry asked for with SET_MESSAGE_INTERVAL, as the phone asks (asked again while a message stays away),
 *       AUTOPILOT_VERSION with REQUEST_MESSAGE until it comes, parameters read one by one until each answers.</li>
 * </ul>
 * THE CHOKE POINT: every byte written to the Pixhawk goes through {@link #out}, which asks {@link LockRule} while the
 * Pi's lock is on - our own messages, the other parts' ({@link #send}) and the PC's tunnel frames ({@link #sendFrame}).
 * <p>
 * Threads: one reader (the wire, the parser, the listeners), one housekeeper (heartbeat, requests). Writes from any
 * thread, one at a time.
 */
public final class FcLink implements FcPort, AutoCloseable {
    public static final int GCS_SYSID = 255, GCS_COMPID = 1;
    /** A heartbeat this old or older says nothing about now (the phone's FcArmedState.MAVLINK_FRESH_MS). */
    public static final long FRESH_MS = 3000;
    /** Without AUTOPILOT_VERSION this long after the first heartbeat, the FC info says version 0.0.0. */
    static final long VERSION_WAIT_MS = 5000;
    static final int MAV_TYPE_GCS = 6, MAV_AUTOPILOT_INVALID = 8, MAV_STATE_ACTIVE = 4, MAV_AUTOPILOT_ARDUPILOTMEGA = 3;
    static final int TARGET_COMPONENT = 1, AUTOPILOT_COMPID = 1;
    static final int CMD_SET_MESSAGE_INTERVAL = 511, CMD_REQUEST_MESSAGE = 512, CMD_DO_SET_MODE = 176,
            CMD_COMPONENT_ARM_DISARM = 400;

    /** The messages asked for and how often (ms): msg id, interval. */
    static final int[][] STREAMS = {
            {0, 100},     // HEARTBEAT: mode and armed within 0.1 s, not 1 s (the sticks follow the mode)
            {30, 100},    // ATTITUDE
            {33, 200},    // GLOBAL_POSITION_INT
            {24, 500},    // GPS_RAW_INT
            {1, 500},     // SYS_STATUS
            {147, 1000},  // BATTERY_STATUS
            {74, 200},    // VFR_HUD
            {36, 200},    // SERVO_OUTPUT_RAW (the switched outputs' read-back needs 4 a second or more)
            {65, 1000},   // RC_CHANNELS
            {2, 1000},    // SYSTEM_TIME
            {242, 5000},  // HOME_POSITION
            {285, 100},   // GIMBAL_DEVICE_ATTITUDE_STATUS (the camera part)
            {42, 1000},   // MISSION_CURRENT (the route's id: the route the Pi read back is still the Pixhawk's)
    };

    private final MavSession.Wire wire;
    private final RoverLock lock;
    private final Parser parser = new Parser();
    private final Object writeLock = new Object();
    private int seq;
    private volatile boolean open = true;
    private Thread reader, keeper;

    private volatile int fcSysId = -1, fcCompId = 1;
    private volatile long heartbeatAt, firstHeartbeatAt;
    private volatile boolean armedFlag;
    private volatile int customMode = -1, mavType = -1, autopilot = -1, mavlinkVersion = 3;
    private volatile int swMajor = -1, swMinor = -1, swPatch = -1;
    private volatile float vfrSpeed = Float.NaN;
    private volatile long vfrAt, gpsAt;
    private volatile int gpsVelCms = 0xFFFF;
    private final int[] servo = new int[16];
    private volatile long servoAt;
    private final Map<String, Float> params = new ConcurrentHashMap<>();
    /** When each parameter was last heard (PARAM_VALUE), monotonic ms. */
    private final Map<String, Long> paramAt = new ConcurrentHashMap<>();
    private final Set<String> paramsWanted = ConcurrentHashMap.newKeySet();
    private final Map<Integer, Long> streamSeenAt = new ConcurrentHashMap<>();
    private final Map<Integer, Long> streamAskedAt = new ConcurrentHashMap<>();
    private final Map<Integer, List<Consumer<MAVLinkPacket>>> listeners = new ConcurrentHashMap<>();
    private final List<Consumer<MAVLinkPacket>> everyMessage = new CopyOnWriteArrayList<>();
    /** The FC's frames as they came (re-encoded, unsigned), for the PC's tunnel; null: nobody wants them. */
    private volatile Consumer<byte[]> rawFrames;
    private final AtomicInteger refused = new AtomicInteger(), written = new AtomicInteger();
    private final Map<Integer, AtomicInteger> refusedById = new ConcurrentHashMap<>();
    private final AtomicLong lastWriteAt = new AtomicLong();
    private final AtomicInteger boots = new AtomicInteger();

    /** How often the Pixhawk was first heard, or heard again after FRESH_MS of silence (its parameters read anew). */
    public int boots() {
        return boots.get();
    }

    public FcLink(MavSession.Wire wire, RoverLock lock) {
        this.wire = wire;
        this.lock = lock;
    }

    public synchronized FcLink start() {
        if (reader != null) return this;
        reader = new Thread(this::readLoop, "roverFcReader");
        reader.setDaemon(true);
        reader.start();
        keeper = new Thread(this::keepLoop, "roverFcKeeper");
        keeper.setDaemon(true);
        keeper.start();
        return this;
    }

    static long now() {
        return System.nanoTime() / 1_000_000L;
    }

    // ------------------------------------------------------------------ what the Pixhawk said

    @Override
    public boolean alive() {
        long at = heartbeatAt;
        return at != 0 && now() - at <= FRESH_MS;
    }

    @Override
    public int fcSysId() {
        return fcSysId;
    }

    @Override
    public boolean armed() {
        return alive() && armedFlag;
    }

    @Override
    public boolean disarmedKnown() {
        return alive() && !armedFlag;
    }

    @Override
    public int mode() {
        return customMode;
    }

    /** The heartbeat's MAV_TYPE (10 a ground rover, 11 a boat), -1 before the first. */
    public int mavType() {
        return mavType;
    }

    @Override
    public double groundSpeedMs() {
        long now = now();
        if (vfrAt != 0 && now - vfrAt <= FRESH_MS && !Float.isNaN(vfrSpeed)) return vfrSpeed;
        if (gpsAt != 0 && now - gpsAt <= FRESH_MS && gpsVelCms != 0xFFFF) return gpsVelCms / 100.0;
        return Double.NaN;
    }

    @Override
    public int servoUs(int output) {
        if (output < 1 || output > 16 || servoAt == 0 || now() - servoAt > FRESH_MS) return 0;
        synchronized (servo) {
            return servo[output - 1];
        }
    }

    @Override
    public Float param(String name) {
        return params.get(name);
    }

    @Override
    public void requestParam(String name) {
        if (name == null || name.isEmpty() || name.length() > 16) return;
        if (paramsWanted.add(name) && fcSysId > 0 && !params.containsKey(name)) askParam(name);
    }

    /**
     * What the PC's FcInfo packet says of this flight controller: ArduPilot, its version, MAVLink API 2.x and the
     * heartbeat's MAV_TYPE as the platform (10 for a rover). Null before the Pixhawk's heartbeat; the version 0.0.0
     * when AUTOPILOT_VERSION hasn't come {@link #VERSION_WAIT_MS} after it.
     */
    public FcInfo fcInfo() {
        if (fcSysId < 0 || mavType < 0) return null;
        boolean versionKnown = swMajor >= 0;
        if (!versionKnown && now() - firstHeartbeatAt < VERSION_WAIT_MS) return null;
        int variant = FcInfo.FC_VARIANT_ARDUPILOT; // an ArduRover Pixhawk: the PC reads its telemetry as an ArduPilot phone's
        return new FcInfo(variant, Math.max(0, swMajor), Math.max(0, swMinor), Math.max(0, swPatch), 0, 2, mavlinkVersion, mavType);
    }

    /** Messages refused by the lock since start, all and of one message id. */
    public int refusedByLock() {
        return refused.get();
    }

    public int refusedByLock(int msgId) {
        AtomicInteger n = refusedById.get(msgId);
        return n == null ? 0 : n.get();
    }

    /** Messages written to the Pixhawk since start. */
    public int written() {
        return written.get();
    }

    public RoverLock lock() {
        return lock;
    }

    // ------------------------------------------------------------------ listeners

    @Override
    public void onMessage(int msgId, Consumer<MAVLinkPacket> listener) {
        if (listener != null) listeners.computeIfAbsent(msgId, k -> new CopyOnWriteArrayList<>()).add(listener);
    }

    @Override
    public void removeListener(int msgId, Consumer<MAVLinkPacket> listener) {
        List<Consumer<MAVLinkPacket>> l = listeners.get(msgId);
        if (l != null) l.remove(listener);
    }

    /** Every message of the Pixhawk's own system (telemetry for the PC). */
    public void onEveryMessage(Consumer<MAVLinkPacket> listener) {
        if (listener != null) everyMessage.add(listener);
    }

    /** The Pixhawk's frames as bytes, for the PC's MAVLink tunnel (null: none). */
    public void rawFrames(Consumer<byte[]> sink) {
        rawFrames = sink;
    }

    // ------------------------------------------------------------------ writing: the choke point

    @Override
    public boolean send(MAVLinkPacket p) {
        if (p == null) return false;
        p.sysid = GCS_SYSID;
        p.compid = GCS_COMPID;
        return out(p, null);
    }

    /**
     * A whole MAVLink frame as it came from the PC's tunnel (MavTunnel's filter already passed): written as it is, its
     * source the PC's - unless the lock refuses it. False: not a frame this side can read, refused, or not written.
     */
    public boolean sendFrame(byte[] d, int off, int len) {
        Parser one = new Parser();
        MAVLinkPacket p = null;
        for (int i = off; i < off + len && p == null; i++) p = one.mavlink_parse_char(d[i] & 0xff);
        if (p == null) return false;
        return out(p, java.util.Arrays.copyOfRange(d, off, off + len));
    }

    /**
     * The one way out to the Pixhawk. While the lock is on, {@link LockRule} decides; a refused message is counted
     * and never written.
     * @param raw the frame's own bytes (the tunnel's), or null to encode p with this side's sequence
     */
    private boolean out(MAVLinkPacket p, byte[] raw) {
        synchronized (writeLock) {
            if (LockRule.neverAllowed(p) || lock.locked() && !LockRule.allowedWhileLocked(p)) {
                refused.incrementAndGet();
                refusedById.computeIfAbsent(p.msgid, k -> new AtomicInteger()).incrementAndGet();
                return false;
            }
            if (!open) return false;
            try {
                byte[] b = raw;
                if (b == null) {
                    p.seq = seq++ & 0xff;
                    b = p.encodePacket();
                }
                wire.write(b);
                written.incrementAndGet();
                lastWriteAt.set(now());
                return true;
            } catch (IOException | RuntimeException e) {
                return false;
            }
        }
    }

    short target() {
        int id = fcSysId;
        return (short) (id > 0 ? id : 1);
    }

    /** RC_CHANNELS_OVERRIDE with these 18 fields (RcOverride's meaning: UINT16_MAX ignore; release per the spec). */
    public boolean sendOverride(int[] f) {
        if (f == null || f.length < 18) return false;
        return send(new msg_rc_channels_override(f[0], f[1], f[2], f[3], f[4], f[5], f[6], f[7], target(), (short) TARGET_COMPONENT,
                f[8], f[9], f[10], f[11], f[12], f[13], f[14], f[15], f[16], f[17], GCS_SYSID, GCS_COMPID, true).pack());
    }

    /** ArduRover's mode: MAV_CMD_DO_SET_MODE with the custom mode, as the phone's Mavlink.setMode. */
    public boolean setMode(int customMode) {
        return commandNoWait(CMD_DO_SET_MODE, 1, customMode, 0, 0, 0, 0, 0);
    }

    /** MAV_CMD_COMPONENT_ARM_DISARM: param1 1 arm, 0 disarm; never forced. */
    public boolean armDisarm(boolean arm) {
        return commandNoWait(CMD_COMPONENT_ARM_DISARM, arm ? 1 : 0, 0, 0, 0, 0, 0, 0);
    }

    @Override
    public boolean commandNoWait(int command, float p1, float p2, float p3, float p4, float p5, float p6, float p7) {
        return send(new msg_command_long(p1, p2, p3, p4, p5, p6, p7, command, target(), (short) TARGET_COMPONENT, (short) 0,
                GCS_SYSID, GCS_COMPID, true).pack());
    }

    @Override
    public int command(int command, float p1, float p2, float p3, float p4, float p5, float p6, float p7, long timeoutMs)
            throws InterruptedException {
        if (!alive()) return RESULT_NO_FC;
        final int[] result = {Integer.MIN_VALUE};
        Consumer<MAVLinkPacket> l = p -> {
            msg_command_ack a = new msg_command_ack(p);
            if (a.command != command || a.result == RESULT_IN_PROGRESS) return;
            synchronized (result) {
                result[0] = a.result;
                result.notifyAll();
            }
        };
        onMessage(msg_command_ack.MAVLINK_MSG_ID_COMMAND_ACK, l);
        try {
            if (!commandNoWait(command, p1, p2, p3, p4, p5, p6, p7)) return lock.locked() ? RESULT_LOCKED : RESULT_NO_FC;
            long end = now() + timeoutMs;
            synchronized (result) {
                while (result[0] == Integer.MIN_VALUE) {
                    long left = end - now();
                    if (left <= 0) return RESULT_TIMEOUT;
                    result.wait(left);
                }
                return result[0];
            }
        } finally {
            removeListener(msg_command_ack.MAVLINK_MSG_ID_COMMAND_ACK, l);
        }
    }

    /** ms since the Pixhawk last said this parameter's value, Long.MAX_VALUE: never. */
    public long paramAgeMs(String name) {
        Long at = paramAt.get(name);
        return at == null ? Long.MAX_VALUE : now() - at;
    }

    /** Asks the Pixhawk for a parameter now even when it was read (a value changed behind the Pi's back, unannounced). */
    public void refreshParam(String name) {
        if (name == null || name.isEmpty() || name.length() > 16 || fcSysId <= 0) return;
        paramsWanted.add(name);
        askParam(name);
    }

    /**
     * PARAM_SET of a float parameter (MAV_PARAM_TYPE_REAL32) through the lock; the Pixhawk's PARAM_VALUE answer updates
     * {@link #param}. False: refused by the lock, or not written.
     */
    public boolean setParam(String name, float value) {
        if (name == null || name.isEmpty() || name.length() > 16) return false;
        byte[] id = new byte[16];
        byte[] b = name.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(b, 0, id, 0, b.length);
        paramsWanted.add(name);
        return send(new com.MAVLink.common.msg_param_set(value, target(), (short) TARGET_COMPONENT, id, (short) 9, GCS_SYSID, GCS_COMPID, true).pack());
    }

    private void askParam(String name) {
        byte[] id = new byte[16];
        byte[] b = name.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(b, 0, id, 0, Math.min(16, b.length));
        send(new msg_param_request_read((short) -1, target(), (short) TARGET_COMPONENT, id, GCS_SYSID, GCS_COMPID, true).pack());
    }

    private void heartbeat() {
        send(new msg_heartbeat(0, (short) MAV_TYPE_GCS, (short) MAV_AUTOPILOT_INVALID, (short) 0, (short) MAV_STATE_ACTIVE,
                (short) 3, GCS_SYSID, GCS_COMPID, true).pack());
    }

    // ------------------------------------------------------------------ the threads

    private void keepLoop() {
        long beatAt = 0, askAt = 0;
        while (open) {
            long now = now();
            try {
                if (now - beatAt >= 1000) {
                    beatAt = now;
                    heartbeat();
                }
                if (fcSysId > 0 && now - askAt >= 1000) {
                    askAt = now;
                    if (swMajor < 0) commandNoWait(CMD_REQUEST_MESSAGE, msg_autopilot_version.MAVLINK_MSG_ID_AUTOPILOT_VERSION, 0, 0, 0, 0, 0, 0);
                    for (String name : paramsWanted) if (!params.containsKey(name)) askParam(name);
                    for (int[] s : STREAMS) {
                        Long seen = streamSeenAt.get(s[0]);
                        Long asked = streamAskedAt.get(s[0]);
                        boolean away = seen == null || now - seen > Math.max(2000, 3L * s[1]);
                        if (away && (asked == null || now - asked >= 2000)) {
                            streamAskedAt.put(s[0], now);
                            commandNoWait(CMD_SET_MESSAGE_INTERVAL, s[0], s[1] * 1000f, 0, 0, 0, 0, 0);
                        }
                    }
                }
                Thread.sleep(100);
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                // the next round
            }
        }
    }

    private void readLoop() {
        byte[] buf = new byte[2048];
        while (open) {
            int n;
            try {
                n = wire.read(buf, 200);
            } catch (IOException e) {
                n = -1;
            }
            if (n < 0) {
                if (!open) return;
                try {
                    Thread.sleep(200); // a wire gone: this link is dead (RoverPi says so; a serial port is opened anew)
                } catch (InterruptedException e) {
                    return;
                }
                continue;
            }
            for (int i = 0; i < n; i++) {
                MAVLinkPacket p = parser.mavlink_parse_char(buf[i] & 0xff);
                if (p == null) continue;
                try {
                    take(p);
                } catch (RuntimeException e) {
                    // one frame the library can't read never stops the reader
                }
            }
        }
    }

    /** MAVLink 2 leaves trailing zero bytes out: a payload given its full room (MavSession.pad). */
    static MAVLinkPacket padded(MAVLinkPacket p) {
        return MavSession.pad(p);
    }

    /** One message from the wire (tests feed it directly too). */
    void take(MAVLinkPacket p) {
        Consumer<byte[]> raw = rawFrames;
        if (raw != null && p.sysid == fcSysId && p.compid == fcCompId) {
            p.incompatFlags &= ~1; // the signature is not passed on
            raw.accept(p.encodePacket());
        }
        p = padded(p);
        if (p.msgid == msg_heartbeat.MAVLINK_MSG_ID_HEARTBEAT) {
            msg_heartbeat h = new msg_heartbeat(p);
            if (!de.droiddrone.common.MavlinkSniff.isFlightController(h.type, h.autopilot)) return;
            // the autopilot itself is component 1 (MAV_COMP_ID_AUTOPILOT1): a gimbal or camera of the same system that
            // calls itself ArduPilot must never become "the Pixhawk" (its armed word, its mode, its MAV_TYPE)
            if (p.compid != AUTOPILOT_COMPID) {
                if (p.sysid == fcSysId) callListeners(p);
                return;
            }
            // only a vehicle that drives (a rover or a boat), and the first one's system for the whole run: after a gap
            // another autopilot's heartbeat (a copter on the same port, a bench board) never becomes "the Pixhawk"
            if (!de.droiddrone.rover.RoverRules.isGround(h.type)) return;
            if (fcSysId > 0 && p.sysid != fcSysId) return;
            // the Pixhawk new, or back after FRESH_MS of silence (rebooted, the USB out and in): every parameter is read
            // anew - its stick map or channel senses may have changed meanwhile, and nothing is sent on the old ones
            boolean first = fcSysId != p.sysid || !alive();
            if (first) {
                boots.incrementAndGet();
                params.clear();
                streamAskedAt.clear(); // a rebooted Pixhawk forgot its message intervals: asked again at once
            }
            fcSysId = p.sysid;
            fcCompId = p.compid;
            mavType = h.type;
            autopilot = h.autopilot;
            mavlinkVersion = h.mavlink_version;
            armedFlag = (h.base_mode & 128) != 0; // MAV_MODE_FLAG_SAFETY_ARMED
            customMode = (int) h.custom_mode;
            long now = now();
            if (first || firstHeartbeatAt == 0) firstHeartbeatAt = now;
            heartbeatAt = now;
            if (first) for (String name : paramsWanted) if (!params.containsKey(name)) askParam(name);
        } else if (fcSysId < 0 || p.sysid != fcSysId) {
            return; // not our Pixhawk's
        }
        streamSeenAt.put(p.msgid, now());
        if (p.compid != fcCompId) {
            callListeners(p); // another component of the rover (its gimbal): for the parts that listen, not the Pi's state
            return;
        }
        switch (p.msgid) {
            case msg_vfr_hud.MAVLINK_MSG_ID_VFR_HUD -> {
                vfrSpeed = new msg_vfr_hud(p).groundspeed;
                vfrAt = now();
            }
            case msg_gps_raw_int.MAVLINK_MSG_ID_GPS_RAW_INT -> {
                gpsVelCms = new msg_gps_raw_int(p).vel;
                gpsAt = now();
            }
            case msg_servo_output_raw.MAVLINK_MSG_ID_SERVO_OUTPUT_RAW -> {
                msg_servo_output_raw s = new msg_servo_output_raw(p);
                if (s.port == 0) {
                    synchronized (servo) {
                        int[] v = {s.servo1_raw, s.servo2_raw, s.servo3_raw, s.servo4_raw, s.servo5_raw, s.servo6_raw, s.servo7_raw,
                                s.servo8_raw, s.servo9_raw, s.servo10_raw, s.servo11_raw, s.servo12_raw, s.servo13_raw, s.servo14_raw,
                                s.servo15_raw, s.servo16_raw};
                        System.arraycopy(v, 0, servo, 0, 16);
                    }
                    servoAt = now();
                }
            }
            case msg_param_value.MAVLINK_MSG_ID_PARAM_VALUE -> {
                msg_param_value v = new msg_param_value(p);
                String id = v.getParam_Id();
                if (id != null) {
                    params.put(id.trim(), v.param_value);
                    paramAt.put(id.trim(), now());
                }
            }
            case msg_autopilot_version.MAVLINK_MSG_ID_AUTOPILOT_VERSION -> {
                long sw = new msg_autopilot_version(p).flight_sw_version;
                swMajor = (int) (sw >> 24 & 0xFF);
                swMinor = (int) (sw >> 16 & 0xFF);
                swPatch = (int) (sw >> 8 & 0xFF);
            }
            default -> {
            }
        }
        for (Consumer<MAVLinkPacket> l : everyMessage) call(l, p);
        callListeners(p);
    }

    private void callListeners(MAVLinkPacket p) {
        List<Consumer<MAVLinkPacket>> ls = listeners.get(p.msgid);
        if (ls != null) for (Consumer<MAVLinkPacket> l : ls) call(l, p);
    }

    private static void call(Consumer<MAVLinkPacket> l, MAVLinkPacket p) {
        try {
            l.accept(p);
        } catch (RuntimeException ignored) {
            // a listener's own problem
        }
    }

    /** When the Pi last wrote anything to the Pixhawk (monotonic ms), 0: never. */
    public long lastWriteAt() {
        return lastWriteAt.get();
    }

    @Override
    public void close() {
        if (!open) return;
        open = false;
        wire.close();
        Thread k = keeper;
        if (k != null) k.interrupt();
    }
}
