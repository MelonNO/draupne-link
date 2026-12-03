package de.droiddrone.pc.rover.auto;

import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;

import java.util.Locale;

/**
 * Whether the rover may start driving itself now, and why not in plain words - the same facts the rover's Pi judges
 * by (its lock, its link to the Pixhawk, armed, a position, both diffs at an end - round 4: no gear servo any more), read from what the rover
 * SAYS, never assumed. The PC's answer is only for the pilot's eyes: the Pi decides again for every start. Pure.
 */
public final class AutoCheck {
    private AutoCheck() {
    }

    /** A ROVER_STATE older than this is no word from the rover. */
    public static final long STATE_FRESH_MS = 2000;
    /** The refusal of every self-driving start while the rover is not armed. */
    public static final String ARM_FIRST = "Not armed: ARM first";

    /** Closer than this the rover is already there. */
    public static final double ALREADY_THERE_M = 2.0;

    /** What the rover says now. state null: none; stateFresh: the newest came within STATE_FRESH_MS. */
    public record Facts(boolean pilotOfRover, RoverWire.State state, boolean stateFresh, AutoPort.Fix fix, boolean armed, int mode) {
        public RoverDriveWire.State drive() {
            return RoverDriveWire.State.of(state);
        }
    }

    /** The output's word at each position: unknown, off end, on end, between. */
    private static final String[][] WORDS = {
            {"FRONT DIFF", "OPEN", "LOCKED"},
            {"REAR DIFF", "OPEN", "LOCKED"}}; // round 4: the gear servo is gone (aux[2] is the rover's reserved "unknown")

