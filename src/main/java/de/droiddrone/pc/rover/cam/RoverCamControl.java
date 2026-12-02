package de.droiddrone.pc.rover.cam;

import de.droiddrone.pc.rover.RoverLinkPort;
import de.droiddrone.pc.rover.RoverSets;
import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.rover.RoverWire;

import java.util.function.LongSupplier;

/**
 * The rover camera's buttons, one per connection (the pad's buttons and the rover settings call in): LOOK FORWARD / BACK
 * as a ROVER_AIM (the Pi's GimbalControl turns as far as the mount turns), the switch and FOCUS as ROVER_SET items of
 * {@link RoverCamWire}, sent and repeated by the connection's {@link RoverSets}; and the words for what the rover
 * ANSWERS (the Pi's camera entry in ROVER_STATE), never for what was asked. Thread-safe; nothing blocks.
 * Round 5 (the pilot): FOCUS on the right-stick click. Round 6 (the pilot: "make the recording button and photo button
 * the same for rover as it is on drones"): no photo and no recording on the camera's card - the app's own STILL and
 * "Record video" serve a rover as a drone.
 */
public final class RoverCamControl {
    /** A refusal is shown this long. */
    public static final long ANSWER_SHOWN_MS = 4000;
    /** FOCUS is on the picture this long after the press (round 5: "a short FOCUS"). */
    public static final long FOCUS_SHOWN_MS = 1500;

    private final RoverLinkPort port;
    private final RoverSets sets;
    private final LongSupplier clock;
    private int seenFocusAnswers = -1;
    private String focusWords;
    private long focusWordsAt;
    private boolean focusAsked;
    /** The last FOCUS press (clock ms; MIN: none, or its refusal came). */
    private long focusAt = Long.MIN_VALUE / 2;

    public RoverCamControl(RoverLinkPort port, RoverSets sets, LongSupplier clock) {
        this.port = port;
        this.sets = sets;
        this.clock = clock;
    }

    /** The camera entry of a ROVER_STATE (null: none - a rover without the camera part, or no state). */
    public static RoverCamWire.State cam(RoverWire.State s) {
        return RoverCamWire.State.of(s);
    }

    // ------------------------------------------------------------------ the pilot's acts

    /**
     * LOOK BACK: one ROVER_AIM with the look-back bit (the Pi turns the camera as far back as the mount turns; it takes
     * a later press as a new one once 300 ms passed without an aim).
     * @return false: not sent (no link, not a rover)
     */
    public boolean lookBack() {
        if (!port.isGroundVehicle()) return false;
        RoverWire.Aim a = new RoverWire.Aim();
        a.lookBack = true;
        return port.send(RoverWire.ROVER_AIM, a.encode());
    }

    /**
     * LOOK FORWARD (round 4: the pad's D-pad UP): one ROVER_AIM with the look-forward bit - the camera back to the nose,
     * level (the Pi takes a later press as a new one once 300 ms passed without an aim).
     * @return false: not sent (no link, not a rover)
     */
    public boolean lookForward() {
        if (!port.isGroundVehicle()) return false;
        RoverWire.Aim a = new RoverWire.Aim();
        a.lookForward = true;
        return port.send(RoverWire.ROVER_AIM, a.encode());
    }

    /**
     * FOCUS (round 5, the pad's right-stick click): the camera focuses automatically at the picture's centre (the Pi's
     * MAV_CMD_SET_CAMERA_FOCUS, FOCUS_TYPE_AUTO). It moves only the lens.
     */
    public void focus() {
        long now = clock.getAsLong();
        synchronized (this) {
            focusAsked = true;
            focusAt = now;
        }
        sets.request(RoverCamWire.SET_FOCUS, 1, now);
    }

    /** The short FOCUS on the picture: within {@link #FOCUS_SHOWN_MS} of the press, unless its refusal came. */
    public synchronized boolean focusing(long now) {
        return now - focusAt <= FOCUS_SHOWN_MS;
    }

    /** The switch: look back while reversing. */
    public void backWhenReversing(boolean on) {
        sets.request(RoverCamWire.SET_BACK_WHEN_REVERSING, on ? 1 : 0, clock.getAsLong());
    }

    /** One of this part's switches or buttons is on its way to the rover (not answered yet). */
    public boolean pending(int item) {
        return sets.pending(item);
    }

    // ---- round 6: gone from the rover; kept only while other builders' lines on rover-int still call them

    /**
     * @deprecated round 6: no photo on the camera's card (the Pi answers "unknown"); builder G's pad table on rover-g
     * no longer calls it - deleted once that is on rover-int
     */
    @Deprecated
    public void photo() {
        sets.request(RoverCamWire.SET_PHOTO, 1, clock.getAsLong());
    }

    /**
     * @deprecated round 6: no recording on the camera's card (the Pi answers "unknown"); builder G's pad table on
     * rover-g no longer calls it - deleted once that is on rover-int
     */
    @Deprecated
    public void toggleRecord(RoverCamWire.State cam) {
        sets.request(RoverCamWire.SET_RECORD, 1, clock.getAsLong());
    }

    /**
     * @deprecated round 6: the app's own "Record video" covers a rover (the Pi answers "unknown"); deleted once builder
     * I's rover settings no longer show REC WHEN ARMED
     */
    @Deprecated
    public void recordWhenArmed(boolean on) {
        sets.request(RoverCamWire.SET_RECORD_WHEN_ARMED, on ? 1 : 0, clock.getAsLong());
    }

    // ------------------------------------------------------------------ what the rover says

    /**
     * Each window tick with the rover's fresh camera entry: a new focus answer that is not "accepted" becomes words for
     * a while. Only answers that came after this PC asked are said (another PC's press is not this pilot's).
     */
    public synchronized void onState(RoverCamWire.State c, long now) {
        if (c == null) return;
        if (seenFocusAnswers >= 0 && c.focusAnswers != seenFocusAnswers && focusAsked) {
            focusWords = c.focusResult == 0 ? null : focusAnswerWords(c.focusResult); // accepted: FOCUS says enough
            focusWordsAt = now;
            if (focusWords != null) focusAt = Long.MIN_VALUE / 2;
        }
        seenFocusAnswers = c.focusAnswers;
    }

    /** The newest refusal in words while it is new, else null. */
    public synchronized String answer(long now) {
        return focusWords != null && now - focusWordsAt <= ANSWER_SHOWN_MS ? focusWords : null;
    }

    /** The answer is bad news (shown red): every answer said is. */
    public static boolean bad(String answer) {
        return answer != null;
    }

    /** A focus command's answer when it is not "accepted" (ArduPilot's SetFocusResult is a MAV_RESULT). */
    static String focusAnswerWords(int result) {
        return switch (result) {
            case 1 -> "FOCUS: CAMERA BUSY";
            case 2, 3 -> "FOCUS: NOT SUPPORTED";
            case 4 -> "FOCUS FAILED";
            case RoverCamWire.RESULT_NOT_SENT -> "FOCUS NOT SENT";
            case RoverCamWire.RESULT_NO_ANSWER -> "FOCUS: NO ANSWER";
            default -> "FOCUS: " + result;
        };
    }
}
