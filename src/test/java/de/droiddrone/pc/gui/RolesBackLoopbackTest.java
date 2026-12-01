package de.droiddrone.pc.gui;

import de.droiddrone.common.FleetStatus;
import de.droiddrone.pc.air.virt.VirtualFleetPhone;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.swing.JMenuItem;
import javax.swing.SwingUtilities;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * I-015 (2026-11-25, the pilot): after a PC restart the fleet's roles are learned back from the phones' own reports -
 * the SAFE TO AUTOLAUNCH marks, AUTOLAUNCH's hold, DISCARD LEAD's waiting drones (in the air, on the ground) - and show
 * again. One FleetOps gives the roles, is closed (the PC stops), a new one (the PC started again) learns them back from
 * virtual fleet phones on loopback. Names and places made up; real time.
 */
class RolesBackLoopbackTest {
    static final double LAT = 60.0, LON = 10.0;
    private final Map<String, VirtualFleetPhone> phones = new LinkedHashMap<>();
    private final List<String> log = new CopyOnWriteArrayList<>();
    private volatile String flown;
    private FleetOps ops;

    @AfterEach
    void close() {
        if (ops != null) ops.close();
        for (VirtualFleetPhone p : phones.values()) p.close();
    }

    private VirtualFleetPhone phone(String id, double e, double n, double alt) throws Exception {
        VirtualFleetPhone p = new VirtualFleetPhone(id, LAT, LON, 0, e, n, alt, "DD");
        p.copter.climb = 8;
        phones.put(id, p);
        return p;
    }

    private VirtualFleetPhone onTheGround(String id, double e, double n) throws Exception {
        VirtualFleetPhone p = phone(id, e, n, 0);
        p.landed();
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

            public String holdAbove(double heightM) {
                return null; // ArduPilot took the hold (DISCARD LEAD without a group)
            }

            public long checkInWaitMs(String phone) {
                return 0;
            }

            public boolean confirm(String question) {
                return true;
            }

            public de.droiddrone.pc.route.TerrainSource terrain() {
                return (lat, lon) -> 0;
            }

            public List<String> fleetPhones() {
                return new ArrayList<>(phones.keySet());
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

    private void click(String drone, String startsWith) throws Exception {
        SwingUtilities.invokeAndWait(() -> ops.allItems(drone).stream().filter(i -> i.getText().startsWith(startsWith)).findFirst()
                .orElseThrow(() -> new AssertionError("no '" + startsWith + "' for " + drone + ": "
                        + ops.allItems(drone).stream().map(JMenuItem::getText).toList())).doClick());
    }

    private String state(String drone) {
        String[] s = new String[1];
        try {
            SwingUtilities.invokeAndWait(() -> s[0] = ops.stateOf(drone));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        return s[0];
    }

    private String roleInGroupFlight(String drone) {
        FleetOps.GroupView[] v = new FleetOps.GroupView[1];
        try {
            SwingUtilities.invokeAndWait(() -> v[0] = ops.groupView());
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        for (FleetOps.GroupRow r : v[0].rows()) if (r.name().equals(drone)) return r.role();
        return null;
    }

    @Test
    void aPcStartedAgainLearnsTheRolesBackFromThePhones() throws Exception {
        VirtualFleetPhone r1 = onTheGround("R1", -150, 60);
        VirtualFleetPhone h1 = onTheGround("H1", 150, 60);
        VirtualFleetPhone w1 = phone("W1", 0, 300, 70); // in the air, armed
        VirtualFleetPhone g1 = onTheGround("G1", 0, -300);
        ops = ops(); // the PC's first run
        click("R1", FleetOps.MARK_ITEM);
        SwingUtilities.invokeAndWait(() -> ops.autolaunch("H1"));
        until(() -> "HOLDING".equals(state("H1")), 60_000, "H1 up and holding (AUTOLAUNCH)");
        flown = "W1";
        SwingUtilities.invokeAndWait(ops::discardWithoutGroup); // DISCARD LEAD, no group: it holds, waiting
        flown = "G1";
        SwingUtilities.invokeAndWait(ops::discardWithoutGroup); // DISCARD LEAD on the ground: a reserve waiting there
        flown = null;
        until(() -> h1.role == FleetStatus.ROLE_HOLD && w1.role == FleetStatus.ROLE_WAITING && g1.role == FleetStatus.ROLE_ON_GROUND,
                10_000, "the roles on the phones");
        assertTrue(ops.isMarked("R1") && ops.isMarked("G1"));

        ops.close(); // the PC stops ...
        log.clear();
        ops = ops(); // ... and starts again: it knows nothing of them
        assertFalse(ops.isMarked("R1"));
        until(() -> ops.isMarked("R1") && ops.isMarked("G1") && "HOLDING".equals(state("H1"))
                && "WAITING".equals(roleInGroupFlight("W1")) && "ON GROUND".equals(roleInGroupFlight("G1")), 20_000, "the roles back");
        assertTrue(log.stream().anyMatch(l -> l.equals("SAFE TO AUTOLAUNCH: R1 - its phone's mark, taken back.")), log.toString());
        assertTrue(log.stream().anyMatch(l -> l.equals("H1: HOLDING (AUTOLAUNCH) - its role taken back from its phone.")), log.toString());
        assertEquals("RESERVE", state("R1"));
        assertTrue(r1.arms.isEmpty());
    }

    /**
     * 2026-11-25 (test day, AG-REVIEW): a phone of before I-015 keeps no role and never says one (its reports end at the
     * seq). The PC gave it ROLE every ROLE_AGAIN_MS for as long as it held a role for it - and each keyed command kept
     * that phone reporting, so it never went quiet.
     */
    @Test
    void anOlderPhoneIsNotGivenItsRoleForEver() throws Exception {
        VirtualFleetPhone g1 = onTheGround("G1", 0, -300);
        g1.olderPhone = true;
        ops = ops();
        flown = "G1";
        SwingUtilities.invokeAndWait(ops::discardWithoutGroup); // DISCARD LEAD on the ground: a reserve waiting there
        flown = null;
        until(() -> "ON GROUND".equals(roleInGroupFlight("G1")) && ops.isMarked("G1"), 10_000, "G1 waiting on the ground");
        long end = System.currentTimeMillis() + 7000; // ROLE_AGAIN_MS is 2 s: three or four by now before
        while (System.currentTimeMillis() < end) {
            tick();
            Thread.sleep(200);
        }
        assertEquals(0, g1.rolesHeard.get(), "an older phone can't keep a role: none sent to it\n" + log);
        assertEquals("ON GROUND", roleInGroupFlight("G1"), "its role here stands");
    }
}
