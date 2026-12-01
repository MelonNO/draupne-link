package de.droiddrone.pc.gui;

import de.droiddrone.common.FleetCmd;
import de.droiddrone.common.FleetStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-27 (the pilot's SITL demo, 08:53): PILOT UAV woke MobilePapa from OVERWATCH - flown here, on the ground, still
 * SAFE TO AUTOLAUNCH from 08:22 - and CALL RESERVE x2 called MobileOscar and MobilePapa itself. Its phone takes no launch
 * order while a pilot's link is up (FleetRole: LAUNCH only out of a session) and said nothing: "MobilePapa NO ANSWER -
 * CALLING MobileNovember" 20 s after its order, while the pilot flew it. A drone a pilot has - flown here, or its fresh
 * report PILOTED - is no reserve; its mark stays (AL-4: it comes off when the pilot arms it).
 */
class ReservePilotedTest {
    private final List<String> log = new CopyOnWriteArrayList<>();
    private volatile String flown = "MobilePapa";
    private FleetOps ops;
    private DatagramSocket phone;
    private InetSocketAddress phoneAt;

    @AfterEach
    void close() {
        if (ops != null) ops.close();
        if (phone != null) phone.close();
    }

    private FleetOps ops(boolean reachable) throws Exception {
        if (reachable) {
            phone = new DatagramSocket(0, InetAddress.getLoopbackAddress());
            phone.setSoTimeout(3000);
            phoneAt = new InetSocketAddress(InetAddress.getLoopbackAddress(), phone.getLocalPort());
        }
        ops = new FleetOps(new FleetOps.Host() {
            public String flownPhone() {
                return flown;
            }

            public InetSocketAddress addressOf(String p) {
                return phoneAt;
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

            public void flyNow(String p) {
            }

            public double[] flownPosition() {
                return flown == null ? null : new double[]{60.0, 10.0};
            }

            public long checkInWaitMs(String p) {
                return 0; // awake, or always listening
            }

            public de.droiddrone.pc.route.TerrainSource terrain() {
                return (la, lo) -> 100; // flat ground
            }
        });
        return ops;
    }

    private boolean said(String start) {
        return log.stream().anyMatch(l -> l.startsWith(start));
    }

    /** The lab's 08:53: x2 calls the other marked drone, never the one flown here (the second press finds none). */
    @Test
    void theDroneFlownHereIsNeverCalled() throws Exception {
        FleetOps f = ops(false);
        f.markForTests("MobilePapa", 7, 60.0, 10.0); // flown here: where the reserves go, 0 m from it
        f.markForTests("MobileOscar", 8, 60.002, 10.002);
        javax.swing.SwingUtilities.invokeAndWait(() -> f.callReserves(2));
        assertTrue(said("CALLED MobileOscar"), log.toString());
        assertFalse(said("CALLED MobilePapa"), "the drone flown here called to itself: " + log);
        assertTrue(said("! " + FleetOps.onlySome(1)), log.toString());
        assertTrue(f.isMarked("MobilePapa"), "its mark stays: " + log);
    }

    /** Only the flown one marked: NO RESERVE, and why; the mark stays, and it is called once another drone is flown. */
    @Test
    void onlyTheFlownDroneMarkedSaysWhyAndKeepsItsMark() throws Exception {
        FleetOps f = ops(false);
        f.markForTests("MobilePapa", 7, 60.0, 10.0);
        assertEquals("only MobilePapa marked - piloted", f.callRefusalNow());
        javax.swing.SwingUtilities.invokeAndWait(() -> f.callReserves(1));
        assertTrue(log.contains("! NO RESERVE: only MobilePapa marked - piloted."), log.toString());
        assertFalse(said("CALLED MobilePapa"), log.toString());
        assertTrue(f.isMarked("MobilePapa"));
        flown = "MobileGolf"; // the pilot flies another one now
        assertNull(f.callRefusalNow());
        javax.swing.SwingUtilities.invokeAndWait(() -> f.callReserves(1));
        assertTrue(said("CALLED MobilePapa"), log.toString());
    }

    /** Another PC's pilot has it (its fresh report says PILOTED): not called; its next report without it - called. */
    @Test
    void aDronePilotedElsewhereIsNotCalled() throws Exception {
        flown = "MobileLima";
        ops(true);
        ops.linkForTests();
        ops.markForTests("MobileMike", 7, Double.NaN, Double.NaN);
        javax.swing.SwingUtilities.invokeAndWait(ops::tickReserves); // the mark goes: the fake phone learns the PC
        InetSocketAddress pc = learn();
        report(pc, FleetStatus.GNSS | FleetStatus.LANDED | FleetStatus.PILOTED);
        de.droiddrone.testing.Waits.waitFor(() -> ops.statusForTests("MobileMike") != null
                && ops.statusForTests("MobileMike").has(FleetStatus.PILOTED), 3000, "its report came");
        javax.swing.SwingUtilities.invokeAndWait(() -> ops.callReserves(1));
        assertTrue(log.contains("! NO RESERVE: only MobileMike marked - piloted."), log.toString());
        assertFalse(said("CALLED MobileMike"), log.toString());
        report(pc, FleetStatus.GNSS | FleetStatus.LANDED); // its pilot let go
        de.droiddrone.testing.Waits.waitFor(() -> !ops.statusForTests("MobileMike").has(FleetStatus.PILOTED), 3000, "its next report");
        javax.swing.SwingUtilities.invokeAndWait(() -> ops.callReserves(1));
        assertTrue(said("CALLED MobileMike"), log.toString());
    }

    /** The fake phone's report: on the ground at its home, with these flags. */
    private void report(InetSocketAddress pc, int flags) throws java.io.IOException {
        FleetStatus r = new FleetStatus();
        r.lat = 60.0;
        r.lon = 10.0;
        r.altAmsl = 100;
        r.homeAmsl = 100;
        r.battery = 80;
        r.flags = flags;
        byte[] d = r.encode();
        phone.send(new DatagramPacket(d, d.length, pc.getAddress(), pc.getPort()));
    }

    /** The PC's fleet socket, from the first fleet command the fake phone hears. */
    private InetSocketAddress learn() throws Exception {
        byte[] buf = new byte[1500];
        while (true) {
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            phone.receive(p);
            if (FleetCmd.read(p.getData(), p.getLength()) != null) return new InetSocketAddress(p.getAddress(), p.getPort());
        }
    }
}
