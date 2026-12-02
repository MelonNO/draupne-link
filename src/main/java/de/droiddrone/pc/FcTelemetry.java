package de.droiddrone.pc;

import de.droiddrone.common.DataReader;
import de.droiddrone.common.FcCommon;
import de.droiddrone.common.FcInfo;
import de.droiddrone.common.NetworkState;
import de.droiddrone.common.PositionFilter;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * What the flight controller reports through the Flight app's TelemetryData packets (port of the record layouts in
 * upstream Control Udp.processTelemetryData / Flight Udp.fillTelemetryPacketData). Records are [code i16][payload]
 * with no length field, so parsing stops at the first unknown code rather than guessing.
 * Written on the link's buffer thread, read by the GUI: fields are replaced as whole immutable values.
 */
public class FcTelemetry {
    /** One reason Betaflight refuses to arm: its OSD name and what to do about it. */
    public record Blocker(String osdName, String explanation) {}

    /**
     * The FC's own view: armed or not, which modes its switches turned on, why arming is blocked, and the MCU's core
     * temperature (0 = not reported: Betaflight before 4.4 has no such field, and the Flight app sends 0 then).
     * <p>
     * armedKnown (F-062): this status was read with Betaflight's mode names known. Without them ARM can't be found
     * among the mode bits and armed is false whatever the drone does - on every new connection, and after a loss long
     * enough for the names to be forgotten, until they have come again. "Not armed" then says nothing: what must not
     * happen to an armed drone asks armedKnown first ({@link ArmedCheck}).
     */
    public record Status(boolean armed, List<String> activeModes, List<Blocker> blockers, int cpuLoadPercent,
                         int coreTempC, long receivedAt, boolean armedKnown, String fcMode) {
        /** A Betaflight / INAV status: the flight mode is found among activeModes (box names). */
        public Status(boolean armed, List<String> activeModes, List<Blocker> blockers, int cpuLoadPercent,
                      int coreTempC, long receivedAt, boolean armedKnown) {
            this(armed, activeModes, blockers, cpuLoadPercent, coreTempC, receivedAt, armedKnown, null);
        }

        /** A status whose armed flag is the flight controller's own word (read with the mode names). */
        public Status(boolean armed, List<String> activeModes, List<Blocker> blockers, int cpuLoadPercent, int coreTempC, long receivedAt) {
            this(armed, activeModes, blockers, cpuLoadPercent, coreTempC, receivedAt, true);
        }

        /** fcMode: ArduPilot's own flight mode name (fleet PRD AP-3); null for Betaflight / INAV. */
        public boolean isArduPilot() {
            return fcMode != null;
        }

        public boolean coreTempKnown() {
            return coreTempC != 0;
        }
    }

    /**
     * fcCells is Betaflight's own count (it detects it when the battery is plugged in), 0 until it reports one - on USB
     * power, or before its first MSP_BATTERY_STATE. cells is the count to use: Betaflight's, unless that one is
     * impossible for the pack voltage (see {@link CellCount}); 0 while unknown. Never a guess from a voltage that is
     * still moving: that made a 6S look like 1S or 2S.
     */
    public record Battery(double volts, int cells, int mahDrawn, double amps, int fcCells) {
        public Battery(double volts, int cells, int mahDrawn, double amps) {
            this(volts, cells, mahDrawn, amps, cells);
        }

        public boolean cellCountKnown() {
            return cells > 0;
        }

        /** Betaflight counted wrong (and so warns at the wrong voltage); the count here is corrected. */
        public boolean fcCountWrong() {
            return fcCells > 0 && cells > 0 && cells != fcCells;
        }

        /** Per-cell voltage; NaN while the cell count isn't known. */
        public double cellVolts() {
            return cells > 0 ? volts / cells : Double.NaN;
        }
    }

    /**
     * What DRAUPNE Link's build of the Flight app measures on the phone (record {@link #PHONE_LINK_STATS}), the
     * worst of every report since last taken: longest gap between stick packets arriving from the PC and between
     * stick writes reaching the flight controller, slowest USB write, write timeouts and skipped requests.
     */
    public record PhoneLink(int rcInGapMs, int rcOutGapMs, int writeMaxMs, int writeTimeouts, int skipped) {
        PhoneLink merge(PhoneLink o) {
            return o == null ? this : new PhoneLink(Math.max(rcInGapMs, o.rcInGapMs), Math.max(rcOutGapMs, o.rcOutGapMs),
                    Math.max(writeMaxMs, o.writeMaxMs), writeTimeouts + o.writeTimeouts, skipped + o.skipped);
        }
    }

    /** Telemetry record of DRAUPNE Link's Flight app build (2.3.0-pc.3 on); the original app never sends it. */
    static final short PHONE_LINK_STATS = 0x40F0;
    /** The phone app's version, once a second (DRAUPNE Link's Flight app 2.3.0-pc.5 on). */
    static final short PHONE_APP_VERSION = 0x40F1;
    /** The phone's own GPS position (phone app 2.3.0-pc.16 on, once a second when the pilot allowed location). */
    static final short PHONE_POSITION = 0x40F3;
    /** The phone's encoder: bitrate setting (bit/s) and intra refresh (DRAUPNE Flight 2.3.0-pc.13 on). */
    static final short PHONE_ENCODER = 0x40F2;
    /**
     * The phone's state (DRAUPNE Flight 2.3.0-pc.19 on): [flags u8][last RC sequence u8][RC write age u16][RC in to
     * out u16]. Flags: bit 0 the FC's channel map is known, bit 1 USB permission asked and pending, bit 2 USB
     * permission denied, bit 3 the camera is open, bit 4 (pc.26) the video is being restarted by the phone's own
     * watchdog (its encoder gave nothing for 2 s). Once a second up to pc.25, ten times a second from pc.26.
     */
    static final short PHONE_STATE = 0x40F4;
    /** Telemetry this long without a version: the phone app is older than 2.3.0-pc.5 (or upstream's own). */
    static final long PHONE_APP_SILENT_MS = 4000;

    /** The phone's USB permission for the flight controller, as its PHONE_STATE flags say. */
    public enum UsbPermission { OK, PENDING, DENIED }

    /**
     * What the phone says about itself (record {@link #PHONE_STATE}), the latest report. lastRcSeq is the sequence
     * number of the last stick frame it wrote to the FC (-1 = none yet); rcWriteAgeMs how long ago that write was,
     * rcInToOutMs how long that frame took from arriving at the phone to its USB write (-1 = unknown).
     */
    /** The phone's power mode report (record {@link #PHONE_POWER}, phone app pc.21): STANDBY / DEEP SLEEP, see ControlLink.POWER_MODE. */
    static final short PHONE_POWER = 0x40F5;

    /**
     * What the phone says about its power mode: mode 0 normal, 1 standby, 2 deep sleep; checkIntervalMin how often
     * it wakes to look for the PC in deep sleep; sleepInS seconds until it goes to sleep (0 = not about to); caps bit 0
     * = it may lock its own screen (device admin), bit 1 = exact alarms allowed.
     */
    public record PhonePower(int mode, int checkIntervalMin, int sleepInS, int caps, long receivedAt) {
        public boolean canLockScreen() {
            return (caps & 1) != 0;
        }

        public boolean exactAlarmsAllowed() {
            return (caps & 2) != 0;
        }
    }

    private volatile PhonePower phonePower;

    /** The phone's latest power mode report, or null before the first (an app older than pc.21 never sends one). */
    public PhonePower getPhonePower() {
        return phonePower;
    }

