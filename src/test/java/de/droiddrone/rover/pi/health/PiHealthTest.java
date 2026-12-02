package de.droiddrone.rover.pi.health;

import de.droiddrone.pc.rover.park.RoverHealth;
import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.park.ParkHost;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The Pi's health from made-up system files and a made-up vcgencmd, into ROVER_STATE and the PC's line. */
class PiHealthTest {
    static Path fakeRoot(Path dir, String throttledFile) throws Exception {
        Files.createDirectories(dir.resolve("proc"));
        Files.writeString(dir.resolve("proc/loadavg"), "2.00 1.50 1.00 2/300 12345\n");
        Files.writeString(dir.resolve("proc/meminfo"), "MemTotal:        8245888 kB\nMemFree:  100 kB\nMemAvailable:    7340032 kB\n");
        Files.writeString(dir.resolve("proc/uptime"), "3600.55 12000.00\n");
        if (throttledFile != null) {
            Path f = dir.resolve("sys/firmware/get_throttled"); // the kernel's is .../soc:firmware/get_throttled
            Files.createDirectories(f.getParent());
            Files.writeString(f, throttledFile);
        }
        return dir;
    }

    @Test
    void vcgencmdsWordIsReadWhenTheKernelHasNoFile(@TempDir Path dir) throws Exception {
        List<List<String>> ran = new ArrayList<>();
        PiHealth h = new PiHealth((cmd, ms) -> {
            ran.add(cmd);
            return new CommandRunner.Result(0, "throttled=0x50005\n");
        }, fakeRoot(dir, null));
        RoverParkWire.Health r = h.readNow(dir);
        assertEquals(List.of(List.of("vcgencmd", "get_throttled")), ran);
        assertEquals(0x50005, r.throttled());
        assertTrue(r.underVoltageNow());
        assertTrue(r.throttledNow());
        assertEquals(7168, r.memFreeMb());
        assertEquals(3600, r.uptimeS());
        assertEquals(Math.round(200.0 / Runtime.getRuntime().availableProcessors()), r.loadPct());
        assertTrue(r.diskFreeMb() > 0, "the test folder's disk");
    }

    @Test
    void theKernelsFileComesFirstAndNoVcgencmdMeansUnknown(@TempDir Path dir) throws Exception {
        List<List<String>> ran = new ArrayList<>();
        PiHealth fromFile = new PiHealth((cmd, ms) -> {
            ran.add(cmd);
            return new CommandRunner.Result(0, "throttled=0x0");
        }, fakeRoot(dir, "50000\n"));
        fromFile.throttledFiles = List.of("sys/firmware/get_throttled");
        RoverParkWire.Health r = fromFile.readNow(dir);
        assertTrue(ran.isEmpty(), "no program when the file is there");
        assertEquals(0x50000, r.throttled());
        assertFalse(r.underVoltageNow(), "earlier, not now");
        PiHealth none = new PiHealth((cmd, ms) -> new CommandRunner.Result(-1, "did not start: no such program"), dir.resolve("nothing"));
        assertEquals(RoverParkWire.Health.THROTTLED_UNKNOWN, none.readNow(dir).throttled());
        assertFalse(none.readNow(dir).underVoltageNow());
    }

    @Test
    void readOnTheSlowThreadAtMostEveryFiveSecondsAndFilledFromTheLastReading(@TempDir Path dir) throws Exception {
        int[] runs = {0};
        PiHealth h = new PiHealth((cmd, ms) -> {
            runs[0]++;
            return new CommandRunner.Result(0, "throttled=0x1");
        }, fakeRoot(dir, null));
        ParkHost host = new ParkHost(dir);
        host.runSlowAtOnce = false;
        h.start(host);
        RoverWire.State s = new RoverWire.State();
        h.fill(s, 0);
        assertNull(s.extra(RoverParkWire.EXTRA_HEALTH), "nothing before the first reading");
        h.tick(10_000);
        assertEquals(0, runs[0], "not on the tick's thread");
        assertEquals(1, host.slowQueue.size(), "the reading waits for the slow thread");
        host.runSlow();
        assertEquals(1, runs[0]);
        h.tick(12_000);
        assertTrue(host.slowQueue.isEmpty(), "not again within 5 s");
        h.tick(15_000);
        assertEquals(1, host.slowQueue.size());
        h.fill(s, 15_000);
        RoverWire.State back = RoverWire.State.decode(s.encode(), 0, s.encode().length);
        RoverParkWire.Health got = RoverParkWire.Health.decode(back.extra(RoverParkWire.EXTRA_HEALTH));
        assertNotNull(got);
        assertTrue(got.underVoltageNow());
    }

