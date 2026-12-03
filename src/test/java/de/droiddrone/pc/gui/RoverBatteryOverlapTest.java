package de.droiddrone.pc.gui;

import de.droiddrone.common.DataReader;
import de.droiddrone.common.DataWriter;
import de.droiddrone.common.FcCommon;
import de.droiddrone.common.TelemetryData;
import de.droiddrone.common.TelemetryRecords;
import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.rover.RoverBattery;
import de.droiddrone.pc.rover.RoverOsdElement;
import org.junit.jupiter.api.Test;

import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 7: the rover's volts per cell and battery % at their default places, judged with the pilot's layout over the base
 * OSD of a rover (as RoverOsdAllTest judges every rover element, round 4 - 6): over nothing of the base OSD (its battery
 * as a rover's shows it - the pack's volts, mAh, amps - and as the editor's sample shows it), over no other rover element,
 * inside the picture, out of its middle third - at 1280 x 720 and 1920 x 1080. The pilot's layout: his places are the
 * defaults since round 6; where his saved file is on this PC (round6\pilot-osd-layout.properties, read here only) it is
 * judged as read too. Pictures: round7\g-battery-*.png when that folder is there.
 */
class RoverBatteryOverlapTest {
    static final List<String> MINE = List.of(RoverBatteryOsd.CELL_VOLTS, RoverBatteryOsd.METER);

    /** The base OSD's figures as a rover's link has them: ArduRover's pack (no cell count), GPS, mode, attitude. */
    static OsdRenderer.Data roverData(FcTelemetry t, int millivolts) throws IOException {
        List<TelemetryData> r = new ArrayList<>();
        DataWriter s = new DataWriter(true); // SYS_STATUS: the Pi's cell guess, mV, remaining %
        s.writeByte((byte) Math.round(millivolts / 4100f));
        s.writeShort((short) millivolts);
        s.writeByte((byte) 80);
        r.add(new TelemetryData(FcCommon.DD_MAVLINK_SYS_STATUS, s.getData()));
        DataWriter b = new DataWriter(true); // BATTERY_STATUS: 23.4 A, 1234 mAh
        b.writeShort((short) 2340);
        b.writeInt(1234);
        b.writeByte((byte) 60);
        b.writeInt(0);
        r.add(new TelemetryData(FcCommon.DD_MAVLINK_BATTERY_STATUS, b.getData()));
        DataWriter a = new DataWriter(true);
        a.writeShort((short) 30);
        a.writeShort((short) -50);
        a.writeShort((short) 75);
        r.add(new TelemetryData(FcCommon.DD_MAVLINK_ATTITUDE, a.getData()));
        DataWriter m = new DataWriter(true);
        m.writeInt(0);
        m.writeBoolean(true);
        r.add(new TelemetryData(FcCommon.DD_MAVLINK_MODE, m.getData()));
        DataWriter g = new DataWriter(true);
        g.writeByte((byte) 3);
        g.writeShort((short) 0);
        g.writeByte((byte) 14);
        r.add(new TelemetryData(FcCommon.DD_MAVLINK_GPS_RAW_INT, g.getData()));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        for (TelemetryData d : r) TelemetryRecords.write(d, RoverBatteryOsdTest.ROVER, out);
        t.parse(new DataReader(bytes.toByteArray(), true), RoverBatteryOsdTest.ROVER);
        return new OsdRenderer.Data(true, true, 42, true, false, t, null, false, null, null, false, false, false, false, null,
                false, null, false);
    }

    /** The pilot's layout as his file holds it, or null when the file is not on this PC (it is never in the repo). */
    static OsdLayout pilotsFile() throws IOException {
        Path f = Path.of(System.getenv().getOrDefault("LOCALAPPDATA", ""), "DraupneRover", "round6", "pilot-osd-layout.properties");
        if (!Files.isRegularFile(f)) return null;
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(f)) {
            p.load(in);
        }
        return OsdLayout.load(p::getProperty);
    }

    /** The layouts judged: his places as the defaults, and his file as read where it is here. */
    static Map<String, OsdLayout> layouts() throws IOException {
        Map<String, OsdLayout> out = new LinkedHashMap<>();
        out.put("defaults", OsdLayout.defaults());
        OsdLayout file = pilotsFile();
        if (file != null) out.put("his file", file);
        return out;
    }

    /** One element's painted regions at its place in this ground layout (a margin around the picture: outside shows). */
    static List<Rectangle> regions(RoverOsdItems.Item i, Rectangle p, OsdLayout ground, RoverOsdElement.Context c) {
        BufferedImage alone = new BufferedImage(p.width + 40, p.height + 40, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = alone.createGraphics();
        g.translate(20, 20);
        i.e().painter().paint(g, RoverOsdItems.boxIn(p, ground, i.key()), c);
        g.dispose();
        List<Rectangle> r = new ArrayList<>();
        for (Rectangle x : RoverOsdAllTest.regions(alone, 4)) {
            x.translate(-20, -20);
            r.add(x);
        }
        return r;
    }

    @Test
    void theBatteryElementsOverlapNothingWithThePilotsLayout() throws Exception {
        List<String> problems = new ArrayList<>();
        int judged = 0;
        for (Map.Entry<String, OsdLayout> l : layouts().entrySet()) {
            OsdLayout ground = OsdLayout.forGround(l.getValue());
            for (int[] size : new int[][]{{1280, 720}, {1920, 1080}}) {
                int w = size[0], h = size[1];
                Rectangle p = new Rectangle(0, 0, w, h);
                Rectangle middle = new Rectangle(w / 3, h / 3, w / 3, h / 3);
                Map<String, OsdRenderer.Data> bases = new LinkedHashMap<>();
                bases.put("a rover's figures", roverData(new FcTelemetry(), 15_480));
                bases.put("the editor's sample", new OsdPreview().data().withFleet(null));
                Map<String, Map<OsdElement, Rectangle2D>> baseBoxes = new LinkedHashMap<>();
                for (Map.Entry<String, OsdRenderer.Data> d : bases.entrySet()) {
                    BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
                    Graphics2D g = img.createGraphics();
                    Map<OsdElement, Rectangle2D> boxes = new EnumMap<>(OsdElement.class);
                    new OsdRenderer().paint(g, 0, 0, w, h, d.getValue(), ground, boxes);
                    g.dispose();
                    assertTrue(boxes.containsKey(OsdElement.BATTERY), d.getKey() + ": the base OSD's battery is there to judge against");
                    assertFalse(boxes.containsKey(OsdElement.EFFICIENCY), "no mAh/km on a rover");
                    baseBoxes.put(d.getKey(), boxes);
                }
                RoverOsdElement.Context preview = new RoverOsdElement.Context(null, null, null, false, true, 0, p);
                Map<String, List<Rectangle>> others = new LinkedHashMap<>();
                for (RoverOsdItems.Item i : RoverOsdAllTest.roverItems())
                    if (!MINE.contains(i.key()) && ground.isOn(i)) others.put(i.key(), regions(i, p, ground, preview));
                for (String key : MINE) {
                    RoverOsdItems.Item mine = RoverBatteryOsdTest.item(key);
                    Rectangle2D box = RoverOsdItems.boxIn(p, ground, key);
                    assertNotNull(box, key + " shown in " + l.getKey());
                    List<Rectangle> drawn = new ArrayList<>(regions(mine, p, ground, preview));
                    assertFalse(drawn.isEmpty(), key + " drew nothing");
                    drawn.add(box.getBounds()); // the box itself: whatever it says, it is clipped to it
                    String at = l.getKey() + " " + w + ": " + key + " ";
                    for (Rectangle b : drawn) {
                        judged++;
                        if (!p.contains(b)) problems.add(at + b + " outside the picture");
                        if (b.intersects(middle)) problems.add(at + b + " in the middle third");
                        for (Map.Entry<String, Map<OsdElement, Rectangle2D>> base : baseBoxes.entrySet())
                            for (Map.Entry<OsdElement, Rectangle2D> x : base.getValue().entrySet())
                                if (x.getValue().intersects(b)) problems.add(at + b + " over the base OSD's " + x.getKey() + " "
                                        + x.getValue().getBounds() + " (" + base.getKey() + ")");
                        for (Map.Entry<String, List<Rectangle>> o : others.entrySet())
                            for (Rectangle r : o.getValue())
                                if (r.intersects(b)) problems.add(at + b + " over " + o.getKey() + " " + r);
                    }
                }
            }
        }
        assertTrue(judged >= 8, "judged: " + judged);
        assertTrue(problems.isEmpty(), String.join(System.lineSeparator(), problems));
    }

    /**
     * The pictures for the eye (round7\g-battery-*.png when that folder is there): the whole picture of a rover with the
     * pilot's layout - the base OSD from a rover's figures, every rover element's sample, the two battery elements from
     * the rover's real figures (fresh, low, old) - and the top left close up.
     */
    @Test
    void pictures() throws Exception {
        File dir = new File(System.getenv().getOrDefault("LOCALAPPDATA", ""), "DraupneRover/round7");
        int w = 1280, h = 720;
        Rectangle p = new Rectangle(0, 0, w, h);
        OsdLayout ground = OsdLayout.forGround(OsdLayout.defaults());
        RoverOsdElement.Context preview = new RoverOsdElement.Context(null, null, null, false, true, 0, p);
        Object[][] cases = {{"fresh", 15_480, false}, {"low", 12_720, false}, {"old", 15_480, true}};
        for (Object[] k : cases) {
            FcTelemetry t = new FcTelemetry();
            OsdRenderer.Data d = roverData(t, (Integer) k[1]);
            BufferedImage img = RoverMenuShots.picture(w, h, false);
            Graphics2D g = img.createGraphics();
            new OsdRenderer().paint(g, 0, 0, w, h, d, ground, null);
            de.droiddrone.pc.rover.RoverDriving rover = RoverLinkDownDisconnectTest.drivingAsTheWindowBuildsIt(true); // 4S: never set
            long now = MonoClock.ms() + ((Boolean) k[2] ? RoverBattery.STALE_MS + 1 : 0);
            RoverOsdElement.Context real = new RoverOsdElement.Context(rover, null, t, false, false, now, p);
            for (RoverOsdItems.Item i : RoverOsdAllTest.roverItems()) {
                Rectangle2D box = RoverOsdItems.boxIn(p, ground, i.key());
                if (box == null) continue;
                if (i.key().equals(RoverDriveElements.WARNINGS))
                    RoverDriveOsd.paintWarnings(g, box, RoverDriveElements.sampleWarnings(2), p);
                else i.e().painter().paint(g, box, MINE.contains(i.key()) ? real : preview);
            }
            g.dispose();
            assertTrue(RoverNoEfficiencyTest.lit(img, RoverOsdItems.boxIn(p, ground, RoverBatteryOsd.METER)) > 0);
            if (dir.isDirectory()) {
                javax.imageio.ImageIO.write(img, "png", new File(dir, "g-battery-" + w + "-" + k[0] + ".png"));
                BufferedImage close = new BufferedImage(1280, 400, BufferedImage.TYPE_INT_RGB);
                Graphics2D c = close.createGraphics();
                c.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                c.drawImage(img, 0, 0, 1280, 400, 0, 0, 640, 200, null); // the top left, twice the size
                c.dispose();
                javax.imageio.ImageIO.write(close, "png", new File(dir, "g-battery-" + w + "-" + k[0] + "-closeup.png"));
            }
        }
    }
}