    /**
     * How late the sticks reach the phone (record PHONE_RC_LAG, phone app pc.31, only while this PC's frames carry
     * their send time): lagMs is the last frame's delay over the link's usual (the quickest of the last 4 s), -1 =
     * unknown; maxLagMs the worst in the last second; dropped how many frames the phone threw away as too late
     * (rc.maxLagMs) this session. Always the last record of its packet.
     */
    static final short PHONE_RC_LAG = 0x40F6;

    public record PhoneRcLag(int lagMs, int maxLagMs, int dropped, long receivedAt) {}

    private volatile PhoneRcLag phoneRcLag;

    /**
     * A remote update on the phone (record PHONE_UPDATE, phone app pc.32, twice a second while one runs): state 1
     * downloading, 2 installing, 3 a tap needed on the phone, 4 failed, 5 refused (not disarmed), 6 already that
     * version; percent; text (the version, or why). Last in its packet.
     */
    static final short PHONE_UPDATE = 0x40F7;

    public record PhoneUpdate(int state, int percent, String text, long receivedAt) {}

    private volatile PhoneUpdate phoneUpdate;

    /**
     * The phone's motion detection (record DETECTION 0x40FA, phone app pc.35, only while this PC asks for it): the
     * boxes round what travels through the picture while the drone is disarmed. Read by the shared
     * {@link de.droiddrone.common.MotionRecord}; kept by id so a box fades out after its last record.
     */
    private final MotionBoxes motion = new MotionBoxes();

    public MotionBoxes getMotion() {
        return motion;
    }

    /**
     * OBSERVATION (1.0.48, phone app pc.37): the observed phone's record 0x40FE - where it is, which way the flight
     * controller and the phone's own sensor say it looks - and when it came (MonoClock); null before the first.
     */
    public record Observed(de.droiddrone.common.Observe.Position position, long receivedAt) {}

    private volatile Observed observed;

    public Observed getObserved() {
        return observed;
    }

    /** The phone's latest word on a remote update, or null. */
    public PhoneUpdate getPhoneUpdate() {
        return phoneUpdate;
    }

    /**
     * PHONE_UPDATE's states while an install is under way or waits for Android's tap (pc.38 reports both for as long
     * as they last): the app may restart any moment, and the sticks with it.
     */
    public static final int UPDATE_INSTALLING = 2, UPDATE_TAP_NEEDED = 3;
    /** The phone said so within this long: it still is (it says so twice a second; the restart ends the link). */
    public static final long INSTALLING_FRESH_MS = 10_000;

    /** The phone says it installs an update now, or waits for the tap to (1.0.49, H9): the sticks may not arm meanwhile. */
    public boolean isPhoneInstalling(long now) {
        PhoneUpdate u = phoneUpdate;
        return u != null && (u.state() == UPDATE_INSTALLING || u.state() == UPDATE_TAP_NEEDED) && now - u.receivedAt() < INSTALLING_FRESH_MS;
    }

    /** The phone's latest word on how late the sticks arrive, or null (none yet, or a phone app before pc.31). */
    public PhoneRcLag getPhoneRcLag() {
        return phoneRcLag;
    }

    public record PhoneState(int flags, int lastRcSeq, int rcWriteAgeMs, int rcInToOutMs, long receivedAt) {
        static final int FLAG_CHANNEL_MAP = 1, FLAG_USB_PENDING = 2, FLAG_USB_DENIED = 4, FLAG_CAMERA_OPEN = 8, FLAG_VIDEO_RESTARTING = 16;
        /** pc.34: the live audio on, held back (the FC not known disarmed, or standby), or failed to start. */
        static final int FLAG_AUDIO_ON = 32, FLAG_AUDIO_HELD = 64, FLAG_AUDIO_FAILED = 128;

        public boolean audioOn() {
            return (flags & FLAG_AUDIO_ON) != 0;
        }

        /** The PC asks for the sound, but the phone holds it back: its FC isn't known disarmed (or it is in standby). */
        public boolean audioHeld() {
            return (flags & FLAG_AUDIO_HELD) != 0;
        }

        /** The phone's microphone or AAC encoder didn't start. */
        public boolean audioFailed() {
            return (flags & FLAG_AUDIO_FAILED) != 0;
        }

        /** The phone's own watchdog is restarting its camera and encoder (no encoder output for 2 s). */
        public boolean videoRestarting() {
            return (flags & FLAG_VIDEO_RESTARTING) != 0;
        }

        /** The phone has read the FC's channel map (MSP_RX_MAP): the sticks land on the right channels. */
        public boolean channelMapKnown() {
            return (flags & FLAG_CHANNEL_MAP) != 0;
        }

        public UsbPermission usbPermissionState() {
            return (flags & FLAG_USB_DENIED) != 0 ? UsbPermission.DENIED
                    : (flags & FLAG_USB_PENDING) != 0 ? UsbPermission.PENDING : UsbPermission.OK;
        }

        public boolean cameraOpen() {
            return (flags & FLAG_CAMERA_OPEN) != 0;
        }
    }

    /** roll/pitch in degrees (right / nose up positive as Betaflight reports), heading 0-359. */
    public record Attitude(double rollDeg, double pitchDeg, int headingDeg, long receivedAt) {}

    public record Altitude(double meters, double varioMetersPerSecond) {}

    /**
     * fix: 0 none, 1 2D, 2 3D (as Betaflight); distanceHomeM -1 if unknown. travelledM: what the Flight app adds up
     * while it sees the drone armed, -1 if unknown.
     */
    /**
     * 1.0.71: latDeg / lonDeg are the place {@link PositionFilter} holds - never a reading without a fix, 0/0 or a lone
     * far leap (the pilot, 2026-11-18: "the location data jumps around randomly"); 0/0 while there is none yet.
     * positionOk: this report's own reading is that place (a new point for the track); heldBack: it had a position
     * that was not taken ("GPS ?").
     */
    public record Gps(int fix, int sats, double speedKmh, int altM, int distanceHomeM, int directionHomeDeg,
                      double latDeg, double lonDeg, int travelledM, int courseDeg, double hdop, long receivedAt,
                      boolean positionOk, boolean heldBack) {
        /** A report taken as it is (the tests, the virtual fleet's own figures): ok with a fix and a place. */
        public Gps(int fix, int sats, double speedKmh, int altM, int distanceHomeM, int directionHomeDeg,
                   double latDeg, double lonDeg, int travelledM, int courseDeg, double hdop, long receivedAt) {
            this(fix, sats, speedKmh, altM, distanceHomeM, directionHomeDeg, latDeg, lonDeg, travelledM, courseDeg, hdop, receivedAt,
                    fix >= 1 && PositionFilter.onGlobe(latDeg, lonDeg), false);
        }
    }

    public record Timers(int onSeconds, int flySeconds, int lastArmSeconds) {}

    /** The phone's own GPS: accuracy in m (65535 = unknown), ageS how old the fix was when sent. */
    public record PhonePosition(double latDeg, double lonDeg, int altM, int accuracyM, double speedKmh, int courseDeg, int ageS, long receivedAt,
                                boolean positionOk) {
        /** A report taken as it is: ok with a place. (From the link: what {@link PositionFilter} says, 1.0.71.) */
        public PhonePosition(double latDeg, double lonDeg, int altM, int accuracyM, double speedKmh, int courseDeg, int ageS, long receivedAt) {
            this(latDeg, lonDeg, altM, accuracyM, speedKmh, courseDeg, ageS, receivedAt, PositionFilter.onGlobe(latDeg, lonDeg));
        }
    }

    /** The phone's mobile network: "LTE", "5G", ... and signal 0-100 %. */
    public record Network(String name, int strengthPercent) {}

    /**
     * One ArduPilot text (STATUSTEXT): severity as MAVLink's MAV_SEVERITY (0 emergency ... 3 error, 4 warning, 6 info),
     * the text, when it came. PreArm texts say why the drone won't arm (fleet PRD AP-3).
     */
    public record StatusText(int severity, String text, long receivedAt) {}

