package de.droiddrone.pc.gui;

import de.droiddrone.common.SleepCheck;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.virt.VirtualRover;
import de.droiddrone.testing.Ports;
import de.droiddrone.testing.Waits;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 11 (O1, the pilot: "Overwatch must disconnect on rover"): a rover's watch, once it runs, ends this PC's link to
 * it as a drone's does - the window's own refresh (RoverWindowPower: MainWindow's lines, RoverWatchSetup's rules) on a
 * virtual rover: STATIC asked -> the rover says OVERWATCH -> the link is dormant and ended, the rover's session gone
 * on the Pi, the rover watching on by itself, filed here as overwatching (always listening). A drone's rule is as it was.
 */
class RoverWatchEndsLinkTest {
    private VirtualRover rover;
    private final List<RoverWindowPower> windows = new ArrayList<>();

    @AfterEach
    void down() {
        for (RoverWindowPower w : windows) w.close();
        if (rover != null) rover.close();
    }

    static VirtualRover upRover(String name) throws Exception {
        VirtualRover.Options o = new VirtualRover.Options();
        o.key = PcConfig.defaults().getKey();
        o.name = name;
        o.unlocked = true;
        o.camera = true;
        o.cameraWidth = 160;
        o.cameraHeight = 90;
        VirtualRover r = VirtualRover.start(o);
        Waits.waitFor(() -> r.pi().fcLink().disarmedKnown(), 8000, "the Pixhawk known DISARMED");
        return r;
    }

    static RoverParkWire.Park park(RoverWire.State s) {
        return s == null ? null : RoverParkWire.Park.decode(s.extra(RoverParkWire.EXTRA_PARK));
    }

    RoverWindowPower window() throws Exception {
        RoverWindowPower w = new RoverWindowPower(PcConfig.defaults(), rover, Ports.free());
        windows.add(w);
        return w;
    }

    @Test
    void staticWatchEndsThisPcsLinkAndTheRoverWatchesOn() throws Exception {
        rover = upRover("RoverSierra");
        RoverWindowPower w = window();
        w.connect();
        w.waitReady();
        javax.swing.SwingUtilities.invokeAndWait(w.watch::chooseStatic); // the question's STATIC: HOLD, then the start
        assertEquals(1, w.starts, "started as a drone's");
        ControlLink l = w.link;
        Waits.waitFor(() -> {
            w.refresh();
            return w.link == null;
        }, 8000, "the link ended by the watch's start", w.log);
        assertEquals(1, w.disconnects);
        assertTrue(l.isDormant(), "dormant first: no Connect wakes it again");
        Waits.waitFor(() -> rover.pi().link().pilot() == null, 5000, "the rover's session over on the Pi");
        Thread.sleep(1500);
        RoverParkWire.Park p = park(rover.state());
        assertEquals(RoverParkWire.Park.OVERWATCH, p.power(), "it watches on by itself");
        assertEquals(RoverParkWire.OVERWATCH_HOLD, p.overwatch(), "STATIC");
        assertTrue(w.listedOverwatching(), "listed as overwatching, always listening: " + w.log);
        assertNull(rover.pi().link().pilot(), "no session came back (no Connect while dormant)");
    }

    /** STATIC chosen in this window: the watch starts and this PC's link ends (the test above, as one step). */
    static void watchStatic(RoverWindowPower w, VirtualRover rover) throws Exception {
        javax.swing.SwingUtilities.invokeAndWait(w.watch::chooseStatic);
        Waits.waitFor(() -> {
            w.refreshOnSwing();
            return w.link == null;
        }, 8000, "the link ended by the watch's start", w.log);
        Waits.waitFor(() -> rover.pi().link().pilot() == null, 5000, "the rover's session over on the Pi");
        assertEquals(RoverParkWire.Park.OVERWATCH, park(rover.state()).power(), "watching");
    }

    @Test
    void connectToTheRoverListedAsWatchingTakesItBack() throws Exception {
        rover = upRover("RoverTango");
        RoverWindowPower w = window();
        w.connect();
        w.waitReady();
        watchStatic(w, rover);
        assertTrue(w.listedOverwatching());
        w.connect(); // PILOT UAV / CONNECT on the rover this PC lists as overwatching: on purpose
        Waits.waitFor(() -> {
            w.refreshOnSwing();
            return park(rover.state()).power() != RoverParkWire.Park.OVERWATCH;
        }, 10_000, "the watch ended by the pilot's CONNECT", w.log);
        for (int i = 0; i < 20; i++) { // and the link stays: no second start, no bounce
            w.refreshOnSwing();
            Thread.sleep(100);
        }
        assertNotNull(w.link, "the pilot has the rover: " + w.log);
        assertEquals(ControlLink.State.READY, w.link.getState());
        assertEquals(1, w.starts, "the watch was not taken on again");
        assertTrue(w.log.contains("awake"), w.log.toString());
        assertFalse(w.log.stream().anyMatch(s -> s.startsWith("Overwatch kept")), w.log.toString());
        assertFalse(w.listedOverwatching(), "no longer listed as overwatching");
        assertNotEquals(RoverParkWire.Park.OVERWATCH, park(rover.state()).power());
    }

    @Test
    void aPcThatDoesNotKnowOfTheWatchKeepsItThenItsOwnConnectTakesItBack() throws Exception {
        rover = upRover("RoverUniform");
        RoverWindowPower a = window();
        a.connect();
        a.waitReady();
        watchStatic(a, rover);
        RoverWindowPower b = window(); // another PC (or one without its record): it does not know the rover watches
        b.connect();
        Waits.waitFor(() -> {
            b.refreshOnSwing();
            return b.disconnects == 1;
        }, 15_000, "the other PC's link ended by the watch it took on", b.log);
        assertTrue(b.log.stream().anyMatch(s -> s.startsWith("Overwatch kept")), b.log.toString());
        assertEquals(1, b.starts, "taken on once, the drone's way (its alerts go there now)");
        Thread.sleep(1000);
        assertEquals(RoverParkWire.Park.OVERWATCH, park(rover.state()).power(), "never stopped by its first NORMAL (R3's rule)");
        assertTrue(b.listedOverwatching(), "now listed there as overwatching");
        b.connect(); // now it knows: its CONNECT is on purpose
        Waits.waitFor(() -> {
            b.refreshOnSwing();
            return park(rover.state()).power() != RoverParkWire.Park.OVERWATCH;
        }, 10_000, "taken back by its CONNECT", b.log);
        assertNotNull(b.link);
    }

    @Test
    void aDronesRuleIsAsItWas() {
        assertFalse(RoverWatchSetup.linkGone(true, false), "a drone's link heard: not gone");
        assertTrue(RoverWatchSetup.linkGone(false, false), "a drone's link quiet: gone (it sleeps)");
        assertTrue(RoverWatchSetup.awake(true, false, true), "a drone heard again: awake, dormant or not");
        assertFalse(RoverWatchSetup.awake(false, false, false));
        assertTrue(RoverWatchSetup.linkGone(true, true), "a rover that says it watches: its link ends");
        assertFalse(RoverWatchSetup.awake(true, true, true), "the rover's link being ended is no wake");
        assertTrue(RoverWatchSetup.awake(true, true, false), "a new link to it is");
        assertTrue(SleepCheck.isAlways(MainWindow.sentInterval(5, -1, true)), "a rover's watch always listens");
    }
}
