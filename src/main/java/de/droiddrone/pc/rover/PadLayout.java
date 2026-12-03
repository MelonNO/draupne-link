package de.droiddrone.pc.rover;

import de.droiddrone.pc.Joystick;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Round 10 (the pilot: "the rover controler calibration needs to make it possible to remap buttons or joystickdirections.
 * if the user is prompted to stick right and they stick left. left is now right."): which control of the pad does which
 * function of the rover. PadMapper reads every control through it; {@link #DEFAULT} is today's Xbox layout constant for
 * constant (PadMapper's and PadButtons' table), so with nothing saved the pad drives exactly as before.
 * <ul>
 * <li>a steering or camera axis is a stick axis and its way round (sign -1: that axis reversed);</li>
 * <li>accelerate and brake / reverse are a trigger, or one half of a stick axis (its other half gives nothing unless it
 * is the other one's);</li>
 * <li>everything else is a button (D-pad and stick clicks included; never the Xbox button - Windows' own). A button never
 * steers or drives the throttle.</li>
 * </ul>
 * A control given to a function is taken from any function that had it ({@link #with}); kept per controller in this PC's
 * settings ({@link #key}, {@link #format}); a saved layout that cannot be read, is for another pad, misses steering,
 * accelerate, brake or ARM, or has two functions on one control is not used ({@link #parse}: the default and why).
 * Immutable.
 */
public final class PadLayout {
    /** What a function needs: a whole stick axis, a trigger or a stick half, or a button. */
    public enum Kind { AXIS, HALF, BUTTON }

    /** The rover's functions on the pad, in the calibration's order. The pressed-once ones carry PadButtons.Act's names. */
    public enum Fn {
        STEER(Kind.AXIS, "steer", "STEER RIGHT"), ACCELERATE(Kind.HALF, "acc", "ACCELERATE"),
        BRAKE(Kind.HALF, "brake", "BRAKE / REVERSE"), CAM_YAW(Kind.AXIS, "yaw", "CAMERA RIGHT"),
        CAM_PITCH(Kind.AXIS, "pitch", "CAMERA UP"), ZOOM_IN(Kind.BUTTON, "zoomIn", "ZOOM IN"),
        ZOOM_OUT(Kind.BUTTON, "zoomOut", "ZOOM OUT"), ARM(Kind.BUTTON, "arm", "ARM / DISARM"),
        CANCEL(Kind.BUTTON, "cancel", "CANCEL"), TRACK(Kind.BUTTON, "track", "TRACK"),
        FRONT_DIFF(Kind.BUTTON, "fdiff", "FRONT DIFF"), REAR_DIFF(Kind.BUTTON, "rdiff", "REAR DIFF"),
        LIGHTS(Kind.BUTTON, "lights", "LIGHTS"), THROTTLE_UP(Kind.BUTTON, "limitUp", "THROTTLE LIMIT UP"),
        THROTTLE_DOWN(Kind.BUTTON, "limitDown", "THROTTLE LIMIT DOWN"), CAM_FORWARD(Kind.BUTTON, "camFwd", "CAMERA FORWARD"),
        CAM_BACK(Kind.BUTTON, "camBack", "CAMERA BACK"), DRIVE_MODE(Kind.BUTTON, "mode", "MANUAL / SPEED"),
        AUTOFOCUS(Kind.BUTTON, "focus", "FOCUS");

        public final Kind kind;
        /** Its name in the saved line. */
        final String code;
        /** Its name for the pilot (an axis: the way the question asks it). */
        public final String words;

        Fn(Kind kind, String code, String words) {
            this.kind = kind;
            this.code = code;
            this.words = words;
        }

        /** The function a button's act is (PadButtons.Act's names). */
        public static Fn of(PadButtons.Act a) {
            return valueOf(a.name());
        }

        /** The act this function is (null: steering, throttle, camera, zoom, ARM, CANCEL). */
        public PadButtons.Act act() {
            for (PadButtons.Act a : PadButtons.Act.values()) if (a.name().equals(name())) return a;
            return null;
        }

        /** What can serve it, for the calibration's hint line. */
        public String kinds() {
            return switch (kind) {
                case AXIS -> "A STICK";
                case HALF -> "A TRIGGER OR A STICK";
                case BUTTON -> "A BUTTON";
            };
        }
    }

    /** One control: a stick axis with its way round, a trigger, or a button (PadState's numbers). */
    public record Control(Type type, int index, int sign) {
        public enum Type { STICK, TRIGGER, BUTTON }

        public Control {
            sign = type == Type.STICK ? (sign < 0 ? -1 : 1) : 1;
        }

        public static Control stick(int axis, int sign) {
            return new Control(Type.STICK, axis, sign);
        }

        public static Control trigger(int axis) {
            return new Control(Type.TRIGGER, axis, 1);
        }

        public static Control button(int b) {
            return new Control(Type.BUTTON, b, 1);
        }

        /** A real control of the pad (GLFW's gamepad layout): sticks 0..3, triggers 4 and 5, buttons but the Xbox one. */
        public boolean valid() {
            return switch (type) {
                case STICK -> index >= PadState.LEFT_X && index <= PadState.RIGHT_Y;
                case TRIGGER -> index == PadState.LEFT_TRIGGER || index == PadState.RIGHT_TRIGGER;
                case BUTTON -> index >= 0 && index < PadState.BUTTONS && index != PadState.GUIDE;
            };
        }

        /** "s0+", "t5", "b7": its name in the saved line. */
        String code() {
            return switch (type) {
                case STICK -> "s" + index + (sign < 0 ? "-" : "+");
                case TRIGGER -> "t" + index;
                case BUTTON -> "b" + index;
            };
        }

        static Control parse(String code) {
            if (code == null || code.length() < 2) return null;
            try {
                return switch (code.charAt(0)) {
                    case 's' -> {
                        char w = code.charAt(code.length() - 1);
                        if (w != '+' && w != '-') yield null;
                        yield stick(Integer.parseInt(code.substring(1, code.length() - 1)), w == '-' ? -1 : 1);
                    }
                    case 't' -> trigger(Integer.parseInt(code.substring(1)));
                    case 'b' -> button(Integer.parseInt(code.substring(1)));
                    default -> null;
                };
            } catch (NumberFormatException e) {
                return null;
            }
        }

        /** As printed on an Xbox pad, in capitals: "LEFT STICK RIGHT" (the way that gives the function), "RT", "MENU". */
        public String words() {
            return switch (type) {
                case STICK -> (index <= PadState.LEFT_Y ? "LEFT STICK " : "RIGHT STICK ")
                        + (index == PadState.LEFT_X || index == PadState.RIGHT_X ? (sign > 0 ? "RIGHT" : "LEFT") : (sign > 0 ? "DOWN" : "UP"));
                case TRIGGER -> index == PadState.RIGHT_TRIGGER ? "RT" : "LT";
                case BUTTON -> PadButtons.buttonName(index).toUpperCase(Locale.ROOT);
            };
        }
    }

    /** A control's words, or that the function has none. */
    public static String words(Control c) {
        return c == null ? "NO CONTROL YET" : c.words();
    }

    /** Today's layout (the pilot's table, rounds 4 - 6). */
    public static final PadLayout DEFAULT;

    static {
        EnumMap<Fn, Control> m = new EnumMap<>(Fn.class);
        m.put(Fn.STEER, Control.stick(PadState.LEFT_X, 1));
        m.put(Fn.ACCELERATE, Control.trigger(PadState.RIGHT_TRIGGER));
        m.put(Fn.BRAKE, Control.trigger(PadState.LEFT_TRIGGER));
        m.put(Fn.CAM_YAW, Control.stick(PadState.RIGHT_X, 1));
        m.put(Fn.CAM_PITCH, Control.stick(PadState.RIGHT_Y, -1)); // GLFW: stick up is -1; the camera's + is up
        m.put(Fn.ZOOM_IN, Control.button(PadState.RB));
        m.put(Fn.ZOOM_OUT, Control.button(PadState.LB));
        m.put(Fn.ARM, Control.button(PadState.MENU));
        m.put(Fn.CANCEL, Control.button(PadState.VIEW));
        for (PadButtons.Act a : PadButtons.Act.values()) m.put(Fn.of(a), Control.button(PadButtons.button(a)));
        DEFAULT = new PadLayout(m);
    }

    /** Steering, accelerate, brake / reverse and ARM / DISARM: a layout without one of them is not saved or used. */
    public static final List<Fn> NEEDED = List.of(Fn.STEER, Fn.ACCELERATE, Fn.BRAKE, Fn.ARM);

    private final EnumMap<Fn, Control> map;

    private PadLayout(EnumMap<Fn, Control> map) {
        this.map = map;
    }

    /** The function's control (null: none). */
    public Control get(Fn f) {
        return map.get(f);
    }

    /** The function's button (PadState's number), -1 when it has none. */
    public int button(Fn f) {
        Control c = map.get(f);
        return c != null && c.type() == Control.Type.BUTTON ? c.index() : -1;
    }

    /**
     * The function's control by its name on the pad, for words on the picture ("A", "Menu", "D-pad up", "left-stick
     * click", "RT", "left stick up"); null when it has none.
     */
    public String name(Fn f) {
        Control c = map.get(f);
        if (c == null) return null;
        return switch (c.type()) {
            case BUTTON -> PadButtons.buttonName(c.index());
            case TRIGGER -> c.words();
            case STICK -> c.words().toLowerCase(Locale.ROOT);
        };
    }

    /** This control can serve this function (a button cannot steer; a trigger has one side; a stick is no button). */
    public static boolean fits(Fn f, Control c) {
        if (f == null || c == null || !c.valid()) return false;
        return switch (f.kind) {
            case AXIS -> c.type() == Control.Type.STICK;
            case HALF -> c.type() == Control.Type.STICK || c.type() == Control.Type.TRIGGER;
            case BUTTON -> c.type() == Control.Type.BUTTON;
        };
    }

    /** f's control c and g's control d are one control: a whole axis meets anything on it, two halves only the same way. */
    private static boolean clash(Fn f, Control c, Fn g, Control d) {
        if (c == null || d == null || c.type() != d.type() || c.index() != d.index()) return false;
        if (c.type() != Control.Type.STICK) return true;
        return f.kind == Kind.AXIS || g.kind == Kind.AXIS || c.sign() == d.sign();
    }

    /** The functions that would lose their control if c became f's. */
    public Set<Fn> losers(Fn f, Control c) {
        Set<Fn> out = EnumSet.noneOf(Fn.class);
        for (Map.Entry<Fn, Control> e : map.entrySet()) if (e.getKey() != f && clash(f, c, e.getKey(), e.getValue())) out.add(e.getKey());
        return out;
    }

    /** c is f's from now on, taken from any function that had it; a control that cannot serve f changes nothing. */
    public PadLayout with(Fn f, Control c) {
        if (!fits(f, c)) return this;
        EnumMap<Fn, Control> m = new EnumMap<>(map);
        for (Fn g : losers(f, c)) m.remove(g);
        m.put(f, c);
        return new PadLayout(m);
    }

    /** f has no control (SKIP). */
    public PadLayout without(Fn f) {
        if (!map.containsKey(f)) return this;
        EnumMap<Fn, Control> m = new EnumMap<>(map);
        m.remove(f);
        return new PadLayout(m);
    }

    /** The needed functions without a control, in their order. */
    public List<Fn> missing() {
        List<Fn> out = new ArrayList<>();
        for (Fn f : NEEDED) if (!map.containsKey(f)) out.add(f);
        return out;
    }

    /** Steering, accelerate, brake and ARM each have a control. */
    public boolean usable() {
        return missing().isEmpty();
    }

    // ------------------------------------------------------------------ kept on this PC, per controller

    /** The settings key of this controller's layout (its GUID - else its name - in plain letters). */
    public static String key(Joystick.Info pad) {
        String id = pad == null ? "" : pad.guid() != null && !pad.guid().isBlank() ? pad.guid() : pad.name() == null ? "" : pad.name();
        StringBuilder b = new StringBuilder();
        for (char ch : id.toLowerCase(Locale.ROOT).toCharArray()) {
            if (b.length() >= 64) break;
            b.append(ch >= 'a' && ch <= 'z' || ch >= '0' && ch <= '9' ? ch : '_');
        }
        return "rover.pad.layout." + (b.length() == 0 ? "pad" : b);
    }

    private static String plain(String s) {
        return s == null ? "" : s.replace(";", ",").replace("=", "-");
    }

    /** "v=1;pad=Xbox Controller;guid=...;steer=s0+;acc=t5;...;track=-": every function, "-" for none. */
    public String format(Joystick.Info pad) {
        StringBuilder b = new StringBuilder("v=1;pad=").append(plain(pad == null ? null : pad.name()))
                .append(";guid=").append(plain(pad == null ? null : pad.guid()));
        for (Fn f : Fn.values()) {
            Control c = map.get(f);
            b.append(';').append(f.code).append('=').append(c == null ? "-" : c.code());
        }
        return b.toString();
    }

    /** A saved layout read: the layout to drive with, and why the default was taken instead (null: nothing to say). */
    public record Parsed(PadLayout layout, String problem) {}

    /** This pad's saved line as a layout; nothing saved: the default, silently; anything wrong: the default and why. */
    public static Parsed parse(String text, Joystick.Info pad) {
        if (text == null || text.isBlank()) return new Parsed(DEFAULT, null);
        Map<String, String> parts = new LinkedHashMap<>();
        for (String part : text.split(";")) {
            int eq = part.indexOf('=');
            if (eq <= 0) return bad("damaged");
            if (parts.put(part.substring(0, eq).trim(), part.substring(eq + 1).trim()) != null) return bad("damaged");
        }
        if (!"1".equals(parts.remove("v"))) return bad("written by another version");
        String name = parts.remove("pad"), guid = parts.remove("guid");
        if (pad == null || !plain(pad.name()).equals(name) || !plain(pad.guid()).equals(guid)) return bad("saved for another pad (" + name + ")");
        EnumMap<Fn, Control> m = new EnumMap<>(Fn.class);
        for (Fn f : Fn.values()) {
            String code = parts.remove(f.code);
            if (code == null) return bad("damaged: no " + f.code);
            if (code.equals("-")) continue;
            Control c = Control.parse(code);
            if (!fits(f, c)) return bad("damaged: " + f.code + "=" + code);
            for (Map.Entry<Fn, Control> e : m.entrySet()) if (clash(f, c, e.getKey(), e.getValue())) return bad("two functions on " + c.words());
            m.put(f, c);
        }
        if (!parts.isEmpty()) return bad("damaged: " + parts.keySet().iterator().next());
        PadLayout l = new PadLayout(m);
        if (!l.usable()) return bad("no control for " + l.missing().get(0).words);
        return new Parsed(l, null);
    }

    private static Parsed bad(String why) {
        return new Parsed(DEFAULT, why);
    }

    /** Every function with its control, in order (null values: none). */
    public Map<Fn, Control> all() {
        Map<Fn, Control> m = new LinkedHashMap<>();
        for (Fn f : Fn.values()) m.put(f, map.get(f));
        return Collections.unmodifiableMap(m);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof PadLayout p && p.map.equals(map);
    }

    @Override
    public int hashCode() {
        return map.hashCode();
    }

    @Override
    public String toString() {
        return format(null);
    }
}
