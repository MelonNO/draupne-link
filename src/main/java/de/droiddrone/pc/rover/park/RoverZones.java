package de.droiddrone.pc.rover.park;

import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Round 9 (the pilot: SWEEP - "the user selects how many zones ... and the time in each zone. the user then selects
 * confirm and get a message in the osd ... select zone 1 by pressing A. then procedes to the next zone"): the zones'
 * choosing as this PC sees it. The rover keeps it (its park entry: zone k of n, why the last one ended), so what is
 * shown is always the rover's word - a PC that connects meanwhile sees the same. CONFIRM asks it ({@link #begin}); while
 * the rover asks zone k, A takes it ({@link #take}, never TRACK then); View ({@link #giveUp}), the pad lost, arming or the
 * link lost end it with nothing started, said for {@link #NOTE_MS}; the last zone starts the watch once ({@link #onDone}:
 * the window's own start, as a drone's). Disarmed only. Thread-safe (the joystick thread, the window, the OSD).
 * <p>One per connection (RoverDriving's): {@code new RoverZones(drive::freshState, (i, v) -> drive.sets().request(i, v, now))}.
 */
public final class RoverZones {
    /** The TIME IN EACH ZONE choices, seconds (round 9: 10 s - 5 min), and the one a first sweep takes. */
    public static final int[] TIMES_S = {10, 20, 30, 60, 120, 300};
    public static final int DEFAULT_S = RoverParkWire.DEFAULT_SWEEP_S;
    /** How long the end of a choosing is said. */
    public static final long NOTE_MS = 4000;

    private final Supplier<RoverWire.State> state;
    private final BiConsumer<Integer, Integer> set;
    private final LongSupplier clock;
    private volatile Runnable done = () -> {};

    // under this
    private boolean seen;
    private int round = -1, sentK = -1, sentRound = -1;
    private String myWhy, note;
    private long noteAt;

    /**
     * @param state the rover's newest FRESH state (null: none, or too old - the link lost)
     * @param set   (ROVER_SET item, value) to the rover: RoverSets.request
     */
    public RoverZones(Supplier<RoverWire.State> state, BiConsumer<Integer, Integer> set, LongSupplier clock) {
        this.state = state;
        this.set = set;
        this.clock = clock;
    }

    /** What starts the watch once the last zone is taken (the window's OVERWATCH, without its question). */
    public void onDone(Runnable r) {
        done = r == null ? () -> {} : r;
    }

    /** The park entry now; null without a fresh state or from a Pi without the parked part. */
    private RoverParkWire.Park park(RoverWire.State s) {
        return s == null ? null : RoverParkWire.Park.decode(s.extra(RoverParkWire.EXTRA_PARK));
    }

    /**
     * CONFIRM: n zones (1..8) of s seconds each ({@link RoverParkWire#MIN_ZONE_S}..{@link RoverParkWire#MAX_ZONE_S}).
     * @param padThere the pad is there (A takes each zone: nothing else has an A)
     * @return null: asked; else why not, in capitals for the place it was pressed
     */
    public synchronized String begin(int n, int seconds, boolean padThere) {
        if (n < 1 || n > RoverParkWire.MAX_VIEWS) throw new IllegalArgumentException("zones: " + n);
        if (seconds < RoverParkWire.MIN_ZONE_S || seconds > RoverParkWire.MAX_ZONE_S) throw new IllegalArgumentException("seconds: " + seconds);
        RoverWire.State s = state.get();
        if (s == null) return "NO ROVER";
        if (s.has(RoverWire.FLAG_ARMED)) return "DISARM FIRST";
        if (park(s) == null) return "UPDATE THE ROVER";
        if (!padThere) return "NEEDS THE PAD: A TAKES EACH ZONE";
        myWhy = null;
        note = null;
        set.accept(RoverParkWire.SET_ZONES, RoverParkWire.zonesValue(n, seconds));
        return null;
    }

    /** The rover asks a zone now (fresh, disarmed): A is this, not TRACK. */
    public boolean takesA() {
        RoverWire.State s = state.get();
        RoverParkWire.Park p = park(s);
        return p != null && p.choosingZones() && !s.has(RoverWire.FLAG_ARMED);
    }

    /** A: the camera's aim and zoom now is the zone the rover asks. @return true if asked (false: none asked, or asked already) */
    public synchronized boolean take() {
        RoverWire.State s = state.get();
        RoverParkWire.Park p = park(s);
        if (p == null || !p.choosingZones() || s.has(RoverWire.FLAG_ARMED)) return false;
        int k = p.choosing() - 1;
        if (k == sentK && p.round() == sentRound) return false; // a bounce, or the rover has not answered yet
        sentK = k;
        sentRound = p.round();
        set.accept(RoverParkWire.SET_ZONE_TAKE, k);
        return true;
    }

    /**
     * Ends the choosing, nothing started: "VIEW" (its tap) or the words to say ("PAD LOST").
     * @return true if asked of the rover (false: no zones being chosen)
     */
    public synchronized boolean giveUp(String why) {
        RoverParkWire.Park p = park(state.get());
        if (p == null || !p.choosingZones()) return false;
        myWhy = "VIEW".equals(why) ? "ZONES CANCELLED" : why;
        set.accept(RoverParkWire.SET_ZONES, 0);
        return true;
    }

    /** Each poll (the joystick thread): the pad gone ends it; the rover's end of a choosing seen here is said (and DONE starts the watch). */
    public void tick(boolean padPresent) {
        Runnable start = null;
        synchronized (this) {
            RoverWire.State s = state.get();
            RoverParkWire.Park p = park(s);
            if (p == null) return; // no word (the link lost): the rover ends it by itself after 3 s; said when it is back
            if (p.choosingZones()) {
                if (!seen || p.round() != round) {
                    seen = true;
                    round = p.round();
                    myWhy = null; // a new choosing: nothing said of it yet, the last one's end no longer
                    note = null;
                }
                if (!padPresent && !s.has(RoverWire.FLAG_ARMED) && myWhy == null) {
                    myWhy = "PAD LOST";
                    set.accept(RoverParkWire.SET_ZONES, 0);
                }
                return;
            }
            if (!seen || p.round() != round || p.ended() == RoverParkWire.ENDED_NONE) return;
            seen = false;
            sentK = -1;
            note = switch (p.ended()) {
                case RoverParkWire.ENDED_DONE -> "ZONES SET - WATCH STARTS";
                case RoverParkWire.ENDED_ARMED -> "ARMED - NOTHING STARTED";
                case RoverParkWire.ENDED_LINK -> "LINK LOST - NOTHING STARTED";
                default -> (myWhy != null ? myWhy : "ZONES CANCELLED") + " - NOTHING STARTED";
            };
            noteAt = clock.getAsLong();
            myWhy = null;
            if (p.ended() == RoverParkWire.ENDED_DONE) start = done;
        }
        if (start != null) start.run();
    }

    /** The OSD's lines now: the zone asked and how to cancel, or the end's words for a few seconds; none else. */
    public synchronized List<String> lines() {
        RoverWire.State s = state.get();
        RoverParkWire.Park p = park(s);
        if (p != null && p.choosingZones() && !s.has(RoverWire.FLAG_ARMED))
            return List.of(zoneLine(p.choosing(), p.zonesAsked()), "VIEW CANCELS");
        String n = note;
        return n != null && clock.getAsLong() - noteAt < NOTE_MS ? List.of(n) : List.of();
    }

    /** "ZONE 2 OF 4 - AIM, PRESS A" (the pilot's words). */
    public static String zoneLine(int k, int n) {
        return "ZONE " + k + " OF " + n + " - AIM, PRESS A";
    }
}
