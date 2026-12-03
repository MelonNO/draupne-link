package de.droiddrone.pc.gui;

import de.droiddrone.pc.video.VideoPipeline;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.awt.Graphics2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class OsdLayoutTest {
    /** The OSD as it was before it could be changed (plus 1.0.27's picture age, sticks age and status line): these on, the extras off. */
    private static final Set<OsdElement> STANDARD = Set.of(OsdElement.CROSSHAIR, OsdElement.HORIZON, OsdElement.PINS, OsdElement.HEADING,
            OsdElement.BATTERY, OsdElement.EFFICIENCY, OsdElement.PING, OsdElement.NETWORK, OsdElement.VIDEO, OsdElement.PHONE_BATTERY,
            OsdElement.BANNER, // round 11 (the pilot: "Age sticks from OSD"): PICTURE_AGE and STICKS_AGE off by default
            OsdElement.ARMED, OsdElement.FLIGHT_MODE, OsdElement.FLY_TIME, OsdElement.CORE_TEMP, OsdElement.GPS_SATS,
            OsdElement.SPEED, OsdElement.ALTITUDE, OsdElement.HOME, OsdElement.WARNINGS, OsdElement.DEBUG,
            // fleet GU-5 / GU-6: the critical ones and the launch views - drawn only while there is something to say
            OsdElement.TRAFFIC, OsdElement.HOME_NOW, OsdElement.LEAD_DOWN, OsdElement.MINI_VIEWS,
            // 2026-11-24: the formation over the compass, the group's landings, the arrow to the formation - the same
            OsdElement.FORMATION, OsdElement.LANDING, OsdElement.GROUP_ARROW);

    @Test
    void defaultsAreTheStandardOsdWithTheExtrasOff() {
        OsdLayout d = OsdLayout.defaults();
        for (OsdElement e : OsdElement.values()) assertEquals(STANDARD.contains(e), d.isOn(e), e.name());
    }

    @Test
    void alignmentFollowsTheThirdOfThePicture() {
        assertEquals(OsdLayout.Align.LEFT, OsdLayout.defaults().get(OsdElement.BATTERY).align());
        assertEquals(OsdLayout.Align.RIGHT, OsdLayout.defaults().get(OsdElement.PING).align());
        assertEquals(OsdLayout.Align.CENTER, OsdLayout.defaults().get(OsdElement.WARNINGS).align());
        assertEquals(OsdLayout.Align.CENTER, OsdLayout.defaults().get(OsdElement.STICKS_LEFT).align());
        assertEquals(OsdLayout.Align.LEFT, OsdLayout.defaults().get(OsdElement.CORE_TEMP).align());
    }

    @Test
    void savedAndLoadedAgain() {
        OsdLayout l = OsdLayout.defaults()
                .with(OsdElement.THROTTLE, new OsdLayout.Placement(true, 0.25, 0.5))
                .with(OsdElement.DEBUG, new OsdLayout.Placement(false, 0.5, 0.98));
        Map<String, String> file = new HashMap<>(l.toSettings());
        OsdLayout back = OsdLayout.load(file::get);
        assertTrue(back.isOn(OsdElement.THROTTLE));
        assertEquals(0.25, back.get(OsdElement.THROTTLE).x(), 1e-5);
        assertEquals(0.5, back.get(OsdElement.THROTTLE).y(), 1e-5);
        assertFalse(back.isOn(OsdElement.DEBUG));
        assertEquals("on,0.25000,0.50000", file.get("osd.throttle"));
    }

    @Test
    void missingOrBrokenEntriesMeanTheDefault() {
        Map<String, String> file = Map.of("osd.battery", "maybe,0.1,0.1", "osd.ping", "on,2.0,0.1", "osd.network", "off,abc,0.1",
                "osd.video", "");
        OsdLayout l = OsdLayout.load(k -> file.getOrDefault(k, ""));
        assertEquals(OsdLayout.defaults(), l);
    }

    @Test
    void warningsCantBeTurnedOffAndTheCrosshairCantMove() {
        OsdLayout l = OsdLayout.defaults()
                .with(OsdElement.WARNINGS, new OsdLayout.Placement(false, 0.5, 0.3))
                .with(OsdElement.CROSSHAIR, new OsdLayout.Placement(true, 0.1, 0.1));
        assertTrue(l.isOn(OsdElement.WARNINGS), "warnings stay on");
        assertEquals(0.3, l.get(OsdElement.WARNINGS).y(), 1e-9, "but move");
        assertEquals(0.5, l.get(OsdElement.CROSSHAIR).x(), 1e-9);
        OsdLayout loaded = OsdLayout.load(Map.of("osd.warnings", "off,0.5,0.66")::get);
        assertTrue(loaded.isOn(OsdElement.WARNINGS), "not from a hand-edited settings file either");
    }

    @Test
    void warningsPlacedLowStayInThePicture() {
        OsdLayout low = OsdLayout.defaults().with(OsdElement.WARNINGS, new OsdLayout.Placement(true, 0.5, 0.97));
        OsdRenderer.Data sample = new OsdPreview().data();
        // the longest block: two warnings and the two lines about the lost flight controller
        OsdRenderer.Data d = new OsdRenderer.Data(true, true, 42, false, true, sample.telemetry(), sample.video(), false, null,
                sample.channels(), false, false, false, false, null, false, null, false);
        BufferedImage img = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        Map<OsdElement, Rectangle2D> bounds = new EnumMap<>(OsdElement.class);
        new OsdRenderer().paint(g, 0, 0, 1280, 720, d, low, bounds);
        g.dispose();
        Rectangle2D w = bounds.get(OsdElement.WARNINGS);
        assertNotNull(w);
        assertTrue(w.getMaxY() <= 720, "bottom of the warnings: " + w.getMaxY());
    }

    /** The HUD's new lines at once, placed low: the whole block, arm switch line included, stays in the picture. */
    @Test
    void theWarningBlockWithEveryLineStaysInThePicture() {
        OsdLayout low = OsdLayout.defaults().with(OsdElement.WARNINGS, new OsdLayout.Placement(true, 0.5, 0.97))
                .with(OsdElement.STICKS_AGE, new OsdLayout.Placement(true, OsdElement.STICKS_AGE.defaultX, OsdElement.STICKS_AGE.defaultY)); // round 11: off by default
        OsdRenderer.Data sample = new OsdPreview().data();
        OsdRenderer.Data d = new OsdRenderer.Data(true, true, 42, false, true, sample.telemetry(), sample.video(), false, null,
                sample.channels(), false, false, true, false, null, false, null, false, 140, true, "LINK BACK - ARMED - STICKS LIVE", true);
        BufferedImage img = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        Map<OsdElement, Rectangle2D> bounds = new EnumMap<>(OsdElement.class);
        new OsdRenderer().paint(g, 0, 0, 1280, 720, d, low, bounds);
        g.dispose();
        Rectangle2D w = bounds.get(OsdElement.WARNINGS);
        assertNotNull(w);
        assertTrue(w.getMaxY() <= 720, "bottom of the warnings: " + w.getMaxY());
        assertTrue(w.getHeight() > 38 * 4, "several lines: " + w.getHeight());
        assertTrue(bounds.containsKey(OsdElement.STICKS_AGE) && bounds.containsKey(OsdElement.BANNER), "the new elements drew");
    }

    @Test
    void theOldDataConstructorStillWorks() {
        OsdRenderer.Data sample = new OsdPreview().data();
        OsdRenderer.Data d = new OsdRenderer.Data(true, true, 42, true, false, sample.telemetry(), sample.video(), false, null,
                sample.channels(), false, false, false, false, null, false, null, false);
        assertEquals(-1, d.sticksAgeMs());
        assertNull(d.banner());
        assertFalse(d.armSwitchUnknown());
        assertFalse(d.spectatorPaused());
    }

    /** A far 4G link sits at 150 ms: green there; what turns it yellow and red is the ping over its own usual. */
    @Test
    void theLinkColourIsByTheExcessOverTheLinksOwnBaseline() {
        assertEquals(de.droiddrone.pc.gui.Theme.OK, OsdRenderer.pingColor(150, 140));
        assertEquals(de.droiddrone.pc.gui.Theme.WARN, OsdRenderer.pingColor(150 + OsdRenderer.PING_EXCESS_WARN_MS + 1, 150));
        assertEquals(de.droiddrone.pc.gui.Theme.BAD, OsdRenderer.pingColor(150 + OsdRenderer.PING_EXCESS_ALARM_MS + 1, 150));
        assertEquals(de.droiddrone.pc.gui.Theme.BAD, OsdRenderer.pingColor(151, -1), "no baseline yet: the fixed thresholds");
        assertEquals(de.droiddrone.pc.gui.Theme.OK, OsdRenderer.pingColor(60, -1));
        assertEquals(de.droiddrone.pc.gui.Theme.BAD, OsdRenderer.pingColor(-1, 100), "no pong");
    }

    @Test
    @Tag("perf")
    void aWholeHudPaintsInAFewMilliseconds() {
        OsdLayout all = OsdLayout.defaults();
        for (OsdElement e : OsdElement.values()) all = all.with(e, new OsdLayout.Placement(true, all.get(e).x(), all.get(e).y()));
        OsdPreview sample = new OsdPreview();
        BufferedImage img = new BufferedImage(1920, 1080, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        OsdRenderer r = new OsdRenderer();
        for (int i = 0; i < 20; i++) r.paint(g, 0, 0, 1920, 1080, sample.data(), all); // warm up
        long t0 = System.nanoTime();
        int n = 50;
        for (int i = 0; i < n; i++) r.paint(g, 0, 0, 1920, 1080, sample.data(), all);
        double ms = (System.nanoTime() - t0) / 1e6 / n;
        g.dispose();
        System.out.printf(java.util.Locale.ROOT, "OSD with every element at 1080p: %.2f ms per paint%n", ms);
        assertTrue(ms < 25, "a frame at 60 fps is 16 ms, the HUD must be a fraction of it: " + ms);
    }

    /** 1.0.70: the picture's delay - off until turned on, "G2G ~185MS" on the right with a figure, nothing without one. */
    @Test
    void thePictureDelayDrawsOnlyWithAFigure() {
        assertFalse(OsdLayout.defaults().isOn(OsdElement.G2G), "an extra: off until turned on");
        assertEquals("g2g", OsdElement.G2G.key);
        OsdLayout on = OsdLayout.defaults().with(OsdElement.G2G, new OsdLayout.Placement(true, OsdElement.G2G.defaultX, OsdElement.G2G.defaultY));
        assertEquals("on", on.toSettings().get("osd.g2g").split(",")[0], "its settings key, by the elements' scheme");
        assertEquals(OsdLayout.Align.RIGHT, on.get(OsdElement.G2G).align());
        OsdRenderer.Data sample = new OsdPreview().data();
        Rectangle2D with = pictureDelayBounds(sample, on);
        assertNotNull(with, "drawn with the sample's 185 ms");
        assertTrue(new Rectangle2D.Double(0, 0, 1280, 720).contains(with), "inside the picture: " + with);
        assertTrue(with.getWidth() > 60 && with.getMaxX() <= 1280 - 10, "a short line at the right edge: " + with);
        // no figure (a phone app before pc.53, no picture yet, watching): nothing is drawn, not "G2G ---"
        VideoPipeline.Stats v = sample.video();
        VideoPipeline.Stats none = new VideoPipeline.Stats(v.hevc(), v.width(), v.height(),
                v.receivedFps(), v.shownFps(), v.megabitsPerSecond(), v.decodeMs(), v.convertMs(), v.damaged(), v.lost(), v.error(), v.hardware(),
                v.bitrateStep(), v.drawSkipped(), v.bunched(), v.recovered(), v.pingBaselineMs(), v.pictureAgeMs());
        assertEquals(-1, none.g2gMs(), "the figures of before 1.0.70: no picture delay");
        OsdRenderer.Data without = new OsdRenderer.Data(true, true, 42, true, false, sample.telemetry(), none, false, null,
                sample.channels(), false, false, false, false, null, false, null, false);
        assertNull(pictureDelayBounds(without, on), "nothing without a figure");
        // no other element stands where it is drawn (the sticks' age is 26 units above it)
        Map<OsdElement, Rectangle2D> all = new EnumMap<>(OsdElement.class);
        BufferedImage img = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        new OsdRenderer().paint(g, 0, 0, 1280, 720, sample, on, all);
        g.dispose();
        for (Map.Entry<OsdElement, Rectangle2D> e : all.entrySet()) {
            if (e.getKey() == OsdElement.G2G || !e.getKey().movable || e.getKey() == OsdElement.WARNINGS) continue;
            assertFalse(e.getValue().intersects(all.get(OsdElement.G2G)), e.getKey() + " under the picture delay: " + e.getValue());
        }
    }

    private static Rectangle2D pictureDelayBounds(OsdRenderer.Data d, OsdLayout layout) {
        BufferedImage img = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        Map<OsdElement, Rectangle2D> bounds = new EnumMap<>(OsdElement.class);
        new OsdRenderer().paint(g, 0, 0, 1280, 720, d, layout, bounds);
        g.dispose();
        return bounds.get(OsdElement.G2G);
    }

    /** Its colour: white up to G2G_WARN_MS, yellow over it, red over twice it - read back from the picture drawn. */
    @Test
    void thePictureDelayTurnsYellowAndRedWhenItIsLong() {
        assertEquals(0xf2f2ea, pictureDelayColour(185), "white");
        assertEquals(Theme.WARN.getRGB() & 0xffffff, pictureDelayColour(OsdRenderer.G2G_WARN_MS + 40), "yellow");
        assertEquals(Theme.BAD.getRGB() & 0xffffff, pictureDelayColour(2 * OsdRenderer.G2G_WARN_MS + 40), "red");
    }

    /** Which of the OSD's three text colours most of the element's pixels have, with nothing else drawn. */
    private static int pictureDelayColour(int g2gMs) {
        VideoPipeline.Stats v = new OsdPreview().data().video();
        VideoPipeline.Stats stats = new VideoPipeline.Stats(v.hevc(), v.width(), v.height(),
                v.receivedFps(), v.shownFps(), v.megabitsPerSecond(), v.decodeMs(), v.convertMs(), v.damaged(), v.lost(), v.error(), v.hardware(),
                v.bitrateStep(), v.drawSkipped(), v.bunched(), v.recovered(), v.pingBaselineMs(), v.pictureAgeMs(), g2gMs, 60, 40, g2gMs);
        OsdRenderer.Data d = new OsdRenderer.Data(true, true, 42, true, false, null, stats, false, null, null, false, false, false, false, null,
                false, null, false);
        OsdLayout only = OsdLayout.defaults();
        for (OsdElement e : OsdElement.values()) {
            only = only.with(e, new OsdLayout.Placement(e == OsdElement.G2G, only.get(e).x(), only.get(e).y()));
        }
        BufferedImage img = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        Map<OsdElement, Rectangle2D> bounds = new EnumMap<>(OsdElement.class);
        new OsdRenderer().paint(g, 0, 0, 1280, 720, d, only, bounds);
        g.dispose();
        Rectangle2D b = bounds.get(OsdElement.G2G);
        assertNotNull(b);
        int white = 0xf2f2ea, yellow = Theme.WARN.getRGB() & 0xffffff, red = Theme.BAD.getRGB() & 0xffffff;
        Map<Integer, Integer> seen = new HashMap<>();
        for (int y = (int) b.getMinY(); y < b.getMaxY(); y++) {
            for (int x = (int) b.getMinX(); x < b.getMaxX(); x++) {
                int rgb = img.getRGB(x, y) & 0xffffff;
                if (rgb == white || rgb == yellow || rgb == red) seen.merge(rgb, 1, Integer::sum);
            }
        }
        return seen.entrySet().stream().max(Map.Entry.comparingByValue()).orElseThrow().getKey();
    }

    /** I-011: LINK HISTORY is an extra - off until turned on - and where it stands is saved and read back. */
    @Test
    void theLinkHistoryIsOffUntilTurnedOnAndItsPlaceIsSaved() {
        assertFalse(OsdElement.LINK_HISTORY.defaultOn);
        assertFalse(OsdLayout.defaults().isOn(OsdElement.LINK_HISTORY), "off by default");
        assertFalse(OsdLayout.load(k -> null).isOn(OsdElement.LINK_HISTORY), "and for settings saved before it existed");
        assertEquals("linkHistory", OsdElement.LINK_HISTORY.key);
        assertEquals(OsdLayout.Align.RIGHT, OsdLayout.defaults().get(OsdElement.LINK_HISTORY).align());
        OsdLayout on = OsdLayout.defaults().with(OsdElement.LINK_HISTORY, new OsdLayout.Placement(true, 0.7, 0.4));
        Map<String, String> file = new HashMap<>(on.toSettings());
        assertEquals("on,0.70000,0.40000", file.get("osd.linkHistory"));
        OsdLayout back = OsdLayout.load(file::get);
        assertTrue(back.isOn(OsdElement.LINK_HISTORY), "read back on");
        assertEquals(0.7, back.get(OsdElement.LINK_HISTORY).x(), 1e-5);
        assertEquals(0.4, back.get(OsdElement.LINK_HISTORY).y(), 1e-5);
        file.put("osd.linkHistory", "off,0.70000,0.40000");
        assertFalse(OsdLayout.load(file::get).isOn(OsdElement.LINK_HISTORY), "and off again");
    }

    /**
     * I-011: drawn when on - the ping as a line in the LINK figure's colours (green near the link's usual, yellow and
     * red over it; without a usual yet by 80 / 150 ms), higher for a longer ping, and the lost frames as marks under it.
     */
    @Test
    void theLinkHistoryDrawsThePingInTheLinksColoursAndTheLossAsMarks() {
        long now = de.droiddrone.pc.MonoClock.ms();
        Strip good = strip(history(now, 50, 40, 0, 0), true);
        assertNotNull(good.bounds, "drawn when on");
        assertTrue(new Rectangle2D.Double(0, 0, 1920, 1080).contains(good.bounds), "inside the picture: " + good.bounds);
        assertTrue(good.green > 100 && good.yellow == 0 && good.red == 0, "near the usual: green only - " + good);
        Strip bad = strip(history(now, 260, 40, 0, 0), true);
        assertTrue(bad.red > 100 && bad.green == 0 && bad.yellow == 0, "150 ms over the usual: red - " + bad);
        assertTrue(bad.redY < good.greenY - 10, "a longer ping stands higher: " + bad.redY + " over " + good.greenY);
        Strip noUsual = strip(history(now, 100, -1, 0, 0), true);
        assertTrue(noUsual.yellow > 100 && noUsual.red == 0, "no usual yet: over 80 ms yellow - " + noUsual);
        // frames lost every 2 s, damaged every 3 s: red and yellow marks under a green line
        Strip marked = strip(history(now, 50, 40, 30, 20), true);
        assertTrue(marked.red > 0 && marked.yellow > 0, "marks for the frames lost and damaged: " + marked);
        assertTrue(marked.redY > marked.greenY, "under the line: " + marked.redY + " under " + marked.greenY);
        assertNull(strip(history(now, 50, 40, 0, 0), false).bounds, "off: not drawn");
        assertNull(strip(null, true).bounds, "nothing to draw from (an observation tile): not drawn");
    }

    /** I-011: turned on beside the standard OSD, nothing stands where it is drawn. */
    @Test
    void theLinkHistoryHasItsOwnPlace() {
        OsdLayout on = OsdLayout.defaults()
                .with(OsdElement.LINK_HISTORY, new OsdLayout.Placement(true, OsdElement.LINK_HISTORY.defaultX, OsdElement.LINK_HISTORY.defaultY))
                .with(OsdElement.G2G, new OsdLayout.Placement(true, OsdElement.G2G.defaultX, OsdElement.G2G.defaultY));
        Map<OsdElement, Rectangle2D> all = new EnumMap<>(OsdElement.class);
        BufferedImage img = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        new OsdRenderer().paint(g, 0, 0, 1280, 720, new OsdPreview().data(), on, all);
        g.dispose();
        Rectangle2D strip = all.get(OsdElement.LINK_HISTORY);
        assertNotNull(strip, "the editor's sample draws it");
        assertTrue(strip.getWidth() > 140 && strip.getHeight() > 25 && strip.getMaxX() <= 1280 - 10, "a thin strip at the right edge: " + strip);
        for (Map.Entry<OsdElement, Rectangle2D> e : all.entrySet()) {
            if (e.getKey() == OsdElement.LINK_HISTORY || !e.getKey().movable || e.getKey() == OsdElement.WARNINGS) continue;
            assertFalse(e.getValue().intersects(strip), e.getKey() + " under the link history: " + e.getValue());
        }
    }

    /** 30 s of ticks at one ping; frames lost every lostEvery ticks and damaged every damagedEvery (0: none). */
    private static LinkHistory history(long now, int ping, int baseline, int damagedEvery, int lostEvery) {
        LinkHistory h = new LinkHistory();
        long damaged = 0, lost = 0;
        for (int i = 0; i < 300; i++) {
            if (damagedEvery > 0 && i % damagedEvery == damagedEvery - 1) damaged++;
            if (lostEvery > 0 && i % lostEvery == lostEvery - 1) lost++;
            h.add(now - (299 - i) * 100L, ping, baseline, damaged, lost, false);
        }
        return h;
    }

    /** What the element drew at 1080p with nothing else on: its bounds, and its pixels by the three colours. */
    private record Strip(Rectangle2D bounds, int green, int yellow, int red, double greenY, double redY) {
    }

    private static Strip strip(LinkHistory h, boolean on) {
        OsdLayout only = OsdLayout.defaults();
        for (OsdElement e : OsdElement.values()) {
            only = only.with(e, new OsdLayout.Placement(on && e == OsdElement.LINK_HISTORY, only.get(e).x(), only.get(e).y()));
        }
        OsdRenderer.Data d = new OsdRenderer.Data(true, true, 42, true, false, null, null, false, null, null, false, false, false, false, null,
                false, null, false).withLinkHistory(h);
        BufferedImage img = new BufferedImage(1920, 1080, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        Map<OsdElement, Rectangle2D> bounds = new EnumMap<>(OsdElement.class);
        new OsdRenderer().paint(g, 0, 0, 1920, 1080, d, only, bounds);
        g.dispose();
        int green = 0, yellow = 0, red = 0;
        double gy = 0, ry = 0;
        int ok = Theme.OK.getRGB() & 0xffffff, warn = Theme.WARN.getRGB() & 0xffffff, bad = Theme.BAD.getRGB() & 0xffffff;
        for (int y = 0; y < 1080; y++) {
            for (int x = 0; x < 1920; x++) {
                int rgb = img.getRGB(x, y) & 0xffffff;
                if (rgb == ok) {
                    green++;
                    gy += y;
                } else if (rgb == warn) {
                    yellow++;
                } else if (rgb == bad) {
                    red++;
                    ry += y;
                }
            }
        }
        return new Strip(bounds.get(OsdElement.LINK_HISTORY), green, yellow, red, green == 0 ? -1 : gy / green, red == 0 ? -1 : ry / red);
    }

    /** The pilot: "Create a OSD element that is Mah/km". */
    @Test
    void mahPerKmIsTheCurrentOverTheSpeedSmoothedAndDashesWhenSlow() {
        assertEquals(322, OsdRenderer.efficiency(Double.NaN, 0, 14.5, 45), 1, "14.5 A at 45 km/h: 322 mAh a km");
        assertTrue(Double.isNaN(OsdRenderer.efficiency(300, 33, 8, 3)), "hovering: ---");
        assertTrue(Double.isNaN(OsdRenderer.efficiency(300, 33, Double.NaN, 40)));
        double after1Frame = OsdRenderer.efficiency(300, 33, 30, 50); // a punch: 600 mAh/km for a moment
        assertTrue(after1Frame > 300 && after1Frame < 310, "one frame barely moves it: " + after1Frame);
        double v = 300;
        for (int i = 0; i < 90; i++) v = OsdRenderer.efficiency(v, 33, 30, 50); // 3 s of it
        assertTrue(v > 470 && v < 520, "most of the way in 3 s: " + v);
        for (int i = 0; i < 510; i++) v = OsdRenderer.efficiency(v, 33, 30, 50); // 20 s in all
        assertEquals(600, v, 2, "held, it gets there");
        assertEquals(600, OsdRenderer.efficiency(300, 10_000, 30, 50), 1e-9, "after a gap: afresh");
        assertTrue(OsdElement.EFFICIENCY.defaultOn, "the pilot: on by default");
        assertTrue(OsdLayout.load(k -> null).isOn(OsdElement.EFFICIENCY), "also for a pilot whose settings were saved before it existed");
    }

    @Test
    void everyElementDrawsInsideThePictureWithTheSampleData() {
        OsdLayout all = OsdLayout.defaults();
        for (OsdElement e : OsdElement.values()) all = all.with(e, new OsdLayout.Placement(true, all.get(e).x(), all.get(e).y()));
        BufferedImage img = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        Map<OsdElement, Rectangle2D> bounds = new EnumMap<>(OsdElement.class);
        new OsdRenderer().paint(g, 0, 0, 1280, 720, new OsdPreview().data(), all, bounds);
        g.dispose();
        Rectangle2D picture = new Rectangle2D.Double(0, 0, 1280, 720);
        for (OsdElement e : OsdElement.values()) {
            if (!e.movable) continue;
            assertTrue(bounds.containsKey(e), e + " drawn");
            assertTrue(picture.contains(bounds.get(e)), e + " inside the picture: " + bounds.get(e));
        }
    }
}
