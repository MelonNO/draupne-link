package de.droiddrone.pc.gui;

import java.awt.Color;
import java.awt.Component;
import java.awt.Rectangle;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;

/**
 * 2026-11-30 baseline (area A: the pilot's own flying window): what the baseline window scenes read of this package and
 * can't reach from their own - the state a control shows, never behaviour. Read only, on the Swing thread (Ui.edt). Kept
 * apart from BenchAccess so the three baseline areas don't edit one file.
 */
public final class BaselineWindowAccess {
    private BaselineWindowAccess() {
    }

    // ------------------------------------------------------------------ the start

    /** The start's reveal (BootReveal) still runs over this window. */
    public static boolean revealRunning(Window main) {
        return main instanceof javax.swing.JFrame f && BootReveal.isShowingOn(f);
    }

    // ------------------------------------------------------------------ the video

    /** The video view's camera turned 180 degrees (CAMERA UPSIDE DOWN). */
    public static boolean upsideDown(Component video) {
        return video instanceof VideoView v && v.isUpsideDown();
    }

    /** The video view paints its OSD (VIDEO > OSD, F2). */
    public static boolean osdOn(Component video) {
        return video instanceof VideoView v && v.isOsdEnabled();
    }

    /** The video view has a picture from the phone. */
    public static boolean hasPicture(Component video) {
        return video instanceof VideoView v && v.hasPicture();
    }

    /** Where the picture (or the 16:9 area while there is none) was painted last, in the view's own pixels. */
    public static Rectangle pictureRect(Component video) {
        return video instanceof VideoView v ? new Rectangle(v.pictureRect()) : null;
    }

    /** A video strip button's glyph (POP_OUT, VIDEO_BACK, SOUND, MUTED ...); null for anything else. */
    public static String glyph(Component button) {
        if (!(button instanceof GlyphButton)) return null;
        try {
            java.lang.reflect.Field f = GlyphButton.class.getDeclaredField("glyph");
            f.setAccessible(true);
            return String.valueOf(f.get(button));
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ the colours the window says things in

    /** Theme's colours by name: OK (green), BAD (red), WARN (yellow), PANEL_2, MUTED, TEXT, ACCENT. */
    public static Color theme(String name) {
        return switch (name) {
            case "OK" -> Theme.OK;
            case "BAD" -> Theme.BAD;
            case "WARN" -> Theme.WARN;
            case "PANEL_2" -> Theme.PANEL_2;
            case "MUTED" -> Theme.MUTED;
            case "TEXT" -> Theme.TEXT;
            case "ACCENT" -> Theme.ACCENT;
            default -> throw new IllegalArgumentException("No theme colour " + name);
        };
    }

    // ------------------------------------------------------------------ the map

    /** One drone the map draws from the network: as its sign and tag have it. */
    public record MapDrone(String name, double lat, double lon, String state, String kind, String sign, boolean flown, Color colour) {
    }

    /** The drones a map (MapView) draws from the network; the drone this PC flies is drawn live and is not among them. */
    public static List<MapDrone> drones(Component map) {
        List<MapDrone> out = new ArrayList<>();
        if (!(map instanceof MapView v)) return out;
        for (MapView.NetDrone d : v.netDrones()) {
            DroneIcons.Sign s = d.sign();
            out.add(new MapDrone(d.name(), d.lat(), d.lon(), d.state(), d.kind().name(), s.name(), d.flown(), MapView.ownColor(d, s)));
        }
        return out;
    }

    /** A sign's own colour (DroneIcons.Sign: ACTIVE, FLOWN, ARMED, STANDBY, SLEEP, OVERWATCH, UNKNOWN, LOST, OOA ...). */
    public static Color signColour(String sign) {
        return DroneIcons.Sign.valueOf(sign).color();
    }

    /** FOLLOW is on: the map keeps the flown drone in its middle. */
    public static boolean following(Component map) {
        return map instanceof MapView v && v.isFollowing();
    }

    /** FLIGHT PATHS is lit. */
    public static boolean pathsShown(Component map) {
        return map instanceof MapView v && v.pathsShown();
    }

    /** A drone's path, {lat, lon, when}, the oldest first; drone null: the drone flown here. */
    public static List<double[]> path(Component map, String drone) {
        return map instanceof MapView v ? v.pathOf(drone) : List.of();
    }

    /** How much of a path leg this old shows (1 new, 0 at a minute). */
    public static double pathFade(double ageMs) {
        return MapView.pathFade(ageMs);
    }

    /** How long a path keeps a place (ms). */
    public static long pathMs() {
        return MapView.PATH_MS;
    }

    /** The hovered drone's detailed tag is still coming in (its animation runs). */
    public static boolean tagComing(Component map) {
        return map instanceof MapView v && v.tagComing();
    }

    /** The detailed tag as last painted; null: none. */
    public static Rectangle tagArea(Component map) {
        return map instanceof MapView v ? v.tagArea() : null;
    }

    /** How long the detailed tag takes to come in (ms). */
    public static int tagInMs() {
        return MapView.TAG_IN_MS;
    }

    /** The drone picked on the map (its rings and small name); null: none. */
    public static String picked(Component map) {
        return map instanceof MapView v ? v.highlighted() : null;
    }

    /** The map's zoom level. */
    public static double zoom(Component map) {
        return map instanceof MapView v ? v.zoom() : Double.NaN;
    }

    /** What a drone's name reads as on the map's tags ("Drone Alpha"). */
    public static String tagName(String drone) {
        return DroneNames.map(drone);
    }

    /** The OSD's line under FAILSAFE while a GPS rescue flies on with the link back (I-002). */
    public static String rescueTakeOver() {
        return OsdRenderer.RESCUE_TAKE_OVER;
    }

    /** How long the hover view waits after the mouse left before it goes (ms). */
    public static int hoverLeaveMs() {
        return MainWindow.HOVER_LEAVE_MS;
    }
}
