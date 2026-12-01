package de.droiddrone.pc.gui;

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

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-26 (Q-99 flyable demo, safety): the window's fleet logic while DEMO's wedge is up (virtualOnly - its ground is
 * made up) never reaches a real drone, with a host as MainWindow's (DemoGate.reach: no real phone's address then). Stand-in
 * real drones - one marked SAFE TO AUTOLAUNCH before DEMO, one in the air with nobody at its sticks, one flown here - are
 * never marked, called, dispatched, given a rally point or a return height; the virtual ones are, as before. Nothing is
 * sent to a real address (it has none here).
 */
class FleetOpsVirtualOnlyTest {
    static final double LAT = 60.0, LON = 10.0, GROUND = 0;
    /** A real phone's stand-in address (a Tailscale-like one): the fleet logic never gets it while the wedge is up. */
    static final InetSocketAddress REAL = new InetSocketAddress("100.64.0.7", 47000);
    private final Map<String, VirtualFleetPhone> phones = new LinkedHashMap<>();
    private final List<String> log = new CopyOnWriteArrayList<>();
    private volatile boolean wedgeUp = true;
    private volatile String flown = "Lead";
    private FleetOps ops;

    @AfterEach
    void close() {
        if (ops != null) ops.close();
        for (VirtualFleetPhone p : phones.values()) p.close();
    }

    private VirtualFleetPhone phone(String id, double e, double n, double alt) throws Exception {
        VirtualFleetPhone p = new VirtualFleetPhone(id, LAT, LON, GROUND, e, n, alt, "DD");
        phones.put(id, p);
        return p;
    }

    private FleetOps ops() {
        return new FleetOps(new FleetOps.Host() {
            public String flownPhone() {
                return flown;
            }

            public double[] flownPosition() {
                VirtualFleetPhone p = phones.get(flown);
                return p == null ? new double[]{LAT, LON} : p.latLon();
            }

            public InetSocketAddress addressOf(String phone) { // as MainWindow's host
                VirtualFleetPhone p = phones.get(phone);
                return DemoGate.reach(wedgeUp, p != null ? p.address() : phone.startsWith("Real") ? REAL : null);
            }

            public boolean virtualOnly() {
                return wedgeUp;
            }

            public List<FleetOps.Airborne> airborne() { // a real drone in the air, nobody at its sticks, right by the lead
                double[] at = de.droiddrone.common.group.GeoLocal.offset(LAT, LON, 10, 0);
                return List.of(new FleetOps.Airborne("RealAir", at[0], at[1]));
            }

            public int gpsFix(String phone) {
                return 1;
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

            public long checkInWaitMs(String phone) {
                return 0;
            }

            public boolean confirm(String question) {
                return true;
            }

            public de.droiddrone.pc.route.TerrainSource terrain() {
                return (la, lo) -> GROUND;
            }
        });
    }

    private void click(String drone, String startsWith) throws Exception {
        SwingUtilities.invokeAndWait(() -> ops.allItems(drone).stream().filter(i -> i.getText().startsWith(startsWith)).findFirst()
                .orElseThrow(() -> new AssertionError("no '" + startsWith + "' for " + drone + ": "
                        + ops.allItems(drone).stream().map(JMenuItem::getText).toList())).doClick());
    }

    private void ticks(int n) throws Exception {
        for (int i = 0; i < n; i++) {
            SwingUtilities.invokeAndWait(ops::tickReserves);
            Thread.sleep(250);
        }
    }

    @Test
    void aRealDroneIsNeverMarkedCalledOrDispatchedWhileTheWedgeIsUp() throws Exception {
        VirtualFleetPhone lead = phone("Lead", 0, 0, 60);
        lead.copter.pilot(0, 0, 60);
        VirtualFleetPhone virt = phone("Virt", -150, 60, GROUND);
        virt.landed();
        ops = ops();

        click("RealGround", "SAFE TO AUTOLAUNCH, ADD TO RESERVE"); // the pilot's own real drone, marked during DEMO
        assertFalse(ops.isMarked("RealGround"), "not marked: out of reach");
        assertTrue(log.stream().anyMatch(l -> l.contains("RealGround isn't reachable now")), log.toString());

        // a real reserve marked before DEMO began, nearer than the virtual one: never called meanwhile
        SwingUtilities.invokeAndWait(() -> ops.markForTests("RealReserve", 77, LAT, LON));
        click("Virt", "SAFE TO AUTOLAUNCH, ADD TO RESERVE");
        long until = System.currentTimeMillis() + 5000;
        while (!ops.isMarked("Virt") && System.currentTimeMillis() < until) Thread.sleep(50);
        Thread.sleep(1500); // its report: where it stands
        ticks(2);
        assertFalse(ops.busy(), "nothing out yet: DEMO's wedge may come up");
        SwingUtilities.invokeAndWait(() -> ops.callReserves(1));
        ticks(4);
        assertTrue(ops.busy(), "a reserve called: busy (the wedge wouldn't come up now)");
        assertTrue(log.stream().anyMatch(l -> l.contains("CALLED Virt")), "the virtual reserve called: " + log);
        assertTrue(log.stream().noneMatch(l -> l.contains("CALLED RealReserve") || l.contains("CALLED RealAir")),
                "neither the real reserve nor the real drone in the air: " + log);
        assertFalse(ops.pendingForTests("RealReserve"), "no launch order for it");
        assertFalse(ops.pendingForTests("RealAir"));

        double[] there = de.droiddrone.common.group.GeoLocal.offset(LAT, LON, 0, 300);
        SwingUtilities.invokeAndWait(() -> ops.dispatch(there[0], there[1]));
        assertTrue(log.stream().anyMatch(l -> l.contains("DISPATCH: RealReserve left out - DEMO runs.")), log.toString());
        assertNull(ops.statusForTests("RealReserve"), "nothing heard of it, nothing tracked");
    }

    @Test
    void aRealDroneFlownHereGetsNoRallyPointOrReturnHeightOfTheWedges() throws Exception {
        flown = "RealFlown";
        ops = ops();
        double[] home = de.droiddrone.common.group.GeoLocal.offset(LAT, LON, 40, 40);
        double[][] got = new double[1][];
        double[] ret = new double[1];
        SwingUtilities.invokeAndWait(() -> {
            got[0] = ops.rallyForFlown(home[0], home[1]);
            ret[0] = ops.returnForFlown(55, LAT, LON, GROUND);
        });
        assertArrayEquals(home, got[0], 1e-12, "its rally point where its route window put it: nothing of DEMO's");
        assertNull(ops.rallyOf("RealFlown"), "none filed for it");
        assertEquals(55, ret[0], 1e-9, "its own route's return height, no layer of the wedge's");
        assertTrue(Double.isNaN(ops.returnHeightOf("RealFlown")), "no return height filed");

        wedgeUp = false; // DEMO's wedge gone: as before
        SwingUtilities.invokeAndWait(() -> got[0] = ops.rallyForFlown(home[0], home[1]));
        assertNotNull(ops.rallyOf("RealFlown"), "its rally point filed again");
    }
}
