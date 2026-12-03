package de.droiddrone.pc.gui;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JRootPane;

import org.junit.jupiter.api.Test;

/**
 * Round 11, the pilot: "In the tour when asked to press something and the user presses the wrong thing have them get an
 * animation of the correct erea." A press the step did not ask for rings the lit control - also where the window is not
 * dimmed (the menu bar on the menu steps, another of the app's windows), not where the step lets the mouse work (the map
 * to pan) nor on the lit control itself; no "wrong" words, nothing lost: the step stays. The animation is drawn on the
 * lit area (the ring closing in again from far, the area flashing, rings running out). Offscreen: a root pane in no
 * window, the app's mouse events made up; pictures to round11\shots\t1-wrong-press-*.png.
 */
class TourWrongPressTest {
    static { // the app's own look, whatever ran before in this JVM: the flash is judged on the app's controls
        try {
            javax.swing.SwingUtilities.invokeAndWait(Theme::install);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private final JRootPane root = new JRootPane();
    private final JButton follow = new JButton("FOLLOW"), other = new JButton("POP OUT VIDEO"), inMap = new JButton("pin");
    private final JPanel map = new JPanel(null), header = new JPanel(null);
    private final JButton menu = new JButton("MENU"), pill = new JButton("OFFLINE");

    TourWrongPressTest() {
        root.setSize(1366, 768);
        root.doLayout();
        root.getLayeredPane().doLayout();
        root.getContentPane().setLayout(null);
        follow.setBounds(1200, 300, 120, 30);
        other.setBounds(100, 650, 160, 30);
        map.setBounds(0, 60, 1000, 500);
        inMap.setBounds(40, 40, 60, 30);
        map.add(inMap);
        header.setBounds(0, 0, 1366, 50);
        menu.setBounds(1250, 10, 100, 30);
        pill.setBounds(1100, 10, 120, 30);
        header.add(menu);
        header.add(pill);
        for (Component c : new Component[]{follow, other, map, header}) root.getContentPane().add(c);
    }

    private Tour.TourNotice notice(JComponent anchor, Tour.Step s, JComponent live) {
        Tour.TourNotice n = new Tour.TourNotice(anchor, s, 3, 30, () -> { }, () -> { }, false, null);
        n.setLive(live);
        n.attachForTest(root.getLayeredPane(), 10_000);
        return n;
    }

    private static MouseEvent press(Component c, int id) {
        return new MouseEvent(c, id, System.currentTimeMillis(), InputEvent.BUTTON1_DOWN_MASK, 5, 5, 1, false, MouseEvent.BUTTON1);
    }

    @Test
    void aPressOnSomethingElseRingsTheLitControlAndTheStepStays() {
        Tour.TourNotice n = notice(follow, new Tour.Step("MOVING AROUND", "Press it.", () -> follow).press(), map);
        n.mouseForTest(press(other, MouseEvent.MOUSE_PRESSED));
        assertEquals(1, n.nudges, "a press elsewhere: rung");
        n.mouseForTest(press(inMap, MouseEvent.MOUSE_PRESSED));
        assertEquals(1, n.nudges, "the map the step lets the mouse work on: not wrong (panning)");
        n.mouseForTest(press(follow, MouseEvent.MOUSE_PRESSED));
        assertEquals(1, n.nudges, "the lit control: not wrong");
        n.mouseForTest(press(follow, MouseEvent.MOUSE_RELEASED));
        JButton next = (JButton) java.util.Arrays.stream(n.getComponents()).filter(c -> c instanceof JButton b && "Next".equalsIgnoreCase(b.getText()))
                .findFirst().orElseThrow();
        assertTrue(next.isEnabled(), "pressed after the wrong one: NEXT works, nothing lost");
        // the dim's own presses ring it too, as before
        n.dimForTest().dispatchEvent(press(n.dimForTest(), MouseEvent.MOUSE_PRESSED));
        assertEquals(2, n.nudges, "a press on the dimmed window: rung");
    }

    /** The menu bar stays clear on the menu steps: a press on another of its controls is wrong (it is not dimmed). */
    @Test
    void inTheMenuBarTheOtherControlsAreWrong() {
        Tour.TourNotice n = notice(menu, new Tour.Step("MENU", "Everything lives here. Press it.", () -> menu).press(), header);
        n.mouseForTest(press(pill, MouseEvent.MOUSE_PRESSED));
        assertEquals(1, n.nudges);
        n.mouseForTest(press(menu, MouseEvent.MOUSE_PRESSED));
        assertEquals(1, n.nudges);
    }

    /** A step that waits for a button (CONTROL ROVER, DISCONNECT): the same; one that only explains or waits for the rover: no. */
    @Test
    void onlyAStepThatAsksForAControlRingsIt() {
        Tour.TourNotice waits = notice(follow, new Tour.Step("CONTROL ROVER", "Press it.", () -> follow)
                .waitFor(() -> false, "Press it", true), null);
        waits.mouseForTest(press(other, MouseEvent.MOUSE_PRESSED));
        assertEquals(1, waits.nudges, "waits for its button: rung");
        waits.dismiss();
        Tour.TourNotice explains = notice(follow, new Tour.Step("FIND DRONE", "The drone's last position.", () -> follow), null);
        explains.mouseForTest(press(other, MouseEvent.MOUSE_PRESSED));
        assertEquals(0, explains.nudges, "asks nothing: not rung by the app's presses (the dim still rings it)");
        explains.dismiss();
        JComponent spot = new TourRover.Spot(TourRover.Osd.HOLD);
        spot.setBounds(1100, 500, 80, 80);
        root.getLayeredPane().add(spot);
        Tour.TourNotice arm = notice(spot, new Tour.Step("ARM", "Hold Menu 1 s.", () -> spot).waitFor(() -> false, "Hold Menu", true), null);
        arm.mouseForTest(press(other, MouseEvent.MOUSE_PRESSED));
        assertEquals(0, arm.nudges, "waits for the pad, not for a press: not rung");
    }

    /** The animation is on the lit area: the ring closing in round it, then the area flashing; nothing far from it. */
    @Test
    void theAnimationIsDrawnOnTheLitArea() throws Exception {
        Tour.TourNotice n = notice(follow, new Tour.Step("MOVING AROUND", "Press it.", () -> follow).press(), map);
        Rectangle a = follow.getBounds();
        BufferedImage still = picture(n, -1), closing = picture(n, 150), flash = picture(n, 300), out = picture(n, 1000);
        int cx = a.x + a.width / 2, cy = a.y + a.height / 2;
        // the ring closing in: (1 - 150/480)^2 * 90 + 6 = 48.6 px round the control, on its left
        int ringX = (int) Math.round(a.x - (Math.pow(1 - 150.0 / (0.4 * 1200), 2) * 90 + 6));
        assertTrue(redNear(closing, ringX, cy) > redNear(still, ringX, cy) + 60, "the ring round the control: " + redNear(closing, ringX, cy)
                + " / " + redNear(still, ringX, cy));
        // the flash is white (the lit control is red already): the area gets clearly lighter, whatever the look in force
        assertTrue(light(flash, cx, cy) > light(still, cx, cy) + 90, "the control's area flashes: " + light(flash, cx, cy) + " / " + light(still, cx, cy));
        int farX = 300, farY = 650;
        for (BufferedImage img : new BufferedImage[]{closing, flash, out}) {
            assertEquals(still.getRGB(farX, farY), img.getRGB(farX, farY), "nothing drawn far from the control");
        }
        java.io.File dir = new java.io.File(System.getenv().getOrDefault("LOCALAPPDATA", ""), "DraupneRover/round11/shots");
        if (dir.isDirectory() || dir.mkdirs()) {
            String[] names = {"still", "closing", "flash", "out"};
            BufferedImage[] imgs = {still, closing, flash, out};
            for (int i = 0; i < imgs.length; i++) {
                javax.imageio.ImageIO.write(imgs[i], "png", new java.io.File(dir, "t1-wrong-press-" + names[i] + ".png"));
            }
        }
    }

    private BufferedImage picture(Tour.TourNotice n, long nudgedAgoMs) {
        BufferedImage img = new BufferedImage(1366, 768, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(90, 110, 120));
        g.fillRect(0, 0, 1366, 768);
        root.getContentPane().printAll(g);
        // the animation goes by the clock: its moment is set right before its paint, after the window's own (slow under load)
        if (nudgedAgoMs >= 0) n.nudgedAgoForTest(nudgedAgoMs);
        n.paintForTest(g);
        g.dispose();
        return img;
    }

    /** The reddest within 4 px left and right (the ring's place moves a little with the clock). */
    private static int redNear(BufferedImage img, int x, int y) {
        int best = Integer.MIN_VALUE;
        for (int dx = -4; dx <= 4; dx++) best = Math.max(best, red(img, x + dx, y));
        return best;
    }

    /** How light a pixel is: its three colours added. */
    private static int light(BufferedImage img, int x, int y) {
        int rgb = img.getRGB(x, y);
        return ((rgb >> 16) & 0xff) + ((rgb >> 8) & 0xff) + (rgb & 0xff);
    }

    private static int red(BufferedImage img, int x, int y) {
        int rgb = img.getRGB(x, y);
        return ((rgb >> 16) & 0xff) - (rgb & 0xff); // red over blue: the app's red accent, not the grey under it
    }
}
