package de.droiddrone.pc.rover;

import de.droiddrone.rover.RoverWire;

import java.util.List;

/** Builder G's pad-menu items (round 3): the throttle limit (more follow: the speed limits, DRIVE BACK, KEYS). */
public final class DriveMenuItems {
    private DriveMenuItems() {}

    public static final String DRIVING = "DRIVING";
    /** The throttle limit's step on the D-pad, percent. */
    public static final int LIMIT_STEP = 5;

    public static List<PadMenu.Item> of(RoverDriving d) {
        return List.of(throttleLimit(d.drive()));
    }

    /** THROTTLE LIMIT: the rover's own value; left / right 5 % down / up (5 - 100). */
    static PadMenu.Item throttleLimit(DriveInput drive) {
        return new PadMenu.Item() {
            @Override
            public String section() {
                return DRIVING;
            }

            @Override
            public String label() {
                return "THROTTLE LIMIT";
            }

            @Override
            public String value() {
                RoverWire.State s = drive.freshState();
                String v = s == null ? "-" : s.throttleLimitPct + " %";
                return drive.sets().pending(RoverWire.SET_THROTTLE_LIMIT) ? v + " ..." : v;
            }

            @Override
            public boolean enabled() {
                return drive.freshState() != null;
            }

            @Override
            public boolean left() {
                return step(-LIMIT_STEP);
            }

            @Override
            public boolean right() {
                return step(LIMIT_STEP);
            }

            private boolean step(int by) {
                RoverWire.State s = drive.freshState();
                if (s == null) return false;
                int base = s.throttleLimitPct;
                RoverWire.Set inFlight = drive.sets().inFlight();
                if (inFlight != null && inFlight.item == RoverWire.SET_THROTTLE_LIMIT) base = inFlight.value; // presses add up
                int to = Math.max(DriveInput.MIN_LIMIT_PCT, Math.min(DriveInput.MAX_LIMIT_PCT, (base + by) / LIMIT_STEP * LIMIT_STEP));
                if (to == base) return true;
                drive.setThrottleLimit(to);
                return true;
            }
        };
    }
}
