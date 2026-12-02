package de.droiddrone.pc.rover.cam;

import de.droiddrone.pc.rover.RoverLinkPort;
import de.droiddrone.pc.rover.RoverSets;
import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.rover.RoverWire;

import java.util.Locale;
import java.util.function.LongSupplier;

/**
 * The rover camera's buttons, one per connection (the screen's row and the pad's buttons both call in): LOOK BACK as a
 * ROVER_AIM (the Pi's GimbalControl turns as far as the mount turns), the pilot's switches and PHOTO / REC as ROVER_SET
 * items of {@link RoverCamWire}, sent and repeated by the connection's {@link RoverSets}; and the words for what the
 * camera REPORTS (the Pi's camera entry in ROVER_STATE), never for what was asked. Thread-safe; nothing blocks.
 */
public final class RoverCamControl {
    /** A photo's or recording's answer is shown this long. */
    public static final long ANSWER_SHOWN_MS = 4000;

    private final RoverLinkPort port;
    private final RoverSets sets;
    private final LongSupplier clock;
    private int seenPhotoAnswers = -1, seenRecordAnswers = -1;
    private String photoWords, recordWords;
    private long photoWordsAt, recordWordsAt;
    private boolean photoAsked, recordAsked;
    /** The camera entry last seen (for REC by hand without one given). */
    private RoverCamWire.State lastCam;
    /** The newest photo answer for the OSD's flash: when (clock ms; MIN: none), good or not, the count then. */
    private long flashAt = Long.MIN_VALUE / 2;
    private boolean flashGood;
    private int flashCount = RoverCamWire.UNKNOWN;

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
     * REC by hand (round 4: the pad's right-stick click): stops a recording the camera says it makes, else starts one.
     * @param cam the rover's camera entry now (null: the last one seen by {@link #onState})
     */
    public void toggleRecord(RoverCamWire.State cam) {
        RoverCamWire.State c = cam;
        if (c == null) {
            synchronized (this) {
                c = lastCam;
            }
        }
        record(!recording(c));
    }

    /** PHOTO: one photo on the camera's card. */
    public void photo() {
        synchronized (this) {
            photoAsked = true;
        }
        sets.request(RoverCamWire.SET_PHOTO, 1, clock.getAsLong());
    }

    /** REC: start (true) or stop recording on the camera's card. */
    public void record(boolean start) {
        synchronized (this) {
            recordAsked = true;
        }
        sets.request(RoverCamWire.SET_RECORD, start ? 1 : 0, clock.getAsLong());
    }

    /** The switch: look back while reversing. */
    public void backWhenReversing(boolean on) {
        sets.request(RoverCamWire.SET_BACK_WHEN_REVERSING, on ? 1 : 0, clock.getAsLong());
    }

    /** The switch: record from arming to disarming. */
    public void recordWhenArmed(boolean on) {
        sets.request(RoverCamWire.SET_RECORD_WHEN_ARMED, on ? 1 : 0, clock.getAsLong());
    }

    /** One of this part's switches or buttons is on its way to the rover (not answered yet). */
    public boolean pending(int item) {
        return sets.pending(item);
    }

    // ------------------------------------------------------------------ what the camera says

    /**
     * Each window tick with the rover's fresh camera entry: a new photo or recording answer becomes words for a while.
     * Only answers that came after this PC asked are said (another PC's photo is not this pilot's).
     */
    public synchronized void onState(RoverCamWire.State c, long now) {
        if (c == null) return;
        lastCam = c;
        if (seenPhotoAnswers >= 0 && c.photoAnswers != seenPhotoAnswers && photoAsked) {
            photoWords = photoWords(c.photoResult);
            photoWordsAt = now;
            flashAt = now;
            flashGood = c.photoResult == 0;
            flashCount = c.images;
        }
        if (seenRecordAnswers >= 0 && c.recordAnswers != seenRecordAnswers && recordAsked) {
            recordWords = recordAnswerWords(c.recordResult);
            recordWordsAt = now;
        }
        seenPhotoAnswers = c.photoAnswers;
        seenRecordAnswers = c.recordAnswers;
    }

    /** The OSD's PHOTO flash this long after a photo's answer. */
    public static final long PHOTO_FLASH_MS = 2000;

    /** The PHOTO flash: the newest photo answer of this PC's within {@link #PHOTO_FLASH_MS}, else null. */
    public record Flash(boolean good, int count) {}

    public synchronized Flash photoFlash(long now) {
        return now - flashAt <= PHOTO_FLASH_MS ? new Flash(flashGood, flashCount) : null;
    }

    /** The newest photo or recording answer in words while it is new, else null. */
    public synchronized String answer(long now) {
        String p = photoWords != null && now - photoWordsAt <= ANSWER_SHOWN_MS ? photoWords : null;
        String r = recordWords != null && now - recordWordsAt <= ANSWER_SHOWN_MS ? recordWords : null;
        if (p != null && r != null) return photoWordsAt >= recordWordsAt ? p : r;
        return p != null ? p : r;
    }

    /** The answer is bad news (shown red). */
    public static boolean bad(String answer) {
        return answer != null && !answer.equals(PHOTO_TAKEN) && !answer.equals(REC_ASKED);
    }

    public static final String PHOTO_TAKEN = "PHOTO TRIGGERED", REC_ASKED = "REC ASKED";

    /** A photo command's answer: the Pixhawk's ack, or the camera's failure word that came after it. */
    static String photoWords(int result) {
        return switch (result) {
            case 0 -> PHOTO_TAKEN; // the Pixhawk sent the trigger; the camera says only a failure
            case 1 -> "PHOTO: CAMERA BUSY";
            case 3 -> "PHOTO: NO CAMERA ON THE PIXHAWK";
            case 4 -> "PHOTO FAILED";
            case RoverCamWire.RESULT_NOT_SENT -> "PHOTO NOT SENT (LOCKED OR NO PIXHAWK)";
            case RoverCamWire.RESULT_NO_ANSWER -> "PHOTO: NO ANSWER";
            default -> "PHOTO: " + result;
        };
    }

    static String recordAnswerWords(int result) {
        return switch (result) {
            case 0 -> REC_ASKED; // what the camera does then shows in REC's own words
            case 3 -> "REC: NO CAMERA ON THE PIXHAWK";
            case 4 -> "REC FAILED";
            case RoverCamWire.RESULT_NOT_SENT -> "REC NOT SENT (LOCKED OR NO PIXHAWK)";
            case RoverCamWire.RESULT_NO_ANSWER -> "REC: NO ANSWER";
            default -> "REC: " + result;
        };
    }

    /**
     * The recording as the camera reports it: "REC 01:23", "NOT RECORDING", "NO CARD", or "REC ?" while the camera has
     * not said (no report within 3 s: an old Pi, no camera, or a dead one).
     */
    public static String recordingWords(RoverCamWire.State c) {
        if (c == null || !c.has(RoverCamWire.FLAG_REPORTED) || c.has(RoverCamWire.FLAG_GIMBAL_FROZEN)) return "REC ?";
        if (c.has(RoverCamWire.FLAG_RECORDING)) {
            if (c.recordS == RoverCamWire.UNKNOWN) return "REC";
            return String.format(Locale.ROOT, "REC %02d:%02d", c.recordS / 60, c.recordS % 60);
        }
        if (c.has2(RoverCamWire.FLAG2_NO_CARD)) return "NO CARD";
        return "NOT RECORDING";
    }

    /** The camera says it records. */
    public static boolean recording(RoverCamWire.State c) {
        return c != null && c.has(RoverCamWire.FLAG_REPORTED) && c.has(RoverCamWire.FLAG_RECORDING)
                && !c.has(RoverCamWire.FLAG_GIMBAL_FROZEN);
    }
}
