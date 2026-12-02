package de.droiddrone.pc.gui;

import de.droiddrone.pc.FleetSwitches;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The pilot on the real rover (3 Dec 00:40): "! DISCARD LEAD: the drone isn't known yet - press again." and "! CALL
 * RESERVE: no group ..." on the Xbox pad's presses while he drove a ROVER - the drone side's fleet switches (FleetSwitches,
 * read from the controller's frame by RcSession and, with nothing connected, by IdleFleetSwitches) fired on the pad's
 * buttons. Rule: while the vehicle controlled or chosen is a ground vehicle, no drone fleet-button binding fires and
 * nothing is said; a drone with its radio is unchanged.
 */
class FleetSwitchesRoverTest {
    private static final class Host implements FleetOps.Host {
        volatile boolean rover;
        final List<String> log = new CopyOnWriteArrayList<>();

        public String flownPhone() {
            return null;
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

        @Override
        public boolean groundVehicle() {
            return rover;
        }
    }

    @Test
    void aRoverControlledOrChosenFiresNoFleetSwitchADroneAsBefore() throws Exception {
        Host host = new Host();
        FleetOps ops = new FleetOps(host);
        try {
            host.rover = true;
            ops.onSwitch(FleetSwitches.CALL_RESERVE);
            ops.onSwitch(FleetSwitches.DISCARD_LEAD);
            ops.onSwitchNoDrone(FleetSwitches.DISCARD_LEAD);
            ops.onSwitchNoDrone(FleetSwitches.CALL_RESERVE);
            SwingUtilities.invokeAndWait(() -> { });
            assertTrue(host.log.isEmpty(), "a rover: nothing done, nothing said - " + host.log);
            host.rover = false;
            ops.onSwitch(FleetSwitches.DISCARD_LEAD);
            SwingUtilities.invokeAndWait(() -> { });
            assertTrue(host.log.stream().anyMatch(l -> l.contains("DISCARD LEAD")), "a drone as before: " + host.log);
        } finally {
            ops.close();
        }
    }
}
