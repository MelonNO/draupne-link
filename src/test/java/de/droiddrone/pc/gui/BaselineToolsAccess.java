package de.droiddrone.pc.gui;

import de.droiddrone.pc.map.MapGraphics;
import de.droiddrone.pc.map.Mercator;

import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 2026-11-30 baseline (AREA C, the tools): what the bench's baseline scenes of the map tools, the menus and the
 * flights window read of the app's state - the map's tool, drawings, measurement, radio horizon, coverage, airspace;
 * a MAP TOOLS button lit or not; a MENU switch's position and its slide; a choice row's segment. Read only, never
 * behaviour: every scene presses the real controls and reads here what a pilot sees on them.
 */
public final class BaselineToolsAccess {
    private BaselineToolsAccess() {
    }

    // ------------------------------------------------------------------ the map (MapView)

    private static MapView view(Component map) {
        if (!(map instanceof MapView v)) throw new IllegalArgumentException("No map: " + map);
        return v;
    }

    /** The map's tool now: NONE, RULER, LINE, AREA, ARROW, SYMBOL, EXPORT_BOX, ERASER, HORIZON, SEARCH, ROUTE. */
    public static String tool(Component map) {
        return view(map).tool().name();
    }

    /** The drawings on the map (its graphics, graphics.kml), each in one line: kind, colour, width, fill, symbol, points. */
    public static List<String> drawings(Component map) {
        List<String> out = new ArrayList<>();
        MapGraphics g = view(map).graphics();
        if (g == null) return out;
        for (MapGraphics.Item it : g.list()) out.add(describe(it));
        return out;
    }

    static String describe(MapGraphics.Item it) {
        StringBuilder s = new StringBuilder(it.kind().name()).append(' ').append(it.name());
        s.append(String.format(Locale.ROOT, " colour=#%06x width=%d filled=%b closed=%b", it.colorRgb() & 0xFFFFFF, it.widthPx(), it.filled(), it.closed()));
        if (it.unit() != null) s.append(" unit=").append(it.unit().name());
        if (it.affiliation() != null) s.append(" affiliation=").append(it.affiliation().name());
        if (it.echelon() != null) s.append(" echelon=").append(it.echelon().name());
        s.append(" points=").append(it.points().size());
        if (!it.points().isEmpty()) {
            MapGraphics.LatLon p = it.points().get(0);
            s.append(String.format(Locale.ROOT, " first=%.5f,%.5f", p.lat(), p.lon()));
        }
        return s.toString();
    }

    /** The points of the drawing n (0 = the oldest): {lat, lon} each. */
    public static List<double[]> drawingPoints(Component map, int n) {
        List<double[]> out = new ArrayList<>();
        MapGraphics g = view(map).graphics();
        if (g == null || g.list().size() <= n) return out;
        for (MapGraphics.LatLon p : g.list().get(n).points()) out.add(new double[]{p.lat(), p.lon()});
        return out;
    }

    /** The measurement on the map now (the ruler's, not kept): its points; empty: none. */
    public static List<double[]> measurement(Component map) {
        List<double[]> out = new ArrayList<>();
        MapGraphics.Item m = view(map).currentMeasurement();
        if (m != null) for (MapGraphics.LatLon p : m.points()) out.add(new double[]{p.lat(), p.lon()});
        return out;
    }

    /** The measurement's length along its points, metres; 0 when there is none. */
    public static double measurementM(Component map) {
        List<double[]> p = measurement(map);
        double m = 0;
        for (int i = 1; i < p.size(); i++) m += Mercator.distanceM(p.get(i - 1)[0], p.get(i - 1)[1], p.get(i)[0], p.get(i)[1]);
        return m;
    }

    /** The measurement on the map now in one line (as {@link #drawings}: closed=true when its loop was closed); null: none. */
    public static String measurementLine(Component map) {
        MapGraphics.Item m = view(map).currentMeasurement();
        return m == null ? null : describe(m);
    }

    /** The points of the line, arrow, ruler or route being drawn now (before its double-click); 0 when none. */
    public static int pointsBeingDrawn(Component map) {
        return field(view(map), "drawing") instanceof List<?> l ? l.size() : 0;
    }

    /** The cross on RADIO HORIZON's label (a click there removes the mast), in the map's pixels; null: none drawn. */
    public static java.awt.Rectangle horizonCross(Component map) {
        return view(map).horizonCross();
    }

