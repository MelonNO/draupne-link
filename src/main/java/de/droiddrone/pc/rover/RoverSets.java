package de.droiddrone.pc.rover;

import de.droiddrone.rover.RoverWire;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.Consumer;

/**
 * ROVER_SET requests, one in flight at a time (ROVER_STATE names only the last one it took): each sent at once, again
 * every {@link #REPEAT_MS} until ROVER_STATE's lastSetSeq names it, given up after {@link #GIVE_UP_MS}. A later request
 * waits its turn; a later one for the same thing replaces one still waiting. The answer (or "no answer") is kept for the
 * screen. Thread-safe: the joystick thread, the window and the link's receiver all call in.
 */
public final class RoverSets {
    public static final long REPEAT_MS = 200;
    public static final long GIVE_UP_MS = 2000;
    /** After "working" the rover's final answer is waited for this long, then the next request goes. */
    public static final long WORKING_MAX_MS = 5000;
    static final int QUEUE_MAX = 6;
    /** Not one of RoverWire's results: nothing came back in time. */
    public static final int RESULT_NO_ANSWER = -1;

    /** The newest answer: to which request, what it said, and when (clock ms). */
    public record Outcome(int seq, int item, int value, int result, long at) {
        public boolean ok() {
            return result == RoverWire.RESULT_DONE;
        }
    }

    private record Waiting(int item, int value) {}

    private final Consumer<byte[]> send;
    private final Deque<Waiting> queue = new ArrayDeque<>();
    /** A8: where the sequence numbers come from - the link's one increasing source in the app. */
    private final java.util.function.IntSupplier seqSource;
    /** The request in flight (null: none), when it first went out and last went out, and "working" seen. */
    private RoverWire.Set current;
    private long firstAt, lastAt, workingAt = -1;
    private volatile Outcome outcome;

    /** @param send sends one ROVER_SET payload (false/lost is fine: it is sent again) */
    public RoverSets(Consumer<byte[]> send, int firstSeq) {
        this(send, counter(firstSeq));
    }

    /** @param seqSource the next sequence number each call (16 bits used, 0 skipped) */
    public RoverSets(Consumer<byte[]> send, java.util.function.IntSupplier seqSource) {
        this.send = send;
        this.seqSource = seqSource;
    }

    /** An increasing 16-bit counter from first, never 0 (what a session uses without the link's own source). */
    public static java.util.function.IntSupplier counter(int first) {
        int[] next = {first & 0xFFFF};
        return () -> {
            synchronized (next) {
                int seq = next[0] & 0xFFFF;
                if (seq == 0) seq = 1;
                next[0] = seq + 1;
                return seq;
            }
        };
    }

    /** A random first number, never 0 (a rover that took nothing yet says 0): a new session never looks answered by an old one. */
    public static int randomSeq() {
        return 1 + java.util.concurrent.ThreadLocalRandom.current().nextInt(0xFFFE);
    }

    /** Asks for item = value; sent now if nothing is in flight. */
    public synchronized void request(int item, int value, long now) {
        if (current != null) {
            queue.removeIf(w -> w.item == item);
            if (queue.size() >= QUEUE_MAX) queue.pollFirst();
            queue.addLast(new Waiting(item, value));
            return;
        }
        start(item, value, now);
    }

    /**
     * Asks for item = value ahead of everything (DISARM): sent now; a request in flight goes back to wait first in line
     * (sent again with a new number after this one - every item sets an absolute value, so twice is the same). Round 11
     * (G1): but GO HERE's arming (SET_ARM_TO_DRIVE) is one approval's, once - it is dropped, never sent again later.
     */
    public synchronized void requestFirst(int item, int value, long now) {
        queue.removeIf(w -> w.item == item);
        RoverWire.Set c = current;
        if (c != null && c.item != item && c.item != RoverWire.SET_ARM_TO_DRIVE) {
            queue.addFirst(new Waiting(c.item, c.value));
            while (queue.size() > QUEUE_MAX) queue.pollLast();
        }
        start(item, value, now);
    }

    private void start(int item, int value, long now) {
        int seq = seqSource.getAsInt() & 0xFFFF;
        if (seq == 0) seq = seqSource.getAsInt() & 0xFFFF;
        current = new RoverWire.Set(seq, item, value);
        firstAt = now;
        lastAt = now;
        workingAt = -1;
        send.accept(current.encode());
    }

    /** Sends again, gives up and starts the next as their time comes. Call often (each tick, each state). */
    public synchronized void poll(long now) {
        RoverWire.Set c = current;
        if (c == null) return;
        if (workingAt >= 0) {
            if (now - workingAt >= WORKING_MAX_MS) finish(new Outcome(c.seq, c.item, c.value, RoverWire.RESULT_WORKING, now), now);
            return;
        }
        if (now - firstAt >= GIVE_UP_MS) {
            finish(new Outcome(c.seq, c.item, c.value, RESULT_NO_ANSWER, now), now);
            return;
        }
        if (now - lastAt >= REPEAT_MS) {
            lastAt = now;
            send.accept(c.encode());
        }
    }

