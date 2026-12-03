package de.droiddrone.pc.gui;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Which OSD elements are on and where they are (SETTINGS > OSD). Immutable: the editor makes a new one for every change
 * and hands it to the video view, which paints with whatever layout it has. Stored in the settings file as
 * {@code osd.<key> = on|off,x,y}; a missing or broken entry means the element's default.
 * <p>
 * Round 3: also the rover's movable elements ({@link RoverOsdItems}, declared by the rover's screen parts), kept apart
 * from the drone's: stored only once moved, switched or sized ({@code osd.<key> = on|off,x,y,size} for a sized one), shown
 * only in a ground vehicle's layout ({@link #forGround}) - a drone's layout and its saved lines are as they were.
 */
final class OsdLayout {
    enum Align { LEFT, CENTER, RIGHT }

    /**
     * x, y: fractions of the picture, see {@link OsdElement}. size: {@link #SIZE_NORMAL}, except a sized rover element's
     * ({@link OsdItem#sized}), which may be {@link #SIZE_SMALL} or {@link #SIZE_LARGE}.
     */
    record Placement(boolean on, double x, double y, int size) {
        Placement(boolean on, double x, double y) {
            this(on, x, y, SIZE_NORMAL);
        }

        /** Left third: left-aligned at x; right third: right-aligned at x; between: centred on x. */
        Align align() {
            return x < 1 / 3.0 ? Align.LEFT : x > 2 / 3.0 ? Align.RIGHT : Align.CENTER;
        }
    }

    static final String KEY_PREFIX = "osd.";
    /** A sized element's size: small, normal, large (round 3, the rover's dials and lights). */
    static final int SIZE_SMALL = 0, SIZE_NORMAL = 1, SIZE_LARGE = 2;
    static final String[] SIZE_WORDS = {"small", "normal", "large"};
    private static final OsdLayout DEFAULTS = new OsdLayout(defaultPlacements());

    private final Map<OsdElement, Placement> placements;
    /** Round 3: the rover elements placed apart from their default (by key); the others are at their default. */
    private final Map<String, Placement> extras;

    /** Rover work: the layout of a ground vehicle's OSD (forGround) - its timer says DRIVE. */
    private boolean ground;

    /** Rover work: this is a ground vehicle's layout. */
    boolean ground() {
        return ground;
    }

    private OsdLayout(Map<OsdElement, Placement> placements) {
        this(placements, Map.of());
    }

    private OsdLayout(Map<OsdElement, Placement> placements, Map<String, Placement> extras) {
        this.placements = placements;
        this.extras = extras;
    }

    static OsdLayout defaults() {
        return DEFAULTS;
    }

    static Placement defaultPlacement(OsdElement e) {
        return new Placement(e.defaultOn, e.defaultX, e.defaultY);
    }

    /**
     * Any item's default: a drone element's as above, a rover element's as its part declared it - round 6: or where the
     * pilot has placed it on his screen ({@link #PILOT_ROVER_DEFAULTS}).
     */
    static Placement defaultPlacement(OsdItem i) {
        if (i instanceof OsdElement e) return defaultPlacement(e);
        RoverOsdItems.Item r = (RoverOsdItems.Item) i;
        double[] pilot = PILOT_ROVER_DEFAULTS.get(r.key());
        if (pilot != null) return new Placement(r.e().defaultOn(), pilot[0], pilot[1]);
        return new Placement(r.e().defaultOn(), r.e().x(), r.e().y());
    }

    /**
     * Round 6 (the pilot: "use the current OSD layout as the standard"): his screen's layout of 2 Dec 22:32
     * (round6\pilot-osd-layout.properties) as the rover elements' defaults - every drone element's default already
     * equals his line; the elements round 6 replaced take his nearest placing (the warnings box his NOT ARMED hint's
     * place: RoverDriveElements.WARNINGS_X / _Y; the ring his roverLock's). {x, y} as the settings line stores them.
     */
    static final Map<String, double[]> PILOT_ROVER_DEFAULTS = Map.of(
            "roverLock", new double[]{0.55938, 0.14444},
            "roverWords", new double[]{0.98750, 0.28889},
            "roverAutoStatus", new double[]{0.50000, 0.76111},
            "roverYaw", new double[]{0.50000, 0.77778},
            "roverPitch", new double[]{0.34375, 0.77778},
            "roverRoll", new double[]{0.73438, 0.77778});

