package de.droiddrone.pc.gui;

import de.droiddrone.common.CellVolts;
import de.droiddrone.pc.rover.RoverBattery;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverOsdElement;
import de.droiddrone.pc.rover.RoverWarnings;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.geom.Rectangle2D;
import java.util.List;

/**
 * Round 7 (the pilot: "Show the per cell count in the top left and also show a battery % meter"): two movable OSD
 * elements of a rover, in the base OSD's own text (round 5: the Betaflight OSD style - the value font, outlined, no tile):
 * the volts per cell ("3.87V/CELL": the pack over the rover's cell count, {@link RoverBattery}) and a meter (a bar and
 * "79%": 0 % at 3.00 V a cell, 100 % at 4.10 V). Default place: top left, right of the base OSD's battery (which keeps
 * the pack's volts, mAh and amps - no value twice), clear of the heading strip. Movable, sized, on / off in the OSD
 * editor's ROVER section. The colour follows the rover's battery warnings (LOW at 3.2 V a cell, CRITICAL at 3.0);
 * an old or missing voltage is drawn grey, the meter then says "--" (never 0 %). Never on a drone's video.
 */
final class RoverBatteryOsd {
    private RoverBatteryOsd() {
    }

    static final String CELL_VOLTS = "roverCellVolts", METER = "roverBatteryMeter";
    /** The default place (fractions of the picture; x the boxes' left edge, y their top) and the boxes' shape. */
    static final double X = 0.19, VOLTS_Y = 0.03, METER_Y = 0.075, HEIGHT_SHARE = 0.036, VOLTS_ASPECT = 4.4, METER_ASPECT = 5.4;
    /** The editor's sample: a 4S pack at 15.48 V. */
    static final RoverBattery.Reading SAMPLE = new RoverBattery.Reading(3.87, false);

    static List<RoverOsdElement> elements() {
        return List.of(
                new RoverOsdElement(CELL_VOLTS, "Rover: volts per cell", "The pack's volts over the rover's cell count "
                        + "(ROVER > WARNINGS > Battery cells). Grey when old.", true, X, VOLTS_Y, HEIGHT_SHARE, VOLTS_ASPECT, true, null,
                        (g, box, c) -> paintVolts(g, box, reading(c))),
                new RoverOsdElement(METER, "Rover: battery %", "0 % at 3.00 V a cell, 100 % at 4.10 V. -- when the voltage is old.",
                        true, X, METER_Y, HEIGHT_SHARE, METER_ASPECT, true, null, (g, box, c) -> paintMeter(g, box, reading(c))));
    }

    /** The reading for a painter: the editor's sample, else the link's telemetry over this connection's rover's count. */
    static RoverBattery.Reading reading(RoverOsdElement.Context c) {
        if (c.preview()) return SAMPLE;
        RoverDriving d = c.driving();
        return RoverBattery.read(c.telemetry(), d == null ? 0 : d.cells(), c.fcLost(), c.nowMs());
    }

    /** The figures' colour: grey when old or missing, red at CRITICAL, the warning colour at LOW, else white. */
    static Color textColor(RoverBattery.Reading r) {
        if (!r.known() || r.stale()) return Theme.MUTED;
        if (r.cellVolts() <= RoverWarnings.CRITICAL_CELL) return OsdRenderer.RED;
        if (CellVolts.low(r.cellVolts())) return OsdRenderer.YELLOW;
        return OsdRenderer.WHITE;
    }

    /** The bar's fill colour: none (null) when old or missing; red, the warning colour or green as the figures. */
    static Color barColor(RoverBattery.Reading r) {
        if (!r.known() || r.stale()) return null;
        if (r.cellVolts() <= RoverWarnings.CRITICAL_CELL) return OsdRenderer.RED;
        if (CellVolts.low(r.cellVolts())) return OsdRenderer.YELLOW;
        return Theme.OK;
    }

    /** The value font for this box (the base OSD's 18 px at 720 for a box of normal size). */
    private static Font font(Rectangle2D box, float share) {
        return Theme.monoFont(Font.BOLD, (float) (box.getHeight() * share));
    }

    /** "3.87V" in the value font, "/CELL" smaller after it, from the box's left edge, its baseline low in the box. */
    static void paintVolts(Graphics2D g0, Rectangle2D box, RoverBattery.Reading r) {
        Graphics2D g = Theme.smooth((Graphics2D) g0.create());
        try {
            g.clip(box);
            Font big = font(box, 0.70f), small = Theme.headingFont((float) (box.getHeight() * 0.50));
            g.setFont(big);
            FontMetrics fm = g.getFontMetrics();
            float x = (float) box.getX() + 2, base = baseline(box, fm);
            String v = r.voltsText();
            Color c = textColor(r);
            OsdRenderer.outlined(g, v, x, base, c);
            g.setFont(small);
            OsdRenderer.outlined(g, "/CELL", x + fm.stringWidth(v) + 3, base, r.known() && !r.stale() ? OsdRenderer.WHITE : Theme.MUTED);
        } finally {
            g.dispose();
        }
    }

    /** The bar (outlined as the base OSD's battery bar) and the figure in %, side by side across the box. */
    static void paintMeter(Graphics2D g0, Rectangle2D box, RoverBattery.Reading r) {
        Graphics2D g = Theme.smooth((Graphics2D) g0.create());
        try {
            g.clip(box);
            float h = (float) box.getHeight();
            float bw = h * 2.8f, bh = Math.max(4f, h * 0.42f), bx = (float) box.getX() + 2, by = (float) box.getCenterY() - bh / 2;
            g.setColor(new Color(0, 0, 0, 200));
            g.fill(new Rectangle2D.Float(bx, by, bw, bh));
            Color fill = barColor(r);
            int p = r.percent();
            if (fill != null && p > 0) {
                g.setColor(fill);
                g.fill(new Rectangle2D.Float(bx, by, bw * p / 100f, bh));
            }
            g.setColor(fill == null ? Theme.MUTED : OsdRenderer.WHITE);
            g.setStroke(new BasicStroke(Math.max(1f, h / 26f)));
            g.draw(new Rectangle2D.Float(bx, by, bw, bh));
            g.setFont(font(box, 0.70f));
            FontMetrics fm = g.getFontMetrics();
            OsdRenderer.outlined(g, r.percentText(), bx + bw + h * 0.3f, baseline(box, fm), textColor(r));
        } finally {
            g.dispose();
        }
    }

    /** A line's baseline that centres its capitals in the box. */
    private static float baseline(Rectangle2D box, FontMetrics fm) {
        return (float) (box.getCenterY() + (fm.getAscent() - fm.getDescent()) / 2.0);
    }
}