    /** The rover's state came: if it names the request in flight, that is answered. */
    public synchronized void onState(RoverWire.State s, long now) {
        RoverWire.Set c = current;
        if (s == null || c == null || (s.lastSetSeq & 0xFFFF) != c.seq) {
            poll(now);
            return;
        }
        if (s.lastSetResult == RoverWire.RESULT_WORKING || s.lastSetResult == RoverWire.RESULT_NONE) {
            // taken, not finished: no more repeats; the final answer comes in a later state
            if (workingAt < 0) workingAt = now;
            outcome = new Outcome(c.seq, c.item, c.value, RoverWire.RESULT_WORKING, now);
            poll(now);
            return;
        }
        finish(new Outcome(c.seq, c.item, c.value, s.lastSetResult, now), now);
    }

    private void finish(Outcome o, long now) {
        outcome = o;
        current = null;
        workingAt = -1;
        Waiting w = queue.pollFirst();
        if (w != null) start(w.item, w.value, now);
    }

    /** The newest answer (null: none yet). */
    public Outcome outcome() {
        return outcome;
    }

    /** The request in flight now (null: none). */
    public synchronized RoverWire.Set inFlight() {
        return current;
    }

    /** This item is asked for and not finally answered yet (in flight, working, or waiting its turn). */
    public synchronized boolean pending(int item) {
        if (current != null && current.item == item) return true;
        for (Waiting w : queue) if (w.item == item) return true;
        return false;
    }

    /**
     * A9: the link lost - everything asked dropped but DISARM (in flight or waiting), so nothing old goes out when it
     * comes back; a DISARM still goes until answered.
     */
    public synchronized void clearExceptDisarm() {
        queue.removeIf(w -> w.item != RoverWire.SET_DISARM);
        if (current != null && current.item != RoverWire.SET_DISARM) {
            current = null;
            workingAt = -1;
            Waiting w = queue.pollFirst();
            if (w != null) start(w.item, w.value, lastAt);
        }
    }

    /** Everything waiting dropped (the link went): nothing old goes out later. */
    public synchronized void clear() {
        queue.clear();
        current = null;
        workingAt = -1;
    }

    /** Short words for an answer, for the screen ("" for done). */
    public static String text(int result) {
        return switch (result) {
            case RoverWire.RESULT_DONE -> "";
            case RoverWire.RESULT_REFUSED_SPEED -> "Too fast";
            case RoverWire.RESULT_REFUSED_LOCKED -> "Locked";
            case RoverWire.RESULT_NO_FC -> "No Pixhawk";
            case RoverWire.RESULT_DID_NOT_MOVE -> "Did not move";
            case RoverWire.RESULT_REFUSED_ARMED -> "Disarm first";
            case RoverWire.RESULT_UNKNOWN_ITEM -> "Not on this rover";
            case RoverWire.RESULT_REFUSED_MODE -> "Not in this mode";
            case RoverWire.RESULT_BAD_VALUE -> "Out of range";
            case RoverWire.RESULT_WORKING -> "Working";
            case RESULT_NO_ANSWER -> "No answer";
            default -> "Refused";
        };
    }

    /** The thing a request sets, in short words. */
    public static String itemName(int item) {
        return switch (item) {
            case RoverWire.FRONT_DIFF -> "Front diff";
            case RoverWire.REAR_DIFF -> "Rear diff";
            case RoverWire.GEAR -> "Gear";
            case RoverWire.LIGHTS -> "Lights";
            case RoverWire.SET_THROTTLE_LIMIT -> "Limit";
            case RoverWire.SET_LOCK -> "Lock";
            case RoverWire.SET_DISARM -> "Disarm";
            case RoverWire.SET_ARM_TO_DRIVE -> "GO HERE's ARM"; // round 11 (G1)
            case de.droiddrone.rover.RoverDriveWire.SET_SPEED_LIMIT_HAND -> "Hand limit";
            case de.droiddrone.rover.RoverDriveWire.SET_SPEED_LIMIT_AUTO -> "Self limit";
            case de.droiddrone.rover.RoverDriveWire.SET_LINKLOSS_WAIT -> "Drive back";
            case de.droiddrone.rover.RoverDriveWire.SET_CONTINUE_WITHOUT_LINK -> "Without link";
            case de.droiddrone.rover.RoverParkWire.SET_ZONES -> "Zones"; // round 9 (R3)
            case de.droiddrone.rover.RoverParkWire.SET_ZONE_TAKE -> "Zone";
            default -> "Item " + item;
        };
    }
}
