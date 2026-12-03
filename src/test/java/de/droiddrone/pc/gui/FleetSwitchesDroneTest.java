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
 * The real-window suite of 3 Dec (run 1203-0414-ui, DemoScenario and BaselineFleetDemoScenario): with a DRONE flown, C
 * (CALL RESERVE) and L (DISCARD LEAD) in DEMO did nothing and said nothing - no reserve launched, no wedge formed. The
 * rover rule "no drone fleet switch from a rover's pad" (FleetSwitchesRoverTest) took "the window has a pad driving for the
 * link" as "a rover": the window builds one for EVERY link it pilots, a drone's too (the same mistake
 * RoverLinkDownDisconnectTest.aPilotedDroneKeepsItsQuestionAtDisconnect found at DISCONNECT). A drone's fleet switches
 * work as before; a rover's link, a rover's state heard, or a rover chosen still fire nothing.
 */
class FleetSwitchesDroneTest {
    @Test
    void aPilotedDroneKeepsItsFleetSwitches() {
        assertFalse(MainWindow.fleetSwitchesOff(false, RoverLinkDownDisconnectTest.drivingAsTheWindowBuildsIt(false), "MobileOscar"),
                "a drone piloted here (its pad driving made, as for every link): its fleet switches work");
        assertFalse(MainWindow.fleetSwitchesOff(false, null, "MobileOscar"), "a drone chosen, nothing connected");
        assertFalse(MainWindow.fleetSwitchesOff(false, null, null), "nothing chosen");
    }

    @Test
    void aRoverStillFiresNone() {
        assertTrue(MainWindow.fleetSwitchesOff(true, RoverLinkDownDisconnectTest.drivingAsTheWindowBuildsIt(true), "MobileOscar"), "the link says ground vehicle");
        assertTrue(MainWindow.fleetSwitchesOff(false, null, "RoverAlpha"), "a rover chosen, nothing connected");
        assertTrue(MainWindow.fleetSwitchesOff(false, RoverLinkDownDisconnectTest.drivingAsTheWindowBuildsIt(false), "RoverAlpha"), "a rover's name");
        de.droiddrone.pc.rover.RoverDriving heard = RoverLinkDownDisconnectTest.drivingAsTheWindowBuildsIt(true);
        heard.drive().onRoverState(RoverLinkDownDisconnectTest.last(de.droiddrone.rover.RoverDriveWire.WAIT_NEVER));
        assertTrue(MainWindow.fleetSwitchesOff(false, heard, null), "a rover's state came on this link (its link down now)");
    }

    /** The host as the window answers it now, for a drone flown here: C is heard and answered (here: why nothing comes). */
    @Test
    void cOnADroneIsAnswered() throws Exception {
        List<String> log = new CopyOnWriteArrayList<>();
        de.droiddrone.pc.rover.RoverDriving drone = RoverLinkDownDisconnectTest.drivingAsTheWindowBuildsIt(false);
        FleetOps ops = new FleetOps(new FleetOps.Host() {
            public String flownPhone() {
                return "MobileOscar";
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
                return MainWindow.fleetSwitchesOff(false, drone, "MobileOscar");
            }
        });
        try {
            ops.onSwitch(FleetSwitches.CALL_RESERVE | 1 << 8);
            SwingUtilities.invokeAndWait(() -> { });
            assertTrue(log.stream().anyMatch(l -> l.contains("CALL RESERVE")), "C on a drone: CALL RESERVE answers - " + log);
        } finally {
            ops.close();
        }
    }
}
