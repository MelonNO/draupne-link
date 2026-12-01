package de.droiddrone.pc.gui;

import de.droiddrone.common.FleetProtocol;
import de.droiddrone.common.PacketIds;
import de.droiddrone.common.SleepSnapshot;
import de.droiddrone.pc.NetBudget;
import de.droiddrone.pc.SnapshotStore;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25: the map's hover view - LIVE in the top corner while the stream's frames come; else the drone's camera
 * picture from its check-ins with its age, short; else the stream's last frame with no badge.
 */
class DroneViewPaintTest {
    private static final long NOW = 1_764_000_000_000L;
    private static final int W = 320, H = 180;

    @Test
    void theAgeIsShortAndPlain() {
        assertEquals("JUST NOW", DroneViewWindow.ageText(0));
        assertEquals("JUST NOW", DroneViewWindow.ageText(59_000));
        assertEquals("JUST NOW", DroneViewWindow.ageText(-5000), "a clock a little off: never a negative age");
        assertEquals("1 MIN AGO", DroneViewWindow.ageText(60_000));
        assertEquals("12 MIN AGO", DroneViewWindow.ageText(12 * 60_000L + 30_000));
        assertEquals("59 MIN AGO", DroneViewWindow.ageText(59 * 60_000L));
        assertEquals("1 H AGO", DroneViewWindow.ageText(60 * 60_000L));
        assertEquals("47 H AGO", DroneViewWindow.ageText(47 * 3_600_000L));
        assertEquals("2 D AGO", DroneViewWindow.ageText(48 * 3_600_000L));
    }

    @Test
    void theLiveStreamHasItsBadge() throws Exception {
        BufferedImage out = paint(solid(Color.BLUE), true, snapshot(Color.GREEN, 12 * 60));
        assertTrue(isBlue(out.getRGB(W / 2, H / 2)), "the stream, not the camera picture");
        assertTrue(hasRed(out, 0, 0, 40, 30), "the red dot of LIVE, top left");
        assertFalse(hasRed(out, 0, H - 30, 80, 30), "nothing at the bottom");
    }

    @Test
    void noLivePictureShowsTheCameraPictureAndItsAge() throws Exception {
        BufferedImage out = paint(solid(Color.BLUE), false, snapshot(Color.GREEN, 12 * 60));
        assertTrue(isGreen(out.getRGB(W / 2, H / 2)), "the camera picture from the check-ins");
        assertFalse(hasRed(out, 0, 0, 40, 30), "no LIVE");
        int plate = out.getRGB(8, H - 6 - DroneViewWindow.BADGE_H / 2);
        assertTrue(((plate >> 8) & 0xff) < 150, "its age on a dark plate, bottom left");
    }

    @Test
    void noLivePictureAndNoCameraPictureShowsTheLastFrameBare() {
        BufferedImage out = paint(solid(Color.BLUE), false, null);
        assertTrue(isBlue(out.getRGB(W / 2, H / 2)));
        assertFalse(hasRed(out, 0, 0, W, H), "no badge: it isn't live");
        BufferedImage none = paint(null, false, null);
        assertEquals(Theme.BG.getRGB(), none.getRGB(W / 2, H / 2), "nothing: the background");
    }

    /** Q-1 (the pilot's answer, the test night): STANDBY, DEEP SLEEP and OVERWATCH rest - a hover wakes none of them. */
    @Test
    void theRestingModesAreStandbyDeepSleepAndOverwatch() {
        assertTrue(DroneViewWindow.restingMode(de.droiddrone.pc.ControlLink.POWER_STANDBY));
        assertTrue(DroneViewWindow.restingMode(de.droiddrone.pc.ControlLink.POWER_DEEP_SLEEP));
        assertTrue(DroneViewWindow.restingMode(de.droiddrone.pc.ControlLink.POWER_OVERWATCH));
        assertFalse(DroneViewWindow.restingMode(de.droiddrone.pc.ControlLink.POWER_NORMAL));
        assertFalse(DroneViewWindow.restingMode(de.droiddrone.pc.Names.POWER_UNKNOWN), "not known: asked as before");
    }

    /** Q-1: a resting drone with no picture yet - the words say so, on the plain background. */
    @Test
    void nothingToShowSaysSo() {
        BufferedImage out = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        DroneViewWindow.paintView(g, W, H, null, false, null, NOW, "NO PICTURE YET");
        g.dispose();
        boolean words = false;
        for (int x = 0; x < W && !words; x++)
            for (int y = 0; y < H && !words; y++) if (out.getRGB(x, y) != Theme.BG.getRGB()) words = true;
        assertTrue(words, "the words are drawn");
    }

    // ------------------------------------------------------------------ helpers

    private static BufferedImage paint(BufferedImage stream, boolean live, SnapshotStore.Snapshot snap) {
        BufferedImage out = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        DroneViewWindow.paintView(g, W, H, stream, live, snap, NOW);
        g.dispose();
        return out;
    }

    private static BufferedImage solid(Color c) {
        BufferedImage b = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = b.createGraphics();
        g.setColor(c);
        g.fillRect(0, 0, W, H);
        g.dispose();
        return b;
    }

    /** A camera picture of one colour, ageS old, as it comes through the PC's book (check-in, ask, pieces). */
    private static SnapshotStore.Snapshot snapshot(Color c, long ageS) throws Exception {
        ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(solid(c), "jpg", jpeg);
        byte[] bytes = jpeg.toByteArray();
        SnapshotStore store = new SnapshotStore(() -> "DD", null, () -> NOW, () -> 1000, () -> false, new NetBudget());
        byte[] head = {PacketIds.SLEEP_HELLO, 80, 0, 5, 0x0F, (byte) 0xA0, 0, 0};
        byte[] hello = FleetProtocol.hello(head, new FleetProtocol.Status(80, false, 3, 1, 9, 251, 2, 5, 0),
                new FleetProtocol.Where("MobileAlpha", 2, 59.9, 10.7, 3), null, SleepSnapshot.block(3, ageS, bytes.length), "DD");
        assertNotNull(store.onHello("100.64.0.5", hello).get());
        for (byte[] p : SleepSnapshot.pieces(3, bytes)) store.onPiece("100.64.0.5", p, p.length);
        SnapshotStore.Snapshot s = store.latest("MobileAlpha");
        assertNotNull(s);
        assertEquals("12 MIN AGO", DroneViewWindow.ageText(NOW - s.takenAtWall()));
        return s;
    }

    private static boolean hasRed(BufferedImage b, int x0, int y0, int w, int h) {
        for (int y = y0; y < y0 + h && y < b.getHeight(); y++) {
            for (int x = x0; x < x0 + w && x < b.getWidth(); x++) {
                int p = b.getRGB(x, y), r = (p >> 16) & 0xff, g = (p >> 8) & 0xff, bl = p & 0xff;
                if (r > 170 && g < 90 && bl < 90) return true;
            }
        }
        return false;
    }

    private static boolean isBlue(int p) {
        return (p & 0xff) > 200 && ((p >> 16) & 0xff) < 60;
    }

    private static boolean isGreen(int p) {
        return ((p >> 8) & 0xff) > 200 && ((p >> 16) & 0xff) < 60;
    }
}
