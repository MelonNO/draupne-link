package de.droiddrone.pc.fleet;

import de.droiddrone.common.SleepSnapshot;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.NameService;
import de.droiddrone.pc.NameServiceAccess;
import de.droiddrone.pc.Names;
import de.droiddrone.pc.NetBudget;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.SnapshotStore;
import de.droiddrone.pc.setup.Tailscale;
import de.droiddrone.testing.Ports;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static de.droiddrone.testing.Waits.waitFor;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-26 Q-99 demo: a sleeping virtual drone answers the PC's ask for its camera picture as the phone does
 * (SleepSnapshot): its check-in says which picture it has, a GET gets that JPEG of its scene in the phone's pieces, and
 * the PC's reader (SnapshotStore, behind the name service's port) has it for the map's hover. A new sleep takes a new
 * one; an ask for the one before is not answered. Loopback only, ephemeral ports.
 */
class VirtualDroneSnapshotTest {
    private static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    private static final String NAME = "MobileZulu";
    private final List<String> log = new CopyOnWriteArrayList<>();
    private VirtualDrone drone;
    private DatagramSocket pc;
    private NameService service;

    @AfterEach
    void tearDown() {
        if (service != null) service.stop();
        if (drone != null) drone.stop();
        if (pc != null) pc.close();
    }

    private void start(String key) throws Exception {
        drone = new VirtualDrone(0, NAME, key, LOOP, Fleet.DEFAULT_LAT, Fleet.DEFAULT_LON, 0, new FlightModel.Setup(), log::add);
        drone.start(0);
    }

    /** The first packet starting with this code, within ms; null none. Pieces on the way are handed to the store. */
    private byte[] receive(byte code, long ms, SnapshotStore store) throws Exception {
        long end = System.currentTimeMillis() + ms;
        byte[] buf = new byte[2048];
        while (System.currentTimeMillis() < end) {
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            try {
                pc.receive(p);
            } catch (SocketTimeoutException e) {
                continue;
            }
            if (store != null && SleepSnapshot.isPiece(buf, p.getLength())) store.onPiece(p.getAddress().getHostAddress(), buf, p.getLength());
            if (p.getLength() > 0 && buf[0] == code) return java.util.Arrays.copyOf(buf, p.getLength());
        }
        return null;
    }

    /** As the PC asks: the check-in's GET to the drone, its pieces into the store; how many came. */
    private int ask(SnapshotStore store, byte[] hello) throws Exception {
        SnapshotStore.Reply r = store.onHello(LOOP.getHostAddress(), hello);
        assertNotNull(r.get(), "the PC asks for the picture it hasn't");
        assertTrue(r.holdSleepOn(), "and holds its \"sleep on\" for the pieces");
        pc.send(new DatagramPacket(r.get(), r.get().length, LOOP, drone.port()));
        int pieces = 0;
        long end = System.currentTimeMillis() + 3000;
        byte[] buf = new byte[2048];
        while (System.currentTimeMillis() < end && store.latest(NAME) == null) {
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            try {
                pc.receive(p);
            } catch (SocketTimeoutException e) {
                continue;
            }
            if (!SleepSnapshot.isPiece(buf, p.getLength())) continue;
            assertTrue(p.getLength() <= 1100, "a piece fits the link's datagrams");
            pieces++;
            store.onPiece(p.getAddress().getHostAddress(), buf, p.getLength());
        }
        return pieces;
    }

    private static boolean notBlank(BufferedImage img) {
        Set<Integer> colours = new HashSet<>();
        for (int y = 0; y < img.getHeight(); y += 9) for (int x = 0; x < img.getWidth(); x += 9) colours.add(img.getRGB(x, y));
        return colours.size() > 8;
    }

