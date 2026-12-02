package de.droiddrone.rover.pi.park;

/**
 * The phone's standby rule for the rover's camera: nobody watches (no pilot's video, no observer, no overwatch) for
 * {@link #AFTER_MS} - the camera's stream is closed; somebody asks - open again at once. The grace keeps a PC that
 * reconnects at once (a take-over, a short drop) from waiting for the camera. Pure: the caller's clock.
 */
public final class StandbyRule {
    public static final long AFTER_MS = 10_000;
    private long idleSince = -1;
    private boolean standby;

    /** @return the camera's stream wanted open now */
    public boolean tick(boolean watched, long nowMs) {
        if (watched) {
            idleSince = -1;
            standby = false;
            return true;
        }
        if (idleSince < 0) idleSince = nowMs;
        if (nowMs - idleSince >= AFTER_MS) standby = true;
        return !standby;
    }

    public boolean standby() {
        return standby;
    }
}
