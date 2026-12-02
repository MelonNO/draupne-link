package de.droiddrone.pc.rover;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Which control of the pilot's radio (a TX16S as a USB joystick, read through Joystick / JoystickService as for a
 * drone) does what for a rover, as the pilot assigned it by moving each control (the CONTROLS dialog): steering,
 * throttle, the ARM switch, the MANUAL / SPEED switch, the camera's aim and zoom. Saved per PC in the settings
 * ({@link #KEY}) as one line, e.g. {@code steer=a0+;throttle=a2+;arm=b3+;speed=a5-;yaw=a3+;pitch=a1+;zoom=a6+}.
 * <p>
 * An axis is read as its value times its sign ({@code +}: as it moved when assigned, {@code -}: the other way); a
 * switch on an axis is on beyond half way in its sign's direction; on a button, pressed ({@code +}) or released
 * ({@code -}). Steering, throttle and ARM are needed for it to drive; the rest may be left out.
 */
public record RadioControls(String device, Binding steer, Binding throttle, Binding arm, Binding speed, Binding yaw,
                            Binding pitch, Binding zoom, Binding stop, Binding frontDiff, Binding rearDiff, Binding lights) {
    public static final String KEY = "rover.radio";
    /**
     * The functions in the order the dialog asks for them; STOP (review R4-10; round 4: it cancels a self-driving action)
     * and the switches (round 3: front diff, rear diff, lights - each optional; round 4: no gear) learnt on their own. A
     * saved line's old "gear=" is ignored.
     */
    public static final String[] NAMES = {"steer", "throttle", "arm", "speed", "yaw", "pitch", "zoom", "stop", "fdiff", "rdiff",
            "lights"};
    /** The switches' names (front diff, rear diff, lights). */
    public static final String[] SWITCHES = {"fdiff", "rdiff", "lights"};

    /** As before STOP was offered (an assignment without one). */
    public RadioControls(String device, Binding steer, Binding throttle, Binding arm, Binding speed, Binding yaw,
                         Binding pitch, Binding zoom) {
        this(device, steer, throttle, arm, speed, yaw, pitch, zoom, null, null, null, null);
    }

    /** As before the four switches were offered. */
    public RadioControls(String device, Binding steer, Binding throttle, Binding arm, Binding speed, Binding yaw,
                         Binding pitch, Binding zoom, Binding stop) {
        this(device, steer, throttle, arm, speed, yaw, pitch, zoom, stop, null, null, null);
    }

    /** The switch for this output (RoverWire.FRONT_DIFF, REAR_DIFF, LIGHTS), or null (round 4: the gear has none). */
    public Binding aux(int item) {
        return switch (item) {
            case de.droiddrone.rover.RoverWire.FRONT_DIFF -> frontDiff;
            case de.droiddrone.rover.RoverWire.REAR_DIFF -> rearDiff;
            case de.droiddrone.rover.RoverWire.LIGHTS -> lights;
            default -> null;
        };
    }

    /** One control: an axis or a button, its index, and its way round. */
    public record Binding(boolean button, int index, boolean inverted) {
        /** -1..1 as assigned (an axis), or 1 / -1 (a button on / off); 0 when the state has no such control. */
        public float value(de.droiddrone.pc.Joystick.State s) {
            if (s == null) return 0;
            if (button) {
                if (s.buttons() == null || index >= s.buttons().length) return 0;
                return s.buttons()[index] != inverted ? 1 : -1;
            }
            if (s.axes() == null || index >= s.axes().length) return 0;
            float v = s.axes()[index];
            if (!Float.isFinite(v)) return 0;
            return inverted ? -v : v;
        }

        /** As a switch: on beyond half way its way (a button: pressed its way). */
        public boolean on(de.droiddrone.pc.Joystick.State s) {
            return value(s) > 0.5f;
        }

        String text() {
            return (button ? "b" : "a") + index + (inverted ? "-" : "+");
        }

        static Binding parse(String t) {
            if (t == null || t.length() < 3) return null;
            char kind = t.charAt(0), way = t.charAt(t.length() - 1);
            if (kind != 'a' && kind != 'b' || way != '+' && way != '-') return null;
            try {
                int i = Integer.parseInt(t.substring(1, t.length() - 1));
                return i < 0 || i > 63 ? null : new Binding(kind == 'b', i, way == '-');
            } catch (NumberFormatException e) {
                return null;
            }
        }
    }

    public static final RadioControls NONE = new RadioControls(null, null, null, null, null, null, null, null);

    /** Steering, throttle and ARM assigned, steering and throttle on axes: the radio can drive. */
    public boolean complete() {
        return steer != null && !steer.button && throttle != null && !throttle.button && arm != null;
    }

    /** This device is the one it was assigned on (or none was named): its axes mean what the assignment says. */
    public boolean matches(de.droiddrone.pc.Joystick.Info d) {
        return d != null && (device == null || device.isBlank() || device.equalsIgnoreCase(d.name()));
    }

    public Binding get(String name) {
        return switch (name) {
            case "steer" -> steer;
            case "throttle" -> throttle;
            case "arm" -> arm;
            case "speed" -> speed;
            case "yaw" -> yaw;
            case "pitch" -> pitch;
            case "zoom" -> zoom;
            case "stop" -> stop;
            case "fdiff" -> frontDiff;
            case "rdiff" -> rearDiff;
            case "lights" -> lights;
            default -> null;
        };
    }

    /** A copy with one function assigned (null: left out). */
    public RadioControls with(String name, Binding b) {
        return new RadioControls(device, name.equals("steer") ? b : steer, name.equals("throttle") ? b : throttle,
                name.equals("arm") ? b : arm, name.equals("speed") ? b : speed, name.equals("yaw") ? b : yaw,
                name.equals("pitch") ? b : pitch, name.equals("zoom") ? b : zoom, name.equals("stop") ? b : stop,
                name.equals("fdiff") ? b : frontDiff, name.equals("rdiff") ? b : rearDiff, name.equals("lights") ? b : lights);
    }

    public RadioControls withDevice(String name) {
        return new RadioControls(name, steer, throttle, arm, speed, yaw, pitch, zoom, stop, frontDiff, rearDiff, lights);
    }

    /** The settings line. */
    public String format() {
        StringBuilder b = new StringBuilder();
        for (String n : NAMES) {
            Binding x = get(n);
            if (x == null) continue;
            if (b.length() > 0) b.append(';');
            b.append(n).append('=').append(x.text());
        }
        if (device != null && !device.isBlank()) b.append(";device=").append(device.replace(";", ",").replace("=", "-"));
        return b.toString();
    }

    /** From the settings line; NONE for an empty or unreadable one (nothing guessed). */
    public static RadioControls parse(String line) {
        if (line == null || line.isBlank()) return NONE;
        Map<String, String> m = new LinkedHashMap<>();
        for (String part : line.split(";")) {
            int eq = part.indexOf('=');
            if (eq > 0) m.put(part.substring(0, eq).trim().toLowerCase(Locale.ROOT), part.substring(eq + 1).trim());
        }
        RadioControls c = new RadioControls(m.get("device"), null, null, null, null, null, null, null);
        for (String n : NAMES) {
            String t = m.get(n);
            if (t == null) continue;
            Binding b = Binding.parse(t);
            if (b == null) return NONE; // a damaged line drives nothing
            c = c.with(n, b);
        }
        return c;
    }
}
