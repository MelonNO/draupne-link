package de.droiddrone.rover;

import java.nio.ByteBuffer;

/**
 * The rover-only packets between DRAUPNE Link (PC) and the rover's Pi program. Everything else on the link is the
 * phone's protocol unchanged, so a PC or phone that does not know these numbers never sees them asked for.
 *
 * <p>These are packet PAYLOADS: the caller frames them like any other packet of that number. Every payload starts
 * with a version byte and may grow at its end; a reader takes what it knows and ignores the rest.
 *
 * <p>Plain Java, no AWT: the Pi program is headless.
 */
public final class RoverWire {
    private RoverWire() {}

    /** Pi to PC, 5 times a second: what the rover's own parts are doing. */
    public static final byte ROVER_STATE = 0x48;
    /** PC to Pi while the pilot aims the camera (at most 20 a second), and once all-zero when the stick is let go. */
    public static final byte ROVER_AIM = 0x49;
    /** PC to Pi: set one thing. Repeated until {@link State#lastSetSeq} names its {@link Set#seq}. */
    public static final byte ROVER_SET = 0x4A;
    /** Both ways: the camera's photo, recording and files (package rover.pi.cam / pc.rover.cam own its payload). */
    public static final byte ROVER_CAM = 0x4B;
    /** Both ways: self-driving beyond what the mission packets carry - home point, track points for a column follower. */
    public static final byte ROVER_ROUTE = 0x4C;
    /** Both ways: the parked rover - standby, sleep, overwatch (package rover.pi.park owns its payload). */
    public static final byte ROVER_PARK = 0x4D;
    // free: 0x4E, 0x4F
    //
    // Who owns which numbers (so parts built side by side never meet):
    //   ROVER_SET items    0-3 switched outputs | 16-31 driving (limits, speed) | 32 lock | 48 disarm | 64 hello
    //                      80-95 link loss | 96-111 camera | 112-127 parked | 128-143 self-driving | 144-159 video
    //                      self-driving: 128 arm to drive (round 11, G1)
    //                      160-175 the setup's checks (160 LAN check: RoverLanWire; extra 35)
    //                      parked, from the top: 126 a sweep zone taken, 127 a sweep's zones asked (RoverParkWire, round 9)
    //                      176-191 boot: 176 LEVEL, 177 COMPASS (round 9), 178 STEERING REVERSED (round 11)
    //   State extras ids   1-15 Pi core and link loss | 16-31 camera | 32-47 parked, router, health
    //                      48-63 self-driving | 64-79 driving | 80-95 video | 96-111 boot (96: RoverBootWire, round 9)

    public static final int VERSION = 1;

    // ------------------------------------------------------------------ the switched outputs
    /** The four switched outputs, in the order of {@link State#aux}. */
    public static final int FRONT_DIFF = 0, REAR_DIFF = 1, GEAR = 2, LIGHTS = 3, AUX_COUNT = 4;

    /** Where a switched output really is, read back from the Pixhawk's output, never assumed from the command. */
    public static final int POS_UNKNOWN = 0;
    /** At its "off" end: diff open, low gear, lights off. */
    public static final int POS_OFF = 1;
    /** At its "on" end: diff locked, high gear, lights on. */
    public static final int POS_ON = 2;
    /** Not at an end (moving, or left in between): no throttle while a diff or the gear reads this. */
    public static final int POS_BETWEEN = 3;

    // ------------------------------------------------------------------ ROVER_SET items
    /** Items 0-3 are the switched outputs above, value 0 = off end, 1 = on end. */
    public static final int SET_THROTTLE_LIMIT = 16; // value: percent of full throttle, 5..100
    /** value 1 = lock (nothing is sent to the Pixhawk that could move the rover), 0 = unlock. Only while disarmed. */
    public static final int SET_LOCK = 32;
    /**
     * "I am a PC that knows rovers", value = the highest RoverWire.VERSION the PC speaks. The Pi takes stick frames, ARM and
     * mode changes ONLY from a session that has sent this: a PC without rover support would send a copter's resting
     * sticks (throttle 1000 = full reverse on a rover). Sent at the start of every session, repeated until answered.
     */
    public static final int SET_HELLO = 64;
    /**
     * Disarm now (any value). Always taken from a rover-aware session, locked or not: the way to disarm a rover that is
     * armed while this PC's own ARM is off (after a PC restart or a take-over), where the ARM channel has no edge to give.
     */
    public static final int SET_DISARM = 48;
    /**
     * Round 11 (G1, self-driving range): "GO HERE approved on a disarmed rover - arm it to drive". value = the approval's
     * stamp: the PC's next stick-frame number when the pilot pressed GO. The Pi arms (plain, never forced) only by its
     * own rules (RoverPi.armToDriveRefused) and never twice for one stamp; the drive itself follows as GO HERE does.
     */
    public static final int SET_ARM_TO_DRIVE = 128;