    @Test
    void thePcsLineSaysWhatIsWrongFirst() {
        RoverWire.State s = new RoverWire.State();
        s.piTempC = 52;
        assertEquals("Pi 52°C", RoverHealth.line(s), "an older Pi: only the temperature");
        s.extras.put(RoverParkWire.EXTRA_HEALTH, new RoverParkWire.Health(0x50005, 11_500, 40, 7000, 3600).encode());
        s.extras.put(RoverParkWire.EXTRA_ROUTER, new RoverParkWire.Router(RoverParkWire.Router.READ_OK | RoverParkWire.Router.CONNECTED
                | RoverParkWire.Router.UNPROVEN, -61, -97, -11, 8, RoverParkWire.Router.NET_4G, "Telia", 3, 400, 800).encode());
        s.extras.put(RoverParkWire.EXTRA_VIDEO, new RoverParkWire.Video(RoverParkWire.Video.PATH_SMALL, 910, 40, 640, 360, 30, 1000, 22,
                0, 1480, 30).encode());
        assertEquals("PI UNDER-VOLTAGE · PI THROTTLED · Pi 52°C · disk 11 GB · mobile -97 dBm LTE 1.2 GB · video SMALL 640x360 0.9 Mbit/s",
                RoverHealth.line(s));
        s.piTempC = 78;
        s.extras.put(RoverParkWire.EXTRA_HEALTH, new RoverParkWire.Health(0, 500, 10, 7000, 3600).encode());
        s.extras.put(RoverParkWire.EXTRA_VIDEO, new RoverParkWire.Video(RoverParkWire.Video.PATH_CAMERA, 1500, RoverParkWire.Video.AGE_NONE,
                0, 0, 0, 0, 0, 2, 0, 0).encode());
        s.extras.put(RoverParkWire.EXTRA_ROUTER, new RoverParkWire.Router(RoverParkWire.Router.NO_CREDENTIALS, RoverParkWire.Router.NONE,
                RoverParkWire.Router.NONE, RoverParkWire.Router.NONE, RoverParkWire.Router.NONE, 0, "", 0, 0, 0).encode());
        assertEquals("DISK 500 MB · PI 78°C · NO CAMERA · mobile not read · video 1.5 Mbit/s · 2 watching", RoverHealth.line(s));
    }

    @Test
    void everyExtraStaysUnderItsSizeAndSurvivesTheState() {
        RoverWire.State s = new RoverWire.State();
        byte[] h = new RoverParkWire.Health(-1, Long.MAX_VALUE, 999, 99999, Long.MAX_VALUE).encode();
        byte[] r = new RoverParkWire.Router(31, -120, -140, -20, 30, 5, "ÆØÅÆØÅÆØÅÆØÅÆØÅÆØÅ", 70000, Long.MAX_VALUE, 5).encode();
        byte[] p = new RoverParkWire.Park(2, 3, 2, 7, 8, 70000, 600).encode();
        byte[] v = new RoverParkWire.Video(1, 70000, 70000, 640, 360, 30, 1000, 300, 3, 1500, 30).encode();
        for (byte[] b : List.of(h, r, p, v)) assertTrue(b.length <= RoverWire.State.EXTRA_MAX, b.length + " bytes");
        s.extras.put(RoverParkWire.EXTRA_HEALTH, h);
        s.extras.put(RoverParkWire.EXTRA_ROUTER, r);
        s.extras.put(RoverParkWire.EXTRA_PARK, p);
        s.extras.put(RoverParkWire.EXTRA_VIDEO, v);
        byte[] wire = s.encode();
        RoverWire.State b = RoverWire.State.decode(wire, 0, wire.length);
        assertEquals("ÆØÅÆØÅÆØÅÆØÅ", RoverParkWire.Router.decode(b.extra(RoverParkWire.EXTRA_ROUTER)).operator());
        assertEquals(8, RoverParkWire.Park.decode(b.extra(RoverParkWire.EXTRA_PARK)).views());
        assertEquals(640, RoverParkWire.Video.decode(b.extra(RoverParkWire.EXTRA_VIDEO)).smallWidth());
        assertEquals(-1, RoverParkWire.Health.decode(b.extra(RoverParkWire.EXTRA_HEALTH)).throttled());
        assertNull(RoverParkWire.Health.decode(new byte[]{0, 1, 2}), "version 0: not read");
        assertNull(RoverParkWire.Video.decode(new byte[]{1, 0}), "cut short: not read");
    }
}
