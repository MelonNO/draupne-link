package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import javax.swing.JMenuItem;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Fleet PRD G1 / GU-6: FOLLOW GROUP's right-click items and which group events are critical. Names made up. */
class FleetOpsTest {
    static FleetOps ops(String flown, List<String> log) {
        return new FleetOps(new FleetOps.Host() {
            public String flownPhone() {
                return flown;
            }

            public java.net.InetSocketAddress addressOf(String phone) {
                return null;
            }

            public String key() {
                return "DD";
            }

            public void log(String line) {
                log.add(line);
            }

            public void alert(String text) {
                log.add("! " + text);
            }

            public void flyNow(String phone) {
            }
        });
    }

    private static List<String> texts(List<JMenuItem> items) {
        List<String> t = new ArrayList<>();
        for (JMenuItem i : items) t.add(i.getText());
        return t;
    }

    /**
     * 2026-12-01 (Q-85, the pilot: "Read them always: CALL RESERVE works, DISCARD says why not"): the radio's switches
     * with no drone connected (MainWindow's IdleFleetSwitches). DISCARD LEAD says why it isn't done - even with a group in
     * the air, no drone is flown here to hand over; CALL RESERVE goes the way it always goes (here: nowhere to send one,
     * and it says why).
     */
    @Test
    void withNoDroneConnectedDiscardSaysWhyNotAndCallReserveIsCalled() throws Exception {
        List<String> log = new ArrayList<>();
        FleetOps f = ops(null, log);
        f.onSwitchNoDrone(de.droiddrone.pc.FleetSwitches.DISCARD_LEAD);
        javax.swing.SwingUtilities.invokeAndWait(() -> { });
        assertEquals(List.of("! " + FleetOps.DISCARD_NO_DRONE), log);
        assertEquals("DISCARD LEAD: no drone connected - not done.", FleetOps.DISCARD_NO_DRONE);
        f.refreshOsd(null, de.droiddrone.pc.MonoClock.ms());
        assertEquals(FleetOps.DISCARD_NO_DRONE.toUpperCase(java.util.Locale.ROOT), f.osd().notice(), "and on the OSD");
        log.clear();
        f.onSwitchNoDrone(de.droiddrone.pc.FleetSwitches.CALL_RESERVE | 1 << 8);
        javax.swing.SwingUtilities.invokeAndWait(() -> { });
        javax.swing.SwingUtilities.invokeAndWait(() -> { });
        assertEquals(List.of("! CALL RESERVE: no group, and no drone flown here."), log, "the call made, and why nobody comes");
    }

    /** 2026-11-24, the pilot: "if there is an issue with call reserve or discard that a error message pops up in the osd". */
    @Test
    void aCallReserveOrDiscardProblemShowsOnTheOsd() {
        List<String> log = new ArrayList<>();
        FleetOps f = ops(null, log); // nothing flown here, no group
        f.callReserves(2);
        assertTrue(log.stream().anyMatch(s -> s.startsWith("! CALL RESERVE")), "the log's alert: " + log);
        f.refreshOsd(null, de.droiddrone.pc.MonoClock.ms());
        assertNotNull(f.osd().notice(), "the reason on the OSD");
        assertTrue(f.osd().notice().startsWith("CALL RESERVE"), f.osd().notice());
        f.onSwitch(de.droiddrone.pc.FleetSwitches.DISCARD_LEAD);
        try {
            javax.swing.SwingUtilities.invokeAndWait(() -> { });
        } catch (Exception e) {
            throw new AssertionError(e);
        }
        f.refreshOsd(null, de.droiddrone.pc.MonoClock.ms());
        assertTrue(f.osd().notice().startsWith("DISCARD LEAD: NO FOLLOWER GROUP"), f.osd().notice());
        f.refreshOsd(null, de.droiddrone.pc.MonoClock.ms() + FleetOps.NOTICE_MS + 1000);
        assertNull(f.osd().notice(), "gone after a few seconds");
    }

