package de.droiddrone.pc.rover;

import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverWire;

/**
 * The rover's driving settings as the screen shows and changes them (RoverDriveWire): the hand speed limit, the
 * self-driving one, and what it does when the link is lost - hold, or drive back after a wait. The values shown are the
 * ones the rover REPORTS (its driving entry in ROVER_STATE); a change goes as ROVER_SET through the drive's one
 * {@link RoverSets} (its sequence numbers from the link's one source). Driving back is off on every rover until the
 * pilot switches it on here, with a second press to confirm; then {@link RoverDriveWire#OFFERED_WAIT_S} s, adjustable.
 * The words for a link loss in progress (the rover's phase and countdown) are here too.
 * <p>
 * Thread-safe as DriveInput; the screen calls it on the window's thread.
 */
public final class DriveSettings {
    /** The screen's range for both limits, km/h (the rover's top speed is about 25 km/h). */
    public static final int MIN_KMH = RoverDriveWire.AUTO_LIMIT_MIN_X10 / 10, MAX_KMH = RoverDriveWire.AUTO_LIMIT_MAX_X10 / 10;
    /** The waits the -/+ step through, seconds (the rover takes 5..3600). */
    public static final int[] WAIT_STEPS = {5, 10, 15, 20, 30, 45, 60, 90, 120, 180, 300, 600, 900, 1800, 3600};
    /** DRIVE BACK's first press asks for a second within this. */
    public static final long CONFIRM_MS = 4000;

    private final DriveInput drive;
    private volatile long confirmUntil;
    /**
     * Review R4-8: DRIVE BACK switched OFF and not yet taken by the rover: asked again (service) until the rover reports
     * it off - also after a link outage, which drops what was asked (DriveInput.repeats) - and shown as not yet taken.
     */
    private volatile boolean offWanted;

    public DriveSettings(DriveInput drive) {
        this.drive = drive;
    }

    /** The rover's driving entry now (fresh state), or null: no state, or a rover without the driving part. */
    public RoverDriveWire.State reported() {
        return RoverDriveWire.State.of(drive.freshState());
    }

    /** The hand limit, km/h (clamped to the screen's range). @return true if asked */
    public boolean setHandKmh(int kmh) {
        return ask(RoverDriveWire.SET_SPEED_LIMIT_HAND, clampKmh(kmh) * 10);
    }

    /** The self-driving limit, km/h (clamped). @return true if asked */
    public boolean setAutoKmh(int kmh) {
        return ask(RoverDriveWire.SET_SPEED_LIMIT_AUTO, clampKmh(kmh) * 10);
    }

    static int clampKmh(int kmh) {
        return Math.max(MIN_KMH, Math.min(MAX_KMH, kmh));
    }

    /** The rover drives back after a link loss (as it reports): its wait is not "never". */
    public static boolean driveBackOn(RoverDriveWire.State d) {
        return d != null && d.waitS != RoverDriveWire.WAIT_NEVER;
    }

    /**
     * DRIVE BACK pressed. Off: the first press only asks to confirm ({@link #confirming}), a second within CONFIRM_MS
     * asks the rover for {@link RoverDriveWire#OFFERED_WAIT_S} s. On: off at once (hold, never drive back).
     * @return true if something was asked of the rover
     */
    public boolean pressDriveBack() {
        long now = drive.now();
        RoverDriveWire.State d = reported();
        if (d == null) {
            drive.noteNow("Drive back: not on this rover");
            return false;
        }
        if (driveBackOn(d)) {
            confirmUntil = 0;
            offWanted = true;
            return ask(RoverDriveWire.SET_LINKLOSS_WAIT, RoverDriveWire.WAIT_NEVER);
        }
        if (now >= confirmUntil) {
            confirmUntil = now + CONFIRM_MS;
            drive.noteNow("Drive back: press again to switch it on");
            return false;
        }
        confirmUntil = 0;
        return ask(RoverDriveWire.SET_LINKLOSS_WAIT, RoverDriveWire.OFFERED_WAIT_S);
    }

    /**
     * R4-8, each tick of the window: an OFF not yet taken is asked again whenever the rover's state is there and still
     * says driving back is on and nothing is on its way; done once the rover says OFF.
     */
    public void service() {
        if (!offWanted) return;
        RoverDriveWire.State d = reported();
        if (d == null) return; // no word from the rover: kept for when it comes back
        if (!driveBackOn(d)) {
            offWanted = false;
            return;
        }
        if (!drive.sets().pending(RoverDriveWire.SET_LINKLOSS_WAIT)) ask(RoverDriveWire.SET_LINKLOSS_WAIT, RoverDriveWire.WAIT_NEVER);
    }

    /** An OFF asked and not yet taken (the screen shows it so). */
    public boolean offWanted() {
        return offWanted;
    }

    /** DRIVE BACK waits for its confirming press now. */
    public boolean confirming() {
        return drive.now() < confirmUntil;
    }

