package de.droiddrone.pc.gui;

import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.PossiblyFlying;
import de.droiddrone.pc.fleet.Fleet;
import de.droiddrone.pc.overwatch.ClipIndex;
import de.droiddrone.pc.overwatch.OverwatchHub;
import de.droiddrone.pc.rover.demo.DemoRovers;
import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.pi.virt.VirtualRover;
import de.droiddrone.testing.Ports;
import de.droiddrone.testing.Waits;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static de.droiddrone.pc.gui.RoverWatchEndsLinkTest.park;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 11 (O1, "Overwatch does not work yet"): the whole life of a rover's watch, on DEMO's own rover (its camera looks
 * at its cart going to and fro) with the window's power steps (RoverWindowPower) and the map window's real hub: STATIC
 * -> this PC's link ends -> the rover listed as overwatching, the hub knowing it -> the cart moves -> ONE alert at the
 * hub with the link down, its card with the picture of the moment (the link's port heard as the name service does) -> CONNECT on the alert -> the watch ends and
 * the pilot has the rover, connected. And SWEEP: the zones chosen with A on the link, the last one starts the watch and
 * the link ends the same way.
 */
class RoverWatchLifeTest {
    private final List<String> log = new CopyOnWriteArrayList<>();
    private final List<AutoCloseable> closing = new ArrayList<>();
    private Path dir;

    @AfterEach
    void down() {
        for (int i = closing.size() - 1; i >= 0; i--) {
            try {
                closing.get(i).close();
            } catch (Exception ignored) {
                // closing all the same
            }
        }
        if (dir != null) {
            try (java.util.stream.Stream<Path> all = Files.walk(dir)) {
                for (Path p : all.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    try {
                        Files.deleteIfExists(p);
                    } catch (java.io.IOException ignored) {
                        // still open: the temp folder's own clean-up takes it
                    }
                }
            } catch (java.io.IOException ignored) {
            }
        }
    }

    /** The link's port while no link holds it: what the name service hands the hub (overwatch datagrams). */
    private DatagramSocket ear(int port, OverwatchHub hub) throws Exception {
        DatagramSocket s = new DatagramSocket(null);
        s.setReuseAddress(false);
        s.bind(new java.net.InetSocketAddress(port));
        closing.add(s);
        Thread t = new Thread(() -> {
            byte[] buf = new byte[65536];
            while (!s.isClosed()) {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    s.receive(p);
                } catch (java.io.IOException e) {
                    return;
                }
                hub.offer(java.util.Arrays.copyOf(buf, p.getLength()), p.getLength(), p.getAddress(), p.getPort());
            }
        }, "testEar");
        t.setDaemon(true);
        t.start();
        return s;
    }

    @Test
    void staticOnDemosRoverFromTheStartToTheRoverBack() throws Exception {
        PcConfig config = PcConfig.defaults();
        Fleet fleet = new Fleet(config, null, log::add);
        closing.add(fleet::close);
        DemoRovers demo = new DemoRovers(fleet, 59.9, 10.7, 1, true, 100, log::add);
        closing.add(demo);
        String name = demo.names().get(0);
        VirtualRover rover = demo.rover(name);
        Waits.waitFor(() -> rover.pi().fcLink().disarmedKnown(), 8000, "the Pixhawk known DISARMED");
        dir = Files.createTempDirectory("draupne-rover-watch-life");
        OverwatchHub hub = new OverwatchHub(new ClipIndex(dir));
        hub.setFlag(new PossiblyFlying(MonoClock::ms));
        AtomicInteger news = new AtomicInteger();
        hub.setListener(new OverwatchHub.Listener() {
            public void onNews(String drone) { news.incrementAndGet(); }
            public void onDropped(String drone, int reason, int batteryPercent, int tempDeci) { }
            public void onClips(String drone) { }
            public void log(String line) { log.add(line); }
        });
        hub.start();
        closing.add(hub);
        int pcPort = Ports.free();
        RoverWindowPower w = new RoverWindowPower(config, rover, pcPort);
        closing.add(w);
        w.hub = hub;
        w.connect();
        w.waitReady();

        // STATIC: the link ends, the rover watches on by itself, listed as overwatching, the hub knows it
        javax.swing.SwingUtilities.invokeAndWait(w.watch::chooseStatic);
        Waits.waitFor(() -> {
            w.refreshOnSwing();
            return w.link == null;
        }, 8000, "the link ended by the watch's start", w.log);
        Waits.waitFor(() -> rover.pi().link().pilot() == null, 5000, "the rover's session over");
        assertEquals(RoverParkWire.Park.OVERWATCH, park(rover.state()).power());
        assertTrue(w.listedOverwatching(), w.log.toString());
        assertTrue(hub.watched().stream().anyMatch(x -> x.drone().equals(name) && x.token() == w.token), "the map window's hub has it");

        // the cart moves: ONE alert reaches the hub, with no link
        ear(pcPort, hub);
        Waits.waitFor(() -> view(hub, name) != null && view(hub, name).alert() != null, 60_000, "the alert at the map window", log);
        OverwatchHub.View v = view(hub, name);
        int event = v.alert().event;
        assertEquals(0, v.alert().alertNo, "its first alert");
        Waits.waitFor(() -> view(hub, name).picture() != null, 10_000, "the alert card's picture (the moment of the alert)", log);
        Thread.sleep(20_000); // the cart goes on to and fro: no new event, no "again"
        v = view(hub, name);
        assertEquals(event, v.alert().event, "the same event");
        assertEquals(0, v.alert().alertNo, "not rung again for the same cart");
        assertEquals(1, news.get(), "one alert: " + log);
        assertNull(w.link, "still no link: the alert came over the link's port, as a drone's");

        // CONNECT on the alert (MainWindow.overwatchConnect): the hub tells the rover, its record goes while the alert
        // runs, the window connects as the pilot
        hub.connect(name);
        Waits.waitFor(() -> park(rover.state()).power() != RoverParkWire.Park.OVERWATCH, 5000, "the watch ended by CONNECT on its alert", log);
        for (AutoCloseable c : closing) if (c instanceof DatagramSocket s) s.close(); // the link takes its port back
        w.power.clear(w.ip);
        w.connect();
        w.waitReady();
        for (int i = 0; i < 20; i++) {
            w.refreshOnSwing();
            Thread.sleep(100);
        }
        assertNotNull(w.link, "the pilot has the rover: " + w.log);
        assertEquals(ControlLink.State.READY, w.link.getState());
        assertNotEquals(RoverParkWire.Park.OVERWATCH, park(rover.state()).power(), "not watching");
        assertEquals(1, w.starts, "nothing started it again");
        assertFalse(w.listedOverwatching());
    }

    @Test
    void sweepTheLastZoneStartsTheWatchAndTheLinkEnds() throws Exception {
        VirtualRover rover = RoverWatchEndsLinkTest.upRover("RoverVictor");
        closing.add(rover);
        RoverWindowPower w = new RoverWindowPower(PcConfig.defaults(), rover, Ports.free());
        closing.add(w);
        w.pad = true;
        w.connect();
        w.waitReady();
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            w.watch.follow(); // the window's keepsWatch / asks wire the zones' end to the start
            w.watch.choose(2, 10);
            w.watch.confirmSweep();
        });
        for (int zone = 1; zone <= 2; zone++) {
            int z = zone;
            Waits.waitFor(() -> {
                w.refreshOnSwing();
                return w.driving != null && w.driving.zones().takesA() && park(w.driving.drive().freshState()).choosing() == z;
            }, 8000, "the rover asks zone " + zone, w.log);
            assertNotNull(w.link, "choosing the zones: the link stays (the pilot aims)");
            assertTrue(w.driving.zones().take(), "A");
        }
        Waits.waitFor(() -> {
            w.refreshOnSwing();
            return w.link == null;
        }, 10_000, "the last zone: the watch starts and the link ends", w.log);
        assertEquals(1, w.starts, "started once, by the last zone");
        Waits.waitFor(() -> rover.pi().link().pilot() == null, 5000, "the rover's session over");
        RoverParkWire.Park p = park(rover.state());
        assertEquals(RoverParkWire.Park.OVERWATCH, p.power());
        assertEquals(RoverParkWire.OVERWATCH_SWEEP, p.overwatch());
        assertEquals(2, p.views());
        assertTrue(w.listedOverwatching());
    }

    private static OverwatchHub.View view(OverwatchHub hub, String drone) {
        for (OverwatchHub.View v : hub.views()) if (v.drone().equals(drone)) return v;
        return null;
    }
}
