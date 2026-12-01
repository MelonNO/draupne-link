package de.droiddrone.pc.gui;

import de.droiddrone.common.launch.LaunchSequence;
import de.droiddrone.common.launch.LaunchWire;
import de.droiddrone.pc.MonoClock;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-26 (lab-0530, lab-btr): a drone whose phone said it armed for its launch, then fell silent - Bravo's emulator
 * died 4 s after AUTOLAUNCH armed it, and for 10 minutes GROUP FLIGHT kept it ON THE WAY and FLEET on its way, nothing
 * said. Now, once FleetOps.STALE_REPORT_MS has passed without a word from it: one line in the log and on the OSD,
 * FLEET's NOT HEARD - and it is still counted as maybe flying (GROUP FLIGHT keeps its row). Heard again: its own word.
 */
class UnheardLaunchTest {
    private static final class Host implements FleetOps.Host {
        final List<String> log = new CopyOnWriteArrayList<>();

        public String flownPhone() {
            return "Lead";
        }

        public InetSocketAddress addressOf(String phone) {
            return new InetSocketAddress(InetAddress.getLoopbackAddress(), 9);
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

        public boolean confirm(String question) {
            return true;
        }
    }

    private static LaunchWire.Status status(int state, boolean armed) {
        LaunchWire.Status s = new LaunchWire.Status();
        s.callId = 7;
        s.markId = 3;
        s.state = state;
        s.armed = armed;
        s.connected = true;
        return s;
    }

    @Test
    void aLaunchedDroneGoneQuietIsSaidOnceAndStaysMaybeFlying() throws Exception {
        Host host = new Host();
        FleetOps ops = new FleetOps(host);
        try {
            long t0 = MonoClock.ms();
            SwingUtilities.invokeAndWait(() -> ops.onLaunchStatus("Bravo", status(LaunchSequence.ARMING, true)));
            String said = "Bravo not heard for " + FleetOps.STALE_REPORT_MS / 1000 + " s since its launch - may be flying";
            SwingUtilities.invokeAndWait(() -> ops.tickUnheardLaunches(t0 + FleetOps.STALE_REPORT_MS - 2000));
            assertFalse(host.log.contains(said), "not yet: " + host.log);
            assertEquals("ARMING", ops.stateOf("Bravo"));

            SwingUtilities.invokeAndWait(() -> {
                ops.tickUnheardLaunches(t0 + FleetOps.STALE_REPORT_MS + 1000);
                ops.tickUnheardLaunches(t0 + FleetOps.STALE_REPORT_MS + 2000); // once a second: said once
            });
            assertEquals(1, host.log.stream().filter(said::equals).count(), "said once in the log: " + host.log);
            // 2026-12-01 (Q-89, the pilot: "line" - log and OSD only): no alert - neither its sound nor its banner
            assertTrue(host.log.stream().noneMatch(l -> l.startsWith("! ")), "no alert (Q-89): " + host.log);
            assertEquals(FleetOps.NOT_HEARD, ops.stateOf("Bravo"), "FLEET's word");
            SwingUtilities.invokeAndWait(() -> ops.refreshOsd(null, MonoClock.ms()));
            assertEquals(said.toUpperCase(java.util.Locale.ROOT), ops.osd().notice(), "and on the OSD");
            // armed as far as anyone knows: still on its way on GROUP FLIGHT, its launch kept
            FleetOps.GroupView v = ops.groupView();
            assertTrue(v.rows().stream().anyMatch(r -> r.name().equals("Bravo") && r.role().equals("RESERVE")
                    && FleetOps.NOT_HEARD.equals(r.state())), "GROUP FLIGHT keeps it, NOT HEARD: " + v.rows());
            assertNotNull(ops.launchStatus("Bravo"), "its launch is not given up");

            // heard again: its own word back
            long t1 = MonoClock.ms();
            SwingUtilities.invokeAndWait(() -> {
                ops.onLaunchStatus("Bravo", status(LaunchSequence.CLIMBING, true));
                ops.tickUnheardLaunches(t1 + 1000);
            });
            assertEquals("CLIMBING", ops.stateOf("Bravo"), "heard again");
        } finally {
            ops.close();
        }
    }

    @Test
    void notBeforeItArmedNorAMemberOfTheGroup() throws Exception {
        Host host = new Host();
        FleetOps ops = new FleetOps(host);
        try {
            long t0 = MonoClock.ms();
            // still on the ground, its launch's checks: no word of it here (the queue's NO ANSWER is the call's own)
            SwingUtilities.invokeAndWait(() -> {
                ops.onLaunchStatus("Bravo", status(LaunchSequence.CHECKING, false));
                ops.tickUnheardLaunches(t0 + 2 * FleetOps.STALE_REPORT_MS);
            });
            assertTrue(host.log.stream().noneMatch(l -> l.contains("not heard")), host.log.toString());
            assertNotEquals(FleetOps.NOT_HEARD, ops.stateOf("Bravo"));
        } finally {
            ops.close();
        }
    }
}
