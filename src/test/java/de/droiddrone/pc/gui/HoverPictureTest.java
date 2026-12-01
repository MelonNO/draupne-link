package de.droiddrone.pc.gui;

import de.droiddrone.common.FleetProtocol;
import de.droiddrone.common.OverwatchProtocol;
import de.droiddrone.common.PacketIds;
import de.droiddrone.common.SleepSnapshot;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.NameService;
import de.droiddrone.pc.NameServiceAccess;
import de.droiddrone.pc.Names;
import de.droiddrone.pc.NetBudget;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.SnapshotStore;
import de.droiddrone.pc.setup.Tailscale;
import de.droiddrone.testing.Ports;
import de.droiddrone.testing.Waits;
import org.junit.jupiter.api.Test;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25 (test day, AG-POWER): the lab's finding, end to end over the name service's port - a drone in deep
 * sleep, checking in every minute, sends its camera picture at a check-in (the hover shows it); at its next check-in it
 * is put to STANDBY. Its hover (Q-1: a resting drone is not woken, its stored picture shown) must still show that
 * picture, not NO PICTURE YET - also when its standby name reply says the phone's own place, kilometres from its drone's
 * GPS (the lab). The picture goes when it really belongs elsewhere: its drone's GPS far off, or a new sleep.
 */
class HoverPictureTest {
    private static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    private static final String NAME = "MobileAlpha";
    /** The SITL drone's post, and the launch point where the lab's phone (an emulator) stands, 3 km apart. */
    private static final double DRONE_LAT = 60.95, DRONE_LON = 11.40, PHONE_LAT = 60.923, PHONE_LON = 11.40;
    private final List<String> log = new CopyOnWriteArrayList<>();

    private static byte[] head(int intervalMin, int flags) {
        return new byte[]{PacketIds.SLEEP_HELLO, 80, 0, (byte) intervalMin, 0x0F, (byte) 0xA0, (byte) flags, 0};
    }

    /** A deep sleep check-in (every minute) as the phone sends it: its drone's GPS place, and the picture it has. */
    private static byte[] checkIn(String key, byte[] block) {
        return FleetProtocol.hello(head(1, 0), new FleetProtocol.Status(80, false, 3, 1, 9, 251, 2, 1, 0),
                new FleetProtocol.Where(NAME, 1, DRONE_LAT, DRONE_LON, 70), null, block, key);
    }

    /** A sleep notice of a mode change's countdown (Udp.sendSleepNotice): no picture block, ever. */
    private static byte[] notice(String key, int mode, int intervalMin) {
        FleetProtocol.Notice n = new FleetProtocol.Notice(Double.NaN, FleetProtocol.Notice.HEADING_NONE, -1, -1, mode == 1 ? 0 : intervalMin * 60);
        return FleetProtocol.hello(head(intervalMin, OverwatchProtocol.HELLO_NOTICE), new FleetProtocol.Status(80, false, 3, 1, 9, 251, mode, intervalMin, 0),
                new FleetProtocol.Where(NAME, 1, DRONE_LAT, DRONE_LON, 75), n, key);
    }

    private static byte[] jpeg() {
        byte[] b = new byte[3000];
        new Random(4).nextBytes(b);
        b[0] = (byte) 0xFF;
        b[1] = (byte) 0xD8;
        b[b.length - 2] = (byte) 0xFF;
        b[b.length - 1] = (byte) 0xD9;
        return b;
    }

    /** Sends d until a packet of this type comes back (within ms); whether one came. */
    private static boolean sendUntil(DatagramSocket phone, byte[] d, int port, byte type, long ms) throws Exception {
        DatagramPacket in = new DatagramPacket(new byte[2048], 2048);
        phone.setSoTimeout(200);
        long end = System.currentTimeMillis() + ms, nextSend = 0;
        while (System.currentTimeMillis() < end) {
            if (System.currentTimeMillis() >= nextSend) {
                phone.send(new DatagramPacket(d, d.length, LOOP, port));
                nextSend = System.currentTimeMillis() + 600;
            }
            try {
                in.setLength(2048);
                phone.receive(in);
                if (in.getData()[0] == type) return true;
            } catch (SocketTimeoutException ignored) {
            }
        }
        return false;
    }

