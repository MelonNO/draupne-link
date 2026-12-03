package de.droiddrone.pc.gui;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLayeredPane;

import org.junit.jupiter.api.Test;

/**
 * Round 11, the pilot: "In the tour have a start up a choice of drone or rover. And the tour only covers the relevant
 * parts." The welcome asks ROVER or DRONE (as the first-time setup asks); each tour has its vehicle's steps and the
 * ones both need, in the tour's order. The step lists are the tour's own, built for a window object that is never made
 * (nothing of it is called while the steps are built: they only hold what to ask it later); nothing shown, nothing
 * started.
 */
class TourChoiceTest {
    /** A MainWindow object without its constructor: enough to build the steps, which only hold calls for later. */
    static MainWindow unbuilt() throws Exception {
        Class<?> u = Class.forName("sun.misc.Unsafe");
        java.lang.reflect.Field f = u.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        Object unsafe = f.get(null);
        return (MainWindow) u.getMethod("allocateInstance", Class.class).invoke(unsafe, MainWindow.class);
    }

    static List<String> titles(List<Tour.Step> steps) {
        List<String> t = new ArrayList<>();
        for (Tour.Step s : steps) t.add(s.title);
        return t;
    }

    /** The drone's tour: the tour as it was, without the rover part (each step as before). */
    static final List<String> DRONE = List.of("GUIDED TOUR", "MENU", "THE MENUS", "UPDATE", "POP OUT VIDEO", "FULL SCREEN",
            "BEEPER", "MUTE", "PILOT MODE", "DEVICE", "PILOT UAV", "STANDBY", "DEEP SLEEP", "CHECK EVERY", "OVERWATCH",
            "OBSERVER MODE", "CHOOSE DRONES", "OBSERVE", "SOUND", "MUTE AND LISTEN", "STOP OBSERVING",
            "SPECTATOR", "PILOT PC", "WATCH", "MIRROR", "PILOT OBSERVES",
            "POP OUT MAP", "MOVING AROUND", "FIND DRONE", "SIGNS", "MAP TYPE", "COORDINATES", "UNDER THE CURSOR", "THE DRONE",
            "MAP TOOLS", "DRAW", "SYMBOLS", "PLACE AT", "PINS", "TOOLS", "DATA", "PREVIOUS FLIGHTS",
            "ARDUPILOT DRONES", "MODE BUTTONS", "ROUTE", "UPLOAD AND GO", "FOLLOW GROUP", "THE WEDGE", "TRANSIT AREAS", "FLOOR",
            "DISCARD LEAD", "SAFE TO AUTOLAUNCH", "CALL RESERVE", "BATTERY",
            "FLEET", "THE ROWS", "MODES", "THE EYES", "INTEL", "ALERT", "FLY", "TOUR COMPLETE");

    /** The rover's: the window, the rover part (TourRoverWalkTest walks it), the map with GO HERE, the map tools. */
    static final List<String> ROVER = List.of("GUIDED TOUR", "MENU", "THE MENUS", "UPDATE", "POP OUT VIDEO", "FULL SCREEN",
            "END THE LINK", "PILOT MODE", "ROVERS", "CONTROL ROVER", "ROVER", "THE PICTURE", "ARM", "DRIVE", "SWITCHES",
            "THROTTLE LIMIT", "ROVER CAMERA", "TRACK", "TILT", "DISARM", "OVERWATCH", "DISCONNECT",
            "POP OUT MAP", "MOVING AROUND", "MAP TYPE", "COORDINATES", "UNDER THE CURSOR", "GO HERE",
            "MAP TOOLS", "DRAW", "SYMBOLS", "PLACE AT", "PINS", "TOOLS", "DATA", "PREVIOUS FLIGHTS", "TOUR COMPLETE");

    @Test
    void eachTourHasItsVehiclesStepsAndTheSharedOnesInOrder() throws Exception {
        MainWindow w = unbuilt();
        assertEquals(DRONE, titles(Tour.stepsOf(w, Tour.Vehicle.DRONE)));
        assertEquals(ROVER, titles(Tour.stepsOf(w, Tour.Vehicle.ROVER)));
    }

    /** No rover step in the drone's tour, no drone-only step in the rover's, and the rover's says rover, not drone. */
    @Test
    void neitherTourHasTheOthersPartsOrWords() throws Exception {
        MainWindow w = unbuilt();
        for (Tour.Step s : Tour.stepsOf(w, Tour.Vehicle.DRONE)) {
            assertNotEquals(Tour.Vehicle.ROVER, s.vehicle, s.title);
            assertNotEquals(TourRover.FEATURE, s.feature, s.title);
        }
        for (Tour.Step s : Tour.stepsOf(w, Tour.Vehicle.ROVER)) {
            assertNotEquals(Tour.Vehicle.DRONE, s.vehicle, s.title);
            String words = (s.title + " " + s.text).toLowerCase(Locale.ROOT);
            assertFalse(words.contains("drone"), s.title + " says drone in the rover's tour: " + s.text);
            // the tour of what is new after an update is the drone's: no rover-only step carries one of its features
            if (s.vehicle == Tour.Vehicle.ROVER) assertTrue(s.feature == null || !Tour.FEATURES.contains(s.feature), s.title + ": " + s.feature);
        }
        List<Tour.Step> drone = Tour.stepsOf(w, Tour.Vehicle.DRONE);
        assertEquals(Tour.fleetStepIndex(drone), DRONE.indexOf("FLEET"), "the Overwatch demo starts at FLEET in the drone's");
        assertEquals(Tour.arduStepIndex(drone), DRONE.indexOf("ARDUPILOT DRONES"), "the Fleet demo at its first ArduPilot step");
    }

