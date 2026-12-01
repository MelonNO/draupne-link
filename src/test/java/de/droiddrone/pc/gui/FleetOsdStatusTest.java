package de.droiddrone.pc.gui;

import de.droiddrone.common.launch.LaunchSequence;
import de.droiddrone.common.launch.LaunchWire;
import de.droiddrone.pc.air.GroupLink;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-24, the pilot: TRAFFIC on the OSD, a warning for a group drone that has to land, the formation's status over
 * the compass, and an arrow to the formation. Names and places made up.
 */
class FleetOsdStatusTest {
    private static Map<OsdElement, Rectangle2D> paint(OsdRenderer.Data d, OsdLayout layout, BufferedImage img) {
        Graphics2D g = img.createGraphics();
        Map<OsdElement, Rectangle2D> bounds = new EnumMap<>(OsdElement.class);
        new OsdRenderer().paint(g, 0, 0, img.getWidth(), img.getHeight(), d, layout, bounds);
        g.dispose();
        return bounds;
    }

    private static Map<OsdElement, Rectangle2D> paint(OsdRenderer.Data d) {
        return paint(d, OsdLayout.defaults(), new BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB));
    }

    private static OsdFleet fleet(OsdFleet.Formation formation, List<String> landing, String traffic, double bearing, double dist) {
        return new OsdFleet(null, "GROUP 4", 60, 40, "GNSS", traffic, "LEFT 12:40", false, false, List.of(), null, landing, formation,
                bearing, dist);
    }

    /** 2026-11-24, the pilot: "a line at the top instead of each element being on top of each other". */
    @Test
    void theFormationIsOneLineOverTheCompass() {
        OsdRenderer.Data base = new OsdPreview().data();
        OsdFleet.Formation two = new OsdFleet.Formation(3, 4, 62, List.of("MOBILEALPHA BEEPING", "MOBILEBRAVO TO FORMATION"));
        OsdFleet.Formation six = new OsdFleet.Formation(3, 9, 62, List.of("A1 BEEPING", "A2 BEEPING", "A3 CLIMBING 12 M",
                "A4 CALLED", "A5 WAKING", "A6 ARMING"));
        Map<OsdElement, Rectangle2D> with = paint(base.withFleet(fleet(two, List.of(), null, Double.NaN, Double.NaN)));
        Map<OsdElement, Rectangle2D> many = paint(base.withFleet(fleet(six, List.of(), null, Double.NaN, Double.NaN)));
        Map<OsdElement, Rectangle2D> without = paint(base.withFleet(fleet(null, List.of(), null, Double.NaN, Double.NaN)));
        Rectangle2D line = with.get(OsdElement.FORMATION), tape = with.get(OsdElement.HEADING);
        assertNotNull(line, "the formation line drawn");
        assertNotNull(tape);
        assertTrue(line.getMaxY() <= tape.getMinY() + 1, "above the compass: " + line + " / " + tape);
        assertTrue(line.getHeight() < 35, "one line: " + line);
        assertEquals(line.getHeight(), many.get(OsdElement.FORMATION).getHeight(), 0.5, "six drones: still one line");
        assertEquals(tape.getMinY(), many.get(OsdElement.HEADING).getMinY(), 0.5, "the compass doesn't move with more drones");
        assertNull(without.get(OsdElement.FORMATION), "no group, no call: nothing");
        double moved = tape.getMinY() - without.get(OsdElement.HEADING).getMinY();
        assertTrue(moved > 10 && moved < 40, "the compass under the one line, never more: " + moved);
        assertEquals("FORMATION 3/4 ALT 62 M", two.head());
        assertEquals("NO FORMATION YET", new OsdFleet.Formation(0, 0, Double.NaN, List.of("MOBILEALPHA CALLED")).head());
    }

    @Test
    void theLineShortensNeverWraps() {
        OsdFleet.Formation f = new OsdFleet.Formation(3, 4, 62, List.of("ALPHA CLIMBING 23 M", "BRAVO BEEPING", "CHARLIE WAITING TO JOIN"));
        String gap = OsdFleet.Formation.GAP;
        assertEquals("FORMATION 3/4 ALT 62 M" + gap + "ALPHA CLIMBING 23 M" + gap + "BRAVO BEEPING" + gap + "CHARLIE WAITING TO JOIN",
                f.line(s -> true), "all of it when it fits");
        int full = f.line(s -> true).length();
        assertEquals("FORMATION 3/4 ALT 62 M" + gap + "ALPHA CLIMBING" + gap + "BRAVO BEEPING" + gap + "CHARLIE WAITING",
                f.line(s -> s.length() < full), "first the words: a drone and its first word");
        String two = f.line(s -> s.length() <= ("FORMATION 3/4 ALT 62 M" + gap + "ALPHA CLIMBING" + gap + "BRAVO BEEPING" + gap + "+1 MORE").length());
        assertEquals("FORMATION 3/4 ALT 62 M" + gap + "ALPHA CLIMBING" + gap + "BRAVO BEEPING" + gap + "+1 MORE", two, "then +n MORE");
        assertEquals("FORMATION 3/4 ALT 62 M" + gap + "+3 MORE", f.line(s -> false), "nothing fits: the head and the count");
    }

    /** 2026-11-24, the pilot: "Remove mobile from all names in the OSD". */
    @Test
    void namesOnTheOsdLoseMobile() {
        assertEquals("OSCAR", OsdFleet.shortName("MOBILEOSCAR"));
        assertEquals("Oscar", OsdFleet.shortName("MobileOscar"));
        assertEquals("MOBILE", OsdFleet.shortName("MOBILE"), "nothing after it: left");
        assertEquals("AUTOMOBILEX", OsdFleet.shortName("AUTOMOBILEX"), "only at a word's start");
        OsdFleet f = new OsdFleet("+1 RESERVES: MobileAlpha 1:20", "GROUP 4", 60, 40, "GNSS", "TRAFFIC MOBILEMIKE", null, false, false,
                List.of(new OsdFleet.Mini("MobileAlpha", null, "CLIMBING", 12, 40, false)), "CALL RESERVE: it comes to MobileOscar.",
                List.of("MOBILEMIKE LANDING"), new OsdFleet.Formation(3, 4, 62, List.of("MOBILEALPHA BEEPING")), 1, 2);
        assertEquals("+1 RESERVES: Alpha 1:20", f.reserves());
        assertEquals("TRAFFIC MIKE", f.traffic());
        assertEquals("CALL RESERVE: it comes to Oscar.", f.notice());
        assertEquals(List.of("MIKE LANDING"), f.landing());
        assertEquals(List.of("ALPHA BEEPING"), f.formation().coming());
        assertEquals("Alpha", f.minis().get(0).name());
    }

    @Test
    void anAutolaunchHoldingAloneIsNotOnItsWayToAFormation() {
        FleetOps ops = FleetOpsTest.ops("MobileAlpha", new ArrayList<>());
        LaunchWire.Status s = new LaunchWire.Status();
        s.state = LaunchSequence.ON_THE_WAY;
        assertFalse(ops.holdingAlone("MobileBravo", s), "a reserve's call: worded as a reserve");
        assertFalse(ops.holdingAlone("MobileBravo", null));
        ops.close();
    }

    @Test
    void landingWarningsAndTrafficShowWhileTheyLast() {
        OsdRenderer.Data base = new OsdPreview().data();
        Map<OsdElement, Rectangle2D> b = paint(base.withFleet(fleet(null, List.of("MOBILEMIKE LANDING - LOW BATTERY 18 %",
                "MOBILEROMEO GOING HOME - BATT 35 %"), "TRAFFIC - GROUP 12 M - GIVES WAY", Double.NaN, Double.NaN)));
        assertNotNull(b.get(OsdElement.LANDING), "landing lines drawn (steady in the editor's preview)");
        assertTrue(b.get(OsdElement.LANDING).getHeight() > 30, "two lines: " + b.get(OsdElement.LANDING));
        assertNotNull(b.get(OsdElement.TRAFFIC));
        assertNull(paint(base.withFleet(fleet(null, List.of(), null, Double.NaN, Double.NaN))).get(OsdElement.LANDING));
    }

    @Test
    void theArrowPointsToTheFormationFromTheNose() {
        OsdRenderer.Data base = new OsdPreview().data();
        assertNotNull(paint(base.withFleet(fleet(null, List.of(), null, 90, 240))).get(OsdElement.GROUP_ARROW));
        assertNull(paint(base.withFleet(fleet(null, List.of(), null, Double.NaN, Double.NaN))).get(OsdElement.GROUP_ARROW),
                "no group: no arrow");
        double[] way = FleetOps.wayTo(61.0, 11.0, 61.0 + 0.001, 11.0);
        assertEquals(0, way[0], 0.5, "due north");
        assertEquals(111, way[1], 2, "about 111 m");
        assertEquals(90, FleetOps.wayTo(61.0, 11.0, 61.0, 11.002)[0], 0.5, "due east");
        assertEquals("240 M", OsdRenderer.distanceWords(240));
        assertEquals("1.2 KM", OsdRenderer.distanceWords(1240));
    }

    /**
     * 2026-11-27 B13g (Q-99 demo; the DEMO bench scene: "FORMATION 6/6 65 M" at the top and "FORMATION 75 M" by the
     * arrow - a height and a distance said alike): the status line's figure is its ALT, the arrow's is how far AWAY.
     */
    @Test
    void theFormationsHeightAndItsDistanceReadDifferently() {
        String head = new OsdFleet.Formation(6, 6, 65, List.of()).head();
        String arrow = OsdRenderer.groupArrowText(75, 10, 0);
        assertEquals("FORMATION 6/6 ALT 65 M", head);
        assertEquals("FORMATION 75 M AWAY", arrow);
        assertEquals("FORMATION 75 M AWAY NE", OsdRenderer.groupArrowText(75, 45, Double.NaN), "no heading: the way as a word");
        assertEquals("FORMATION 6/6", new OsdFleet.Formation(6, 6, Double.NaN, List.of()).head(), "no height known: none said");
        OsdRenderer.Data base = new OsdPreview().data();
        assertNotNull(paint(base.withFleet(fleet(null, List.of(), null, 90, 240))).get(OsdElement.GROUP_ARROW), "still drawn");
    }

    @Test
    void aCalledDronesWordFollowsItsPhone() {
        assertEquals("CALLED", FleetOps.comingWord(null, true), "no answer yet");
        LaunchWire.Status s = new LaunchWire.Status();
        s.state = LaunchSequence.BEEPING;
        assertEquals("BEEPING", FleetOps.comingWord(s, true));
        s.state = LaunchSequence.CLIMBING;
        s.heightM = 23.4;
        assertEquals("CLIMBING", FleetOps.comingWord(s, true)); // its height is the HEIGHT column's (2026-11-24)
        s.state = LaunchSequence.ON_THE_WAY;
        assertEquals("TO FORMATION", FleetOps.comingWord(s, true));
        s.heightM = 40;
        assertEquals("UP", FleetOps.comingWord(s, false), "no formation yet: up (its height in the HEIGHT column)");
        s.state = LaunchSequence.IN_GROUP;
        assertNull(FleetOps.comingWord(s, true), "in place: off the list");
        s.state = LaunchSequence.LAUNCH_FAILED;
        assertNull(FleetOps.comingWord(s, true), "failed: its launch view says so");
    }

    @Test
    void theGroupsTrafficStaysOnTheOsdForAWhile() {
        FleetOps f = FleetOpsTest.ops("MobileAlpha", new ArrayList<>());
        GroupLink.Picture p = new GroupLink.Picture(61, 11, 0, List.of(), 20, 70, 40, 4, "MobileAlpha"); // keep-out 20 m from its hull
        long now = 1_000_000;
        assertNull(f.groupTraffic(p, 45, now), "well outside the keep-out zone, nothing said");
        assertEquals("TRAFFIC - GROUP 12 M - GIVES WAY", f.groupTraffic(p, 12, now), "inside the keep-out zone (20 m past the edge)");
        f.osdEvent("TRAFFIC", now);
        assertNotNull(f.groupTraffic(p, 45, now + 1000), "the group gave way moments ago");
        assertNull(f.groupTraffic(p, 45, now + FleetOps.TRAFFIC_SHOWN_MS + 1));
        long later = now + 10_000; // the group's give-way long over
        f.osdEvent("TRAFFIC MobileMike", later);
        assertEquals("TRAFFIC MOBILEMIKE", f.groupTraffic(null, Double.NaN, later + 1000), "a drone near the lead");
        assertNull(f.groupTraffic(null, Double.NaN, later + FleetOps.TRAFFIC_SHOWN_MS + 1));
        f.close();
    }

    /** F-206 (2026-11-26): the group's give-way said with who and how far lights the OSD as the bare word did, same words. */
    @Test
    void theGroupsTrafficWithWhoAndHowFarOnTheOsd() {
        FleetOps f = FleetOpsTest.ops("MobileAlpha", new ArrayList<>());
        GroupLink.Picture p = new GroupLink.Picture(61, 11, 0, List.of(), 20, 70, 40, 4, "MobileAlpha");
        long now = 1_000_000;
        f.osdEvent("TRAFFIC: MobileAlpha 24 m from the group - giving way", now);
        assertEquals("TRAFFIC - GROUP 45 M - GIVES WAY", f.groupTraffic(p, 45, now + 1000), "the group gave way moments ago");
        assertNull(f.groupTraffic(p, 45, now + FleetOps.TRAFFIC_SHOWN_MS + 1));
        assertTrue(FleetOps.critical("TRAFFIC: MobileAlpha 24 m from the group - giving way"), "the alert and its sound, as before");
        f.close();
    }

    @Test
    void theMirrorCarriesTheNewFigures() {
        OsdFleet f = new OsdFleet("+1 RESERVES: R1 1:20", "GROUP 4", 60, 40, "GNSS", "TRAFFIC MOBILEMIKE", "LEFT 9:00", false, false,
                List.of(), "CALL RESERVE: none marked.", List.of("MOBILEMIKE LANDING"), new OsdFleet.Formation(3, 4, 62,
                List.of("MOBILEALPHA BEEPING")), 123, 456);
        OsdFleet back = MirrorCodec.osd(MirrorCodec.osd(f));
        assertNotNull(back);
        assertEquals(f.landing(), back.landing());
        assertEquals(f.formation(), back.formation());
        assertEquals(123, back.groupBearingDeg(), 1e-9);
        assertEquals(456, back.groupDistM(), 1e-9);
        assertEquals("CALL RESERVE: none marked.", back.notice());
    }

    /** A frame to look at: a made-up group with traffic, a landing follower, two called reserves and the arrow. */
    @Test
    void aFrameToLookAt() throws Exception {
        OsdRenderer.Data base = new OsdPreview().data();
        OsdFleet f = new OsdFleet("+2 RESERVES: MOBILEALPHA 0:40  MOBILEBRAVO 1:55", "GROUP 4", 18, 40, "GNSS",
                "TRAFFIC - GROUP 18 M - GIVES WAY", "LEFT 12:40", false, false,
                List.of(new OsdFleet.Mini("MobileAlpha", null, "CLIMBING", 23, 40, false)), null,
                List.of("MOBILEMIKE LANDING - LOW BATTERY 18 %"),
                new OsdFleet.Formation(3, 4, 62, List.of("MOBILEALPHA CLIMBING 23 M", "MOBILEBRAVO BEEPING")), 300, 240);
        BufferedImage img = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new java.awt.Color(0x6b7f8f)); // a grey sky over a darker ground, as video
        g.fillRect(0, 0, 1280, 360);
        g.setColor(new java.awt.Color(0x55604a));
        g.fillRect(0, 360, 1280, 360);
        g.dispose();
        paint(base.withFleet(f), OsdLayout.defaults(), img);
        Path out = Path.of(System.getProperty("java.io.tmpdir"), "draupne-osd-fleet-status.png");
        // a long line too: it shortens to the width
        String dir = System.getenv("DRAUPNE_PNG_DIR");
        if (dir != null && !dir.isBlank()) out = Path.of(dir, "osd-fleet-status.png");
        Files.createDirectories(out.getParent());
        ImageIO.write(img, "png", out.toFile());
        assertTrue(Files.size(out) > 1000);
    }
}
