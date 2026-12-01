package de.droiddrone.pc.sitl;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25 (T3, the test plan: link loss with the real phone app): the lab's soft link cut, without SITL or an
 * emulator - DRAUPNE Link's socket and the phone's on loopback, a PhoneRelay between them. Bytes pass; a cut silences
 * both ways with nothing closed and nothing held back for afterwards; restore gives the link back; cutFor ends by itself.
 */
class PhoneRelayCutTest {
    /** Long enough for a datagram over loopback that was to pass to have passed. */
    static final int QUIET_MS = 300;
    /** At most this long for a datagram that is to pass (the whole suite under load). */
    static final int PASS_MS = 3000;

    @TempDir
    Path dir;

    private static void send(DatagramSocket from, String text, SocketAddress to) throws Exception {
        byte[] b = text.getBytes(StandardCharsets.US_ASCII);
        from.send(new DatagramPacket(b, b.length, to));
    }

    /** The next datagram's text (its sender into from[0] when given), or null when none comes within ms. */
    private static String receive(DatagramSocket on, int ms, SocketAddress[] from) throws Exception {
        on.setSoTimeout(ms);
        DatagramPacket p = new DatagramPacket(new byte[256], 256);
        try {
            on.receive(p);
        } catch (SocketTimeoutException e) {
            return null;
        }
        if (from != null) from[0] = p.getSocketAddress();
        return new String(p.getData(), 0, p.getLength(), StandardCharsets.US_ASCII);
    }

    private static void until(String what, long ms, BooleanSupplier done) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (!done.getAsBoolean()) {
            if (System.currentTimeMillis() > end) fail("not within " + ms + " ms: " + what);
            Thread.sleep(10);
        }
    }

    /** One datagram each way, the link up; returns the relay's socket for pc as the phone sees it. */
    private static SocketAddress bothWays(DatagramSocket pc, DatagramSocket phone, PhoneRelay relay, String tag) throws Exception {
        send(pc, "pc " + tag, relay.address());
        SocketAddress[] back = new SocketAddress[1];
        assertEquals("pc " + tag, receive(phone, PASS_MS, back), "DRAUPNE Link -> phone (" + tag + ")");
        send(phone, "phone " + tag, back[0]);
        SocketAddress[] from = new SocketAddress[1];
        assertEquals("phone " + tag, receive(pc, PASS_MS, from), "phone -> DRAUPNE Link (" + tag + ")");
        assertEquals(relay.address(), from[0], "from the phone's address as DRAUPNE Link knows it");
        return back[0];
    }

    @Test
    void aCutSilencesBothWaysAndRestoreGivesTheLinkBack() throws Exception {
        try (DatagramSocket phone = new DatagramSocket(0, InetAddress.getLoopbackAddress());
             PhoneRelay relay = new PhoneRelay(InetAddress.getByName("127.0.0.104"), new InetSocketAddress(InetAddress.getLoopbackAddress(), phone.getLocalPort()));
             DatagramSocket pc = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            assertFalse(relay.isCut(), "up from the start");
            SocketAddress back = bothWays(pc, phone, relay, "before");

            relay.cut();
            assertTrue(relay.isCut());
            send(pc, "pc lost", relay.address());
            send(phone, "phone lost", back);
            relay.sendToPc("video lost".getBytes(StandardCharsets.US_ASCII), pc.getLocalSocketAddress()); // the lab's own video too
            until("the relay to have read and dropped all three", PASS_MS, () -> relay.dropped() == 3);
            assertNull(receive(phone, QUIET_MS, null), "the phone hears nothing from DRAUPNE Link");
            assertNull(receive(pc, QUIET_MS, null), "DRAUPNE Link hears nothing from the phone, nor its video");
            assertTrue(relay.isCut(), "held: no end of its own");

            relay.restore();
            assertFalse(relay.isCut());
            // what was sent during the cut is lost, not handed over now: the first to come is the new one
            assertEquals(back, bothWays(pc, phone, relay, "after"), "the same relay socket as before: nothing was closed");
            assertEquals(3, relay.dropped(), "nothing more dropped once restored");
        }
    }

    @Test
    void cutForEndsByItself() throws Exception {
        try (DatagramSocket phone = new DatagramSocket(0, InetAddress.getLoopbackAddress());
             PhoneRelay relay = new PhoneRelay(InetAddress.getByName("127.0.0.104"), new InetSocketAddress(InetAddress.getLoopbackAddress(), phone.getLocalPort()));
             DatagramSocket pc = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            SocketAddress back = bothWays(pc, phone, relay, "before");

            long t0 = System.nanoTime();
            relay.cutFor(1000);
            assertTrue(relay.isCut());
            send(pc, "pc lost", relay.address());
            send(phone, "phone lost", back);
            until("the relay to have read and dropped both", PASS_MS, () -> relay.dropped() == 2);
            assertNull(receive(phone, QUIET_MS, null), "the phone hears nothing during the cut");
            assertNull(receive(pc, QUIET_MS, null), "DRAUPNE Link hears nothing during the cut");

            until("the cut to end by itself", 5000, () -> !relay.isCut());
            long ms = (System.nanoTime() - t0) / 1_000_000;
            assertTrue(ms >= 1000, "not before its time: " + ms + " ms");
            bothWays(pc, phone, relay, "after"); // no restore() called
            assertEquals(2, relay.dropped());
        }
    }

    @Test
    void theLastCallWins() throws Exception {
        try (DatagramSocket phone = new DatagramSocket(0, InetAddress.getLoopbackAddress());
             PhoneRelay relay = new PhoneRelay(InetAddress.getByName("127.0.0.104"), new InetSocketAddress(InetAddress.getLoopbackAddress(), phone.getLocalPort()))) {
            relay.cutFor(60_000);
            assertTrue(relay.isCut());
            relay.restore();
            assertFalse(relay.isCut(), "restore ends a cutFor early");

            relay.cutFor(50);
            relay.cut();
            Thread.sleep(200);
            assertTrue(relay.isCut(), "a cut() after a cutFor() holds until restore");
            relay.restore();
            assertFalse(relay.isCut());

            relay.cutFor(0);
            assertFalse(relay.isCut(), "0 ms: no cut");
            assertThrows(IllegalArgumentException.class, () -> relay.cutFor(-1));
        }
    }

    /** The lab's side: no drone, no link to cut - a scene's wrong index is said, not ignored (LabForBench throws). */
    @Test
    void aLabWithoutDronesHasNoLinkToCut() {
        SitlLab lab = new SitlLab(SitlLabSettings.defaults(), dir, dir.resolve("virtual-fleet.txt"));
        assertFalse(lab.cutLink(0, true));
        assertFalse(lab.cutLink(0, false));
        assertFalse(lab.linkCut(0));
        assertEquals(0, lab.cutAll(true), "the PC gone: no drone touched");
        assertEquals(0, lab.cutAll(false));
    }
}
