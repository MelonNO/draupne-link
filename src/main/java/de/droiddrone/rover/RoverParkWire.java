package de.droiddrone.rover;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * The parked rover, its health and its video path on the wire: ROVER_STATE extras (ids 32-47 and 80-95, RoverWire's
 * table), ROVER_SET items (112-127 parked, 144-159 video) and the ROVER_PARK packet ({@link RoverWire#ROVER_PARK}).
 * Each extra starts with its own version byte and may grow at its end; a reader takes what it knows. Plain Java, no AWT.
 */
public final class RoverParkWire {
    private RoverParkWire() {}

    // ------------------------------------------------------------------ ROVER_STATE extras
    /** The Pi: throttling, disk, load, memory, uptime ({@link Health}). */
    public static final int EXTRA_HEALTH = 32;
    /** The router's 4G: signal, network, data used ({@link Router}). */
    public static final int EXTRA_ROUTER = 33;
    /** Parked: standby, overwatch, sleep ({@link Park}). */
    public static final int EXTRA_PARK = 34;
    /** The video path: which stream, its real bitrate, the camera's age ({@link Video}). */
    public static final int EXTRA_VIDEO = 80;

    // ------------------------------------------------------------------ ROVER_SET items
    /** Overwatch: value 0 off, 1 HOLD (the camera stays where it is), 2 SWEEP (the saved views in turn). Only disarmed. */
    public static final int SET_OVERWATCH = 112;
    /** Save where the camera looks now as view (value) 0..7. */
    public static final int SET_SAVE_VIEW = 113;
    /** Forget all saved views (any value). */
    public static final int SET_CLEAR_VIEWS = 114;
    /** Seconds per view in SWEEP (value, 5..600; 20 to start). */
    public static final int SET_SWEEP_SECONDS = 115;
    /** The motion detection's sensitivity, value 1 (low) .. 3 (high), as the phone's. */
    public static final int SET_DETECTION = 116;
    public static final int OVERWATCH_OFF = 0, OVERWATCH_HOLD = 1, OVERWATCH_SWEEP = 2;
    public static final int MAX_VIEWS = 8, MIN_SWEEP_VIEWS = 2, DEFAULT_SWEEP_S = 20;
    /*
     * Round 9 (the pilot: OVERWATCH asks STATIC or SWEEP; SWEEP: how many zones, the time in each, CONFIRM, then "select
     * zone 1 by pressing A" ...): the zones chosen on the picture, one A each. Ids from the TOP of the parked range down
     * (round 8 may take health ids from its bottom).
     */
    /**
     * Zones: value 0 gives the choosing up (nothing starts, the zones there were stay); else {@link #zonesValue}(n, s):
     * n zones (1..8), s seconds in each ({@link #MIN_ZONE_S}..{@link #MAX_ZONE_S}) - the choosing begins (a watch that
     * runs stops: the camera is the pilot's to aim). Only DISARMED, with a gimbal.
     */
    public static final int SET_ZONES = 127;
    /** Value k: where the camera looks now, and its zoom, is zone k + 1 (the one asked; the last one ends the choosing). */
    public static final int SET_ZONE_TAKE = 126;
    /** Seconds in each zone: at least the camera's settling (3 s, detection paused) and some watching; at most 10 min. */
    public static final int MIN_ZONE_S = 10, MAX_ZONE_S = 600;
    /** Why the last choosing ended (Park.ended): not yet, all zones taken, the pilot gave up, armed, the pilot's link gone. */
    public static final int ENDED_NONE = 0, ENDED_DONE = 1, ENDED_PILOT = 2, ENDED_ARMED = 3, ENDED_LINK = 4;

    /** SET_ZONES' value for n zones of s seconds each: n in the low 4 bits, s above (600 s fits in 16 bits). */
    public static int zonesValue(int n, int seconds) {
        return (n & 0x0F) | seconds << 4;
    }

    // ------------------------------------------------------------------ the records

    /** The Pi's own health. */
    public record Health(int throttled, long diskFreeMb, int loadPct, int memFreeMb, long uptimeS) {
        /** vcgencmd get_throttled's bits: now under-voltage, frequency capped, throttled, soft temperature limit. */
        public static final int UNDER_VOLTAGE = 1, FREQ_CAPPED = 2, THROTTLED = 4, SOFT_TEMP_LIMIT = 8;
        /** The same since the Pi started (bits 16-19). */
        public static final int UNDER_VOLTAGE_SINCE = 1 << 16, THROTTLED_SINCE = 4 << 16;
        /** Throttling not known (no vcgencmd, no firmware file). */
        public static final int THROTTLED_UNKNOWN = -1;

        public boolean underVoltageNow() {
            return throttled != THROTTLED_UNKNOWN && (throttled & UNDER_VOLTAGE) != 0;
        }

        public boolean throttledNow() {
            return throttled != THROTTLED_UNKNOWN && (throttled & (THROTTLED | FREQ_CAPPED | SOFT_TEMP_LIMIT)) != 0;
        }

        public byte[] encode() {
            return write(o -> {
                o.writeByte(1);
                o.writeInt(throttled);
                o.writeInt((int) Math.min(Integer.MAX_VALUE, Math.max(0, diskFreeMb)));
                o.writeByte(Math.max(0, Math.min(255, loadPct)));
                o.writeShort(Math.max(0, Math.min(65535, memFreeMb)));
                o.writeInt((int) Math.min(Integer.MAX_VALUE, Math.max(0, uptimeS)));
            });
        }

        public static Health decode(byte[] b) {
            return read(b, i -> new Health(i.readInt(), i.readInt() & 0xFFFFFFFFL, i.readUnsignedByte(), i.readUnsignedShort(),
                    i.readInt() & 0xFFFFFFFFL));
        }
    }

    /** The router's mobile link (RutOS modems/status), as last read. */
    public record Router(int flags, int rssi, int rsrp, int rsrq, int sinr, int network, String operator, int ageS,
                         long txMb, long rxMb) {
        /** A reading came; the modem says its data connection is up; the reader is not yet proven on a real router. */
        public static final int READ_OK = 1, CONNECTED = 2, UNPROVEN = 4, NO_CREDENTIALS = 8, LOGIN_REFUSED = 16;
        public static final int NONE = Short.MIN_VALUE;
        public static final int NET_UNKNOWN = 0, NET_2G = 1, NET_3G = 2, NET_4G = 3, NET_5G_NSA = 4, NET_5G_SA = 5;

        public boolean has(int flag) {
            return (flags & flag) != 0;
        }

        /** The radio as the pilot reads it - never the generation ("mobile network" is the word; DocsTest). */
        public static String networkName(int n) {
            return switch (n) {
                case NET_2G -> "GSM";
                case NET_3G -> "UMTS";
                case NET_4G -> "LTE";
                case NET_5G_NSA -> "NR NSA";
                case NET_5G_SA -> "NR";
                default -> "?";
            };
        }

        public byte[] encode() {
            return write(o -> {
                o.writeByte(1);
                o.writeByte(flags);
                o.writeShort(rssi);
                o.writeShort(rsrp);
                o.writeShort(rsrq);
                o.writeShort(sinr);
                o.writeByte(network);
                String op = operator == null ? "" : operator.length() > 12 ? operator.substring(0, 12) : operator; // the entry stays under 64 bytes
                o.writeUTF(op);
                o.writeShort(Math.max(0, Math.min(65535, ageS)));
                o.writeInt((int) Math.min(Integer.MAX_VALUE, Math.max(0, txMb)));
                o.writeInt((int) Math.min(Integer.MAX_VALUE, Math.max(0, rxMb)));
            });
        }

        public static Router decode(byte[] b) {
            return read(b, i -> new Router(i.readUnsignedByte(), i.readShort(), i.readShort(), i.readShort(), i.readShort(),
                    i.readUnsignedByte(), i.readUTF(), i.readUnsignedShort(), i.readInt() & 0xFFFFFFFFL, i.readInt() & 0xFFFFFFFFL));
        }
    }

    /**
     * Parked: the power state, who watches, the overwatch (its mode while it runs, else OFF), the views, the alerts;
     * round 3 appends {@code chosen}: the mode the next watch takes (HOLD / SWEEP, as last set) - an older reader stops
     * before it, an older Pi's entry reads 0 there.
     */
    public record Park(int power, int watchers, int overwatch, int view, int views, int alerts, int sweepS, int chosen,
                       int choosing, int zonesAsked, int ended, int round) {
        /** NORMAL (somebody watches), STANDBY (nobody: the picture closed), OVERWATCH, SLEEP_SOON (deep sleep asked, counting down). */
        public static final int NORMAL = 0, STANDBY = 1, OVERWATCH = 2, SLEEP_SOON = 3;

        /** Without the chosen mode (round 2's entry). */
        public Park(int power, int watchers, int overwatch, int view, int views, int alerts, int sweepS) {
            this(power, watchers, overwatch, view, views, alerts, sweepS, 0);
        }

        /**
         * Without the zones' choosing (round 3's entry). Round 9 appends: {@code choosing} - the zone A takes now (1..n), 0
         * while no zones are being chosen; {@code zonesAsked} - n while choosing; {@code ended} - why the last choosing
         * ended (ENDED_*); {@code round} - counts the choosings begun (0..255), so a PC tells a new end from an old one.
         */
        public Park(int power, int watchers, int overwatch, int view, int views, int alerts, int sweepS, int chosen) {
            this(power, watchers, overwatch, view, views, alerts, sweepS, chosen, 0, 0, ENDED_NONE, 0);
        }

        public byte[] encode() {
            return write(o -> {
                o.writeByte(1);
                o.writeByte(power);
                o.writeByte(Math.min(255, watchers));
                o.writeByte(overwatch);
                o.writeByte(view);
                o.writeByte(views);
                o.writeShort(Math.min(65535, alerts));
                o.writeShort(Math.min(65535, sweepS));
                o.writeByte(chosen);
                o.writeByte(choosing);
                o.writeByte(zonesAsked);
                o.writeByte(ended);
                o.writeByte(round & 0xFF);
            });
        }

        public static Park decode(byte[] b) {
            return read(b, i -> new Park(i.readUnsignedByte(), i.readUnsignedByte(), i.readUnsignedByte(), i.readUnsignedByte(),
                    i.readUnsignedByte(), i.readUnsignedShort(), i.readUnsignedShort(), more(i), more(i), more(i), more(i), more(i)));
        }

        /** Zones are being chosen now (A takes zone {@link #choosing} of {@link #zonesAsked}). */
        public boolean choosingZones() {
            return choosing > 0 && zonesAsked > 0;
        }

        /** An older Pi's entry stops early: what it does not say reads 0. */
        private static int more(DataInputStream i) throws IOException {
            return i.available() > 0 ? i.readUnsignedByte() : 0;
        }
    }

    /** The video path to the pilot. */
    public record Video(int path, int kbpsSent, int cameraAgeMs, int smallWidth, int smallHeight, int smallFps, int smallKbps,
                        int reencodeDelayMs, int observers, int cameraKbps, int cameraFps) {
        public static final int PATH_CAMERA = 0, PATH_SMALL = 1;
        /** No picture from the camera yet. */
        public static final int AGE_NONE = 65535;

        public byte[] encode() {
            return write(o -> {
                o.writeByte(1);
                o.writeByte(path);
                o.writeShort(Math.min(65535, Math.max(0, kbpsSent)));
                o.writeShort(Math.min(65535, Math.max(0, cameraAgeMs)));
                o.writeShort(smallWidth);
                o.writeShort(smallHeight);
                o.writeByte(smallFps);
                o.writeShort(Math.min(65535, smallKbps));
                o.writeByte(Math.min(255, Math.max(0, reencodeDelayMs)));
                o.writeByte(Math.min(255, observers));
                o.writeShort(Math.min(65535, Math.max(0, cameraKbps)));
                o.writeByte(Math.min(255, Math.max(0, cameraFps)));
            });
        }

        public static Video decode(byte[] b) {
            return read(b, i -> new Video(i.readUnsignedByte(), i.readUnsignedShort(), i.readUnsignedShort(), i.readUnsignedShort(),
                    i.readUnsignedShort(), i.readUnsignedByte(), i.readUnsignedShort(), i.readUnsignedByte(), i.readUnsignedByte(),
                    i.readUnsignedShort(), i.readUnsignedByte()));
        }
    }

    // ------------------------------------------------------------------ helpers

    interface Writer {
        void write(DataOutputStream o) throws IOException;
    }

    interface Reader<T> {
        T read(DataInputStream i) throws IOException;
    }

    static byte[] write(Writer w) {
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            w.write(new DataOutputStream(b));
            return b.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Null for none, an unknown version, or one cut short. */
    static <T> T read(byte[] b, Reader<T> r) {
        if (b == null || b.length < 2 || (b[0] & 0xFF) < 1) return null;
        try {
            DataInputStream i = new DataInputStream(new ByteArrayInputStream(b, 1, b.length - 1));
            return r.read(i);
        } catch (IOException e) {
            return null;
        }
    }
}
