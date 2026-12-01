package de.droiddrone.pc.sitl;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The SITL lab's "USB cable" (2026-11-24: one SITL drone kept a half-open adb connection as its client and its phone
 * never heard it again): SITL sees one connection, the lab's, however often the phone plugs in again.
 */
class FcProxyTest {

    private static String read(InputStream in, int n) throws Exception {
        byte[] b = new byte[n];
        int got = 0;
        while (got < n) {
            int r = in.read(b, got, n - got);
            if (r < 0) break;
            got += r;
        }
        return new String(b, 0, got);
    }

    @Test
    void thePhonePlugsInAgainAndTheFcSeesOneConnection() throws Exception {
        try (ServerSocket sitl = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            AtomicInteger accepted = new AtomicInteger();
            Socket[] fcSide = new Socket[1];
            Thread t = new Thread(() -> {
                try {
                    while (true) {
                        Socket s = sitl.accept();
                        accepted.incrementAndGet();
                        fcSide[0] = s;
                    }
                } catch (Exception ignored) {
                    // closed
                }
            });
            t.setDaemon(true);
            t.start();
            try (FcProxy proxy = new FcProxy(sitl.getLocalPort(), 0)) {
                Socket first = new Socket(InetAddress.getLoopbackAddress(), proxy.port());
                first.setSoTimeout(3000);
                first.getOutputStream().write("hb1".getBytes());
                long end = System.currentTimeMillis() + 3000;
                while (fcSide[0] == null && System.currentTimeMillis() < end) Thread.sleep(20);
                assertNotNull(fcSide[0], "the lab connected to the FC");
                fcSide[0].setSoTimeout(3000);
                assertEquals("hb1", read(fcSide[0].getInputStream(), 3), "phone -> FC");
                fcSide[0].getOutputStream().write("att".getBytes());
                assertEquals("att", read(first.getInputStream(), 3), "FC -> phone");

                // the phone plugs in again (the old connection left half-open, as adb did)
                Socket second = new Socket(InetAddress.getLoopbackAddress(), proxy.port());
                second.setSoTimeout(3000);
                // 2026-11-25 (the whole suite, 6 at once): a fixed 200 ms was too short under load - the FC's bytes went to
                // the old connection. Waited for until the proxy has taken the new one
                end = System.currentTimeMillis() + 3000;
                while (proxy.phonePort() != second.getLocalPort() && System.currentTimeMillis() < end) Thread.sleep(10);
                assertEquals(second.getLocalPort(), proxy.phonePort(), "the proxy took the new connection");
                fcSide[0].getOutputStream().write("gps".getBytes());
                assertEquals("gps", read(second.getInputStream(), 3), "the newest connection gets the FC");
                second.getOutputStream().write("rc!".getBytes());
                assertEquals("rc!", read(fcSide[0].getInputStream(), 3));
                assertEquals(1, accepted.get(), "the FC saw one connection only: the lab's");
                assertEquals(-1, first.getInputStream().read(), "the old connection is closed");
                // 2026-12-01 (lab): one phone plugging in again is no fight
                assertEquals(1, proxy.takeovers());
                assertNull(proxy.fault(), "one take-over: no fault");
                first.close();
                second.close();
            }
        }
    }

    /** 2026-12-01 (lab): more than 3 take-overs within 10 s is two phones on one FC port; spread out it is not. */
    @Test
    void takeOversAreCountedOverTenSeconds() {
        FcProxy.Takeovers t = new FcProxy.Takeovers();
        assertFalse(t.add(0));
        assertFalse(t.add(3000));
        assertFalse(t.add(6000));
        assertTrue(t.add(9000), "the 4th within 10 s");
        assertEquals(4, t.total());

        FcProxy.Takeovers spread = new FcProxy.Takeovers();
        for (long at = 0; at <= 60_000; at += 3400) assertFalse(spread.add(at), "one every 3.4 s: 3 within any 10 s (at " + at + ")");

        // fin-lab's fight: the new phone cut within ms, the leftover back at once, every 2.12 s
        FcProxy.Takeovers fight = new FcProxy.Takeovers();
        boolean seen = false;
        long seenAt = -1;
        for (long at = 0; at < 10_000 && !seen; at += 2120) {
            seen = fight.add(at) || fight.add(at + 5);
            if (seen) seenAt = at;
        }
        assertTrue(seen && seenAt <= 4240, "seen within the fight's first ~4 s: " + seenAt);
    }

    /**
     * 2026-12-01 (lab): fin-lab's two phones on one cable, with stand-ins - a SITL stand-in, and phone connections taking
     * the cable from each other: the cable says the fault once, and keeps it.
     */
    @Test
    void twoPhonesTakingTheCableInTurnIsAFault() throws Exception {
        try (ServerSocket sitl = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            Thread t = new Thread(() -> {
                try {
                    while (true) sitl.accept();
                } catch (Exception ignored) {
                    // closed
                }
            });
            t.setDaemon(true);
            t.start();
            java.util.concurrent.atomic.AtomicLong now = new java.util.concurrent.atomic.AtomicLong();
            java.util.List<String> said = new java.util.concurrent.CopyOnWriteArrayList<>();
            java.util.List<Socket> phones = new java.util.ArrayList<>();
            try (FcProxy proxy = new FcProxy(sitl.getLocalPort(), 0, now::get).named("SITL 60")) {
                proxy.onFight(said::add);
                for (int i = 0; i < 6; i++) {
                    now.set(i * 1060L); // two phones, each back ~2.1 s after the other took it
                    Socket p = new Socket(InetAddress.getLoopbackAddress(), proxy.port());
                    phones.add(p);
                    long end = System.currentTimeMillis() + 3000;
                    while (proxy.phonePort() != p.getLocalPort() && System.currentTimeMillis() < end) Thread.sleep(10);
                    assertEquals(p.getLocalPort(), proxy.phonePort(), "the proxy took connection " + (i + 1));
                }
                assertEquals(5, proxy.takeovers());
                String fault = proxy.fault();
                assertNotNull(fault, "4 take-overs within 10 s: a fault");
                assertTrue(fault.startsWith("SITL 60: two phones on one FC port") && fault.contains("PC port " + proxy.port())
                        && fault.contains("5 take-overs so far"), fault);
                assertEquals(1, said.size(), "said once, loudly: " + said);
            } finally {
                for (Socket p : phones) p.close();
            }
        }
    }
}