    /** Only the whole tour's welcome asks; the choice takes the other vehicle's steps out and leaves the welcome first. */
    @Test
    void theWelcomeAsksAndTheChoiceKeepsOneVehiclesSteps() throws Exception {
        MainWindow w = unbuilt();
        List<Tour.Step> drone = Tour.stepsOf(w, Tour.Vehicle.DRONE), rover = Tour.stepsOf(w, Tour.Vehicle.ROVER);
        assertNotNull(drone.get(0).choose, "the welcome asks");
        assertNotNull(rover.get(0).choose, "the welcome asks");
        for (Tour.Step s : drone.subList(1, drone.size())) assertNull(s.choose, s.title + " asks nothing");
        List<Tour.Step> mixed = List.of(new Tour.Step("A", "", () -> null), new Tour.Step("D", "", () -> null).only(Tour.Vehicle.DRONE),
                new Tour.Step("R", "", () -> null).only(Tour.Vehicle.ROVER), new Tour.Step("B", "", () -> null));
        assertEquals(List.of("A", "D", "B"), titles(Tour.forVehicle(mixed, Tour.Vehicle.DRONE)));
        assertEquals(List.of("A", "R", "B"), titles(Tour.forVehicle(mixed, Tour.Vehicle.ROVER)));
    }

    /**
     * The welcome's box: ROVER and DRONE side by side where START was (the setup's look: the main button, a muted line
     * under it); each press says which; no START. Drawn offscreen to round11\shots\t1-choice.png when that folder is there.
     */
    @Test
    void theWelcomeBoxOffersRoverAndDrone() throws Exception {
        JLayeredPane layer = new JLayeredPane();
        layer.setSize(1366, 768);
        JComponent centre = new JComponent() { };
        centre.setBounds(0, 0, 1366, 768);
        layer.add(centre, JLayeredPane.DEFAULT_LAYER);
        List<Tour.Vehicle> chosen = new ArrayList<>();
        Tour.Step welcome = new Tour.Step("GUIDED TOUR", "A short walk through DRAUPNE, one part at a time. Animations show "
                + "what each step is about.", () -> centre);
        welcome.legend = true;
        welcome.choose = chosen::add;
        Tour.TourNotice n = new Tour.TourNotice(centre, welcome, 1, 40, () -> fail("no START"), () -> { }, true, null);
        n.attachForTest(layer, 10_000);
        List<JButton> buttons = new ArrayList<>();
        for (java.awt.Component c : n.getComponents()) if (c instanceof JButton b && b.isVisible() && b.getText() != null && !b.getText().isBlank()) buttons.add(b);
        assertEquals(List.of("ROVER", "DRONE"), buttons.stream().map(b -> b.getText().toUpperCase(Locale.ROOT)).toList(), "two choices, no START");
        Rectangle r = buttons.get(0).getBounds(), d = buttons.get(1).getBounds();
        assertTrue(r.x + r.width <= d.x && r.y == d.y, "side by side, ROVER left: " + r + " " + d);
        assertTrue(d.x + d.width <= n.getWidth() && r.y + r.height < n.getHeight() - 10, "inside the box, its line under it");
        assertTrue(n.chooseForTest(Tour.Vehicle.ROVER));
        assertTrue(n.chooseForTest(Tour.Vehicle.DRONE));
        assertEquals(List.of(Tour.Vehicle.ROVER, Tour.Vehicle.DRONE), chosen);

        java.io.File dir = new java.io.File(System.getenv().getOrDefault("LOCALAPPDATA", ""), "DraupneRover/round11/shots");
        if (dir.isDirectory() || dir.mkdirs()) {
            BufferedImage img = new BufferedImage(1366, 768, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img.createGraphics();
            g.setColor(Theme.BG);
            g.fillRect(0, 0, 1366, 768);
            layer.doLayout();
            n.doLayout();
            layer.printAll(g);
            g.dispose();
            javax.imageio.ImageIO.write(img, "png", new java.io.File(dir, "t1-choice.png"));
        }
    }

    /** A box without a choice keeps its START / NEXT and has no choice to press. */
    @Test
    void aStepWithoutAChoiceKeepsItsNext() {
        JLayeredPane layer = new JLayeredPane();
        layer.setSize(1366, 768);
        JButton anchor = new JButton("MENU");
        anchor.setBounds(1200, 10, 100, 30);
        layer.add(anchor);
        Tour.TourNotice n = new Tour.TourNotice(anchor, new Tour.Step("MENU", "Everything lives here.", () -> anchor), 2, 40,
                () -> { }, () -> { }, false, null);
        n.attachForTest(layer, 10_000);
        assertFalse(n.chooseForTest(Tour.Vehicle.ROVER));
        assertTrue(java.util.Arrays.stream(n.getComponents()).anyMatch(c -> c instanceof JButton b && b.isVisible() && "Next".equalsIgnoreCase(b.getText())));
    }
}