    /** ArduPilot's home position (HOME_POSITION). */
    public record Home(double latDeg, double lonDeg, long receivedAt) {}

    static final int MAX_STATUS_TEXTS = 32;
    private final java.util.ArrayDeque<StatusText> statusTexts = new java.util.ArrayDeque<>();
    private volatile Home home;
    private volatile int throttlePercent = -1;
    private volatile int arduMode = -1;
    /** The last GPS_RAW_INT's figures, for the GLOBAL_POSITION_INT that follows (fix as Betaflight counts it). */
    private volatile int mavFixBf, mavSats;
    private volatile double mavKmh;
    /** The last BATTERY_STATUS' current and drawn mAh, for the SYS_STATUS that brings the voltage. */
    private volatile double mavAmps;
    private volatile int mavMah;

    /** Betaflight's cell voltage limits (Power & Battery tab). */
    public record BatteryLimits(double minCell, double maxCell, double warningCell) {}

    /**
     * Betaflight 4.4/4.5 armingDisableFlags_e, bit by bit (as upstream Control Osd.setStatusBetaflight), with the
     * name the Betaflight OSD shows.
     */
    static final Blocker[] BETAFLIGHT_BLOCKERS = {
            new Blocker("NOGYRO", "No gyro - hardware or firmware target problem."),
            new Blocker("FAILSAFE", "Failsafe active."),
            new Blocker("RXLOSS", "FC gets no sticks. Receiver must be 'MSP RX input', RC OUTPUT must be LIVE."),
            new Blocker("BADRX", "RC link back after a loss - ARM off, then on."),
            new Blocker("BOXFAILSAFE", "Failsafe switch on."),
            new Blocker("RUNAWAY", "Runaway takeoff detected - disarm and re-arm."),
            new Blocker("CRASH", "Crash detected - disarm and re-arm."),
            new Blocker("THROTTLE", "FC sees throttle above minimum. Stick down? Then the channel order is wrong - check map, recalibrate."),
            new Blocker("ANGLE", "Tilted over small_angle (25 deg). Level it, calibrate the accelerometer, check board orientation - or 'set small_angle = 180'."),
            new Blocker("BOOTGRACE", "Just powered up - wait a few seconds."),
            new Blocker("NOPREARM", "PREARM switch configured but off."),
            new Blocker("LOAD", "CPU overloaded - lower the PID loop / gyro rate."),
            new Blocker("CALIB", "Sensors calibrating - keep the drone still."),
            new Blocker("CLI", "CLI open in Betaflight Configurator."),
            new Blocker("CMS", "OSD menu (CMS) open."),
            new Blocker("BST", "BST interface blocks arming."),
            // F-085: since F-078 Drone setup sets it too, before its CLI - a link lost then leaves it until a restart
            new Blocker("MSP", "Arming blocked over MSP (Drone setup or Configurator). Restart the drone."),
            new Blocker("PARALYZE", "PARALYZE active - power-cycle the FC."),
            new Blocker("GPS", "GPS Rescue needs a GPS fix before arming."),
            new Blocker("RESCUE SW", "GPS Rescue switch on."),
            new Blocker("RPMFILTER", "RPM filter has no motor telemetry - check bidirectional DShot / ESC firmware."),
            new Blocker("REBOOT_REQD", "Settings changed - reboot the FC."),
            new Blocker("DSHOT_BBANG", "DShot bitbang failed - check motor protocol settings."),
            new Blocker("NO_ACC_CAL", "Accelerometer not calibrated (Configurator Setup tab)."),
            new Blocker("MOTOR_PROTO", "No valid motor protocol (Motors tab)."),
            new Blocker("ARMSWITCH", "Arm switch was on while arming was blocked - switch off, fix the rest, then on."),
    };

    /** Blockers for a raw Betaflight arming-disable bit field. */
    public static List<Blocker> blockersFor(int armingFlags) {
        List<Blocker> blockers = new ArrayList<>();
        for (int bit = 0; bit < 32; bit++) {
            if ((armingFlags >> bit & 1) == 1) {
                blockers.add(bit < BETAFLIGHT_BLOCKERS.length ? BETAFLIGHT_BLOCKERS[bit] : new Blocker("FLAG " + bit, "Unknown reason."));
            }
        }
        return blockers;
    }

    private volatile List<String> boxNames = List.of();
    /** The phone has read the mode IDs from the FC (and passed them on); see ControlLink. */
    private volatile boolean hasBoxIds;
    private volatile Status status;
    /** MSP_STATUS' sensor bits (-1 before the first): bit 2 a compass. */
    private volatile int sensors = -1;
    /** A record from ArduPilot's MAVLink came: its yaw is its EKF's heading (fcCompass). */
    private volatile boolean fromArduPilot;
    private volatile Battery battery;
    private final CellCount cellCount = new CellCount();
    private volatile int cameraFps = -1;
    /** The phone's encoder output, Mbit/s, as it measures it; -1 before the first report. */
    private volatile float phoneVideoMbps = -1;
    /** The phone's encoder bitrate setting, bit/s; -1 before the first report (older phone apps never send it). */
    private volatile int phoneTargetBitRate = -1;
    private volatile boolean phoneIntraRefresh;
    private volatile int phoneBatteryPercent = -1;
    private volatile boolean phoneCharging;
    private volatile Attitude attitude;
    private volatile Altitude altitude;
    private volatile Gps gps;
    /** 1.0.71: which GPS readings are the place, one filter per source (this object lives as long as its link). */
    private final PositionFilter gpsFilter = new PositionFilter(), phoneFilter = new PositionFilter();
    /** 1.0.71: this link's heading over time ({@link LiveHeading} feeds and reads it). */
    private final de.droiddrone.common.BestHeading heading = new de.droiddrone.common.BestHeading();

    de.droiddrone.common.BestHeading heading() {
        return heading;
    }
    /** The phone's fix older than this when sent: no reading (as the track's own limit). */
    static final int PHONE_FIX_MAX_AGE_S = 30;
    private volatile Timers timers;
    /** Time armed, from Betaflight's own ARM flag: completed arms plus the one running (armedSince != 0). */
    private long flownMs;
    private long armedSince;
    private volatile Network network;
    private volatile BatteryLimits batteryLimits;
    private volatile int rssiPercent = -1;
    private volatile long unknownCodes;
    /** When a record from the flight controller itself last arrived (not the phone's own DD_ records); 0 = never. */
    private volatile long lastFcDataAt;
    private PhoneLink phoneLink;
    private volatile String phoneAppVersion;
    /** The "pc.N" build number of the phone app's version, -1 while unknown: read once per version record. */
    private volatile int phonePcBuild = -1;
    private volatile PhonePosition phonePosition;
    private volatile PhoneState phoneState;
    /** When the first record from the phone arrived; 0 = none yet. */
    private volatile long firstRecordAt;

    public void parse(DataReader b, FcInfo fc) {
        try {
            while (b.getRemaining() >= 2) {
                short code = b.readShort();
                if (fc == null && code < FcCommon.DD_TIMERS) return;
                if (!parseRecord(code, b, fc)) {
                    unknownCodes++;
                    return;
                }
                if (code < FcCommon.DD_TIMERS || isFromArduPilot(code)) lastFcDataAt = MonoClock.ms();
                if (isFromArduPilot(code)) fromArduPilot = true;
                if (firstRecordAt == 0) firstRecordAt = MonoClock.ms();
            }
        } catch (RuntimeException e) {
            // truncated packet: keep what was parsed
        }
    }

