package de.droiddrone.pc.rover;

import de.droiddrone.common.CellVolts;
import de.droiddrone.pc.FcTelemetry;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The rover's warnings, from the telemetry the PC already reads (battery voltage, attitude, GPS). They WARN ONLY: nothing
 * here sends anything or stops anything (the pilot: "up to the operator").
 * <ul>
 * <li>BATTERY LOW at {@link CellVolts#LOW} a cell, BATTERY CRITICAL at {@link #CRITICAL_CELL} - the limits the drone side
 * uses (CellVolts; ArduPlan's critical for ArduPilot drones). Round 7: the app sets each rover's own count
 * ({@link #cellCount(int)}, RoverBattery) and that one is used. Without one: a rover's pack is 4S or 6S Li-ion, the count is decided
 * once the voltage has held steady ({@link #STEADY_MS}) - over {@link #FOUR_S_MAX} V a 6S, else a 4S - and kept, as the
 * drone side's CellCount keeps Betaflight's, until the pack is gone (under {@link #UNPLUGGED_V} V, or no word from the
 * rover for {@link #GONE_MS}). A sag under load does not flicker it: a warning comes after {@link #HOLD_MS} at or under its
 * limit and goes after HOLD_MS {@link #RECOVER_V} above it.</li>
 * <li>TILT by the pitch and roll instruments' angles (RoverSettings.tilt: pitch amber 25 / red 30, roll amber 15 / red
 * 20 to start): amber in the warning colour, red in red and blinking.</li>
 * <li>NO GPS: no 3D fix.</li>
 * </ul>
 * Each rover connection has its own (its pack's count). Thread: the window's.
 */
public final class RoverWarnings {
    public static final double CRITICAL_CELL = 3.0;
    /** A full 4S Li-ion is 16.8 V; above this the pack is a 6S (whose empty is 16.8 V). */
    public static final double FOUR_S_MAX = 17.0;
    public static final double UNPLUGGED_V = 9.0;
    public static final long STEADY_MS = 1500, HOLD_MS = 2000, GONE_MS = 5000;
    /** A warning goes once the cell is this much above its limit (for HOLD_MS). */
    public static final double RECOVER_V = 0.1;
    private static final double STEADY_V = 0.15;
    /** Telemetry older than this says nothing (no tilt or GPS warning from it). */
    public static final long FRESH_MS = 2000;

    public enum Level { WARN, ALARM }

    /** blink: shown on and off (TILT past its red angle). */
    public record Warning(String text, Level level, boolean blink) {
        public Warning(String text, Level level) {
            this(text, level, false);
        }
    }

    private int cells;
    private double steadyV = -1;
    private long steadySince, lastSeen = Long.MIN_VALUE / 2;
    /** Each limit's state: since when the cell has been under it (enter), over it (leave); and whether it shows. */
    private final Limit low = new Limit(CellVolts.LOW), critical = new Limit(CRITICAL_CELL);
    /** Round 3: the pitch and roll instruments' amber and red angles (RoverSettings.tilt) - TILT warns by them. */
    private volatile RoverSettings.Tilt tilt = RoverSettings.Tilt.DEFAULT;
    /** The telemetry's own clock (its records' receivedAt): MonoClock's; tests may set another. */
    java.util.function.LongSupplier telemetryClock = de.droiddrone.pc.MonoClock::ms;

    /** The lean that warns, degrees (5..80). */
    /** The angles TILT warns by (null: the defaults). */
    public void tilt(RoverSettings.Tilt t) {
        tilt = t == null ? RoverSettings.Tilt.DEFAULT : t;
    }

    public RoverSettings.Tilt tilt() {
        return tilt;
    }

    /** The pack's cell count as decided (4 or 6), 0 while not known. */
    public synchronized int cells() {
        return cells;
    }

    /**
     * Round 7 (the pilot: "make the battery cell count be a adjustable value"): the rover's count as set (RoverBattery, per
     * rover by its name, 1 - 14) - THE count, never a guess from the voltage; a pack under RoverBattery.NO_PACK_CELL_V a
     * cell is none. 0: not set - the count is decided from the voltage as before (4S or 6S).
     */
    private int setCells;

    public synchronized void cellCount(int n) {
        setCells = Math.max(0, n);
    }

    /** The count set (0: none - decided from the voltage). */
    public synchronized int cellCount() {
        return setCells;
    }

    /**
     * The pack voltage now (NaN or under UNPLUGGED_V: none): the count decided once steady, kept until the pack is gone.
     * With a count set (round 7): that count while there is a pack.
     * @return the count to use, 0 while unknown
     */
    synchronized int cells(double volts, long now) {
        if (setCells > 0) {
            cells = Double.isNaN(volts) || volts / setCells < RoverBattery.NO_PACK_CELL_V ? 0 : setCells;
            return cells;
        }
        if (now - lastSeen > GONE_MS) cells = 0; // no word for a while: a pack may have been swapped
        if (Double.isNaN(volts) || volts < UNPLUGGED_V) {
            cells = 0;
            steadyV = -1;
            return 0;
        }
        lastSeen = now;
        if (Math.abs(volts - steadyV) > STEADY_V) {
            steadyV = volts;
            steadySince = now;
        }
        if (cells == 4 && volts > 4 * (CellVolts.FULL + 0.2)) cells = 0; // impossible for a 4S: count again
        if (cells == 0 && now - steadySince >= STEADY_MS) cells = volts > FOUR_S_MAX ? 6 : 4;
        return cells;
    }

    /** "4S 15.2 V", or "15.2 V" while the count is not known, or null without a voltage. */
    public String batteryText(FcTelemetry t) {
        FcTelemetry.Battery b = t == null ? null : t.getBattery();
        if (b == null || b.volts() <= 0) return null;
        int c = cells();
        return (c > 0 ? c + "S " : "") + String.format(Locale.ROOT, "%.1f V", b.volts());
    }

    /**
     * The warnings now, the worst first (an empty list: none). Reads only.
     * @param now the battery's delays' clock (DriveInput's); the telemetry's freshness is judged on its own clock
     */
    public List<Warning> now(FcTelemetry t, long now) {
        List<Warning> out = new ArrayList<>(3);
        if (t == null) return out;
        FcTelemetry.Battery b = t.getBattery();
        int c = cells(b == null ? Double.NaN : b.volts(), now);
        double cell = c > 0 ? b.volts() / c : Double.NaN;
        boolean crit = critical.judge(cell, now), lowNow = low.judge(cell, now);
        if (crit) out.add(new Warning("BATTERY CRITICAL", Level.ALARM));
        else if (lowNow) out.add(new Warning("BATTERY LOW", Level.WARN));
        FcTelemetry.Attitude a = t.getAttitude();
        long telemetryNow = telemetryClock.getAsLong();
        if (a != null && telemetryNow - a.receivedAt() <= FRESH_MS) {
            // round 3: by the instruments' thresholds - pitch or roll past its red angle: TILT red and blinking; past its
            // amber angle: TILT in the warning colour (warn only)
            RoverSettings.Tilt t2 = tilt;
            double p = Math.abs(a.pitchDeg()), rl = Math.abs(a.rollDeg());
            if (p >= t2.pitchAlarmDeg() || rl >= t2.rollAlarmDeg()) out.add(new Warning("TILT", Level.ALARM, true));
            else if (p >= t2.pitchWarnDeg() || rl >= t2.rollWarnDeg()) out.add(new Warning("TILT", Level.WARN));
        }
        FcTelemetry.Status st = t.getStatus();
        if (st != null && telemetryNow - st.receivedAt() <= FRESH_MS) {
            FcTelemetry.Gps g = t.getGps();
            if (g == null || g.fix() < 2) out.add(new Warning("NO GPS", Level.WARN));
        }
        return out;
    }

    /** Lean from upright, degrees: roll and pitch together. */
    static double tilt(double rollDeg, double pitchDeg) {
        double c = Math.cos(Math.toRadians(rollDeg)) * Math.cos(Math.toRadians(pitchDeg));
        return Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, c))));
    }

    /** One battery limit with its delays: on after HOLD_MS at or under, off after HOLD_MS RECOVER_V above. */
    private static final class Limit {
        final double at;
        long underSince = -1, overSince = -1;
        boolean on;

        Limit(double at) {
            this.at = at;
        }

        synchronized boolean judge(double cell, long now) {
            if (Double.isNaN(cell)) {
                underSince = overSince = -1;
                on = false;
                return false;
            }
            if (cell <= at) {
                overSince = -1;
                if (underSince < 0) underSince = now;
                if (now - underSince >= HOLD_MS) on = true;
            } else if (cell > at + RECOVER_V) {
                underSince = -1;
                if (overSince < 0) overSince = now;
                if (now - overSince >= HOLD_MS) on = false;
            } else {
                underSince = -1;
                overSince = -1; // in between: as it is
            }
            return on;
        }
    }
}
