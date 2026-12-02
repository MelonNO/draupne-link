package de.droiddrone.pc.rover;

import de.droiddrone.rover.RoverWire;

import java.util.List;

/**
 * Builder G's pad-menu items (round 3): the throttle limit, the hand and self-driving speed limits, DRIVE BACK and its
 * wait (A twice to switch it on, once off; left / right the wait), KEYS (A on / off). Values as the rover reports them.
 */
public final class DriveMenuItems {
    private DriveMenuItems() {}

    public static final String DRIVING = "DRIVING";
    /** The throttle limit's step on the D-pad, percent. */
    public static final int LIMIT_STEP = 5;

    public static List<PadMenu.Item> of(RoverDriving d) {
        DriveSettings st = d.driveSettings();
        return List.of(mode(d.drive()), throttleLimit(d.drive()), kmh("HAND LIMIT", st, true), kmh("SELF LIMIT", st, false),
                driveBack(st, d.drive()), keys(d), aux(d.drive(), RoverWire.FRONT_DIFF), aux(d.drive(), RoverWire.REAR_DIFF),
                aux(d.drive(), RoverWire.GEAR), aux(d.drive(), RoverWire.LIGHTS));
    }

    public static final String SWITCHES = "SWITCHES";
    /** The four switched outputs' names and their words at the off end and the on end (as the rover panel had them). */
    static final String[][] AUX = {{"FRONT DIFF", "OPEN", "LOCKED"}, {"REAR DIFF", "OPEN", "LOCKED"}, {"GEAR", "LOW", "HIGH"},
            {"LIGHTS", "OFF", "ON"}};

    /** MODE: MANUAL / SPEED as the rover reports; A asks the other (armed, driving, sticks at rest - the keys' way to it). */
    static PadMenu.Item mode(DriveInput drive) {
        return new PadMenu.Item() {
            public String section() {
                return DRIVING;
            }

            public String label() {
                return "MODE";
            }

            public String value() {
                int m = drive.modeNow();
                return m < 0 ? "-" : de.droiddrone.rover.RoverRules.modeName(m) + (drive.modeAsked() >= 0 ? " ..." : "");
            }

            public boolean enabled() {
                return drive.driveModeOffered();
            }

            public void act() {
                drive.toggleDriveMode("Menu");
            }
        };
    }

    /** A switched output: where the rover SAYS it is; A asks the other end (the pad's A / X / B / Y; the keys' way to it). */
    static PadMenu.Item aux(DriveInput drive, int item) {
        return new PadMenu.Item() {
            public String section() {
                return SWITCHES;
            }

            public String label() {
                return AUX[item][0];
            }

            public String value() {
                RoverWire.State s = drive.freshState();
                if (s == null) return "-";
                int pos = s.aux[item];
                String w = pos == RoverWire.POS_OFF ? AUX[item][1] : pos == RoverWire.POS_ON ? AUX[item][2]
                        : pos == RoverWire.POS_BETWEEN ? "BETWEEN" : "?";
                return drive.sets().pending(item) ? w + " ..." : w;
            }

            public boolean enabled() {
                return drive.freshState() != null;
            }

            public void act() {
                drive.toggle(item);
            }
        };
    }

    /** HAND LIMIT / SELF LIMIT: km/h as the rover reports, 1 km/h a press. */
    static PadMenu.Item kmh(String label, DriveSettings st, boolean hand) {
        return new PadMenu.Item() {
            public String section() {
                return DRIVING;
            }

            public String label() {
                return label;
            }

            public String value() {
                de.droiddrone.rover.RoverDriveWire.State d = st.reported();
                if (d == null) return "-";
                String v = DriveSettings.kmh(hand ? d.handLimitX10 : d.autoLimitX10);
                int item = hand ? de.droiddrone.rover.RoverDriveWire.SET_SPEED_LIMIT_HAND : de.droiddrone.rover.RoverDriveWire.SET_SPEED_LIMIT_AUTO;
                return st.pending(item) ? v + " ..." : v;
            }

            public boolean enabled() {
                return st.reported() != null;
            }

            public boolean left() {
                return step(-1);
            }

            public boolean right() {
                return step(1);
            }

            private boolean step(int by) {
                de.droiddrone.rover.RoverDriveWire.State d = st.reported();
                if (d == null) return false;
                int x10 = hand ? d.handLimitX10 : d.autoLimitX10;
                int kmh = x10 <= 0 ? DriveSettings.MAX_KMH : Math.round(x10 / 10f);
                int to = DriveSettings.clampKmh(kmh + by);
                if (hand) st.setHandKmh(to);
                else st.setAutoKmh(to);
                return true;
            }
        };
    }

    /** DRIVE BACK: OFF / its wait; A switches (twice to switch on), left / right the wait while on. */
    static PadMenu.Item driveBack(DriveSettings st, DriveInput drive) {
        return new PadMenu.Item() {
            public String section() {
                return DRIVING;
            }

            public String label() {
                return "DRIVE BACK";
            }

            public String value() {
                de.droiddrone.rover.RoverDriveWire.State d = st.reported();
                if (d == null) return "-";
                if (st.confirming()) return "A AGAIN: ON";
                boolean asking = st.pending(de.droiddrone.rover.RoverDriveWire.SET_LINKLOSS_WAIT) || st.offWanted();
                return DriveSettings.waitWords(d.waitS) + (asking ? " ..." : "");
            }

            public boolean enabled() {
                return st.reported() != null;
            }

            public boolean left() {
                return DriveSettings.driveBackOn(st.reported()) && (st.stepWait(-1) || true);
            }

            public boolean right() {
                return DriveSettings.driveBackOn(st.reported()) && (st.stepWait(1) || true);
            }

            public void act() {
                st.pressDriveBack();
            }
        };
    }

    /** KEYS: the keyboard drives (A switches); its words as the screen had them. */
    static PadMenu.Item keys(RoverDriving d) {
        return new PadMenu.Item() {
            public String section() {
                return DRIVING;
            }

            public String label() {
                return "KEYS";
            }

            public String value() {
                KeyDrive k = d.keys();
                if (!k.on()) return "OFF";
                if (d.using() == RoverDriving.Use.KEYS) return "ON";
                return d.padPresent() ? "PAD IN USE" : d.radioPresent() ? "RADIO IN USE" : "A: AGAIN";
            }

            public void act() {
                KeyDrive k = d.keys();
                k.on(!k.on(), d.drive().now());
            }
        };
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
