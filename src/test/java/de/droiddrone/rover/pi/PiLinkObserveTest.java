package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.common.FcCommand;
import de.droiddrone.common.Observe;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.testing.Waits;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * OBSERVE and OBSERVE_STOP (other PCs' observer tiles) reach the observation with the sender's address - only past the
 * link's own rules (the Tailscale-only filter, the link key); an observer is a watcher and never commands (its stick
 * frames, FcCommands and ROVER_SETs are nobody's).
 */
class PiLinkObserveTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    @TempDir
    Path state;
    private PiLink link;
    private RoverPi pi;
    private FakeArduRover rover;
    private DatagramSocket observer;

    @AfterEach
    void down() {
        if (observer != null) observer.close();
        if (link != null) link.close();
        if (pi != null) pi.close();
        if (rover != null) rover.close();
    }

    static byte[] observe(byte id, String key) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(b);
        out.writeByte(id);
        out.writeUTF(key);
        if (id == Observe.OBSERVE) {
            out.writeShort(640);
            out.writeShort(360);
            out.writeByte(15);
            out.writeShort(1000);
            out.writeByte(0);
            out.writeByte(0);
        }
        return b.toByteArray();
    }

    private void send(byte[] d, int port) throws Exception {
        observer.send(new DatagramPacket(d, d.length, new InetSocketAddress(LOOP, port)));
    }

    @Test
    void observeReachesTheHandlerWithItsAddressOnlyWithTheKey() throws Exception {
        link = new PiLink(LOOP, 0, "k", false).start();
        List<InetSocketAddress> from = new CopyOnWriteArrayList<>();
        List<Byte> ids = new CopyOnWriteArrayList<>();
        link.observe((d, len, addr) -> {
            ids.add(d[0]);
            from.add(addr);
            return true;
        });
        observer = new DatagramSocket(0, LOOP);
        send(observe(Observe.OBSERVE, "wrong"), link.localPort());
        Thread.sleep(300);
        assertTrue(ids.isEmpty(), "another key: nothing");
        send(observe(Observe.OBSERVE, "k"), link.localPort());
        send(observe(Observe.STOP, "k"), link.localPort());
        Waits.waitFor(() -> ids.size() == 2, 2000, "OBSERVE and OBSERVE_STOP");
        assertEquals(List.of(Observe.OBSERVE, Observe.STOP), ids);
        assertEquals(new InetSocketAddress(LOOP, observer.getLocalPort()), from.get(0));
        assertFalse(link.inSession(), "an observer has no session");
        // the link's answers to the observation, from its own port
        DatagramSocket back = new DatagramSocket(0, LOOP);
        try {
            back.setSoTimeout(2000);
            link.sendTo(new InetSocketAddress(LOOP, back.getLocalPort()), new byte[]{Observe.STATE, 1});
            DatagramPacket p = new DatagramPacket(new byte[16], 16);
            back.receive(p);
            assertEquals(link.localPort(), p.getPort());
            assertEquals(Observe.STATE, p.getData()[0]);
        } finally {
            back.close();
        }
        assertTrue(link.pilotSilentMs() > 10_000, "no pilot ever: " + link.pilotSilentMs());
        assertNull(link.lastPilotIp());
    }

    @Test
    void theTailscaleOnlyFilterKeepsAnObserverOffTheTailnetOut() throws Exception {
        link = new PiLink(LOOP, 0, "k", true).start(); // loopback is no Tailscale address
        List<Byte> ids = new CopyOnWriteArrayList<>();
        link.observe((d, len, addr) -> {
            ids.add(d[0]);
            return true;
        });
        observer = new DatagramSocket(0, LOOP);
        send(observe(Observe.OBSERVE, "k"), link.localPort());
        Thread.sleep(400);
        assertTrue(ids.isEmpty(), "off the tailnet: nothing");
    }

    @Test
    void anObserverNeverCommands() throws Exception {
        Files.writeString(state.resolve(RoverLock.FILE), "unlocked");
        rover = new FakeArduRover();
        rover.mode = RoverRules.MODE_HOLD;
        rover.armed = true;
        RoverPi.Options o = new RoverPi.Options();
        o.bind = LOOP;
        o.allowAnyNetwork = true;
        o.port = 0;
        o.key = "k";
        o.stateDir = state;
        o.outputs = null;
        pi = new RoverPi(o, rover).start();
        Waits.waitFor(() -> pi.fcLink().alive() && pi.sticks().mapKnown(), 5000, "the map");
        observer = new DatagramSocket(0, LOOP);
        int port = pi.link().localPort();
        long end = FcLink.now() + 1500;
        while (FcLink.now() < end) {
            send(observe(Observe.OBSERVE, "k"), port);
            send(new byte[]{24, 8, 0x05, (byte) 0xDC, 0x05, (byte) 0xDC, 0x05, (byte) 0xDC, 0x07, (byte) 0xD0, 0x07, (byte) 0xD0, 0x05,
                    (byte) 0xDC, 0x05, (byte) 0xDC, 0x05, (byte) 0xDC}, port); // a stick frame: throttle 2000, ARM on
            send(FcCommand.mode(RoverRules.MODE_MANUAL), port);
            byte[] set = new RoverWire.Set(5, RoverWire.SET_LOCK, 1).encode();
            byte[] d = new byte[set.length + 1];
            d[0] = RoverWire.ROVER_SET;
            System.arraycopy(set, 0, d, 1, set.length);
            send(d, port);
            Thread.sleep(50);
        }
        assertFalse(pi.link().inSession());
        assertEquals(0, pi.sticks().frames(), "no stick frame taken");
        assertTrue(rover.commands(176).isEmpty(), "no mode");
        assertFalse(pi.lock().locked(), "no ROVER_SET taken");
        for (int[] f : rover.overrides().stream().map(FakeArduRover::fields).toList()) {
            assertEquals(1500, f[1], "neutral throttle only");
        }
    }
}
