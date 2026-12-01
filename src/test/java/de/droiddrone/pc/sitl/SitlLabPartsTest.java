package de.droiddrone.pc.sitl;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** The SITL lab's settings and its phone relay, without SITL or an emulator. */
class SitlLabPartsTest {
    @TempDir
    Path dir;

    /**
     * F-215 (2026-11-26): SITL's own radio, the mode switch up - one channel set, every other 0 (SITL leaves those as
     * they are: the throttle at the bottom, ARM off).
     */
    @Test
    void sitlsOwnRadioSetsOneChannelOnly() {
        byte[] p = ArduSitl.ownRadioPacket(6, 2000);
        assertEquals(32, p.length, "16 channels, uint16");
        for (int c = 0; c < 16; c++) {
            int v = (p[2 * c] & 0xff) | (p[2 * c + 1] & 0xff) << 8;
            assertEquals(c == 5 ? 2000 : 0, v, "channel " + (c + 1));
        }
        assertThrows(IllegalArgumentException.class, () -> ArduSitl.ownRadioPacket(17, 2000));
        assertThrows(IllegalArgumentException.class, () -> ArduSitl.ownRadioPacket(6, 0));
    }

    /**
     * 2026-12-01 (lab): the PC's end of a phone's FC cable and camera is a fresh port each lab, the phone's end the fixed
     * one as before - a crashed lab's emulator, its adb reverse still to the old fixed PC port, finds nobody there. Stand-ins
     * only: an FC that is a socket of this test.
     */
    @Test
    void theCableAndCameraTakeAFreshPcPortThePhonesPortStays() throws Exception {
        int instance = 60;
        try (java.net.ServerSocket fc = new java.net.ServerSocket(0, 5, InetAddress.getLoopbackAddress());
             FcProxy a = new FcProxy(fc.getLocalPort(), 0);
             FcProxy b = new FcProxy(fc.getLocalPort(), 0);
             SitlCamera cam = SitlCamera.still("t", 0)) {
            assertTrue(a.port() > 0 && b.port() > 0);
            assertNotEquals(a.port(), b.port(), "a cable of its own each time");
            assertNotEquals(FcProxy.port(instance), a.port(), "never the fixed port a leftover's adb reverse still leads to");
            assertNotEquals(SitlCamera.port(instance), cam.port());
            assertEquals(List.of(List.of("shell", "setprop debug.draupne.fc tcp:6366"), List.of("reverse", "tcp:6366", "tcp:" + a.port())),
                    SitlLab.wiring("debug.draupne.fc", FcProxy.port(instance), a.port()), "the phone's port kept; adb reverse to the PC's fresh one");
            assertEquals(List.of(List.of("shell", "setprop debug.draupne.cam tcp:6368"), List.of("reverse", "tcp:6368", "tcp:" + cam.port())),
                    SitlLab.wiring("debug.draupne.cam", SitlCamera.port(instance), cam.port()));
        }
    }

    @Test
    void theRepoExampleReadsAsTheDefaults() throws Exception {
        SitlLabSettings s = SitlLabSettings.read(Path.of("sitl-lab.settings"), Map.of());
        assertEquals(SitlLabSettings.defaults(), s, "the example file says what the code assumes");
    }

