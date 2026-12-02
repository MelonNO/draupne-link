package de.droiddrone.pc.fleet;

import de.droiddrone.common.SleepCheck;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.gui.MainWindow;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static de.droiddrone.testing.Waits.waitFor;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 5 (the pilot: "The virtual drones does not change to overwatch"): a virtual DRONE asked for a power mode the way
 * the window asks it (askPower: the rover rule, the interval it sends, then the link's POWER_MODE) takes it, with its
 * CHECK EVERY - round 4's rover rules (a rover's overwatch always constant) never reach a drone, a demo rover in the
 * list or not.
 */
class DronePowerRound5Test {
    private final List<String> log = new CopyOnWriteArrayList<>();
    private final List<VirtualDrone> drones = new ArrayList<>();
    private final List<ControlLink> links = new ArrayList<>();
    private final PcConfig config;

    DronePowerRound5Test() throws java.io.IOException {
        config = PcConfig.defaults();
    }

    @AfterEach
    void tearDown() {
        for (ControlLink l : links) l.close();
        for (VirtualDrone d : drones) d.stop();
    }

    private VirtualDrone drone(String name) throws Exception {
        VirtualDrone d = new VirtualDrone(drones.size(), name, config.getKey(), InetAddress.getLoopbackAddress(), Fleet.DEFAULT_LAT,
                Fleet.DEFAULT_LON, 135, new FlightModel.Setup(), l -> log.add(name + ": " + l));
        d.start(0);
        drones.add(d);
        return d;
    }

    /** Connected as the window connects, its power record in: the interval askPower would send for this wish. */
    private ControlLink link(VirtualDrone d) throws Exception {
        ControlLink l = new ControlLink(config, InetAddress.getLoopbackAddress(), d.port(), 0);
        l.start();
        links.add(l);
        waitFor(() -> l.getState() == ControlLink.State.READY, 5000, "the link READY", log);
        waitFor(() -> l.getTelemetry().getPhonePower() != null, 3000, "the drone's power record", log);
        return l;
    }

    private static int asTheWindowSends(ControlLink l, String chosen, int wantedMin) {
        boolean rover = MainWindow.roverChosen(l.isGroundVehicle(), chosen);
        assertFalse(rover, chosen + " connected is no rover to the window");
        return MainWindow.sentInterval(wantedMin, l.getTelemetry().getPhonePcBuild(), rover);
    }

    @Test
    void theRoverRuleIsARoversOnly() {
        assertFalse(MainWindow.roverChosen(false, "MobileZulu"), "a drone chosen while DEMO's RoverZulu is in the list");
        assertTrue(MainWindow.roverChosen(false, "RoverZulu"));
        assertTrue(MainWindow.roverChosen(true, "MobileZulu"), "a link whose far end drives");
        for (int build : new int[]{-1, 20, SleepCheck.ALWAYS_MIN_PC_BUILD - 1, SleepCheck.ALWAYS_MIN_PC_BUILD, 67}) {
            for (int wanted : new int[]{1, 2, 5, 10, SleepCheck.ALWAYS}) {
                assertEquals(SleepCheck.forPhone(wanted, build), MainWindow.sentInterval(wanted, build, false),
                        "a drone's CHECK EVERY as before round 4: " + wanted + " min, pc." + build);
                assertEquals(SleepCheck.ALWAYS, MainWindow.sentInterval(wanted, build, true), "a rover's: always constant");
            }
        }
    }

    @Test
    void aVirtualDroneTakesOverwatchWithItsCheckEvery() throws Exception {
        VirtualDrone romeo = drone("MobileRomeo");
        ControlLink l = link(romeo);
        int sent = asTheWindowSends(l, "MobileRomeo", 2);
        assertEquals(2, sent);
        l.sendOverwatch(sent, 2, 0, 0x5eed0501);
        waitFor(() -> romeo.mode() == VirtualDrone.OVERWATCH, 5000, "MobileRomeo in OVERWATCH", log);
        assertTrue(log.stream().anyMatch(s -> s.contains("MobileRomeo: OVERWATCH in 1 s (the PC), checks every 2 min")), String.join("\n", log));
    }

    @Test
    void constantOverwatchDeepSleepAndStandbyAsBefore() throws Exception {
        VirtualDrone sierra = drone("MobileSierra"), papa = drone("MobilePapa"), whiskey = drone("MobileWhiskey");
        ControlLink ls = link(sierra), lp = link(papa), lw = link(whiskey);
        int always = asTheWindowSends(ls, "MobileSierra", SleepCheck.ALWAYS);
        assertEquals(SleepCheck.ALWAYS, always, "CHECK EVERY Constant: this app takes it");
        ls.sendOverwatch(always, 3, 0, 0x5eed0502);
        int one = asTheWindowSends(lp, "MobilePapa", 1);
        lp.sendPowerMode(ControlLink.POWER_DEEP_SLEEP, one);
        lw.sendPowerMode(ControlLink.POWER_STANDBY, asTheWindowSends(lw, "MobileWhiskey", 5));
        waitFor(() -> sierra.mode() == VirtualDrone.OVERWATCH && papa.mode() == VirtualDrone.DEEP_SLEEP
                && whiskey.mode() == VirtualDrone.STANDBY, 5000, "each drone in the mode asked", log);
        assertTrue(log.stream().anyMatch(s -> s.contains("MobileSierra: OVERWATCH in 1 s (the PC), always listening for the PC")), String.join("\n", log));
        assertTrue(log.stream().anyMatch(s -> s.contains("MobilePapa: DEEP SLEEP in 1 s (the PC), checks every 1 min")), String.join("\n", log));
    }
}
