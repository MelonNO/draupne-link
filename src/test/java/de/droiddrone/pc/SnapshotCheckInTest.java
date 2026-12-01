package de.droiddrone.pc;

import de.droiddrone.common.SleepSnapshot;
import de.droiddrone.pc.setup.Tailscale;
import de.droiddrone.testing.Ports;
import org.junit.jupiter.api.Test;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25: a sleeping phone's camera picture over the three ways its check-ins reach this PC - the name service
 * (no link holds the port), a link (another phone's check-in), and a link's own sleeping phone. Each: the check-in
 * gets the GET and no "sleep on"; the pieces are taken; the next check-in gets "sleep on" as ever.
 */
class SnapshotCheckInTest {
    private static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    private final List<String> log = new CopyOnWriteArrayList<>();

    private SnapshotStore store(PcConfig config) {
        return new SnapshotStore(config::getKey, null, System::currentTimeMillis, MonoClock::ms, () -> false, new NetBudget());
    }

    /** Sends the check-in until something answers it (a service takes the port within a round); what came, by type. */
    private static List<Byte> checkIn(DatagramSocket phone, byte[] hello, int port, long waitMs) throws Exception {
        List<Byte> got = new ArrayList<>();
        DatagramPacket in = new DatagramPacket(new byte[2048], 2048);
        phone.setSoTimeout(200);
        long end = System.currentTimeMillis() + waitMs;
        long nextSend = 0;
        while (System.currentTimeMillis() < end) {
            if (got.isEmpty() && System.currentTimeMillis() >= nextSend) {
                phone.send(new DatagramPacket(hello, hello.length, LOOP, port));
                nextSend = System.currentTimeMillis() + 600;
            }
            try {
                in.setLength(2048);
                phone.receive(in);
                byte t = in.getData()[0];
                if (t == SleepSnapshot.GET || t == ControlLink.SLEEP_ANSWER) got.add(t);
                if (t == SleepSnapshot.GET) assertEquals(55L, SleepSnapshot.readGet(in.getData(), in.getLength(), "DD"));
                if (t == ControlLink.SLEEP_ANSWER) assertEquals(0, in.getData()[1], "sleep on");
            } catch (SocketTimeoutException ignored) {
            }
        }
        return got;
    }

    /** One round: GET and no answer, the pieces, then "sleep on"; the store has the picture by the phone's name. */
    private static void round(DatagramSocket phone, int port, SnapshotStore store) throws Exception {
        byte[] jpeg = SnapshotStoreTest.picture(9000, 9);
        byte[] hello = SnapshotStoreTest.hello("MobileAlpha", SleepSnapshot.block(55, 60, jpeg.length));
        assertEquals(List.of(SleepSnapshot.GET), checkIn(phone, hello, port, 3000), "the ask, and no 'sleep on' behind it");
        for (byte[] p : SleepSnapshot.pieces(55, jpeg)) phone.send(new DatagramPacket(p, p.length, LOOP, port));
        long end = System.currentTimeMillis() + 3000;
        while (store.latest("MobileAlpha") == null && System.currentTimeMillis() < end) Thread.sleep(20);
        SnapshotStore.Snapshot s = store.latest("MobileAlpha");
        assertNotNull(s, "the pieces taken");
        assertEquals(jpeg.length, s.bytes());
        assertEquals(List.of(ControlLink.SLEEP_ANSWER), checkIn(phone, hello, port, 1500), "had: 'sleep on' as ever");
    }

    @Test
    void theNameServiceAsksAndTakesThePieces() throws Exception {
        int port = Ports.free();
        PcConfig config = PcConfig.defaults();
        Tailscale.Status status = new Tailscale.Status(true, true, "Running", "", "127.0.0.2", "this-pc", List.of());
        Names names = new Names(config, m -> { });
        NameService service = new NameService(config, names, () -> status, port, true, m -> { }, log::add);
        service.setVirtualDrones(List::of);
        service.setSleepHandler((ip, d) -> false);
        SnapshotStore store = store(config);
        service.setSnapshots(store);
        service.start();
        try (DatagramSocket phone = new DatagramSocket(0, LOOP)) {
            round(phone, port, store);
        } finally {
            service.stop();
        }
    }

    @Test
    void aLinkAsksAnotherPhoneAndTakesThePieces() throws Exception {
        int pcPort = Ports.free();
        PcConfig config = PcConfig.defaults();
        try (DatagramSocket ownPhone = new DatagramSocket(0, LOOP); DatagramSocket other = new DatagramSocket(0, LOOP)) {
            ControlLink link = new ControlLink(config, LOOP, ownPhone.getLocalPort(), pcPort);
            SnapshotStore store = store(config);
            link.setForeignSleepHandler((address, hello) -> false);
            link.setSnapshots(store);
            link.start();
            try {
                round(other, pcPort, store);
            } finally {
                link.close();
            }
        }
    }

    @Test
    void aLinksOwnSleepingPhoneIsAskedToo() throws Exception {
        int pcPort = Ports.free();
        PcConfig config = PcConfig.defaults();
        try (DatagramSocket ownPhone = new DatagramSocket(0, LOOP)) {
            ControlLink link = new ControlLink(config, LOOP, ownPhone.getLocalPort(), pcPort);
            SnapshotStore store = store(config);
            link.setSnapshots(store);
            link.start();
            link.setDormant(true); // put to sleep from here: its check-ins are answered "sleep on"
            try {
                round(ownPhone, pcPort, store);
            } finally {
                link.close();
            }
        }
    }
}