    public static final int RESULT_NONE = 0, RESULT_DONE = 1, RESULT_REFUSED_SPEED = 2, RESULT_REFUSED_LOCKED = 3,
            RESULT_NO_FC = 4, RESULT_DID_NOT_MOVE = 5, RESULT_REFUSED_ARMED = 6, RESULT_UNKNOWN_ITEM = 7,
            RESULT_WORKING = 8,
            /** Not in this mode: a diff or the gear while the rover drives itself, a limit the mode forbids ... */
            RESULT_REFUSED_MODE = 9,
            /** The value is outside what the item takes. */
            RESULT_BAD_VALUE = 10;

    // ------------------------------------------------------------------ ROVER_STATE flags
    /** The Pi's lock is on: no stick, arm, mode or output command goes to the Pixhawk. */
    public static final int FLAG_LOCKED = 1;
    public static final int FLAG_FC_LINK = 2;
    public static final int FLAG_CAMERA = 4;
    /** Throttle is held at neutral by the interlock (a diff or the gear is not at an end, or has just been moved). */
    public static final int FLAG_THROTTLE_BLOCKED = 8;
    public static final int FLAG_ARMED = 16;
    public static final int FLAG_GIMBAL = 32;

    /** Pi to PC. */
    public static final class State {
        public int flags;
        public final int[] aux = new int[AUX_COUNT];      // POS_*
        /** Camera direction against the rover's nose, hundredths of a degree, + = right / up. */
        public int gimbalYawCd, gimbalPitchCd;
        /** Zoom times ten (10 = 1.0x); 0 = unknown. */
        public int zoomX10;
        public int throttleLimitPct = 100;
        /** The Pixhawk's outputs 1-6 in microseconds; 0 = unknown. */
        public final int[] servoUs = new int[6];
        public int lastSetSeq, lastSetResult;
        public int piTempC;
        /** Age of the newest stick frame from the PC when this was written, ms (65535 = none). */
        public int stickAgeMs = 0xFFFF;
        /** The rover software's own number (the M of "-rover.M"). */
        public int roverSw;
        /**
         * More state after the fixed fields, one entry per part: id (see the table at the top) to its bytes, at most
         * {@link #EXTRA_MAX} each. On the wire (id, length, bytes) one after another; a reader skips the ids it does
         * not know, and a PC older than a part never sees a difference. Each part keeps its own layout in its own class.
         */
        public final java.util.Map<Integer, byte[]> extras = new java.util.TreeMap<>();
        public static final int EXTRA_MAX = 64, EXTRAS_TOTAL_MAX = 400;

        /** A part's bytes, or null when the rover sent none. */
        public byte[] extra(int id) { return extras.get(id); }

        public boolean has(int flag) { return (flags & flag) != 0; }

        public byte[] encode() {
            ByteBuffer b = ByteBuffer.allocate(32 + EXTRAS_TOTAL_MAX);
            b.put((byte) VERSION).put((byte) flags);
            b.put((byte) ((aux[0] & 3) | (aux[1] & 3) << 2 | (aux[2] & 3) << 4 | (aux[3] & 3) << 6));
            b.putShort((short) gimbalYawCd).putShort((short) gimbalPitchCd).putShort((short) zoomX10);
            b.put((byte) throttleLimitPct);
            for (int us : servoUs) b.putShort((short) us);
            b.putShort((short) lastSetSeq).put((byte) lastSetResult).put((byte) piTempC);
            b.putShort((short) stickAgeMs).putShort((short) roverSw);
            int fixed = b.position();
            for (java.util.Map.Entry<Integer, byte[]> e : extras.entrySet()) {
                byte[] v = e.getValue();
                int id = e.getKey();
                if (v == null || id < 1 || id > 255 || v.length > EXTRA_MAX) continue;
                if (b.position() - fixed + 2 + v.length > EXTRAS_TOTAL_MAX) break;
                b.put((byte) id).put((byte) v.length).put(v);
            }
            byte[] out = new byte[b.position()];
            b.flip();
            b.get(out);
            return out;
        }

