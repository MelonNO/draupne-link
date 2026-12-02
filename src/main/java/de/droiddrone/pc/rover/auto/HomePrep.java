package de.droiddrone.pc.rover.auto;

import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;

import java.util.function.LongSupplier;

/**
 * HOME in the right order (rover round 5, the pilot: "make it possible to change the speed, change if diffs should be
 * open or locked"): the diffs the drive home is to have are set FIRST - only while the rover stands, each asked once of
 * the rover's Pi, then waited for until the rover SAYS it is at that end and has settled - and only then the HOME start
 * goes (RoverAuto.start, judged again then), at the speed asked (never above the self-driving limit). The Pi refuses a
 * diff change while the rover drives itself and a start with a diff not at an end, so this order is the only one that
 * works. What it waits for, and every refusal, in plain words. Nothing is sent again by itself; CANCEL stops the wait.
 * Thread-safe: the window's thread and its timer.
 */
public final class HomePrep {
    /** A diff not at the end asked this long after it was asked: given up, said. */
    public static final long DIFF_WAIT_MS = 10_000;

    public enum Phase { IDLE, DIFFS, STARTED, FAILED }

    private final RoverAuto auto;
    private final AutoPort port;
    private final LongSupplier clock;
    private Phase phase = Phase.IDLE;
    private RoverAuto.Plan plan;
    private boolean frontLocked, rearLocked;
    private long since;
    private String words = "";

    public HomePrep(RoverAuto auto, AutoPort port, LongSupplier clock) {
        this.auto = auto;
        this.port = port;
        this.clock = clock;
    }

    /**
     * The box's GO: the diffs asked (those not at the end wanted already), then - in {@link #tick} - the start once both
     * are there. Null: under way (watch {@link #words}); else why not, in plain words (nothing sent).
     */
    public synchronized String begin(RoverAuto.Plan p, boolean frontLocked, boolean rearLocked) {
        if (p == null) return "Nothing to start";
        if (p.refusal() != null) return p.refusal();
        if (phase == Phase.DIFFS) return "Still setting the diffs";
        RoverWire.State s = port.state();
        if (s == null) return "No word from the rover";
        AutoPort.Fix x = port.fix();
        boolean moving = x != null && x.speedKmh() > RoverRules.AUX_MAX_SPEED_MS * 3.6;
        boolean frontMoves = at(s, RoverWire.FRONT_DIFF) != (frontLocked ? RoverWire.POS_ON : RoverWire.POS_OFF);
        boolean rearMoves = at(s, RoverWire.REAR_DIFF) != (rearLocked ? RoverWire.POS_ON : RoverWire.POS_OFF);
        if ((frontMoves || rearMoves) && moving) return "The diffs change only while the rover stands: stop it first";
        this.plan = p;
        this.frontLocked = frontLocked;
        this.rearLocked = rearLocked;
        since = clock.getAsLong();
        if (frontMoves && !port.set(RoverWire.FRONT_DIFF, frontLocked ? 1 : 0)) return fail("Not sent: no link to the rover");
        if (rearMoves && !port.set(RoverWire.REAR_DIFF, rearLocked ? 1 : 0)) return fail("Not sent: no link to the rover");
        phase = Phase.DIFFS;
        words = waiting(s);
        if (frontMoves || rearMoves) port.log("HOME: the diffs first - " + words + ".");
        return null;
    }

    private String fail(String why) {
        phase = Phase.FAILED;
        words = why;
        return why;
    }

    private static int at(RoverWire.State s, int diff) {
        return s.aux[diff];
    }

    /** "Waiting for: front diff LOCKED" / "... rear diff OPEN" / "both diffs to settle"; "" when both are there. */
    private String waiting(RoverWire.State s) {
        StringBuilder b = new StringBuilder();
        if (at(s, RoverWire.FRONT_DIFF) != (frontLocked ? RoverWire.POS_ON : RoverWire.POS_OFF)) b.append("front diff ").append(frontLocked ? "LOCKED" : "OPEN");
        if (at(s, RoverWire.REAR_DIFF) != (rearLocked ? RoverWire.POS_ON : RoverWire.POS_OFF)) {
            if (b.length() > 0) b.append(", ");
            b.append("rear diff ").append(rearLocked ? "LOCKED" : "OPEN");
        }
        if (b.length() == 0 && s.has(RoverWire.FLAG_THROTTLE_BLOCKED)) b.append("the diffs to settle");
        return b.length() == 0 ? "" : "Waiting for: " + b;
    }

    /** A few times a second: both diffs there and settled - the start; a refusal or the wait too long - said. */
    public void tick() {
        RoverAuto.Plan go;
        synchronized (this) {
            if (phase != Phase.DIFFS) return;
            RoverWire.State s = port.state();
            if (s == null) return;
            for (int d : new int[]{RoverWire.FRONT_DIFF, RoverWire.REAR_DIFF}) {
                String no = port.setRefused(d);
                if (no != null) {
                    fail((d == RoverWire.FRONT_DIFF ? "Front" : "Rear") + " diff refused: " + no);
                    port.log("HOME not started: " + words + ".");
                    return;
                }
            }
            String w = waiting(s);
            if (!w.isEmpty()) {
                words = w;
                if (clock.getAsLong() - since > DIFF_WAIT_MS) {
                    fail(w.replace("Waiting for: ", "Not there in " + DIFF_WAIT_MS / 1000 + " s: "));
                    port.log("HOME not started: " + words + ".");
                }
                return;
            }
            go = plan;
        }
        String why = auto.start(go); // judged again now, at the speed asked
        synchronized (this) {
            if (phase != Phase.DIFFS) return; // cancelled meanwhile
            if (why == null) {
                phase = Phase.STARTED;
                words = "";
            } else {
                fail(why);
            }
        }
    }

    /** CANCEL (or the box closed): no start after this; diffs already moved stay where the rover says they are. */
    public synchronized void cancel() {
        if (phase == Phase.DIFFS) {
            phase = Phase.IDLE;
            words = "";
        }
    }

    public synchronized Phase phase() {
        return phase;
    }

    /** What it waits for, or why it did not start; "" nothing to say. */
    public synchronized String words() {
        return words;
    }

    /** The diffs it asked for (the box shows them). */
    public synchronized boolean[] diffs() {
        return new boolean[]{frontLocked, rearLocked};
    }
}