    /**
     * 2026-11-24, the pilot: "If discard is pressed and there is no follower group and the drone is armed make the drone
     * fly above the minimum height and be ready to join a group once the pilot starts flying another drone".
     */
    @Test
    void discardWithoutAGroupHoldsTheArmedDroneAboveTheFloorUntilTheNextLead() throws Exception {
        List<String> log = new java.util.concurrent.CopyOnWriteArrayList<>();
        String[] flown = {"MobileLima"};
        boolean[] armed = {false};
        double[] heldAt = {Double.NaN};
        FleetOps f = new FleetOps(new FleetOps.Host() {
            public String flownPhone() {
                return flown[0];
            }

            public java.net.InetSocketAddress addressOf(String phone) {
                return null;
            }

            public String key() {
                return "DD";
            }

            public void log(String line) {
                log.add(line);
            }

            public void alert(String text) {
                log.add("! " + text);
            }

            public void flyNow(String phone) {
            }

            public boolean flownArmed() {
                return armed[0];
            }

            public boolean confirm(String question) {
                return true; // the pilot says yes to SAFE TO AUTOLAUNCH
            }

            public String holdAbove(double heightM) {
                heldAt[0] = heightM;
                return null;
            }
        });
        f.discardWithoutGroup();
        // on the ground it is made a reserve (SAFE TO AUTOLAUNCH, on the pilot's yes) - here its phone isn't reachable
        assertTrue(log.stream().anyMatch(s -> s.startsWith("! SAFE TO AUTOLAUNCH")), "on the ground: a reserve, or why not: " + log);
        assertTrue(f.waitingOnGround().isEmpty());
        armed[0] = true;
        f.discardWithoutGroup();
        long end = System.currentTimeMillis() + 3000;
        while (f.waiting().isEmpty() && System.currentTimeMillis() < end) {
            javax.swing.SwingUtilities.invokeAndWait(() -> { });
            Thread.sleep(20);
        }
        assertEquals(f.floorM() + FleetOps.WAIT_ABOVE_FLOOR_M, heldAt[0], 1e-9, "to the floor and a little over it");
        assertEquals(java.util.Set.of("MobileLima"), f.waiting(), "it waits for a lead");
        // the pilot flies another drone: it leads the waiting one (no address here, so the start says why)
        flown[0] = "MobileMike";
        javax.swing.SwingUtilities.invokeAndWait(() -> f.refreshOsd(null, de.droiddrone.pc.MonoClock.ms() + 10_000));
        assertTrue(log.stream().anyMatch(s -> s.contains("MobileMike leads MobileLima")), "the next drone flown leads it: " + log);
        f.close();
    }

    /** 2026-11-24: CALL RESERVE without a group goes on to the drone flown here - its place known from its GPS, on the ground. */
    @Test
    void callReserveWithoutAGroupGoesToTheFlownDrone() {
        List<String> log = new ArrayList<>();
        FleetOps f = new FleetOps(new FleetOps.Host() {
            public String flownPhone() {
                return "MobileLima";
            }

            public java.net.InetSocketAddress addressOf(String phone) {
                return null;
            }

            public String key() {
                return "DD";
            }

            public void log(String line) {
                log.add(line);
            }

            public void alert(String text) {
                log.add("! " + text);
            }

            public void flyNow(String phone) {
            }

            public double[] flownPosition() {
                return new double[]{61.19, 11.36};
            }
        });
        f.callReserves(1);
        // the lab, 2026-11-25 (AG-FLEET): with none marked nothing comes - "no group yet - it comes to ..." is not said
        assertTrue(log.stream().noneMatch(s -> s.contains("no group yet")), "nothing comes: " + log);
        assertTrue(log.stream().noneMatch(s -> s.contains("no group, and no drone")), log.toString());
        assertTrue(log.stream().anyMatch(s -> s.startsWith("! NO RESERVE")), "none marked SAFE TO AUTOLAUNCH here: said why: " + log);
        f.close();
    }

