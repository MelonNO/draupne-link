package de.droiddrone.pc.rover.park;

import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;

/** The parked rover in a few words for the OSD, from ROVER_STATE's park entry (round 3: no row under the video). */
public final class RoverParkText {
    private RoverParkText() {}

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

    /** The slot the next SAVE VIEW fills: after the views there are, the last one again when all 8 are taken. */
    public static int nextViewSlot(RoverWire.State s) {
        RoverParkWire.Park p = s == null ? null : RoverParkWire.Park.decode(s.extra(RoverParkWire.EXTRA_PARK));
        int n = p == null ? 0 : p.views();
        return Math.min(n, RoverParkWire.MAX_VIEWS - 1);
    }
}
