package de.droiddrone.pc.gui;

import de.droiddrone.pc.FleetSwitches;
import de.droiddrone.pc.air.GroupController;
import de.droiddrone.pc.air.virt.VirtualFleetPhone;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.swing.JMenuItem;
import javax.swing.SwingUtilities;
import java.net.InetSocketAddress;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-26 (finding 4, stale launch words; F-207's rule): DISCARD LEAD with nobody of the group in a place takes a
 * reserve on its way to the group - by its launch's last word. That word stays for good (the phone's stays ON THE WAY:
 * nothing there knows the group's places), so a reserve whose call ended long ago - in its place, then its group gone -
 * flew alone "on its way": the next DISCARD could take it into the group and hand it the sticks. Its launch is over
 * (launchOver), as nearestAirborne has it. Virtual phones on loopback; real time, about a minute.
 */
class ReserveOnItsWayStaleTest {
    static final double LAT = 60.0, LON = 10.0, GROUND = 0;
    private final Map<String, VirtualFleetPhone> phones = new LinkedHashMap<>();
    private final List<String> log = new CopyOnWriteArrayList<>();
    private volatile String flown = "Lead";
    private FleetOps ops;

    @AfterEach
    void close() {
        if (ops != null) ops.close();
        for (VirtualFleetPhone p : phones.values()) p.close();
    }

    private VirtualFleetPhone phone(String id, double e, double n, double alt) throws Exception {
        VirtualFleetPhone p = new VirtualFleetPhone(id, LAT, LON, GROUND, e, n, alt, "DD");
        p.copter.climb = 8;
        p.copter.guidedSpeed = 15;
        phones.put(id, p);
        return p;
    }

    private FleetOps ops() {
        return new FleetOps(new FleetOps.Host() {
            public String flownPhone() {
                return flown;
            }

            public InetSocketAddress addressOf(String phone) {
                VirtualFleetPhone p = phones.get(phone);
                return p == null ? null : p.address();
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
                flown = phone;
            }

            public boolean flownArmed() {
                VirtualFleetPhone p = phones.get(flown);
                return p != null && p.armed();
            }

            public double[] flownPosition() {
                VirtualFleetPhone p = phones.get(flown);
                return p == null ? null : p.latLon();
            }

            public long checkInWaitMs(String phone) {
                return 0;
            }

            public boolean confirm(String question) {
                return true;
            }

            public de.droiddrone.pc.route.TerrainSource terrain() {
                return (lat, lon) -> GROUND;
            }
        });
    }

    private void tick() {
        try {
            SwingUtilities.invokeAndWait(ops::tickReserves);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private void until(BooleanSupplier ok, long ms, String what) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            tick();
            if (ok.getAsBoolean()) return;
            Thread.sleep(200);
        }
        fail("waited " + ms / 1000 + " s for: " + what + "\n" + log);
    }

    private void ticks(long ms) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            tick();
            Thread.sleep(200);
        }
    }

    private void click(String drone, String startsWith) throws Exception {
        SwingUtilities.invokeAndWait(() -> ops.allItems(drone).stream().filter(i -> i.getText().startsWith(startsWith)).findFirst()
                .orElseThrow(() -> new AssertionError("no '" + startsWith + "' for " + drone + ": "
                        + ops.allItems(drone).stream().map(JMenuItem::getText).toList())).doClick());
    }

    private boolean said(String part) {
        return log.stream().anyMatch(l -> l.contains(part));
    }

    @Test
    void aReserveWhoseCallEndedLongAgoIsNoReserveOnItsWayAtDiscardLead() throws Exception {
        VirtualFleetPhone lead = phone("Lead", 200, 0, 90);
        lead.copter.pilot(200, 0, 90);
        VirtualFleetPhone f0 = phone("F0", -30, -30, 60);
        VirtualFleetPhone r1 = phone("R1", -150, 0, GROUND);
        r1.landed();
        ops = ops();
        // R1 called up from the ground: its group forms round it, it is in its place - its call ends here (settled)
        click("R1", FleetOps.MARK_ITEM);
        until(() -> ops.isMarked("R1"), 2000, "R1 marked");
        Thread.sleep(1500); // its report, with where it stands
        SwingUtilities.invokeAndWait(() -> ops.callReserves(1));
        until(() -> FleetOps.inFormation(ops.memberStateForTests("R1")), 60_000, "R1 in its place");
        ticks(1000); // noted in its place: its call over
        // the pilot ends that group: R1 holds alone, armed, its launch's last word kept
        SwingUtilities.invokeAndWait(ops::endGroup);
        until(() -> ops.memberStateForTests("R1") == null, 5000, "R1 in no group");
        assertTrue(r1.armed(), "R1 flies on alone");
        // a new group of Lead and F0; F0 cut off - nobody of it in a place
        click("F0", "FOLLOW GROUP: add");
        click("F0", "FOLLOW GROUP: start");
        until(() -> ops.picture() != null && ops.memberStateForTests("F0") != null, 10_000, "the new group formed");
        f0.setLink(false);
        until(() -> ops.memberStateForTests("F0") == GroupController.State.LOST, 15_000, "F0 lost");
        until(() -> ops.statusForTests("R1") != null, 5000, "R1 heard");
        ticks(1000);
        // DISCARD LEAD: R1 is no reserve on its way - its launch ended long ago
        ops.onSwitch(FleetSwitches.DISCARD_LEAD);
        SwingUtilities.invokeAndWait(() -> { }); // the switch's work, on Swing's thread
        SwingUtilities.invokeAndWait(() -> { }); // the hand-over's
        assertEquals("Lead", flown, "the sticks stay: " + log);
        assertFalse(said("R1 (on its way) is the new lead"), log.toString());
        assertTrue(said("DISCARD LEAD: no other drone flying to take over."), log.toString());
        ticks(1000);
        assertNull(ops.memberStateForTests("R1"), "R1 not taken into the group: " + log);
    }

    private boolean takingOff(String drone) {
        try {
            boolean[] out = new boolean[1];
            SwingUtilities.invokeAndWait(() -> out[0] = ops.takingOff(drone));
            return out[0];
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private String launchWord(String drone) {
        de.droiddrone.common.launch.LaunchWire.Status s = ops.launchStatus(drone);
        return s == null ? "none" : de.droiddrone.common.launch.LaunchSequence.stateWord(s.state);
    }

    /**
     * 2026-11-30 F-237 (the bench's BaselineFleetGroupScenario.aFollowerHeldAfterEndShowsNoTakeoffSign): a reserve called
     * up, in its place, then held in the air by END - ALL HOLD kept FLEET's and the map's TAKEOFF sign for minutes -
     * takingOff read only its phone's last launch word, CLIMBING (a phone the group has says no more), not that its
     * call had ended here (settled), as stateOf does. The sign is for "called and not up yet".
     */
    @Test
    void aReserveHeldAfterTheGroupEndedShowsNoTakeoffSign() throws Exception {
        VirtualFleetPhone lead = phone("Lead", 200, 0, 90);
        lead.copter.pilot(200, 0, 90);
        VirtualFleetPhone r1 = phone("R1", -150, 0, GROUND);
        r1.landed();
        ops = ops();
        click("R1", FleetOps.MARK_ITEM);
        until(() -> ops.isMarked("R1"), 2000, "R1 marked");
        Thread.sleep(1500); // its report, with where it stands
        SwingUtilities.invokeAndWait(() -> ops.callReserves(1));
        until(() -> takingOff("R1"), 20_000, "R1's TAKEOFF sign while it launches");
        until(() -> FleetOps.inFormation(ops.memberStateForTests("R1")), 60_000, "R1 in its place");
        ticks(1000); // noted in its place: its call over
        // its phone's word as it was in its climb: CLIMBING, said again (as DEMO's ArduPilot phones leave it)
        de.droiddrone.common.launch.LaunchWire.Status was = ops.launchStatus("R1");
        assertNotNull(was, "R1's launch words came");
        de.droiddrone.common.launch.LaunchWire.Status climbing = new de.droiddrone.common.launch.LaunchWire.Status();
        climbing.callId = was.callId;
        climbing.markId = was.markId;
        climbing.state = de.droiddrone.common.launch.LaunchSequence.CLIMBING;
        climbing.passedFloor = climbing.armed = climbing.connected = true;
        SwingUtilities.invokeAndWait(() -> ops.launchStatusForTests("R1", climbing));
        SwingUtilities.invokeAndWait(ops::endGroup);
        until(() -> ops.memberStateForTests("R1") == null, 5000, "R1 in no group");
        ticks(2000);
        assertTrue(r1.armed(), "R1 holds in the air");
        assertFalse(takingOff("R1"), "held after END - ALL HOLD, its launch long over: no TAKEOFF sign (its phone's last word "
                + launchWord("R1") + ", FLEET's state " + ops.stateOf("R1") + ")\n" + log);
    }
}