    @Test
    void aDroneInDeepSleepPutToStandbyKeepsItsPictureOnTheHover() throws Exception {
        int port = Ports.free();
        PcConfig config = PcConfig.defaults();
        String key = config.getKey();
        // not signed in: its scan asks nobody (rule 12 - loopback only); the link port's check-ins are answered all the same
        Tailscale.Status status = new Tailscale.Status(true, false, "NeedsLogin", "", "", "this-pc", List.of());
        Names names = new Names(config, m -> { });
        NameService service = new NameService(config, names, () -> status, port, true, m -> { }, log::add);
        NameServiceAccess.noVirtualFleet(service);
        // as MainWindow.onSleepCheck files a check-in: listed and placed by its Where block, in the mode its status says
        service.setSleepHandler((ip, d) -> {
            FleetProtocol.Where w = FleetProtocol.Where.read(d, 8 + FleetProtocol.STATUS_BYTES, d.length, key);
            FleetProtocol.Status st = FleetProtocol.Status.read(d, 8, d.length);
            service.heardAsleep(ip, w, st != null && st.mode >= 0 ? st.mode : 2);
            return false;
        });
        SnapshotStore store = new SnapshotStore(config::getKey, names, System::currentTimeMillis, MonoClock::ms, () -> false, new NetBudget());
        service.setSnapshots(store);
        service.start();
        try (DatagramSocket phone = new DatagramSocket(0, LOOP)) {
            String ip = LOOP.getHostAddress();
            byte[] picture = jpeg();
            assertTrue(sendUntil(phone, checkIn(key, SleepSnapshot.block(77, 2, picture.length)), port, SleepSnapshot.GET, 4000),
                    "deep sleep's check-in with a picture: asked for");
            for (byte[] p : SleepSnapshot.pieces(77, picture)) phone.send(new DatagramPacket(p, p.length, LOOP, port));
            Waits.until(() -> store.latest(NAME) != null, 3000);
            SnapshotStore.Snapshot shown = MainWindow.hoverPicture(store, NAME, service.dronePositions());
            assertNotNull(shown, "the hover shows it");
            assertEquals("JUST NOW", DroneViewWindow.ageText(System.currentTimeMillis() - shown.takenAtWall()));

            // its next check-in: FLEET's STANDBY taken - the phone wakes to standby and sends its three notices
            byte[] standby = notice(key, 1, 0);
            for (int i = 0; i < 3; i++) phone.send(new DatagramPacket(standby, standby.length, LOOP, port));
            Waits.until(() -> service.saidMode(ip) == 1, 3000);
            assertEquals(1, service.saidMode(ip), "its notices heard: STANDBY");
            assertTrue(DroneViewWindow.restingMode(service.saidMode(ip)), "Q-1: resting - the hover asks for no video");
            assertNotNull(MainWindow.hoverPicture(store, NAME, service.dronePositions()), "STANDBY: its picture, not NO PICTURE YET");

            // a standby name reply: its FC's fix older than 10 s, so the phone's own place - the lab's launch point
            List<NameService.DronePosition> phonePlace = List.of(new NameService.DronePosition(NAME,
                    new Names.Position(false, PHONE_LAT, PHONE_LON, 4, Boolean.FALSE, false, "", 1), System.currentTimeMillis()));
            assertEquals(77, MainWindow.hoverPicture(store, NAME, phonePlace).id(), "the phone's own GPS says nothing of where the drone is");
            List<NameService.DronePosition> flownAway = List.of(new NameService.DronePosition(NAME,
                    new Names.Position(true, PHONE_LAT, PHONE_LON, 0, Boolean.FALSE, false, "", 0), System.currentTimeMillis()));
            assertNull(MainWindow.hoverPicture(store, NAME, flownAway), "its drone's GPS 3 km off: elsewhere now (G9)");

            // a new deep sleep: its notice says no picture - the phone drops its own as the sleep begins, so does the PC
            byte[] deep = notice(key, 2, 1);
            for (int i = 0; i < 3; i++) phone.send(new DatagramPacket(deep, deep.length, LOOP, port));
            Waits.until(() -> service.saidMode(ip) == 2, 3000);
            Waits.until(() -> store.latest(NAME) == null, 2000);
            assertNull(MainWindow.hoverPicture(store, NAME, service.dronePositions()), "a new sleep: NO PICTURE YET until its own comes");
        } finally {
            service.stop();
        }
    }
}
