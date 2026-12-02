package de.droiddrone.rover.pi.outputs;

import static de.droiddrone.rover.RoverWire.FRONT_DIFF;
import static de.droiddrone.rover.RoverWire.POS_BETWEEN;
import static de.droiddrone.rover.RoverWire.POS_OFF;
import static de.droiddrone.rover.RoverWire.POS_ON;
import static de.droiddrone.rover.RoverWire.REAR_DIFF;

import de.droiddrone.rover.RoverRules;

/**
 * The pilot's rule: no throttle unless both diffs and the gear are at an end, nothing is being switched, and they
 * have had {@link RoverRules#AUX_SETTLE_MS} to travel since the last change. Judged from the Pixhawk's real outputs;
 * no reading, an old reading or an odd one = blocked. Lights never block.
 *
 * <p>"The last change" is the latest of: a diff or the gear reading differently (including the first reading, and
 * the first after the readings were old or missing: it may have moved unseen), a press starting, a press ending
 * (released or cut short), and the first release frame sent with the Pixhawk link up after a press (the Pixhawk holds
 * the last override while frames do not arrive, so the script can flip the output late). Any queued, running or
 * unverified request blocks too.
 *
 * <p>The stick sender asks before every frame and sends neutral throttle ({@link RoverRules#NEUTRAL_US}) when told
 * no ({@link #throttleUs}); the Pi's state sets RoverWire.FLAG_THROTTLE_BLOCKED from the same answer.
 */
public final class ThrottleInterlock {

    /** Why throttle is held, first cause first. Short text for the log and the screen. */
    public enum Reason {
        ALLOWED("free"),
        NO_READING("no output reading yet"),
        STALE("output reading too old"),
        UNKNOWN("output not reported"),
        BETWEEN("not at an end"),
        CHANGING("being switched"),
        SETTLING("settling");

        public final String text;

        Reason(String text) {
            this.text = text;
        }
    }

    /** {@code item} = the RoverWire output concerned, -1 when none; {@code waitMs} = settle time left. */
    public record Verdict(Reason reason, int item, long waitMs) {
        public boolean allowed() {
            return reason == Reason.ALLOWED;
        }

        @Override
        public String toString() {
            String what = item == FRONT_DIFF ? "front diff " : item == REAR_DIFF ? "rear diff " : "";
            return allowed() ? "throttle free" : "throttle held: " + what + reason.text + (waitMs > 0 ? " " + waitMs + " ms" : "");
        }
    }

    /** No throttle unless both DIFFS are at an end (the gear servo is removed: round 4). */
    private static final int[] GUARDED = { FRONT_DIFF, REAR_DIFF };

    private final SwitchedOutputs outputs;

    public ThrottleInterlock(SwitchedOutputs outputs) {
        this.outputs = outputs;
    }

    /**
     * The frame builder's question, once per frame (it also tells the outputs: a press only starts after a "blocked"
     * answer). Everything else - the screen, the log, ROVER_STATE - uses {@link #check}.
     */
    public boolean throttleAllowed(long nowMs) {
        synchronized (outputs) {
            boolean allowed = check(nowMs).allowed();
            outputs.gateAnswer(allowed, nowMs);
            return allowed;
        }
    }

    /** The throttle to send: the stick's value when allowed, else neutral. The frame builder's question, like throttleAllowed. */
    public int throttleUs(int stickUs, long nowMs) {
        return throttleAllowed(nowMs) ? stickUs : RoverRules.NEUTRAL_US;
    }

    public Verdict check(long nowMs) {
        synchronized (outputs) {
            if (!outputs.everRead()) return new Verdict(Reason.NO_READING, -1, 0);
            if (!outputs.fresh(nowMs)) return new Verdict(Reason.STALE, -1, 0);
            for (int item : GUARDED) {
                int pos = outputs.position(item, nowMs);
                if (pos == POS_BETWEEN) return new Verdict(Reason.BETWEEN, item, 0);
                if (pos != POS_OFF && pos != POS_ON) return new Verdict(Reason.UNKNOWN, item, 0);
            }
            if (outputs.busy()) return new Verdict(Reason.CHANGING, outputs.busyItem(), 0);
            if (!outputs.everChanged()) return new Verdict(Reason.NO_READING, -1, 0);
            long since = nowMs - outputs.lastChangeMs();
            if (since < RoverRules.AUX_SETTLE_MS) return new Verdict(Reason.SETTLING, -1, RoverRules.AUX_SETTLE_MS - since);
            return new Verdict(Reason.ALLOWED, -1, 0);
        }
    }
}
