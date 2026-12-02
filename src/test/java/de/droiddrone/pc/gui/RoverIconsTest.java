package de.droiddrone.pc.gui;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.rover.RoverRules;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * Round 4: the pilot's rover pack - every state the app knows for a vehicle maps to its rover sign, the sixteen are
 * drawn and differ, they stay in their 32-unit box, a drone's signs and codes are what they were. Pictures (every sign
 * at map size and 4x on a light and a dark map, beside the drone sign of the same state) go to
 * %LOCALAPPDATA%\DraupneRover\round4\shots\k-rover-signs-*.png when that folder is there.
 */
class RoverIconsTest {
    static BufferedImage draw(RoverIcons.Form f, int px, Color bg) {
        BufferedImage img = new BufferedImage(px, px, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(bg);
        g.fillRect(0, 0, px, px);
        RoverIcons.paint(g, f, px / 2.0, px / 2.0, 4, Double.NaN);
        g.dispose();
        return img;
    }

    @Test
    void everyStateMapsToItsRoverSign() {
        assertEquals(RoverIcons.Form.ACTIVE, RoverIcons.of(DroneIcons.Sign.ACTIVE, 0));
        assertEquals(RoverIcons.Form.FLOWN, RoverIcons.of(DroneIcons.Sign.FLOWN, 0));
        assertEquals(RoverIcons.Form.ARMED, RoverIcons.of(DroneIcons.Sign.ARMED, 0));
        for (String k : new String[]{"FOLLOWER", "STANDBY", "SLEEP", "OVERWATCH", "UNKNOWN", "LOST", "OOA"}) {
            assertEquals(RoverIcons.Form.valueOf(k), RoverIcons.of(DroneIcons.Sign.valueOf(k), 0), k);
        }
        // the autopilot's forms from the rover's mode (DroneIcons.apCodeOf(mode, true))
        int[][] modes = {{RoverRules.MODE_HOLD, RoverIcons.Form.AP_HOLD.ordinal()}, {RoverRules.MODE_LOITER, RoverIcons.Form.AP_LOITER.ordinal()},
                {RoverRules.MODE_CIRCLE, RoverIcons.Form.AP_LOITER.ordinal()}, {RoverRules.MODE_GUIDED, RoverIcons.Form.AP_GUIDED.ordinal()},
                {RoverRules.MODE_RTL, RoverIcons.Form.AP_RTL.ordinal()}, {RoverRules.MODE_SMART_RTL, RoverIcons.Form.AP_RTL.ordinal()},
                {RoverRules.MODE_DOCK, RoverIcons.Form.AP_DOCK.ordinal()}, {RoverRules.MODE_AUTO, RoverIcons.Form.AP_OTHER.ordinal()},
                {RoverRules.MODE_FOLLOW, RoverIcons.Form.AP_OTHER.ordinal()}};
        for (int[] m : modes) {
            int code = DroneIcons.apCodeOf(m[0], true);
            DroneIcons.Sign sign = DroneIcons.autopilotSign(DroneIcons.apBits(code));
            assertNotNull(sign, "mode " + m[0] + " carries an autopilot sign");
            assertEquals(RoverIcons.Form.values()[m[1]], RoverIcons.of(sign, code), "mode " + RoverRules.modeName(m[0]));
            assertEquals(code, RoverIcons.apCode(DroneIcons.apBits(code)));
        }
        assertEquals(DroneIcons.AP_NONE, DroneIcons.apCodeOf(RoverRules.MODE_MANUAL, true), "driven: no chip");
    }

    @Test
    void aDronesCodesAndSignsAreUnchanged() {
        for (int mode = -1; mode < 40; mode++) {
            int c = DroneIcons.apCodeOf(mode, false);
            assertNotEquals(DroneIcons.AP_HOLD, c, "a drone never has a rover's HOLD form: mode " + mode);
            assertEquals(DroneIcons.apCodeOf(mode), c);
        }
        for (int code = DroneIcons.AP_OTHER; code <= DroneIcons.AP_LAND; code++) {
            assertEquals(code << DroneIcons.AP_SHIFT, DroneIcons.apBits(code));
        }
        assertEquals(DroneIcons.Sign.AP_LAND, DroneIcons.autopilotSign(DroneIcons.apBits(DroneIcons.AP_LAND)));
        assertEquals(DroneIcons.Sign.AP_LOITER, DroneIcons.autopilotSign(DroneIcons.apBits(DroneIcons.AP_LOITER)));
    }

    @Test
    void theSixteenAreDrawnDifferAndStayInTheirBox() throws Exception {
        Set<String> seen = new HashSet<>();
        for (RoverIcons.Form f : RoverIcons.Form.values()) {
            BufferedImage img = draw(f, 160, new Color(128, 128, 128)); // 4x: the 32-unit box is 128 px, 16 px round it
            int drawn = 0, outside = 0;
            StringBuilder key = new StringBuilder();
            for (int y = 0; y < 160; y++) {
                for (int x = 0; x < 160; x++) {
                    int rgb = img.getRGB(x, y) & 0xffffff;
                    if (rgb == 0x808080) continue;
                    drawn++;
                    // the box +-16 units, its halos may reach a unit past it (the SVG's own clip): never 1.5 units out
                    if (x < 10 || y < 10 || x > 149 || y > 149) outside++;
                    if ((x + y * 7) % 13 == 0) key.append(Integer.toHexString(rgb));
                }
            }
            assertTrue(drawn > 800, f + " drawn: " + drawn);
            assertEquals(0, outside, f + ": inside its 32-unit box (halos a unit past it at most)");
            assertTrue(seen.add(key.toString()), f + " differs from the others");
        }
        File dir = new File(System.getenv().getOrDefault("LOCALAPPDATA", ""), "DraupneRover/round4/shots");
        if (dir.isDirectory()) {
            for (String[] map : new String[][]{{"light", "efe9dc"}, {"dark", "0a0a0a"}}) {
                javax.imageio.ImageIO.write(sheet(new Color(Integer.parseInt(map[1], 16))), "png", new File(dir, "k-rover-signs-" + map[0] + ".png"));
            }
        }
    }

    static FleetCards.Card card(String name, MapView.Kind kind, String badge, int ap) {
        return new FleetCards.Card(name, true, kind, badge, 3.9, 1000, 80, false, 60_000, 2, 5000, 3, 3, 10, 0, 0, 250, 20, null, null, -1,
                false, null, null, false, Double.NaN, badge, false, false, ap);
    }

    /** FLEET's rows: drones and rovers in one list, each with its own kind of sign (the rover's from the pack). */
    @Test
    void fleetRowsShowRoversWithTheirOwnSigns() throws Exception {
        FleetCards.Card[] cards = {
                card("MobileAlpha", MapView.Kind.ACTIVE, "ACTIVE", 0),
                card("RoverZulu", MapView.Kind.ACTIVE, "ACTIVE", 0),
                card("MobileBravo", MapView.Kind.ACTIVE, FleetCards.ARMED_NO_PILOT, DroneIcons.AP_LOITER),
                card("RoverYankee", MapView.Kind.ACTIVE, FleetCards.ARMED_NO_PILOT, DroneIcons.AP_HOLD),
                card("RoverX-ray", MapView.Kind.ACTIVE, FleetCards.ARMED_NO_PILOT, DroneIcons.AP_GUIDED),
                card("MobileCharlie", MapView.Kind.ASLEEP, "ASLEEP", 0),
                card("RoverWhiskey", MapView.Kind.OVERWATCH, "OVERWATCH", 0),
                card("RoverVictor", MapView.Kind.STANDBY, "STANDBY", 0),
                card("RoverUniform", MapView.Kind.LOST, "LOST", 0)};
        int w = 520, h = FleetManagementPanel.ROW;
        BufferedImage img = new BufferedImage(w, h * cards.length, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        for (int i = 0; i < cards.length; i++) {
            Graphics2D r = (Graphics2D) g.create(0, i * h, w, h);
            FleetManagementPanel.paintRow(r, cards[i], w, h, false);
            r.dispose();
        }
        g.dispose();
        // the drone's row and the rover's of one state differ in the sign's place, nowhere else is asked
        int differ = 0;
        for (int y = 4; y < h - 4; y++) for (int x = 2; x < 36; x++) if (img.getRGB(x, y) != img.getRGB(x, h + y)) differ++;
        assertTrue(differ > 80, "the rover's sign is not the drone's: " + differ);
        File dir = new File(System.getenv().getOrDefault("LOCALAPPDATA", ""), "DraupneRover/round4/shots");
        if (dir.isDirectory()) {
            BufferedImage big = new BufferedImage(w * 2, h * cards.length * 2, BufferedImage.TYPE_INT_RGB);
            Graphics2D b = big.createGraphics();
            b.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
            b.drawImage(img, 0, 0, w * 2, h * cards.length * 2, null);
            b.dispose();
            javax.imageio.ImageIO.write(img, "png", new File(dir, "k-fleet-rows.png"));
            javax.imageio.ImageIO.write(big, "png", new File(dir, "k-fleet-rows-2x.png"));
        }
    }

    /** Each rover sign beside the drone's of its state: at map size (1x), then at 4x; a row each. */
    static BufferedImage sheet(Color bg) {
        RoverIcons.Form[] forms = RoverIcons.Form.values();
        int rowH = 140, w = 760;
        BufferedImage img = new BufferedImage(w, rowH * forms.length / 2 + 20, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(bg);
        g.fillRect(0, 0, img.getWidth(), img.getHeight());
        g.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        boolean dark = bg.getRed() < 100;
        for (int i = 0; i < forms.length; i++) {
            RoverIcons.Form f = forms[i];
            int col = i % 2, row = i / 2, x0 = 10 + col * 380, y0 = 10 + row * rowH;
            DroneIcons.Sign d = droneOf(f);
            if (d != null) DroneIcons.paintSign(g, d, x0 + 20, y0 + 30, 1, Double.NaN);
            RoverIcons.paint(g, f, x0 + 56, y0 + 30, 1, Double.NaN);
            RoverIcons.paint(g, f, x0 + 92, y0 + 30, 1, 40); // turned 40 degrees (a moving one turns)
            RoverIcons.paint(g, f, x0 + 250, y0 + 68, 4, Double.NaN);
            g.setColor(dark ? new Color(0xe6e6e0) : new Color(0x3a3a32));
            g.setFont(Theme.headingFont(12f));
            g.drawString(f.name(), x0 + 4, y0 + 66);
            g.setFont(Theme.font(java.awt.Font.PLAIN, 10f));
            g.drawString("drone   rover   turned", x0 + 6, y0 + 8);
        }
        g.dispose();
        return img;
    }

    static DroneIcons.Sign droneOf(RoverIcons.Form f) {
        return switch (f) {
            case AP_OTHER, AP_DOCK -> DroneIcons.Sign.AP_OTHER;
            case AP_GUIDED -> DroneIcons.Sign.AP_GUIDED;
            case AP_HOLD, AP_LOITER -> DroneIcons.Sign.AP_LOITER;
            case AP_RTL -> DroneIcons.Sign.AP_RTL;
            default -> DroneIcons.Sign.valueOf(f.name());
        };
    }
}