    /** 2026-11-24, the pilot: "Remove group inside from when right clikcing a drone" - they are GROUP FLIGHT's now. */
    @Test
    void followersAreAddedThenTheGroupStarts() {
        List<String> log = new ArrayList<>();
        FleetOps f = ops("MobileAlpha", log);
        assertEquals(List.of(), texts(f.items("MobileAlpha")), "the lead itself: nothing");
        assertEquals(List.of(FleetOps.MARK_ITEM, FleetOps.AUTOLAUNCH_ITEM + " (40 M)"), texts(f.items("MobileBravo")),
                "the right-click: SAFE TO AUTOLAUNCH and AUTOLAUNCH, no group items");
        assertEquals(List.of("FOLLOW GROUP: add MobileBravo", "GROUP DESIGN..."), texts(f.groupItems("MobileBravo"))); // FL-9
        FleetOps.GroupView v = f.groupView();
        assertFalse(v.active());
        assertEquals("MobileAlpha", v.lead(), "the drone flown here leads the next group");
        assertEquals(List.of(), v.chosen());
        f.choose("MobileBravo", true); // GROUP FLIGHT's ADD
        assertEquals(List.of("MobileBravo"), f.groupView().chosen());
        assertTrue(f.isChosen("mobilebravo"));
        assertEquals(List.of("FOLLOW GROUP: leave out MobileBravo", "FOLLOW GROUP: start (1 follow MobileAlpha)", "GROUP DESIGN..."),
                texts(f.groupItems("MobileBravo")));
        f.choose("MobileAlpha", true);
        assertEquals(List.of("MobileBravo"), f.groupView().chosen(), "never the lead itself");
        f.choose("MobileBravo", false); // LEAVE OUT
        assertEquals(List.of(), f.groupView().chosen());
        assertNull(ops(null, log).groupView().lead(), "no ArduPilot drone flown: no lead");
        assertEquals(List.of(), texts(ops(null, log).groupItems("MobileBravo")), "and no group items");
    }

    @Test
    void startingWithoutAddressesSaysWhy() {
        List<String> log = new ArrayList<>();
        FleetOps f = ops("MobileAlpha", log);
        f.startGroup();
        assertTrue(log.stream().anyMatch(l -> l.contains("add a drone first")), "nobody added: said so " + log);
        f.choose("MobileBravo", true);
        f.startGroup();
        assertTrue(log.stream().anyMatch(l -> l.contains("isn't reachable")), log.toString());
        f.close();
        List<String> none = new ArrayList<>();
        ops(null, none).startGroup();
        assertTrue(none.stream().anyMatch(l -> l.contains("fly an ArduPilot drone")), none.toString());
    }

    /**
     * D12 (review 2026-11-25): the OSD had one notice line, the last writer won - the window wrote ARM HELD (and the
     * other arm and safety lines) every 33 ms, so CALL RESERVE's reason was gone at once.
     */
    @Test
    void aSafetyLineDoesNotHideTheFleetNotice() {
        List<String> log = new ArrayList<>();
        FleetOps f = ops(null, log);
        f.callReserves(1); // nothing flown here, no group: refused, the reason on the OSD
        f.safetyNotice("ARM HELD - THROTTLE UP"); // the window's refresh, while it holds
        f.refreshOsd(null, de.droiddrone.pc.MonoClock.ms());
        assertNotNull(f.osd().notice());
        assertTrue(f.osd().notice().startsWith("CALL RESERVE"), "the fleet's reason kept: " + f.osd().notice());
        assertEquals("ARM HELD - THROTTLE UP", f.osd().safety(), "and the safety line on its own");
        f.refreshOsd(null, de.droiddrone.pc.MonoClock.ms() + FleetOps.SAFETY_MS + 300);
        assertNull(f.osd().safety(), "no longer said: gone");
        f.close();
    }

    /** D13 (review 2026-11-25): the phone sends home 0 while it isn't known - the formation's height was its height above sea level. */
    @Test
    void noHomeNoHeightOverIt() {
        de.droiddrone.common.FleetStatus st = new de.droiddrone.common.FleetStatus();
        st.altAmsl = 360;
        st.homeAmsl = 0; // not known yet
        assertTrue(Double.isNaN(FleetOps.heightOverHome(st)), "not 360 m: " + FleetOps.heightOverHome(st));
        st.homeAmsl = 300;
        assertEquals(60, FleetOps.heightOverHome(st), 1e-9);
    }