    /** The wait one step shorter (-1) or longer (+1) than the rover reports; only while driving back is on. @return true if asked */
    public boolean stepWait(int direction) {
        RoverDriveWire.State d = reported();
        if (!driveBackOn(d)) return false;
        int next = step(d.waitS, direction);
        return next != d.waitS && ask(RoverDriveWire.SET_LINKLOSS_WAIT, next);
    }

    /** The wait after this one in WAIT_STEPS' direction (a value between steps goes to the nearest step that way). */
    static int step(int waitS, int direction) {
        if (direction < 0) {
            for (int i = WAIT_STEPS.length - 1; i >= 0; i--) if (WAIT_STEPS[i] < waitS) return WAIT_STEPS[i];
            return WAIT_STEPS[0];
        }
        for (int s : WAIT_STEPS) if (s > waitS) return s;
        return WAIT_STEPS[WAIT_STEPS.length - 1];
    }

    private boolean ask(int item, int value) {
        if (reported() == null) {
            drive.noteNow(RoverSets.itemName(item) + ": not on this rover");
            return false;
        }
        drive.sets().request(item, value, drive.now());
        return true;
    }

    /** This setting is asked and not answered yet. */
    public boolean pending(int item) {
        return drive.sets().pending(item);
    }

    // ------------------------------------------------------------------ the words

    /** "10 km/h", "NONE" (0: no hand limit). */
    public static String kmh(int x10) {
        if (x10 <= 0) return "NONE";
        return x10 % 10 == 0 ? x10 / 10 + " km/h" : String.format(java.util.Locale.ROOT, "%.1f km/h", x10 / 10.0);
    }

    /** "30 s", "2 min", "OFF" (never). */
    public static String waitWords(int waitS) {
        if (waitS == RoverDriveWire.WAIT_NEVER) return "OFF";
        if (waitS >= 60 && waitS % 60 == 0) return waitS / 60 + " min";
        return waitS + " s";
    }

    /** How loud a link-loss line is: the rover is about to move, or moves, by itself (ALARM); it holds (WARN). */
    public enum Level { WARN, ALARM }

    public record Banner(String text, Level level) {}

    /**
     * What the rover reports it is doing about a lost link, in large words; null while it does nothing about one.
     * The countdown is the rover's own.
     */
    public static Banner linkLoss(RoverDriveWire.State d) {
        if (d == null) return null;
        return switch (d.phase) {
            case RoverDriveWire.PHASE_WAITING -> new Banner("LINK LOST - DRIVING BACK IN " + d.leftS + " s", Level.ALARM);
            case RoverDriveWire.PHASE_DRIVING_BACK -> new Banner("LINK LOST - DRIVING BACK", Level.ALARM);
            case RoverDriveWire.PHASE_HOLDING -> new Banner("LINK LOST - HOLDING", Level.WARN);
            case RoverDriveWire.PHASE_CONTINUING -> new Banner("LINK LOST - ROUTE GOES ON", Level.ALARM);
            case RoverDriveWire.PHASE_BACK -> new Banner("DROVE BACK - HOLDING", Level.WARN);
            default -> null;
        };
    }

    /**
     * No word from the rover since its last state (the link itself is gone): what it was set to do, as the last state
     * said - the rover holds, and drives back about its wait after the link went (an estimate, marked "~": its own
     * countdown starts when its frames stop, {@link de.droiddrone.rover.RoverRules#LINK_LOST_MS} later). Null when the
     * last state was not armed, or the state is fresh.
     * @param last     the newest state, however old
     * @param lastAtMs when it came (DriveInput's clock)
     */
    public static Banner noLink(RoverWire.State last, long lastAtMs, long now) {
        if (last == null || !last.has(RoverWire.FLAG_ARMED) || now - lastAtMs <= DriveInput.STATE_FRESH_MS) return null;
        RoverDriveWire.State d = RoverDriveWire.State.of(last);
        if (d != null && d.phase == RoverDriveWire.PHASE_CONTINUING) return new Banner("NO LINK - ROUTE GOES ON", Level.ALARM);
        if (!driveBackOn(d)) return new Banner("NO LINK - ROVER HOLDS", Level.WARN);
        long started = d.phase == RoverDriveWire.PHASE_WAITING ? lastAtMs - (long) (d.waitS - d.leftS) * 1000
                : lastAtMs + de.droiddrone.rover.RoverRules.LINK_LOST_MS;
        if (d.phase == RoverDriveWire.PHASE_DRIVING_BACK) return new Banner("NO LINK - DRIVING BACK", Level.ALARM);
        long left = (started + d.waitS * 1000L - now + 999) / 1000;
        if (left <= 0) return new Banner("NO LINK - MAY BE DRIVING BACK", Level.ALARM);
        return new Banner("NO LINK - DRIVES BACK IN ~" + left + " s", Level.ALARM);
    }
}
