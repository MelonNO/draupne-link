package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-24, the pilot: a drone marked SAFE TO AUTOLAUNCH gets an extra icon on the map, and drones following a lead
 * a different one.
 */
class MapFleetSignsTest {

    private static BufferedImage canvas() {
        BufferedImage img = new BufferedImage(60, 60, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(0x404040));
        g.fillRect(0, 0, 60, 60);
        g.dispose();
        return img;
    }

    private static Graphics2D g(BufferedImage img) {
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        return g;
    }

    @Test
    void theLaunchBadgeSitsAtTheSignsUpperLeftInItsGreen() {
        // 2026-11-24, the pilot's SIGNAL icons: SAFE TO AUTOLAUNCH is a green disc with a white up-arrow, top left
        BufferedImage img = canvas();
        Graphics2D g = g(img);
        MapView.paintReserveBadge(g, 30, 30);
        g.dispose();
        int green = 0; // the disc round (19, 19), about 10 px across: its green, the arrow white in it
        for (int y = 13; y <= 25; y++) for (int x = 13; x <= 25; x++) if (green(img.getRGB(x, y))) green++;
        assertTrue(green > 25, "the badge's green at the sign's upper left: " + green + " pixels");
        for (int y = 30; y < 60; y++) for (int x = 30; x < 60; x++) assertFalse(green(img.getRGB(x, y)), "none elsewhere");
        assertEquals(0x404040, img.getRGB(42, 42) & 0xffffff, "the sign's own place left alone");
    }

    /** A colour as an 78 %-opaque fill over the test's grey ground leaves it: the SIGNAL set's solid signs. */
    private static boolean near(int rgb, Color c) {
        int[] want = {(int) Math.round(c.getRed() * 0.78 + 0x40 * 0.22), (int) Math.round(c.getGreen() * 0.78 + 0x40 * 0.22),
                (int) Math.round(c.getBlue() * 0.78 + 0x40 * 0.22)};
        int r = rgb >> 16 & 255, gr = rgb >> 8 & 255, b = rgb & 255;
        return Math.abs(r - want[0]) <= 6 && Math.abs(gr - want[1]) <= 6 && Math.abs(b - want[2]) <= 6
                || (rgb & 0xffffff) == (c.getRGB() & 0xffffff);
    }

    @Test
    void aFollowerHasASignOfItsOwn() {
        BufferedImage arrow = canvas(), follower = canvas();
        Graphics2D a = g(arrow), f = g(follower);
        MapView.paintNetSign(a, MapView.Kind.ACTIVE, Theme.OK, 30, 30);
        MapView.paintFollowerSign(f, Theme.OK, 30, 30);
        a.dispose();
        f.dispose();
        int differ = 0;
        for (int y = 0; y < 60; y++) for (int x = 0; x < 60; x++) if (arrow.getRGB(x, y) != follower.getRGB(x, y)) differ++;
        assertTrue(differ > 60, "not the arrow: " + differ + " pixels differ");
        int coloured = 0;
        for (int y = 15; y < 45; y++) for (int x = 15; x < 45; x++) if (near(follower.getRGB(x, y), Theme.OK)) coloured++;
        assertTrue(coloured > 20, "drawn in its colour: " + coloured);
    }

    /** 2026-11-24, the pilot: the SAFE TO AUTOLAUNCH badge on the FLEET tab's row too. */
    @Test
    void theFleetRowOfAMarkedDroneShowsTheLaunchBadge() {
        FleetCards.Card plain = new FleetCards.Card("MobileAlpha", true, MapView.Kind.ASLEEP, "DEEP SLEEP", 3.8, 1000, 80, false,
                60_000, 2, 5000, 3, 3, 10, 0, 0, 250, 20, null, null);
        assertFalse(plain.reserve(), "not marked by default");
        FleetCards.Card marked = plain.withReserve(true);
        assertTrue(marked.reserve());
        assertSame(marked, marked.withReserve(true));
        int green = (MapView.RESERVE_COLOR.getRGB() & 0xffffff);
        assertEquals(0, countColour(row(plain), green), "no badge on a drone not marked");
        assertTrue(countColour(row(marked), green) > 10, "the green launch badge at the row's sign");
        assertTrue(marked.withWas("WAS IDLE").reserve() && marked.withFc("ARDU").reserve(), "kept through the card's other copies");
    }

    private static BufferedImage row(FleetCards.Card c) {
        BufferedImage img = new BufferedImage(320, 30, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = g(img);
        FleetManagementPanel.paintRow(g, c, 320, 30, false);
        g.dispose();
        return img;
    }

    private static int countColour(BufferedImage img, int rgb) {
        int n = 0;
        for (int y = 0; y < img.getHeight(); y++) for (int x = 0; x < 40; x++) if (green(img.getRGB(x, y))) n++;
        return n;
    }

    /** The launch badge's green (antialiased at its edge too): green well over red and blue. */
    private static boolean green(int rgb) {
        int r = rgb >> 16 & 255, g = rgb >> 8 & 255, b = rgb & 255;
        return g > r + 50 && g > b + 30;
    }

    @Test
    void aDroneWithoutTheFlagsIsAsBefore() {
        MapView.NetDrone d = new MapView.NetDrone("MobileAlpha", 61, 11, "IDLE", MapView.Kind.ACTIVE, false, null, null, Double.NaN, false);
        assertFalse(d.reserve());
        assertFalse(d.follower());
    }
}