    /** "FRONT DIFF LOCKED, REAR DIFF OPEN" as the rover says them ("?" not known, "MOVING" between ends). */
    public static String outputs(RoverWire.State s) {
        if (s != null && noneSwitched(s)) {
            RoverDriveWire.State d = RoverDriveWire.State.of(s);
            if (d != null && d.has(RoverDriveWire.FLAG_OUTPUTS_OK)) return "none switched by this rover";
        }
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < WORDS.length; i++) {
            if (i > 0) b.append(", ");
            int pos = s == null ? RoverWire.POS_UNKNOWN : s.aux[i];
            b.append(WORDS[i][0]).append(' ').append(switch (pos) {
                case RoverWire.POS_OFF -> WORDS[i][1];
                case RoverWire.POS_ON -> WORDS[i][2];
                case RoverWire.POS_BETWEEN -> "MOVING";
                default -> "?";
            });
        }
        return b.toString();
    }

    /**
     * The first diff not at an end, in words ("Rear diff still moving: not at an end"); null: both at an end. A rover
     * whose Pi switches no diffs (no outputs part: both unknown) and says its outputs are fine
     * (RoverDriveWire.FLAG_OUTPUTS_OK) has none to wait for; one unknown among known ones is never taken.
     */
    static String outputRefusal(RoverWire.State s) {
        if (s == null) return "Diffs not known";
        RoverDriveWire.State d = RoverDriveWire.State.of(s);
        boolean noneSwitched = noneSwitched(s) && d != null && d.has(RoverDriveWire.FLAG_OUTPUTS_OK);
        for (int i = 0; i < WORDS.length && !noneSwitched; i++) {
            int pos = s.aux[i];
            if (pos == RoverWire.POS_OFF || pos == RoverWire.POS_ON) continue;
            String name = WORDS[i][0].charAt(0) + WORDS[i][0].substring(1).toLowerCase(Locale.ROOT);
            return name + (pos == RoverWire.POS_BETWEEN ? " still moving" : " not known") + ": not at an end";
        }
        if (d != null && !d.has(RoverDriveWire.FLAG_OUTPUTS_OK)) return "A diff not at an end";
        if (s.has(RoverWire.FLAG_THROTTLE_BLOCKED)) return "A diff just moved: wait";
        return null;
    }

    /** Both read "not known": the rover's Pi switches no diffs. */
    static boolean noneSwitched(RoverWire.State s) {
        for (int i = 0; i < WORDS.length; i++) if (s.aux[i] != RoverWire.POS_UNKNOWN) return false;
        return true;
    }

    /**
     * Why the rover may not start driving itself now, in plain words; null: it may (the Pi judges again).
     * @param needPosition a start that needs the rover's place (all of them: GUIDED, AUTO, RTL, SMART_RTL)
     */
    public static String refusal(Facts f, boolean needPosition) {
        String why = linkRefusal(f);
        if (why != null) return why;
        RoverWire.State s = f.state();
        // armed by both words (telemetry and the Pi's own): ArduRover 4.7.3 asked for RTL while disarmed raises an internal
        // error and then refuses to arm until restarted - nothing self-driving is ever asked of a disarmed rover
        if (!f.armed() || !s.has(RoverWire.FLAG_ARMED)) return ARM_FIRST;
        return readyRefusal(f, s, needPosition);
    }

    /** Round 11 (G1): what the approval box says of a GO HERE that arms the rover first. */
    public static final String ARMS_AND_DRIVES = "ARMS AND DRIVES";

    /** Round 11 (G1): both words (telemetry and the Pi's own) say DISARMED, fresh: GO HERE arms it first. */
    public static boolean disarmedByBoth(Facts f) {
        return f != null && f.pilotOfRover() && f.state() != null && f.stateFresh() && !f.armed() && !f.state().has(RoverWire.FLAG_ARMED);
    }

    /**
     * Round 11 (G1, "GO arms and drives"): why a GO HERE that arms the rover may not start now; null: it may (its Pi judges
     * again). Everything {@link #refusal} asks but ARMED, and what the Pi's arming rule asks that the PC can see: the
     * mode (it arms in HOLD or MANUAL only). The sticks and this PC's own ARM are the caller's (AutoPort).
     */
    public static String armRefusal(Facts f) {
        String why = linkRefusal(f);
        if (why != null) return why;
        if (!disarmedByBoth(f)) return ARM_FIRST; // the two words disagree: neither way
        int m = f.mode();
        if (m < 0) return "No word of its mode";
        if (m != RoverRules.MODE_HOLD && m != RoverRules.MODE_MANUAL) return "Arms only in HOLD or MANUAL (now " + modeWord(m) + ")";
        return readyRefusal(f, f.state(), true);
    }

    private static String linkRefusal(Facts f) {
        if (f == null || !f.pilotOfRover()) return "No rover flown from here";
        RoverWire.State s = f.state();
        if (s == null || !f.stateFresh()) return "No word from the rover";
        if (!s.has(RoverWire.FLAG_FC_LINK)) return "The Pi has no link to the Pixhawk";
        return null;
    }

    private static String readyRefusal(Facts f, RoverWire.State s, boolean needPosition) {
        String out = outputRefusal(s);
        if (out != null) return out;
        if (needPosition) {
            AutoPort.Fix x = f.fix();
            if (x == null || !x.ok()) return "No position: wait for GPS";
            RoverDriveWire.State d = f.drive();
            if (d != null && !d.has(RoverDriveWire.FLAG_POSITION_OK)) return "Position not good enough yet: wait for GPS";
        }
        return null;
    }

    /** The self-driving limit the rover says (km/h); its starting value when it says none. */
    public static double autoLimitKmh(RoverWire.State s) {
        RoverDriveWire.State d = RoverDriveWire.State.of(s);
        int x10 = d == null ? RoverDriveWire.DEFAULT_AUTO_LIMIT_X10 : d.autoLimitX10;
        return x10 / 10.0;
    }

    /** "6 km/h" / "6.5 km/h". */
    public static String kmh(double v) {
        return (Math.abs(v - Math.rint(v)) < 0.05 ? String.valueOf(Math.round(v)) : String.format(Locale.ROOT, "%.1f", v)) + " km/h";
    }

    /** "35 m" / "1.24 km". */
    public static String distance(double m) {
        if (Double.isNaN(m)) return "?";
        if (m < 1000) return Math.round(m) + " m";
        return String.format(Locale.ROOT, m < 10_000 ? "%.2f km" : "%.1f km", m / 1000);
    }

    /** The rover's mode in its word (HOLD, GUIDED, HOME ...), "?" when not known. */
    public static String modeWord(int mode) {
        return mode < 0 ? "?" : RoverRules.modeName(mode);
    }
}
