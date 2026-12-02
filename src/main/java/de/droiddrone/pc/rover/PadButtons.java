package de.droiddrone.pc.rover;

import java.util.EnumMap;
import java.util.Map;

/**
 * Round 4: which pad button does what - one table. Menu (arm / disarm, held) and View (LOCK held, cancel the
 * self-driving with a tap) are DriveInput's ladder, the sticks and triggers PadMapper's; everything pressed once is here.
 * The pilot's table (round 5, 2 Dec 22:05): D-pad left / right the throttle limit down / up, D-pad up the camera
 * forward, D-pad down the camera back; left-stick click MANUAL / SPEED; A TRACK (lock onto the picture's centre, again:
 * let go); right-stick click autofocus at the picture's centre; Y lights, X front diff, B rear diff. No photo and no
 * record button. No button does two things.
 */
public final class PadButtons {
    private PadButtons() {
    }

    /** What a button pressed once does. */
    public enum Act {
        THROTTLE_DOWN("throttle limit down"), THROTTLE_UP("throttle limit up"), CAM_FORWARD("camera forward"),
        CAM_BACK("camera back"), DRIVE_MODE("MANUAL / SPEED"), TRACK("track"), AUTOFOCUS("autofocus"), LIGHTS("lights"),
        FRONT_DIFF("front diff"), REAR_DIFF("rear diff");

        public final String words;

        Act(String words) {
            this.words = words;
        }
    }

    private static final Map<Act, Integer> TABLE = new EnumMap<>(Map.of(
            Act.THROTTLE_DOWN, PadState.DPAD_LEFT, Act.THROTTLE_UP, PadState.DPAD_RIGHT,
            Act.CAM_FORWARD, PadState.DPAD_UP, Act.CAM_BACK, PadState.DPAD_DOWN,
            Act.DRIVE_MODE, PadState.LEFT_THUMB, Act.TRACK, PadState.A, Act.AUTOFOCUS, PadState.RIGHT_THUMB,
            Act.LIGHTS, PadState.Y, Act.FRONT_DIFF, PadState.X, Act.REAR_DIFF, PadState.B));

    /** The button (PadState's number) that does this. */
    public static int button(Act a) {
        return TABLE.get(a);
    }

    /** The button's name as printed on an Xbox pad ("D-pad left", "Y", "left-stick click"). */
    public static String buttonName(int button) {
        return switch (button) {
            case PadState.A -> "A";
            case PadState.B -> "B";
            case PadState.X -> "X";
            case PadState.Y -> "Y";
            case PadState.LB -> "LB";
            case PadState.RB -> "RB";
            case PadState.VIEW -> "View";
            case PadState.MENU -> "Menu";
            case PadState.LEFT_THUMB -> "left-stick click";
            case PadState.RIGHT_THUMB -> "right-stick click";
            case PadState.DPAD_UP -> "D-pad up";
            case PadState.DPAD_RIGHT -> "D-pad right";
            case PadState.DPAD_DOWN -> "D-pad down";
            case PadState.DPAD_LEFT -> "D-pad left";
            default -> "button " + button;
        };
    }

    /** "D-pad left: throttle limit down, ...", the table in words (the calibration's and the tour's help). */
    public static String words() {
        StringBuilder b = new StringBuilder();
        for (Act a : Act.values()) {
            if (b.length() > 0) b.append(", ");
            b.append(buttonName(button(a))).append(": ").append(a.words);
        }
        return b.toString();
    }
}