    @Test
    void thePcsFileAndTheScriptsSwitches() throws Exception {
        Path f = dir.resolve("lab.settings");
        Files.writeString(f, "# a stronger PC\nphones = 6   # six emulators\nfleetOnly=10\nemulatorMemoryMb = 4096\nemulatorCores=4\n"
                + "emulatorWindows = true\nlat = 59,91\nlon = 10.72\nalt =\n");
        SitlLabSettings s = SitlLabSettings.read(f, Map.of());
        assertEquals("6", s.phones());
        assertEquals(10, s.fleetOnly());
        assertEquals(4096, s.emulatorMemoryMb());
        assertEquals(4, s.emulatorCores());
        assertTrue(s.emulatorWindows());
        assertEquals(59.91, s.lat(), 1e-9, "a decimal comma taken");
        assertTrue(Double.isNaN(s.alt()), "empty: looked up");
        assertEquals(6, s.phoneCount(1000, 4), "a number is a number, whatever the PC has");

        SitlLabSettings o = SitlLabSettings.read(f, Map.of("phones", "0", "fleetOnly", "3", "emulatorWindows", "false"));
        assertEquals(0, o.phoneCount(64_000, 32));
        assertEquals(3, o.fleetOnly());
        assertFalse(o.emulatorWindows());
        assertEquals(4096, o.emulatorMemoryMb(), "what the switches leave out stays the file's");

        assertEquals(SitlLabSettings.MAX_PHONES, SitlLabSettings.read(f, Map.of("phones", "99")).phoneCount(0, 1));
        assertThrows(IllegalArgumentException.class, () -> SitlLabSettings.read(f, Map.of("fleetOnly", "many")));
    }

    /** 2026-11-24: the lab round Rena airport - place as MGRS, posts facing the roads in. */
    @Test
    void placeAsMgrsAndPostsFacingTheirPoints() throws Exception {
        Path f = dir.resolve("lab.settings");
        Files.writeString(f, "lat = 1\nlon = 2\nplace = 32V PN 27617 85810\n"
                + "posts = 61.190564, 11.357744 > 61.192181, 11.352544; 32V PN 27617 85810 > 61.195774, 11.373773\n");
        SitlLabSettings s = SitlLabSettings.read(f, Map.of());
        assertEquals(61.1859, s.lat(), 1e-3, "place goes over lat and lon");
        assertEquals(11.3738, s.lon(), 1e-3);
        assertEquals(2, s.posts().size());
        assertEquals(61.190564, s.posts().get(0).lat(), 1e-9);
        assertEquals(302.8, s.posts().get(0).headingDeg(), 0.5, "the first faces northwest, at the junction");
        assertEquals(0, s.posts().get(1).headingDeg() > 180 ? s.posts().get(1).headingDeg() - 360 : s.posts().get(1).headingDeg(), 0.5,
                "the second (an MGRS post) faces north");
        Files.writeString(f, "posts = 61.19, 11.35\n");
        assertThrows(java.io.IOException.class, () -> SitlLabSettings.read(f, Map.of()), "a post without > LOOK AT is said, not guessed");
    }

    /** 2026-11-24: the emulator's netsimd on 127.0.0.1:6402 cut instance 64's phone off its drone - such instances are skipped. */
    @Test
    void sitlInstancesSkipTheEmulatorsPortAndAnyTakenOne() throws Exception {
        assertFalse(SitlLab.portsFree(64), "64's block has 6402, netsimd's");
        assertFalse(SitlLab.instances(10).contains(64));
        // a port held here by something else: its instance skipped too
        int n = SitlLab.instances(1).get(0);
        try (java.net.ServerSocket held = new java.net.ServerSocket(5765 + 10 * n, 1, java.net.InetAddress.getLoopbackAddress())) {
            assertFalse(SitlLab.portsFree(n));
            assertNotEquals(n, SitlLab.instances(1).get(0));
        }
    }

    @Test
    void autoFitsTheMemoryFreeAndTheCores() {
        SitlLabSettings s = SitlLabSettings.defaults(); // 2048 MB each, 1024 MB more, 3072 kept free
        assertEquals(2, s.phoneCount(12_000, 16), "this laptop: 12 GB free (3 GB each, 3 GB kept), 16 cores");
        assertEquals(10, s.phoneCount(64_000, 64), "a big PC: the most there is");
        assertEquals(3, s.phoneCount(64_000, 16), "memory enough, cores not");
        assertEquals(1, s.phoneCount(2_000, 4), "at least one");
    }

