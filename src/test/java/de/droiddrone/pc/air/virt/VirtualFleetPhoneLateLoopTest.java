package de.droiddrone.pc.air.virt;

import de.droiddrone.common.FleetCmd;
import de.droiddrone.common.launch.LaunchSequence;
import de.droiddrone.common.launch.LaunchWire;
import org.junit.jupiter.api.Test;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;

import static de.droiddrone.testing.Waits.waitFor;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-27 withNoRadioTheKeysFlyTheLead / aDispatchedDroneThatLandedIsNoLongerOut (the whole suite, 6 test JVMs at
 * once): the made-up phone flies in real time when its loop comes round late - a starved or paused JVM - the steps due
 * flown, each at its own time ({@link VirtualFleetPhone#CATCH_UP_MAX_STEPS}). Before, a late loop flew it in slow motion
 * (the keys' lead 6.6 m in 4 s, not 23 m), and a climb through a stall of more than a second was its own climb
 * watchdog's NO DATA (DISPATCH's drone: LAUNCH FAILED). Loopback only; names made up.
 */
class VirtualFleetPhoneLateLoopTest {
    private static final String KEY = "DD";
    private static final long STEP_NS = VirtualFleetPhone.STEP_MS * 1_000_000L;

    @Test
    void theStepsDueAreFlownNeverAheadOfTheClockAndALongPauseIsSkipped() {
        long[] sim = {0};
        assertEquals(1, VirtualFleetPhone.stepsDue(sim, STEP_NS + 1_000_000), "on time: one step");
        assertEquals(STEP_NS, sim[0]);
        assertEquals(3, VirtualFleetPhone.stepsDue(sim, 4 * STEP_NS + 2_000_000), "100 ms late: the two missed as well");
        assertEquals(4 * STEP_NS, sim[0], "what is left over carried on");
        assertEquals(1, VirtualFleetPhone.stepsDue(sim, 4 * STEP_NS + 30_000_000), "early: one step, no more");
        assertEquals(4 * STEP_NS + 30_000_000, sim[0], "never ahead of the clock");
        long pause = sim[0] + 60_000_000_000L; // a minute: a debugger's
        assertEquals(VirtualFleetPhone.CATCH_UP_MAX_STEPS, VirtualFleetPhone.stepsDue(sim, pause), "a long pause: the most");
        assertEquals(pause, sim[0], "the rest of it skipped");
        assertEquals(1, VirtualFleetPhone.stepsDue(sim, pause + STEP_NS), "on time again");
    }

    /**
     * A reserve's climb (to 30 m, the floor at 10 m) through a stall of its loop: the copter's lock held 1.2 s, as a starved
     * JVM holds its thread. The first time round after it flies the 1.2 s, and its watchdog's samples, each at its step's
     * time, are never a second apart: on its way, no NO DATA. Before: 0.05 s flown, LAUNCH FAILED - NO DATA.
     */
    @Test
    void aClimbThroughAStallOfItsLoopGoesOnAndIsNoNoData() throws Exception {
        try (VirtualFleetPhone p = new VirtualFleetPhone("Hotel", 60.0, 10.0, 0, 0, 0, 0, KEY);
             DatagramSocket pc = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            p.landed();
            send(pc, p.address(), FleetCmd.mark(7, 10));
            send(pc, p.address(), launch());
            waitFor(() -> p.launchState() == LaunchSequence.CLIMBING, 25_000, "climbing");
            Thread.sleep(300); // under way
            double before;
            synchronized (p.copter) {
                p.copter.drainPerS = 1; // 1 % a second in the air: its flight's own clock
                before = p.copter.battery;
                Thread.sleep(1200); // its loop stalled
            }
            waitFor(() -> battery(p) < before || p.launchState() == LaunchSequence.LAUNCH_FAILED, 5000, "its loop round again");
            assertNotEquals(LaunchSequence.LAUNCH_FAILED, p.launchState(), "its climb through the stall: " + p.launchReason());
            double flownS = before - battery(p);
            assertTrue(flownS >= 1.1, "the stall's 1.2 s flown the first time round after it: " + flownS + " s");
            waitFor(() -> p.launchState() == LaunchSequence.ON_THE_WAY || p.launchState() == LaunchSequence.LAUNCH_FAILED,
                    25_000, "its climb over");
            assertEquals(LaunchSequence.ON_THE_WAY, p.launchState(), "up at its approach layer, on its way: " + p.launchReason());
        }
    }

    private static double battery(VirtualFleetPhone p) {
        synchronized (p.copter) {
            return p.copter.battery;
        }
    }

    private static byte[] launch() {
        LaunchWire.Order o = new LaunchWire.Order();
        o.kind = LaunchWire.KIND_LAUNCH;
        o.markId = 7;
        o.callId = 1;
        o.approachHeightM = 30;
        o.floorM = 10;
        return FleetCmd.launch(LaunchWire.encode(o));
    }

    private static void send(DatagramSocket s, InetSocketAddress to, byte[] inner) throws Exception {
        byte[] d = FleetCmd.wrap(KEY, inner);
        s.send(new DatagramPacket(d, d.length, to.getAddress(), to.getPort()));
    }
}