    private static Map<OsdElement, Placement> defaultPlacements() {
        Map<OsdElement, Placement> map = new EnumMap<>(OsdElement.class);
        for (OsdElement e : OsdElement.values()) map.put(e, defaultPlacement(e));
        return map;
    }

    /**
     * Round 11 (the pilot: "Age sticks from OSD", for rovers and drones): PICTURE AGE and STICKS AGE are off by default
     * now. A file saved before has their lines "on" (every element's line is saved), so while this mark is missing a
     * saved "on" of theirs is read as off. The window writes the mark at its first start ({@link #agesOffDue},
     * {@link #agesOff}), so what the pilot chooses after that is kept.
     */
    static final String AGES_OFF_KEY = KEY_PREFIX + "agesOff";
    static final java.util.Set<OsdElement> AGES = java.util.EnumSet.of(OsdElement.PICTURE_AGE, OsdElement.STICKS_AGE);

    /** The settings file has not had the change yet (no mark). */
    static boolean agesOffDue(Function<String, String> settings) {
        return !"done".equals(settings.apply(AGES_OFF_KEY));
    }

    /** The lines the change writes once: an age saved on, now off where it stands; and the mark. */
    static Map<String, String> agesOff(Function<String, String> settings) {
        Map<String, String> out = new LinkedHashMap<>();
        for (OsdElement e : AGES) {
            Placement p = parse(settings.apply(KEY_PREFIX + e.key), e);
            if (p != null && p.on()) out.put(KEY_PREFIX + e.key, format(new Placement(false, p.x(), p.y())));
        }
        out.put(AGES_OFF_KEY, "done");
        return out;
    }

    /** @param settings the settings file's value for a key, "" or null when it has none */
    static OsdLayout load(Function<String, String> settings) {
        Map<OsdElement, Placement> map = defaultPlacements();
        boolean agesOff = agesOffDue(settings);
        for (OsdElement e : OsdElement.values()) {
            Placement p = parse(settings.apply(KEY_PREFIX + e.key), e);
            if (p != null && agesOff && AGES.contains(e)) p = new Placement(false, p.x(), p.y()); // once: where he put it kept
            if (p != null) map.put(e, p);
        }
        Map<String, Placement> extras = new LinkedHashMap<>();
        for (RoverOsdItems.Item i : RoverOsdItems.all()) {
            Placement p = parseExtra(settings.apply(KEY_PREFIX + i.key()), i);
            if (p != null && !p.equals(defaultPlacement(i))) extras.put(i.key(), p);
        }
        return new OsdLayout(map, extras.isEmpty() ? Map.of() : extras);
    }

