package de.droiddrone.rover;

import java.nio.ByteBuffer;

/**
 * The camera part of the rover's state and settings, shared by the Pi program (package rover.pi.cam, which owns the
 * truth) and the PC (package pc.rover.cam, which shows it): LOOK BACK while reversing, the autofocus's answer, how far
 * the mount turns, the gimbal's health. Rides in ROVER_STATE's extras as entry {@link #EXTRA_ID}; set with ROVER_SET
 * items 96-111 (docs/rover/CAMERA.md).
 * <p>Round 6 (the pilot: "make the recording button and photo button the same for rover as it is on drones"): no photo
 * and no recording on the camera's own card any more - the PC records the picture and takes stills as for a drone. The
 * Pi answers items 96 - 98 as unknown; the entry's bytes 1 - 9 that carried them are kept, written as "none", so an
 * older PC reads "nothing".
 *
 * <p>Plain Java, no AWT.
 */
public final class RoverCamWire {
    private RoverCamWire() {}

    public static final int EXTRA_ID = 16;

    // ------------------------------------------------------------------ ROVER_SET items (96-111)
    /**
     * Round 6: no longer taken by the Pi (answered as an unknown item): there is no photo on the camera's card.
     * @deprecated named only by builder G's PadCameraButtonsTest (which checks the pad sends none) and L's tests of the
     * Pi's "unknown"
     */
    @Deprecated
    public static final int SET_PHOTO = 96;
    /**
     * Round 6: no longer taken by the Pi (answered as an unknown item): there is no recording on the camera's card.
     * @deprecated named only by builder G's PadCameraButtonsTest (which checks the pad sends none) and L's tests of the
     * Pi's "unknown"
     */
    @Deprecated
    public static final int SET_RECORD = 97;
    /**
     * Round 6: no longer taken by the Pi (answered as an unknown item): the app's own "Record video" covers a rover.
     * @deprecated named only while builder I's rover settings window still has REC WHEN ARMED; goes then
     */
    @Deprecated
    public static final int SET_RECORD_WHEN_ARMED = 98;
    /**
     * 1 = the camera looks back while the rover reverses (the default), 0 = not. Kept on the Pi over a restart. Needs a
     * mount that turns far enough ({@link #FLAG_LOOK_BACK_OK}).
     */
    public static final int SET_BACK_WHEN_REVERSING = 100;
    /**
     * Autofocus at the picture's centre (any value; round 5, the pad's right-stick click): MAV_CMD_SET_CAMERA_FOCUS with
     * FOCUS_TYPE_AUTO. It moves nothing but the camera's lens.
     */
    public static final int SET_FOCUS = 101;
    // 99 stays free: RoverPiPacketTest sends it as the item nobody knows

    // ------------------------------------------------------------------ the entry's flags
    // 1 and 2 (the camera's recording, reported) are no longer set (round 6)
    /**
     * Round 6: never set any more.
     * @deprecated named only while builder I's rover settings window still has REC WHEN ARMED; goes then
     */
    @Deprecated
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
     * The Pixhawk said "Mount: not healthy" (ROVER_STATE's FLAG_GIMBAL is then off). Round 6: angles that stand still
     * no longer count - a gimbal not moved is not a dead one (the pilot: the arrow "must always be there").
     */
    public static final int FLAG_GIMBAL_FROZEN = 128;

    /** A mount whose yaw reaches this far either way can look back (180 is then as far as it turns). */
    public static final int LOOK_BACK_MIN_DEG = 120;

    /** No answer yet ({@link State#focusResult}). */
    public static final int RESULT_NONE = 0xFF;
    /** Not sent: no Pixhawk, or the Pi's way to it refused it. */
    public static final int RESULT_NOT_SENT = 0xFE;
    /** Sent, no COMMAND_ACK within the ack time. */
    public static final int RESULT_NO_ANSWER = 0xFD;
    /** The reserved two-byte fields' "not known" (bytes 2 - 5). */
    static final int UNKNOWN = 0xFFFF;

    /** The entry's content. */
    public static final class State {
        public int flags;
        /** How far the mount turns right / left, degrees (MNT1_YAW_MAX / -MNT1_YAW_MIN); 0 = not known. */
        public int yawReachDeg;
        /**
         * The last autofocus command's MAV_RESULT, or {@link #RESULT_NONE} / {@link #RESULT_NOT_SENT} /
         * {@link #RESULT_NO_ANSWER}; and a count of its answers (mod 256: a new one is new even when it says the same).
         */
        public int focusResult = RESULT_NONE;
        public int focusAnswers;

        public boolean has(int flag) {
            return (flags & flag) != 0;
        }

        public static final int SIZE = 12;
        /** Round 5: the focus answer after the first twelve bytes (an older entry reads as "no answer"). */
        public static final int SIZE_FOCUS = 14;

        public byte[] encode() {
            ByteBuffer b = ByteBuffer.allocate(SIZE_FOCUS);
            b.put((byte) flags).put((byte) 0); // bytes 1 - 9: round 6, the card's recording and photo, "none"
            b.putShort((short) UNKNOWN).putShort((short) UNKNOWN);
            b.put((byte) RESULT_NONE).put((byte) 0).put((byte) RESULT_NONE).put((byte) 0);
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
            b.position(10); // bytes 1 - 9: reserved (round 6)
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
