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
    /**
     * Autofocus at the picture's centre (any value; round 5, the pad's right-stick click): MAV_CMD_SET_CAMERA_FOCUS with
     * FOCUS_TYPE_AUTO. It moves nothing but the camera's lens; the Pi's lock decides whether it passes.
     */
    public static final int SET_FOCUS = 101;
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
        /** The last autofocus command's MAV_RESULT (as photoResult), and a count of its answers (mod 256). */
        public int focusResult = RESULT_NONE;
        public int focusAnswers;

        public boolean has(int flag) {
            return (flags & flag) != 0;
        }

        public boolean has2(int flag) {
            return (flags2 & flag) != 0;
        }

        public static final int SIZE = 12;
        /** Round 5: the focus answer after the first twelve bytes (an older entry reads as "no answer"). */
        public static final int SIZE_FOCUS = 14;

        public byte[] encode() {
            ByteBuffer b = ByteBuffer.allocate(SIZE_FOCUS);
            b.put((byte) flags).put((byte) flags2);
            b.putShort((short) recordS).putShort((short) images);
            b.put((byte) photoResult).put((byte) photoAnswers).put((byte) recordResult).put((byte) recordAnswers);
            b.put((byte) Math.max(0, Math.min(180, yawReachDeg))).put((byte) 0);
            b.put((byte) focusResult).put((byte) focusAnswers);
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
            if (p.length >= SIZE_FOCUS) {
                b.get();
                s.focusResult = b.get() & 0xFF;
                s.focusAnswers = b.get() & 0xFF;
            }
            return s;
        }

        public static State of(RoverWire.State rover) {
            return rover == null ? null : decode(rover.extra(EXTRA_ID));
        }
    }
}