    /** A fleet with an armed drone nobody pilots near the drone flown here (or nobody flown), none marked. */
    private static FleetOps callable(String flown, List<String> log) {
        return new FleetOps(new FleetOps.Host() {
            public String flownPhone() {
                return flown;
            }

            public java.net.InetSocketAddress addressOf(String phone) {
                return null;
            }

            public String key() {
                return "DD";
            }

            public void log(String line) {
                log.add(line);
            }

            public void alert(String text) {
                log.add("! " + text);
            }

            public void flyNow(String phone) {
            }

            public double[] flownPosition() {
                return flown == null ? null : new double[]{61.19, 11.36};
            }

            public List<FleetOps.Airborne> airborne() {
                return List.of(new FleetOps.Airborne("MobileRomeo", 61.191, 11.36));
            }
        });
    }

    /**
     * D14 (review 2026-11-25): GROUP FLIGHT's CALL RESERVE was greyed "none marked" though an armed drone nobody pilots
     * would come - and with no group and nothing flown here it was offered and then refused. It follows what the call does.
     */
    @Test
    void callReserveIsOfferedWhenTheCallWouldWork() {
        List<String> log = new ArrayList<>();
        FleetOps up = callable("MobileLima", log);
        assertNull(up.groupView().callRefusal(), "an armed drone nobody pilots answers: offered");
        up.callOne();
        assertTrue(log.stream().anyMatch(s -> s.contains("MobileRomeo") && s.contains("in the air")), "and it is called: " + log);
        up.close();
        FleetOps nobody = callable(null, new ArrayList<>());
        nobody.markForTests("MobileSierra", 5, 61.2, 11.4);
        assertNotNull(nobody.groupView().callRefusal(), "no group, nothing flown here: greyed");
        nobody.close();
    }

    /** 2026-11-27 Q-99 demo, shared world: a host flying this drone (any FC: arduPilot says whether it leads), its place known. */
    private static FleetOps flying(String flown, boolean arduPilot, List<String> log) {
        return new FleetOps(new FleetOps.Host() {
            public String flownPhone() {
                return arduPilot ? flown : null;
            }

            public String flownAny() {
                return flown;
            }

            public java.net.InetSocketAddress addressOf(String phone) {
                return null;
            }

            public String key() {
                return "DD";
            }

            public void log(String line) {
                log.add(line);
            }

            public void alert(String text) {
                log.add("! " + text);
            }

            public void flyNow(String phone) {
            }

            public double[] flownPosition() {
                return new double[]{61.19, 11.36};
            }

            public long checkInWaitMs(String phone) {
                return 0; // awake, on the ground
            }
        });
    }