    /** A colour swatch of MAP TOOLS chosen (framed white): its colour for the next drawing, its affiliation for the next symbol. */
    public static boolean swatchChosen(Component swatch) {
        return Boolean.TRUE.equals(field(swatch, "chosen"));
    }

    /** The ruler's line as the map writes a distance ("1.23 KM", "450 M"). */
    public static String distanceText(double m) {
        return MapView.distanceText(m);
    }

    /** RADIO HORIZON's mast {lat, lon}; null: none placed. */
    public static double[] horizonMast(Component map) {
        MapGraphics.LatLon m = view(map).horizonMast();
        return m == null ? null : new double[]{m.lat(), m.lon()};
    }

    /** RADIO HORIZON worked out: the ground at the mast in metres; NaN while there is no result. */
    public static double horizonGroundM(Component map) {
        de.droiddrone.pc.map.RadioHorizon.Result r = view(map).horizon();
        return r == null ? Double.NaN : r.groundM();
    }

    /** GCS SEARCH's wanted area; null: none. */
    public static double[] searchArea(Component map) {
        return view(map).searchArea();
    }

    /** The tools' overlays (radio horizon, search, measurement) shown: only while MAP TOOLS > TOOLS is out. */
    public static boolean overlaysShown(Component map) {
        return view(map).toolOverlaysShown();
    }

    public static boolean coverageOn(Component map) {
        return view(map).coverageOn();
    }

    /** COVERAGE's line on the map ("Computing...", why nothing is estimated); null when off. */
    public static String coverageStatus(Component map) {
        return view(map).coverageStatus();
    }

    /** The airspace drawn on the map: "KIND name" each. */
    public static List<String> airspaceShown(Component map) {
        List<String> out = new ArrayList<>();
        for (de.droiddrone.pc.map.Airspace a : view(map).airspaceShown()) out.add(a.kind().name() + " " + a.name());
        return out;
    }

    /** The middle {lat, lon} of the airspace area n drawn now; null: none. */
    public static double[] airspaceMiddle(Component map, int n) {
        List<de.droiddrone.pc.map.Airspace> shown = view(map).airspaceShown();
        return shown.size() <= n ? null : shown.get(n).middle();
    }

    public static boolean tracksShown(Component map) {
        return view(map).tracksShown();
    }

    public static boolean pathsShown(Component map) {
        return view(map).pathsShown();
    }

    public static double zoom(Component map) {
        return view(map).zoom();
    }

    /** The place in the middle of the map {lat, lon}. */
    public static double[] centre(Component map) {
        MapView v = view(map);
        return v.toLatLon(v.getWidth() / 2, v.getHeight() / 2);
    }

    /** The map's picture now (TileSource's name: KARTVERKET_TOPO, WORLD_TOPO, KARTVERKET_RASTER, SATELLITE, OSM). */
    public static String source(Component map) {
        return view(map).source().name();
    }

    public static boolean following(Component map) {
        return view(map).isFollowing();
    }

    /** The map's pins (the pilot's, and the tour's examples while it runs): "name lat lon" each. */
    public static List<String> pins(Component map) {
        List<String> out = new ArrayList<>();
        for (de.droiddrone.pc.map.Pins.Pin p : view(map).allPins()) out.add(String.format(Locale.ROOT, "%s %.5f %.5f", p.name(), p.lat(), p.lon()));
        return out;
    }

    /** OBSERVATION's tiles drawn on this map (a cone and a numbered marker each); 0: none. */
    public static int observedOnMap(Component map) {
        return field(view(map), "observed") instanceof List<?> l ? l.size() : 0;
    }

    /** PREVIOUS FLIGHTS' ON MAP: a flight drawn on this map. */
    public static boolean hasOldTrack(Component map) {
        return view(map).hasOldTrack();
    }

    // ------------------------------------------------------------------ MAP TOOLS (MapToolsPanel)

    /** The map window's MAP TOOLS panel; null: none in it. */
    public static Component toolsPanel(Container in) {
        return find(in, MapToolsPanel.class);
    }

    /** The list out beside MAP TOOLS' strip (DRAW, TOOLS, DATA); null: none out. */
    public static String toolsGroup(Component panel) {
        MapToolsPanel.Group g = ((MapToolsPanel) panel).group();
        return g == null ? null : g.name();
    }

    public static boolean toolsOpen(Component panel) {
        return ((MapToolsPanel) panel).isOpen();
    }

    /** A MAP TOOLS button lit (its tool on, its toggle shown): the accent behind its words, as MapToolsPanel.lit paints it. */
    public static boolean lit(Component button) {
        return Theme.ACCENT.equals(button.getBackground());
    }

