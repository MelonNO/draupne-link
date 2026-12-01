package de.droiddrone.pc.air.virt;

import de.droiddrone.common.FleetCmd;
import de.droiddrone.common.FleetStatus;
import de.droiddrone.common.group.GroupOrder;
import org.junit.jupiter.api.Test;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static de.droiddrone.testing.Waits.waitFor;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25: the made-up phone answers as the real one does since the pilot's Q-28 and Q-29 (FleetRole, ArduLinkLoss,
 * PhoneFleetRoleSourceTest). Q-28, "Respect avoidance; keep overriding LAND for drones not in the bottom row": the
 * group's GUIDED waits while ArduPilot's avoidance holds the follower (its reports say AVOIDING), and for its own LAND in
 * the bottom row - since the WEDGE (2026-11-25) every place whose column under it is free (FLAG_BOTTOM_ROW, the wire's
 * name kept). Q-29, "Q-2's hold: LOITER until taken, home after 10 min or at low battery": a follower the group lets
 * go is held - before, the made-up phone flew on in GUIDED at the group's velocity. Loopback only; names made up.
 */
class VirtualFleetPhoneOwnStopAndLetGoTest {
    private static final String KEY = "DD";
    private static final int GUIDED = 4, LOITER = 5, RTL = 6, LAND = 9;

    /** The PC: GROUP orders five times a second (a group moving east at 3 m/s), the reports it gets back. */
    private static final class Pc implements AutoCloseable {
        final DatagramSocket socket;
        final InetSocketAddress to;
        final List<long[]> reports = new CopyOnWriteArrayList<>(); // {at, flags, mode}
        volatile boolean ordering = true, open = true;
        volatile int flags = GroupOrder.FLAG_LEAD_KNOWN;
        int seq = 1;

        Pc(VirtualFleetPhone p) throws Exception {
            this(p, 0);
        }

        /** extraFlags in every order from the first (a flag set after the orders started raced the first order). */
        Pc(VirtualFleetPhone p, int extraFlags) throws Exception {
            this(p, extraFlags, true);
        }

        /** orders false: no GROUP orders from the first (a reserve not yet in the group). */
        Pc(VirtualFleetPhone p, int extraFlags, boolean orders) throws Exception {
            ordering = orders;
            flags |= extraFlags;
            socket = new DatagramSocket(0, InetAddress.getLoopbackAddress());
            socket.setSoTimeout(100);
            to = p.address();
            Thread o = new Thread(() -> {
                while (open) {
                    try {
                        if (ordering) send(FleetCmd.group(order().encode()));
                        Thread.sleep(200);
                    } catch (Exception e) {
                        return;
                    }
                }
            }, "testPcOrders");
            o.setDaemon(true);
            o.start();
            Thread r = new Thread(() -> {
                byte[] buf = new byte[512];
                while (open) {
                    try {
                        DatagramPacket d = new DatagramPacket(buf, buf.length);
                        socket.receive(d);
                        FleetStatus s = FleetStatus.decode(java.util.Arrays.copyOf(d.getData(), d.getLength()), d.getLength());
                        if (s != null) reports.add(new long[]{System.currentTimeMillis(), s.flags, s.mode});
                    } catch (SocketTimeoutException e) {
                        // the next
                    } catch (Exception e) {
                        return;
                    }
                }
            }, "testPcReports");
            r.setDaemon(true);
            r.start();
        }

        GroupOrder order() {
            double lat = 60.0 + 50 / 111_320.0, lon = 10.0;
            return new GroupOrder(flags, seq++, lat, lon, 3, 0, 0, 0, 100, 50, 10, lat, lon - 0.0005, 100, 3, 0);
        }

        void send(byte[] inner) throws Exception {
            byte[] d = FleetCmd.wrap(KEY, inner);
            socket.send(new DatagramPacket(d, d.length, to.getAddress(), to.getPort()));
        }

        @Override
        public void close() {
            open = false;
            socket.close();
        }
    }

