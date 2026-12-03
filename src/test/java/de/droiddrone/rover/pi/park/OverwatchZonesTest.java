package de.droiddrone.rover.pi.park;

import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.health.CommandRunner;
import de.droiddrone.rover.pi.video.RtspSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 9 (the pilot: "If selecting sweep ... the user selects how many zones ... and the time in each zone ... confirm
 * and get a message in the osd ... select zone 1 by pressing A. then procedes to the next zone"): the zones are chosen
 * on the rover, one A each, and kept with the watch. On a made-up clock: the choosing, each zone's aim AND zoom, the
 * sweep through them with their time, giving up (the pilot, arming, the pilot's link gone) with nothing started and the
 * zones there were kept, a running watch stopped by a new choosing, the limits.
 */
class OverwatchZonesTest {
    /** A gimbal with a zoom: where it looks, what it was told. */
    static final class ZoomAim implements ViewAim {
        volatile double yaw = 10, pitch = -5, zoom = 0;
        volatile boolean gimbal = true;
        final List<String> aimed = Collections.synchronizedList(new ArrayList<>());
        final List<String> zoomed = Collections.synchronizedList(new ArrayList<>());
        volatile int handOvers;

        @Override public double[] now() { return gimbal ? new double[]{yaw, pitch} : null; }

        @Override
        public boolean aim(double y, double p) {
            aimed.add(Math.round(y) + "/" + Math.round(p));
            yaw = y;
            pitch = p;
            return true;
        }

        @Override public double zoomPct() { return gimbal ? zoom : Double.NaN; }

        @Override
        public boolean zoom(double pct) {
            zoomed.add(String.valueOf(Math.round(pct)));
            zoom = pct;
            return true;
        }

        @Override public void handOver() { handOvers++; }

        void lookAt(double y, double p, double z) {
            yaw = y;
            pitch = p;
            zoom = z;
        }
    }

    final boolean[] disarmed = {true};
    final long[] silentMs = {50};
    ParkHost host;
    ZoomAim aim;

    Overwatch overwatch(Path dir) {
        host = new ParkHost(dir);
        host.fc = OverwatchTest.fc(disarmed);
        aim = new ZoomAim();
        InetSocketAddress pc = new InetSocketAddress(InetAddress.getLoopbackAddress(), 9);
        Overwatch.Env base = OverwatchTest.env(RtspSource.external(au -> {}), pc, "ffmpeg");
        Overwatch o = new Overwatch(new Overwatch.Env() {
            @Override public InetSocketAddress pilot() { return pc; }
            @Override public double[] position() { return base.position(); }
            @Override public String name() { return base.name(); }
            @Override public RtspSource camera() { return base.camera(); }
            @Override public String ffmpeg() { return base.ffmpeg(); }
            @Override public boolean sendTo(InetSocketAddress to, byte[] packet) { return true; }
            @Override public long pilotSilentMs() { return silentMs[0]; }
        }, aim, (c, ms) -> new CommandRunner.Result(-1, "not here"));
        o.start(host);
        return o;
    }

    /** The park entry as the rover reports it now. */
    static RoverParkWire.Park park(Overwatch o) {
        de.droiddrone.rover.pi.video.PiVideo video = de.droiddrone.rover.pi.video.PiVideo.external(d -> {}, null);
        try {
            ParkPart p = new ParkPart(video, null, o, OverwatchTest.parkLink(null));
            RoverWire.State s = new RoverWire.State();
            p.fill(s, 0);
            return RoverParkWire.Park.decode(s.extra(RoverParkWire.EXTRA_PARK));
        } finally {
            video.close();
        }
    }

    @Test
    void zonesChosenOneAEachThenTheSweepGoesThroughThemWithTheirZoomAndTime(@TempDir Path dir) throws Exception {
        Overwatch o = overwatch(dir);
        try {
            assertEquals(RoverWire.RESULT_DONE, o.set(RoverParkWire.SET_ZONES, RoverParkWire.zonesValue(3, 30), 0));
            RoverParkWire.Park p = park(o);
            assertTrue(p.choosingZones());
            assertEquals(1, p.choosing(), "ZONE 1 OF 3");
            assertEquals(3, p.zonesAsked());
            int round = p.round();

            aim.lookAt(40, -10, 20);
            assertEquals(RoverWire.RESULT_DONE, o.set(RoverParkWire.SET_ZONE_TAKE, 0, 100));
            assertEquals(2, park(o).choosing(), "ZONE 2 OF 3");
            assertEquals(RoverWire.RESULT_DONE, o.set(RoverParkWire.SET_ZONE_TAKE, 0, 150), "a repeat of zone 1's A: taken already");
            assertEquals(2, park(o).choosing(), "still zone 2");
            assertEquals(RoverWire.RESULT_BAD_VALUE, o.set(RoverParkWire.SET_ZONE_TAKE, 2, 160), "zone 3 before zone 2: no");
            aim.lookAt(-30, 0, 0);
            assertEquals(RoverWire.RESULT_DONE, o.set(RoverParkWire.SET_ZONE_TAKE, 1, 200));
            assertEquals(0, aim.handOvers, "the camera is the pilot's while he chooses");
            aim.lookAt(0, 5, 50);
            assertEquals(RoverWire.RESULT_DONE, o.set(RoverParkWire.SET_ZONE_TAKE, 2, 300));

            p = park(o);
            assertFalse(p.choosingZones(), "the last zone ends the choosing");
            assertEquals(RoverParkWire.ENDED_DONE, p.ended());
            assertEquals(round, p.round());
            assertEquals(3, p.views(), "three zones kept");
            assertEquals(30, p.sweepS());
            assertEquals(RoverParkWire.OVERWATCH_SWEEP, p.chosen(), "the next watch sweeps them");
            assertEquals(1, aim.handOvers, "the pilot's last move does not hold the sweep's first aim back");
            assertFalse(o.running(), "the watch is started by the PC's request, as a drone's (one way to start it)");
            assertEquals(List.of("40.00 -10.00 20.0", "-30.00 0.00 0.0", "0.00 5.00 50.0"), Files.readAllLines(dir.resolve(Overwatch.VIEWS_FILE)),
                    "kept on the rover with the watch, the zoom too");
            ZoomAim mine = aim;
            ParkHost myHost = host;
            Overwatch again = overwatch(dir);
            assertEquals(3, again.views(), "a restarted Pi program finds them");
            assertEquals(20, again.savedViews().get(0)[2], 0.01, "with the zoom");
            again.close();
            aim = mine;
            host = myHost;

            assertTrue(o.begin(4242, 2, 0, 0, 1000));
            aim.aimed.clear();
            aim.zoomed.clear();
            o.tick(1000);
            assertEquals(List.of("40/-10"), aim.aimed, "zone 1 at once");
            assertEquals(List.of("20"), aim.zoomed, "with zone 1's zoom");
            o.tick(30_999);
            assertEquals(1, aim.aimed.size(), "30 s in each");
            o.tick(31_000);
            o.tick(61_000);
            o.tick(91_000);
            assertEquals(List.of("40/-10", "-30/0", "0/5", "40/-10"), aim.aimed, "zone by zone, then round again");
            assertEquals(List.of("20", "0", "50", "20"), aim.zoomed);
            assertEquals(RoverParkWire.OVERWATCH_SWEEP, o.mode());
        } finally {
            o.close();
        }
    }

    @Test
    void oneZoneIsAimedOnceAndHeld(@TempDir Path dir) {
        Overwatch o = overwatch(dir);
        try {
            assertEquals(RoverWire.RESULT_DONE, o.set(RoverParkWire.SET_ZONES, RoverParkWire.zonesValue(1, 20), 0));
            aim.lookAt(25, -15, 40);
            assertEquals(RoverWire.RESULT_DONE, o.set(RoverParkWire.SET_ZONE_TAKE, 0, 10));
            assertEquals(1, park(o).views());
            assertTrue(o.begin(1, 2, 0, 0, 100));
            aim.aimed.clear();
            for (long t = 100; t <= 100_000; t += 1000) o.tick(t);
            assertEquals(List.of("25/-15"), aim.aimed, "one zone: aimed once, then it stays (no settling over and over)");
        } finally {
            o.close();
        }
    }

    @Test
    void givingUpStartsNothingAndKeepsTheZonesThereWere(@TempDir Path dir) throws Exception {
        Overwatch o = overwatch(dir);
        try {
            o.set(RoverParkWire.SET_SAVE_VIEW, 0, 0);
            aim.lookAt(60, -10, 0);
            o.set(RoverParkWire.SET_SAVE_VIEW, 1, 0);
            List<String> before = Files.readAllLines(dir.resolve(Overwatch.VIEWS_FILE));
            assertEquals(RoverWire.RESULT_DONE, o.set(RoverParkWire.SET_ZONES, RoverParkWire.zonesValue(4, 20), 0));
            aim.lookAt(1, 1, 10);
            o.set(RoverParkWire.SET_ZONE_TAKE, 0, 10);
            assertEquals(RoverWire.RESULT_DONE, o.set(RoverParkWire.SET_ZONES, 0, 20), "View: given up");
            RoverParkWire.Park p = park(o);
            assertFalse(p.choosingZones());
            assertEquals(RoverParkWire.ENDED_PILOT, p.ended());
            assertEquals(2, p.views(), "the zones there were");
            assertEquals(before, Files.readAllLines(dir.resolve(Overwatch.VIEWS_FILE)));
            assertFalse(o.running(), "nothing started");
            assertEquals(RoverWire.RESULT_REFUSED_MODE, o.set(RoverParkWire.SET_ZONE_TAKE, 1, 30), "an A after it: no zone");
        } finally {
            o.close();
        }
    }

    @Test
    void armingOrThePilotsLinkGoneGivesItUp(@TempDir Path dir) {
        Overwatch o = overwatch(dir);
        try {
            o.set(RoverParkWire.SET_ZONES, RoverParkWire.zonesValue(2, 20), 0);
            disarmed[0] = false; // armed
            o.tick(100);
            assertEquals(RoverParkWire.ENDED_ARMED, park(o).ended());
            assertFalse(park(o).choosingZones());
            assertEquals(RoverWire.RESULT_REFUSED_ARMED, o.set(RoverParkWire.SET_ZONES, RoverParkWire.zonesValue(2, 20), 200), "never while armed");

            disarmed[0] = true;
            assertEquals(RoverWire.RESULT_DONE, o.set(RoverParkWire.SET_ZONES, RoverParkWire.zonesValue(2, 20), 300));
            o.tick(1000);
            assertTrue(park(o).choosingZones(), "the pilot's session heard: it goes on");
            silentMs[0] = Overwatch.SESSION_QUIET_MS; // the link lost, or DISCONNECT
            o.tick(4000);
            RoverParkWire.Park p = park(o);
            assertFalse(p.choosingZones());
            assertEquals(RoverParkWire.ENDED_LINK, p.ended());
            assertFalse(o.running(), "nothing started");
            assertTrue(String.join("\n", host.log).contains("zones given up"), String.join("\n", host.log));
        } finally {
            o.close();
        }
    }

    @Test
    void aRunningWatchStopsWhileZonesAreChosenAndTheLimits(@TempDir Path dir) {
        Overwatch o = overwatch(dir);
        try {
            assertTrue(o.begin(77, 2, 0, 0, 0));
            assertTrue(o.running());
            assertEquals(RoverWire.RESULT_BAD_VALUE, o.set(RoverParkWire.SET_ZONES, RoverParkWire.zonesValue(0, 20), 0), "no zones");
            assertEquals(RoverWire.RESULT_BAD_VALUE, o.set(RoverParkWire.SET_ZONES, RoverParkWire.zonesValue(9, 20), 0), "nine");
            assertEquals(RoverWire.RESULT_BAD_VALUE, o.set(RoverParkWire.SET_ZONES, RoverParkWire.zonesValue(2, 9), 0), "under 10 s");
            assertEquals(RoverWire.RESULT_BAD_VALUE, o.set(RoverParkWire.SET_ZONES, RoverParkWire.zonesValue(2, 601), 0), "over 10 min");
            assertTrue(o.running(), "a refused choosing changes nothing");
            assertEquals(RoverWire.RESULT_DONE, o.set(RoverParkWire.SET_ZONES, RoverParkWire.zonesValue(8, 600), 0));
            assertFalse(o.running(), "the watch stops: the camera is the pilot's to aim");
            assertEquals(8, park(o).zonesAsked());
            aim.gimbal = false;
            assertEquals(RoverWire.RESULT_NO_FC, o.set(RoverParkWire.SET_ZONE_TAKE, 0, 10), "no gimbal read: no zone");
            assertEquals(RoverWire.RESULT_NO_FC, o.set(RoverParkWire.SET_ZONES, RoverParkWire.zonesValue(2, 20), 20), "no gimbal: no choosing");
        } finally {
            o.close();
        }
    }

    @Test
    void theParkEntryGrowsAtItsEndAndAnOlderOneReadsNoChoosing() {
        RoverParkWire.Park p = new RoverParkWire.Park(RoverParkWire.Park.NORMAL, 1, 0, 0, 3, 0, 30, RoverParkWire.OVERWATCH_SWEEP,
                2, 4, RoverParkWire.ENDED_NONE, 7);
        assertEquals(p, RoverParkWire.Park.decode(p.encode()));
        byte[] older = new RoverParkWire.Park(RoverParkWire.Park.NORMAL, 1, 0, 0, 3, 0, 30, RoverParkWire.OVERWATCH_SWEEP).encode();
        byte[] round3 = java.util.Arrays.copyOf(older, 11); // round 3's entry ends after "chosen"
        RoverParkWire.Park q = RoverParkWire.Park.decode(round3);
        assertNotNull(q);
        assertEquals(RoverParkWire.OVERWATCH_SWEEP, q.chosen());
        assertFalse(q.choosingZones());
        assertEquals(0, q.round());
        assertEquals(30 << 4 | 3, RoverParkWire.zonesValue(3, 30));
    }
}