    /**
     * 2026-11-27 Q-99 demo, shared world (safety; DEMO's drones all start marked SAFE TO AUTOLAUNCH, the pilot takes one with
     * PILOT UAV): the drone flown here is never called, though still marked (its mark comes off only once it is armed) and
     * nearest of all - before, CALL RESERVE on the ground sent its phone a launch while the pilot held its sticks.
     */
    @Test
    void callReserveNeverCallsTheDroneFlownHereThoughItIsMarked() throws Exception {
        List<String> log = new ArrayList<>();
        FleetOps f = flying("MobileLima", true, log);
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            f.markForTests("MobileLima", 5, 61.19, 11.36); // where it stands, flown here
            f.markForTests("MobileKilo", 6, 61.19, 11.3605); // 25 m off
            f.callReserves(1);
        });
        assertFalse(f.pendingForTests("MobileLima"), "never the one flown here: " + log);
        assertTrue(f.pendingForTests("MobileKilo"), "the next nearest is called: " + log);
        f.close();
    }

    /**
     * 2026-11-27 Q-99 demo, shared world (the pilot's window, 07:52, flying MobileWhiskey - a Betaflight drone, its GPS
     * known): "no group, and no drone flown here with a known place" was wrong - its place was known. The call has nowhere
     * to go because only an ArduPilot drone leads a group: said so, by name; nobody called. GROUP FLIGHT's button the same.
     */
    @Test
    void withNoGroupABetaflightDroneFlownHereIsNamedAsTheReasonNobodyComes() throws Exception {
        List<String> log = new ArrayList<>();
        FleetOps f = flying("MobileWhiskey", false, log);
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            f.markForTests("MobileKilo", 6, 61.19, 11.3605);
            f.callReserves(1);
        });
        assertTrue(log.contains("! CALL RESERVE: no group, and MobileWhiskey can't lead one: not ArduPilot."), log.toString());
        assertFalse(f.pendingForTests("MobileKilo"), "nobody called");
        assertEquals("no group, and MobileWhiskey can't lead one: not ArduPilot", f.callRefusalNow());
        List<String> none = new ArrayList<>();
        FleetOps g = flying(null, false, none);
        g.callReserves(1);
        assertTrue(none.contains("! CALL RESERVE: no group, and no drone flown here."), "nothing flown here: " + none);
        f.close();
        g.close();
    }

    /** A host whose drones' FC type, LOST state and check-in fix the test sets; the drone flown here is MobileAlpha. */
    private static FleetOps described(java.util.Map<String, String> fc, java.util.Set<String> lost, int[] fix, List<String> log) {
        return new FleetOps(new FleetOps.Host() {
            public String flownPhone() {
                return "MobileAlpha";
            }

            public java.net.InetSocketAddress addressOf(String phone) {
                return null;
            }

            public String key() {
                return "DD";
            }

            public void log(String line) {
                log.add(line);
            }

            public void alert(String text) {
                log.add("! " + text);
            }

            public void flyNow(String phone) {
            }

            public int gpsFix(String phone) {
                return fix[0];
            }

            // the two below: Host's since 2026-11-30 (no @Override, so this test runs against the code before too)
            public String fcType(String phone) {
                return fc.get(phone);
            }

            public boolean lost(String phone) {
                return lost.contains(phone);
            }
        });
    }

    private static JMenuItem item(FleetOps f, String drone, String startsWith) {
        for (JMenuItem i : f.items(drone)) if (i.getText().startsWith(startsWith)) return i;
        throw new AssertionError("no '" + startsWith + "' for " + drone + ": " + texts(f.items(drone)));
    }

    /**
     * 2026-11-30 (suspected in the baseline scenes): AUTOLAUNCH stayed live on a marked drone whose GNSS was lost. AL-11
     * (ReserveRules): autolaunch is not offered without GPS - the right-click greyed it "(no GPS fix)" only on a drone not
     * marked: the skip meant for REMOVE FROM RESERVE (always offered) took AUTOLAUNCH with it. Pressed, it woke the drone
     * and said "no GPS fix reported" 15 s later.
     */
    @Test
    void autolaunchIsGreyedOnAMarkedDroneThatLostItsFix() throws Exception {
        List<String> log = new ArrayList<>();
        int[] fix = {1};
        FleetOps f = described(java.util.Map.of(), java.util.Set.of(), fix, log);
        try {
            javax.swing.SwingUtilities.invokeAndWait(() -> {
                f.markForTests("MobileKilo", 6, 61.19, 11.3605);
                assertTrue(item(f, "MobileKilo", FleetOps.AUTOLAUNCH_ITEM).isEnabled(), "a fix: offered");
                fix[0] = 0; // its GNSS lost: its check-in says no fix
                JMenuItem up = item(f, "MobileKilo", FleetOps.AUTOLAUNCH_ITEM);
                assertFalse(up.isEnabled(), "no fix: greyed - " + up.getText());
                assertTrue(up.getText().endsWith("(no GPS fix)"), "saying why: " + up.getText());
                JMenuItem unmark = item(f, "MobileKilo", FleetOps.UNMARK_ITEM);
                assertTrue(unmark.isEnabled(), "its mark can always be taken off");
                assertEquals(FleetOps.UNMARK_ITEM, unmark.getText());
                fix[0] = 1;
                assertTrue(item(f, "MobileKilo", FleetOps.AUTOLAUNCH_ITEM).isEnabled(), "its fix back: offered again");
            });
        } finally {
            f.close();
        }
    }

    /**
     * 2026-11-30 (suspected in the baseline scenes): a LOST Betaflight drone's right-click offered SAFE TO AUTOLAUNCH (and
     * AUTOLAUNCH). AL-1: any landed drone - a LOST one was armed when last heard and not heard since; and the launch is
     * ArduPilot's GUIDED take-off (MarkRules, AP-13): a Betaflight drone's phone refuses every mark. Greyed, saying why;
     * a drone whose type isn't known (never connected here) is offered - its phone checks.
     */
    @Test
    void aLostOrBetaflightDroneIsNotOfferedSafeToAutolaunch() throws Exception {
        List<String> log = new ArrayList<>();
        FleetOps f = described(java.util.Map.of("MobileMike", "BTFL", "MobileNovember", "ARDU", "MobileLima", "BTFL"),
                java.util.Set.of("MobileLima", "MobileOscar"), new int[]{-1}, log);
        try {
            javax.swing.SwingUtilities.invokeAndWait(() -> {
                for (String d : List.of("MobileLima", "MobileOscar")) {
                    JMenuItem mark = item(f, d, FleetOps.MARK_ITEM), up = item(f, d, FleetOps.AUTOLAUNCH_ITEM);
                    assertFalse(mark.isEnabled(), d + " LOST: not offered - " + mark.getText());
                    assertTrue(mark.getText().endsWith("(lost)"), "saying why: " + mark.getText());
                    assertFalse(up.isEnabled(), up.getText());
                    assertTrue(up.getText().endsWith("(lost)"), up.getText());
                }
                JMenuItem mark = item(f, "MobileMike", FleetOps.MARK_ITEM), up = item(f, "MobileMike", FleetOps.AUTOLAUNCH_ITEM);
                assertFalse(mark.isEnabled(), "Betaflight: not offered - " + mark.getText());
                assertTrue(mark.getText().endsWith("(not ArduPilot)"), mark.getText());
                assertFalse(up.isEnabled(), up.getText());
                assertTrue(up.getText().endsWith("(not ArduPilot)"), up.getText());
                for (String d : List.of("MobileNovember", "MobilePapa")) { // ArduPilot, and a type not known
                    assertTrue(item(f, d, FleetOps.MARK_ITEM).isEnabled(), d + ": offered");
                    assertEquals(FleetOps.MARK_ITEM, item(f, d, FleetOps.MARK_ITEM).getText());
                    assertTrue(item(f, d, FleetOps.AUTOLAUNCH_ITEM).isEnabled(), d);
                }
                // the PC's own mark refuses them as well (the lab's scenario marks without a menu)
                assertEquals(de.droiddrone.pc.launch.MarkRules.NOT_LANDED, f.markForScenario("MobileOscar"));
                assertEquals("Autolaunch needs ArduPilot.", f.markForScenario("MobileMike"));
                assertFalse(f.isMarked("MobileOscar") || f.isMarked("MobileMike"), log.toString());
            });
        } finally {
            f.close();
        }
    }

    @Test
    void criticalEvents() {
        assertTrue(FleetOps.critical("LINK LOST F2 (30 s to the group's move)"));
        assertTrue(FleetOps.critical("GNSS LOST F3"));
        assertTrue(FleetOps.critical("TRAFFIC 40 m"));
        assertFalse(FleetOps.critical("IN GROUP F1"));
        // 2026-11-30 (Q-97): return heights over the ceiling - a short alert (the log has it too: Host.alert)
        assertTrue(FleetOps.critical("RETURN HEIGHTS: up to 190 m - over the 160 m ceiling (8 followers)"));
    }
}