    /** A rover element's saved value: on|off,x,y or (sized) on|off,x,y,size; null when broken. */
    private static Placement parseExtra(String value, OsdItem i) {
        if (value == null || value.isBlank()) return null;
        String[] parts = value.trim().split(",");
        int size = SIZE_NORMAL;
        if (parts.length == 4 && i.sized()) {
            size = java.util.Arrays.asList(SIZE_WORDS).indexOf(parts[3].trim().toLowerCase(Locale.ROOT));
            if (size < 0) return null;
        } else if (parts.length != 3) {
            return null;
        }
        boolean on;
        if (parts[0].trim().equalsIgnoreCase("on")) on = true;
        else if (parts[0].trim().equalsIgnoreCase("off")) on = false;
        else return null;
        try {
            double x = Double.parseDouble(parts[1].trim()), y = Double.parseDouble(parts[2].trim());
            if (!(x >= 0 && x <= 1 && y >= 0 && y <= 1)) return null;
            return new Placement(on || !i.hideable(), x, y, size); // round 3 (G): a safety element is never read off
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static Placement parse(String value, OsdElement e) {
        if (value == null || value.isBlank()) return null;
        String[] parts = value.trim().split(",");
        if (parts.length != 3) return null;
        boolean on;
        if (parts[0].trim().equalsIgnoreCase("on")) on = true;
        else if (parts[0].trim().equalsIgnoreCase("off")) on = false;
        else return null;
        try {
            double x = Double.parseDouble(parts[1].trim()), y = Double.parseDouble(parts[2].trim());
            if (!(x >= 0 && x <= 1 && y >= 0 && y <= 1)) return null;
            if (!e.movable) {
                x = e.defaultX;
                y = e.defaultY;
            }
            return new Placement(on || !e.hideable, x, y);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    Placement get(OsdElement e) {
        return placements.get(e);
    }

    boolean isOn(OsdElement e) {
        return placements.get(e).on();
    }

    /** Any item's placement (a rover element's: its own once placed, else its default). */
    Placement get(OsdItem i) {
        if (i instanceof OsdElement e) return get(e);
        Placement p = extras.get(i.key());
        return p != null ? p : defaultPlacement(i);
    }

    /** Shown: a drone element as above; a rover element only in a ground vehicle's layout, and only when on. */
    boolean isOn(OsdItem i) {
        if (i instanceof OsdElement e) return isOn(e);
        return ground && get(i).on();
    }

    /**
     * Rover work: what a ground vehicle's OSD leaves out - the aircraft symbol and horizon, height and climb, the group
     * and formation marks, launch views, air traffic, HOME NOW's flight time and the throttle in % (1500 is a rover's stop).
     */
    static final java.util.Set<OsdElement> FLYING_ONLY = java.util.EnumSet.of(OsdElement.CROSSHAIR, OsdElement.HORIZON,
            OsdElement.ALTITUDE, OsdElement.VARIO, OsdElement.FLOOR, OsdElement.GROUP, OsdElement.FORMATION,
            OsdElement.LANDING, OsdElement.LEAD_DOWN, OsdElement.RESERVES, OsdElement.MINI_VIEWS, OsdElement.TRAFFIC,
            OsdElement.HOME_NOW, OsdElement.THROTTLE,
            OsdElement.EFFICIENCY, OsdElement.DEBUG, // round 4 (N, the pilot): no mAh/km, no video text at the bottom middle
            OsdElement.WARNINGS); // round 6 (G): a rover's warnings are in its own warnings box (OsdRenderer.groundWarnings)

    /** Rover work: this layout for a ground vehicle - the flying-only elements off, the rest as the pilot set them. */
    static OsdLayout forGround(OsdLayout layout) {
        Map<OsdElement, Placement> map = new EnumMap<>(layout.placements);
        for (OsdElement e : FLYING_ONLY) {
            Placement p = map.get(e);
            if (p != null) map.put(e, new Placement(false, p.x(), p.y()));
        }
        OsdLayout ground = new OsdLayout(map, layout.extras);
        ground.ground = true;
        return ground;
    }

    /** This layout with one element changed (kept on if it can't be turned off, kept in place if it can't move). */
    OsdLayout with(OsdElement e, Placement p) {
        Map<OsdElement, Placement> map = new EnumMap<>(placements);
        map.put(e, new Placement(p.on() || !e.hideable, e.movable ? clamp(p.x()) : e.defaultX, e.movable ? clamp(p.y()) : e.defaultY));
        return new OsdLayout(map, extras);
    }

    /** Any item changed: a drone element as above; a rover element kept apart (dropped again once back at its default). */
    OsdLayout with(OsdItem i, Placement p) {
        if (i instanceof OsdElement e) return with(e, p);
        Map<String, Placement> next = new LinkedHashMap<>(extras);
        Placement q = new Placement(p.on() || !i.hideable(), clamp(p.x()), clamp(p.y()), // round 3 (G): never switched off
                i.sized() ? Math.max(SIZE_SMALL, Math.min(SIZE_LARGE, p.size())) : SIZE_NORMAL);
        if (q.equals(defaultPlacement(i))) next.remove(i.key());
        else next.put(i.key(), q);
        return new OsdLayout(placements, next.isEmpty() ? Map.of() : next);
    }

    private static double clamp(double v) {
        return Math.max(0, Math.min(1, v));
    }

    /** Every element as the settings file stores it. */
    Map<String, String> toSettings() {
        Map<String, String> out = new LinkedHashMap<>();
        for (OsdElement e : OsdElement.values()) out.put(KEY_PREFIX + e.key, format(placements.get(e)));
        for (Map.Entry<String, Placement> x : extras.entrySet()) { // a rover element only once placed apart from its default
            RoverOsdItems.Item i = RoverOsdItems.find(x.getKey());
            String v = format(x.getValue());
            out.put(KEY_PREFIX + x.getKey(), i != null && i.sized() ? v + "," + SIZE_WORDS[x.getValue().size()] : v);
        }
        return out;
    }

    private static String format(Placement p) {
        return String.format(Locale.ROOT, "%s,%.5f,%.5f", p.on() ? "on" : "off", p.x(), p.y());
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof OsdLayout l && l.placements.equals(placements) && l.extras.equals(extras);
    }

    @Override
    public int hashCode() {
        return placements.hashCode() * 31 + extras.hashCode();
    }
}
