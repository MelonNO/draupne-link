package de.droiddrone.rover.pi.virt;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.Parser;
import com.MAVLink.common.msg_attitude;
import com.MAVLink.common.msg_autopilot_version;
import com.MAVLink.common.msg_battery_status;
import com.MAVLink.common.msg_camera_settings;
import com.MAVLink.common.msg_command_ack;
import com.MAVLink.common.msg_command_int;
import com.MAVLink.common.msg_command_long;
import com.MAVLink.common.msg_gimbal_device_attitude_status;
import com.MAVLink.common.msg_gimbal_manager_set_pitchyaw;
import com.MAVLink.common.msg_global_position_int;
import com.MAVLink.common.msg_gps_raw_int;
import com.MAVLink.common.msg_home_position;
import com.MAVLink.common.msg_mission_ack;
import com.MAVLink.common.msg_mission_clear_all;
import com.MAVLink.common.msg_mission_count;
import com.MAVLink.common.msg_mission_current;
import com.MAVLink.common.msg_mission_item;
import com.MAVLink.common.msg_mission_item_int;
import com.MAVLink.common.msg_mission_item_reached;
import com.MAVLink.common.msg_mission_request;
import com.MAVLink.common.msg_mission_request_int;
import com.MAVLink.common.msg_mission_request_list;
import com.MAVLink.common.msg_mission_set_current;
import com.MAVLink.common.msg_param_request_list;
import com.MAVLink.common.msg_param_request_read;
import com.MAVLink.common.msg_param_set;
import com.MAVLink.common.msg_param_value;
import com.MAVLink.common.msg_rc_channels;
import com.MAVLink.common.msg_rc_channels_override;
import com.MAVLink.common.msg_servo_output_raw;
import com.MAVLink.common.msg_set_mode;
import com.MAVLink.common.msg_set_position_target_global_int;
import com.MAVLink.common.msg_statustext;
import com.MAVLink.common.msg_sys_status;
import com.MAVLink.common.msg_system_time;
import com.MAVLink.common.msg_vfr_hud;
import com.MAVLink.minimal.msg_heartbeat;
import de.droiddrone.pc.setup.ardu.MavSession;
import de.droiddrone.rover.RoverRules;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * A made-up Pixhawk running ArduRover 4.7.3, on the other end of a {@link MavSession.Wire}: as far as the Pi program
 * (RoverPi) and the PC can tell, the rover's real one - with the real rover's settings of 2 Dec 2026, the pilot's Lua
 * script and a Siyi gimbal on it - and a small ground vehicle under it. DEMO, the tour and the tests run the REAL Pi
 * program against it (VirtualRover).
 *
 * <p><b>What it does as ArduRover does</b> (docs/rover/SITL-FINDINGS.md; the class comment's last part says what was
 * compared with SITL instance 45 and what was not):
 * <ul>
 *   <li>Heartbeat (MAV_TYPE 10, ArduPilot, system {@link Options#sysId} component 1); every stream at 1 a second until
 *       SET_MESSAGE_INTERVAL asks otherwise (per message, as the Pi asks); REQUEST_MESSAGE; AUTOPILOT_VERSION 4.7.3;
 *       parameters by name, by index and as a list; PARAM_SET.</li>
 *   <li>RC_CHANNELS_OVERRIDE only from {@code MAV_GCS_SYSID} (255; any other system is ignored silently and is no RC
 *       input). Channels 1-8: 0 = release, which with no receiver keeps the last value; UINT16_MAX = ignore; a channel
 *       never sent reads 0. RC_OVERRIDE_TIME has no visible effect with no receiver (measured).</li>
 *   <li>The RC failsafe: no override with a value for RC_FS_TIMEOUT (or throttle under FS_THR_VALUE) - steering and
 *       throttle input neutral at once, the throttle output slews back (MOT_SLEWRATE); FS_TIMEOUT later the failsafe
 *       action (FS_ACTION: 2 HOLD, 1 RTL, 3 SmartRTL or RTL, 4 SmartRTL or HOLD), "Radio Failsafe"; HOLD latches. It
 *       fires at boot too (no receiver): a fresh one goes from MANUAL to HOLD 1.5 s after "ArduPilot Ready". The GCS
 *       failsafe (FS_GCS_ENABLE, FS_GCS_TIMEOUT) as a back-up: any message from the GCS system counts.</li>
 *   <li>Arming (COMPONENT_ARM_DISARM): refused with "Arm: Radio failsafe on", "Arm: Throttle (RC2) is not neutral",
 *       "Arm: Roll (RC1) is not neutral" (and yaw / pitch by RCMAP), "Arm: Mode not armable" (RTL, SMART_RTL), "Arm:
 *       Need Position Estimate" (ACRO, GUIDED, AUTO ... without a position), "PreArm: Mount: not healthy" (MNT1_TYPE set,
 *       no gimbal); result 4. The forced arm (21196) arms anyway. ARMING_RUDDER: the steering-stick gesture (3 s).</li>
 *   <li>Modes: MANUAL, HOLD; ACRO (SPEED: the stick asks a speed and a turn rate), GUIDED (SET_POSITION_TARGET_GLOBAL_INT,
 *       MISSION_ITEM_INT current 2, DO_REPOSITION), AUTO (an uploaded mission: NAV_WAYPOINT, DO_CHANGE_SPEED,
 *       DO_SET_REVERSE, NAV_RETURN_TO_LAUNCH, LOITER_UNLIM / LOITER_TIME, NAV_DELAY; at its end HOLD, MIS_DONE_BEHAVE 0),
 *       RTL (to home: the armed spot or DO_SET_HOME), SMART_RTL (back along the path driven while armed, a point every
 *       SRTL_ACCURACY metres) - each needing a position as ArduRover's does, refused with result 4 and a text. LOITER
 *       holds the spot. DO_SET_MODE and SET_MODE (acknowledged with command 11).</li>
 *   <li>The switch script (tools/rover/draupne_switches.lua, which replaces the pilot's toggle_servos.lua, the same rule):
 *       RC3 / RC4 above 1800 for 60 ms flips output 3 / 4 (the diffs; round 4: no gear servo, output 6 unused)
 *       between SERVOn_MIN (off) and SERVOn_MAX (on), once per press; below 1600 re-arms it; it starts off.
 *       Output 5 (lights) is RC5 passed through (no pulses until RC5 was sent); 6, 7 and 8 are unused (round 4).
 *       DO_SET_SERVO is refused on a script output ("ServoRelayEvent: Channel n is already in
 *       use"), taken on a pass-through until its RC channel changes, latched on an unused one.</li>
 *   <li>The gimbal (MNT1_TYPE 8, CAM1_TYPE 4): DO_GIMBAL_MANAGER_PITCHYAW (angles or rates), GIMBAL_MANAGER_SET_PITCHYAW,
 *       DO_MOUNT_CONTROL, DO_GIMBAL_MANAGER_CONFIGURE, SET_CAMERA_ZOOM (continuous and range), IMAGE_START_CAPTURE;
 *       GIMBAL_DEVICE_ATTITUDE_STATUS as the real ZR10 reports it (hanging upside down: roll 180, yaw 180 - its yaw
 *       against the nose, flags 44, device 1), CAMERA_SETTINGS' zoom level. Limits MNT1_*.</li>
 *   <li>A ground vehicle under it: speed from the throttle output (ESC dead band, a lag, coasting to a stop at
 *       neutral - no brake), turning from the steering and the speed (TURN_RADIUS at full lock, grip-limited), never
 *       sideways; GPS (3D fix, or none: {@link Options#gps}), attitude, a Li-ion pack that drains with the throttle.</li>
 * </ul>
 * Threads: one ticker (50 a second) unless {@link Options#ownThread} is off - then the caller calls {@link #tick}
 * with its own clock (the tests: no waiting). {@link #write} on the caller's thread. One lock for the state.
 * Plain Java, no AWT.
 *
 * <p><b>Compared with ArduRover 4.7.3 SITL, instance 45, 2 Dec 2026</b> (pc.sitl.VirtualRoverSitlCompare, the real rover's
 * values of 2 Dec; three runs, logs v1-virtual-rover-compare-run1..3.log in %LOCALAPPDATA%\DraupneRover\sitl
esults):
 * <ul>
 *   <li>Boot: mode 16 (INITIALISING), "ArduPilot Ready" + MANUAL at 1.15 s, "Radio Failsafe" + HOLD at 2.15 s, "Set HOME
 *       to ..." at the first fix, "Radio Failsafe Cleared" at the Pi's first override. Copied.</li>
 *   <li>Disarmed with a fix: ACRO, STEERING, LOITER, GUIDED, MANUAL, HOLD taken (0); AUTO with no mission 4, "No Mission.
 *       Can't set AUTO." + "Flight mode change failed"; <b>RTL 4 AND "Internal Errors 0x100000": from then on every ARM
 *       is refused "Arm: Internal errors 0x100000 l:239 flow_of_ctrl" until a restart</b> (runs 1 and 2); SMART_RTL after
 *       a drive taken (then "Arm: Mode not armable"). Armed before the EKF uses the GPS: GUIDED, AUTO, RTL, SMART_RTL 4
 *       "Flight mode change failed", ACRO 0. Copied.</li>
 *   <li>Arming: "Throttle armed" / "Throttle disarmed"; refusals as SITL-FINDINGS a. and f. Copied.</li>
 *   <li>A mission of two points (MISSION_COUNT, MISSION_REQUEST_INT, MISSION_ACK 0, "Flight plan received"): "Mission: 1
 *       WP", MISSION_ITEM_REACHED 1, "Reached waypoint #1", ... "Mission Complete"; it then STAYS in AUTO, stopped,
 *       MISSION_CURRENT state 5. SMART_RTL drove back along the path; RTL to home, stopping there in RTL. Copied
 *       (SITL took about 14 s for each 20 m leg at WP_SPEED 2; the model about 12 s).</li>
 *   <li>NOT copied, on purpose: SITL's vehicle (12.5 m/s at full throttle, 360 deg/s turns at speed, an EKF failsafe after
 *       them) is not the real rover; the model drives as the rover is described (about 7 m/s, TURN_RADIUS 0.9 m, grip).
 *       Coasting from speed to standstill: SITL about 1.8 m/s^2, the model 2. GUIDED's arrival was not measured (the EKF
 *       failsafe refused GUIDED in that run): the model stops in GUIDED, as ArduRover's source does.</li>
 *   <li>Not compared: the gimbal and camera (SITL has no ZR10; the model answers as GimbalControl and CAMERA.md say the
 *       real one does), the Lua script (SITL-FINDINGS g. with a stand-in; the model runs the real script's logic), the
 *       battery (BATT_MONITOR 21 is not in SITL).</li>
 * </ul>
 */
public final class VirtualArduRover implements MavSession.Wire, AutoCloseable {

    public static final int MAV_TYPE_GROUND_ROVER = 10, AUTOPILOT_ARDUPILOT = 3;
    public static final int GCS_SYSID_DEFAULT = 255;
    static final int FORCE_ARM = 21196;
    static final int RESULT_ACCEPTED = 0, RESULT_TEMP_REJECTED = 1, RESULT_DENIED = 2, RESULT_UNSUPPORTED = 3, RESULT_FAILED = 4;
    /** The real rover's numbers: full throttle about 25 km/h. */
    public static final double TOP_SPEED_MS = 7.0;

    /** What the made-up rover is. The defaults are the real rover's. */
    public static final class Options {
        public int sysId = 1;
        public double lat = 59.9, lon = 10.7, altAmslM = 100, headingDeg = 0;
        /** A 3D fix (false: no GPS at all - indoors). */
        public boolean gps = true;
        /** Time from boot to a position the EKF trusts (modes that need one are refused before). */
        public long positionAfterMs = 3000;
        public double topSpeedMs = TOP_SPEED_MS;
        /** The pack: charge at the start (%), cells (4S Li-ion), capacity; drain times this (DEMO shows a drain). */
        public double batteryPct = 92;
        public int cells = 4;
        public double capacityMah = 3300;
        public double drainFactor = 1;
        /**
         * Rolling ground: hills this high (m, 0 = flat) every {@link #hillLengthM} - the rover's pitch and roll follow the
         * slope under it (DEMO: the pitch and roll instruments move), its height above the sea too.
         */
        public double hillM = 0, hillLengthM = 15;
        /** The Siyi gimbal answers (false: MNT1_TYPE 8 with no gimbal: "Mount: not healthy"). */
        public boolean gimbal = true;
        /** Its own ticker thread; false: the caller ticks ({@link #tick}). */
        public boolean ownThread = true;
        /** The clock in ms (monotonic); the default System.nanoTime. */
        public LongSupplier clock;
        /** Parameters over the real rover's (name -> value). */
        public Map<String, Float> params = new LinkedHashMap<>();
    }

    // ------------------------------------------------------------------ parameters: the real rover's after 2 Dec

    /** The real rover's values (params read 1 Dec, then the night's changes); what the Pi and the PC read. */
    static Map<String, Float> realParams() {
        Map<String, Float> p = new LinkedHashMap<>();
        Object[] v = {
                "MAV_SYSID", 1, "MAV_GCS_SYSID", 255, "MAV_GCS_SYSID_HI", 0, "FRAME_CLASS", 1, "FRAME_TYPE", 0,
                "RCMAP_ROLL", 1, "RCMAP_THROTTLE", 2, "RCMAP_PITCH", 12, "RCMAP_YAW", 11,
                "RC_FS_TIMEOUT", 0.5f, "RC_OVERRIDE_TIME", 1, "RC_OPTIONS", 32, "RC_PROTOCOLS", 1,
                "FS_ACTION", 2, "FS_TIMEOUT", 1, "FS_GCS_ENABLE", 1, "FS_GCS_TIMEOUT", 2, "FS_THR_ENABLE", 1, "FS_THR_VALUE", 910,
                "FS_OPTIONS", 0, "FS_CRASH_CHECK", 0, "FS_EKF_ACTION", 1,
                "ARMING_SKIPCHK", 0, "ARMING_REQUIRE", 1, "ARMING_RUDDER", 0, "ARMING_OPTIONS", 0, "ARMING_NEED_LOC", 0,
                "MODE_CH", 0, "MODE1", 0, "MODE2", 0, "MODE3", 0, "MODE4", 0, "MODE5", 0, "MODE6", 0, "INITIAL_MODE", 0,
                "CRUISE_SPEED", 2, "CRUISE_THROTTLE", 50, "SPEED_MAX", 0, "TURN_RADIUS", 0.9f, "ACRO_TURN_RATE", 180,
                "WP_SPEED", 2, "WP_RADIUS", 2, "RTL_SPEED", 0, "SRTL_ACCURACY", 2, "SRTL_POINTS", 300, "SRTL_OPTIONS", 0,
                "MIS_DONE_BEHAVE", 0, "MIS_RESTART", 0, "MIS_OPTIONS", 0, "LOIT_RADIUS", 2,
                "MOT_SLEWRATE", 100, "MOT_THR_MAX", 100, "MOT_THR_MIN", 0, "MOT_SAFE_DISARM", 0, "MOT_PWM_TYPE", 0,
                "ATC_STR_RAT_MAX", 120, "ATC_TURN_MAX_G", 0.6f, "ATC_ACCEL_MAX", 1, "ATC_BRAKE", 1,
                "BATT_MONITOR", 21, "BATT_CAPACITY", 3300, "BATT_LOW_VOLT", 0, "BATT_CRT_VOLT", 0, "BATT_FS_LOW_ACT", 0,
                "BATT_FS_CRT_ACT", 0, "BATT_ARM_VOLT", 0,
                "MNT1_TYPE", 8, "MNT1_DEFLT_MODE", 3, "MNT1_YAW_MIN", -80, "MNT1_YAW_MAX", 80, "MNT1_PITCH_MIN", -90,
                "MNT1_PITCH_MAX", 25, "MNT1_ROLL_MIN", -30, "MNT1_ROLL_MAX", 30, "MNT1_RC_RATE", 90, "CAM1_TYPE", 4,
                "COMPASS_USE", 0, "COMPASS_USE2", 1, "COMPASS_USE3", 1, "SCR_ENABLE", 1, "SERVO_RC_FS_MSK", 0,
                "SYSID_THISMAV", 1,
                // tools/rover/draupne-driveback.lua's table (the Pi writes DRV_WAIT: the pilot's link-loss wait; 0 off)
                "DRV_WAIT", 0, "DRV_OUTS", 12, "DRV_OUT_LO", 1100, "DRV_OUT_HI", 1900, "DRV_GONE_MS", 3000};
        for (int i = 0; i < v.length; i += 2) p.put((String) v[i], ((Number) v[i + 1]).floatValue());
        // round 4: no gear servo (output 6 unused) and nothing passes channel 6 through on 7 / 8 any more
        int[] fn = {26, 70, 94, 95, 55, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
        for (int i = 1; i <= 16; i++) {
            p.put("SERVO" + i + "_FUNCTION", (float) fn[i - 1]);
            p.put("SERVO" + i + "_MIN", 1100f);
            p.put("SERVO" + i + "_MAX", 1900f);
            p.put("SERVO" + i + "_TRIM", 1500f);
            p.put("SERVO" + i + "_REVERSED", 0f);
        }
        int[] option = {0, 0, 0, 0, 0, 0, 214, 213, 167, 0, 0, 0, 0, 0, 0, 0};
        for (int i = 1; i <= 16; i++) {
            boolean stick = i <= 4;
            p.put("RC" + i + "_MIN", stick ? 1101f : 1100f);
            p.put("RC" + i + "_MAX", stick ? 1901f : 1900f);
            p.put("RC" + i + "_TRIM", 1500f);
            p.put("RC" + i + "_REVERSED", 0f);
            p.put("RC" + i + "_DZ", i == 1 || i == 2 || i == 4 || (i >= 7 && i <= 9) ? 30f : 0f);
            p.put("RC" + i + "_OPTION", (float) option[i - 1]);
        }
        return p;
    }

    // ------------------------------------------------------------------ state (under this)

    private final Options o;
    private final LongSupplier clock;
    private final Map<String, Float> params;
    private final List<String> paramNames;
    private final BlockingQueue<byte[]> toPi = new LinkedBlockingQueue<>();
    private final Parser parser = new Parser();
    private volatile boolean open = true;
    private int outSeq;
    private Thread ticker;

    private long bootAt, rebootUntil;
    private boolean armed;
    private int mode;
    private final int gcsSysId;
    /** The stick map, frozen at boot as ArduPilot reads RCMAP once. */
    private int steerCh, throttleCh, yawCh, pitchCh;
    /** RC input as ArduPilot reads it, channels 1-18 (0: never sent). */
    private final int[] rcIn = new int[19];
    private long rcInputAt, gcsSeenAt;
    private boolean rcFailsafe, rcFailsafeActed, gcsFailsafe, gcsFailsafeActed;
    private long rcFailsafeSince, gcsFailsafeSince;
    private boolean modeChannelSeen;
    /** ArduPilot's internal error (SMART_RTL asked while disarmed): no arming until a restart. */
    private boolean internalError;
    private boolean ready, homeTold;
    private int modeChannelPos = -1;
    private long rudderSince;
    private int rudderDir;

    // outputs 1-16 (us); the throttle output slews
    private final int[] servo = new int[16];
    private double throttleOutUs = 1500, steerOutUs = 1500;
    private final int[] setServoLatch = new int[17];
    private final int[] setServoRcAt = new int[17];

    // the pilot's Lua script
    private final boolean[] scriptOn = new boolean[17], scriptLatched = new boolean[17];
    private final long[] scriptHighSince = new long[17];
    /** The switch script's switches: RC3 front diff, RC4 rear diff (round 4: the gear servo is removed, RC6 is nothing). */
    static final int[][] SCRIPT = {{3, 94}, {4, 95}};
    static final String[] SCRIPT_NAMES = {"Front diff", "Rear diff"};

    // the vehicle
    private double north, east, headingDeg, speedMs, yawRateDegS, steerFrac;
    private double homeLat = Double.NaN, homeLon = Double.NaN;
    private boolean homeSet;
    private double lat0, lon0;

    // the pack
    private double usedMah, currentA, voltageV;

    // navigation (GUIDED, AUTO, RTL, SMART_RTL)
    private double[] target; // {north, east} m, or null: stopped
    private double navSpeedMs = Double.NaN;
    private boolean reverse;
    private long loiterUntil;
    private final List<double[]> srtlPath = new ArrayList<>();
    private int srtlIndex = -1;

    // mission
    private final List<MissionItem> mission = new ArrayList<>();
    /** The route's id: never 0 with a route, another one for another route (ArduPilot 4.7's opaque id is a checksum). */
    private long missionId;

    static long routeId(List<MissionItem> items) {
        java.util.zip.CRC32 c = new java.util.zip.CRC32();
        for (MissionItem i : items) c.update(i.toString().getBytes(StandardCharsets.US_ASCII));
        long v = c.getValue();
        return v == 0 ? 1 : v;
    }
    private int missionCurrent;
    private boolean missionRunning, missionDone;
    private List<MissionItem> upload;
    private int uploadCount, uploadSysId, uploadCompId;
    private long uploadAskedAt;
    private int uploadTries;

    /** One mission item as it was uploaded. */
    public record MissionItem(int seq, int command, int frame, float p1, float p2, float p3, float p4, int latE7, int lonE7, float z) {}

    // the gimbal and camera
    private double gimbalYawDeg, gimbalPitchDeg, gimbalYawRate, gimbalPitchRate, zoomPct, zoomRate;
    private double gimbalYawTarget = Double.NaN, gimbalPitchTarget = Double.NaN;
    private int photos;
    /** Autofocus commands taken (MAV_CMD_SET_CAMERA_FOCUS, an auto type), as ArduRover 4.7.3 takes them for a SIYI. */
    private int autofocuses;
    private boolean recording;

    // streams: msg id -> interval ms (0: off), next due
    private final Map<Integer, Long> interval = new LinkedHashMap<>();
    private final Map<Integer, Long> dueAt = new LinkedHashMap<>();
    private long lastTickAt;
    private final List<String> textsOut = new ArrayList<>();

    /** The real rover with its defaults. */
    public VirtualArduRover() {
        this(new Options());
    }

    public VirtualArduRover(Options options) {
        this.o = options;
        this.clock = options.clock != null ? options.clock : () -> System.nanoTime() / 1_000_000L;
        params = java.util.Collections.synchronizedMap(realParams());
        params.put("MAV_SYSID", (float) options.sysId);
        params.put("SYSID_THISMAV", (float) options.sysId);
        params.put("BATT_CAPACITY", (float) options.capacityMah);
        params.putAll(options.params);
        paramNames = new ArrayList<>(params.keySet());
        gcsSysId = Math.round(param("MAV_GCS_SYSID", 255));
        lat0 = options.lat;
        lon0 = options.lon;
        headingDeg = norm360(options.headingDeg);
        usedMah = (1 - Math.max(0, Math.min(100, options.batteryPct)) / 100.0) * options.capacityMah;
        synchronized (this) {
            boot(clock.getAsLong());
        }
        if (options.ownThread) {
            ticker = new Thread(this::tickLoop, "virtualArduRover" + options.sysId);
            ticker.setDaemon(true);
            ticker.start();
        }
    }

    private float param(String name, float dflt) {
        Float v = params.get(name);
        return v == null ? dflt : v;
    }

    private int iparam(String name, int dflt) {
        return Math.round(param(name, dflt));
    }

    /** Power on (also after a reboot): disarmed, INITIAL_MODE, the stick map read, streams at their defaults. */
    private void boot(long now) {
        bootAt = now;
        armed = false;
        mode = RoverRules.MODE_INITIALISING; // measured: 16 for about 1.1 s, then INITIAL_MODE with "ArduPilot Ready"
        ready = false;
        homeTold = false;
        homeSet = false;
        internalError = false;
        steerCh = iparam("RCMAP_ROLL", 1);
        throttleCh = iparam("RCMAP_THROTTLE", 3);
        yawCh = iparam("RCMAP_YAW", 4);
        pitchCh = iparam("RCMAP_PITCH", 2);
        java.util.Arrays.fill(rcIn, 0);
        rcInputAt = now + READY_MS - Math.round(param("RC_FS_TIMEOUT", 1) * 1000); // measured: "Radio Failsafe" 1.0 s after "ArduPilot Ready" (RC_FS_TIMEOUT 0.5, FS_TIMEOUT 1)
        gcsSeenAt = 0;
        rcFailsafe = rcFailsafeActed = gcsFailsafe = gcsFailsafeActed = false;
        modeChannelSeen = false;
        modeChannelPos = -1;
        java.util.Arrays.fill(scriptOn, false);
        java.util.Arrays.fill(scriptLatched, false);
        java.util.Arrays.fill(scriptHighSince, 0);
        java.util.Arrays.fill(setServoLatch, 0);
        throttleOutUs = steerOutUs = 1500;
        target = null;
        missionRunning = false;
        srtlPath.clear();
        srtlIndex = -1;
        interval.clear();
        dueAt.clear();
        for (int id : new int[]{0, 1, 2, 24, 30, 33, 36, 42, 65, 74, 147, 285}) interval.put(id, 1000L);
        gimbalYawTarget = gimbalPitchTarget = Double.NaN;
        gimbalYawRate = gimbalPitchRate = zoomRate = 0;
        lastTickAt = now;
        updateOutputs(now);
    }

    /** Boot to "ArduPilot Ready" (measured 1.15 s). */
    static final long READY_MS = 1100;

    /** The boot's later steps: ready, the GPS's home. */
    private void bootSteps(long now) {
        if (!ready && now - bootAt >= READY_MS) {
            ready = true;
            mode = iparam("INITIAL_MODE", 0);
            text(6, "ArduPilot Ready");
            text(6, "Rover V4.7.3 (7881f752)");
            if (iparam("SCR_ENABLE", 0) == 1) {
                text(6, "draupne_switches ready"); // tools/rover/draupne_switches.lua (replaces the pilot's toggle_servos.lua)
                text(6, "draupne-driveback.lua loaded");
            }
            if (iparam("MNT1_TYPE", 0) == 8 && o.gimbal) text(6, "Mount: Siyi ZR10");
        }
        if (!homeTold && positionOk(now)) { // measured: "Set HOME to 59.90000 10.70000 at 100.00m" at the first fix
            homeTold = true;
            if (!homeSet) {
                double[] ll = latLon();
                homeLat = ll[0];
                homeLon = ll[1];
                homeSet = true;
                text(6, String.format(java.util.Locale.ROOT, "Set HOME to %.5f %.5f at %.2fm", homeLat, homeLon, o.altAmslM));
                homePosition();
            }
        }
    }

    // ------------------------------------------------------------------ the wire

    @Override
    public void write(byte[] data) {
        if (!open) return;
        List<MAVLinkPacket> got = new ArrayList<>();
        synchronized (parser) {
            for (byte b : data) {
                MAVLinkPacket p = parser.mavlink_parse_char(b & 0xff);
                if (p != null) got.add(MavSession.pad(p));
            }
        }
        long now = clock.getAsLong();
        synchronized (this) {
            if (now < rebootUntil) return; // rebooting: deaf
            for (MAVLinkPacket p : got) {
                try {
                    take(p, now);
                } catch (RuntimeException ignored) {
                    // one message it can't read
                }
            }
        }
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
        Thread t = ticker;
        if (t != null) t.interrupt();
    }

    /** What it sent and nobody has read (tests that tick by hand read with {@link #read}). */
    public int queued() {
        return toPi.size();
    }

    private void send(com.MAVLink.Messages.MAVLinkMessage m) {
        if (!open) return;
        m.sysid = o.sysId;
        m.compid = 1;
        m.isMavlink2 = true;
        MAVLinkPacket p = m.pack();
        synchronized (toPi) {
            p.seq = outSeq++ & 0xff;
            if (toPi.size() > 4000) toPi.poll(); // nobody reads: the oldest go
            toPi.add(p.encodePacket());
        }
    }

    private void text(int severity, String t) {
        msg_statustext m = new msg_statustext();
        m.severity = (short) severity;
        m.setText(t.length() > 50 ? t.substring(0, 50) : t);
        send(m);
        synchronized (textsOut) {
            textsOut.add(t);
            if (textsOut.size() > 200) textsOut.remove(0);
        }
    }

    private void ack(int command, int result, int sysid, int compid) {
        msg_command_ack a = new msg_command_ack();
        a.command = command;
        a.result = (short) result;
        a.target_system = (short) sysid;
        a.target_component = (short) compid;
        send(a);
    }

    // ------------------------------------------------------------------ messages in

    private void take(MAVLinkPacket p, long now) {
        if (p.sysid == gcsSysId) gcsSeenAt = now; // a heartbeat or an override: the GCS is there
        switch (p.msgid) {
            case msg_heartbeat.MAVLINK_MSG_ID_HEARTBEAT -> {
            }
            case msg_rc_channels_override.MAVLINK_MSG_ID_RC_CHANNELS_OVERRIDE -> override(new msg_rc_channels_override(p), p.sysid, now);
            case msg_command_long.MAVLINK_MSG_ID_COMMAND_LONG -> {
                msg_command_long c = new msg_command_long(p);
                if (!forMe(c.target_system)) return;
                command(c.command, c.param1, c.param2, c.param3, c.param4, c.param5, c.param6, c.param7, false, p, now);
            }
            case msg_command_int.MAVLINK_MSG_ID_COMMAND_INT -> {
                msg_command_int c = new msg_command_int(p);
                if (!forMe(c.target_system)) return;
                command(c.command, c.param1, c.param2, c.param3, c.param4, c.x, c.y, c.z, true, p, now);
            }
            case msg_set_mode.MAVLINK_MSG_ID_SET_MODE -> {
                msg_set_mode m = new msg_set_mode(p);
                if (!forMe(m.target_system)) return;
                int r = (m.base_mode & 1) == 0 ? RESULT_UNSUPPORTED : setMode((int) m.custom_mode, now) ? RESULT_ACCEPTED : RESULT_FAILED;
                ack(msg_set_mode.MAVLINK_MSG_ID_SET_MODE, r, p.sysid, p.compid);
            }
            case msg_param_request_read.MAVLINK_MSG_ID_PARAM_REQUEST_READ -> {
                msg_param_request_read r = new msg_param_request_read(p);
                if (!forMe(r.target_system)) return;
                String id = r.getParam_Id() == null ? "" : r.getParam_Id().replace("\0", "").trim();
                if (r.param_index >= 0 && id.isEmpty()) {
                    if (r.param_index < paramNames.size()) paramValue(paramNames.get(r.param_index));
                } else if (params.containsKey(id)) {
                    paramValue(id);
                }
            }
            case msg_param_request_list.MAVLINK_MSG_ID_PARAM_REQUEST_LIST -> {
                if (!forMe(new msg_param_request_list(p).target_system)) return;
                for (String n : paramNames) paramValue(n);
            }
            case msg_param_set.MAVLINK_MSG_ID_PARAM_SET -> {
                msg_param_set s = new msg_param_set(p);
                if (!forMe(s.target_system)) return;
                String id = s.getParam_Id() == null ? "" : s.getParam_Id().replace("\0", "").trim();
                if (!params.containsKey(id)) return; // ArduPilot does not answer an unknown name
                params.put(id, s.param_value);
                paramValue(id);
            }
            case msg_gimbal_manager_set_pitchyaw.MAVLINK_MSG_ID_GIMBAL_MANAGER_SET_PITCHYAW -> {
                msg_gimbal_manager_set_pitchyaw g = new msg_gimbal_manager_set_pitchyaw(p);
                if (!forMe(g.target_system) || !mountThere()) return;
                aimGimbal(Math.toDegrees(g.pitch), Math.toDegrees(g.yaw), Math.toDegrees(g.pitch_rate), Math.toDegrees(g.yaw_rate));
            }
            case msg_set_position_target_global_int.MAVLINK_MSG_ID_SET_POSITION_TARGET_GLOBAL_INT -> {
                msg_set_position_target_global_int t = new msg_set_position_target_global_int(p);
                if (!forMe(t.target_system)) return;
                if (mode == RoverRules.MODE_GUIDED && (t.type_mask & 0b111) == 0) guidedTo(t.lat_int, t.lon_int);
            }
            case msg_mission_count.MAVLINK_MSG_ID_MISSION_COUNT -> {
                msg_mission_count c = new msg_mission_count(p);
                if (!forMe(c.target_system) || c.mission_type != 0) return;
                if (c.count == 0) {
                    mission.clear();
                    missionId = 0;
                    missionAck(p.sysid, p.compid, 0);
                    return;
                }
                upload = new ArrayList<>();
                uploadCount = c.count;
                uploadSysId = p.sysid;
                uploadCompId = p.compid;
                uploadTries = 0;
                askItem(now);
            }
            case msg_mission_item_int.MAVLINK_MSG_ID_MISSION_ITEM_INT -> {
                msg_mission_item_int m = new msg_mission_item_int(p);
                if (!forMe(m.target_system) || m.mission_type != 0) return;
                item(new MissionItem(m.seq, m.command, m.frame, m.param1, m.param2, m.param3, m.param4, m.x, m.y, m.z), m.current, p, now);
            }
            case msg_mission_item.MAVLINK_MSG_ID_MISSION_ITEM -> {
                msg_mission_item m = new msg_mission_item(p);
                if (!forMe(m.target_system) || m.mission_type != 0) return;
                item(new MissionItem(m.seq, m.command, m.frame, m.param1, m.param2, m.param3, m.param4, (int) Math.round(m.x * 1e7),
                        (int) Math.round(m.y * 1e7), m.z), m.current, p, now);
            }
            case msg_mission_request_list.MAVLINK_MSG_ID_MISSION_REQUEST_LIST -> {
                msg_mission_request_list r = new msg_mission_request_list(p);
                if (!forMe(r.target_system) || r.mission_type != 0) return;
                msg_mission_count c = new msg_mission_count();
                c.count = mission.isEmpty() ? 0 : mission.size();
                c.opaque_id = missionId;
                c.target_system = (short) p.sysid;
                c.target_component = (short) p.compid;
                send(c);
            }
            case msg_mission_request_int.MAVLINK_MSG_ID_MISSION_REQUEST_INT -> {
                msg_mission_request_int r = new msg_mission_request_int(p);
                if (forMe(r.target_system) && r.mission_type == 0) itemOut(r.seq, true, p);
            }
            case msg_mission_request.MAVLINK_MSG_ID_MISSION_REQUEST -> {
                msg_mission_request r = new msg_mission_request(p);
                if (forMe(r.target_system) && r.mission_type == 0) itemOut(r.seq, false, p);
            }
            case msg_mission_clear_all.MAVLINK_MSG_ID_MISSION_CLEAR_ALL -> {
                msg_mission_clear_all c = new msg_mission_clear_all(p);
                if (!forMe(c.target_system) || c.mission_type != 0) return;
                mission.clear();
                missionId = 0;
                missionRunning = false;
                missionAck(p.sysid, p.compid, 0);
            }
            case msg_mission_set_current.MAVLINK_MSG_ID_MISSION_SET_CURRENT -> {
                msg_mission_set_current s = new msg_mission_set_current(p);
                if (!forMe(s.target_system)) return;
                if (s.seq >= 0 && s.seq < mission.size()) setMissionCurrent(s.seq, now);
                missionCurrentOut();
            }
            case msg_mission_ack.MAVLINK_MSG_ID_MISSION_ACK -> {
            }
            default -> {
            }
        }
    }

    private boolean forMe(int targetSystem) {
        return targetSystem == 0 || targetSystem == o.sysId;
    }

    private void paramValue(String name) {
        msg_param_value v = new msg_param_value();
        v.setParam_Id(name);
        v.param_value = param(name, 0);
        v.param_count = paramNames.size();
        v.param_index = paramNames.indexOf(name);
        v.param_type = 9; // MAV_PARAM_TYPE_REAL32
        send(v);
    }

    // ------------------------------------------------------------------ RC override

    private void override(msg_rc_channels_override m, int sysid, long now) {
        if (sysid != gcsSysId) return; // measured: another system's overrides are ignored silently
        int[] f = {m.chan1_raw, m.chan2_raw, m.chan3_raw, m.chan4_raw, m.chan5_raw, m.chan6_raw, m.chan7_raw, m.chan8_raw,
                m.chan9_raw, m.chan10_raw, m.chan11_raw, m.chan12_raw, m.chan13_raw, m.chan14_raw, m.chan15_raw, m.chan16_raw,
                m.chan17_raw, m.chan18_raw};
        boolean any = false;
        for (int i = 0; i < 18; i++) {
            int v = f[i];
            if (v == 0xFFFF) continue; // ignore
            if (v == 0 || (i >= 8 && v == 0xFFFE)) continue; // release: no receiver, the last value stays
            rcIn[i + 1] = v;
            any = true;
        }
        if (any) rcInputAt = now; // an override with a value is RC input (all 0: as the Pi dying, k2)
        modeChannel(now);
    }

    /** MODE_CH: a position change of the mode channel (and the first value ever) selects MODE1..6. */
    private void modeChannel(long now) {
        int ch = iparam("MODE_CH", 0);
        if (ch < 1 || ch > 18 || rcIn[ch] == 0) return;
        int pwm = rcIn[ch];
        int pos = pwm < 1231 ? 0 : pwm < 1361 ? 1 : pwm < 1491 ? 2 : pwm < 1621 ? 3 : pwm < 1750 ? 4 : 5;
        if (modeChannelSeen && pos == modeChannelPos) return;
        modeChannelSeen = true;
        modeChannelPos = pos;
        setMode(iparam("MODE" + (pos + 1), 0), now);
    }

    /** A stick channel's input -1..1 after its dead zone, as ArduPilot's control_in; 0 while the RC failsafe is on. */
    private double stick(int ch) {
        if (ch < 1 || ch > 18 || rcFailsafe) return 0;
        return stickRaw(ch);
    }

    private double stickRaw(int ch) {
        int v = rcIn[ch];
        if (v == 0) return 0;
        float min = param("RC" + ch + "_MIN", 1100), max = param("RC" + ch + "_MAX", 1900), trim = param("RC" + ch + "_TRIM", 1500);
        float dz = param("RC" + ch + "_DZ", 0);
        double x;
        if (v > trim + dz) x = (v - trim - dz) / Math.max(1, max - trim - dz);
        else if (v < trim - dz) x = -(trim - dz - v) / Math.max(1, trim - dz - min);
        else x = 0;
        if (param("RC" + ch + "_REVERSED", 0) >= 0.5f) x = -x;
        return Math.max(-1, Math.min(1, x));
    }

    private boolean neutral(int ch) {
        if (ch < 1 || ch > 18 || rcIn[ch] == 0) return true; // never sent: no input, no complaint
        return stickRaw(ch) == 0;
    }

    // ------------------------------------------------------------------ commands

    private void command(int cmd, float p1, float p2, float p3, float p4, double p5, double p6, float p7, boolean isInt,
                         MAVLinkPacket p, long now) {
        int r;
        switch (cmd) {
            case 400 -> r = p1 == 1f ? arm(p2 == FORCE_ARM, now) : disarm();
            case 176 -> {
                if (((int) p1 & 1) == 0) r = RESULT_UNSUPPORTED;
                else r = setMode((int) p2, now) ? RESULT_ACCEPTED : RESULT_FAILED;
            }
            case 511 -> { // SET_MESSAGE_INTERVAL
                int id = Math.round(p1);
                if (p2 < 0) interval.put(id, 0L);
                else if (p2 == 0) interval.put(id, 1000L);
                else interval.put(id, Math.max(10L, Math.round(p2 / 1000.0)));
                dueAt.put(id, now);
                r = RESULT_ACCEPTED;
            }
            case 512 -> r = requestMessage(Math.round(p1), now) ? RESULT_ACCEPTED : RESULT_FAILED;
            case 300 -> { // MISSION_START
                int first = Math.round(p1);
                if (mission.size() < 2) r = RESULT_FAILED;
                else {
                    if (first > 0 && first < mission.size()) missionCurrent = first;
                    r = setMode(RoverRules.MODE_AUTO, now) ? RESULT_ACCEPTED : RESULT_FAILED;
                }
            }
            case 224 -> { // DO_SET_MISSION_CURRENT
                int s = Math.round(p1);
                r = s >= 0 && s < mission.size() ? RESULT_ACCEPTED : RESULT_FAILED;
                if (r == RESULT_ACCEPTED) setMissionCurrent(s, now);
            }
            case 179 -> r = setHome(p1, p5, p6, isInt, now); // DO_SET_HOME
            case 178 -> { // DO_CHANGE_SPEED - measured (SITL-FINDINGS, self-driving speed): refused in HOLD and in GUIDED
                // before its first target; it lasts until the next mode change
                if (mode == RoverRules.MODE_HOLD || (mode == RoverRules.MODE_GUIDED && !guidedTargetGiven) || !(p2 > 0)) r = RESULT_FAILED;
                else {
                    navSpeedMs = p2;
                    r = RESULT_ACCEPTED;
                }
            }
            case 192 -> { // DO_REPOSITION, as ArduRover 4.7.3 answers it (measured, builder H's round 3):
                // COMMAND_LONG: UNSUPPORTED; COMMAND_INT: enters GUIDED, then with a speed (or NaN) FAILED - GUIDED refuses a
                // speed before its first target - and with -1 ("no change") drives there, ACCEPTED
                double la = p5 / 1e7, lo = p6 / 1e7;
                if (!isInt) r = RESULT_UNSUPPORTED;
                else if (!positionOk(now) || (la == 0 && lo == 0)) r = RESULT_FAILED;
                else if (mode != RoverRules.MODE_GUIDED && !setMode(RoverRules.MODE_GUIDED, now)) r = RESULT_FAILED;
                else if (Float.isNaN(p1) || (p1 > 0 && !guidedTargetGiven)) r = RESULT_FAILED;
                else {
                    if (p1 > 0) navSpeedMs = p1;
                    guidedTo((int) Math.round(la * 1e7), (int) Math.round(lo * 1e7));
                    r = RESULT_ACCEPTED;
                }
            }
            case 183 -> r = setServo(Math.round(p1), Math.round(p2)); // DO_SET_SERVO
            case 1000 -> { // DO_GIMBAL_MANAGER_PITCHYAW
                if (!mountThere()) r = RESULT_FAILED;
                else {
                    aimGimbal(p1, p2, p3, p4);
                    r = RESULT_ACCEPTED;
                }
            }
            case 1001 -> r = mountThere() ? RESULT_ACCEPTED : RESULT_FAILED; // DO_GIMBAL_MANAGER_CONFIGURE
            case 205 -> { // DO_MOUNT_CONTROL: p1 pitch, p3 yaw (deg)
                if (!mountThere()) r = RESULT_FAILED;
                else {
                    aimGimbal(p1, p3, Double.NaN, Double.NaN);
                    r = RESULT_ACCEPTED;
                }
            }
            case 531 -> r = zoom(Math.round(p1), p2); // SET_CAMERA_ZOOM
            case 2000 -> { // IMAGE_START_CAPTURE
                r = cameraThere() ? RESULT_ACCEPTED : RESULT_FAILED;
                if (r == RESULT_ACCEPTED) photos++;
            }
            case 2500, 2501 -> { // VIDEO_START / STOP_CAPTURE: the card records; CAMERA_SETTINGS' mode says so (CamPart reads it)
                r = cameraThere() ? RESULT_ACCEPTED : RESULT_FAILED;
                if (r == RESULT_ACCEPTED) recording = cmd == 2500;
            }
            case 203 -> r = cameraThere() ? RESULT_ACCEPTED : RESULT_FAILED;
            case 532 -> { // SET_CAMERA_FOCUS (round 5, L): AP_Camera takes the three auto types as AUTO; RANGE and RATE not here
                int type = Math.round(p1);
                r = type != 4 && type != 5 && type != 6 ? RESULT_DENIED : cameraThere() ? RESULT_ACCEPTED : RESULT_FAILED;
                if (r == RESULT_ACCEPTED) autofocuses++;
            }
            case 401 -> { // RUN_PREARM_CHECKS
                String why = armRefusal(now);
                if (why != null) text(2, "PreArm: " + why.substring(why.indexOf(':') + 2));
                r = RESULT_ACCEPTED;
            }
            case 246 -> { // PREFLIGHT_REBOOT_SHUTDOWN
                if (armed) r = RESULT_FAILED;
                else if (Math.round(p1) == 1) {
                    ack(cmd, RESULT_ACCEPTED, p.sysid, p.compid);
                    rebootUntil = now + 3000;
                    return;
                } else r = RESULT_UNSUPPORTED;
            }
            case 241 -> r = armed ? RESULT_FAILED : RESULT_ACCEPTED; // PREFLIGHT_CALIBRATION (nothing to calibrate here)
            case 42006 -> // FIXED_MAG_CAL_YAW: needs a position or one given (COMPASS_USE 0: accepted, nothing changes)
                    r = iparam("COMPASS_USE", 1) == 0 || positionOk(now) || p3 != 0 || p4 != 0 ? RESULT_ACCEPTED : RESULT_FAILED;
            case 194 -> { // DO_SET_REVERSE
                reverse = p1 >= 0.5f;
                r = RESULT_ACCEPTED;
            }
            default -> r = RESULT_UNSUPPORTED;
        }
        ack(cmd, r, p.sysid, p.compid);
        if (cmd == 400 || cmd == 176) heartbeat(); // ArduPilot's heartbeat shows the change soon after
    }

    private boolean requestMessage(int id, long now) {
        switch (id) {
            case msg_autopilot_version.MAVLINK_MSG_ID_AUTOPILOT_VERSION -> {
                msg_autopilot_version v = new msg_autopilot_version();
                v.flight_sw_version = (4L << 24) | (7L << 16) | (3L << 8) | 255L; // 4.7.3 official
                v.capabilities = 0xFFEF;
                send(v);
                return true;
            }
            case msg_home_position.MAVLINK_MSG_ID_HOME_POSITION -> {
                if (!homeSet) return false;
                homePosition();
                return true;
            }
            case msg_camera_settings.MAVLINK_MSG_ID_CAMERA_SETTINGS -> {
                if (!cameraThere()) return false;
                cameraSettings(now);
                return true;
            }
            case com.MAVLink.common.msg_camera_information.MAVLINK_MSG_ID_CAMERA_INFORMATION -> {
                if (!cameraThere()) return false;
                com.MAVLink.common.msg_camera_information c = new com.MAVLink.common.msg_camera_information();
                c.time_boot_ms = now - bootAt;
                String vendor = "Siyi", model = "ZR10";
                for (int i = 0; i < vendor.length(); i++) c.vendor_name[i] = (short) vendor.charAt(i);
                for (int i = 0; i < model.length(); i++) c.model_name[i] = (short) model.charAt(i);
                c.resolution_h = 1280;
                c.resolution_v = 720;
                send(c);
                return true;
            }
            default -> {
                return emit(id, now);
            }
        }
    }

    /** DO_SET_HOME: p1 1 = here (needs a position), else the place given. */
    private int setHome(float p1, double p5, double p6, boolean isInt, long now) {
        if (p1 >= 0.5f) {
            if (!positionOk(now)) return RESULT_FAILED;
            double[] ll = latLon();
            homeLat = ll[0];
            homeLon = ll[1];
        } else {
            double la = isInt ? p5 / 1e7 : p5, lo = isInt ? p6 / 1e7 : p6;
            if (Double.isNaN(la) || Double.isNaN(lo) || (la == 0 && lo == 0)) return RESULT_FAILED;
            homeLat = la;
            homeLon = lo;
        }
        homeSet = true;
        homePosition();
        return RESULT_ACCEPTED;
    }

    // ------------------------------------------------------------------ arming

    private int arm(boolean forced, long now) {
        if (armed) return RESULT_ACCEPTED;
        if (!forced) {
            String why = armRefusal(now);
            if (why != null) {
                text(2, why);
                return RESULT_FAILED;
            }
        }
        armed = true;
        text(6, "Throttle armed"); // measured
        if (positionOk(now)) {
            double[] ll = latLon(); // Rover sets home where it is armed
            homeLat = ll[0];
            homeLon = ll[1];
            homeSet = true;
            homePosition();
            srtlPath.clear();
            srtlPath.add(new double[]{north, east});
        }
        if (mode == RoverRules.MODE_AUTO) startMission(now);
        return RESULT_ACCEPTED;
    }

    private int disarm() {
        if (armed) text(6, "Throttle disarmed"); // measured
        armed = false;
        target = null;
        missionRunning = false;
        return RESULT_ACCEPTED;
    }

    /** Why ArduRover would refuse to arm now ("Arm: ..."), or null. */
    String armRefusal(long now) {
        if (mode == RoverRules.MODE_INITIALISING) return "Arm: Initialising ArduPilot";
        if (internalError) return "Arm: Internal errors 0x100000 l:239 flow_of_ctrl";
        if (rcFailsafe) return "Arm: Radio failsafe on";
        if ((iparam("RC_OPTIONS", 32) & 32) != 0 && !neutral(throttleCh)) return "Arm: Throttle (RC" + throttleCh + ") is not neutral";
        if ((iparam("RC_OPTIONS", 32) & 64) == 0) {
            if (!neutral(steerCh)) return "Arm: Roll (RC" + steerCh + ") is not neutral";
            if (!neutral(yawCh)) return "Arm: Yaw (RC" + yawCh + ") is not neutral";
            if (!neutral(pitchCh)) return "Arm: Pitch (RC" + pitchCh + ") is not neutral";
        }
        if (iparam("MNT1_TYPE", 0) != 0 && !o.gimbal) return "PreArm: Mount: not healthy";
        if (mode == RoverRules.MODE_RTL || mode == RoverRules.MODE_SMART_RTL) return "Arm: Mode not armable";
        if (needsPosition(mode) && !positionOk(now)) return "Arm: Need Position Estimate";
        if (iparam("ARMING_NEED_LOC", 0) == 1 && !positionOk(now)) return "Arm: Need Position Estimate";
        return null;
    }

    // ------------------------------------------------------------------ modes

    static boolean needsPosition(int m) {
        return m == RoverRules.MODE_ACRO || m == RoverRules.MODE_STEERING || m == RoverRules.MODE_LOITER || m == RoverRules.MODE_GUIDED
                || m == RoverRules.MODE_AUTO || m == RoverRules.MODE_RTL || m == RoverRules.MODE_SMART_RTL || m == RoverRules.MODE_CIRCLE
                || m == RoverRules.MODE_FOLLOW || m == RoverRules.MODE_SIMPLE || m == RoverRules.MODE_DOCK;
    }

    private boolean positionOk(long now) {
        return o.gps && now - bootAt >= o.positionAfterMs;
    }

    /** ArduRover's set_mode: false (and a text) when the mode can't be entered now. */
    private boolean setMode(int m, long now) {
        if (!ready) return false;
        if (m == mode) {
            if (m == RoverRules.MODE_AUTO && !missionRunning && armed) startMission(now);
            return true;
        }
        // measured on SITL 4.7.3 (instance 45): DISARMED, ACRO, STEERING, LOITER and GUIDED are taken even before the EKF
        // uses the GPS; ARMED, GUIDED, AUTO, RTL and SMART_RTL are refused until it does ("Flight mode change failed")
        boolean placed = positionOk(now) && homeSet;
        switch (m) {
            case RoverRules.MODE_MANUAL, RoverRules.MODE_HOLD -> {
            }
            case RoverRules.MODE_ACRO, RoverRules.MODE_STEERING, RoverRules.MODE_LOITER, RoverRules.MODE_GUIDED -> {
                if (!o.gps || (armed && !placed && m != RoverRules.MODE_ACRO)) return refused(m, "requires position");
            }
            case RoverRules.MODE_AUTO -> {
                if (mission.size() < 2) {
                    text(4, "No Mission. Can't set AUTO.");
                    return refused(m, "no mission");
                }
                if (!o.gps || (armed && !placed)) return refused(m, "requires position");
            }
            case RoverRules.MODE_RTL -> {
                if (!armed) {
                    // measured on SITL 4.7.3 (instance 45, runs 1 and 2): RTL asked while DISARMED is refused AND raises an
                    // internal error (0x100000, flow of control) after which every arming is refused ("Arm: Internal errors
                    // 0x100000 l:239 flow_of_ctrl") until the Pixhawk restarts
                    if (!internalError) text(2, "Internal Errors 0x100000");
                    internalError = true;
                    return refused(m, "disarmed");
                }
                if (!placed) return refused(m, "requires position");
            }
            case RoverRules.MODE_SMART_RTL -> {
                // measured (run 3): taken DISARMED after a drive (then "Arm: Mode not armable"); armed, needs the EKF's position
                if (!o.gps || (armed && !placed)) return refused(m, "requires position");
            }
            default -> {
                return refused(m, "unknown mode");
            }
        }
        if (m == RoverRules.MODE_SMART_RTL && srtlPath.isEmpty()) return refused(m, "SmartRTL unavailable");
        enter(m, now);
        return true;
    }

    /** Measured (SITL 4.7.3, instance 45): a refused mode change says only this. */
    private boolean refused(int m, String why) {
        text(4, "Flight mode change failed");
        return false;
    }

    private void enter(int m, long now) {
        mode = m;
        target = null;
        guidedTargetGiven = false;
        missionRunning = false;
        srtlIndex = -1;
        navSpeedMs = Double.NaN;
        switch (m) {
            case RoverRules.MODE_AUTO -> {
                if (armed) startMission(now);
            }
            case RoverRules.MODE_RTL -> target = toNe(homeLat, homeLon);
            case RoverRules.MODE_SMART_RTL -> {
                srtlIndex = srtlPath.size() - 1;
                target = srtlPath.get(srtlIndex).clone();
            }
            case RoverRules.MODE_LOITER -> target = new double[]{north, east};
            case RoverRules.MODE_GUIDED -> target = null; // stops where it is until given a target
            default -> {
            }
        }
    }

    /** GUIDED has had a target since it was entered (a speed is taken only then). */
    private boolean guidedTargetGiven;

    private void guidedTo(int latE7, int lonE7) {
        guidedTargetGiven = true;
        target = toNe(latE7 / 1e7, lonE7 / 1e7);
    }

    // ------------------------------------------------------------------ the mission

    private void askItem(long now) {
        int seq = upload.size();
        msg_mission_request_int r = new msg_mission_request_int();
        r.seq = seq;
        r.target_system = (short) uploadSysId;
        r.target_component = (short) uploadCompId;
        send(r);
        uploadAskedAt = now;
    }

    private void item(MissionItem it, int current, MAVLinkPacket p, long now) {
        if (current == 2) { // GUIDED "go here"
            if (mode == RoverRules.MODE_GUIDED) {
                guidedTo(it.latE7(), it.lonE7());
                missionAck(p.sysid, p.compid, 0);
            } else {
                missionAck(p.sysid, p.compid, 1);
            }
            return;
        }
        if (upload == null || it.seq() != upload.size()) return; // not asked for: the request is repeated
        upload.add(it);
        uploadTries = 0;
        if (upload.size() < uploadCount) {
            askItem(now);
            return;
        }
        mission.clear();
        mission.addAll(upload);
        missionId = routeId(mission);
        upload = null;
        missionCurrent = Math.min(1, mission.size() - 1);
        missionDone = false;
        missionAck(p.sysid, p.compid, 0);
        if (mode == RoverRules.MODE_AUTO && armed) startMission(now);
    }

    private void missionAck(int sysid, int compid, int type) {
        msg_mission_ack a = new msg_mission_ack();
        a.type = (short) type;
        a.opaque_id = type == 0 ? missionId : 0;
        a.target_system = (short) sysid;
        a.target_component = (short) compid;
        send(a);
    }

    private void itemOut(int seq, boolean asInt, MAVLinkPacket p) {
        if (seq < 0 || seq >= mission.size()) return;
        MissionItem it = mission.get(seq);
        if (seq == 0 && homeSet) it = new MissionItem(0, 16, 0, 0, 0, 0, 0, (int) Math.round(homeLat * 1e7), (int) Math.round(homeLon * 1e7), (float) o.altAmslM);
        if (asInt) {
            msg_mission_item_int m = new msg_mission_item_int();
            m.seq = seq;
            m.command = it.command();
            m.frame = (short) it.frame();
            m.param1 = it.p1();
            m.param2 = it.p2();
            m.param3 = it.p3();
            m.param4 = it.p4();
            m.x = it.latE7();
            m.y = it.lonE7();
            m.z = it.z();
            m.autocontinue = 1;
            m.current = (short) (seq == missionCurrent ? 1 : 0);
            m.target_system = (short) p.sysid;
            m.target_component = (short) p.compid;
            send(m);
        } else {
            msg_mission_item m = new msg_mission_item();
            m.seq = seq;
            m.command = it.command();
            m.frame = (short) it.frame();
            m.param1 = it.p1();
            m.param2 = it.p2();
            m.param3 = it.p3();
            m.param4 = it.p4();
            m.x = (float) (it.latE7() / 1e7);
            m.y = (float) (it.lonE7() / 1e7);
            m.z = it.z();
            m.autocontinue = 1;
            m.current = (short) (seq == missionCurrent ? 1 : 0);
            m.target_system = (short) p.sysid;
            m.target_component = (short) p.compid;
            send(m);
        }
    }

    private void startMission(long now) {
        missionRunning = true;
        missionDone = false;
        if (missionCurrent < 1 || missionCurrent >= mission.size()) missionCurrent = 1;
        beginItem(now);
    }

    private void setMissionCurrent(int seq, long now) {
        missionCurrent = Math.max(1, seq);
        if (missionRunning) beginItem(now);
    }

    /** The current item's start: a place to drive to, a wait, or a DO item done at once (and on to the next). */
    private void beginItem(long now) {
        int guard = 0;
        while (missionRunning && guard++ < 100) {
            if (missionCurrent >= mission.size()) {
                missionComplete(now);
                return;
            }
            MissionItem it = mission.get(missionCurrent);
            missionCurrentOut();
            switch (it.command()) {
                case 16 -> { // NAV_WAYPOINT
                    text(6, "Mission: " + missionCurrent + " WP"); // measured
                    target = toNe(it.latE7() / 1e7, it.lonE7() / 1e7);
                    loiterUntil = Math.round(Math.max(0, it.p1()) * 1000); // hold at the point, from arrival
                    return;
                }
                case 20 -> { // NAV_RETURN_TO_LAUNCH
                    target = toNe(homeLat, homeLon);
                    loiterUntil = 0;
                    return;
                }
                case 17 -> { // LOITER_UNLIM: stop there for good
                    target = it.latE7() == 0 && it.lonE7() == 0 ? new double[]{north, east} : toNe(it.latE7() / 1e7, it.lonE7() / 1e7);
                    loiterUntil = Long.MAX_VALUE;
                    return;
                }
                case 19 -> { // LOITER_TIME
                    target = it.latE7() == 0 && it.lonE7() == 0 ? new double[]{north, east} : toNe(it.latE7() / 1e7, it.lonE7() / 1e7);
                    loiterUntil = Math.round(Math.max(0, it.p1()) * 1000);
                    return;
                }
                case 93 -> { // NAV_DELAY: stand still p1 seconds
                    target = null;
                    delayUntil = now + Math.round(Math.max(0, it.p1()) * 1000);
                    return;
                }
                case 178 -> {
                    if (it.p2() > 0) navSpeedMs = it.p2();
                }
                case 194 -> reverse = it.p1() >= 0.5f;
                case 183 -> setServo(Math.round(it.p1()), Math.round(it.p2()));
                default -> {
                }
            }
            missionCurrent++;
        }
    }

    private long delayUntil;
    private long arrivedAt;

    private void itemReached(long now) {
        msg_mission_item_reached r = new msg_mission_item_reached();
        r.seq = missionCurrent;
        send(r);
        if (mission.get(missionCurrent).command() == 16) text(6, "Reached waypoint #" + missionCurrent); // measured
        missionCurrent++;
        arrivedAt = 0;
        beginItem(now);
    }

    private void missionComplete(long now) {
        missionRunning = false;
        missionDone = true;
        target = null;
        text(6, "Mission Complete");
        missionCurrentOut(); // measured (MIS_DONE_BEHAVE 0): it stays in AUTO, stopped, the mission's state COMPLETE (5)
    }

    private void missionCurrentOut() {
        msg_mission_current c = new msg_mission_current();
        c.seq = Math.max(0, missionCurrent);
        c.total = Math.max(0, mission.size() - 1);
        c.mission_state = (short) (mission.size() < 2 ? 1 : missionDone ? 5 : missionRunning ? 3 : mode == RoverRules.MODE_AUTO ? 4 : 2);
        c.mission_mode = (short) (mode == RoverRules.MODE_AUTO ? 1 : 0);
        c.mission_id = missionId; // the route's id (4.7: a checksum of it), as MISSION_ACK's opaque_id gave it
        send(c);
    }

    // ------------------------------------------------------------------ outputs

    private int setServo(int output, int pwm) {
        if (output < 1 || output > 16) return RESULT_FAILED;
        int fn = iparam("SERVO" + output + "_FUNCTION", 0);
        if (fn == 0) {
            setServoLatch[output] = pwm;
            return RESULT_ACCEPTED;
        }
        if (fn == 1 || (fn >= 51 && fn <= 66)) { // a pass-through: until its RC channel changes
            int ch = fn == 1 ? output : fn - 50;
            setServoLatch[output] = pwm;
            setServoRcAt[output] = rcIn[ch];
            return RESULT_ACCEPTED;
        }
        text(4, "ServoRelayEvent: Channel " + output + " is already in use");
        return RESULT_FAILED;
    }

    /** Every output as SERVO_OUTPUT_RAW says it. */
    private void updateOutputs(long now) {
        for (int i = 1; i <= 16; i++) {
            int fn = iparam("SERVO" + i + "_FUNCTION", 0);
            int us;
            switch (fn) {
                case 26 -> us = steeringPulse(i);
                case 70 -> us = (int) Math.round(throttleOutUs);
                case 94, 95 -> {
                    int k = fn - 94;
                    int ch = SCRIPT[k][0];
                    int min = iparam("SERVO" + i + "_MIN", 1100), max = iparam("SERVO" + i + "_MAX", 1900);
                    if (iparam("SERVO" + i + "_REVERSED", 0) == 1) {
                        int t = min;
                        min = max;
                        max = t;
                    }
                    us = iparam("SCR_ENABLE", 0) == 1 ? (scriptOn[ch] ? max : min) : 0;
                }
                case 0 -> us = setServoLatch[i];
                default -> {
                    if (fn == 1 || (fn >= 51 && fn <= 66)) {
                        int ch = fn == 1 ? i : fn - 50;
                        if (setServoLatch[i] != 0 && rcIn[ch] == setServoRcAt[i]) us = setServoLatch[i];
                        else {
                            setServoLatch[i] = 0;
                            us = rcIn[ch];
                        }
                    } else us = 0;
                }
            }
            servo[i - 1] = us;
        }
    }

    /** tools/rover/draupne_switches.lua (the pilot's toggle_servos.lua's rule, our words), once a tick (it runs at 50 Hz). */
    private void script(long now) {
        if (iparam("SCR_ENABLE", 0) != 1) return;
        for (int k = 0; k < SCRIPT.length; k++) {
            int ch = SCRIPT[k][0];
            int pwm = rcIn[ch];
            if (!scriptLatched[ch]) {
                if (pwm > 1800) {
                    if (scriptHighSince[ch] == 0) scriptHighSince[ch] = now;
                    else if (now - scriptHighSince[ch] >= 60) {
                        scriptLatched[ch] = true;
                        scriptOn[ch] = !scriptOn[ch];
                        text(6, SCRIPT_NAMES[k] + " " + (scriptOn[ch] ? "ON" : "OFF"));
                    }
                } else {
                    scriptHighSince[ch] = 0;
                }
            } else if (pwm < 1600) {
                scriptLatched[ch] = false;
                scriptHighSince[ch] = 0;
            }
        }
    }

    /** draupne-driveback.lua: the HOLD it found the Pi gone in (0: none), and once a stop. */
    private long driveBackHeldSince;
    private boolean driveBackDone;

    /**
     * tools/rover/draupne-driveback.lua, as it reads (5 a second there; every tick here): armed, in HOLD, the Pi gone (no
     * RC input and no ground station for DRV_GONE_MS): after DRV_WAIT s SMART_RTL, else RTL - only with a position and
     * every DRV_OUTS output at an end; once a stop; DRV_WAIT 0 is off.
     */
    private void driveBack(long now) {
        if (iparam("SCR_ENABLE", 0) != 1) return;
        float wait = param("DRV_WAIT", 0);
        boolean rcValid = !rcFailsafe;
        boolean gone = !rcValid && (gcsSeenAt == 0 || now - gcsSeenAt >= param("DRV_GONE_MS", 3000));
        if (wait <= 0 || !armed || !gone) {
            driveBackHeldSince = 0;
            driveBackDone = false;
            return;
        }
        if (driveBackDone) return;
        if (mode != RoverRules.MODE_HOLD) {
            driveBackHeldSince = 0;
            return;
        }
        if (driveBackHeldSince == 0) {
            driveBackHeldSince = now;
            text(4, "DRAUPNE: Pi gone: holding, driving back in " + (int) wait + " s");
        }
        if (now - driveBackHeldSince < wait * 1000) return;
        driveBackDone = true;
        if (!positionOk(now)) {
            text(4, "DRAUPNE: Pi gone: no GPS position, staying in HOLD");
            return;
        }
        int mask = iparam("DRV_OUTS", 0);
        float lo = param("DRV_OUT_LO", 1100), hi = param("DRV_OUT_HI", 1900);
        for (int ch = 0; ch < 16; ch++) {
            if ((mask >> ch & 1) == 0) continue;
            int pwm = servo[ch];
            if (Math.abs(pwm - lo) > 25 && Math.abs(pwm - hi) > 25) {
                text(4, "DRAUPNE: Pi gone: output " + (ch + 1) + " not at an end, staying in HOLD");
                return;
            }
        }
        if (setMode(RoverRules.MODE_SMART_RTL, now)) text(4, "DRAUPNE: Pi gone: driving back along the track (SMART_RTL)");
        else if (setMode(RoverRules.MODE_RTL, now)) text(4, "DRAUPNE: Pi gone: driving back straight home (RTL)");
        else text(4, "DRAUPNE: Pi gone: SMART_RTL and RTL refused, staying in HOLD");
    }

    // ------------------------------------------------------------------ the gimbal and camera

    private boolean mountThere() {
        return iparam("MNT1_TYPE", 0) != 0 && o.gimbal;
    }

    private boolean cameraThere() {
        return mountThere() && iparam("CAM1_TYPE", 0) == 4;
    }

    /** Angles (deg; NaN: none) or rates (deg/s; NaN: none) for the head. */
    private void aimGimbal(double pitch, double yaw, double pitchRate, double yawRate) {
        if (!Double.isNaN(pitch) || !Double.isNaN(yaw)) {
            gimbalPitchTarget = Double.isNaN(pitch) ? gimbalPitchDeg : pitch;
            gimbalYawTarget = Double.isNaN(yaw) ? gimbalYawDeg : yaw;
            gimbalPitchRate = gimbalYawRate = 0;
        } else {
            gimbalPitchTarget = gimbalYawTarget = Double.NaN;
            gimbalPitchRate = Double.isNaN(pitchRate) ? 0 : pitchRate;
            gimbalYawRate = Double.isNaN(yawRate) ? 0 : yawRate;
        }
    }

    private int zoom(int type, float value) {
        if (!cameraThere()) return RESULT_UNSUPPORTED; // measured: 3 with no camera instance
        switch (type) {
            case 1 -> zoomRate = Math.signum(value) * 25; // continuous: full range in 4 s
            case 2 -> {
                zoomPct = Math.max(0, Math.min(100, value));
                zoomRate = 0;
            }
            case 0 -> zoomPct = Math.max(0, Math.min(100, zoomPct + value * 10));
            default -> {
                return RESULT_UNSUPPORTED;
            }
        }
        return RESULT_ACCEPTED;
    }

    private void gimbalStep(double dt) {
        float yMin = param("MNT1_YAW_MIN", -80), yMax = param("MNT1_YAW_MAX", 80), pMin = param("MNT1_PITCH_MIN", -90), pMax = param("MNT1_PITCH_MAX", 25);
        double slew = 120 * dt; // the head's own top speed, deg/s
        if (!Double.isNaN(gimbalYawTarget)) {
            gimbalYawDeg += clamp(clamp(gimbalYawTarget, yMin, yMax) - gimbalYawDeg, -slew, slew);
            gimbalPitchDeg += clamp(clamp(gimbalPitchTarget, pMin, pMax) - gimbalPitchDeg, -slew, slew);
        } else {
            gimbalYawDeg = clamp(gimbalYawDeg + clamp(gimbalYawRate, -120, 120) * dt, yMin, yMax);
            gimbalPitchDeg = clamp(gimbalPitchDeg + clamp(gimbalPitchRate, -120, 120) * dt, pMin, pMax);
        }
        zoomPct = clamp(zoomPct + zoomRate * dt, 0, 100);
    }

    private void cameraSettings(long now) {
        msg_camera_settings c = new msg_camera_settings();
        c.time_boot_ms = now - bootAt;
        c.mode_id = (short) (recording ? 1 : 0); // CAMERA_MODE_VIDEO while the card records
        c.zoomLevel = (float) zoomPct;
        c.focusLevel = Float.NaN;
        send(c);
    }

    // ------------------------------------------------------------------ the tick

    private void tickLoop() {
        while (open) {
            try {
                tick(clock.getAsLong());
            } catch (RuntimeException ignored) {
                // the next tick
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    /** One step to now: failsafes, the script, the mode's driving, the vehicle, the pack, the streams. */
    public synchronized void tick(long now) {
        double dt = Math.max(0, Math.min(0.2, (now - lastTickAt) / 1000.0));
        lastTickAt = now;
        if (rebootUntil != 0) {
            if (now < rebootUntil) {
                coast(dt);
                return;
            }
            rebootUntil = 0;
            boot(now);
        }
        bootSteps(now);
        failsafes(now);
        rudderArming(now);
        script(now);
        driveBack(now);
        drive(now, dt);
        updateOutputs(now);
        physics(dt);
        battery(dt);
        gimbalStep(dt);
        streams(now);
    }

    private void failsafes(long now) {
        double fsTimeout = Math.max(0.1, param("RC_FS_TIMEOUT", 1)) * 1000;
        boolean thrLow = iparam("FS_THR_ENABLE", 1) != 0 && throttleCh >= 1 && rcIn[throttleCh] != 0 && rcIn[throttleCh] < param("FS_THR_VALUE", 910);
        boolean rcNow = iparam("FS_THR_ENABLE", 1) != 0 && (now - rcInputAt > fsTimeout || thrLow);
        if (rcNow && !rcFailsafe) {
            rcFailsafe = true;
            rcFailsafeSince = now;
            rcFailsafeActed = false;
        } else if (!rcNow && rcFailsafe) {
            rcFailsafe = false;
            if (rcFailsafeActed) text(6, "Radio Failsafe Cleared");
        }
        long actAfter = Math.round(param("FS_TIMEOUT", 1.5f) * 1000);
        if (rcFailsafe && !rcFailsafeActed && now - rcFailsafeSince >= actAfter) {
            rcFailsafeActed = true;
            text(2, "Radio Failsafe");
            failsafeAction(now);
        }
        // the GCS failsafe: only once a GCS was seen
        if (iparam("FS_GCS_ENABLE", 0) != 0 && gcsSeenAt != 0) {
            boolean gone = now - gcsSeenAt > param("FS_GCS_TIMEOUT", 5) * 1000;
            if (gone && !gcsFailsafe) {
                gcsFailsafe = true;
                gcsFailsafeSince = now;
                gcsFailsafeActed = false;
            } else if (!gone && gcsFailsafe) {
                gcsFailsafe = false;
                if (gcsFailsafeActed) text(6, "GCS Failsafe Cleared");
            }
            if (gcsFailsafe && !gcsFailsafeActed && now - gcsFailsafeSince >= actAfter) {
                gcsFailsafeActed = true;
                text(2, "GCS Failsafe");
                failsafeAction(now);
            }
        }
    }

    /** FS_ACTION, as ArduRover's failsafe_trigger: not while in HOLD (FS_OPTIONS bit 0 off) or RTL. */
    private void failsafeAction(long now) {
        if (mode == RoverRules.MODE_RTL) return;
        if (mode == RoverRules.MODE_HOLD && (iparam("FS_OPTIONS", 0) & 1) == 0) return;
        if (!armed) { // disarmed (the boot's failsafe): HOLD whatever FS_ACTION says - measured only with FS_ACTION 2
            enter(RoverRules.MODE_HOLD, now);
            return;
        }
        switch (iparam("FS_ACTION", 2)) {
            case 0 -> {
            }
            case 1 -> {
                if (!setMode(RoverRules.MODE_RTL, now)) enter(RoverRules.MODE_HOLD, now);
            }
            case 3 -> {
                if (!setMode(RoverRules.MODE_SMART_RTL, now) && !setMode(RoverRules.MODE_RTL, now)) enter(RoverRules.MODE_HOLD, now);
            }
            case 4 -> {
                if (!setMode(RoverRules.MODE_SMART_RTL, now)) enter(RoverRules.MODE_HOLD, now);
            }
            default -> enter(RoverRules.MODE_HOLD, now);
        }
    }

    /** ARMING_RUDDER: the steering held at an end with the throttle centred for 3 s (measured: 3.1 s). */
    private void rudderArming(long now) {
        int rule = iparam("ARMING_RUDDER", 0);
        double s = stick(steerCh), t = stick(throttleCh);
        int dir = rule == 0 || t != 0 ? 0 : s > 0.9 ? 1 : s < -0.9 ? -1 : 0;
        if (dir == 1 && armed) dir = 0;
        if (dir == -1 && (!armed || rule != 2 || Math.abs(speedMs) > 0.3)) dir = 0;
        if (dir != rudderDir) {
            rudderDir = dir;
            rudderSince = now;
            return;
        }
        if (dir != 0 && now - rudderSince >= 3000) {
            rudderSince = now + 1_000_000; // once
            if (dir == 1) arm(false, now);
            else disarm();
        }
    }

    /** The mode's wish for steering (-1..1) and throttle (-1..1, before the slew). */
    private void drive(long now, double dt) {
        double steer = 0, thr = 0;
        if (armed) {
            switch (mode) {
                case RoverRules.MODE_MANUAL -> {
                    steer = stick(steerCh);
                    thr = stick(throttleCh);
                }
                case RoverRules.MODE_ACRO, RoverRules.MODE_STEERING -> {
                    double want = stick(throttleCh) * speedMax();
                    thr = speedToThrottle(want);
                    double rate = stick(steerCh) * param("ACRO_TURN_RATE", 180);
                    steer = rateToSteer(rate);
                }
                case RoverRules.MODE_GUIDED, RoverRules.MODE_AUTO, RoverRules.MODE_RTL, RoverRules.MODE_SMART_RTL, RoverRules.MODE_LOITER -> {
                    double[] st = navigate(now);
                    steer = st[0];
                    thr = st[1];
                }
                default -> {
                }
            }
        }
        steerOutUs = 1500 + clamp(steer, -1, 1) * 400;
        double want = 1500 + clamp(thr, -1, 1) * 400 * param("MOT_THR_MAX", 100) / 100.0;
        // MOT_SLEWRATE: percent of one side's travel a second - measured in SITL: 1661 back to 1500 in 0.31 - 0.35 s with a
        // 500 us side (SERVO2 1000..2000), i.e. 100 %/s; the real rover's side is 400 us (SERVO2 1100..1900)
        double slewUs = Math.max(1, param("MOT_SLEWRATE", 100)) / 100.0 * 400 * dt;
        if (param("MOT_SLEWRATE", 100) <= 0) throttleOutUs = want;
        else throttleOutUs += clamp(want - throttleOutUs, -slewUs, slewUs);
    }

    private double speedMax() {
        float sm = param("SPEED_MAX", 0);
        if (sm > 0) return sm;
        float cs = param("CRUISE_SPEED", 2), ct = param("CRUISE_THROTTLE", 50);
        return ct > 0 ? Math.min(o.topSpeedMs, cs * 100.0 / ct) : o.topSpeedMs;
    }

    private double speedToThrottle(double ms) {
        if (Math.abs(ms) < 0.05) return 0;
        return clamp(ms / o.topSpeedMs + Math.signum(ms) * ESC_DEADBAND, -1, 1);
    }

    /** A turn rate (deg/s) into steering at the speed now; full lock below walking pace. */
    private double rateToSteer(double rateDegS) {
        double v = Math.max(0.5, Math.abs(speedMs));
        double perFull = Math.toDegrees(v / minRadius());
        return clamp(rateDegS / perFull, -1, 1) * (speedMs < -0.1 ? -1 : 1);
    }

    private double minRadius() {
        return Math.max(0.5, param("TURN_RADIUS", 0.9f));
    }

    /** {steer, throttle} towards the target (GUIDED, AUTO, RTL, SMART_RTL, LOITER); stopped when there is none. */
    private double[] navigate(long now) {
        if (mode == RoverRules.MODE_AUTO && missionRunning && target == null) {
            if (delayUntil != 0 && now >= delayUntil) {
                delayUntil = 0;
                itemReached(now);
            }
            return new double[]{0, 0};
        }
        if (target == null) return new double[]{0, 0};
        double dn = target[0] - north, de = target[1] - east, dist = Math.hypot(dn, de);
        double radius = Math.max(0.5, param("WP_RADIUS", 2));
        boolean holdHere = mode == RoverRules.MODE_LOITER || (mode == RoverRules.MODE_AUTO && arrivedAt != 0);
        if (dist <= radius || holdHere) {
            if (arrived(now)) return new double[]{0, 0};
            if (dist <= radius) return new double[]{0, 0};
        }
        double speed = !Double.isNaN(navSpeedMs) ? navSpeedMs
                : mode == RoverRules.MODE_RTL && param("RTL_SPEED", 0) > 0 ? param("RTL_SPEED", 0) : param("WP_SPEED", 2);
        speed = Math.min(speed, Math.max(0.6, dist * 0.8)); // slows into the point
        double bearing = Math.toDegrees(Math.atan2(de, dn));
        boolean back = reverse && mode == RoverRules.MODE_AUTO;
        double facing = back ? norm360(headingDeg + 180) : headingDeg;
        double err = wrap180(bearing - facing);
        if (Math.abs(err) > 60) speed = Math.min(speed, 1.0); // turning round first
        double rate = clamp(err * 2.0, -param("ATC_STR_RAT_MAX", 120), param("ATC_STR_RAT_MAX", 120));
        double thr = speedToThrottle(back ? -speed : speed);
        double steer = rateToSteer(back ? -rate : rate);
        return new double[]{steer, thr};
    }

    /** At the target: what the mode does next; true while it stands there. */
    private boolean arrived(long now) {
        switch (mode) {
            case RoverRules.MODE_AUTO -> {
                if (!missionRunning) return true; // done: stands there in AUTO
                if (arrivedAt == 0) arrivedAt = now;
                if (loiterUntil == Long.MAX_VALUE) return true;
                if (now - arrivedAt >= loiterUntil) itemReached(now);
                return true;
            }
            case RoverRules.MODE_SMART_RTL -> {
                if (srtlIndex > 0) {
                    srtlIndex--;
                    target = srtlPath.get(srtlIndex).clone();
                    return false;
                }
                return true;
            }
            default -> {
                return true; // GUIDED, RTL, LOITER: stops there and stays in the mode
            }
        }
    }

    // ------------------------------------------------------------------ the vehicle

    /** Below this share of full throttle the ESCs do nothing (the real rover: about 8 % of the trigger at a 40 % limit). */
    static final double ESC_DEADBAND = 0.03;
    /** Speed lag (s), coasting deceleration with the throttle at neutral (m/s^2), grip (m/s^2). */
    static final double LAG_S = 0.7, COAST_MS2 = 2.0, GRIP_MS2 = 6.0;

    private void physics(double dt) {
        if (dt <= 0) return;
        double tf = (throttleOutUs - 1500) / 400.0;
        double want = Math.abs(tf) < ESC_DEADBAND ? 0 : (tf - Math.signum(tf) * ESC_DEADBAND) / (1 - ESC_DEADBAND) * o.topSpeedMs;
        if (want == 0) {
            double dv = COAST_MS2 * dt;
            speedMs = Math.abs(speedMs) <= dv ? 0 : speedMs - Math.signum(speedMs) * dv;
        } else {
            speedMs += (want - speedMs) * Math.min(1, dt / LAG_S);
        }
        // the steering servo follows in about 0.1 s; the turn from speed and lock, never more than the grip allows
        double sf = (servo(26) - 1500) / 400.0;
        steerFrac += (sf - steerFrac) * Math.min(1, dt / 0.1);
        double rate = speedMs * steerFrac / minRadius(); // rad/s
        double v = Math.abs(speedMs);
        if (v > 0.1) rate = clamp(rate, -GRIP_MS2 / v, GRIP_MS2 / v);
        yawRateDegS = Math.toDegrees(rate);
        headingDeg = norm360(headingDeg + yawRateDegS * dt);
        double h = Math.toRadians(headingDeg);
        north += speedMs * Math.cos(h) * dt;
        east += speedMs * Math.sin(h) * dt;
        // SmartRTL's breadcrumbs while armed
        if (armed && o.gps && !srtlPath.isEmpty()) {
            double[] last = srtlPath.get(srtlPath.size() - 1);
            if (Math.hypot(north - last[0], east - last[1]) >= Math.max(0.5, param("SRTL_ACCURACY", 2))
                    && srtlPath.size() < Math.max(10, iparam("SRTL_POINTS", 300)) && mode != RoverRules.MODE_SMART_RTL) {
                srtlPath.add(new double[]{north, east});
            }
        }
    }

    /** The output of this function (26 steering, 70 throttle), 1500 when none. */
    private int servo(int function) {
        if (function == 26) { // what the steering servo gets: its output's pulse (round 11: SERVOn_REVERSED mirrors it)
            for (int i = 1; i <= 16; i++) if (iparam("SERVO" + i + "_FUNCTION", 0) == 26) return steeringPulse(i);
            return (int) Math.round(steerOutUs);
        }
        return function == 70 ? (int) Math.round(throttleOutUs) : 1500;
    }

    /**
     * Round 11 (ROVER > BOOT > STEERING REVERSED): the steering's pulse on this output - mirrored about 1500 when its
     * SERVOn_REVERSED is 1, as ArduRover 4.7 does (RoverSteerSignSitlTest); the servo is mounted the normal way round, so
     * the rover then turns the other way.
     */
    private int steeringPulse(int output) {
        int us = (int) Math.round(steerOutUs);
        return iparam("SERVO" + output + "_REVERSED", 0) == 1 ? 3000 - us : us;
    }

    private void coast(double dt) {
        throttleOutUs = 1500;
        steerOutUs = 1500;
        physics(dt);
    }

    private void battery(double dt) {
        double tf = Math.abs((throttleOutUs - 1500) / 400.0);
        currentA = 0.45 + (armed ? 0.3 : 0) + 25 * Math.pow(tf, 1.3) * Math.min(1, Math.abs(speedMs) / 1.0 + 0.3);
        usedMah = Math.min(o.capacityMah, usedMah + currentA * dt / 3.6 * o.drainFactor);
        voltageV = restCellV(1 - usedMah / o.capacityMah) * o.cells - currentA * 0.015 * o.cells;
    }

    /** A Li-ion cell at rest, V, by charge 0..1. */
    static double restCellV(double soc) {
        double[][] c = {{0, 2.9}, {0.05, 3.1}, {0.2, 3.4}, {0.5, 3.65}, {0.8, 3.95}, {1, 4.15}};
        soc = clamp(soc, 0, 1);
        for (int i = 1; i < c.length; i++) {
            if (soc <= c[i][0]) return c[i - 1][1] + (c[i][1] - c[i - 1][1]) * (soc - c[i - 1][0]) / (c[i][0] - c[i - 1][0]);
        }
        return c[c.length - 1][1];
    }

    // ------------------------------------------------------------------ streams

    private void streams(long now) {
        for (Map.Entry<Integer, Long> e : new ArrayList<>(interval.entrySet())) {
            long iv = e.getValue();
            if (iv <= 0) continue;
            long due = dueAt.getOrDefault(e.getKey(), now);
            if (now < due) continue;
            dueAt.put(e.getKey(), Math.max(due + iv, now - iv)); // no burst after a stall
            emit(e.getKey(), now);
        }
    }

    /** One message of this id now; false: not one it sends. */
    private boolean emit(int id, long now) {
        long boot = now - bootAt;
        switch (id) {
            case 0 -> heartbeat();
            case 1 -> {
                msg_sys_status s = new msg_sys_status();
                s.onboard_control_sensors_present = 0x0321FC2F;
                s.onboard_control_sensors_enabled = 0x0321FC2F;
                s.onboard_control_sensors_health = armRefusal(now) == null ? 0x1321FC2F : 0x0321FC2F; // bit 28: pre-arm good
                s.voltage_battery = (int) Math.round(voltageV * 1000);
                s.current_battery = (short) Math.round(currentA * 100);
                s.battery_remaining = (byte) Math.round(remainingPct());
                s.load = 300;
                send(s);
            }
            case 2 -> {
                msg_system_time t = new msg_system_time();
                t.time_unix_usec = System.currentTimeMillis() * 1000L;
                t.time_boot_ms = boot;
                send(t);
            }
            case 24 -> {
                msg_gps_raw_int g = new msg_gps_raw_int();
                double[] ll = latLon();
                g.time_usec = boot * 1000L;
                g.fix_type = (short) (o.gps ? 3 : 1);
                g.lat = o.gps ? (int) Math.round(ll[0] * 1e7) : 0;
                g.lon = o.gps ? (int) Math.round(ll[1] * 1e7) : 0;
                g.alt = o.gps ? (int) Math.round(o.altAmslM * 1000) : 0;
                g.eph = o.gps ? 90 : 9999;
                g.epv = o.gps ? 130 : 9999;
                g.vel = (int) Math.round(Math.abs(speedMs) * 100);
                g.cog = (int) Math.round(norm360(speedMs < 0 ? headingDeg + 180 : headingDeg) * 100) % 36000;
                g.satellites_visible = (short) (o.gps ? 14 : 0);
                send(g);
            }
            case 30 -> {
                msg_attitude a = new msg_attitude();
                a.time_boot_ms = boot;
                double[] pr = pitchRollDeg();
                a.roll = (float) Math.toRadians(pr[1]);
                a.pitch = (float) Math.toRadians(pr[0]);
                a.yaw = (float) Math.toRadians(wrap180(headingDeg));
                a.yawspeed = (float) Math.toRadians(yawRateDegS);
                send(a);
            }
            case 33 -> {
                msg_global_position_int g = new msg_global_position_int();
                double[] ll = latLon();
                boolean placed = o.gps && boot >= o.positionAfterMs;
                g.time_boot_ms = boot;
                g.lat = placed ? (int) Math.round(ll[0] * 1e7) : 0;
                g.lon = placed ? (int) Math.round(ll[1] * 1e7) : 0;
                g.alt = (int) Math.round((o.altAmslM + groundM(north, east)) * 1000);
                g.relative_alt = (int) Math.round((groundM(north, east) - groundM(0, 0)) * 1000);
                double h = Math.toRadians(headingDeg);
                g.vx = (short) Math.round(speedMs * Math.cos(h) * 100);
                g.vy = (short) Math.round(speedMs * Math.sin(h) * 100);
                g.vz = 0;
                g.hdg = (int) Math.round(headingDeg * 100) % 36000;
                send(g);
            }
            case 36 -> {
                msg_servo_output_raw s = new msg_servo_output_raw();
                s.time_usec = boot * 1000L;
                s.port = 0;
                s.servo1_raw = servo[0];
                s.servo2_raw = servo[1];
                s.servo3_raw = servo[2];
                s.servo4_raw = servo[3];
                s.servo5_raw = servo[4];
                s.servo6_raw = servo[5];
                s.servo7_raw = servo[6];
                s.servo8_raw = servo[7];
                s.servo9_raw = servo[8];
                s.servo10_raw = servo[9];
                s.servo11_raw = servo[10];
                s.servo12_raw = servo[11];
                s.servo13_raw = servo[12];
                s.servo14_raw = servo[13];
                s.servo15_raw = servo[14];
                s.servo16_raw = servo[15];
                send(s);
            }
            case 42 -> missionCurrentOut();
            case 65 -> {
                msg_rc_channels r = new msg_rc_channels();
                r.time_boot_ms = boot;
                r.chan1_raw = rcIn[1];
                r.chan2_raw = rcIn[2];
                r.chan3_raw = rcIn[3];
                r.chan4_raw = rcIn[4];
                r.chan5_raw = rcIn[5];
                r.chan6_raw = rcIn[6];
                r.chan7_raw = rcIn[7];
                r.chan8_raw = rcIn[8];
                r.chan9_raw = rcIn[9];
                r.chan10_raw = rcIn[10];
                r.chan11_raw = rcIn[11];
                r.chan12_raw = rcIn[12];
                r.chan13_raw = rcIn[13];
                r.chan14_raw = rcIn[14];
                r.chan15_raw = rcIn[15];
                r.chan16_raw = rcIn[16];
                r.chan17_raw = rcIn[17];
                r.chan18_raw = rcIn[18];
                r.chancount = 16;
                r.rssi = 0;
                send(r);
            }
            case 74 -> {
                msg_vfr_hud v = new msg_vfr_hud();
                v.groundspeed = (float) Math.abs(speedMs);
                v.airspeed = v.groundspeed;
                v.heading = (short) (Math.round(headingDeg) % 360);
                v.throttle = (int) Math.round(Math.abs((throttleOutUs - 1500) / 4.0));
                v.alt = (float) o.altAmslM;
                send(v);
            }
            case 147 -> {
                msg_battery_status b = new msg_battery_status();
                int mv = (int) Math.round(voltageV * 1000);
                java.util.Arrays.fill(b.voltages, 0xFFFF);
                b.voltages[0] = Math.min(65534, mv);
                b.current_battery = (short) Math.round(currentA * 100);
                b.current_consumed = (int) Math.round(usedMah);
                b.energy_consumed = -1;
                b.battery_remaining = (byte) Math.round(remainingPct());
                b.temperature = Short.MAX_VALUE;
                send(b);
            }
            case 242 -> {
                if (!homeSet) return false;
                homePosition();
            }
            case 260 -> {
                if (!cameraThere()) return false;
                cameraSettings(now);
            }
            case 285 -> {
                if (!mountThere()) return false;
                msg_gimbal_device_attitude_status g = new msg_gimbal_device_attitude_status();
                g.time_boot_ms = boot;
                g.flags = 44; // roll lock, pitch lock, yaw in the vehicle frame (4.7.3)
                g.gimbal_device_id = 1;
                // the ZR10 hangs upside down: roll 180, yaw 180 - its yaw against the nose (measured on the rover)
                float[] q = quaternion(180, gimbalPitchDeg, 180 - gimbalYawDeg);
                System.arraycopy(q, 0, g.q, 0, 4);
                g.angular_velocity_x = Float.NaN;
                g.angular_velocity_y = Float.NaN;
                g.angular_velocity_z = Float.NaN;
                g.delta_yaw = Float.NaN;
                g.delta_yaw_velocity = Float.NaN;
                send(g);
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    private void heartbeat() {
        msg_heartbeat h = new msg_heartbeat();
        h.custom_mode = mode;
        h.type = MAV_TYPE_GROUND_ROVER;
        h.autopilot = AUTOPILOT_ARDUPILOT;
        int base = 1; // custom mode enabled
        if (armed) base |= 128;
        if (mode == RoverRules.MODE_MANUAL || mode == RoverRules.MODE_ACRO || mode == RoverRules.MODE_STEERING) base |= 64;
        if (needsPosition(mode)) base |= 8 | 16;
        h.base_mode = (short) base;
        h.system_status = (short) (armed ? 4 : 3);
        h.mavlink_version = 3;
        send(h);
    }

    private void homePosition() {
        msg_home_position m = new msg_home_position();
        m.latitude = (int) Math.round(homeLat * 1e7);
        m.longitude = (int) Math.round(homeLon * 1e7);
        m.altitude = (int) Math.round(o.altAmslM * 1000);
        m.q[0] = 1;
        m.time_usec = (clock.getAsLong() - bootAt) * 1000L;
        send(m);
    }

    private double remainingPct() {
        return clamp(100 * (1 - usedMah / o.capacityMah), 0, 100);
    }

    // ------------------------------------------------------------------ the ground's slope

    private double tiltPitchDeg, tiltRollDeg;

    /** The ground's height here over its height at the start (m): rolling hills ({@link Options#hillM}), or flat. */
    double groundM(double n, double e) {
        if (o.hillM <= 0) return 0;
        double l = Math.max(2, o.hillLengthM);
        return o.hillM * (Math.sin(n / l) * Math.cos(e / (1.3 * l)) + 0.5 * Math.sin((n + e) / (2.1 * l)));
    }

    /**
     * {pitch, roll} in degrees as ATTITUDE says them: the slope under the rover along its heading (+ nose up) and across
     * it (+ the right side down), a little lean in turns, and a set tilt ({@link #setTilt}).
     */
    public synchronized double[] pitchRollDeg() {
        double h = Math.toRadians(headingDeg), d = 0.5;
        double fn = Math.cos(h), fe = Math.sin(h), rn = -Math.sin(h), re = Math.cos(h);
        double along = (groundM(north + fn * d, east + fe * d) - groundM(north - fn * d, east - fe * d)) / (2 * d);
        double across = (groundM(north + rn * d, east + re * d) - groundM(north - rn * d, east - re * d)) / (2 * d);
        double lean = clamp(speedMs * Math.toRadians(yawRateDegS) / 9.81, -0.3, 0.3) * 0.15; // a little body roll in turns
        return new double[]{Math.toDegrees(Math.atan(along)) + tiltPitchDeg,
                Math.toDegrees(-Math.atan(across) + lean) + tiltRollDeg};
    }

    /** A tilt of its own on top of the ground's (tests, DEMO): pitch + nose up, roll + right side down, degrees. */
    public synchronized void setTilt(double pitchDeg, double rollDeg) {
        tiltPitchDeg = pitchDeg;
        tiltRollDeg = rollDeg;
    }

    // ------------------------------------------------------------------ geometry

    private double[] latLon() {
        double la = lat0 + north / 111_320.0;
        double lo = lon0 + east / (111_320.0 * Math.cos(Math.toRadians(lat0)));
        return new double[]{la, lo};
    }

    private double[] toNe(double la, double lo) {
        return new double[]{(la - lat0) * 111_320.0, (lo - lon0) * 111_320.0 * Math.cos(Math.toRadians(lat0))};
    }

    /** A MAVLink quaternion (w, x, y, z) from roll, pitch, yaw in degrees (ZYX). */
    static float[] quaternion(double rollDeg, double pitchDeg, double yawDeg) {
        double r = Math.toRadians(rollDeg) / 2, p = Math.toRadians(pitchDeg) / 2, y = Math.toRadians(yawDeg) / 2;
        double cr = Math.cos(r), sr = Math.sin(r), cp = Math.cos(p), sp = Math.sin(p), cy = Math.cos(y), sy = Math.sin(y);
        return new float[]{(float) (cr * cp * cy + sr * sp * sy), (float) (sr * cp * cy - cr * sp * sy),
                (float) (cr * sp * cy + sr * cp * sy), (float) (cr * cp * sy - sr * sp * cy)};
    }

    static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    static double norm360(double d) {
        double x = d % 360;
        return x < 0 ? x + 360 : x;
    }

    static double wrap180(double d) {
        double x = norm360(d);
        return x > 180 ? x - 360 : x;
    }

    // ------------------------------------------------------------------ what the tests, DEMO and the camera read

    /** How the made-up rover is now (a copy). */
    public record Snapshot(boolean armed, int mode, double lat, double lon, double headingDeg, double speedMs, double yawRateDegS,
                           int[] servo, int[] rcIn, double batteryV, double batteryPct, double gimbalYawDeg, double gimbalPitchDeg,
                           double zoomPct, boolean rcFailsafe, boolean homeSet, double homeLat, double homeLon, int missionItems,
                           int missionCurrent, boolean missionRunning, int photos) {
        /** Zoom as times: ArduRover 4.7.3 reports a ZR10's zoom as percent of 30x (CamPart.zoomMaxFor). */
        public double zoomTimes() {
            return 1 + zoomPct / 100.0 * 29;
        }
    }

    public synchronized Snapshot snapshot() {
        double[] ll = latLon();
        return new Snapshot(armed, mode, ll[0], ll[1], headingDeg, speedMs, yawRateDegS, servo.clone(), rcIn.clone(), voltageV,
                remainingPct(), gimbalYawDeg, gimbalPitchDeg, zoomPct, rcFailsafe, homeSet, homeLat, homeLon, mission.size(),
                missionCurrent, missionRunning, photos);
    }

    /** Autofocus commands it took (round 5). */
    public synchronized int autofocuses() {
        return autofocuses;
    }

    /** The camera's card records now (VIDEO_START_CAPTURE taken, no STOP since). */
    public synchronized boolean recording() {
        return recording;
    }

    /** The texts it sent lately (STATUSTEXT), oldest first. */
    public List<String> texts() {
        synchronized (textsOut) {
            return new ArrayList<>(textsOut);
        }
    }

    /** A parameter as it holds it now (null: none). */
    public Float paramNow(String name) {
        return params.get(name);
    }

    /** The pack's charge (DEMO CONTROLS' LOW BATTERY). */
    public synchronized void setBatteryPct(double pct) {
        usedMah = (1 - clamp(pct, 0, 100) / 100.0) * o.capacityMah;
    }

    /** The GPS fix lost or back (DEMO: no position, the modes that need one refused). */
    public synchronized void setGps(boolean on) {
        o.gps = on;
    }

    /** Put it here, standing (DEMO's RESTART). */
    public synchronized void placeAt(double lat, double lon, double headingDeg) {
        lat0 = lat;
        lon0 = lon;
        north = east = speedMs = yawRateDegS = steerFrac = 0;
        this.headingDeg = norm360(headingDeg);
        srtlPath.clear();
        target = null;
    }

    /** The mission as uploaded (item 0 is home). */
    public synchronized List<MissionItem> mission() {
        return new ArrayList<>(mission);
    }
}
