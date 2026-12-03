package de.droiddrone.pc.rover;

import de.droiddrone.pc.FcTelemetry;

import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Round 7 (the pilot: "make the battery cell count be a adjustable value. Show the per cell count in the top left and
 * also show a battery % meter. &lt;3V is 0% &gt;4.1 is 100%"): a rover's pack by its cells. The count is set per rover
 * (by its name, in this PC's settings: {@link #key}), 1 - 14, 4 when not set - for a rover it is THE count, never a guess
 * from the voltage. The per cent is a straight line between the pilot's two figures (Li-ion). Pure, apart from reading
 * the telemetry it is given. A drone's cell counting (FcTelemetry, CellCount) is not touched.
 */
public final class RoverBattery {
    public static final int MIN_CELLS = 1, MAX_CELLS = 14, DEFAULT_CELLS = 4;
    /** The pilot's figures: at or under this a cell is 0 %, at or over FULL_CELL_V 100 %. */
    public static final double EMPTY_CELL_V = 3.00, FULL_CELL_V = 4.10;
    /** Under this a cell is no pack at all (the flight controller on USB, no battery plugged): no reading. */
    public static final double NO_PACK_CELL_V = 2.0;
    /** Nothing from the flight controller for this long: the voltage is old (the base OSD's limit too). */
    public static final long STALE_MS = 2000;

    private RoverBattery() {
    }

    /** This PC's settings key for a rover's cell count. */
    public static String key(String rover) {
        return "rover.battery." + rover + ".cells";
    }

    /** A rover's cell count from this PC's settings: 1 - 14 (a number out of range is brought in), 4 when not set or broken. */
    public static int cells(Function<String, String> settings, String rover) {
        String v = rover == null || settings == null ? null : settings.apply(key(rover));
        if (v == null || v.isBlank()) return DEFAULT_CELLS;
        try {
            return clamp(Integer.parseInt(v.trim()));
        } catch (NumberFormatException e) {
            return DEFAULT_CELLS;
        }
    }

    /** The settings line that keeps this count for this rover. */
    public static Map<String, String> setting(String rover, int cells) {
        return Map.of(key(rover), Integer.toString(clamp(cells)));
    }

    public static int clamp(int cells) {
        return Math.max(MIN_CELLS, Math.min(MAX_CELLS, cells));
    }

    /** The charge in %: 0 at or under 3.00 V a cell, 100 at or over 4.10 V, straight between; -1 for an unknown voltage. */
    public static int percent(double cellVolts) {
        if (Double.isNaN(cellVolts)) return -1;
        double f = (cellVolts - EMPTY_CELL_V) / (FULL_CELL_V - EMPTY_CELL_V);
        return (int) Math.round(Math.max(0, Math.min(1, f)) * 100);
    }

    /**
     * The pack now, per cell. cellVolts NaN: no reading (no battery record, no voltage, no count, no pack). stale: old
     * (the flight controller lost, or nothing from it for {@link #STALE_MS}) - the meter then says "--", never 0 %.
     */
    public record Reading(double cellVolts, boolean stale) {
        public static final Reading NONE = new Reading(Double.NaN, true);

        public boolean known() {
            return !Double.isNaN(cellVolts);
        }

        /** The meter's figure: -1 while there is no fresh reading. */
        public int percent() {
            return known() && !stale ? RoverBattery.percent(cellVolts) : -1;
        }

        /** "3.87V"; "-.--V" with no reading (an old one keeps its figure: shown as stale). */
        public String voltsText() {
            return known() ? String.format(Locale.ROOT, "%.2fV", cellVolts) : "-.--V";
        }

        /** "79%"; "--%" with no fresh reading. */
        public String percentText() {
            int p = percent();
            return p < 0 ? "--%" : p + "%";
        }
    }

    /** The reading from the link's telemetry (null: none) with this many cells (under 1: not known). */
    public static Reading read(FcTelemetry t, int cells, boolean fcLost, long nowMs) {
        FcTelemetry.Battery b = t == null ? null : t.getBattery();
        if (b == null || cells < MIN_CELLS || !(b.volts() > 0)) return Reading.NONE;
        double cell = b.volts() / cells;
        if (cell < NO_PACK_CELL_V) return Reading.NONE;
        return new Reading(cell, fcLost || t.msSinceFcData(nowMs) > STALE_MS);
    }
}
