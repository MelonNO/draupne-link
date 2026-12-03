package de.droiddrone.rover.pi.health;

import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.PiPart;

import java.util.function.LongSupplier;

/**
 * A virtual rover's Pi health (round 7 night): the figures of a healthy Raspberry Pi 5 with a 32 GB card - nothing
 * throttled, about 24 GB free on the card, a light load that drifts a little, about 6 GB of memory free, the uptime
 * counted from this part's start - made up here, so a virtual rover on the pilot's PC (DEMO, the tour, the test bench's
 * rover walk) neither runs a program there ({@link PiHealth} asks {@code vcgencmd}) nor reads the PC's own disk or
 * system files, and its OSD health line says what a healthy rover's says. No thread, no file: {@link #fill} works the
 * figures out from the clock. Joined instead of PiHealth wherever the Pi runs no system command
 * ({@link CommandRunner#NONE}: ParkJoin).
 */
public final class MadeUpHealth implements PiPart {
    /** The made-up card's free room and the memory free, MB. */
    public static final long DISK_FREE_MB = 24_300;
    public static final int MEM_FREE_MB = 6_150;
    /** The load drifts between these, percent of all cores, once a minute round. */
    static final int LOAD_LOW_PCT = 9, LOAD_HIGH_PCT = 17;

    private final LongSupplier clockMs;
    private final long startMs;

    public MadeUpHealth() {
        this(System::currentTimeMillis);
    }

    /** Tests: a clock of their own. */
    MadeUpHealth(LongSupplier clockMs) {
        this.clockMs = clockMs;
        this.startMs = clockMs.getAsLong();
    }

    /** The figures now. */
    public RoverParkWire.Health now() {
        long upMs = Math.max(0, clockMs.getAsLong() - startMs);
        double phase = (upMs % 60_000) / 60_000.0 * 2 * Math.PI;
        int load = (int) Math.round((LOAD_LOW_PCT + LOAD_HIGH_PCT) / 2.0 + (LOAD_HIGH_PCT - LOAD_LOW_PCT) / 2.0 * Math.sin(phase));
        // the card fills a little while it runs (logs), a megabyte every ten minutes
        return new RoverParkWire.Health(0, DISK_FREE_MB - upMs / 600_000, load, MEM_FREE_MB, upMs / 1000);
    }

    @Override
    public void fill(RoverWire.State state, long nowMs) {
        state.extras.put(RoverParkWire.EXTRA_HEALTH, now().encode());
    }
}
