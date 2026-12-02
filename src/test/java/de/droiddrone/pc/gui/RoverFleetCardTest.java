package de.droiddrone.pc.gui;

import de.droiddrone.pc.ControlLink;
import org.junit.jupiter.api.Test;

import javax.swing.AbstractButton;
import javax.swing.JComboBox;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 6 (the pilot: "When pressing a rover in the fleet management the deep sleep and check every buttons should be
 * removed"): a selected rover's card in FLEET has no DEEP SLEEP and no CHECK EVERY - as its PILOT / CONTROL card since
 * round 4 - and its OVERWATCH (constant for a rover) is pressable; a drone's card is as it was.
 */
class RoverFleetCardTest {
    private static FleetCards.Card card(String name, String badge) {
        return new FleetCards.Card(name, true, MapView.Kind.ACTIVE, badge, 3.8, 0, 60, false, -1, 5, 2_000, 3, 1, 9, 0, 0,
                FleetCards.NO_TEMP, FleetCards.NO_TEMP, null, null, -1);
    }

    private static AbstractButton button(Container c, String text) {
        for (Component k : c.getComponents()) {
            if (k instanceof AbstractButton b && text.equals(b.getText())) return b;
            if (k instanceof Container inner) {
                AbstractButton f = button(inner, text);
                if (f != null) return f;
            }
        }
        return null;
    }

    private static JComboBox<?> every(Container c) {
        for (Component k : c.getComponents()) {
            if (k instanceof JComboBox<?> b) return b;
            if (k instanceof Container inner) {
                JComboBox<?> f = every(inner);
                if (f != null) return f;
            }
        }
        return null;
    }

    @Test
    void aRoversCardHasNoDeepSleepNorCheckEveryAndItsOverwatchGoes() throws Exception {
        Theme.install();
        List<String> calls = new CopyOnWriteArrayList<>();
        FleetManagementPanel p = new FleetManagementPanel(new FleetManagementPanel.Actions() {
            public void mode(String phone, int mode, int intervalMin) {
                calls.add(phone + " " + mode);
            }

            public void clips(String phone) {
            }

            public void cancel(String phone) {
            }
        });
        SwingUtilities.invokeAndWait(() -> p.setCards(List.of(card("RoverYankee", "ACTIVE"), card("MobileZulu", "ASLEEP"))));
        assertEquals("2 VEHICLES", p.countText(), "round 5: a rover is no drone in the count");
        for (int round = 0; round < 2; round++) { // the drone's card back as it was after the rover's, both ways
            SwingUtilities.invokeAndWait(() -> p.select("RoverYankee"));
            assertNull(button(p, "DEEP SLEEP"), "no DEEP SLEEP on a rover's card");
            assertNull(every(p), "no CHECK EVERY on a rover's card");
            assertTrue(button(p, "PILOTED").isEnabled());
            assertTrue(button(p, "OVERWATCH").isEnabled(), "OVERWATCH stays, and goes");
            assertFalse(button(p, "STANDBY").isEnabled(), "STANDBY as before (round 4: none from FLEET for a rover)");
            SwingUtilities.invokeAndWait(button(p, "OVERWATCH")::doClick);
            assertEquals("RoverYankee " + ControlLink.POWER_OVERWATCH, calls.get(calls.size() - 1));

            SwingUtilities.invokeAndWait(() -> p.select("MobileZulu"));
            for (String t : List.of("PILOTED", "STANDBY", "OVERWATCH", "DEEP SLEEP")) {
                assertNotNull(button(p, t), t + " on a drone's card");
                assertTrue(button(p, t).isEnabled(), t);
            }
            assertNotNull(every(p), "a drone's CHECK EVERY");
            assertTrue(every(p).isEnabled());
            SwingUtilities.invokeAndWait(button(p, "OVERWATCH")::doClick);
            assertEquals("MobileZulu " + ControlLink.POWER_OVERWATCH, calls.get(calls.size() - 1), "the drone's OVERWATCH as ever");
        }
        String dir = System.getenv("DRAUPNE_SHOTS"); // offscreen pictures of both cards, only when asked
        if (dir != null) {
            for (String who : List.of("RoverYankee", "MobileZulu")) {
                SwingUtilities.invokeAndWait(() -> {
                    p.setOpen(true, false);
                    p.select(who);
                    p.setSize(p.getPreferredSize().width, Math.max(300, p.getPreferredSize().height));
                    layout(p);
                    java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(p.getWidth(), p.getHeight(),
                            java.awt.image.BufferedImage.TYPE_INT_RGB);
                    java.awt.Graphics2D g = img.createGraphics();
                    p.paint(g);
                    g.dispose();
                    try {
                        javax.imageio.ImageIO.write(img, "png", java.nio.file.Path.of(dir, "N-fleet-card-" + (who.startsWith("Rover") ? "rover" : "drone") + ".png").toFile());
                    } catch (java.io.IOException e) {
                        throw new java.io.UncheckedIOException(e);
                    }
                });
            }
        }
    }

    private static void layout(Component c) {
        c.doLayout();
        if (c instanceof Container k) for (Component in : k.getComponents()) layout(in);
    }
}
