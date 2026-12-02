package de.droiddrone.pc.gui;

import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.rover.track.GreyPicture;
import de.droiddrone.pc.rover.track.RoverTracking;
import de.droiddrone.rover.pi.virt.VirtualRoverCamera;
import de.droiddrone.rover.pi.virt.VirtualTrackTargets;
import de.droiddrone.testing.Waits;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 5 (T): the tracking square over the picture - where the tracker has the target, turned with the picture, white
 * while locked, grey with LOST; TRACK as a movable element; nothing when off. Offscreen pictures for the eye (virtual
 * camera scene, base OSD, the square from the real tracker) to %LOCALAPPDATA%\DraupneRover\round5\shots\T-*.png.
 */
class RoverTrackUiTest {
    static final int W = 1280, H = 720;
    static final Rectangle PICTURE = new Rectangle(0, 0, W, H);

    @Test
    void theSquareSitsWhereTheTrackerSaysTurnedWithThePicture() {
        RoverTracking.View v = new RoverTracking.View(RoverTracking.Mode.LOCKED, 0.6, 0.4, 0.1, 0.1 * 16 / 9, 1, 0, false, false);
        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        Rectangle2D sq = RoverTrackUi.paintSquare(g, PICTURE, v);
        g.dispose();
        assertNotNull(sq);
        assertEquals(0.6 * W, sq.getCenterX(), 0.5);
        assertEquals(0.4 * H, sq.getCenterY(), 0.5);
        assertEquals(sq.getWidth(), sq.getHeight(), 0.5, "a square on the screen");
        int edge = img.getRGB((int) sq.getCenterX(), (int) Math.round(sq.getY())) & 0xffffff;
        assertTrue((edge >> 16 & 255) > 200 && (edge & 255) > 200, "a white line on the square's top: " + Integer.toHexString(edge));
        RoverTracking.View turned = new RoverTracking.View(RoverTracking.Mode.LOCKED, 0.6, 0.4, 0.1, 0.1 * 16 / 9, 1, 0, true, true);
        Rectangle2D t = RoverTrackUi.paintSquare(new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB).createGraphics(), PICTURE, turned);
        assertEquals(0.4 * W, t.getCenterX(), 0.5, "a picture shown turned: the square with it");
        assertEquals(0.6 * H, t.getCenterY(), 0.5);
        assertNull(RoverTrackUi.paintSquare(g, PICTURE, RoverTracking.View.NONE), "off: nothing");
    }

    @Test
    void lostIsGreyWithItsWord() {
        RoverTracking.View v = new RoverTracking.View(RoverTracking.Mode.LOST, 0.5, 0.5, 0.1, 0.1 * 16 / 9, 0, 0, false, false);
        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(40, 90, 40));
        g.fillRect(0, 0, W, H);
        Rectangle2D sq = RoverTrackUi.paintSquare(g, PICTURE, v);
        g.dispose();
        int edge = img.getRGB((int) sq.getCenterX(), (int) Math.round(sq.getY())) & 0xffffff;
        assertEquals(RoverTrackUi.LOST_GREY.getRGB() & 0xffffff, edge, "grey while LOST");
        boolean amber = false; // LOST under the square in the OSD's warning colour
        for (int y = (int) sq.getMaxY(); y < Math.min(H, sq.getMaxY() + 40) && !amber; y++)
            for (int x = (int) sq.getX(); x < sq.getMaxX(); x++)
                if ((img.getRGB(x, y) & 0xffffff) == (OsdRenderer.YELLOW.getRGB() & 0xffffff)) amber = true;
        assertTrue(amber, "LOST written under the square");
    }

    @Test
    void trackIsAMovableElementOfTheRoversOsd() {
        RoverOsdItems.Item i = RoverOsdItems.find(RoverTrackUi.KEY);
        assertNotNull(i, "listed in SETTINGS > OSD");
        assertTrue(i.hideable());
        Rectangle2D box = RoverOsdItems.box(PICTURE, i, null);
        assertTrue(PICTURE.contains(box), "inside the picture");
    }

    /** The pictures for the eye: the virtual camera's cart, locked by the real tracker, the square and TRACK on it. */
    @Test
    void shots() throws Exception {
        Path dir = Path.of(System.getenv().getOrDefault("LOCALAPPDATA", System.getProperty("java.io.tmpdir")), "DraupneRover", "round5", "shots");
        Files.createDirectories(dir);
        RoverTracking tracking = new RoverTracking(MonoClock::ms);
        int[] px = new int[W * H];
        long cartMs = 0;
        for (int k = 0; k < 40; k++) { // the camera still, the cart driving to the right of the crosshair
            VirtualRoverCamera.render(px, W, H, 0, 0, 1.0, 0, 0, 61.5);
            VirtualTrackTargets.draw(px, W, H, 0, 0, 1.0, 0, 0, 61.5, cartMs);
            if (k == 0) tracking.toggle();
            tracking.offer(GreyPicture.fromRgb(px, W, H, MonoClock.ms(), 200).atMost(640));
            Thread.sleep(35);
            cartMs += 40;
        }
        Waits.waitFor(() -> tracking.mode() == RoverTracking.Mode.LOCKED && tracking.view().cx() > 0.53, 5000, "locked and following the cart");
        RoverTracking.View locked = tracking.view();
        shot(dir.resolve("T-track-locked.png"), px, locked);
        RoverTracking.View lost = new RoverTracking.View(RoverTracking.Mode.LOST, locked.cx(), locked.cy(), locked.w(), locked.h(), 0, 0, false, false);
        shot(dir.resolve("T-track-lost.png"), px, lost);
        tracking.release("test");
        System.out.println("shots in " + dir);
    }

    private static void shot(Path file, int[] px, RoverTracking.View v) throws Exception {
        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        img.setRGB(0, 0, W, H, px, 0, W);
        Graphics2D g = img.createGraphics();
        OsdLayout ground = OsdLayout.forGround(OsdLayout.defaults());
        new OsdRenderer().paint(g, 0, 0, W, H, new OsdPreview().data(), ground, new EnumMap<>(OsdElement.class));
        RoverCrosshair.paint(g, RoverCrosshair.standardBox(PICTURE));
        RoverTrackUi.paintSquare(g, PICTURE, v);
        RoverTrackUi.paintWord(g, RoverOsdItems.box(PICTURE, RoverOsdItems.find(RoverTrackUi.KEY), null), v.mode());
        g.dispose();
        ImageIO.write(img, "png", file.toFile());
    }
}