    /** The FC's mode stays this for so long (sampled every 50 ms). */
    private static void staysIn(VirtualFleetPhone p, int mode, long ms, String what) throws Exception {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            assertEquals(mode, p.fcMode(), what);
            Thread.sleep(50);
        }
    }

    @Test
    void aFollowerLetGoByTheGroupHoldsInLoiterUnattendedAndGoesHomeAtLowBattery() throws Exception {
        try (VirtualFleetPhone p = new VirtualFleetPhone("Alpha", 60.0, 10.0, 0, 0, 0, 100, KEY); Pc pc = new Pc(p)) {
            waitFor(() -> p.isFollower() && p.fcMode() == GUIDED, 3000, "a follower in GUIDED");
            pc.ordering = false;
            pc.send(FleetCmd.disband());
            waitFor(() -> p.fcMode() == LOITER, 2500, "let go: LOITER where it is (it flew on in GUIDED)");
            assertTrue(p.unattended(), "held: UNATTENDED");
            assertFalse(p.isFollower());
            staysIn(p, LOITER, 2000, "held in LOITER");
            assertFalse(p.sentHome());
            p.batteryLow = true;
            waitFor(() -> p.sentHome() && p.fcMode() == RTL, 4000, "home by RTL at the low battery warning");
        }
    }

    @Test
    void aFollowerHeldByArduPilotsAvoidanceIsNotPutBackInGuided() throws Exception {
        try (VirtualFleetPhone p = new VirtualFleetPhone("Bravo", 60.0, 10.0, 0, 0, 0, 100, KEY); Pc pc = new Pc(p)) {
            waitFor(() -> p.isFollower() && p.fcMode() == GUIDED, 3000, "a follower in GUIDED");
            long stop = System.currentTimeMillis();
            p.avoidance(true);
            staysIn(p, LOITER, 2500, "ArduPilot's hover stands");
            long until = System.currentTimeMillis();
            List<long[]> held = pc.reports.stream().filter(r -> r[0] >= stop + 100 && r[0] <= until).toList();
            assertFalse(held.isEmpty(), "reports while held");
            assertTrue(held.stream().allMatch(r -> (r[1] & FleetStatus.AVOIDING) != 0), "AVOIDING while held");
            p.avoidance(false); // the threat passed: its words stop
            waitFor(() -> p.fcMode() == GUIDED, 4500, "GUIDED again once the avoidance is over");
            Thread.sleep(700);
            long[] last = pc.reports.get(pc.reports.size() - 1);
            assertEquals(0, last[1] & FleetStatus.AVOIDING, "and its reports say so");
        }
    }

    @Test
    void arduPilotsOwnLandIsKeptInTheBottomRowAndTakenBackAbove() throws Exception {
        // 2026-11-25 (the whole suite, 6 at once): the flag set after the orders started raced the first order - the
        // follower took GUIDED on an order without it and its LAND was taken back. Now in every order from the first
        try (VirtualFleetPhone p = new VirtualFleetPhone("Charlie", 60.0, 10.0, 0, 0, 0, 100, KEY); Pc pc = new Pc(p, GroupOrder.FLAG_BOTTOM_ROW)) {
            waitFor(() -> p.isFollower() && p.fcMode() == GUIDED, 3000, "a follower in GUIDED");
            p.fcLand();
            staysIn(p, LAND, 1500, "its column free (FLAG_BOTTOM_ROW): its FC's own LAND kept");
        }
        try (VirtualFleetPhone p = new VirtualFleetPhone("Delta", 60.0, 10.0, 0, 0, 0, 100, KEY); Pc pc = new Pc(p)) {
            waitFor(() -> p.isFollower() && p.fcMode() == GUIDED, 3000, "a follower in GUIDED");
            p.fcLand();
            waitFor(() -> p.fcMode() == GUIDED, 1000, "its column not free (no flag): GUIDED taken back, as before");
        }
    }

    /**
     * Q-62 (2026-11-25, the pilot: "Keep ArduPilot's RTL: it goes home; the group lets it go"), as the phone's FleetRole:
     * ArduPilot's own RTL under a follower (the phone asked none) is kept - before, the made-up phone's next GUIDED target
     * took it back - and its reports say OWN_WAY_HOME. The group's orders keep coming meanwhile (today's PC).
     */
    @Test
    void arduPilotsOwnRtlUnderAFollowerIsKeptAndReported() throws Exception {
        try (VirtualFleetPhone p = new VirtualFleetPhone("Golf", 60.0, 10.0, 0, 0, 0, 100, KEY); Pc pc = new Pc(p)) {
            waitFor(() -> p.isFollower() && p.fcMode() == GUIDED, 3000, "a follower in GUIDED");
            Thread.sleep(600);
            assertEquals(0, pc.reports.get(pc.reports.size() - 1)[1] & FleetStatus.OWN_WAY_HOME, "not while it follows");
            long own = System.currentTimeMillis();
            p.fcRtl();
            staysIn(p, RTL, 2500, "ArduPilot's own RTL kept");
            List<long[]> told = pc.reports.stream().filter(r -> r[0] >= own + 200).toList();
            assertFalse(told.isEmpty(), "reports while it goes home");
            assertTrue(told.stream().allMatch(r -> (r[1] & FleetStatus.OWN_WAY_HOME) != 0), "OWN_WAY_HOME while it goes home");
            assertTrue(p.isFollower(), "still a follower: the PC's to let go");
        }
    }

    /** A reserve's launch order: its own approach layer 20 m up, the floor at 10 m (a short climb). */
    private static byte[] launch(int kind) {
        de.droiddrone.common.launch.LaunchWire.Order o = new de.droiddrone.common.launch.LaunchWire.Order();
        o.kind = kind;
        o.markId = 7;
        o.callId = 1;
        o.approachHeightM = 20;
        o.floorM = 10;
        return FleetCmd.launch(de.droiddrone.common.launch.LaunchWire.encode(o));
    }

    /**
     * Q-63 (2026-11-25, the pilot: "Q-29's hold for them too (LOITER, home after 10 min or at low battery)"), as the
     * phone's FleetRole and LaunchSequence: a reserve on its way to the group let go by its PC - the group ended
     * (DISBAND), or its call given up while it flies (CANCEL) - is held as a follower let go: LOITER where it is,
     * UNATTENDED. Before, the made-up phone hovered on in GUIDED.
     */
    @Test
    void aReserveLetGoOnItsWayIsHeld() throws Exception {
        for (int kind : new int[]{0, de.droiddrone.common.launch.LaunchWire.KIND_CANCEL}) {
            try (VirtualFleetPhone p = new VirtualFleetPhone(kind == 0 ? "Echo" : "Foxtrot", 60.0, 10.0, 0, 0, 0, 0, KEY);
                 Pc pc = new Pc(p, 0, false)) {
                p.landed();
                pc.send(FleetCmd.mark(7, 10));
                pc.send(launch(de.droiddrone.common.launch.LaunchWire.KIND_LAUNCH));
                waitFor(() -> p.launchState() == de.droiddrone.common.launch.LaunchSequence.ON_THE_WAY, 25_000,
                        "up at its approach layer, on its way");
                staysIn(p, GUIDED, 500, "on its way: GUIDED");
                pc.send(kind == 0 ? FleetCmd.disband() : launch(kind));
                waitFor(() -> p.unattended() && p.fcMode() == LOITER, 2500, "held: LOITER where it is, UNATTENDED");
                assertFalse(p.sentHome());
            }
        }
    }
}
