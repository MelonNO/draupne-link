package de.droiddrone.rover;

import java.nio.ByteBuffer;

/**
 * The camera part of the rover's state and settings, shared by the Pi program (package rover.pi.cam, which owns the
 * truth) and the PC (package pc.rover.cam, which shows it): photo, recording on the camera's own card, LOOK BACK while
 * reversing, recording while armed. Rides in ROVER_STATE's extras as entry {@link #EXTRA_ID}; set with ROVER_SET items
 * 96-111. What the camera is doing is shown from what the camera REPORTS through the Pixhawk, never from what was
 * asked: ArduRover 4.7's SIYI driver says the recording state in CAMERA_SETTINGS (mode VIDEO = recording, from the
 * camera's own reply, polled once a second), a photo's or recording's failure and "no card" as STATUSTEXT, and each
 * photo it triggered as CAMERA_FEEDBACK (docs/rover/CAMERA.md).
 *
 * <p>Plain Java, no AWT.
 */
public final class RoverCamWire {
    private RoverCamWire() {}

    public static final int EXTRA_ID = 16;

    // ------------------------------------------------------------------ ROVER_SET items (96-111)
    /** One photo to the camera's card (any value). Refused while the Pi's lock is on (the lock lets no such command by). */
    public static final int SET_PHOTO = 96;
    /** Recording on the camera's card: 1 = start, 0 = stop. */
    public static final int SET_RECORD = 97;
    /** 1 = the camera records from arming to disarming (the default), 0 = not. Kept on the Pi over a restart. */
    public static final int SET_RECORD_WHEN_ARMED = 98;
    /**
     * 1 = the camera looks back while the rover reverses (the default), 0 = not. Kept on the Pi over a restart. Needs a
     * mount that turns far enough ({@link #FLAG_LOOK_BACK_OK}).
     */
    public static final int SET_BACK_WHEN_REVERSING = 100;
    // 99 stays free: RoverPiPacketTest sends it as the item nobody knows

    // ------------------------------------------------------------------ the entry's flags
    /** The camera says it records (CAMERA_SETTINGS' mode VIDEO through the Pixhawk). */
    public static final int FLAG_RECORDING = 1;
    /** The camera's recording state came within the last 3 s: FLAG_RECORDING is its word (else not known). */
    public static final int FLAG_REPORTED = 2;
    /** The switch: record while armed. */
    public static final int FLAG_RECORD_WHEN_ARMED = 4;
    /** The switch: look back while reversing. */
    public static final int FLAG_BACK_WHEN_REVERSING = 8;
    /** The reversing rule has turned the camera back, and the pilot has not moved it since. */
    public static final int FLAG_LOOKING_BACK = 16;
    /** The pilot moved the camera since the last change of direction: the reversing rule leaves it alone until the next. */
    public static final int FLAG_PILOT_HOLDS = 32;
    /** The mount turns far enough for LOOK BACK (its yaw limits reach {@link #LOOK_BACK_MIN_DEG}). */
    public static final int FLAG_LOOK_BACK_OK = 64;
    /**
     * The gimbal's report goes on but says nothing new: its angles and rates stood exactly still for 5 s, or the
     * Pixhawk said "Mount: not healthy" - a dead gimbal's look (ROVER_STATE's FLAG_GIMBAL is then off).
     */
    public static final int FLAG_GIMBAL_FROZEN = 128;

    // the entry's second flags byte
    /** The camera said its card slot is empty ("Siyi: recording NO CARD!"); cleared when it records. */
    public static final int FLAG2_NO_CARD = 1;
    /** The camera said it lost data while recording ("DATA LOSS!"); cleared when it records again. */
    public static final int FLAG2_DATA_LOSS = 2;

    /** A mount whose yaw reaches this far either way can look back (180 is then as far as it turns). */
    public static final int LOOK_BACK_MIN_DEG = 120;

    /** No answer yet ({@link State#photoResult}, {@link State#recordResult}). */
    public static final int RESULT_NONE = 0xFF;
    /** Not sent: the Pi's lock is on, or no Pixhawk. */
    public static final int RESULT_NOT_SENT = 0xFE;
    /** Sent, no COMMAND_ACK within a second. */
    public static final int RESULT_NO_ANSWER = 0xFD;
    /** {@link State#recordS}, {@link State#images}: not known. */
    public static final int UNKNOWN = 0xFFFF;