    private boolean parseRecord(short code, DataReader b, FcInfo fc) {
        boolean inav = fc != null && fc.getFcVariant() == FcInfo.FC_VARIANT_INAV;
        switch (code) {
            case FcCommon.DD_MAVLINK_MODE -> mavlinkMode(b.readInt(), b.readBoolean(), fc);
            case de.droiddrone.common.MissionBlock.STATUS_RECORD -> {
                int block = (b.readUnsignedByteAsInt() << 8) | b.readUnsignedByteAsInt();
                int state = b.readUnsignedByteAsInt();
                int percent = b.readUnsignedByteAsInt();
                byte[] reason = new byte[b.readUnsignedByteAsInt()];
                if (b.read(reason, 0, reason.length) < reason.length) throw new IndexOutOfBoundsException("cut short"); // no status from it
                RouteUpload u = new RouteUpload(block, state, percent, new String(reason, StandardCharsets.US_ASCII), MonoClock.ms());
                routeUpload = u;
                synchronized (routeUploads) {
                    routeUploads.remove(block);
                    routeUploads.put(block, u);
                    if (routeUploads.size() > MAX_ROUTE_UPLOADS) routeUploads.remove(routeUploads.keySet().iterator().next());
                }
            }
            case de.droiddrone.common.FcCommand.ACK_RECORD -> {
                int command = (b.readUnsignedByteAsInt() << 8) | b.readUnsignedByteAsInt();
                lastCommandAck = new CommandAck(command, b.readUnsignedByteAsInt(), MonoClock.ms());
            }
            case FcCommon.DD_MAVLINK_BATTERY_STATUS -> {
                int centiAmps = b.readShort();            // -1: not measured
                int mah = b.readInt();                    // -1: not measured
                b.readByte();                             // remaining %, ArduPilot's own estimate
                b.readInt();                              // fault bits
                mavAmps = centiAmps < 0 ? 0 : centiAmps / 100.0;
                mavMah = Math.max(mah, 0);
                Battery old = battery;
                if (old != null) battery = new Battery(old.volts(), old.cells(), mavMah, mavAmps, old.fcCells());
            }
            case FcCommon.DD_MAVLINK_SYS_STATUS -> {
                b.readByte();                             // the phone's cell guess (mV / 4.1 V): not used, see Battery
                int mv = b.readShort() & 0xffff;          // 65535: not measured
                b.readByte();                             // remaining %
                if (mv != 0xffff) battery = battery(mv / 1000.0, 0, mavMah, mavAmps);
            }
            case FcCommon.DD_MAVLINK_STATUS_TEXT -> {
                int severity = b.readUnsignedByteAsInt();
                String text = b.readUTF();
                if (text != null) addStatusText(severity, text);
            }
            case FcCommon.DD_MAVLINK_GPS_RAW_INT -> {
                int mavFix = b.readUnsignedByteAsInt();
                int cmPerS = b.readShort() & 0xffff;      // 65535: not known
                int sats = b.readUnsignedByteAsInt();     // 255: not known
                // as Betaflight counts: 0 none, 1 2D, 2 3D (MAVLink: 0 no GPS, 1 no fix, 2 2D, 3 3D and better)
                int fix = mavFix >= 3 ? 2 : mavFix == 2 ? 1 : 0;
                mavFixBf = fix;
                mavSats = sats == 255 ? 0 : sats;
                mavKmh = cmPerS == 0xffff ? 0 : cmPerS * 0.036;
                Gps old = gps;
                gps = old == null ? new Gps(fix, mavSats, mavKmh, 0, -1, 0, 0, 0, -1, 0, 0, MonoClock.ms(), false, false)
                        : new Gps(fix, mavSats, mavKmh, old.altM(), old.distanceHomeM(), old.directionHomeDeg(), old.latDeg(),
                        old.lonDeg(), old.travelledM(), old.courseDeg(), old.hdop(), old.receivedAt(), old.positionOk(), old.heldBack());
            }
            case FcCommon.DD_MAVLINK_GLOBAL_POSITION_INT -> {
                double lat = b.readInt() / 1e7, lon = b.readInt() / 1e7;
                int relAltMm = b.readInt();
                int vzCmPerS = b.readShort();             // MAVLink's z points down
                int travelled = b.readInt();
                b.readInt();                              // the phone's distance home: counted only while armed
                b.readShort();                            // and its direction; both from here instead
                long now = MonoClock.ms();
                altitude = new Altitude(relAltMm / 1000.0, -vzCmPerS / 100.0);
                int taken = gpsFilter.offer(lat, lon, PositionFilter.usableFc(mavFixBf, mavSats, lat, lon), Double.NaN, now);
                Home h = home;
                boolean placed = gpsFilter.has();
                double atLat = placed ? gpsFilter.lat() : 0, atLon = placed ? gpsFilter.lon() : 0;
                boolean homeKnown = placed && h != null;
                gps = new Gps(mavFixBf, mavSats, mavKmh, (int) Math.round(relAltMm / 1000.0),
                        homeKnown ? (int) Math.round(de.droiddrone.pc.map.Mercator.distanceM(atLat, atLon, h.latDeg(), h.lonDeg())) : -1,
                        homeKnown ? de.droiddrone.pc.map.Mercator.bearingDeg(atLat, atLon, h.latDeg(), h.lonDeg()) : 0,
                        atLat, atLon, travelled, 0, 0, now, taken == PositionFilter.TAKEN, taken == PositionFilter.HELD_BACK);
            }
            case FcCommon.DD_MAVLINK_HOME_POSITION -> {
                double lat = b.readInt() / 1e7, lon = b.readInt() / 1e7;
                if (PositionFilter.onGlobe(lat, lon)) home = new Home(lat, lon, MonoClock.ms());
            }
            case FcCommon.DD_MAVLINK_SYSTEM_TIME -> {
                int bootMs = b.readInt();
                int flightMs = b.readInt();
                int armedMs = b.readInt();
                timers = new Timers(bootMs / 1000, flightMs / 1000, armedMs / 1000);
            }
            case FcCommon.DD_MAVLINK_RC_CHANNELS -> {
                int rssi = b.readUnsignedByteAsInt();     // 0-254, 255: not known
                rssiPercent = rssi == 255 ? -1 : Math.round(rssi * 100 / 254f);
            }
            case FcCommon.DD_MAVLINK_SCALED_PRESSURE -> b.readShort(); // barometer temperature, cdegC
            case FcCommon.DD_MAVLINK_VFR_HUD -> throttlePercent = b.readUnsignedByteAsInt();
            case FcCommon.DD_AP_VTX_POWER -> b.readShort();
            case FcCommon.DD_AP_OSD_CONFIG -> {
                // OSD1_ENABLE, TXT_RES, UNITS, MSG_TIME, W_RSSI, W_NSAT, W_BATVOLT (f32), W_AVGCELLV (f32), CELL_COUNT
                skip(b, 6 + 4 + 4 + 1);
                skip(b, b.readUnsignedByteAsInt() * 3); // per item: enabled, x, y
            }
            case FcCommon.MSP_ATTITUDE, FcCommon.DD_MAVLINK_ATTITUDE -> {
                double roll = b.readShort() / 10.0;  // decidegrees
                double pitch = b.readShort() / 10.0;
                int yaw = b.readShort();            // degrees
                attitude = new Attitude(roll, pitch, Math.floorMod(yaw, 360), MonoClock.ms());
            }
            case FcCommon.MSP_ALTITUDE -> {
                int cm = b.readInt();
                int vario = b.readShort(); // cm/s
                if (inav) b.readInt();
                altitude = new Altitude(cm / 100.0, vario / 100.0);
            }
            case FcCommon.MSP_ANALOG -> {
                int mah = b.readShort();
                rssiPercent = Math.round(b.readShort() * 100 / 1023f); // 0..1023
                int amps = b.readShort();
                if (!inav) {
                    int volts = b.readShort();
                    Battery old = battery;
                    battery = battery(volts / 100.0, old == null ? 0 : old.fcCells(), mah, amps / 100.0);
                }
            }
            case FcCommon.MSP_BOXIDS -> {
                skip(b, b.readShort());
                hasBoxIds = true;
            }
            case FcCommon.MSP_BOXNAMES -> {
                byte[] names = new byte[b.readShort()];
                b.read(names, 0, names.length);
                boxNames = Arrays.stream(new String(names, StandardCharsets.US_ASCII).split(";"))
                        .map(String::trim).filter(s -> !s.isEmpty()).toList();
            }
            case FcCommon.MSP_BATTERY_CONFIG -> batteryLimits = new BatteryLimits(b.readShort() / 100.0, b.readShort() / 100.0, b.readShort() / 100.0);
            case FcCommon.MSP_OSD_CONFIG -> skipOsdConfig(b, inav);
            case FcCommon.MSP_VTX_CONFIG -> {
                int device = b.readShort();
                if (device != FcCommon.VTXDEV_UNKNOWN) skip(b, inav ? 6 : 8);
            }
            case FcCommon.MSP_BATTERY_STATE -> {
                int cells = b.readUnsignedByteAsInt();
                b.readShort(); // capacity
                int mah = b.readShort();
                int amps = b.readShort();
                b.readByte(); // batteryState
                int volts = b.readShort();
                battery = battery(volts / 100.0, cells, mah, amps / 100.0);
            }
            case FcCommon.MSP_STATUS -> {
                skip(b, 4); // cycleTime, i2cErrors
                sensors = b.readShort() & 0xffff;
                if (inav) {
                    b.readByte();
                } else {
                    parseBetaflightStatus(b);
                }
            }
            case FcCommon.MSP_RAW_GPS -> {
                int fix = b.readUnsignedByteAsInt();
                int sats = b.readUnsignedByteAsInt();
                double lat = b.readInt() / 1e7, lon = b.readInt() / 1e7;
                int altM = b.readShort();
                double kmh = b.readShort() * 0.036; // cm/s
                int course = Math.floorMod(b.readShort() / 10, 360); // decidegrees
                double hdop = b.readShort() / 100.0;
                int travelled = b.readInt(); // the Flight app's own count, in m
                Gps old = gps;
                long now = MonoClock.ms();
                // the place: never a reading without a fix, 0/0 or a lone far leap (PositionFilter); the place held otherwise
                int taken = gpsFilter.offer(lat, lon, PositionFilter.usableFc(fix, sats, lat, lon), Double.NaN, now);
                gps = new Gps(fix, sats, kmh, altM, old == null ? -1 : old.distanceHomeM(), old == null ? 0 : old.directionHomeDeg(),
                        gpsFilter.has() ? gpsFilter.lat() : 0, gpsFilter.has() ? gpsFilter.lon() : 0, travelled, course, hdop, now,
                        taken == PositionFilter.TAKEN, taken == PositionFilter.HELD_BACK);
            }
            case FcCommon.MSP_COMP_GPS -> {
                int dist = b.readShort();
                int dir = b.readShort();
                b.readByte();
                Gps old = gps;
                gps = old == null ? new Gps(0, 0, 0, 0, dist, dir, 0, 0, -1, 0, 0, 0)
                        : new Gps(old.fix(), old.sats(), old.speedKmh(), old.altM(), dist, dir, old.latDeg(), old.lonDeg(), old.travelledM(),
                        old.courseDeg(), old.hdop(), old.receivedAt(), old.positionOk(), old.heldBack());
            }
            case FcCommon.MSP_OSD_CANVAS -> skip(b, 2);
            case FcCommon.MSP2_INAV_STATUS -> {
                skip(b, 13);
                skip(b, b.readUnsignedByteAsInt() * 4);
            }
            case FcCommon.MSP2_INAV_ANALOG -> skip(b, 24);
            case FcCommon.DD_TIMERS -> timers = new Timers(b.readInt(), b.readInt(), b.readInt());
            case FcCommon.DD_PHONE_BATTERY_STATE -> {
                phoneBatteryPercent = b.readUnsignedByteAsInt();
                phoneCharging = b.readBoolean();
            }
            case FcCommon.DD_CAMERA_FPS -> cameraFps = b.readShort();
            case FcCommon.DD_VIDEO_BIT_RATE -> phoneVideoMbps = b.readFloat(); // what the phone's encoder puts out
            case FcCommon.DD_VIDEO_RECORDER_STATE -> skip(b, 5);
            case FcCommon.DD_VIDEO_RECORDER_START_STOP -> {
                // code only, no payload
            }
            case FcCommon.DD_NETWORK_STATE -> {
                NetworkState ns = new NetworkState(b.readUnsignedByteAsInt(), b.readUnsignedByteAsInt());
                network = new Network(ns.getNetworkName(), ns.getRssi());
            }
            case PHONE_LINK_STATS -> {
                PhoneLink p = new PhoneLink(b.readShort(), b.readShort(), b.readShort(), b.readShort(), b.readShort());
                synchronized (this) {
                    phoneLink = p.merge(phoneLink);
                }
            }
            case PHONE_APP_VERSION -> {
                byte[] name = new byte[b.readShort()];
                if (b.read(name, 0, name.length) != name.length) return false;
                String v = new String(name, StandardCharsets.UTF_8);
                phonePcBuild = pcBuild(v);
                roverBuild = roverBuild(v);
                phoneAppVersion = v;
            }
            case PHONE_STATE -> {
                int flags = b.readUnsignedByteAsInt();
                int seq = b.readUnsignedByteAsInt();
                int age = b.readShort() & 0xffff;
                int inToOut = b.readShort() & 0xffff;
                phoneState = new PhoneState(flags, seq == 255 ? -1 : seq, age == 65535 ? -1 : age,
                        inToOut == 65535 ? -1 : inToOut, MonoClock.ms());
            }
            case PHONE_POWER -> {
                int mode = b.readUnsignedByteAsInt();
                int interval = b.readUnsignedByteAsInt();
                int sleepIn = b.readShort() & 0xffff;
                int caps = b.readUnsignedByteAsInt();
                phonePower = new PhonePower(mode, interval, sleepIn, caps, MonoClock.ms());
            }
            case PHONE_UPDATE -> {
                int state = b.readUnsignedByteAsInt();
                int percent = b.readUnsignedByteAsInt();
                String text = b.readUTF();
                phoneUpdate = new PhoneUpdate(state, percent, text == null ? "" : text, MonoClock.ms());
            }
            case de.droiddrone.common.MotionRecord.CODE -> motion.update(de.droiddrone.common.MotionRecord.read(b), MonoClock.ms());
            case de.droiddrone.common.Observe.RECORD -> observed = new Observed(de.droiddrone.common.Observe.readRecord(b), MonoClock.ms());
            case PHONE_RC_LAG -> {
                int lag = b.readShort() & 0xffff;
                int max = b.readShort() & 0xffff;
                int dropped = b.readShort() & 0xffff;
                phoneRcLag = new PhoneRcLag(lag == 65535 ? -1 : lag, max == 65535 ? -1 : max, dropped, MonoClock.ms());
            }
            case PHONE_ENCODER -> {
                phoneTargetBitRate = b.readInt();
                phoneIntraRefresh = b.readByte() != 0;
            }
            case PHONE_POSITION -> {
                double lat = b.readInt() / 1e7, lon = b.readInt() / 1e7;
                int alt = b.readShort();
                int accuracy = b.readShort() & 0xffff;
                double kmh = (b.readShort() & 0xffff) / 10.0;
                int course = b.readShort() & 0xffff;
                int age = b.readShort() & 0xffff;
                long now = MonoClock.ms();
                // an old fix repeated is no reading; the rest goes through the same filter as the drone's GPS
                boolean usable = age <= PHONE_FIX_MAX_AGE_S && PositionFilter.onGlobe(lat, lon);
                int taken = phoneFilter.offer(lat, lon, usable, accuracy == 65535 ? Double.NaN : accuracy, now);
                phonePosition = new PhonePosition(phoneFilter.has() ? phoneFilter.lat() : lat, phoneFilter.has() ? phoneFilter.lon() : lon,
                        alt, accuracy, kmh, course, age, now, taken == PositionFilter.TAKEN);
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    /** The phone's own GPS position, or null: none yet, or a phone app older than 2.3.0-pc.16 / no location allowed. */
    public PhonePosition getPhonePosition() {
        return phonePosition;
    }

    /** The phone app's version as it says, or null: not said yet, or an app too old to say (see phoneAppSilent). */
    public String getPhoneAppVersion() {
        return phoneAppVersion;
    }

    /**
     * The build number N of a DRAUPNE Flight version "2.3.0-pc.N", or -1: no version yet, or not such a build. What
     * the link checks before using a packet layout only newer phone apps understand.
     */
    public int getPhonePcBuild() {
        return phonePcBuild;
    }

    /** Rover work: the M of a rover Pi's "2.3.0-pc.N-rover.M", -1: not a rover's (a phone's), or not said yet. */
    private volatile int roverBuild = -1;

    /** Rover work: the far end is a rover's Pi (its version says "-rover.M"), and M; -1: a phone, or not known yet. */
    public int getRoverBuild() {
        return roverBuild;
    }

    /** Rover work: the far end says it is a rover's Pi ("2.3.0-pc.N-rover.M"). */
    public boolean isRoverApp() {
        return roverBuild >= 0;
    }

    /**
     * Rover work: the M of "2.3.0-pc.N-rover.M" (the Pi program's own number), -1: no "-rover." in it, or no digits after.
     * {@link #pcBuild} reads N of the same text: its digits end at the "-".
     */
    public static int roverBuild(String version) {
        if (version == null) return -1;
        int at = version.indexOf("-rover.");
        if (at < 0) return -1;
        int n = -1;
        for (int i = at + 7; i < version.length() && Character.isDigit(version.charAt(i)) && n < 100_000_000; i++) {
            n = (n < 0 ? 0 : n * 10) + (version.charAt(i) - '0');
        }
        return n;
    }

    public static int pcBuild(String version) {
        if (version == null) return -1;
        int at = version.indexOf("-pc.");
        if (at < 0) return -1;
        int n = -1;
        for (int i = at + 4; i < version.length() && Character.isDigit(version.charAt(i)); i++) {
            n = (n < 0 ? 0 : n * 10) + (version.charAt(i) - '0');
        }
        return n;
    }

    /** The phone's latest self-report (record PHONE_STATE), or null: none yet, or a phone app older than 2.3.0-pc.19. */
    public PhoneState getPhoneState() {
        return phoneState;
    }

    /**
     * The flight controller said it is armed, in a status no older than maxAgeMs. False when it said disarmed, or
     * when nothing recent is known - a stale "armed" from before a link loss says nothing about now.
     */
    public boolean isArmedNow(long nowMs, long maxAgeMs) {
        Status s = status;
        // two reports in a row: one "armed" held up in a 4G burst and let go after a disarm must not count alone
        return s != null && s.armed() && armedStreak >= 2 && nowMs - s.receivedAt() <= maxAgeMs;
    }

    /** How many status reports in a row said armed (0 after one that said disarmed). */
    private volatile int armedStreak;
    /** The last status was read with Betaflight's mode names known: only then does "not ARM" mean disarmed. */
    private volatile boolean statusHadNames;

    /**
     * The flight controller said DISARMED in a status no older than maxAgeMs, read with its mode names known (without
     * them ARM can't be found among the bits, and every status looks disarmed). False when it said armed or nothing
     * recent is known: what the BEEPER waits for (1.0.49).
     */
    public boolean isDisarmedNow(long nowMs, long maxAgeMs) {
        Status s = status;
        return s != null && !s.armed() && statusHadNames && nowMs - s.receivedAt() <= maxAgeMs;
    }

    /** The phone has sent telemetry for a while but no version: its app is older than 2.3.0-pc.5. */
    public boolean phoneAppSilent(long nowMs) {
        long first = firstRecordAt;
        return phoneAppVersion == null && first != 0 && nowMs - first >= PHONE_APP_SILENT_MS;
    }

    /** A record the phone made from the flight controller's MAVLink (ArduPilot / PX4), not one of its own. */
    static boolean isFromArduPilot(short code) {
        return code >= FcCommon.DD_AP_OSD_CONFIG && code <= FcCommon.DD_MAVLINK_VFR_HUD;
    }

    /**
     * The heartbeat's mode and armed flag (record DD_MAVLINK_MODE). The flag is ArduPilot's own word: armedKnown, and
     * "not armed" means disarmed (no mode names needed as with Betaflight). 2026-12-01 F-247: phone app pc.66 on sends it
     * with every heartbeat once it has found the FC; older ones only once they have read the FC's whole config, seconds
     * after the pilot's sticks can reach it. Until then there is no status, and the guards take the drone as not known
     * (RcSession: an ArduPilot drone's sticks wait for it while the radio's ARM is on).
     */
    private void mavlinkMode(int customMode, boolean armed, FcInfo fc) {
        int mavType = fc == null ? 0 : fc.getPlatformType();
        String mode = ArduModes.name(customMode, mavType);
        long now = MonoClock.ms();
        trackArmed(armed, now);
        armedStreak = armed ? Math.min(armedStreak + 1, 1000) : 0;
        statusHadNames = true;
        arduMode = customMode;
        status = new Status(armed, armed ? List.of("ARM", mode) : List.of(mode), armed ? List.of() : preArmBlockers(now), 0, 0, now, true, mode);
    }

    /** ArduPilot repeats its PreArm failures every 30 s while disarmed with a ground station: newer than this counts. */
    static final long PREARM_FRESH_MS = 40_000;

    /**
     * Fleet PRD AP-3: why ArduPilot won't arm - its own texts ("PreArm: ..." from the periodic checks, "Arm: ..." from a
     * refused arming), newest first, each once, as RC CHECK's blockers (as Betaflight's arming flags are).
     */
    List<Blocker> preArmBlockers(long now) {
        List<StatusText> texts = recentStatusTexts();
        List<Blocker> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int i = texts.size() - 1; i >= 0; i--) {
            StatusText t = texts.get(i);
            if (now - t.receivedAt() > PREARM_FRESH_MS) break;
            String s = t.text();
            String reason;
            if (s.regionMatches(true, 0, "PreArm:", 0, 7)) reason = s.substring(7).trim();
            else if (s.regionMatches(true, 0, "Arm:", 0, 4)) reason = s.substring(4).trim();
            else continue;
            // ArduPilot's own reason as the name the OSD, the log and RC CHECK show (2026-11-24, the pilot: they said
            // "PREARM PREARM PREARM PREARM" - the word, four times, not why)
            if (!reason.isEmpty() && seen.add(reason.toLowerCase(java.util.Locale.ROOT))) {
                out.add(new Blocker(reason.toUpperCase(java.util.Locale.ROOT), arduHint(reason)));
            }
        }
        return List.copyOf(out);
    }

    /**
     * What to do about one of ArduPilot's PreArm / Arm reasons - RC CHECK's line beside the reason (2026-11-24, the
     * pilot: "make sure draupne reports the prearm issues as the correct failure"). Short, as all the app's text.
     */
    public static String arduHint(String reason) {
        String r = reason.toLowerCase(java.util.Locale.ROOT);
        if (r.contains("gcs failsafe")) return "The device's heartbeat to the drone stopped (link lost, or STANDBY). Connect again: PILOT UAV.";
        if (r.contains("throttle below failsafe")) return "No stick values reach it yet. Check the link and RC OUTPUT.";
        if (r.contains("throttle") && (r.contains("high") || r.contains("neutral"))) return "Throttle fully down before arming.";
        if (r.contains("not neutral") || r.contains("yaw")) return "Centre the stick before arming.";
        if (r.contains("rc not calibrated") || r.contains("rc not found") || r.contains("radio")) return "No radio values: check the link and CALIBRATE.";
        if (r.contains("compass") || r.contains("mag")) return "Compass: calibrate it (ArduPilot drone setup), away from metal.";
        if (r.contains("accel") || r.contains("ins not calibrated") || r.contains("3d accel")) return "Accelerometer: calibrate it (ArduPilot drone setup).";
        if (r.contains("gps") || r.contains("position") || r.contains("home") || r.contains("hdop") || r.contains("fix")) return "Wait for a GPS fix and home, under open sky.";
        if (r.contains("ekf") || r.contains("ahrs")) return "ArduPilot's estimate isn't settled: keep it still, wait.";
        if (r.contains("batt") || r.contains("voltage")) return "Battery low or not measured.";
        if (r.contains("fence")) return "Outside its fence, or the fence has no home yet.";
        if (r.contains("safety")) return "The safety switch is on.";
        return "ArduPilot's own check.";
    }

    /** The flight controller's answer to a command of the pilot's (fleet AP-6), or null: none yet. */
    public record CommandAck(int command, int result, long receivedAt) {
        /** MAV_RESULT_ACCEPTED. */
        public boolean accepted() {
            return result == 0;
        }

        /** The answer in a word: OK, BUSY, DENIED, UNSUPPORTED, FAILED, NO FC. */
        public String word() {
            return switch (result) {
                case 0 -> "OK";
                case 1 -> "BUSY";
                case 2 -> "DENIED";
                case 3 -> "UNSUPPORTED";
                case 4 -> "FAILED";
                case de.droiddrone.common.FcCommand.NO_FC -> "NO FC";
                default -> "RESULT " + result;
            };
        }
    }

    private volatile CommandAck lastCommandAck;

    /**
     * Fleet RT-8: a route's upload on the phone (MissionBlock): its block, MissionUpload's state (1 uploading, 2 reading
     * back, 3 done, 4 failed), percent, and why it failed.
     */
    public record RouteUpload(int block, int state, int percent, String reason, long receivedAt) {
        public boolean done() {
            return state == de.droiddrone.common.MissionUpload.DONE;
        }

        public boolean failed() {
            return state == de.droiddrone.common.MissionUpload.FAILED;
        }
    }

    private volatile RouteUpload routeUpload;

    public RouteUpload getRouteUpload() {
        return routeUpload;
    }

    /** Blocks whose newest status is kept: a route and a fence sent together each find their own. */
    static final int MAX_ROUTE_UPLOADS = 16;
    private final java.util.LinkedHashMap<Integer, RouteUpload> routeUploads = new java.util.LinkedHashMap<>();

    /**
     * Fleet RT-8 / AP-9: the newest status the phone gave for this block, or null. The newest of all ({@link #getRouteUpload()})
     * was all there was: a fence's status that came after the route's DONE hid it from the route's sender.
     */
    public RouteUpload getRouteUpload(int block) {
        synchronized (routeUploads) {
            return routeUploads.get(block);
        }
    }

    public CommandAck getLastCommandAck() {
        return lastCommandAck;
    }

    private void addStatusText(int severity, String text) {
        StatusText t = new StatusText(severity, text.trim(), MonoClock.ms());
        synchronized (statusTexts) {
            if (statusTexts.size() == MAX_STATUS_TEXTS) statusTexts.removeFirst();
            statusTexts.addLast(t);
        }
    }

    /** ArduPilot's latest texts (STATUSTEXT), oldest first, at most {@link #MAX_STATUS_TEXTS}. */
    public List<StatusText> recentStatusTexts() {
        synchronized (statusTexts) {
            return List.copyOf(statusTexts);
        }
    }

    /** ArduPilot's home (HOME_POSITION), or null: none yet, or a Betaflight drone. */
    public Home getHome() {
        return home;
    }

    /** The throttle in % as ArduPilot reports it (VFR_HUD), -1 before the first report or on Betaflight. */
    public int getThrottlePercent() {
        return throttlePercent;
    }

    /** ArduPilot Copter's mode number (see {@link ArduModes}), -1 before the first heartbeat or on Betaflight. */
    public int getArduMode() {
        return arduMode;
    }

    private void parseBetaflightStatus(DataReader b) {
        b.readByte(); // pid profile
        int load = b.readShort();
        int n = b.readUnsignedByteAsInt();
        byte[] modeFlags = new byte[n];
        b.read(modeFlags, 0, n);
        int arming = b.readInt();
        b.readByte(); // configStateFlags
        int coreTemp = b.readShort();
        List<String> names = boxNames;
        List<String> modes = new ArrayList<>();
        for (int bit = 0; bit < n * 8; bit++) {
            if ((modeFlags[bit / 8] >> (bit % 8) & 1) == 1) modes.add(bit < names.size() ? names.get(bit) : "mode " + bit);
        }
        List<Blocker> blockers = blockersFor(arming);
        boolean armed = modes.contains("ARM");
        long now = MonoClock.ms();
        if (!names.isEmpty()) trackArmed(armed, now); // without the names, ARM can't be found among the bits
        armedStreak = armed ? Math.min(armedStreak + 1, 1000) : 0;
        statusHadNames = !names.isEmpty();
        status = new Status(armed, List.copyOf(modes), List.copyOf(blockers), load, coreTemp, now, !names.isEmpty());
    }

    synchronized void trackArmed(boolean armed, long now) {
        if (armed && armedSince == 0) {
            armedSince = now;
        } else if (!armed && armedSince != 0) {
            flownMs += now - armedSince;
            armedSince = 0;
        }
    }

    /**
     * Seconds armed since connecting, like Betaflight's own OSD timer (total arm time), counted here from the ARM flag in
     * MSP_STATUS. The phone's DD_TIMERS can't be used for Betaflight: the Flight app finds ARM through MSP_BOXIDS,
     * which only the original Control app asks it for, so its fly time stays 0. Falls back to it for INAV.
     * -1 while nothing is known.
     */
    public synchronized int flySeconds(long now) {
        if (flownMs > 0 || armedSince != 0 || status != null && hasBoxNames()) {
            return (int) ((flownMs + (armedSince != 0 ? now - armedSince : 0)) / 1000);
        }
        Timers t = timers;
        return t == null ? -1 : t.flySeconds();
    }

    /** Betaflight / INAV OSD config as the Flight app re-packs it (variable length). */
    private static void skipOsdConfig(DataReader b, boolean inav) {
        b.readShort(); // DroidDrone version code
        if (inav) {
            if (b.readByte() == 0) return; // no OSD driver
            skip(b, 13);
            skip(b, b.readShort() * 2);
            return;
        }
        skip(b, 5); // videoSystem, units, rssiAlarm, capacityWarning
        b.readShort(); // altAlarm
        int items = b.readShort();
        if (items <= 0) return;
        skip(b, items * 2);
        skip(b, b.readUnsignedByteAsInt());     // stats
        skip(b, b.readUnsignedByteAsInt() * 2); // timers
        skip(b, 1 + 4 + 1 + 1 + 1);             // warningsCount, enabledWarnings, profile, camera frame w/h
    }

    private static void skip(DataReader b, int bytes) {
        for (int i = 0; i < bytes; i++) b.readByte();
    }

    /**
     * Betaflight's flight modes, highest priority first, as box names (MSP_BOXNAMES, spaces removed: 4.5 calls the hold
     * modes "POS HOLD" / "ALT HOLD", 2025.12 "POSHOLD" / "ALTHOLD") and the name shown. The order is Betaflight's OSD
     * flight mode element (osdElementFlymode): failsafe, rescue, the hold modes, headfree, the self-levelling modes,
     * acro trainer, chirp, then air mode. Turtle (crash flip) comes after the emergencies: its switch takes over the
     * motors. Fixed wing PASSTHRU last. ACRO is no switch of its own - it is what you fly when none of these is on.
     * Air mode switched on permanently (feature AIRMODE) has no box, so it shows as ACRO.
     */
    static final String[][] FLIGHT_MODES = {
            {"FAILSAFE", "FAILSAFE"},
            {"GPSRESCUE", "GPS RESCUE"},
            {"FLIPOVERAFTERCRASH", "TURTLE"},
            {"POSHOLD", "POS HOLD"},
            {"ALTHOLD", "ALT HOLD"},
            {"HEADFREE", "HEADFREE"},
            {"ANGLE", "ANGLE"},
            {"HORIZON", "HORIZON"},
            {"ACROTRAINER", "ACRO TRAINER"},
            {"CHIRP", "CHIRP"},
            {"PASSTHRU", "PASSTHRU"},
            {"AIRMODE", "AIR"},
    };

    private static String key(String boxName) {
        return boxName.toUpperCase(java.util.Locale.ROOT).replace(" ", "");
    }

    /** The FLIGHT_MODES row of the active mode that wins, or null: plain ACRO. */
    private static String[] activeFlightMode(List<String> activeModes) {
        java.util.Set<String> on = new java.util.HashSet<>();
        for (String m : activeModes) on.add(key(m));
        for (String[] m : FLIGHT_MODES) {
            if (on.contains(m[0])) return m;
        }
        return null;
    }

    /** The flight mode to show: ArduPilot's own name, else Betaflight's from the active mode switches. */
    public static String flightMode(Status s) {
        return s.fcMode() != null ? s.fcMode() : flightMode(s.activeModes());
    }

    /** The active modes beside the flight mode: none for ArduPilot (its mode is one number), else {@link #otherModes(List)}. */
    public static List<String> otherModes(Status s) {
        return s.fcMode() != null ? List.of() : otherModes(s.activeModes());
    }

    /** The flight mode as Betaflight's own OSD shows it, from the active mode switches (box names); see FLIGHT_MODES. */
    public static String flightMode(List<String> activeModes) {
        String[] m = activeFlightMode(activeModes);
        return m == null ? "ACRO" : m[1];
    }

    /** The flight mode is an emergency: the pilot isn't flying (failsafe, GPS rescue). */
    public static boolean isEmergencyMode(String flightMode) {
        return flightMode.equals("FAILSAFE") || flightMode.equals("GPS RESCUE");
    }

    /** The active modes other than ARM and the flight mode itself (BEEPER, AIR MODE under ANGLE, ...), as Betaflight names them. */
    public static List<String> otherModes(List<String> activeModes) {
        String[] m = activeFlightMode(activeModes);
        String flight = m == null ? "" : m[0];
        return activeModes.stream().filter(n -> {
            String k = key(n);
            return !k.equals("ARM") && !k.equals(flight);
        }).toList();
    }

    /** The phone's measurements since the last call (worst of them), or null - always null with the original app. */
    public synchronized PhoneLink takePhoneLink() {
        PhoneLink p = phoneLink;
        phoneLink = null;
        return p;
    }

    public boolean hasBoxNames() {
        return !boxNames.isEmpty();
    }

    public boolean hasBoxIds() {
        return hasBoxIds;
    }

    void forgetBoxIds() {
        hasBoxIds = false;
    }

    /** After a link loss: the phone may come back on another flight controller, whose modes sit on other bits. */
    void forgetBoxNames() {
        boxNames = List.of();
    }

    /** The flight controller has a compass (MSP_STATUS' sensors), or null before the first status. */
    /**
     * Whether the FC's yaw is a compass heading: Betaflight's sensor bits (MSP_STATUS); an ArduPilot drone's yaw is its
     * EKF's heading - aligned by the compass, or by GPS in flight - not Betaflight's gyro drift, and it sends no MSP
     * sensor bits: taken as one (2026-11-24, the pilot: "when turning in the [SITL lab] the map arrow does not turn" -
     * its compass stayed unknown, so the arrow followed the travel only, still while it turned on the spot). BestHeading
     * still takes the FC's heading only while it agrees with the way the drone travels. null: not known yet.
     */
    /** A record from ArduPilot's MAVLink has come on this link: an ArduPilot drone (its yaw is a heading, LiveHeading). */
    public boolean fromArduPilot() {
        return fromArduPilot;
    }

    public Boolean fcCompass() {
        int s = sensors;
        if (s < 0 && fromArduPilot) return Boolean.TRUE;
        return s < 0 ? null : (s & SENSOR_MAG) != 0;
    }

    static final int SENSOR_MAG = 4;

    /** null until the first MSP_STATUS arrives. */
    public Status getStatus() {
        return status;
    }

    private Battery battery(double volts, int fcCells, int mah, double amps) {
        BatteryLimits lim = batteryLimits;
        double maxCell = lim != null && lim.maxCell() > 0 ? lim.maxCell() : 4.3;
        return new Battery(volts, cellCount.resolve(volts, fcCells, maxCell, MonoClock.ms()), mah, amps, fcCells);
    }

    public Battery getBattery() {
        return battery;
    }

    public int getCameraFps() {
        return cameraFps;
    }

    /** The phone encoder's bitrate setting in bit/s, or -1 when not reported (phone app older than 2.3.0-pc.13). */
    public int getPhoneTargetBitRate() {
        return phoneTargetBitRate;
    }

    /** The phone's encoder refreshes a strip of the picture each frame instead of sending key frames often. */
    public boolean isPhoneIntraRefresh() {
        return phoneIntraRefresh;
    }

    /** The phone's encoder output in Mbit/s (its own measurement), or -1 when not reported yet. */
    public float getPhoneVideoMbps() {
        return phoneVideoMbps;
    }

    public Attitude getAttitude() {
        return attitude;
    }

    public Altitude getAltitude() {
        return altitude;
    }

    public Gps getGps() {
        return gps;
    }

    /** How often agreeing readings moved the drone's GPS place far from the one held (each is worth a log line). */
    public int gpsPlaceMoves() {
        return gpsFilter.moves() + phoneFilter.moves();
    }

    public Timers getTimers() {
        return timers;
    }

    public Network getNetwork() {
        return network;
    }

    public BatteryLimits getBatteryLimits() {
        return batteryLimits;
    }

    /** RC link quality as Betaflight reports it (0-100 %), -1 if unknown. With MSP RX this reflects the 4G link. */
    public int getRssiPercent() {
        return rssiPercent;
    }

    public boolean isPhoneCharging() {
        return phoneCharging;
    }

    public int getPhoneBatteryPercent() {
        return phoneBatteryPercent;
    }

    public long getUnknownCodes() {
        return unknownCodes;
    }

    /**
     * How long since the phone last forwarded anything from the flight controller. The Flight app reads attitude
     * 20 times a second while it talks to the FC, so a long silence means the phone has lost its USB link to it.
     */
    public long msSinceFcData(long now) {
        long last = lastFcDataAt;
        return last == 0 ? Long.MAX_VALUE : now - last;
    }
}