    /**
     * 2026-11-30, item 4 (ardu-setup-calibrate): ArduPilot armed for 0.4 s, between two of its once-a-second heartbeats -
     * the bench said "never armed". Its own "Arming motors" / "Disarming motors" on the console count too, in their order.
     */
    @Test
    void aShortArmIsSeenByArduPilotsOwnTexts() {
        assertEquals(Boolean.TRUE, SitlOnUsb.armText("Arming motors"));
        assertEquals(Boolean.FALSE, SitlOnUsb.armText(" Disarming motors "));
        assertNull(SitlOnUsb.armText("PreArm: 3D Accel calibration needed"));
        assertNull(SitlOnUsb.armText("Arming checks disabled"));
        assertNull(SitlOnUsb.armText(null));
        // the lab's run: no heartbeat saw it, its texts did
        List<SitlOnUsb.ArmEvent> texts = List.of(new SitlOnUsb.ArmEvent(1000, true, "text"), new SitlOnUsb.ArmEvent(1400, false, "text"));
        assertArrayEquals(new boolean[]{true, true}, SitlOnUsb.armedThenDisarmed(texts));
        // a long arm: the heartbeat's change and the texts, as they came
        List<SitlOnUsb.ArmEvent> both = List.of(new SitlOnUsb.ArmEvent(1000, true, "text"), new SitlOnUsb.ArmEvent(1300, true, "heartbeat"),
                new SitlOnUsb.ArmEvent(2300, false, "text"), new SitlOnUsb.ArmEvent(2400, false, "heartbeat"));
        assertArrayEquals(new boolean[]{true, true}, SitlOnUsb.armedThenDisarmed(both));
        assertArrayEquals(new boolean[]{true, false}, SitlOnUsb.armedThenDisarmed(List.of(new SitlOnUsb.ArmEvent(1000, true, "text"))),
                "armed, never disarmed");
        assertArrayEquals(new boolean[]{false, false}, SitlOnUsb.armedThenDisarmed(List.of(new SitlOnUsb.ArmEvent(900, false, "heartbeat"))),
                "a disarm before any arm is no \"disarmed after\"");
        assertArrayEquals(new boolean[]{false, false}, SitlOnUsb.armedThenDisarmed(List.of()), "never armed");
    }

    /** Each DRAUPNE Link socket gets the phone's answers on itself; the phone sees one socket of the relay for each. */
    @Test
    void theRelayKeepsThePcsSocketsApart() throws Exception {
        try (DatagramSocket phone = new DatagramSocket(0, InetAddress.getLoopbackAddress());
             PhoneRelay relay = new PhoneRelay(InetAddress.getByName("127.0.0.103"), new InetSocketAddress(InetAddress.getLoopbackAddress(), phone.getLocalPort()));
             DatagramSocket link = new DatagramSocket(0, InetAddress.getLoopbackAddress());
             DatagramSocket names = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            phone.setSoTimeout(2000);
            link.setSoTimeout(2000);
            names.setSoTimeout(2000);
            assertEquals("127.0.0.103", relay.address().getAddress().getHostAddress());
            Set<Integer> seen = new HashSet<>();
            for (int round = 0; round < 2; round++) {
                for (DatagramSocket pc : new DatagramSocket[]{link, names}) {
                    byte[] ask = {(byte) pc.getLocalPort(), (byte) round};
                    pc.send(new DatagramPacket(ask, ask.length, relay.address()));
                    DatagramPacket got = new DatagramPacket(new byte[16], 16);
                    phone.receive(got);
                    seen.add(got.getPort());
                    phone.send(new DatagramPacket(new byte[]{got.getData()[0], got.getData()[1], 42}, 3, got.getSocketAddress())); // answered to its sender
                }
                for (DatagramSocket pc : new DatagramSocket[]{link, names}) {
                    DatagramPacket back = new DatagramPacket(new byte[16], 16);
                    pc.receive(back);
                    assertEquals((byte) pc.getLocalPort(), back.getData()[0], "the answer on the socket that asked");
                    assertEquals(relay.address(), back.getSocketAddress(), "from the phone's address as DRAUPNE Link knows it");
                }
            }
            assertEquals(2, seen.size(), "one relay socket per PC socket, the same each time");
        }
    }
}