        /** Null when the payload is too short or of a version this code cannot read. */
        public static State decode(byte[] p, int off, int len) {
            if (p == null || off < 0 || len < 30 || off + len > p.length) return null;
            ByteBuffer b = ByteBuffer.wrap(p, off, len);
            if ((b.get() & 0xFF) < 1) return null;
            State s = new State();
            s.flags = b.get() & 0xFF;
            int a = b.get() & 0xFF;
            for (int i = 0; i < AUX_COUNT; i++) s.aux[i] = (a >> (2 * i)) & 3;
            s.gimbalYawCd = b.getShort();
            s.gimbalPitchCd = b.getShort();
            s.zoomX10 = b.getShort() & 0xFFFF;
            s.throttleLimitPct = b.get() & 0xFF;
            for (int i = 0; i < 6; i++) s.servoUs[i] = b.getShort() & 0xFFFF;
            s.lastSetSeq = b.getShort() & 0xFFFF;
            s.lastSetResult = b.get() & 0xFF;
            s.piTempC = b.get();
            s.stickAgeMs = b.getShort() & 0xFFFF;
            s.roverSw = b.getShort() & 0xFFFF;
            while (b.remaining() >= 2) {
                int id = b.get() & 0xFF, n = b.get() & 0xFF;
                if (n > b.remaining()) break;
                byte[] v = new byte[n];
                b.get(v);
                if (id != 0 && n <= EXTRA_MAX) s.extras.put(id, v);
            }
            return s;
        }
    }

    /** PC to Pi: camera aim as rates, so a lost packet only shortens a move. */
    public static final class Aim {
        /** -100..100 percent of the full rate; + = right, up, zoom in. */
        public int yawRate, pitchRate, zoomRate;
        public boolean lookForward, lookBack;

        public byte[] encode() {
            return new byte[] { (byte) VERSION, (byte) clamp(yawRate), (byte) clamp(pitchRate), (byte) clamp(zoomRate),
                    (byte) ((lookForward ? 1 : 0) | (lookBack ? 2 : 0)) };
        }

        public static Aim decode(byte[] p, int off, int len) {
            if (p == null || off < 0 || len < 5 || off + len > p.length || (p[off] & 0xFF) < 1) return null;
            Aim a = new Aim();
            a.yawRate = clamp(p[off + 1]);
            a.pitchRate = clamp(p[off + 2]);
            a.zoomRate = clamp(p[off + 3]);
            a.lookForward = (p[off + 4] & 1) != 0;
            a.lookBack = (p[off + 4] & 2) != 0;
            return a;
        }

        private static int clamp(int v) { return Math.max(-100, Math.min(100, v)); }
    }

    /** PC to Pi: set one thing. */
    public static final class Set {
        public int seq, item, value;

        public Set() {}

        public Set(int seq, int item, int value) {
            this.seq = seq & 0xFFFF;
            this.item = item;
            this.value = value;
        }

        public byte[] encode() {
            return new byte[] { (byte) VERSION, (byte) (seq >> 8), (byte) seq, (byte) item, (byte) (value >> 8), (byte) value };
        }

        public static Set decode(byte[] p, int off, int len) {
            if (p == null || off < 0 || len < 6 || off + len > p.length || (p[off] & 0xFF) < 1) return null;
            Set s = new Set();
            s.seq = (p[off + 1] & 0xFF) << 8 | (p[off + 2] & 0xFF);
            s.item = p[off + 3] & 0xFF;
            s.value = (p[off + 4] & 0xFF) << 8 | (p[off + 5] & 0xFF);
            return s;
        }
    }
}
