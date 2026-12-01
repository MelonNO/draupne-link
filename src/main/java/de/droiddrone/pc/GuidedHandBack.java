package de.droiddrone.pc;

/**
 * 2026-11-24: an armed ArduPilot drone the pilot flies now that is in GUIDED - an AUTOLAUNCH holding at the floor, a
 * drone held after DISCARD LEAD, a follower taken over - goes to POS HOLD: in GUIDED the sticks do nothing. Not a
 * DISCARD LEAD's new lead still leaving the group in GUIDED (FleetOps puts it in POS HOLD once it is out). One per
 * connection; pure: the window asks it at each refresh and sends what it says.
 * <p>
 * S9 (review 2026-11-25): it was decided once and never checked - a command lost on the way (both datagrams), or not
 * sent, left the drone in GUIDED with the sticks doing nothing. Now POS HOLD is asked again every {@link #RETRY_MS}
 * until telemetry shows it, for {@link #GIVE_UP_MS} at most; then the pilot is told ({@link #why}).
 */
public final class GuidedHandBack {
    public enum Act { NONE, SEND, TAKEN, FAILED }

    public static final long RETRY_MS = 1000, GIVE_UP_MS = 5000;
    public static final String STUCK = "STUCK IN GUIDED: MOVE THE MODE SWITCH";

    private boolean decided, done, failed;
    private long firstAt, lastAt;
    /** The last step's word: armed (fresh) and the mode. */
    private boolean lastArmed;
    private int lastMode = -1;

    /**
     * @param armedFresh the FC says armed, in fresh telemetry from ArduPilot
     * @param mode       ArduPilot's mode now (ArduModes)
     * @param leaving    DISCARD LEAD's new lead still leaving the group
     */
    /** Rover work (2026-12-01): the vehicle's own GUIDED and the mode it hands back to (a copter's: GUIDED, POS HOLD). */
    private final int guidedMode, handBackMode;

    /** A copter's, as before. */
    public GuidedHandBack() {
        this(ArduVehicle.COPTER);
    }

    /** Rover work: a rover taken over in GUIDED (15) is handed back to HOLD; null: a copter's. */
    public GuidedHandBack(ArduVehicle vehicle) {
        ArduVehicle v = vehicle == null ? ArduVehicle.COPTER : vehicle;
        guidedMode = v.guidedMode();
        handBackMode = v.handBackMode();
    }

    /** The mode SEND asks for (a copter's POS HOLD, a rover's HOLD). */
    public int sendMode() {
        return handBackMode;
    }

    public Act step(boolean armedFresh, int mode, boolean leaving, long now) {
        lastArmed = armedFresh;
        lastMode = mode;
        if (done || !armedFresh) return Act.NONE; // telemetry stale: nothing known, nothing sent
        if (!decided) {
            decided = true; // decided once per connection: armed in another mode, it is left as it is
            if (mode != guidedMode || leaving) {
                done = true;
                return Act.NONE;
            }
            firstAt = lastAt = now;
            return Act.SEND;
        }
        if (mode == handBackMode) {
            done = true;
            return Act.TAKEN;
        }
        if (mode != guidedMode) { // out of GUIDED another way (the mode switch): the sticks work
            done = true;
            return Act.NONE;
        }
        if (now - firstAt >= GIVE_UP_MS) {
            done = failed = true;
            return Act.FAILED;
        }
        if (now - lastAt < RETRY_MS) return Act.NONE;
        lastAt = now;
        return Act.SEND;
    }

    /** POS HOLD wasn't taken and the drone is still armed in GUIDED: the words for the OSD; null: not. */
    public String why() {
        return failed && lastArmed && lastMode == guidedMode ? STUCK : null;
    }
}
