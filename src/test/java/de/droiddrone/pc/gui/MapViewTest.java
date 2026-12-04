package de.droiddrone.pc.gui;

import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.map.FlightTrack;
import de.droiddrone.pc.map.TileCache;
import de.droiddrone.pc.map.TileSource;
import de.droiddrone.testing.Waits;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class MapViewTest {
    private static final int ACCENT = 0xe31b23;

    private static FcTelemetry.Gps fix(double lat, double lon, long at) {
        return new FcTelemetry.Gps(2, 14, 40.0, 80, -1, 0, lat, lon, -1, 45, 0.8, at);
    }

    /**
     * F-055 (the pilot, 2026-11-20): "the name tag and LAST KNOWN follow the track's end". After a loss the lost drone's
     * sign stood where it had answered a name scan before take-off; it goes where its track ends when that is newer.
     */
    @Test
    void theLostDronesSignStandsWhereItsTrackEnds() {
        FlightTrack.Point end = new FlightTrack.Point(10_000_000L, 59.95, 10.80, 120, 0, 0, 12, true, false, 0);
        double[] at = MainWindow.signPlace("MobileAlpha", 59.90, 10.75, 9_000_000L, "MobileAlpha", end);
        assertArrayEquals(new double[]{59.95, 10.80}, at, 1e-9, "the scan before take-off is older: the track's end");
        at = MainWindow.signPlace("mobilealpha", 59.90, 10.75, 9_000_000L, "MobileAlpha", end);
        assertArrayEquals(new double[]{59.95, 10.80}, at, 1e-9, "names as the name map has them, any case");
        at = MainWindow.signPlace("MobileAlpha", 60.10, 11.00, 10_500_000L, "MobileAlpha", end);
        assertArrayEquals(new double[]{60.10, 11.00}, at, 1e-9, "heard of since, from where it came down: that newer place");
        at = MainWindow.signPlace("MobileBravo", 59.90, 10.75, 9_000_000L, "MobileAlpha", end);
        assertArrayEquals(new double[]{59.90, 10.75}, at, 1e-9, "another drone: its own place");
        at = MainWindow.signPlace("MobileAlpha", 59.90, 10.75, 9_000_000L, "MobileAlpha", null);
        assertArrayEquals(new double[]{59.90, 10.75}, at, 1e-9, "no track: the network's place");
    }

    /**
     * 2026-11-27 B9 (Q-99 demo): a group's drone's sign stands where its newest group report has it when that is newer
     * than the place known (the name scan's, up to 5 s old); an older report, or none, leaves the place known.
     */
    @Test
    void aGroupDronesSignTakesItsNewerGroupReport() {
        double[] scan = {59.90, 10.75};
        double[] at = MainWindow.groupSignPlace(scan, 9_000_000L, new double[]{59.9005, 10.7502, 9_004_500L});
        assertArrayEquals(new double[]{59.9005, 10.7502}, at, 1e-9, "the report 4.5 s newer than the scan: the report");
        at = MainWindow.groupSignPlace(scan, 9_000_000L, new double[]{59.9005, 10.7502, 8_999_500L});
        assertArrayEquals(scan, at, 1e-9, "a report older than the scan: the scan's place");
        assertArrayEquals(scan, MainWindow.groupSignPlace(scan, 9_000_000L, null), 1e-9, "no report: the scan's place");
    }

    /** F-055: the LAST KNOWN of the live track goes by the track's drone, not by the phone chosen in the PHONE list since. */
    @Test
    void theTracksLastKnownIsItsOwnDronesNotTheChosenPhones() throws Exception {
        FlightTrack live = new FlightTrack(null), kept = new FlightTrack(null);
        assertEquals("MobileAlpha", MainWindow.trackDrone(live, live, "MobileAlpha", "MobileBravo"),
                "MobileBravo chosen after MobileAlpha was lost: the track is still MobileAlpha's");
        assertEquals("MobileBravo", MainWindow.trackDrone(kept, live, "MobileAlpha", "MobileBravo"), "a kept flight: as before");
        assertEquals("MobileBravo", MainWindow.trackDrone(live, live, null, "MobileBravo"), "not known (watching): the chosen phone");
        assertEquals("MobileBravo", MainWindow.trackDrone(null, live, "MobileAlpha", "MobileBravo"));
    }

    /**
     * 2026-12-04 (GitHub's run of the 1.0.74 beta: "no grey arrow over it: 40 px of grey, 116 with the arrow", "no yellow
     * arrow: 323"): a map whose whole pictures are counted against each other. Its cache is disk only and empty, so the
     * chip at the map's top says LOADING MAP - a red dot turning on a grey ring, white words - until the cache's own
     * loader threads (lowest priority) have tried a tile, then NO MAP SERVER - RETRYING - the whole grey ring, yellow
     * words - for good. On a busy machine that change came between two pictures of one test, and the grey and yellow
     * counted changed with it (made again here by keeping every core busy for a moment). Painted once and that try
     * waited for, every picture has the same chip. Its cache is never held back by this PC's PossiblyFlying flag (one
     * for the whole JVM, which a test class run before may leave set): MAP SLOWED would stand there instead.
     */
    private static MapView settledMap(Path dir) throws InterruptedException {
        TileCache cache = TileCache.heldWhile(dir, () -> false);
        MapView map = new MapView(cache);
        map.snapshot(400, 300); // asks for the tiles where it looks
        Waits.waitFor(cache::isOffline, 30_000, "the map's cache to try its first tile (NO MAP SERVER from then on)");
        return map;
    }

    private static int count(BufferedImage img, int rgb) {
        int n = 0;
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) if ((img.getRGB(x, y) & 0xffffff) == rgb) n++;
        }
        return n;
    }

    @Test
    void paintsWithoutAnyData(@TempDir Path dir) {
        MapView map = new MapView(new TileCache(dir, "test", false));
        BufferedImage img = map.snapshot(400, 300);
        assertEquals(400, img.getWidth());
        assertEquals(TileSource.KARTVERKET_TOPO, map.effectiveSource(), "auto over Norway until a fix comes");
    }

    /**
     * FIND DRONE after LOST DRONE: the drone checked in from where it came down, after its track ended - that place is
     * the one to go to. It gave the track's end (a reader of the code, 2026-11-20).
     */
    @Test
    void findDroneTakesTheDronesOwnNewerPlace() {
        long t = System.currentTimeMillis() - 3_600_000;
        FlightTrack.Point end = new FlightTrack.Point(t, 59.9139, 10.7522, 50, 3, 90, 11, false, false, 0);
        de.droiddrone.pc.LastKnown.Entry checkIn = new de.droiddrone.pc.LastKnown.Entry("MobileAlpha", 59.9200, 10.7600, t + 1_800_000, 40, 3.7, t, "DEEP SLEEP", t);
        FlightTrack.Point newest = FindDroneDialog.newestOf(end, checkIn);
        assertEquals(59.92, newest.lat(), 1e-9, "the check-in, half an hour after the track ended");
        assertTrue(newest.phone());
        de.droiddrone.pc.LastKnown.Entry older = new de.droiddrone.pc.LastKnown.Entry("MobileAlpha", 59.80, 10.70, t - 60_000, 40, 3.7, t, "", t);
        assertSame(end, FindDroneDialog.newestOf(end, older), "an older place does not replace the track's end");
        assertSame(end, FindDroneDialog.newestOf(end, null));
        assertEquals(59.92, FindDroneDialog.newestOf(null, checkIn).lat(), 1e-9, "no track at all: the check-in");
        assertNull(FindDroneDialog.newestOf(null, new de.droiddrone.pc.LastKnown.Entry("MobileAlpha", Double.NaN, Double.NaN, 0, -1, Double.NaN, 0, "", 0)));
    }

    @Test
    void theFirstFixCentresTheMapAndTheTrackAndDroneAreDrawn(@TempDir Path dir) throws InterruptedException {
        MapView map = settledMap(dir);
        FlightTrack track = new FlightTrack(null);
        long now = System.currentTimeMillis();
        track.sample(fix(59.9139, 10.7522, now - 2000), true);
        track.sample(fix(59.9149, 10.7542, now - 1000), true);
        track.sample(fix(59.9159, 10.7562, now), true);
        map.update(track, fix(59.9159, 10.7562, now), 45, false, true);
        BufferedImage img = map.snapshot(400, 300);
        assertTrue(count(img, ACCENT) > 60, "track line, drone arrow and FOLLOW lit: " + count(img, ACCENT));
        assertTrue(map.isFollowing());

        // the link goes: the drone turns grey (no red arrow) under a red LAST KNOWN badge, which is bigger
        map.update(track, null, -1, true, false);
        BufferedImage lost = map.snapshot(400, 300);
        assertTrue(count(lost, ACCENT) > count(img, ACCENT) + 200, "LAST KNOWN badge: " + count(lost, ACCENT) + " vs " + count(img, ACCENT));
    }

    /**
     * 2026-11-25, the pilot: "add a button to toggle flight tracks should be found under draw". FLIGHT TRACKS off: the
     * live track, the kept flights and PREVIOUS FLIGHTS' ON MAP line go; the drone flown here stays, as big as before.
     */
    @Test
    void flightTracksOffHidesEveryFlightLineButNotTheDrone(@TempDir Path dir) throws InterruptedException {
        MapView map = settledMap(dir);
        assertTrue(map.tracksShown(), "on at first, as before");
        FlightTrack track = new FlightTrack(null);
        long now = System.currentTimeMillis();
        track.sample(fix(59.9139, 10.7522, now - 2000), true);
        track.sample(fix(59.9149, 10.7542, now - 1000), true);
        track.sample(fix(59.9159, 10.7562, now), true);
        map.update(track, fix(59.9159, 10.7562, now), 45, false, true);
        int droneBlue = 0x4fc3f7, keptPurple = 0xba68c8, oldGrey = 0xb0b0a4;
        BufferedImage on = map.snapshot(400, 300);
        map.setTracksShown(false);
        assertFalse(map.tracksShown());
        BufferedImage off = map.snapshot(400, 300);
        assertTrue(count(on, ACCENT) > count(off, ACCENT) + 60, "the live track's line goes: " + count(on, ACCENT) + " -> " + count(off, ACCENT));
        int drone = near(off, droneBlue, 40);
        assertTrue(drone > 30, "the drone stays: " + drone);
        assertEquals(near(on, droneBlue, 40), drone, 3, "the drone as it was");

        // two kept flights (the second in purple) and an earlier one put ON MAP, all by the live one
        FlightTrack first = new FlightTrack(null), second = new FlightTrack(null), old = new FlightTrack(null);
        first.sample(fix(59.9150, 10.7530, now - 9000), true);
        first.sample(fix(59.9168, 10.7535, now - 8000), true);
        second.sample(fix(59.9150, 10.7590, now - 7000), true);
        second.sample(fix(59.9168, 10.7595, now - 6000), true);
        old.sample(fix(59.9152, 10.7540, now - 5000), true);
        old.sample(fix(59.9152, 10.7600, now - 4000), true);
        map.setKept(java.util.List.of(new MapView.Kept("A", first.points()), new MapView.Kept("B", second.points())), i -> { }, () -> { });
        map.setOldTrack(old.points(), "2026-11-01 10:00");
        map.setTracksShown(true);
        BufferedImage all = map.snapshot(400, 300);
        assertTrue(near(all, keptPurple, 30) > 30, "a kept flight's line: " + near(all, keptPurple, 30));
        assertTrue(count(all, oldGrey) > 20, "the earlier flight's line: " + count(all, oldGrey));
        map.setTracksShown(false);
        BufferedImage none = map.snapshot(400, 300);
        assertTrue(near(none, keptPurple, 30) < 5, "no kept flight's line: " + near(none, keptPurple, 30));
        assertEquals(0, count(none, oldGrey), "no earlier flight's line");
        // far fewer red pixels than with the line shown (not the same count as "off": what pulses on the map varies a few)
        assertTrue(count(none, ACCENT) < count(on, ACCENT) - 60, "no live track's line: " + count(none, ACCENT) + " vs " + count(on, ACCENT));
        assertEquals(drone, near(none, droneBlue, 40), 3, "only the drone in blue (the first kept line is blue too)");
        assertTrue(map.hasOldTrack(), "hidden, not taken off");
    }

    /**
     * F-156 (2026-11-25, the pilot): "when disconnecting from a drone its last position flown is shown in the map as grey
     * arrow even though there is a live tracker available". Its own live sign stands in: no grey arrow, no LAST KNOWN.
     */
    @Test
    void aDroneShownLiveByItsOwnSignLeavesNoLastKnownBehind(@TempDir Path dir) throws InterruptedException {
        MapView map = settledMap(dir);
        FlightTrack track = new FlightTrack(null);
        long now = System.currentTimeMillis();
        track.sample(fix(59.9139, 10.7522, now - 2000), true);
        track.sample(fix(59.9159, 10.7562, now - 1000), true);
        map.update(track, fix(59.9159, 10.7562, now - 1000), 45, false, true);
        map.setLiveName("MobileLima");
        map.update(track, null, -1, true, false); // disconnected
        BufferedImage lost = map.snapshot(400, 300);
        // flying on, 3 km away (off this view), its fleet report heard
        map.setNetDrones(java.util.List.of(new MapView.NetDrone("MobileLima", 59.9439, 10.7562, "FLYING", MapView.Kind.ACTIVE, false, null)),
                (a, b) -> { });
        assertTrue(map.liveTracked());
        BufferedImage live = map.snapshot(400, 300);
        assertTrue(count(live, ACCENT) < count(lost, ACCENT) - 200, "no LAST KNOWN: " + count(live, ACCENT) + " vs " + count(lost, ACCENT));
        // its sign not live (lost): the last point flown is all there is - LAST KNOWN again
        map.setNetDrones(java.util.List.of(new MapView.NetDrone("mobilelima", 59.9439, 10.7562, "LOST", MapView.Kind.LOST, false, null)),
                (a, b) -> { });
        assertFalse(map.liveTracked());
        assertTrue(count(map.snapshot(400, 300), ACCENT) > count(live, ACCENT) + 200, "LAST KNOWN back");
        // another drone live: not this one's
        map.setNetDrones(java.util.List.of(new MapView.NetDrone("MobileMike", 59.9439, 10.7562, "FLYING", MapView.Kind.ACTIVE, false, null)),
                (a, b) -> { });
        assertFalse(map.liveTracked());
    }

    /**
     * 2026-12-01 (F-244, the window scenes' baseline-map-lost): a drone lost while flown here is LOST on the map, its red
     * sign where its track ends (F-055) - and the grey LAST KNOWN arrow, drawn over every sign, left 6 px of it. Its
     * LOST sign shows, LAST KNOWN and its age stay over it. Another drone's LOST sign there, or its own far off, leave
     * the grey arrow as it was.
     */
    @Test
    void aDroneLostWhileFlownHereShowsItsLostSignNotTheGreyArrowOverIt(@TempDir Path dir) throws InterruptedException {
        MapView map = settledMap(dir);
        FlightTrack track = new FlightTrack(null);
        long now = System.currentTimeMillis();
        track.sample(fix(59.9139, 10.7522, now - 32_000), true);
        track.sample(fix(59.9159, 10.7562, now - 30_000), true);
        map.update(track, fix(59.9159, 10.7562, now - 30_000), 45, false, true);
        map.setLiveName("MobileLima");
        map.update(track, null, -1, true, false); // the link ended
        int lostRed = 0xef5350, grey = 0x8c8c7e;
        BufferedImage alone = map.snapshot(400, 300);
        int arrow = near(alone, grey, 6), badge = count(alone, ACCENT);
        assertTrue(arrow > 60, "the grey arrow at its last point: " + arrow);

        // lost: its own LOST sign where its track ends
        map.setNetDrones(java.util.List.of(new MapView.NetDrone("mobilelima", 59.9159, 10.7562, "LINK LOST - just now", MapView.Kind.LOST, false, null)),
                (a, b) -> { });
        BufferedImage lost = map.snapshot(400, 300);
        // as the scene counts it: round its place (the map's middle: its first fix centred it), its red within 30
        int red = nearAt(lost, lostRed, 30, 200, 150, 12);
        assertTrue(red > 50, "its red LOST sign shows: " + red + " px round its place (11 under the arrow)");
        assertTrue(near(lost, grey, 6) < arrow / 3, "no grey arrow over it: " + near(lost, grey, 6) + " px of grey, " + arrow + " with the arrow");
        assertEquals(badge, count(lost, ACCENT), 30, "LAST KNOWN and its age stay over it");

        // another drone's LOST sign there: not this one's - the grey arrow stays
        map.setNetDrones(java.util.List.of(new MapView.NetDrone("MobileMike", 59.9159, 10.7562, "LINK LOST - just now", MapView.Kind.LOST, false, null)),
                (a, b) -> { });
        assertEquals(arrow, near(map.snapshot(400, 300), grey, 6), 15, "another drone's LOST sign: the grey arrow as before");
        // its own LOST sign far off (heard there later): the grey arrow at the track's end stays
        map.setNetDrones(java.util.List.of(new MapView.NetDrone("MobileLima", 59.9439, 10.7562, "LINK LOST - just now", MapView.Kind.LOST, false, null)),
                (a, b) -> { });
        assertEquals(arrow, near(map.snapshot(400, 300), grey, 6), 15, "its LOST sign 3 km off: the grey arrow as before");
    }

    /**
     * F-157 (2026-11-25, the pilot): "When having selected a drone and then hovering over a drone close by hide the name"
     * - the picked drone's name was painted over the hovered one's name and state. 2026-11-26, the pilot: "These name
     * tags overlay each other ... the less detailed nametag does not overlap with either the detailed name tag of that
     * drone or a drone very close by". F-157 kept the name with the picked drone itself hovered, hid it for any drone
     * hovered within 200 px whether the tags met or not, and kept it under a long state line from further off.
     */
    @Test
    void thePickedDronesNameMakesWayForEveryDetailedTagOnIt(@TempDir Path dir) {
        MapView map = new MapView(new TileCache(dir, "test", false));
        map.setSize(640, 400);
        double[] lima = map.toLatLon(300, 150), mike = map.toLatLon(330, 150), november = map.toLatLon(300, 300),
                oscar = map.toLatLon(560, 320), papa = map.toLatLon(60, 150);
        map.setNetDrones(java.util.List.of(
                new MapView.NetDrone("MobileLima", lima[0], lima[1], "STANDBY", MapView.Kind.STANDBY, false, null),
                new MapView.NetDrone("MobileMike", mike[0], mike[1], "FLYING", MapView.Kind.ACTIVE, false, null),
                new MapView.NetDrone("MobileNovember", november[0], november[1], "FLYING", MapView.Kind.ACTIVE, false, null),
                new MapView.NetDrone("MobileOscar", oscar[0], oscar[1], "FLYING", MapView.Kind.ACTIVE, false, null),
                new MapView.NetDrone("MobilePapa", papa[0], papa[1], "DEEP SLEEP - CHECK-IN 21:40 - STANDBY QUEUED 2 MIN AGO - IN GROUP",
                        MapView.Kind.ASLEEP, false, null)), (n, w) -> { });
        map.highlight("MobileLima"); // picked in FLEET MANAGEMENT: "Drone Lima" in white right of its sign
        assertTrue(pickedName(map) > 5, "picked, nothing hovered: its name shows");

        move(map, 300, 150);
        assertEquals(0, pickedName(map), "the picked drone itself hovered: its detailed tag alone, no name over it");
        move(map, 330, 150);
        assertEquals(0, pickedName(map), "a neighbour 30 px away hovered: its tag would be under the name");
        move(map, 300, 300);
        assertTrue(pickedName(map) > 5, "one 150 px below hovered: the tags clear each other, the name stays");
        move(map, 60, 150);
        assertEquals(0, pickedName(map), "one 240 px away hovered: its long state line reaches the name");
        move(map, 560, 320);
        assertTrue(pickedName(map) > 5, "a far drone hovered: the name stays");
        move(map, 300, 133);
        assertEquals(0, pickedName(map), "the cursor 17 px off the picked drone, nothing hovered yet: no name to flicker");
        move(map, 200, 230);
        assertTrue(pickedName(map) > 5, "the hover over: the name is back");
        move(map, 300, 150);
        assertEquals(0, pickedName(map));
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_EXITED, 0, 0, 700, 150, 0, false, MouseEvent.NOBUTTON));
        assertTrue(pickedName(map) > 5, "the mouse off the map: back");
    }

    private static void move(MapView map, int x, int y) {
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_MOVED, 0, 0, x, y, 0, false, MouseEvent.NOBUTTON));
    }

    /** The picked drone's name's white letters at (300, 150), past its rings' reach (they go 48 px out). */
    private static int pickedName(MapView map) {
        BufferedImage img = map.snapshot(640, 400);
        int n = 0;
        for (int y = 143; y <= 157; y++) {
            for (int x = 354; x <= 392; x++) {
                int c = img.getRGB(x, y);
                if (((c >> 16) & 255) > 215 && ((c >> 8) & 255) > 215 && (c & 255) > 215) n++;
            }
        }
        return n;
    }

    /** 2026-11-26: the rule on the tags' own rectangles, and the cursor on its way to the picked drone. */
    @Test
    void aSmallNameKeepsClearOfEveryDetailedTag() {
        java.awt.geom.Point2D at = new java.awt.geom.Point2D.Double(100, 150);
        java.awt.Rectangle name = new java.awt.Rectangle(118, 141, 80, 17);
        assertTrue(MapView.nameHidden(name, new java.awt.Rectangle(113, 135, 120, 32), at, null), "its own drone's tag");
        assertTrue(MapView.nameHidden(name, new java.awt.Rectangle(143, 135, 120, 32), at, null), "a neighbour's, 30 px right");
        assertTrue(MapView.nameHidden(name, new java.awt.Rectangle(-300, 135, 420, 32), at, null), "a long one from 240 px left");
        assertTrue(MapView.nameHidden(name, new java.awt.Rectangle(118, 158 + MapView.TAG_MARGIN_PX - 1, 120, 32), at, null),
                "just short of the margin: as good as touching");
        assertFalse(MapView.nameHidden(name, new java.awt.Rectangle(118, 158 + MapView.TAG_MARGIN_PX + 1, 120, 32), at, null), "clear of it");
        assertFalse(MapView.nameHidden(name, new java.awt.Rectangle(113, 285, 120, 32), at, null), "150 px below: the name stays");
        assertFalse(MapView.nameHidden(name, null, at, null), "nothing hovered");
        assertTrue(MapView.nameHidden(name, null, at, new java.awt.Point(100, 150 - MapView.NAME_NEAR_PX)), "the cursor at its drone");
        assertFalse(MapView.nameHidden(name, null, at, new java.awt.Point(100, 150 - MapView.NAME_NEAR_PX - 1)));
        assertTrue(MapView.NAME_NEAR_PX > MapView.HOVER_PX, "gone before the detailed tag comes, back after it went");
        // the rectangles are the ones painted: the name right of its sign, the tag over two lines; both on the left at the edge
        java.awt.FontMetrics fm = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB).createGraphics().getFontMetrics(Theme.headingFont(11f));
        java.awt.Rectangle small = MapView.nameTag(fm, 100, 150, "Drone Lima", 640), tag = MapView.detailTag(fm, 100, 150, "Drone Lima", "STANDBY", 640);
        assertEquals(118, small.x);
        assertEquals(113, tag.x);
        assertEquals(2 * fm.getHeight() + 2, tag.height);
        assertTrue(MapView.nameHidden(small, tag, at, null), "its own drone hovered");
        assertTrue(MapView.nameTag(fm, 630, 150, "Drone Lima", 640).getMaxX() <= 612, "at the right edge: left of its sign");
        assertTrue(MapView.detailTag(fm, 630, 150, "Drone Lima", "STANDBY", 640).getMaxX() <= 617);
    }

    /**
     * 2026-11-26, the pilot: "When hovering over a drone in the map have animation play for the detailed name tag
     * showing up". It fades in and grows out of its sign over TAG_IN_MS, eased; only its own area is repainted meanwhile,
     * the timer stops once it is in, and then it is the tag as it ever was. Another drone hovered: in afresh; the hover
     * over: gone at once.
     */
    @Test
    void theDetailedTagComesInThenStandsAsEver(@TempDir Path dir) {
        assertTrue(MapView.TAG_IN_MS >= 150 && MapView.TAG_IN_MS <= 200, "short: " + MapView.TAG_IN_MS);
        assertEquals(0, MapView.tagIn(0), 1e-9);
        assertTrue(MapView.tagIn(MapView.TAG_IN_MS / 2) > 0.75, "eased out: most of the way in at half time");
        double was = 0;
        for (int ms = 10; ms <= MapView.TAG_IN_MS; ms += 10) {
            assertTrue(MapView.tagIn(ms) > was, "on its way in at " + ms + " ms");
            was = MapView.tagIn(ms);
        }
        assertEquals(1, MapView.tagIn(MapView.TAG_IN_MS), 0);
        assertEquals(1, MapView.tagIn(60_000), 0, "in, and stays");

        Thread self = Thread.currentThread();
        java.util.List<java.awt.Rectangle> repaints = new java.util.concurrent.CopyOnWriteArrayList<>();
        MapView map = new MapView(new TileCache(dir, "test", false)) {
            @Override
            public void repaint(long tm, int x, int y, int width, int height) {
                if (Thread.currentThread() == self) repaints.add(new java.awt.Rectangle(x, y, width, height)); // not the timer's own
            }
        };
        long[] now = {1_000_000};
        map.tagClock = () -> now[0];
        map.setSize(400, 300);
        double[] alpha = map.toLatLon(120, 150), bravo = map.toLatLon(250, 160);
        map.setNetDrones(java.util.List.of(new MapView.NetDrone("MobileAlpha", alpha[0], alpha[1], "FLYING", MapView.Kind.ACTIVE, false, null),
                new MapView.NetDrone("MobileBravo", bravo[0], bravo[1], "STANDBY", MapView.Kind.STANDBY, false, null)), (n, w) -> { });
        BufferedImage base = map.snapshot(400, 300);
        assertNull(map.tagArea(), "nothing hovered");
        assertFalse(map.tagComing(), "nothing to animate: no timer");

        move(map, 120, 150);
        assertTrue(map.tagComing());
        BufferedImage first = map.snapshot(400, 300);
        java.awt.Rectangle r = map.tagArea();
        assertNotNull(r);
        assertEquals(0, differ(base, first, r), "the first frame: not in yet");
        now[0] += 60;
        BufferedImage mid = map.snapshot(400, 300);
        int partly = differ(base, mid, r);
        assertTrue(partly > 50, "on its way in: " + partly);
        repaints.clear();
        map.tagTick();
        java.awt.Rectangle area = new java.awt.Rectangle(r.x - 2, r.y - 2, r.width + 4, r.height + 4);
        assertEquals(java.util.List.of(area), repaints, "a frame repaints the tag's own area, not the map");
        assertTrue(map.tagComing(), "still coming in at 60 ms");
        now[0] += MapView.TAG_IN_MS;
        repaints.clear();
        map.tagTick();
        assertEquals(java.util.List.of(area), repaints, "the last frame, at full size");
        assertFalse(map.tagComing(), "in: the timer has stopped");
        BufferedImage end = map.snapshot(400, 300);
        assertTrue(differ(mid, end, r) > 20, "the last frame is not the half-way one");
        // the end is the tag never animated: the map without it, the tag painted straight on
        BufferedImage straight = new BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = Theme.smooth(straight.createGraphics());
        g.drawImage(base, 0, 0, null);
        g.setComposite(java.awt.AlphaComposite.Src); // as snapshot() paints
        MapView.paintDetailTag(g, r, "Drone Alpha", MapView.kindColor(MapView.Kind.ACTIVE), "FLYING", Theme.MUTED);
        g.dispose();
        assertEquals(0, differ(straight, end, area), "sharp at the end: no alpha, no scale left");

        now[0] += 5_000;
        move(map, 250, 160);
        assertTrue(map.tagComing(), "another drone hovered: its tag comes in afresh");
        BufferedImage other = map.snapshot(400, 300);
        java.awt.Rectangle r2 = map.tagArea();
        assertNotEquals(r, r2);
        assertEquals(0, differ(base, other, r2), "from nothing");
        assertEquals(0, differ(base, other, r), "the first one's gone at once");
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_EXITED, 0, 0, 500, 150, 0, false, MouseEvent.NOBUTTON));
        assertFalse(map.tagComing(), "the hover over: the timer stops");
        assertNull(map.tagArea());
        BufferedImage gone = map.snapshot(400, 300);
        assertEquals(0, differ(base, gone, r2), "gone at once");
    }

    /** How many pixels in r differ between a and b. */
    private static int differ(BufferedImage a, BufferedImage b, java.awt.Rectangle r) {
        int n = 0;
        for (int y = Math.max(0, r.y); y < Math.min(a.getHeight(), r.y + r.height); y++) {
            for (int x = Math.max(0, r.x); x < Math.min(a.getWidth(), r.x + r.width); x++) if (a.getRGB(x, y) != b.getRGB(x, y)) n++;
        }
        return n;
    }

    @Test
    void fittingTheFlightZoomsOutUntilItAllShows(@TempDir Path dir) {
        MapView map = new MapView(new TileCache(dir, "test", false));
        FlightTrack track = new FlightTrack(null);
        long now = System.currentTimeMillis();
        track.sample(fix(59.9139, 10.7522, now - 1000), true);
        track.sample(fix(59.9339, 10.7522, now), true); // 2.2 km north
        map.update(track, null, -1, false, true);
        map.setSize(400, 300);
        map.fitTrack();
        assertFalse(map.isFollowing());
        BufferedImage img = map.snapshot(400, 300);
        assertTrue(count(img, ACCENT) > 40, "the track still shows");
    }

    @Test
    void satOrMapSwitchesAndReportsTheChoice(@TempDir Path dir) {
        MapView map = new MapView(new TileCache(dir, "test", false));
        TileSource[] chosen = new TileSource[1];
        map.setOnSourceChosen(s -> chosen[0] = s);
        map.setSource(TileSource.SATELLITE);
        assertEquals(TileSource.SATELLITE, map.effectiveSource());
        map.setSource(null);
        assertEquals(TileSource.DEFAULT, map.source(), "no AUTO any more: the default map");
        assertEquals("12 S AGO", MapView.ageText(12_500));
        assertEquals("3 MIN AGO", MapView.ageText(190_000));
        assertEquals("1.25 KM", MapView.distanceText(1250));
        assertEquals("230 M", MapView.distanceText(230.4));
    }

    @Test
    void aPhonePointDrawsItsAccuracyAndAnEarlierTrackIsMuted(@TempDir Path dir) {
        MapView map = new MapView(new TileCache(dir, "test", false));
        FlightTrack track = new FlightTrack(null);
        long now = System.currentTimeMillis();
        track.sample(null, new FcTelemetry.PhonePosition(59.9139, 10.7522, 50, 40, 0, 0, 0, now), true, true);
        map.update(track, null, -1, false, true);
        BufferedImage with = map.snapshot(400, 300);
        FlightTrack bare = new FlightTrack(null);
        bare.sample(null, new FcTelemetry.PhonePosition(59.9139, 10.7522, 50, 65535, 0, 0, 0, now), true, true);
        map.update(bare, null, -1, false, true);
        BufferedImage without = map.snapshot(400, 300);
        int whiteWith = 0, whiteWithout = 0;
        for (int y = 0; y < 300; y++) {
            for (int x = 0; x < 400; x++) {
                if ((with.getRGB(x, y) & 0xffffff) == 0xffffff) whiteWith++;
                if ((without.getRGB(x, y) & 0xffffff) == 0xffffff) whiteWithout++;
            }
        }
        assertTrue(whiteWith > whiteWithout + 100, "the accuracy ring: " + whiteWith + " vs " + whiteWithout);

        FlightTrack old = new FlightTrack(null);
        old.sample(fix(59.9139, 10.7522, now - 5000), true);
        old.sample(fix(59.9239, 10.7622, now - 4000), true);
        map.setOldTrack(old.points(), "2026-11-01 10:00");
        assertTrue(map.hasOldTrack());
        map.fitOldTrack();
        BufferedImage img = map.snapshot(400, 300);
        int grey = 0;
        for (int y = 0; y < 300; y++) for (int x = 0; x < 400; x++) if ((img.getRGB(x, y) & 0xffffff) == 0xb0b0a4) grey++;
        assertTrue(grey > 20, "the muted line: " + grey);
        map.setOldTrack(null, null);
        assertFalse(map.hasOldTrack());
    }

    @Test
    void theDownloadWindowKnowsNorwayAndTimes() {
        assertTrue(MapDownloadDialog.touchesNorway(new double[]{59.9, 59.95, 10.7, 10.8}), "Oslo");
        assertFalse(MapDownloadDialog.touchesNorway(new double[]{52.4, 52.6, 13.3, 13.5}), "Berlin");
        assertTrue(MapDownloadDialog.touchesNorway(new double[]{58.5, 59.5, 11.0, 13.0}), "a box over the Swedish border: its west corners are in");
        assertEquals("UNDER A MINUTE", MapDownloadDialog.timeText(100));
        assertEquals("ROUGHLY 3 MIN", MapDownloadDialog.timeText(1000));
        assertEquals("ROUGHLY 1 H 23 MIN", MapDownloadDialog.timeText(30_000));
        assertEquals("ROUGHLY 5 MIN", MapDownloadDialog.timeText(1000, 3.3), "at the measured pace");
        assertEquals("2026-11-02 14:05", MapWindow.trackTitle("track-20261102-140512.gpx"));
        assertEquals("other.gpx", MapWindow.trackTitle("other.gpx"));
        String text = FindDroneDialog.describe(new FlightTrack.Point(System.currentTimeMillis() - 5000, 59.9139, 10.7522, 50, 3, 90, 0, true, true, 7),
                null, java.nio.file.Path.of("track-20261102-140512.gpx"), true);
        assertTrue(text.contains("(device GPS, \u00b1 7 m)"), text);
        assertTrue(text.contains("MGRS            32V"), text);
        assertTrue(text.contains("From the file   track-20261102-140512.gpx"), text);
        assertFalse(text.contains("Satellites"));
        String drone = FindDroneDialog.describe(new FlightTrack.Point(System.currentTimeMillis(), 59.9139, 10.7522, 50, 3, 90, 11, false, false, 0), null, null, false);
        assertTrue(drone.contains("Satellites 11"), drone);
    }

    @Test
    void altDragDrawsABoxAndHandsOverItsArea(@TempDir Path dir) {
        MapView map = new MapView(new TileCache(dir, "test", false));
        map.setSize(400, 300);
        double[][] got = new double[1][];
        map.setOnAreaSelected(a -> got[0] = a);
        int alt = InputEvent.ALT_DOWN_MASK | InputEvent.BUTTON1_DOWN_MASK;
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_PRESSED, 0, alt, 100, 100, 1, false, MouseEvent.BUTTON1));
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_DRAGGED, 0, alt, 220, 180, 1, false, MouseEvent.NOBUTTON));
        BufferedImage during = map.snapshot(400, 300);
        assertTrue(count(during, ACCENT) > 200, "the box's frame shows while dragging: " + count(during, ACCENT));
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_RELEASED, 0, InputEvent.ALT_DOWN_MASK, 220, 180, 1, false, MouseEvent.BUTTON1));
        assertNotNull(got[0], "the area was handed over");
        double[] nw = map.toLatLon(100, 100), se = map.toLatLon(220, 180);
        assertEquals(se[0], got[0][0], 1e-9, "minLat");
        assertEquals(nw[0], got[0][1], 1e-9, "maxLat");
        assertEquals(nw[1], got[0][2], 1e-9, "minLon");
        assertEquals(se[1], got[0][3], 1e-9, "maxLon");
        assertTrue(count(map.snapshot(400, 300), ACCENT) < count(during, ACCENT), "the box is gone after");

        // the view as an area: the corners
        double[] view = map.visibleArea();
        assertEquals(map.toLatLon(0, 0)[0], view[1], 1e-9);
        assertEquals(map.toLatLon(400, 300)[1], view[3], 1e-9);

        // SELECT WITH CURSOR: a plain click ends the mode (the window is told) and selects nothing; a right-click too
        boolean[] ended = {false};
        got[0] = null;
        map.setOnSelectModeEnded(() -> ended[0] = true);
        map.selectAreaNext();
        assertTrue(map.isSelectingArea());
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_PRESSED, 0, InputEvent.BUTTON1_DOWN_MASK, 100, 100, 1, false, MouseEvent.BUTTON1));
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_RELEASED, 0, 0, 101, 100, 1, false, MouseEvent.BUTTON1));
        assertNull(got[0], "a click is no box");
        assertFalse(map.isSelectingArea());
        assertTrue(ended[0], "the download window is told, so it comes back");
        assertEquals(java.awt.Cursor.DEFAULT_CURSOR, map.getCursor().getType());
        ended[0] = false;
        map.selectAreaNext();
        assertEquals(java.awt.Cursor.CROSSHAIR_CURSOR, map.getCursor().getType());
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_PRESSED, 0, InputEvent.BUTTON3_DOWN_MASK, 100, 100, 1, true, MouseEvent.BUTTON3));
        assertFalse(map.isSelectingArea(), "a right-click calls it off");
        assertTrue(ended[0]);
        assertEquals(java.awt.Cursor.DEFAULT_CURSOR, map.getCursor().getType(), "the cursor is back");
        // and a drag without Alt in the mode draws the box
        ended[0] = false;
        map.selectAreaNext();
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_PRESSED, 0, InputEvent.BUTTON1_DOWN_MASK, 100, 100, 1, false, MouseEvent.BUTTON1));
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_DRAGGED, 0, InputEvent.BUTTON1_DOWN_MASK, 200, 180, 1, false, MouseEvent.NOBUTTON));
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_RELEASED, 0, 0, 200, 180, 1, false, MouseEvent.BUTTON1));
        assertNotNull(got[0]);
        assertTrue(ended[0]);
        assertFalse(map.isSelectingArea());
        got[0] = null;

        // without Alt a drag pans the map and selects nothing
        got[0] = null;
        double before = map.toLatLon(200, 150)[0];
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_PRESSED, 0, InputEvent.BUTTON1_DOWN_MASK, 100, 100, 1, false, MouseEvent.BUTTON1));
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_DRAGGED, 0, InputEvent.BUTTON1_DOWN_MASK, 100, 160, 1, false, MouseEvent.NOBUTTON));
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_RELEASED, 0, 0, 100, 160, 1, false, MouseEvent.BUTTON1));
        assertNull(got[0]);
        assertNotEquals(before, map.toLatLon(200, 150)[0], "panned");
    }

    /** 2026-12-01 (F-244): as near(), in the square of half side half round (cx, cy) - as the window scenes count a sign. */
    private static int nearAt(BufferedImage img, int rgb, int tol, int cx, int cy, int half) {
        return near(img.getSubimage(cx - half, cy - half, 2 * half, 2 * half), rgb, tol);
    }

    private static int near(BufferedImage img, int rgb, int tol) {
        int n = 0;
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                int c = img.getRGB(x, y);
                if (Math.abs(((c >> 16) & 255) - ((rgb >> 16) & 255)) <= tol && Math.abs(((c >> 8) & 255) - ((rgb >> 8) & 255)) <= tol
                        && Math.abs((c & 255) - (rgb & 255)) <= tol) n++;
            }
        }
        return n;
    }

    /** 1.0.41: an earlier flight stays on the map in its own colour, and the other drones on the network are drawn. */
    @Test
    void earlierFlightsAndTheOtherDronesAreDrawn(@TempDir Path dir) throws InterruptedException {
        MapView map = settledMap(dir);
        long now = System.currentTimeMillis();
        FlightTrack live = new FlightTrack(null);
        live.sample(fix(59.9139, 10.7522, now - 2000), true);
        live.sample(fix(59.9149, 10.7542, now - 1000), true);
        live.sample(fix(59.9159, 10.7562, now), true);
        map.update(live, fix(59.9159, 10.7562, now), 45, false, true);
        BufferedImage before = map.snapshot(400, 300);
        FlightTrack earlier = new FlightTrack(null);
        earlier.sample(fix(59.9140, 10.7535, now - 9000), true);
        earlier.sample(fix(59.9150, 10.7540, now - 8000), true);
        earlier.sample(fix(59.9160, 10.7538, now - 7000), true);
        map.setKept(java.util.List.of(new MapView.Kept("MobileAlpha 22:41", earlier.points())), i -> { }, () -> { });
        BufferedImage kept = map.snapshot(400, 300);
        map.setNetDrones(java.util.List.of(new MapView.NetDrone("MobileBravo", 59.9163, 10.7580, "FLOWN BY PCBravo", MapView.Kind.ACTIVE, true, "PCBravo")),
                (name, watch) -> { });
        BufferedImage img = map.snapshot(400, 300);
        if (Boolean.getBoolean("shot")) {
            try {
                javax.imageio.ImageIO.write(img, "png", Path.of("map-net.png").toFile());
            } catch (java.io.IOException ignored) {
            }
        }
        int lineBlue = near(kept, 0x4fc3f7, 40), blue = near(img, 0x4fc3f7, 40), yellow = near(img, Theme.WARN.getRGB() & 0xffffff, 40);
        assertTrue(lineBlue > near(before, 0x4fc3f7, 40) + 30, "the earlier flight's line: " + lineBlue);
        // 2026-11-24, the pilot: "there is never a reason to use the yellow arrow" - the flown drone's sign is the active
        // blue in its corner frame
        assertTrue(blue > lineBlue + 30, "the flown drone's blue sign: " + (blue - lineBlue));
        assertTrue(yellow <= near(kept, Theme.WARN.getRGB() & 0xffffff, 40) + 5, "no yellow arrow: " + yellow);
    }

    /**
     * H6 (1.0.49): the map is asked every 33 ms; it repaints when something changed (a new report, the heading), not
     * every time - and the track it draws is taken in as it grows, not copied whole each paint.
     */
    @Test
    void theMapRepaintsOnChangeOnly(@TempDir Path dir) {
        int[] repaints = {0};
        MapView map = new MapView(new TileCache(dir, "test", false)) {
            @Override
            public void repaint(long tm, int x, int y, int width, int height) {
                repaints[0]++;
            }
        };
        FlightTrack track = new FlightTrack(null);
        long now = System.currentTimeMillis();
        FcTelemetry.Gps a = fix(59.9139, 10.7522, now);
        track.sample(a, true);
        map.update(track, a, 45, false, true);
        int after = repaints[0];
        assertTrue(after >= 1, "the first report shows");
        for (int i = 0; i < 20; i++) map.update(track, a, 45, false, true); // 20 refreshes, nothing new
        assertEquals(after, repaints[0], "nothing changed: no repaint");
        map.update(track, a, 50, false, true);
        assertTrue(repaints[0] > after, "the heading turned");
        after = repaints[0];
        FcTelemetry.Gps b = fix(59.9149, 10.7542, now + 100);
        track.sample(b, true);
        map.update(track, b, 50, false, true);
        assertTrue(repaints[0] > after, "a new report");
        assertEquals(2, map.trackPath().taken(), "the line took in the new point only");
    }

    /**
     * 1.0.64: an overwatch that sees nothing (its camera gives the motion detection no pictures) kept the calm teal eye
     * on the map. Its eye is crossed out, in the warning colour; a seeing one, and a blind word on another sign, are not.
     */
    @Test
    void aBlindOverwatchIsCrossedOutOnTheMap() {
        MapView.NetDrone sees = new MapView.NetDrone("MobileAlpha", 59.9, 10.7, "OVERWATCH - LISTENING", MapView.Kind.OVERWATCH, false, null, null, Double.NaN);
        MapView.NetDrone blind = new MapView.NetDrone("MobileAlpha", 59.9, 10.7, "OVERWATCH - BLIND - LISTENING", MapView.Kind.OVERWATCH, false, null, null,
                Double.NaN, true);
        MapView.NetDrone asleep = new MapView.NetDrone("MobileAlpha", 59.9, 10.7, "DEEP SLEEP", MapView.Kind.ASLEEP, false, null, null, Double.NaN, true);
        assertFalse(sees.blind());
        assertFalse(sees.watchesBlind());
        assertTrue(blind.watchesBlind());
        assertFalse(asleep.watchesBlind(), "only an eye is crossed out");
        assertEquals(MapView.OVERWATCH_COLOR, MapView.signColor(sees));
        assertEquals(Theme.WARN, MapView.signColor(blind));
        assertEquals(MapView.ASLEEP_COLOR, MapView.signColor(asleep));
        assertEquals(MapView.kindColor(MapView.Kind.ACTIVE), MapView.signColor(new MapView.NetDrone("MobileBravo", 59.9, 10.7, "FLOWN",
                MapView.Kind.ACTIVE, true, "PcOne")), "the flown one blue, never yellow (2026-11-24, the pilot)");

        BufferedImage plain = new BufferedImage(40, 40, BufferedImage.TYPE_INT_ARGB), crossed = new BufferedImage(40, 40, BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = plain.createGraphics();
        MapView.paintNetSign(g, MapView.Kind.OVERWATCH, MapView.signColor(sees), 20, 20);
        g.dispose();
        g = crossed.createGraphics();
        MapView.paintNetSign(g, MapView.Kind.OVERWATCH, MapView.signColor(blind), 20, 20);
        MapView.paintBlind(g, 20, 20);
        g.dispose();
        // the slash runs from bottom left to top right: on it, the crossed sign is yellow where the plain one is not
        assertEquals(Theme.WARN.getRGB(), crossed.getRGB(16, 24), "the slash, bottom left");
        assertEquals(Theme.WARN.getRGB(), crossed.getRGB(24, 16), "and top right");
        assertNotEquals(Theme.WARN.getRGB(), plain.getRGB(16, 24));
        assertNotEquals(Theme.WARN.getRGB(), plain.getRGB(24, 16));
    }

    /** 1.0.56, the pilot: "create an indication that the map is loading". */
    @Test
    void loadingMapShowsWhileTilesAreOnTheirWay(@TempDir Path dir) throws Exception {
        MapView map = new MapView(TileCache.neverLoading(dir));
        BufferedImage img = new BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB);
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            map.setSize(400, 300);
            java.awt.Graphics2D g = img.createGraphics();
            map.printAll(g); // the tiles are asked for here...
            map.printAll(g); // ...and are on their way now
            g.dispose();
        });
        assertNotNull(map.loadingChip, "LOADING MAP shows");
        assertTrue(map.loadingChip.y >= 45 && map.loadingChip.y < 70 && Math.abs(map.loadingChip.getCenterX() - 200) < 2, "top middle, under NO DRONE POSITION: " + map.loadingChip);
        assertEquals(MapView.LOADING_TEXT, map.chipText);
    }

    /**
     * 1.0.71 (the pilot: "the map is stuck loading even though the computer has internet"): tiles missing and no
     * server reached is said where LOADING MAP stands - the map asks again by itself, and says so.
     */
    @Test
    void noMapServerIsSaidWhileTilesAreMissingAndNothingIsReached(@TempDir Path dir) throws Exception {
        TileCache offline = new TileCache(dir, "test", false); // its loaders run and reach nothing
        MapView map = new MapView(offline);
        BufferedImage img = new BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB);
        long end = System.currentTimeMillis() + 5000;
        do {
            javax.swing.SwingUtilities.invokeAndWait(() -> {
                map.setSize(400, 300);
                java.awt.Graphics2D g = img.createGraphics();
                map.printAll(g);
                g.dispose();
            });
            Thread.sleep(50);
        } while (!MapView.NOT_REACHED_TEXT.equals(map.chipText) && System.currentTimeMillis() < end);
        assertEquals(MapView.NOT_REACHED_TEXT, map.chipText, "said once every tile asked for has failed");
        assertNotNull(map.loadingChip);
    }

    /**
     * 1.0.71: a map that fetches nothing on purpose - a drone here is flying, or was lost armed in the last ten
     * minutes - says so where LOADING MAP stands, not only in the small line at its lower edge; and when the hold
     * ends it says so no more.
     */
    @Test
    void aMapThatWaitsBecauseADroneMayFlySaysSo(@TempDir Path dir) throws Exception {
        boolean[] held = {true};
        MapView map = new MapView(TileCache.heldWhile(dir, () -> held[0]));
        map.heldUntil = () -> null; // a link says armed now: no end to say (I-008; this PC's own flag not asked)
        BufferedImage img = new BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB);
        Runnable paint = () -> {
            map.setSize(400, 300);
            java.awt.Graphics2D g = img.createGraphics();
            map.printAll(g);
            g.dispose();
        };
        javax.swing.SwingUtilities.invokeAndWait(paint);
        assertEquals(MapView.HELD_TEXT, map.chipText, "tiles missing while a drone may fly: the map says why it waits");
        held[0] = false;
        long end = System.currentTimeMillis() + 5000;
        do {
            javax.swing.SwingUtilities.invokeAndWait(paint);
            Thread.sleep(50);
        } while (MapView.HELD_TEXT.equals(map.chipText) && System.currentTimeMillis() < end);
        assertNotEquals(MapView.HELD_TEXT, map.chipText, "the hold over: no longer said");
    }

    /**
     * I-008 (the bench's lost-armed-map-held, 1.0.71): after a drone was lost armed the map window said MAP WAITS - A
     * DRONE MAY BE FLYING, and IT'S DOWN - RESUME was in the main window only. The chip says until when, and a click on
     * it asks the LINK card's question (here: the window's callback). The hold itself is the cache's, untouched: the
     * map still waits after the click until the hold says otherwise.
     */
    @Test
    void theHeldChipSaysUntilWhenAndAClickAsksItsDown(@TempDir Path dir) throws Exception {
        boolean[] held = {true};
        MapView map = new MapView(TileCache.heldWhile(dir, () -> held[0]));
        map.heldUntil = () -> "22:40";
        int[] asked = {0};
        map.setOnHeldChip(() -> asked[0]++);
        BufferedImage img = new BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB);
        Runnable paint = () -> {
            map.setSize(400, 300);
            java.awt.Graphics2D g = img.createGraphics();
            map.printAll(g);
            g.dispose();
        };
        javax.swing.SwingUtilities.invokeAndWait(paint);
        assertEquals("MAP SLOWED UNTIL 22:40 - A DRONE MAY BE FLYING", map.chipText);
        java.awt.Rectangle chip = map.heldChip;
        assertNotNull(chip, "the chip is where a click finds it");
        javax.swing.SwingUtilities.invokeAndWait(() -> click(map, chip.x + chip.width / 2, chip.y + chip.height / 2));
        assertEquals(1, asked[0], "a click on it: IT'S DOWN - RESUME asked");
        javax.swing.SwingUtilities.invokeAndWait(() -> click(map, 20, 250));
        assertEquals(1, asked[0], "a click elsewhere on the map: not");
        javax.swing.SwingUtilities.invokeAndWait(paint);
        assertTrue(map.chipText.startsWith("MAP SLOWED"), "the click itself ends no hold: " + map.chipText);
        held[0] = false;
        long end = System.currentTimeMillis() + 5000;
        do {
            javax.swing.SwingUtilities.invokeAndWait(paint);
            Thread.sleep(50);
        } while (map.heldChip != null && System.currentTimeMillis() < end);
        assertNull(map.heldChip, "the hold over: no chip to click");
        assertEquals(MapView.HELD_TEXT, MapView.heldText(null), "armed now (no end yet): as before");
    }

    /**
     * 2026-11-26, the pilot: "Make the mini name tag disappear when also hovering above and close to the name tag and the
     * drone in the map." The picked drone's small name goes while the cursor is on it or within NAME_BOX_PX of it - far
     * from its drone, where it stayed before - and over its drone as before; back once the cursor has left both.
     */
    @Test
    void thePickedDronesNameGoesWhileTheCursorIsOnIt(@TempDir Path dir) {
        MapView map = new MapView(new TileCache(dir, "test", false));
        map.setSize(640, 400);
        double[] lima = map.toLatLon(300, 150);
        map.setNetDrones(java.util.List.of(new MapView.NetDrone("MobileLima", lima[0], lima[1], "STANDBY", MapView.Kind.STANDBY, false, null)),
                (n, w) -> { });
        map.highlight("MobileLima");
        assertTrue(pickedName(map) > 5, "nothing near it: the name shows");
        // the name's box as painted (the map's own font, smoothed)
        java.awt.FontMetrics fm = Theme.smooth(new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB).createGraphics()).getFontMetrics(Theme.headingFont(11f));
        java.awt.Rectangle name = MapView.nameTag(fm, 300, 150, "Drone Lima", 640);
        int midX = (int) name.getCenterX(), midY = (int) name.getCenterY();
        assertTrue(midX - 300 > MapView.NAME_NEAR_PX + 20, "its middle well clear of the drone: " + midX);

        move(map, midX, midY);
        assertEquals(0, pickedName(map), "the cursor on the name: gone");
        move(map, name.x + name.width + MapView.NAME_BOX_PX - 2, midY);
        assertEquals(0, pickedName(map), "just past its end, in the margin");
        move(map, midX, name.y + name.height + MapView.NAME_BOX_PX - 2);
        assertEquals(0, pickedName(map), "just under it");
        move(map, 306, 150);
        assertEquals(0, pickedName(map), "on along to its drone: still gone");
        move(map, name.x + name.width + MapView.NAME_BOX_PX + 3, midY);
        assertTrue(pickedName(map) > 5, "off the name and the drone: back");
        move(map, midX, name.y - MapView.NAME_BOX_PX - 3);
        assertTrue(pickedName(map) > 5, "above it, clear: shown");
        move(map, midX, midY);
        assertEquals(0, pickedName(map));
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_EXITED, 0, 0, 700, 150, 0, false, MouseEvent.NOBUTTON));
        assertTrue(pickedName(map) > 5, "the mouse off the map: back");

        // the rule on its own
        java.awt.geom.Point2D at = new java.awt.geom.Point2D.Double(300, 150);
        assertTrue(MapView.cursorHides(name, at, new java.awt.Point(midX, midY)));
        assertTrue(MapView.nameHidden(name, null, at, new java.awt.Point(name.x + 1, name.y + 1)), "on its corner");
        assertTrue(MapView.cursorHides(name, null, new java.awt.Point(name.x - MapView.NAME_BOX_PX, midY)), "the margin on its left too");
        assertFalse(MapView.nameHidden(name, null, at, new java.awt.Point(name.x + name.width + MapView.NAME_BOX_PX + 1, midY)));
        assertTrue(MapView.cursorHides(null, at, new java.awt.Point(300, 150 + MapView.NAME_NEAR_PX)), "at its drone, as before");
        assertFalse(MapView.cursorHides(name, at, null), "the cursor off the map");
    }

    /**
     * 2026-11-26, the pilot: "Make the drone icons be always on top in the map. and the piloted drone is above everything
     * else." A drone's sign over a flight line and over the guided point (which stood over the signs); the drone flown
     * here over another drone and over an overwatch alert at its very place (the alert stood over it).
     */
    @Test
    void theDronesSignsAreOverTheMapAndTheFlownOneOverEveryOther(@TempDir Path dir) {
        MapView map = new MapView(new TileCache(dir, "test", false));
        map.setSize(400, 300);
        map.centreOn(59.9149, 10.7542, 16); // no first-fix centring after this: the places stay where they are put
        long now = System.currentTimeMillis();
        double[] a = map.toLatLon(40, 100), b = map.toLatLon(360, 100), standby = map.toLatLon(100, 100), flown = map.toLatLon(260, 200);
        FlightTrack other = new FlightTrack(null), line = new FlightTrack(null);
        other.sample(fix(map.toLatLon(40, 260)[0], map.toLatLon(40, 260)[1], now - 9000), true);
        other.sample(fix(map.toLatLon(80, 260)[0], map.toLatLon(80, 260)[1], now - 8000), true);
        line.sample(fix(a[0], a[1], now - 7000), true);
        line.sample(fix(b[0], b[1], now - 6000), true);
        // the second kept flight is purple: a line through the standby drone's sign
        map.setKept(java.util.List.of(new MapView.Kept("A", other.points()), new MapView.Kept("B", line.points())), i -> { }, () -> { });
        map.setNetDrones(java.util.List.of(new MapView.NetDrone("MobileKilo", standby[0], standby[1], "STANDBY", MapView.Kind.STANDBY, false, null)),
                (n, w) -> { });
        map.setGuided(new MapView.GuidedHost() { // the guided point right on it
            public String drone() {
                return null;
            }

            public double[] point() {
                return new double[]{standby[0], standby[1], 50};
            }

            public void here(String drone, double lat, double lon) {
            }

            public void changeHeight() {
            }
        });
        BufferedImage img = map.snapshot(400, 300);
        assertTrue(near(img, 0xba68c8, 30) > 100, "the purple line is drawn: " + near(img, 0xba68c8, 30));
        assertEquals(0, nearAround(img, 100, 100, 6, 0xba68c8, 30), "the sign over the flight line");
        assertTrue(nearAround(img, 100, 100, 16, MapView.GUIDED_COLOR.getRGB() & 0xffffff, 40) > 10, "the guided cross shows round it");
        assertEquals(0, nearAround(img, 100, 100, 7, MapView.GUIDED_COLOR.getRGB() & 0xffffff, 40), "the sign over the guided cross");

        // the drone flown here, another drone on its very place, then an overwatch alert there too
        FlightTrack track = new FlightTrack(null);
        track.sample(fix(flown[0], flown[1], now), true);
        map.update(track, fix(flown[0], flown[1], now), 0, false, true);
        map.setNetDrones(java.util.List.of(new MapView.NetDrone("MobileLima", flown[0], flown[1], "STANDBY", MapView.Kind.STANDBY, false, null)),
                (n, w) -> { });
        BufferedImage both = map.snapshot(400, 300);
        assertTrue(greenish(both, 260, 200, 12) > 10, "the other drone's green round the flown one: " + greenish(both, 260, 200, 12));
        assertEquals(0, greenish(both, 260, 200, 2.5), "the flown drone's blue over it");
        assertTrue(bluish(both, 260, 200, 2.5) > 10, "blue in the middle: " + bluish(both, 260, 200, 2.5));
        map.setNetDrones(java.util.List.of(), (n, w) -> { });
        map.setOverwatchMarks(java.util.List.of(new MapView.OverwatchMark("MobileMike", flown[0], flown[1], null, Double.NaN, true, false, null)));
        BufferedImage alert = map.snapshot(400, 300);
        assertTrue(reddish(alert, 260, 200, 12) > 10, "the alert's disc round it: " + reddish(alert, 260, 200, 12));
        assertEquals(0, reddish(alert, 260, 200, 2.5), "the flown drone over the alert");
        assertTrue(bluish(alert, 260, 200, 2.5) > 10);
    }

    /** Pixels within r of (x, y) near rgb (each channel within tol). */
    private static int nearAround(BufferedImage img, int x, int y, double r, int rgb, int tol) {
        int n = 0;
        for (int yy = (int) (y - r); yy <= y + r; yy++) {
            for (int xx = (int) (x - r); xx <= x + r; xx++) {
                if (Math.hypot(xx - x, yy - y) > r) continue;
                int c = img.getRGB(xx, yy);
                if (Math.abs(((c >> 16) & 255) - ((rgb >> 16) & 255)) <= tol && Math.abs(((c >> 8) & 255) - ((rgb >> 8) & 255)) <= tol
                        && Math.abs((c & 255) - (rgb & 255)) <= tol) n++;
            }
        }
        return n;
    }

    /** Pixels within r of (x, y) far redder than blue (an alert's, a lost drone's). */
    private static int reddish(BufferedImage img, int x, int y, double r) {
        return around(img, x, y, r, c -> ((c >> 16) & 255) - (c & 255) > 60);
    }

    /** Pixels within r of (x, y) far greener than blue (a standby drone's). */
    private static int greenish(BufferedImage img, int x, int y, double r) {
        return around(img, x, y, r, c -> ((c >> 8) & 255) - (c & 255) > 50);
    }

    /** Pixels within r of (x, y) far bluer than red (the flown drone's). */
    private static int bluish(BufferedImage img, int x, int y, double r) {
        return around(img, x, y, r, c -> (c & 255) - ((c >> 16) & 255) > 60);
    }

    private static int around(BufferedImage img, int x, int y, double r, java.util.function.IntPredicate is) {
        int n = 0;
        for (int yy = (int) Math.floor(y - r); yy <= y + r; yy++) {
            for (int xx = (int) Math.floor(x - r); xx <= x + r; xx++) {
                if (Math.hypot(xx - x, yy - y) <= r && is.test(img.getRGB(xx, yy))) n++;
            }
        }
        return n;
    }

    /**
     * 2026-11-26, the pilot: "The traces say mobileX have them only say droneX and only while a mouse cursor is hovering
     * above a flight trace." No name on a kept flight's line; the cursor on it (within TRACE_PX): its drone as the map
     * names it, beside the cursor; off it: gone. An earlier flight from PREVIOUS FLIGHTS the same way, with its date.
     */
    @Test
    void aFlightLineIsNamedOnlyWhileTheCursorIsOnIt(@TempDir Path dir) throws InterruptedException {
        assertEquals("Drone Alpha", MapView.traceName("MobileAlpha 22:41"));
        assertEquals("Drone Alpha", MapView.traceName("MobileAlpha"));
        assertEquals("Flight 3", MapView.traceName("Flight 3"), "no drone known: as it was");
        assertEquals("PCBravo", MapView.traceName("PCBravo 09:05"), "a name without Mobile: as it is, no time");
        assertNull(MapView.traceName(null));

        // 2026-12-04: settled - the cache's first try also adds SAVED TILES ONLY to the line at the bottom, under the
        // pictures' compared part (182 px when it came between "bare" and the next on a busy machine)
        MapView map = settledMap(dir);
        map.setSize(400, 300);
        map.centreOn(59.9149, 10.7542, 16);
        long now = System.currentTimeMillis();
        double[] a = map.toLatLon(60, 150), b = map.toLatLon(340, 150);
        FlightTrack flight = new FlightTrack(null);
        flight.sample(fix(a[0], a[1], now - 9000), true);
        flight.sample(fix(b[0], b[1], now - 8000), true);
        map.setKept(java.util.List.of(new MapView.Kept(null, flight.points())), i -> { }, () -> { });
        BufferedImage bare = map.snapshot(400, 300);
        map.setKept(java.util.List.of(new MapView.Kept("MobileAlpha 22:41", flight.points())), i -> { }, () -> { });
        // (the map under the top chips: LOADING MAP's dot turns from one picture to the next)
        java.awt.Rectangle below = new java.awt.Rectangle(0, 90, 400, 190);
        BufferedImage idle = map.snapshot(400, 300);
        assertNull(map.traceLabelShown, "nobody on the line: no name");
        assertEquals(0, differ(bare, idle, below), "not at its end either (it said MobileAlpha 22:41 there)");

        move(map, 200, 150 + MapView.TRACE_PX - 2);
        BufferedImage on = map.snapshot(400, 300);
        assertEquals("Drone Alpha", map.traceLabelShown, "the cursor on the line: its drone");
        assertTrue(differ(bare, on, new java.awt.Rectangle(205, 110, 120, 35)) > 40, "up and to the right of the cursor");
        move(map, 230, 151); // along the line: it stays where it came up
        BufferedImage along = map.snapshot(400, 300);
        assertEquals("Drone Alpha", map.traceLabelShown);
        assertEquals(0, differ(on, along, below), "it stands where it came up");
        move(map, 200, 150 + MapView.TRACE_PX + 12);
        BufferedImage off = map.snapshot(400, 300);
        assertNull(map.traceLabelShown, "off the line: gone");
        assertEquals(0, differ(bare, off, below));
        move(map, 200, 150);
        map.snapshot(400, 300);
        assertEquals("Drone Alpha", map.traceLabelShown);
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_EXITED, 0, 0, 500, 150, 0, false, MouseEvent.NOBUTTON));
        map.snapshot(400, 300);
        assertNull(map.traceLabelShown, "the mouse off the map: gone");

        // FLIGHT TRACKS off: no line, no name
        move(map, 200, 150);
        map.setTracksShown(false);
        map.snapshot(400, 300);
        assertNull(map.traceLabelShown);
        move(map, 201, 150);
        map.snapshot(400, 300);
        assertNull(map.traceLabelShown);
        map.setTracksShown(true);

        // an earlier flight from PREVIOUS FLIGHTS: its date, only on it
        map.setKept(java.util.List.of(), i -> { }, () -> { });
        double[] c = map.toLatLon(200, 60), d = map.toLatLon(200, 260);
        FlightTrack old = new FlightTrack(null);
        old.sample(fix(c[0], c[1], now - 5000), true);
        old.sample(fix(d[0], d[1], now - 4000), true);
        map.setOldTrack(old.points(), "2026-11-01 10:00");
        move(map, 120, 200);
        map.snapshot(400, 300);
        assertNull(map.traceLabelShown);
        move(map, 202, 200);
        map.snapshot(400, 300);
        assertEquals("2026-11-01 10:00", map.traceLabelShown);
    }

    /**
     * 2026-11-26, the pilot: "Include a new flight trace that follows as a flight path that slowly disappears" (Q-93: the
     * last 60 s). Behind each drone a thin line in its sign's colour, from the places its sign was drawn at: full at the
     * drone, fainter the older, gone past PATH_MS (and dropped from memory). FLIGHT PATHS off hides it; never in EXPORT.
     */
    @Test
    void aDronesPathFadesWithAgeAndGoesAfterAMinute(@TempDir Path dir) {
        assertEquals(60_000, MapView.PATH_MS);
        assertEquals(1, MapView.pathFade(0), 0);
        assertEquals(0.5, MapView.pathFade(30_000), 1e-9);
        assertEquals(0, MapView.pathFade(60_000), 0);
        assertEquals(0, MapView.pathFade(90_000), 0);

        MapView map = new MapView(new TileCache(dir, "test", false));
        long[] now = {5_000_000};
        map.pathClock = () -> now[0];
        map.setSize(400, 300);
        map.centreOn(59.9149, 10.7542, 16);
        assertTrue(map.pathsShown(), "on at first");
        // MobileAlpha flies east along y = 150, from x = 40 to x = 360: 40 px every 5 s, 40 s in all
        for (int i = 0; i <= 8; i++) {
            if (i > 0) now[0] += 5_000;
            alphaAt(map, 40 + 40 * i, 150);
        }
        alphaAt(map, 360, 150); // the same place again: no new point
        assertEquals(9, map.pathOf("MobileAlpha").size());
        assertEquals(9, map.pathOf("mobilealpha").size(), "by its name, any case");
        BufferedImage img = map.snapshot(400, 300);
        int[] x = {60, 140, 220, 300, 335};
        int[] seen = new int[x.length];
        for (int i = 0; i < x.length; i++) seen[i] = blueness(img, x[i], 150);
        assertTrue(seen[4] > 110, "full near the drone: " + java.util.Arrays.toString(seen));
        for (int i = 1; i < x.length; i++) assertTrue(seen[i] > seen[i - 1] + 8, "fainter the older: " + java.util.Arrays.toString(seen));
        assertTrue(seen[0] < seen[4] / 2, "its end, 37 s old: " + java.util.Arrays.toString(seen));
        assertTrue(blueness(img, 200, 120) < 10, "thin: nothing 30 px off it");

        // no new place for 25 s (65 s after the first): it fades as it is painted, all of it - no timer, no new place
        now[0] += 25_000;
        BufferedImage later = map.snapshot(400, 300);
        assertTrue(blueness(later, 335, 150) < seen[4] - 30, "fainter without a new place: " + blueness(later, 335, 150));
        assertTrue(blueness(later, 60, 150) < 10, "its oldest leg past a minute: gone - " + blueness(later, 60, 150));
        // on again, 65 s after the first place: that one is dropped, the second (60 s old) and the rest stay
        alphaAt(map, 360, 170);
        java.util.List<double[]> path = map.pathOf("MobileAlpha");
        assertEquals(9, path.size(), "the first place dropped, the new one on");
        double[] second = map.toLatLon(80, 150);
        assertEquals(second[1], path.get(0)[1], 1e-9, "the oldest now the second place");
        // a minute and more with nothing new: nothing left to draw, nothing kept
        now[0] += 61_000;
        BufferedImage gone = map.snapshot(400, 300);
        for (int xx : x) assertTrue(blueness(gone, xx, 150) < 10, "gone at " + xx + ": " + blueness(gone, xx, 150));
        assertTrue(map.pathOf("MobileAlpha").isEmpty());

        // FLIGHT PATHS off: hidden, still kept; on: back
        for (int i = 0; i <= 4; i++) {
            now[0] += 5_000;
            alphaAt(map, 40 + 80 * i, 150);
        }
        assertTrue(blueness(map.snapshot(400, 300), 300, 150) > 60);
        map.setPathsShown(false);
        assertFalse(map.pathsShown());
        assertTrue(blueness(map.snapshot(400, 300), 300, 150) < 10, "off: no path");
        assertEquals(5, map.pathOf("MobileAlpha").size(), "hidden, not forgotten");
        map.setPathsShown(true);
        assertTrue(blueness(map.snapshot(400, 300), 300, 150) > 60, "on again");
        assertTrue(blueness(map.picture(400, 300), 300, 150) < 10, "not in an EXPORT picture");

        // gone from the map: its path with it
        map.setNetDrones(java.util.List.of(), (n, w) -> { });
        assertTrue(map.pathOf("MobileAlpha").isEmpty());

        // ten places a second: one kept about every PATH_STEP_MS, the newest where the drone is now
        for (int i = 0; i <= 10; i++) {
            double[] at = map.toLatLon(40 + 10 * i, 260);
            map.setNetDrones(java.util.List.of(new MapView.NetDrone("MobileBravo", at[0], at[1], "FLYING", MapView.Kind.ACTIVE, false, null)),
                    (n, w) -> { });
            if (i < 10) now[0] += 100;
        }
        java.util.List<double[]> quick = map.pathOf("MobileBravo");
        assertTrue(quick.size() >= 4 && quick.size() <= 6, "a place about every 250 ms, not 11: " + quick.size());
        assertEquals(map.toLatLon(140, 260)[1], quick.get(quick.size() - 1)[1], 1e-9, "the newest where it is now");
        assertEquals(map.toLatLon(40, 260)[1], quick.get(0)[1], 1e-9, "the first kept");
        map.setNetDrones(java.util.List.of(), (n, w) -> { });

        // the drone flown here: its track's newest places; another flight starts afresh
        FlightTrack track = new FlightTrack(null);
        long t = System.currentTimeMillis();
        for (int i = 0; i < 3; i++) {
            double[] at = map.toLatLon(60 + 100 * i, 220);
            track.sample(fix(at[0], at[1], t + i * 1000L), true);
            map.update(track, fix(at[0], at[1], t + i * 1000L), 90, false, true);
            now[0] += 1_000;
        }
        assertEquals(3, map.pathOf(null).size());
        assertTrue(blueness(map.snapshot(400, 300), 200, 220) > 60, "the flown drone's path in its blue");
        map.update(new FlightTrack(null), null, -1, false, true);
        assertTrue(map.pathOf(null).isEmpty(), "another flight: afresh");
    }

    /** MobileAlpha, flying, where (x, y) is now. */
    private static void alphaAt(MapView map, int x, int y) {
        double[] at = map.toLatLon(x, y);
        map.setNetDrones(java.util.List.of(new MapView.NetDrone("MobileAlpha", at[0], at[1], "FLYING", MapView.Kind.ACTIVE, false, null)),
                (n, w) -> { });
    }

    /** The most blue over red (b - r) round (x, y), 4 px up and down: how strong a blue line is there. */
    private static int blueness(BufferedImage img, int x, int y) {
        int best = -255;
        for (int yy = y - 4; yy <= y + 4; yy++) {
            int c = img.getRGB(x, yy);
            best = Math.max(best, (c & 255) - ((c >> 16) & 255));
        }
        return best;
    }

    private static void click(MapView map, int x, int y) {
        map.dispatchEvent(new java.awt.event.MouseEvent(map, java.awt.event.MouseEvent.MOUSE_PRESSED, 0, java.awt.event.InputEvent.BUTTON1_DOWN_MASK, x, y, 1, false, java.awt.event.MouseEvent.BUTTON1));
        map.dispatchEvent(new java.awt.event.MouseEvent(map, java.awt.event.MouseEvent.MOUSE_RELEASED, 0, 0, x, y, 1, false, java.awt.event.MouseEvent.BUTTON1));
        map.dispatchEvent(new java.awt.event.MouseEvent(map, java.awt.event.MouseEvent.MOUSE_CLICKED, 0, 0, x, y, 1, false, java.awt.event.MouseEvent.BUTTON1));
    }

    /** 2026-11-26 (the pilot): a follower's flight path is not the flown drone's blue; other drones' paths as their signs. */
    @Test
    void aFollowersPathIsNotThePilotedDronesColour() {
        MapView.NetDrone d = new MapView.NetDrone("MobileMike", 59.9439, 10.7562, "IN GROUP", MapView.Kind.ACTIVE, false, null);
        java.awt.Color follower = MapView.pathColor(d, DroneIcons.Sign.FOLLOWER);
        assertNotEquals(DroneIcons.Sign.FLOWN.color(), follower, "a follower's path apart from the flown drone's");
        assertEquals(MapView.FOLLOWER_PATH_COLOR, follower);
        assertEquals(DroneIcons.Sign.ACTIVE.color(), MapView.pathColor(d, DroneIcons.Sign.ACTIVE), "another drone's path in its sign's colour");
    }

    // ------------------------------------------------------------------ 2026-12-01: the pilot's answers

    /**
     * 2026-12-01 (Q-93, the pilot: "60s_all" - "the follower drones have a different colour and are more transparent"):
     * every drone's path is its last minute; a follower's in its own lilac and fainter - a wedge's followers read as one
     * faint band, the other drones' lines as before. Before, a follower's path was as opaque as any.
     */
    @Test
    void aFollowersPathIsFainterThanAnotherDronesTheSameMinuteLong(@TempDir Path dir) {
        assertEquals(60_000, MapView.PATH_MS, "the last 60 s");
        assertEquals(MapView.FOLLOWER_PATH_ALPHA, MapView.pathAlpha(DroneIcons.Sign.FOLLOWER), 0);
        assertEquals(1, MapView.pathAlpha(DroneIcons.Sign.ACTIVE), 0);
        assertTrue(MapView.FOLLOWER_PATH_ALPHA <= 0.5, "more transparent: " + MapView.FOLLOWER_PATH_ALPHA);

        MapView map = new MapView(new TileCache(dir, "test", false));
        long[] now = {5_000_000};
        map.pathClock = () -> now[0];
        map.setSize(400, 300);
        map.centreOn(59.9149, 10.7542, 16);
        BufferedImage empty = map.snapshot(400, 300);
        // MobileMike follows in the group (y = 100), MobileLima flies alone (y = 200): both east, 40 px every 5 s
        for (int i = 0; i <= 8; i++) {
            if (i > 0) now[0] += 5_000;
            double[] mike = map.toLatLon(40 + 40 * i, 100), lima = map.toLatLon(40 + 40 * i, 200);
            map.setNetDrones(java.util.List.of(
                    new MapView.NetDrone("MobileMike", mike[0], mike[1], "IN GROUP", MapView.Kind.ACTIVE, false, null, null, Double.NaN, false, false, true),
                    new MapView.NetDrone("MobileLima", lima[0], lima[1], "FLYING", MapView.Kind.ACTIVE, false, null)), (n, w) -> { });
        }
        MapView.NetDrone mikeNow = map.netDrones().get(0), limaNow = map.netDrones().get(1);
        assertEquals(DroneIcons.Sign.FOLLOWER, mikeNow.sign());
        assertEquals(MapView.FOLLOWER_PATH_COLOR, MapView.pathColor(mikeNow, mikeNow.sign()), "its own colour, as before");
        assertEquals(9, map.pathOf("MobileMike").size(), "a follower's minute is kept as any drone's");
        BufferedImage img = map.snapshot(400, 300);
        int mikeRgb = MapView.pathColor(mikeNow, mikeNow.sign()).getRGB(), limaRgb = MapView.pathColor(limaNow, limaNow.sign()).getRGB();
        double follower = opacity(img, 330, 100, mikeRgb, empty.getRGB(330, 100));
        double alone = opacity(img, 330, 200, limaRgb, empty.getRGB(330, 200));
        String said = String.format(java.util.Locale.ROOT, "the follower's newest leg %.2f opaque, the other drone's %.2f", follower, alone);
        assertTrue(alone > 0.75, said);
        assertTrue(follower > 0.2, "still there: " + said);
        assertTrue(follower < 0.6 && follower < 0.7 * alone, "fainter: " + said);
        double older = opacity(img, 140, 100, mikeRgb, empty.getRGB(140, 100));
        assertTrue(older < follower, "and it fades with age as any: " + older + " 25 s back, " + follower + " now");
    }

    /**
     * How opaque a line of colour rgb over bg is at (x, y), 4 px up and down: the most of the way from bg to rgb, in the
     * channel where they differ most (0: none of it, 1: the colour itself).
     */
    private static double opacity(BufferedImage img, int x, int y, int rgb, int bg) {
        int shift = 0, most = -1;
        for (int s = 0; s <= 16; s += 8) {
            int d = Math.abs(((rgb >> s) & 255) - ((bg >> s) & 255));
            if (d > most) {
                most = d;
                shift = s;
            }
        }
        double c = (rgb >> shift) & 255, b = (bg >> shift) & 255, best = 0;
        for (int yy = y - 4; yy <= y + 4; yy++) best = Math.max(best, (((img.getRGB(x, yy) >> shift) & 255) - b) / (c - b));
        return best;
    }

    /**
     * 2026-12-01 (Q-91, F-198; the pilot: "hide"): an overwatch alert's name ('OVERWATCH x - MOTION') stood 6 - 8 px over
     * the bottom of its own drone's detailed tag when that drone was hovered. Its drone hovered, the name goes - its red
     * disc stays; another drone hovered, or none, the name is there.
     */
    @Test
    void anAlertsNameGoesWhileItsOwnDroneIsHovered(@TempDir Path dir) {
        MapView map = new MapView(new TileCache(dir, "test", false));
        map.setSize(640, 400);
        double[] mike = map.toLatLon(200, 150), lima = map.toLatLon(200, 320);
        map.setNetDrones(java.util.List.of(
                new MapView.NetDrone("MobileMike", mike[0], mike[1], "OVERWATCH", MapView.Kind.OVERWATCH, false, null),
                new MapView.NetDrone("MobileLima", lima[0], lima[1], "STANDBY", MapView.Kind.STANDBY, false, null)), (n, w) -> { });
        map.setOverwatchMarks(java.util.List.of(new MapView.OverwatchMark("MobileMike", mike[0], mike[1], null, Double.NaN, true, false,
                "OVERWATCH MIKE - MOTION")));
        int shown = alertName(map.snapshot(640, 400), 200, 150);
        assertTrue(shown > 20, "nothing hovered: its name shows - " + shown);

        move(map, 200, 150);
        BufferedImage hovered = map.snapshot(640, 400);
        assertNotNull(map.tagArea(), "its detailed tag");
        assertEquals(0, alertName(hovered, 200, 150), "its own drone hovered: its name goes");
        assertTrue(reddish(hovered, 200, 150, 9) > 10, "its alert's disc stays: " + reddish(hovered, 200, 150, 9));

        move(map, 200, 320);
        assertTrue(alertName(map.snapshot(640, 400), 200, 150) > 20, "another drone hovered: its name shows");
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_EXITED, 0, 0, 700, 150, 0, false, MouseEvent.NOBUTTON));
        assertTrue(alertName(map.snapshot(640, 400), 200, 150) > 20, "the mouse off the map: its name shows");
    }

    /**
     * The alert name's red letters for its drone at (x, y): right of and under it, past its rings' reach (40 px) and past
     * where its drone's detailed tag ends - what the tag doesn't cover.
     */
    private static int alertName(BufferedImage img, int x, int y) {
        int n = 0;
        for (int yy = y + 10; yy <= y + 28; yy++) {
            for (int xx = x + 100; xx <= x + 190; xx++) {
                int c = img.getRGB(xx, yy), r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                if (r > 150 && r - g > 70 && r - b > 70) n++;
            }
        }
        return n;
    }

    /**
     * 2026-12-01 (Q-106, F-244; the pilot: "ring"): a click on a drone's sign rings it and shows its small name, as a pick
     * in FLEET does - and still chooses it in the PHONE list and FLEET. Before, the map stayed as it was.
     */
    @Test
    void aClickOnADronesSignRingsItAndShowsItsName(@TempDir Path dir) {
        MapView map = new MapView(new TileCache(dir, "test", false));
        map.setSize(640, 400);
        double[] lima = map.toLatLon(300, 150);
        map.setNetDrones(java.util.List.of(new MapView.NetDrone("MobileLima", lima[0], lima[1], "STANDBY", MapView.Kind.STANDBY, false, null)),
                (n, w) -> { });
        java.util.List<String> picked = new java.util.ArrayList<>();
        map.setOnDronePicked(picked::add);
        int before = ring(map.snapshot(640, 400), 300, 150);
        assertNull(map.highlighted());

        click(map, 300, 150);
        assertEquals(java.util.List.of("MobileLima"), picked, "chosen in the PHONE list and FLEET, as before");
        assertEquals("MobileLima", map.highlighted(), "picked on the map as in FLEET");
        move(map, 560, 380); // the cursor off it: nothing hides its name
        BufferedImage img = map.snapshot(640, 400);
        assertTrue(ring(img, 300, 150) > before + 30, "its ring: " + ring(img, 300, 150) + " white px, " + before + " before");
        assertTrue(pickedName(map) > 5, "its small name");

        click(map, 100, 330); // a click elsewhere on the map: nothing else picked, the ring stays as FLEET's does
        assertEquals("MobileLima", map.highlighted());
        assertEquals(1, picked.size());
    }

    /** White pixels on the picked drone's ring round (x, y): 14 - 16 px out. */
    private static int ring(BufferedImage img, int x, int y) {
        int n = 0;
        for (int yy = y - 17; yy <= y + 17; yy++) {
            for (int xx = x - 17; xx <= x + 17; xx++) {
                double d = Math.hypot(xx - x, yy - y);
                int c = img.getRGB(xx, yy);
                if (d >= 14 && d <= 16 && ((c >> 16) & 255) > 230 && ((c >> 8) & 255) > 230 && (c & 255) > 230) n++;
            }
        }
        return n;
    }

    /**
     * 2026-12-01 (Q-74, F-169; the pilot: "mark" - "don't hover here" for the lead): a cut-off drone's landing spot, as the
     * group's picture has it, is marked on the map in the keep-out red - the group's label hidden or not; none without one.
     */
    @Test
    void aCutOffDronesLandingSpotIsMarked(@TempDir Path dir) {
        MapView map = new MapView(new TileCache(dir, "test", false));
        map.setSize(400, 300);
        map.centreOn(59.9149, 10.7542, 16);
        double[] centre = map.toLatLon(200, 150), spot = map.toLatLon(330, 240);
        map.setGroup(new de.droiddrone.pc.air.GroupLink.Picture(centre[0], centre[1], 0, java.util.List.of(), 20, 70, 40, 3, "MobileAlpha"));
        int red = MapGroupLayer.KEEP_OUT.getRGB() & 0xffffff;
        assertEquals(0, nearAround(map.snapshot(400, 300), 330, 240, 10, red, 40), "nobody cut off: no mark");

        map.setGroup(new de.droiddrone.pc.air.GroupLink.Picture(centre[0], centre[1], 0, java.util.List.of(), 20, 70, 40, 3, "MobileAlpha",
                java.util.Map.of("MobileBravo", spot)));
        BufferedImage img = map.snapshot(400, 300);
        int mark = nearAround(img, 330, 240, 10, red, 40);
        assertTrue(mark > 25, "its mark: " + mark + " px");
        assertTrue(nearAround(img, 330, 240, 2.5, red, 40) > 2, "its arrow down in the middle");
        assertEquals(0, nearAround(img, 330, 240, 30, red, 40) - mark, "small: nothing of it past 10 px");
        assertEquals(1, map.group().landing().size());
        assertTrue(nearAround(map.picture(400, 300), 330, 240, 10, red, 40) > 25, "in EXPORT's picture too (the group is)");
    }
}
