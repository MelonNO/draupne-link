package de.droiddrone.pc.rover;

import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * This PC's own rover settings, kept in the app's settings file: the radio's assignment (CONTROLS), the pad's trigger
 * curve and steering expo, the tilt that warns. Read once, kept here parsed (the joystick thread reads them every poll),
 * written through on a change. Thread-safe.
 */
public final class RoverSettings {
    public static final String TRIGGER_CURVE_KEY = "rover.pad.triggerCurve", STEER_EXPO_KEY = "rover.pad.steerExpo",
            TILT_KEY = "rover.tiltWarnDeg";

    private final Function<String, String> get;
    private final Consumer<Map<String, String>> save;
    private volatile RadioControls radio;
    private volatile PadMapper.Curves curves;
    private volatile int tiltDeg;
    private volatile Tilt tilt;

    /**
     * Round 3 (the pilot, 2 Dec): the OSD's pitch and roll instruments turn amber from the warn angle and red from the
     * alarm angle, degrees - pitch 25 / 30, roll 10 less (15 / 20) to start; placeholders the pilot sets in ROVER
     * calibration. Warnings only: nothing stops or moves the rover by them.
     */
    public record Tilt(int pitchWarnDeg, int pitchAlarmDeg, int rollWarnDeg, int rollAlarmDeg) {
        public static final Tilt DEFAULT = new Tilt(25, 30, 15, 20);
        public static final int MIN_DEG = 5, MAX_DEG = 80;

        /** In range (5..80) and each alarm above its warn (by at least one degree). */
        public Tilt {
            pitchWarnDeg = clamp(pitchWarnDeg, MIN_DEG, MAX_DEG - 1);
            pitchAlarmDeg = clamp(pitchAlarmDeg, pitchWarnDeg + 1, MAX_DEG);
            rollWarnDeg = clamp(rollWarnDeg, MIN_DEG, MAX_DEG - 1);
            rollAlarmDeg = clamp(rollAlarmDeg, rollWarnDeg + 1, MAX_DEG);
        }

        private static int clamp(int v, int lo, int hi) {
            return Math.max(lo, Math.min(hi, v));
        }
    }

    public static final String PITCH_WARN_KEY = "rover.tilt.pitchWarnDeg", PITCH_ALARM_KEY = "rover.tilt.pitchAlarmDeg",
            ROLL_WARN_KEY = "rover.tilt.rollWarnDeg", ROLL_ALARM_KEY = "rover.tilt.rollAlarmDeg";

    /**
     * @param get  a setting's text ("" or null: not set)
     * @param save writes settings (in memory at once, the file later)
     */
    public RoverSettings(Function<String, String> get, Consumer<Map<String, String>> save) {
        this.get = get == null ? k -> null : get;
        this.save = save == null ? m -> { } : save;
        radio = RadioControls.parse(this.get.apply(RadioControls.KEY));
        curves = new PadMapper.Curves(number(TRIGGER_CURVE_KEY, 0), number(STEER_EXPO_KEY, 0));
        tiltDeg = (int) Math.round(number(TILT_KEY, RoverWarnings.TILT_DEFAULT_DEG));
        Tilt d = Tilt.DEFAULT;
        tilt = new Tilt((int) Math.round(number(PITCH_WARN_KEY, d.pitchWarnDeg())), (int) Math.round(number(PITCH_ALARM_KEY, d.pitchAlarmDeg())),
                (int) Math.round(number(ROLL_WARN_KEY, d.rollWarnDeg())), (int) Math.round(number(ROLL_ALARM_KEY, d.rollAlarmDeg())));
    }

    /** The pitch and roll instruments' warn and alarm angles (round 3). */
    public Tilt tilt() {
        return tilt;
    }

    public void tilt(Tilt t) {
        tilt = t == null ? Tilt.DEFAULT : t;
        save.accept(Map.of(PITCH_WARN_KEY, Integer.toString(tilt.pitchWarnDeg()), PITCH_ALARM_KEY, Integer.toString(tilt.pitchAlarmDeg()),
                ROLL_WARN_KEY, Integer.toString(tilt.rollWarnDeg()), ROLL_ALARM_KEY, Integer.toString(tilt.rollAlarmDeg())));
    }

    /** Nothing kept anywhere (tests, a window without settings). */
    public static RoverSettings inMemory() {
        java.util.Map<String, String> m = new java.util.concurrent.ConcurrentHashMap<>();
        return new RoverSettings(m::get, m::putAll);
    }

    private double number(String key, double fallback) {
        String t = get.apply(key);
        if (t == null || t.isBlank()) return fallback;
        try {
            double v = Double.parseDouble(t.trim());
            return Double.isFinite(v) ? v : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /**
     * Review R4-7: the drone side's frozen-radio stop (radio.frozenStopS, 0 = off, as PcConfig reads it), for a radio
     * driving a rover by its CONTROLS assignment - whose frames reach the RC session as stand-ins, which it never judges
     * frozen. Milliseconds; read each time (rarely).
     */
    public long frozenStopMs() {
        double s = number("radio.frozenStopS", 0);
        return Math.round(Math.max(0, Math.min(600, s)) * 1000);
    }

    public RadioControls radio() {
        return radio;
    }

    public void radio(RadioControls c) {
        radio = c == null ? RadioControls.NONE : c;
        save.accept(Map.of(RadioControls.KEY, radio.format()));
    }

    /** The pad's trigger curve and steering expo (0: straight, as the first test build drove). */
    public PadMapper.Curves curves() {
        return curves;
    }

    public void curves(PadMapper.Curves c) {
        curves = c == null ? PadMapper.Curves.STRAIGHT : c;
        save.accept(Map.of(TRIGGER_CURVE_KEY, String.format(java.util.Locale.ROOT, "%.2f", curves.trigger()),
                STEER_EXPO_KEY, String.format(java.util.Locale.ROOT, "%.2f", curves.steer())));
    }

    /** Another of this PC's rover settings kept in the same file (the camera's mast height). */
    public void saveOther(Map<String, String> values) {
        if (values != null && !values.isEmpty()) save.accept(values);
    }

    public int tiltDeg() {
        return tiltDeg;
    }

    public void tiltDeg(int deg) {
        tiltDeg = Math.max(5, Math.min(80, deg));
        save.accept(Map.of(TILT_KEY, Integer.toString(tiltDeg)));
    }
}
