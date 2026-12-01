package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-24, the pilot: "Remove the word mobile from all drone names in the map. Change it to drone. In the fleet
 * management and group flight it is sufficient with only alpha bravo etc", "Make the height and state appear in the
 * fleet management" and "In the group tab ... if a drone name is pressed it is the same as if a drone is pressed in the
 * right menu". Names made up.
 */
class DroneNamesRowsTest {
    @Test
    void namesAsShown() {
        assertEquals("Drone Alpha", DroneNames.map("MobileAlpha"));
        assertEquals("Alpha", DroneNames.list("MobileAlpha"));
        assertEquals("Alpha", DroneNames.list("mobilealpha".replace("mobilea", "mobileA")));
        assertEquals("Drone 7", DroneNames.map("MOBILE7"));
        assertEquals("Mobile", DroneNames.list("Mobile"), "nothing after it: left as it is");
        assertEquals("Hawk", DroneNames.map("Hawk"), "another name: as it is");
        assertEquals("AutoMobileX", DroneNames.list("AutoMobileX"), "only a leading Mobile");
        assertNull(DroneNames.map(null));
        assertEquals("ALPHA", OsdFleet.shortName("MOBILEALPHA"), "the OSD's own: the same word");
    }

    private static FleetCards.Card card(String name) {
        return new FleetCards.Card(name, false, MapView.Kind.ACTIVE, "ACTIVE", 3.9, 1000, 80, false, -1, 0, 1000,
                3, 3, 12, 0, 0, FleetCards.NO_TEMP, FleetCards.NO_TEMP, null, null);
    }

    @Test
    void aRowCarriesItsHeightAndState() {
        FleetCards.Card c = card("MobileAlpha");
        assertNull(c.flightLine(), "nothing known: no second line");
        assertEquals("62 M  IN GROUP", c.withFlight(61.6, "IN GROUP").flightLine());
        assertEquals("62 M", c.withFlight(61.6, null).flightLine());
        assertEquals("HOLDING AT 40 M", c.withFlight(Double.NaN, "HOLDING AT 40 M").flightLine());
        FleetCards.Card f = c.withFlight(10, "X");
        assertEquals(10, f.withReserve(true).heightM(), 1e-9, "kept through the other with-steps");
        assertEquals("X", f.withFc("ARDU").withBlind(false).withWas(null).state());
    }

    @Test
    void aFleetRowShowsTheShortNameAndItsFlight() {
        BufferedImage img = new BufferedImage(FleetManagementPanel.BODY_WIDTH, 30, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        Theme.install();
        FleetManagementPanel.paintRow(g, card("MobileAlpha").withFlight(62, "CATCHING UP"), FleetManagementPanel.BODY_WIDTH, 30, false);
        FleetManagementPanel.paintRow(g, card("MobileAlpha").withFlight(62, "CATCHING UP"), FleetManagementPanel.BODY_WIDTH, 21, false);
        g.dispose(); // both heights paint (two lines at 30, one at 21) without throwing
    }

    @Test
    void aNameClickedInGroupFlightPicksItInFleet() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            Theme.install();
            List<String> picked = new ArrayList<>();
            FleetManagementPanel fleet = new FleetManagementPanel(new FleetManagementPanel.Actions() {
                public void mode(String phone, int mode, int intervalMin) {
                }

                public void clips(String phone) {
                }

                public void cancel(String phone) {
                }

                @Override
                public void picked(String phone) {
                    picked.add(phone);
                }
            });
            fleet.setCards(List.of(card("MobileAlpha"), card("MobileBravo")));
            List<String> log = new ArrayList<>();
            FleetOps ops = FleetOpsTest.ops("MobileAlpha", log);
            try {
                GroupFlightPanel p = new GroupFlightPanel(ops);
                fleet.setGroupPanel(p);
                p.refresh(List.of(card("MobileAlpha"), GroupFlightPanelTest.inTheAir("MobileBravo"))); // 2026-12-01 (Q-105): ADD offers it in the air only
                javax.swing.JLabel bravo = p.labelOf("Bravo");
                assertNotNull(bravo, "Bravo listed as a drone to add: " + p.texts());
                for (java.awt.event.MouseListener l : bravo.getMouseListeners())
                    l.mousePressed(new java.awt.event.MouseEvent(bravo, java.awt.event.MouseEvent.MOUSE_PRESSED, 0, 0, 1, 1, 1, false));
                assertEquals(List.of("MobileBravo"), picked, "the map shows it, as FLEET's row click");
                assertEquals("MobileBravo", fleet.selected(), "and FLEET has it selected");
            } finally {
                ops.close();
            }
        });
    }
}
