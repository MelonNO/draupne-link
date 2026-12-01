package de.droiddrone.pc.fleet;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 2026-11-25, the pilot: the BTR scenario in the SITL lab - the vehicle's patrol, hits, phases, the lab-app files. */
class LabBtrTest {
    private static LabBtr btr() {
        double[][] s = LabBtr.across(0, 0, 0, 120, 110); // a watcher at the middle looking north
        return new LabBtr(null, s[0], s[1]);
    }

    @Test
    void itWaitsOutOfSightThenPatrolsAcrossTheWatchersView() {
        LabBtr b = btr();
        assertNull(b.pose(0), "out of sight before START");
        b.start(1000);
        double[] a = b.pose(1000);
        assertEquals(120, a[0], 1e-6, "120 m ahead of the watcher");
        assertEquals(-110, a[1], 1e-6, "at the left end");
        double[] mid = b.pose(1000 + Math.round(110 / LabBtr.SPEED_MS * 1000));
        assertEquals(0, mid[1], 0.5, "in the middle of the view");
        assertEquals(90, mid[2], 1e-6, "heading east, along the stretch");
        long leg = Math.round((220 / LabBtr.SPEED_MS + LabBtr.HALT_S) * 1000);
        double[] back = b.pose(1000 + leg + 2000);
        assertTrue(back[1] < 110, "on its way back");
        assertEquals(-90, back[2], 1e-6, "heading west");
        assertTrue(b.pose(1000 + 5000)[3] > b.pose(1000 + 1000)[3], "its wheels turn on: metres driven grow");
    }

    @Test
    void aDroneInItsBoxIsAHitThenItStopsThenItBurns() {
        LabBtr b = btr();
        b.start(0);
        double[] q = b.pose(10_000);
        assertTrue(b.touches(q[0], q[1], 1.0, Double.NaN, 10_000), "1 m over its middle");
        assertFalse(b.touches(q[0], q[1], 30, Double.NaN, 10_000), "30 m over it: no");
        assertFalse(b.touches(q[0] + 20, q[1], 1.0, Double.NaN, 10_000), "20 m off: no");
        assertTrue(b.touches(q[0], q[1], 12, 11.5, 10_000), "as low as its SITL ground lets it (above the real ground): a hit");
        assertEquals(1, b.hit(10_000));
        assertEquals(LabBtrLink.Phase.STOPPED, b.phase());
        double[] stopped = b.pose(10_000);
        assertArrayEquals(stopped, b.pose(60_000), 1e-9, "it doesn't move any more");
        assertEquals(2, b.hit(70_000));
        assertEquals(LabBtrLink.Phase.BURNING, b.phase());
        b.reset();
        assertEquals(LabBtrLink.Phase.WAITING, b.phase());
        assertNull(b.pose(80_000));
    }

    @Test
    void theStateAndCommandFilesRoundTrip() {
        LabBtrLink.State s = new LabBtrLink.State(1234, LabBtrLink.Phase.STOPPED, 1, 61.1859123, 11.3738456, 90.5,
                "127.0.0.100", List.of("127.0.0.101", "127.0.0.104"), List.of("127.0.0.100"));
        LabBtrLink.State back = LabBtrLink.parse(LabBtrLink.format(s));
        assertEquals(s.phase(), back.phase());
        assertEquals(s.hits(), back.hits());
        assertEquals(s.lat(), back.lat(), 1e-7);
        assertEquals(s.watcher(), back.watcher());
        assertEquals(s.reserves(), back.reserves());
        assertEquals(s.broken(), back.broken());
        assertEquals(List.of(), back.away(), "none away: an older lab's state reads the same");
        // F-158: the three not on their posts
        LabBtrLink.State a = new LabBtrLink.State(1234, LabBtrLink.Phase.WAITING, 0, 61.1859123, 11.3738456, 90.5,
                "127.0.0.100", List.of("127.0.0.101", "127.0.0.104"), List.of(),
                List.of(new LabBtrLink.Away("127.0.0.100", 850, false), new LabBtrLink.Away("127.0.0.104", 30, true)));
        assertEquals(a.away(), LabBtrLink.parse(LabBtrLink.format(a)).away());
        assertEquals("", back.reason(), "no reason: an older lab's state reads the same");
        assertTrue(back.alive(1234 + 2000));
        assertFalse(back.alive(1234 + LabBtrLink.ALIVE_MS + 1));
        assertNull(LabBtrLink.parse("phase=DRIVING\n"), "cut short: none");
        LabBtrLink.Command c = LabBtrLink.parseCommand("seq=42\ncommand=START\n");
        assertEquals(42, c.seq());
        assertEquals(LabBtrLink.START, c.command());
    }

