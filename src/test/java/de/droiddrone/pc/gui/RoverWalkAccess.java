package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.rover.RoverWire;

import javax.swing.JButton;
import java.awt.Component;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;

/**
 * The bench's rover walk (bench/ui/RoverWalkScenario): what the rover's panel, the mode bar, the video's OSD and the
 * FLEET rows show - read through this package's own doors, never by changing the app. Swing thread unless said.
 */
public final class RoverWalkAccess {
    private RoverWalkAccess() {
    }

    @SuppressWarnings("unchecked")
    private static <T> T field(Class<?> type, String name, Object o) {
        try {
            java.lang.reflect.Field f = type.getDeclaredField(name);
            f.setAccessible(true);
            return (T) f.get(o);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("no field " + name + " in " + type.getSimpleName(), e);
        }
    }

    private static RoverPanel panel(Window main) {
        return field(MainWindow.class, "roverPanel", main);
    }

    /** The rover's panel is shown under the video. */
    public static boolean panelShown(Window main) {
        return panel(main).isVisible();
    }

    private static RoverDriving driving(Window main) {
        return field(MainWindow.class, "roverDriving", main);
    }

    /** Round 3 (no panel): the state in a few words as the OSD has it - LOCKED, DISARMED, ARMED - HOLD ... */
    public static String state(Window main) {
        RoverDriving d = driving(main);
        return d == null ? "NO STATE" : RoverDriveOsd.stateWords(d.drive().freshState(), d.drive().modeNow());
    }

    /** No pad there (the OSD says NO CONTROLLER / PAD LOST). */
    public static boolean noPad(Window main) {
        RoverDriving d = driving(main);
        return d == null || !d.padPresent();
    }

    /** Round 3: the OSD's right column (who drives, limits, refusals, notes), one line, " | " between. */
    public static String status(Window main) {
        RoverDriving d = driving(main);
        if (d == null) return "";
        RoverDriveOsd osd = new RoverDriveOsd();
        StringBuilder b = new StringBuilder();
        for (RoverDriveOsd.Line l : osd.lines(d, d.drive().freshState(), d.drive().now())) {
            if (b.length() > 0) b.append(" | ");
            b.append(l.text());
        }
        return b.toString();
    }

    /** A switched output's word (OPEN, LOCKED, BETWEEN, ?; " ..." while asked) - round 4: DriveInput's, no pad menu. */
    public static String aux(Window main, int item) {
        RoverDriving d = driving(main);
        return d == null ? "-" : d.drive().auxWord(item);
    }

    /** The rover's newest state as this PC has it (null: none, or no rover connected). Any thread. */
    public static RoverWire.State roverState(Window main) {
        RoverDriving d = field(MainWindow.class, "roverDriving", main);
        return d == null ? null : d.drive().freshState();
    }

    /** The mode bar's buttons shown now (MAN, STP for a rover); empty: the bar is hidden. */
    public static List<String> modeButtons(Window main) {
        ArduModeBar bar = field(MainWindow.class, "arduModes", main);
        List<String> out = new ArrayList<>();
        if (!bar.isVisible()) return out;
        for (Component c : bar.getComponents()) if (c instanceof JButton b && b.isVisible()) out.add(b.getText());
        return out;
    }

    /** The video's OSD paints the artificial horizon now. */
    public static boolean horizonOn(Window main) {
        VideoView v = field(MainWindow.class, "videoView", main);
        return v.shownLayout().isOn(OsdElement.HORIZON);
    }

    /** The video's word while no picture has come (Starting the camera..., No camera stream ...). */
    public static String videoIdleText(Window main) {
        VideoView v = field(MainWindow.class, "videoView", main);
        return field(VideoView.class, "idleText", v);
    }

    /** The OSD's armed timer word now: DRIVE for a ground vehicle, FLY otherwise. */
    public static String timerWord(Window main) {
        VideoView v = field(MainWindow.class, "videoView", main);
        return OsdRenderer.timerWord(v.shownLayout());
    }

    // ------------------------------------------------------------------ round 7 night: the walk as the pilot drives today

    /** The video with its OSD (what the walk paints through the bench's PaintedWords). Any thread. */
    public static Component video(Window main) {
        return field(MainWindow.class, "videoView", main);
    }

    /** A picture has come from the rover's camera. */
    public static boolean hasPicture(Window main) {
        VideoView v = field(MainWindow.class, "videoView", main);
        return v.hasPicture();
    }

    /** The tracking's mode now: OFF, LOCKED, LOST ("-": no rover driven). */
    public static String trackMode(Window main) {
        RoverDriving d = driving(main);
        return d == null ? "-" : de.droiddrone.pc.rover.track.RoverTracking.of(d.drive()).mode().name();
    }

    /** The diff light's colour (warning amber) and the lamp's (Theme.OK), as the OSD strokes them. */
    public static java.awt.Color diffColour() {
        return RoverDriveOsd.AMBER;
    }

    public static java.awt.Color lampColour() {
        return Theme.OK;
    }

    /** The OSD's red (NOT ARMED, LINK LOST) and warning colours. */
    public static java.awt.Color osdRed() {
        return OsdRenderer.RED;
    }

    /**
     * A menu's opening or closing picture still lying on this window (TacticalCombo's wipe, its Ghost on the layered
     * pane): the "menu ghosts". Swing thread.
     */
    public static int menuPictures(Window w) {
        javax.swing.JRootPane root = w instanceof javax.swing.RootPaneContainer c ? c.getRootPane() : null;
        if (root == null) return 0;
        int n = 0;
        for (Component c : root.getLayeredPane().getComponents()) if (c.getClass().getName().endsWith("TacticalCombo$Ghost")) n++;
        return n;
    }

    /** The FLEET row of this name is a ground vehicle's (wheels under its sign); null: no such row. */
    public static Boolean fleetRowGround(Window mapWindow, String name) {
        if (!(mapWindow instanceof MapWindow w)) return null;
        FleetManagementPanel p = field(MapWindow.class, "fleetPanel", w);
        List<FleetCards.Card> cards = field(FleetManagementPanel.class, "lastCards", p);
        if (cards == null) return null;
        for (FleetCards.Card c : cards) if (c.name().equalsIgnoreCase(name)) return c.ground();
        return null;
    }
}
