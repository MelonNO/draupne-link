package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.SwingUtilities;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * GROUP FLIGHT (2026-11-24, the pilot: "a side tab for group flight ... inside the fleet tab ... showing who is inside a
 * group and the height etc. the group design stuff should be inside here"): what it lists and what its buttons press.
 * Names made up.
 */
class GroupFlightPanelTest {
    static FleetCards.Card card(String name, MapView.Kind kind) {
        return new FleetCards.Card(name, false, kind, "ACTIVE", Double.NaN, -1, 50, false, -1, 0, 1000,
                3, 1, 9, 0, 0, FleetCards.NO_TEMP, FleetCards.NO_TEMP, null, null);
    }

    /**
     * 2026-12-01 (Q-105): a drone awake and in the air with nobody at its sticks - FLEET's ARMED - NO PILOT sign; only
     * such a drone is offered to ADD.
     */
    static FleetCards.Card inTheAir(String name) {
        return new FleetCards.Card(name, false, MapView.Kind.ACTIVE, FleetCards.ARMED_NO_PILOT, Double.NaN, -1, 50, false, -1, 0, 1000,
                3, 1, 9, 0, 0, FleetCards.NO_TEMP, FleetCards.NO_TEMP, null, null);
    }

    @Test
    void beforeAGroupItListsTheDronesToAddAndStartsWithThem() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            Theme.install();
            List<String> log = new ArrayList<>();
            FleetOps ops = FleetOpsTest.ops("MobileAlpha", log);
            try {
                GroupFlightPanel p = new GroupFlightPanel(ops);
                p.refresh(List.of(card("MobileAlpha", MapView.Kind.ACTIVE), inTheAir("MobileBravo"), // 2026-12-01 (Q-105): in the air
                        card("MobileCharlie", MapView.Kind.OUT_OF_ACTION)));
                List<String> t = p.texts();
                assertEquals("NO GROUP - NEXT LEAD Alpha", t.get(0)); // shown as "Alpha" (2026-11-24, the pilot)
                assertTrue(t.contains("Bravo"), "a drone to add: " + t);
                assertFalse(t.contains("Alpha"), "not the lead itself: " + t);
                assertFalse(t.contains("Charlie"), "not one out of action: " + t);
                assertTrue(t.contains("None marked SAFE TO AUTOLAUNCH."), t.toString());
                JButton start = p.buttonStarting("START");
                assertFalse(start.isEnabled(), "nobody added yet");
                assertNotNull(p.buttonStarting("GROUP DESIGN"), "the design is here, before a group");
                assertNull(p.designPanel(), "folded shut at first");
                assertNull(p.buttonStarting("END"), "no END without a group");

                p.buttonStarting("ADD").doClick();
                assertTrue(ops.isChosen("MobileBravo"));
                assertNotNull(p.buttonStarting("LEAVE OUT"), "added: it can be left out again");
                start = p.buttonStarting("START");
                assertEquals("START: 1 FOLLOW ALPHA", start.getText(), "the button in capitals, as all of them");
                assertTrue(start.isEnabled());
                start.doClick();
                assertTrue(log.stream().anyMatch(l -> l.contains("isn't reachable")), "START pressed FOLLOW GROUP: " + log);
            } finally {
                ops.close();
            }
        });
    }

    /**
     * 2026-11-30 (suspected in the baseline scenes): ADD was offered for a Betaflight drone. A follower flies ArduPilot's
     * GUIDED targets from its phone (FL-2; AP-13: ArduPilot 4.7+ for follow), and only an ArduPilot phone reports to the
     * group: START said "MobileBravo hasn't reported." A drone FLEET knows to fly another FC is left out; one whose type
     * isn't known (never connected here) stays - START asks it. One chosen before stays listed, to be left out.
     */
    @Test
    void aDroneKnownToFlyAnotherFlightControllerIsNotOfferedToAdd() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            Theme.install();
            List<String> log = new ArrayList<>();
            FleetOps ops = FleetOpsTest.ops("MobileAlpha", log);
            try {
                GroupFlightPanel p = new GroupFlightPanel(ops);
                // 2026-12-01 (Q-105): the others in the air - only the FC type leaves one out here
                List<FleetCards.Card> cards = List.of(card("MobileAlpha", MapView.Kind.ACTIVE).withFc("ARDU"),
                        inTheAir("MobileBravo").withFc("BTFL"), inTheAir("MobileCharlie").withFc("ARDU"),
                        inTheAir("MobileDelta"), card("MobileEcho", MapView.Kind.ASLEEP).withFc("INAV"));
                p.refresh(cards);
                List<String> t = p.texts();
                assertTrue(t.contains("Charlie"), "an ArduPilot drone to add: " + t);
                assertTrue(t.contains("Delta"), "its type not known here: offered, START asks it - " + t);
                assertFalse(t.contains("Bravo"), "not a Betaflight drone: " + t);
                assertFalse(t.contains("Echo"), "nor INAV: " + t);
                ops.choose("MobileBravo", true); // chosen before its type was known
                p.refresh(cards);
                assertTrue(p.texts().contains("Bravo"), "still listed, to be left out: " + p.texts());
                p.buttonStarting("LEAVE OUT").doClick();
                assertFalse(ops.isChosen("MobileBravo"));
                p.refresh(cards);
                assertFalse(p.texts().contains("Bravo"), p.texts().toString());
            } finally {
                ops.close();
            }
        });
    }

    /**
     * 2026-12-01 (Q-105, the pilot: "Offer only drones awake and in the air"): ADD offered sleeping drones (STANDBY, DEEP
     * SLEEP, OVERWATCH) and drones on the ground - START then said why one couldn't come. Now only a drone awake and in
     * the air (armed, nobody at its sticks). One chosen before stays listed, to be left out. Before Q-105 Charlie (on the
     * ground) and the sleepers were offered.
     */
    @Test
    void addOffersOnlyDronesAwakeAndInTheAir() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            Theme.install();
            List<String> log = new ArrayList<>();
            FleetOps ops = FleetOpsTest.ops("MobileAlpha", log);
            try {
                GroupFlightPanel p = new GroupFlightPanel(ops);
                List<FleetCards.Card> cards = List.of(card("MobileAlpha", MapView.Kind.ACTIVE), inTheAir("MobileBravo"),
                        card("MobileCharlie", MapView.Kind.ACTIVE), card("MobileDelta", MapView.Kind.STANDBY),
                        card("MobileEcho", MapView.Kind.ASLEEP), card("MobileFoxtrot", MapView.Kind.OVERWATCH));
                p.refresh(cards);
                List<String> t = p.texts();
                assertTrue(t.contains("Bravo"), "awake and in the air: offered - " + t);
                for (String n : List.of("Charlie", "Delta", "Echo", "Foxtrot")) assertFalse(t.contains(n), n + " is not offered: " + t);
                assertEquals(1, t.stream().filter("ADD"::equals).count(), "one ADD: " + t);
                ops.choose("MobileCharlie", true); // chosen while it flew, landed since
                p.refresh(cards);
                assertTrue(p.texts().contains("Charlie"), "still listed, to be left out: " + p.texts());
                // nothing in the air: said so
                p.refresh(List.of(card("MobileAlpha", MapView.Kind.ACTIVE), card("MobileDelta", MapView.Kind.STANDBY)));
                ops.choose("MobileCharlie", false);
                p.refresh(List.of(card("MobileAlpha", MapView.Kind.ACTIVE), card("MobileDelta", MapView.Kind.STANDBY)));
                assertTrue(p.texts().contains("No other drones in the air."), p.texts().toString());
            } finally {
                ops.close();
            }
        });
    }

    /** 2026-11-24, the pilot: "put the group design settings inside the group flight" - taken as set, while they fit. */
    @Test
    void theGroupDesignIsSetInThePanel() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            Theme.install();
            Made m = new Made();
            m.view = new FleetOps.GroupView(false, "MobileAlpha", List.of(), List.of(), 40, List.of(), "none marked", false, false);
            GroupFlightPanel p = new GroupFlightPanel(m);
            p.buttonStarting("GROUP DESIGN").doClick();
            GroupDesignPanel d = p.designPanel();
            assertNotNull(d);
            assertTrue(d.cell.isEnabled(), "no group: changeable");
            d.cell.setValue(30);
            assertEquals(30, m.design.cellM(), 1e-9, "taken at once");
            int before = m.pressed.size();
            d.ceiling.setValue(30); // under the floor and the layers: doesn't fit
            assertNotNull(d.problems());
            assertEquals(before, m.pressed.size(), "a setting that doesn't fit is not taken");
            assertEquals(30, m.design.cellM(), 1e-9);
        });
    }

    /** A made-up fleet for the active case: a group flying needs no link here. */
    private static final class Made implements GroupFlightPanel.Fleet {
        FleetOps.GroupView view;
        final List<String> pressed = new ArrayList<>();

        public FleetOps.GroupView groupView() {
            return view;
        }

        public void choose(String phone, boolean in) {
            pressed.add((in ? "ADD " : "LEAVE OUT ") + phone);
        }

        public void startGroup() {
            pressed.add("START");
        }

        public void endGroup() {
            pressed.add("END");
        }

        public void floorStep(double deltaM) {
            pressed.add("FLOOR " + (deltaM > 0 ? "+" : "") + Math.round(deltaM));
        }

        de.droiddrone.pc.air.AirParams design = de.droiddrone.pc.air.AirParams.defaults();

        public de.droiddrone.pc.air.AirParams design() {
            return design;
        }

        public void applyDesign(de.droiddrone.pc.air.AirParams p) {
            pressed.add("DESIGN");
            design = p;
        }

        public void callOne() {
            pressed.add("CALL");
        }

        public void cancelCall() {
            pressed.add("CANCEL");
        }
    }

    static FleetOps.GroupView flying(boolean watchOnly) {
        return new FleetOps.GroupView(true, "MobileOscar", List.of(
                new FleetOps.GroupRow("MobileOscar", "LEAD", 62, null, 400),
                new FleetOps.GroupRow("MobileLima", "FOLLOWER", 55, "IN GROUP", 300),
                new FleetOps.GroupRow("MobileMike", "FOLLOWER", 61, "CATCHING UP", 4200),
                new FleetOps.GroupRow("MobileNovember", "RESERVE", 18, "CLIMBING", 500),
                new FleetOps.GroupRow("MobilePapa", "WAITING", 45, null, -1)),
                List.of(), 40, List.of("MobileNovember", "MobileQuebec"), null, true, watchOnly);
    }

    @Test
    void aGroupFlyingShowsWhoIsInItTheirHeightsAndTheFloor() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            Theme.install();
            Made m = new Made();
            m.view = flying(false);
            GroupFlightPanel p = new GroupFlightPanel(m);
            List<String> t = p.texts();
            assertEquals("LEAD Oscar - 2 FOLLOWERS", t.get(0));
            int lead = t.indexOf("MobileOscar LEAD"), lima = t.indexOf("MobileLima FOLLOWER"), nov = t.indexOf("MobileNovember RESERVE");
            assertTrue(lead >= 0 && lima > lead && nov > lima, "the group, then the ones on their way: " + t);
            assertTrue(t.contains("MobilePapa WAITING"), t.toString());
            assertEquals(55, p.rowOf("MobileLima").heightM(), 1e-9);
            assertTrue(t.contains("FLOOR 40 M"), t.toString());
            assertNull(p.buttonStarting("START"), "no START while a group flies");
            // GROUP DESIGN shows the flying group's settings, fixed until it ends
            p.buttonStarting("GROUP DESIGN").doClick();
            assertNotNull(p.designPanel());
            assertFalse(p.designPanel().cell.isEnabled(), "fixed while the group flies");
            p.buttonStarting("GROUP DESIGN").doClick();
            assertNull(p.designPanel(), "folded shut again");
            assertNull(p.buttonStarting("ADD"));
            p.buttonStarting("+5").doClick();
            p.buttonStarting("-5").doClick();
            p.buttonStarting("CALL RESERVE").doClick();
            p.buttonStarting("CANCEL LAST").doClick();
            p.buttonStarting("END").doClick();
            assertEquals(List.of("FLOOR +5", "FLOOR -5", "CALL", "CANCEL", "END"), m.pressed);
            // a row's figures change in place
            m.view = new FleetOps.GroupView(true, "MobileOscar", List.of(new FleetOps.GroupRow("MobileOscar", "LEAD", 62, null, 400),
                    new FleetOps.GroupRow("MobileLima", "FOLLOWER", 70, "IN GROUP", 300),
                    new FleetOps.GroupRow("MobileMike", "FOLLOWER", 61, "CATCHING UP", 4200),
                    new FleetOps.GroupRow("MobileNovember", "RESERVE", 18, "CLIMBING", 500),
                    new FleetOps.GroupRow("MobilePapa", "WAITING", 45, null, -1)),
                    List.of(), 40, List.of("MobileNovember", "MobileQuebec"), null, true, false);
            p.refresh();
            assertEquals(70, p.rowOf("MobileLima").heightM(), 1e-9);
            // the picture (for a look)
            p.setSize(GroupFlightPanel.WIDTH, 560);
            layout(p);
            BufferedImage img = new BufferedImage(GroupFlightPanel.WIDTH, 560, BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D g = img.createGraphics();
            p.paint(g);
            g.dispose();
            String out = System.getenv("DRAUPNE_GROUP_FLIGHT_PNG"); // a picture to look at, when asked for
            if (out != null) {
                try {
                    javax.imageio.ImageIO.write(img, "png", new java.io.File(out));
                } catch (java.io.IOException e) {
                    throw new AssertionError(e);
                }
            }
        });
    }

    @Test
    void aWatchingPcSeesTheGroupAndPressesNothing() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            Theme.install();
            Made m = new Made();
            m.view = flying(true);
            GroupFlightPanel p = new GroupFlightPanel(m);
            assertTrue(p.texts().contains("Watching only."));
            for (String b : List.of("+5", "-5", "CALL RESERVE", "CANCEL LAST", "END")) assertFalse(p.buttonStarting(b).isEnabled(), b);
        });
    }

    /** GROUP FLIGHT's tab is FLEET's: there only with a fleet, and its panel left of the list when pressed. */
    @Test
    void theTabOpensThePanelLeftOfTheFleetList() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            Theme.install();
            FleetManagementPanel fleet = new FleetManagementPanel(new FleetManagementPanel.Actions() {
                public void mode(String phone, int mode, int intervalMin) {
                }

                public void clips(String phone) {
                }

                public void cancel(String phone) {
                }
            });
            fleet.setOpen(true, false);
            int alone = fleet.getPreferredSize().width;
            Made m = new Made();
            m.view = flying(false);
            fleet.setGroupPanel(new GroupFlightPanel(m));
            int withTab = fleet.getPreferredSize().width;
            assertTrue(withTab > alone, "the GROUP FLIGHT tab at the list's edge");
            assertFalse(fleet.isGroupOpen());
            assertFalse(fleet.groupPanel().isVisible());
            ((JButton) fleet.groupTab()).doClick();
            assertTrue(fleet.isGroupOpen());
            assertTrue(fleet.groupPanel().isVisible());
            assertTrue(fleet.getPreferredSize().width < withTab + GroupFlightPanel.WIDTH, "it slides out (2026-11-24): not all at once");
            fleet.finishGroupSlide();
            assertEquals(withTab + GroupFlightPanel.WIDTH, fleet.getPreferredSize().width, "its panel beside the list");
            ((JButton) fleet.groupTab()).doClick();
            assertTrue(fleet.groupPanel().isVisible(), "sliding in: still seen");
            fleet.finishGroupSlide();
            assertFalse(fleet.groupPanel().isVisible(), "pressed again: in");
            assertEquals(withTab, fleet.getPreferredSize().width);
            fleet.setOpen(false, false);
            assertTrue(fleet.getPreferredSize().width < alone, "FLEET in: GROUP FLIGHT with it");
        });
    }

    private static void layout(java.awt.Container c) {
        c.doLayout();
        for (java.awt.Component k : c.getComponents()) if (k instanceof java.awt.Container inner) layout(inner);
    }
}
