package de.droiddrone.pc.gui;

import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;

import static org.junit.jupiter.api.Assertions.*;

/** Builder N's parked row (only while disarmed) and health line (warnings in the warning colour) in the rover panel. Offscreen. */
class RoverPanelParkHealthTest {
    static RoverWire.State state(boolean armed) {
        RoverWire.State s = new RoverWire.State();
        s.flags = RoverWire.FLAG_FC_LINK | (armed ? RoverWire.FLAG_ARMED : 0);
        s.piTempC = 52;
        s.extras.put(RoverParkWire.EXTRA_PARK, new RoverParkWire.Park(RoverParkWire.Park.NORMAL, 1, 0, 0, 0, 0, 20).encode());
        return s;
    }

    @Test
    void theParkedRowOnlyWhileDisarmed() throws Exception {
        RoverPanelSettingsTest t = new RoverPanelSettingsTest();
        SwingUtilities.invokeAndWait(() -> {
            RoverPanel p = new RoverPanel();
            p.follow(t.driving);
            assertFalse(p.parkShown(), "no state");
            t.driving.drive().onRoverState(state(false));
            p.follow(t.driving);
            assertTrue(p.parkShown(), "disarmed");
            t.driving.drive().onRoverState(state(true));
            p.follow(t.driving);
            assertFalse(p.parkShown(), "armed");
        });
    }

    @Test
    void theHealthLineWithItsWarnings() throws Exception {
        RoverPanelSettingsTest t = new RoverPanelSettingsTest();
        SwingUtilities.invokeAndWait(() -> {
            RoverPanel p = new RoverPanel();
            RoverWire.State s = state(false);
            s.extras.put(RoverParkWire.EXTRA_HEALTH, new RoverParkWire.Health(RoverParkWire.Health.UNDER_VOLTAGE, 9000, 10, 900, 100).encode());
            s.extras.put(RoverParkWire.EXTRA_ROUTER, new RoverParkWire.Router(RoverParkWire.Router.READ_OK, -60, -97, -10, 5, 4,
                    "op", 3, 10, 20).encode()); // read, not CONNECTED: 4G down
            t.driving.drive().onRoverState(s);
            p.follow(t.driving);
            String h = p.healthText();
            assertNotNull(h);
            String warn = String.format("#%06x", Theme.WARN.getRGB() & 0xFFFFFF);
            assertTrue(h.contains("<font color='" + warn + "'><b>PI UNDER-VOLTAGE</b></font>"), h);
            assertTrue(h.contains("<font color='" + warn + "'><b>MOBILE NETWORK DOWN</b></font>"), h); // builder N's words
            assertTrue(h.contains("Pi 52"), h);
            assertFalse(h.contains("<b>Pi 52"), "the rest in plain colour");
            RoverWire.State none = new RoverWire.State();
            none.flags = RoverWire.FLAG_FC_LINK;
            t.driving.drive().onRoverState(none);
            p.follow(t.driving);
            assertNull(p.healthText(), "an older Pi: no line");
        });
    }

    @Test
    void whichSegmentsWarn() {
        assertTrue(RoverPanel.healthWarns("PI UNDER-VOLTAGE"));
        assertTrue(RoverPanel.healthWarns("4G DOWN"));
        assertTrue(RoverPanel.healthWarns("4G LOGIN REFUSED"));
        assertTrue(RoverPanel.healthWarns("NO CAMERA"));
        assertFalse(RoverPanel.healthWarns("4G ?"), "not read yet: no warning");
        assertFalse(RoverPanel.healthWarns("4G -97 dBm 4G"));
        assertFalse(RoverPanel.healthWarns("video SMALL 640x360 0.9 Mbit/s"));
        assertFalse(RoverPanel.healthWarns("under-voltage earlier"));
        assertEquals("", RoverPanel.healthHtml(""));
    }

    @Test
    void theHealthLineOnThePictureAwayFromItsCentre() {
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(640, 360, java.awt.image.BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = img.createGraphics();
        try {
            java.awt.Rectangle picture = new java.awt.Rectangle(0, 0, 640, 360);
            assertFalse(RoverOsd.paintHealth(g, picture, null));
            RoverWire.State s = state(false);
            s.extras.put(RoverParkWire.EXTRA_HEALTH, new RoverParkWire.Health(RoverParkWire.Health.UNDER_VOLTAGE, 9000, 10, 900, 100).encode());
            assertTrue(RoverOsd.paintHealth(g, picture, s));
            boolean bottom = false;
            for (int x = 0; x < 640; x++) for (int y = 300; y < 360; y++) if ((img.getRGB(x, y) & 0xFFFFFF) != 0) bottom = true;
            assertTrue(bottom, "drawn low in the picture");
            for (int x = 220; x < 420; x++) for (int y = 120; y < 240; y++) assertEquals(0, img.getRGB(x, y) & 0xFFFFFF, "the centre left alone");
        } finally {
            g.dispose();
        }
    }
}
