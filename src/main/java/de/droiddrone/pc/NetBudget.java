package de.droiddrone.pc;

import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/**
 * The background network's share while a drone here may fly (2026-11-24, the pilot: "is it not better to slow it down
 * instead of stopping entirely"). Since 1.0.49 everything in the background stopped while {@link PossiblyFlying} held;
 * with fleets that is nearly always (unpiloted drones hold armed, STANDBY leaves armed drones), and the map went stale
 * and DISPATCH's terrain starved. Now map tiles, height tiles and height lookups go on, slowly, under this one budget
 * for the whole PC; heavier things (area downloads, overwatch clips and previews, the phone's update, OpenCelliD and
 * airspace downloads) still wait for the landing as before.
 * <p>
 * The numbers: {@link #BYTES_PER_S} 32 KB/s (about 0.26 Mbit/s) on average with bursts of {@link #BURST_BYTES} - a
 * drone's picture is 2 to 4 Mbit/s, so the background takes a tenth of that or less, and the sticks (a few KB/s) never
 * queue behind it - and {@link #IN_FLIGHT} one request at a time: on a weak 4G uplink a request's TCP start is what
 * hurts the stick packets, not its bytes, so never two at once. A map tile is about 10 to 40 KB: a screen of 20 tiles
 * fills in 15 to 25 s; a Terrarium height tile (about 100 KB) comes in about 3 s; a height lookup (about 1 KB) costs
 * little. Not slowed (the flag off), it is not in the way at all.
 * <p>
 * Each request takes a {@link Permit} first, with a guess of its size; the size it really had is told afterwards
 * ({@link Permit#used}), and a bigger one makes the next wait longer. Thread-safe.
 */
public final class NetBudget {
    public static final int BYTES_PER_S = 32 * 1024, BURST_BYTES = 96 * 1024, IN_FLIGHT = 1;

    private static final NetBudget PC = new NetBudget(MonoClock::ms);

    /** This PC's budget: every map tile, height tile and height lookup shares it. */
    public static NetBudget pc() {
        return PC;
    }

    private final LongSupplier clockMs;
    private double tokens = BURST_BYTES;
    private long refilledAt = Long.MIN_VALUE;
    private int inFlight;

    public NetBudget(LongSupplier clockMs) {
        this.clockMs = clockMs;
    }

    /** A fresh budget of its own (a cache that never goes on the network, tests). */
    public NetBudget() {
        this(MonoClock::ms);
    }

    /** One request's turn; closed when it is over. */
    public interface Permit extends AutoCloseable {
        /** The bytes it really took (its answer). */
        void used(long bytes);

        @Override
        void close();
    }

    private static final Permit FREE = new Permit() {
        public void used(long bytes) {
        }

        public void close() {
        }
    };

    /**
     * A turn now, without waiting: always while not slowed; slowed, when no request is out and the budget has the
     * guess (or is full - a request bigger than a burst still gets its turn). Null: not now.
     */
    public Permit tryTake(boolean slowed, int guessBytes) {
        if (!slowed) return FREE;
        synchronized (this) {
            refill();
            if (inFlight >= IN_FLIGHT || tokens < Math.min(guessBytes, BURST_BYTES)) return null;
            inFlight++;
            tokens -= guessBytes;
            return new Taken(guessBytes);
        }
    }

    /**
     * A turn, waiting up to maxWaitMs for it while slowed (the flag is read again while it waits: landed, it goes at
     * once). Null: none in time (the caller tries again later) or interrupted.
     */
    public Permit take(BooleanSupplier slowed, int guessBytes, long maxWaitMs) {
        long end = clockMs.getAsLong() + Math.max(0, maxWaitMs);
        while (true) {
            Permit p = tryTake(slowed.getAsBoolean(), guessBytes);
            if (p != null) return p;
            long left = end - clockMs.getAsLong();
            if (left <= 0) return null;
            synchronized (this) {
                try {
                    wait(Math.max(1, Math.min(left, Math.min(200, waitForMs(guessBytes)))));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }
        }
    }

    /** How long until the budget has the guess (0: has it now). */
    private synchronized long waitForMs(int guessBytes) {
        refill();
        double need = Math.min(guessBytes, BURST_BYTES) - tokens;
        return need <= 0 ? 0 : (long) Math.ceil(need * 1000.0 / BYTES_PER_S);
    }

    private void refill() {
        long now = clockMs.getAsLong();
        if (refilledAt == Long.MIN_VALUE) refilledAt = now;
        if (now > refilledAt) {
            tokens = Math.min(BURST_BYTES, tokens + (now - refilledAt) * (double) BYTES_PER_S / 1000.0);
            refilledAt = now;
        }
    }

    /** What is in the budget now (tests). */
    public synchronized double tokensNow() {
        refill();
        return tokens;
    }

    /** Requests out now (tests). */
    public synchronized int inFlightNow() {
        return inFlight;
    }

    private final class Taken implements Permit {
        private final int guess;
        private boolean closed, told;

        Taken(int guess) {
            this.guess = guess;
        }

        @Override
        public void used(long bytes) {
            synchronized (NetBudget.this) {
                if (told) return;
                told = true;
                tokens += guess - Math.max(0, bytes); // a bigger answer than guessed: the next waits longer
            }
        }

        @Override
        public void close() {
            synchronized (NetBudget.this) {
                if (closed) return;
                closed = true;
                inFlight--;
                NetBudget.this.notifyAll();
            }
        }
    }
}