    /**
     * F-214 (2026-11-26, the pilot's SITL session: the BTR setup stuck - the lab's console said "drone 1 is on the ground
     * 938 m from its post", the window's card never said why it waited): the lab writes its own reason in its state.
     */
    @Test
    void theLabSaysWhyItWaitsInItsState() {
        List<String> roles = List.of("127.0.0.100", "127.0.0.101", "127.0.0.104");
        List<LabBtrLink.Away> away = List.of(new LabBtrLink.Away("127.0.0.100", 938, false), new LabBtrLink.Away("127.0.0.104", 40, true));
        String why = LabBtrLink.reason(roles, away, List.of("127.0.0.101"));
        assertEquals("127.0.0.100 is landed 938 m from its post: fly it there; 127.0.0.101 is broken: restart the lab; "
                + "127.0.0.104 flies home to its post", why);
        assertEquals("", LabBtrLink.reason(roles, List.of(), List.of()), "all on their posts: none");
        LabBtrLink.State s = new LabBtrLink.State(1234, LabBtrLink.Phase.WAITING, 0, 61.1859123, 11.3738456, 90.5,
                "127.0.0.100", List.of("127.0.0.101", "127.0.0.104"), List.of("127.0.0.101"), away, why);
        assertEquals(why, LabBtrLink.parse(LabBtrLink.format(s)).reason());
        java.util.Map<String, String> names = java.util.Map.of("127.0.0.100", "November", "127.0.0.10", "Wrong");
        assertEquals("November is landed 938 m from its post: fly it there", LabBtrLink.named(
                "127.0.0.100 is landed 938 m from its post: fly it there", names::get, List.of("127.0.0.10", "127.0.0.100")));
    }

    /** Pictures to look at: the vehicle driving, stopped and burning, from a drone 60 m off and 15 m up. */
    @Test
    void picturesDrivingStoppedBurning(@TempDir Path tmp) throws Exception {
        Path out = Path.of(System.getProperty("btr.png.dir", tmp.toString()));
        LabBtr b = btr();
        b.start(0);
        long t = Math.round(110 / LabBtr.SPEED_MS * 1000); // in the middle
        String[] names = {"btr-driving.png", "btr-stopped.png", "btr-burning.png"};
        for (int i = 0; i < 3; i++) {
            if (i == 1) b.hit(t);
            if (i == 2) b.hit(t);
            BufferedImage img = new BufferedImage(640, 360, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img.createGraphics();
            g.setColor(new Color(0x9fbcd8));
            g.fillRect(0, 0, 640, 140);
            g.setColor(new Color(0x6f7f5a));
            g.fillRect(0, 140, 640, 220);
            g.dispose();
            float[] depth = new float[640 * 360];
            Scene.View v = new Scene.View(60, 0, 15, 0, -12, 0); // 60 m short of the stretch's middle, looking north at it
            b.draw(img, depth, v, t + 4000 + i * 1000L);
            int changed = 0;
            for (int y = 0; y < 360; y++) for (int x = 0; x < 640; x++) {
                int p = img.getRGB(x, y) & 0xffffff;
                if (p != 0x9fbcd8 && p != 0x6f7f5a) changed++;
            }
            assertTrue(changed > 200, names[i] + ": the vehicle is in the picture (" + changed + " px)");
            ImageIO.write(img, "png", out.resolve(names[i]).toFile());
        }
    }

    /** 2026-11-25: the watcher's overwatch saw nothing - the road was down a slope, under the camera's flat near ground. */
    @Test
    void onARoadDownASlopeItStandsOnTheGroundTheCameraDraws() {
        assertEquals(-7, LabBtr.drawnGround(-24, -7, 110), 1e-9, "16 m lower, 110 m off: on the camera's near ground");
        assertEquals(-24, LabBtr.drawnGround(-24, -7, LabGround.PLANE_M + 1), 1e-9, "past the near ground: its own");
        assertEquals(5, LabBtr.drawnGround(5, -7, 50), 1e-9, "higher than the camera: its own");
    }

    @Test
    void theRoadGoesWhereTheWatcherSeesIt() {
        // flat: the farthest try, all of it in sight, across the view (heading north: the stretch runs east - west)
        double[][] flat = LabBtr.seenStretch((n, e) -> 0, 0, 0, 0, 110);
        assertEquals(LabBtr.AHEAD_TRIES_M[0], flat[2][0], 1e-9);
        assertEquals(1, flat[2][1], 1e-9);
        assertEquals(flat[0][0], flat[1][0], 1e-9, "across the view");
        assertTrue(Math.abs(flat[1][1] - flat[0][1]) <= 2 * LabBtr.AHEAD_TRIES_M[0] * LabBtr.HALF_PER_AHEAD + 1e-9, "its ends in the camera's view");
        // falling away from the watcher (the Rena airfield's edge): still the farthest - it stands on the drawn ground
        double[][] slope = LabBtr.seenStretch((n, e) -> n > 20 ? -(n - 20) * 0.3 : 0, 0, 0, 0, 110);
        assertEquals(LabBtr.AHEAD_TRIES_M[0], slope[2][0], 1e-9);
        // a 6 m bank 45 m ahead: nearer than it
        double[][] bank = LabBtr.seenStretch((n, e) -> n > 43 && n < 47 ? 6 : 0, 0, 0, 0, 110);
        assertTrue(bank[2][0] < 45, "in front of the bank: " + bank[2][0] + " m");
        assertTrue(bank[2][1] >= LabBtr.SEEN_ENOUGH);
    }
}