    @Test
    void aSleepingDroneSendsAPictureOfItsSceneInThePhonesPieces() throws Exception {
        PcConfig config = PcConfig.defaults();
        String key = config.getKey();
        start(key);
        pc = new DatagramSocket(0, LOOP);
        pc.setSoTimeout(200);
        drone.placeInMode(new InetSocketAddress(LOOP, pc.getLocalPort()), VirtualDrone.DEEP_SLEEP, 1, 0, 0, 0);
        byte[] hello = receive(ControlLink.SLEEP_HELLO, 6000, null);
        assertNotNull(hello, "its first check-in (DEMO's drones: within a second of the sleep)");
        SleepSnapshot.Said said = SleepSnapshot.read(hello, hello.length, key);
        assertNotNull(said, "the check-in says which picture it has: " + log);
        assertEquals(NAME, said.name);
        assertTrue(said.size > 0 && said.size <= SleepSnapshot.MAX_BYTES, "the phone's size: " + said.size);
        assertNull(SleepSnapshot.read(hello, hello.length, "another key"), "only with this PC's key");

        SnapshotStore store = new SnapshotStore(() -> key, null, System::currentTimeMillis, MonoClock::ms, () -> false, new NetBudget());
        int pieces = ask(store, hello);
        SnapshotStore.Snapshot s = store.latest(NAME);
        assertNotNull(s, "the PC's store has it: " + log);
        assertEquals(said.id, s.id());
        assertEquals((said.size + SleepSnapshot.PIECE_BYTES - 1) / SleepSnapshot.PIECE_BYTES, pieces, "each piece once");
        BufferedImage img = s.image();
        assertNotNull(img, "a JPEG the PC decodes");
        assertEquals(VirtualDrone.SNAPSHOT_W, img.getWidth());
        assertEquals(VirtualDrone.SNAPSHOT_H, img.getHeight());
        assertTrue(notBlank(img), "its scene, not a blank picture");

        // the next hello comes at once; the PC has it now - nothing more is asked
        byte[] next = receive(ControlLink.SLEEP_HELLO, 2500, store);
        assertNotNull(next, "the hello after the pieces");
        SleepSnapshot.Said again = SleepSnapshot.read(next, next.length, key);
        assertNotNull(again);
        assertEquals(said.id, again.id, "the same picture");
        assertNull(store.onHello(LOOP.getHostAddress(), next).get(), "not asked again");
    }

    @Test
    void aNewSleepTakesANewPictureAndAnAskForTheOneBeforeIsNotAnswered() throws Exception {
        PcConfig config = PcConfig.defaults();
        String key = config.getKey();
        start(key);
        pc = new DatagramSocket(0, LOOP);
        pc.setSoTimeout(200);
        InetSocketAddress at = new InetSocketAddress(LOOP, pc.getLocalPort());
        drone.placeInMode(at, VirtualDrone.DEEP_SLEEP, 1, 0, 0, 0);
        byte[] first = receive(ControlLink.SLEEP_HELLO, 6000, null);
        assertNotNull(first);
        long firstId = SleepSnapshot.read(first, first.length, key).id;
        drone.requestMode(VirtualDrone.NORMAL, 0, "the test");
        waitFor(() -> !drone.asleep() && drone.mode() == VirtualDrone.NORMAL, 3000, "awake", log);
        Thread.sleep(5); // another millisecond: another id
        drone.placeInMode(at, VirtualDrone.OVERWATCH, 1, 2, 0, 0x5eed0003);
        byte[] second = receive(ControlLink.SLEEP_HELLO, 6000, null);
        assertNotNull(second, "overwatch's check-in");
        SleepSnapshot.Said said = SleepSnapshot.read(second, second.length, key);
        assertNotNull(said, "overwatch says its picture too");
        assertNotEquals(firstId, said.id, "a new sleep: a new picture");
        byte[] old = SleepSnapshot.get(key, firstId);
        pc.send(new DatagramPacket(old, old.length, LOOP, drone.port()));
        assertNull(receive(SleepSnapshot.PIECE, 700, null), "the picture before is not sent");
    }

    /** End to end over the name service's port: the check-in asked, the pieces in, then "sleep on" - the window closes. */
    @Test
    void thePcsNameServiceGetsItForTheHover() throws Exception {
        int port = Ports.free();
        PcConfig config = PcConfig.defaults();
        String key = config.getKey();
        Tailscale.Status status = new Tailscale.Status(true, false, "NeedsLogin", "", "", "this-pc", List.of()); // asks nobody
        Names names = new Names(config, m -> { });
        service = new NameService(config, names, () -> status, port, true, m -> { }, log::add);
        NameServiceAccess.noVirtualFleet(service);
        service.setSleepHandler((ip, d) -> false); // "sleep on"
        SnapshotStore store = new SnapshotStore(config::getKey, names, System::currentTimeMillis, MonoClock::ms, () -> false, new NetBudget());
        service.setSnapshots(store);
        service.start();
        start(key);
        drone.placeInMode(new InetSocketAddress(LOOP, port), VirtualDrone.DEEP_SLEEP, 1, 0, 0, 0);
        waitFor(() -> store.latest(NAME) != null, 8000, "the hover's picture", log);
        assertEquals(VirtualDrone.SNAPSHOT_W, store.latest(NAME).image().getWidth());
        waitFor(() -> log.stream().anyMatch(l -> l.contains("the PC says sleep on")), 5000, "the PC's answer once it has it", log);
        assertTrue(log.stream().anyMatch(l -> l.contains("snapshot: ") && l.contains("bytes to 127.")), String.join("\n", log));
    }
}
