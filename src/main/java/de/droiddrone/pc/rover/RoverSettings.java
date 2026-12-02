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

    public int tiltDeg() {
        return tiltDeg;
    }

    public void tiltDeg(int deg) {
        tiltDeg = Math.max(5, Math.min(80, deg));
        save.accept(Map.of(TILT_KEY, Integer.toString(tiltDeg)));
    }
}