    /** The app's accent red (#e31b23): a lit button's ground, a chosen segment, a switch that is on. */
    public static Color accent() {
        return Theme.ACCENT;
    }

    /** The colour the app writes BAD things in (#ff5a4e): an unreadable position's line. */
    public static Color bad() {
        return Theme.BAD;
    }

    /** A sliding part's share out (MapToolsPanel.SlideOut: 0 in .. 1 out); -1 for anything else. */
    public static float slideShown(Component c) {
        return c instanceof MapToolsPanel.SlideOut s ? s.shown() : -1;
    }

    /** The SlideOut that holds this component (a tool's fields); null: none. */
    public static Component slideOf(Component c) {
        for (Component p = c; p != null; p = p.getParent()) if (p instanceof MapToolsPanel.SlideOut) return p;
        return null;
    }

    // ------------------------------------------------------------------ MENU's rows (MenuRows)

    /** A MENU switch row's state: true on, false off; null for a row that is no switch. */
    public static Boolean switchOn(Component row) {
        return row instanceof MenuRows.SwitchRow ? (Boolean) field(row, "on") : null;
    }

    /** A switch row's knob while it slides: 0 off .. 1 on; -1 for a row that is no switch. */
    public static float switchKnob(Component row) {
        return row instanceof MenuRows.SwitchRow ? (Float) field(row, "knob") : -1;
    }

    /** A choice row's chosen segment (0 = the first); -1 for a row that is no choice row. */
    public static int choiceSelected(Component row) {
        return row instanceof MenuRows.ChoiceRow ? (Integer) field(row, "selected") : -1;
    }

    /** VIDEO &gt; Motion detection's segments (OFF .. HIGH), as its choice row paints them. */
    public static String[] detectionLevels() {
        return DetectionController.DETECTION_LEVELS.clone();
    }

    /** MENU's slide (SlideMenu): 0 shut .. 1 open; -1 for anything else. */
    public static float menuSlide(Component c) {
        return c instanceof SlideMenu ? (Float) field(c, "progress") : -1;
    }

    // ------------------------------------------------------------------ the setup guides' check rows (CheckRow)

    /** The check row of a window whose title is this (as shown, any case); null: none showing. */
    public static Component checkRow(Container in, String title) {
        List<CheckRow> rows = new ArrayList<>();
        all(in, CheckRow.class, rows);
        for (CheckRow r : rows) {
            if (!r.isShowing()) continue;
            Object t = field(r, "title");
            if (t instanceof javax.swing.JLabel l && title.equalsIgnoreCase(plain(l.getText()))) return r;
        }
        return null;
    }

    /** A check row's light: OK, WARN, BAD, PENDING, INFO, TODO; null for anything else. */
    public static String rowState(Component row) {
        return row instanceof CheckRow r ? r.getState().name() : null;
    }

    /** A check row's line under its title, as words (no tags). */
    public static String rowDetail(Component row) {
        Object d = row instanceof CheckRow ? field(row, "detail") : null;
        return d instanceof javax.swing.text.JTextComponent t ? plain(t.getText()) : "";
    }

    static String plain(String s) {
        if (s == null) return "";
        return s.replaceAll("(?i)<br\\s*/?>", " ").replaceAll("<[^>]*>", "").replace("&nbsp;", " ").replace("&amp;", "&")
                .replace("&lt;", "<").replace("&gt;", ">").replaceAll("\\s+", " ").trim();
    }

    static <T> void all(Component c, Class<T> type, List<T> out) {
        if (type.isInstance(c)) out.add(type.cast(c));
        if (c instanceof Container k) for (Component x : k.getComponents()) all(x, type, out);
    }

    // ------------------------------------------------------------------ helpers

    static <T> T find(Component c, Class<T> type) {
        if (type.isInstance(c)) return type.cast(c);
        if (c instanceof Container k) {
            for (Component x : k.getComponents()) {
                T found = find(x, type);
                if (found != null) return found;
            }
        }
        return null;
    }

    /** A private field's value (the state the painting uses is kept in no other place); null when it isn't there. */
    static Object field(Object o, String name) {
        for (Class<?> k = o.getClass(); k != null; k = k.getSuperclass()) {
            try {
                Field f = k.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(o);
            } catch (NoSuchFieldException e) {
                // its parent's
            } catch (IllegalAccessException e) {
                return null;
            }
        }
        return null;
    }
}
