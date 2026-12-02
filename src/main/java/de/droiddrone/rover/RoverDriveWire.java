package de.droiddrone.rover;

import java.nio.ByteBuffer;

/**
 * The driving part of the rover's state and settings, shared by the Pi program (which owns the truth) and the PC
 * (which shows it): the two speed limits and what the rover does when the PC's link is lost. Rides in ROVER_STATE's
 * extras as entry {@link #EXTRA_ID}; set with ROVER_SET.
 *
 * <p>Plain Java, no AWT.
 */
public final class RoverDriveWire {
    private RoverDriveWire() {}

    public static final int EXTRA_ID = 1;

    // ------------------------------------------------------------------ ROVER_SET items
    /** The pilot's speed limit while driving by hand, km/h times ten (0 = none). Kept on the Pi over a restart. */
    public static final int SET_SPEED_LIMIT_HAND = 17;
    /** The speed limit while the rover drives itself, km/h times ten, {@link #AUTO_LIMIT_MIN_X10}..{@link #AUTO_LIMIT_MAX_X10}. Kept. */
    public static final int SET_SPEED_LIMIT_AUTO = 18;
    /**
     * Link lost: seconds the rover holds before it drives back along its own track, 5..3600; {@link #WAIT_NEVER} =
     * it holds and never drives back. Kept on the Pi over a restart.
     */
    public static final int SET_LINKLOSS_WAIT = 80;
    /** 1 = the route running NOW goes on when the link is lost; ends with that route or any mode change. Never kept. */
    public static final int SET_CONTINUE_WITHOUT_LINK = 81;

    public static final int WAIT_NEVER = 0xFFFF;
    /** Until the pilot switches driving back on for a rover, it only holds (as the first test build did). */
    public static final int DEFAULT_WAIT = WAIT_NEVER;
    /** What the PC offers when the pilot switches driving back on. */
    public static final int OFFERED_WAIT_S = 30;
    public static final int DEFAULT_HAND_LIMIT_X10 = 100, DEFAULT_AUTO_LIMIT_X10 = 60;
    public static final int AUTO_LIMIT_MIN_X10 = 10, AUTO_LIMIT_MAX_X10 = 250;

    // ------------------------------------------------------------------ what the rover is doing about a lost link
    /** The link is there, or the rover is disarmed. */
    public static final int PHASE_NONE = 0;
    /** Stopped in HOLD, counting down to the drive back. */
    public static final int PHASE_WAITING = 1;
    /** Driving back along its own track (or straight home when it has no track). */
    public static final int PHASE_DRIVING_BACK = 2;
    /** Stopped in HOLD and staying: driving back is off, or it cannot (no GPS, a diff or the gear not at an end). */
    public static final int PHASE_HOLDING = 3;
    /** Its route goes on without the link, as the pilot ticked. */
    public static final int PHASE_CONTINUING = 4;
    /** It drove back and stands at the end. */
    public static final int PHASE_BACK = 5;

    public static final int FLAG_CONTINUE_WITHOUT_LINK = 1;
    /** The hand limit is easing the throttle off right now. */
    public static final int FLAG_GOVERNOR = 2;
    /** The rover has a position good enough to drive itself. */
    public static final int FLAG_POSITION_OK = 4;
    /** Both diffs and the gear are at an end: it may drive itself. */
    public static final int FLAG_OUTPUTS_OK = 8;

    /** The entry's content. */
    public static final class State {
        public int phase;
        public int flags;
        /** The setting: seconds, or {@link #WAIT_NEVER}. */
        public int waitS = DEFAULT_WAIT;
        /** Seconds left of the wait while {@link #PHASE_WAITING}, else 0. */
        public int leftS;
        public int handLimitX10 = DEFAULT_HAND_LIMIT_X10, autoLimitX10 = DEFAULT_AUTO_LIMIT_X10;

        public boolean has(int flag) { return (flags & flag) != 0; }

        public byte[] encode() {
            ByteBuffer b = ByteBuffer.allocate(10);
            b.put((byte) phase).put((byte) flags).putShort((short) waitS).putShort((short) leftS);
            b.putShort((short) handLimitX10).putShort((short) autoLimitX10);
            return b.array();
        }

        /** Null when there is no entry or it is too short; later, longer entries are read by their first ten bytes. */
        public static State decode(byte[] p) {
            if (p == null || p.length < 10) return null;
            ByteBuffer b = ByteBuffer.wrap(p);
            State s = new State();
            s.phase = b.get() & 0xFF;
            s.flags = b.get() & 0xFF;
            s.waitS = b.getShort() & 0xFFFF;
            s.leftS = b.getShort() & 0xFFFF;
            s.handLimitX10 = b.getShort() & 0xFFFF;
            s.autoLimitX10 = b.getShort() & 0xFFFF;
            return s;
        }

        public static State of(RoverWire.State rover) {
            return rover == null ? null : decode(rover.extra(EXTRA_ID));
        }
    }
}