    /** The entry's content. */
    public static final class State {
        public int flags, flags2;
        /** Seconds since the camera first said it records (its own report, to a second); {@link #UNKNOWN} while it does not. */
        public int recordS = UNKNOWN;
        /** Photos the Pixhawk accepted since the Pi started, less those the camera said failed; {@link #UNKNOWN}: none yet. */
        public int images = UNKNOWN;
        /** The last photo command's MAV_RESULT, or {@link #RESULT_NONE} / {@link #RESULT_NOT_SENT} / {@link #RESULT_NO_ANSWER}. */
        public int photoResult = RESULT_NONE;
        /** Counts every photo answer (mod 256): a new one is a new answer even when it says the same. */
        public int photoAnswers;
        /** The last record start / stop command's MAV_RESULT, as photoResult. */
        public int recordResult = RESULT_NONE;
        public int recordAnswers;
        /** How far the mount turns right / left, degrees (MNT1_YAW_MAX / -MNT1_YAW_MIN); 0 = not known. */
        public int yawReachDeg;

        public boolean has(int flag) {
            return (flags & flag) != 0;
        }

        public boolean has2(int flag) {
            return (flags2 & flag) != 0;
        }

        public static final int SIZE = 12;

        public byte[] encode() {
            ByteBuffer b = ByteBuffer.allocate(SIZE);
            b.put((byte) flags).put((byte) flags2);
            b.putShort((short) recordS).putShort((short) images);
            b.put((byte) photoResult).put((byte) photoAnswers).put((byte) recordResult).put((byte) recordAnswers);
            b.put((byte) Math.max(0, Math.min(180, yawReachDeg))).put((byte) 0);
            return b.array();
        }

        /** Null when there is no entry or it is too short; a later, longer entry is read by its first {@link #SIZE} bytes. */
        public static State decode(byte[] p) {
            if (p == null || p.length < SIZE) return null;
            ByteBuffer b = ByteBuffer.wrap(p);
            State s = new State();
            s.flags = b.get() & 0xFF;
            s.flags2 = b.get() & 0xFF;
            s.recordS = b.getShort() & 0xFFFF;
            s.images = b.getShort() & 0xFFFF;
            s.photoResult = b.get() & 0xFF;
            s.photoAnswers = b.get() & 0xFF;
            s.recordResult = b.get() & 0xFF;
            s.recordAnswers = b.get() & 0xFF;
            s.yawReachDeg = b.get() & 0xFF;
            return s;
        }

        public static State of(RoverWire.State rover) {
            return rover == null ? null : decode(rover.extra(EXTRA_ID));
        }
    }

    // ------------------------------------------------------------------ ROVER_CAM (0x4B): the camera card's files
    //
    // [VERSION][kind][...]. The PC asks for a page of the card's list, then a file piece by piece; the Pi fetches from
    // the camera's web server (docs/rover/CAMERA.md "The camera's files over the network") and answers. Unnumbered: the
    // PC asks again what did not come. Only the rover-aware pilot's session is answered.

    public static final int KIND_LIST_ASK = 1, KIND_LIST = 2, KIND_FETCH_ASK = 3, KIND_DATA = 4;
    /** The camera's media_type: pictures, videos. */
    public static final int MEDIA_PHOTO = 0, MEDIA_VIDEO = 1;
    /** Answers: done; being fetched from the camera (ask again); no such file; too big for the Pi to hold; the camera's
     *  server failed or said no; no camera address on the Pi; a bad ask. */
    public static final int FILE_OK = 0, FILE_LOADING = 1, FILE_NOT_FOUND = 2, FILE_TOO_BIG = 3, FILE_CAMERA_FAILED = 4,
            FILE_NO_CAMERA = 5, FILE_BAD = 6;
    /** Bytes per piece of a file; names per list page; pieces per ask; the biggest file the Pi fetches (in memory). */
    public static final int CHUNK = 1000, LIST_MAX = 20, FETCH_WANT_MAX = 32, FILE_MAX_BYTES = 64 << 20;
    /** A name on the wire is cut to this many bytes. */
    public static final int NAME_MAX = 80;
    /** Total not known. */
    public static final int TOTAL_UNKNOWN = 0xFFFF;

    /** The kind of a ROVER_CAM payload, or -1. */
    public static int kind(byte[] p, int off, int len) {
        if (p == null || off < 0 || len < 2 || off + len > p.length || (p[off] & 0xFF) < 1) return -1;
        return p[off + 1] & 0xFF;
    }

    /** PC to Pi: a page of the card's list. */
    public record ListAsk(int req, int media, int start, int count) {
        public byte[] encode() {
            return ByteBuffer.allocate(8).put((byte) RoverWire.VERSION).put((byte) KIND_LIST_ASK).putShort((short) req)
                    .put((byte) media).putShort((short) start).put((byte) Math.max(1, Math.min(LIST_MAX, count))).array();
        }

