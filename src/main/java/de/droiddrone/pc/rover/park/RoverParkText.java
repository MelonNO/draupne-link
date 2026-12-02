package de.droiddrone.pc.rover.park;

import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;

/**
 * The parked rover in a few words, from ROVER_STATE's park entry: "STANDBY", "OVERWATCH HOLD", "OVERWATCH SWEEP view
 * 2 of 3, 20 s", "1 ALERT", "DEEP SLEEP SOON". Empty while it is simply in use (or an older Pi sends no entry).
 */
public final class RoverParkText {
    private RoverParkText() {}

    public static String line(RoverWire.State s) {
        RoverParkWire.Park p = s == null ? null : RoverParkWire.Park.decode(s.extra(RoverParkWire.EXTRA_PARK));
        if (p == null) return "";
        String alerts = p.alerts() == 0 ? "" : " · " + p.alerts() + (p.alerts() == 1 ? " ALERT" : " ALERTS");
        return switch (p.power()) {
            case RoverParkWire.Park.STANDBY -> "STANDBY - camera off";
            case RoverParkWire.Park.SLEEP_SOON -> "DEEP SLEEP SOON";
            case RoverParkWire.Park.OVERWATCH -> (p.overwatch() == RoverParkWire.OVERWATCH_SWEEP
                    ? "OVERWATCH SWEEP view " + (p.view() + 1) + " of " + p.views() + ", " + p.sweepS() + " s"
                    : "OVERWATCH HOLD") + alerts;
            default -> p.views() > 0 ? p.views() + (p.views() == 1 ? " view saved" : " views saved") : "";
        };
    }

    /**
     * Round 3: the parked rover's short OSD line (no row under the video any more): "watching", "sweeping 2 of 4",
     * "1 alert" behind either, "3 views saved" while it stands disarmed, "deep sleep soon". Empty while armed (unless a
     * watch runs), in standby (nobody sees the picture then) and from an older Pi.
     */
    public static String osdLine(RoverWire.State s) {
        RoverParkWire.Park p = s == null ? null : RoverParkWire.Park.decode(s.extra(RoverParkWire.EXTRA_PARK));
        if (p == null) return "";
        String alerts = p.alerts() == 0 ? "" : " · " + p.alerts() + (p.alerts() == 1 ? " alert" : " alerts");
        if (p.power() == RoverParkWire.Park.SLEEP_SOON) return "deep sleep soon";
        if (p.power() == RoverParkWire.Park.OVERWATCH) {
            return (p.overwatch() == RoverParkWire.OVERWATCH_SWEEP && p.views() > 0 ? "sweeping " + (p.view() + 1) + " of " + p.views() : "watching")
                    + alerts;
        }
        if (s.has(RoverWire.FLAG_ARMED) || p.power() == RoverParkWire.Park.STANDBY || p.views() == 0) return "";
        return p.views() + (p.views() == 1 ? " view saved" : " views saved");
    }

    /** SWEEP can be chosen (the Pi refuses it with fewer views). */
    public static boolean sweepPossible(RoverWire.State s) {
        RoverParkWire.Park p = s == null ? null : RoverParkWire.Park.decode(s.extra(RoverParkWire.EXTRA_PARK));
        return p != null && p.views() >= RoverParkWire.MIN_SWEEP_VIEWS;
    }

    /** The slot the next SAVE VIEW fills: after the views there are, the last one again when all 8 are taken. */
    public static int nextViewSlot(RoverWire.State s) {
        RoverParkWire.Park p = s == null ? null : RoverParkWire.Park.decode(s.extra(RoverParkWire.EXTRA_PARK));
        int n = p == null ? 0 : p.views();
        return Math.min(n, RoverParkWire.MAX_VIEWS - 1);
    }
}
