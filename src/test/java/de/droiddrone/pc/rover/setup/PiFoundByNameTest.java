package de.droiddrone.pc.rover.setup;

import de.droiddrone.pc.Names;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 8, "found by its name" as the app does it: a NAME_QUERY to the rover itself (NameProbe) answered by a made-up
 * rover on loopback (a port of its own), and the name map filed by the name service - the name at the Pi's address,
 * filed since the install started; another device under the name is said.
 */
class PiFoundByNameTest {
    static final String KEY = "made-up-link-key-0042";
    DatagramSocket rover;
    volatile String roverName = "RoverBravo", roverKey = KEY;
    final AtomicInteger asked = new AtomicInteger();

    @BeforeEach
    void setUp() throws Exception {
        rover = new DatagramSocket(0, InetAddress.getLoopbackAddress());
        Thread t = new Thread(() -> {
            byte[] buf = new byte[512];
            while (!rover.isClosed()) {
                try {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    rover.receive(p);
                    if (p.getData()[0] != Names.NAME_QUERY || !roverKey.equals(Names.keyOf(p.getData(), p.getLength()))) continue;
                    asked.incrementAndGet();
                    byte[] r = Names.reply(roverKey, Names.Kind.ROVER, roverName, "Raspberry Pi 5", "1.0.74");
                    rover.send(new DatagramPacket(r, r.length, p.getSocketAddress()));
                } catch (Exception e) {
                    return;
                }
            }
        }, "madeUpRover");
        t.setDaemon(true);
        t.start();
    }

    @AfterEach
    void tearDown() {
        rover.close();
    }

    @Test
    void theRoverAnsweringByItsNameIsFound() {
        assertEquals("127.0.0.1", NameProbe.ask(KEY, "127.0.0.1", rover.getLocalPort(), "RoverBravo", 1500));
        assertEquals("127.0.0.1", NameProbe.ask(KEY, "127.0.0.1", rover.getLocalPort(), "roverbravo", 1500), "names are told apart without case");
    }

    @Test
    void anotherNameOrAnotherKeyIsNotFound() {
        assertNull(NameProbe.ask(KEY, "127.0.0.1", rover.getLocalPort(), "RoverCharlie", 500), "it answers by another name");
        roverKey = "another-made-up-key";
        assertNull(NameProbe.ask(KEY, "127.0.0.1", rover.getLocalPort(), "RoverBravo", 500), "a rover of another key does not answer");
        assertNull(NameProbe.ask(KEY, "", rover.getLocalPort(), "RoverBravo", 500), "no address: not asked");
    }

    @Test
    void theAppsFinderAsksTheRoverAndTheNameMap() throws Exception {
        Names names = new Names(null, null);
        int[] scans = {0};
        PiInstaller.Finder f = SshPi.finder(() -> KEY, rover::getLocalPort, names, () -> scans[0]++);
        assertEquals("127.0.0.1", f.answers("RoverBravo", "127.0.0.1"), "asked at the Pi's address");
        assertEquals(1, scans[0], "the name service asked to scan at once");
        assertNull(f.elsewhere("RoverBravo", "127.0.0.1"), "nobody else by that name");

        // the name map filed it at the Pi's address: found without asking the rover
        roverName = "RoverNew";
        names.seen(new Names.Reply(Names.Kind.ROVER, "RoverDelta", "Raspberry Pi 5", "1.0.74"), "100.64.0.7", "roverdelta");
        int before = asked.get();
        assertEquals("100.64.0.7", f.answers("RoverDelta", "100.64.0.7"));
        assertEquals(before, asked.get(), "the map was enough");
        assertNull(f.answers("RoverDelta", "127.0.0.1"), "filed at another address: not this Pi (and this Pi answers RoverNew)");

        // another rover online under the name: said before anything is installed
        names.seen(new Names.Reply(Names.Kind.ROVER, "RoverEcho", "Raspberry Pi 5", "1.0.74"), "100.64.0.9", "roverecho");
        assertEquals("100.64.0.9", f.elsewhere("RoverEcho", "100.64.0.7"));
        assertNull(f.elsewhere("RoverEcho", "100.64.0.9"), "the same Pi again (run twice): not another one");
    }
}