        public static ListAsk decode(byte[] p, int off, int len) {
            if (kind(p, off, len) != KIND_LIST_ASK || len < 8) return null;
            ByteBuffer b = ByteBuffer.wrap(p, off + 2, len - 2);
            return new ListAsk(b.getShort() & 0xFFFF, b.get() & 0xFF, b.getShort() & 0xFFFF, Math.min(LIST_MAX, b.get() & 0xFF));
        }
    }

    /** Pi to PC: the page, its files' names in the card's order (index = start + position). */
    public record ListReply(int req, int result, int media, int total, int start, java.util.List<String> names) {
        public byte[] encode() {
            ByteBuffer b = ByteBuffer.allocate(10 + LIST_MAX * (1 + NAME_MAX));
            b.put((byte) RoverWire.VERSION).put((byte) KIND_LIST).putShort((short) req).put((byte) result).put((byte) media)
                    .putShort((short) total).putShort((short) start);
            int n = names == null ? 0 : Math.min(LIST_MAX, names.size());
            b.put((byte) n);
            for (int i = 0; i < n; i++) {
                byte[] t = cut(names.get(i));
                b.put((byte) t.length).put(t);
            }
            byte[] out = new byte[b.position()];
            b.flip();
            b.get(out);
            return out;
        }

        public static ListReply decode(byte[] p, int off, int len) {
            if (kind(p, off, len) != KIND_LIST || len < 11) return null;
            ByteBuffer b = ByteBuffer.wrap(p, off + 2, len - 2);
            int req = b.getShort() & 0xFFFF, result = b.get() & 0xFF, media = b.get() & 0xFF, total = b.getShort() & 0xFFFF,
                    start = b.getShort() & 0xFFFF, n = b.get() & 0xFF;
            java.util.List<String> names = new java.util.ArrayList<>();
            for (int i = 0; i < n && b.remaining() >= 1; i++) {
                int l = b.get() & 0xFF;
                if (l > b.remaining()) return null;
                byte[] t = new byte[l];
                b.get(t);
                names.add(new String(t, java.nio.charset.StandardCharsets.UTF_8));
            }
            return new ListReply(req, result, media, total, start, names);
        }
    }

    /** PC to Pi: pieces of a file from offset, want of them (each {@link #CHUNK}, the last shorter). */
    public record FetchAsk(int req, int media, int index, long offset, int want) {
        public byte[] encode() {
            return ByteBuffer.allocate(12).put((byte) RoverWire.VERSION).put((byte) KIND_FETCH_ASK).putShort((short) req)
                    .put((byte) media).putShort((short) index).putInt((int) offset).put((byte) Math.max(1, Math.min(FETCH_WANT_MAX, want))).array();
        }

        public static FetchAsk decode(byte[] p, int off, int len) {
            if (kind(p, off, len) != KIND_FETCH_ASK || len < 12) return null;
            ByteBuffer b = ByteBuffer.wrap(p, off + 2, len - 2);
            return new FetchAsk(b.getShort() & 0xFFFF, b.get() & 0xFF, b.getShort() & 0xFFFF, b.getInt() & 0xFFFFFFFFL,
                    Math.min(FETCH_WANT_MAX, b.get() & 0xFF));
        }
    }

    /** Pi to PC: one piece (result OK), or why none (LOADING: ask again soon). size: the whole file's, 0 while not known. */
    public record Data(int req, int result, int media, int index, long size, long offset, byte[] bytes) {
        public byte[] encode() {
            byte[] d = bytes == null ? new byte[0] : bytes;
            return ByteBuffer.allocate(17 + d.length).put((byte) RoverWire.VERSION).put((byte) KIND_DATA).putShort((short) req)
                    .put((byte) result).put((byte) media).putShort((short) index).putInt((int) size).putInt((int) offset)
                    .put((byte) 0).put(d).array();
        }

        public static Data decode(byte[] p, int off, int len) {
            if (kind(p, off, len) != KIND_DATA || len < 17) return null;
            ByteBuffer b = ByteBuffer.wrap(p, off + 2, len - 2);
            int req = b.getShort() & 0xFFFF, result = b.get() & 0xFF, media = b.get() & 0xFF, index = b.getShort() & 0xFFFF;
            long size = b.getInt() & 0xFFFFFFFFL, offset = b.getInt() & 0xFFFFFFFFL;
            b.get();
            byte[] d = new byte[b.remaining()];
            b.get(d);
            return new Data(req, result, media, index, size, offset, d);
        }
    }

    private static byte[] cut(String s) {
        byte[] t = (s == null ? "" : s).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        return t.length <= NAME_MAX ? t : java.util.Arrays.copyOf(t, NAME_MAX);
    }
}
