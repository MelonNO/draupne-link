package de.droiddrone.pc.gui;

import de.droiddrone.common.DataReader;
import de.droiddrone.common.DataWriter;
import de.droiddrone.common.FcCommon;
import de.droiddrone.common.FcInfo;
import de.droiddrone.common.TelemetryData;
import de.droiddrone.common.TelemetryRecords;
import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.rover.RoverBattery;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverOsdElement;
import de.droiddrone.pc.rover.RoverSettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 7, the pilot: "make the battery cell count be a adjustable value. Show the per cell count in the top left and
 * also show a battery % meter." Two movable rover OSD elements in the base OSD's text (volts per cell, the meter) - top
 * left by default, movable, sized, on / off in the OSD editor's ROVER section, never on a drone's video - fed by the
 * link's telemetry over the rover's own count, which ROVER > WARNINGS > "Battery cells" sets per rover by its name.
 */
class RoverBatteryOsdTest {
    /** ArduRover on a ground rover (MAV_TYPE 10), as the Pi reports it. */
    static final FcInfo ROVER = new FcInfo(FcInfo.FC_VARIANT_ARDUPILOT, 4, 7, 3, 0, 0, 3, 10);

    /** The rover's pack voltage as the Pi forwards SYS_STATUS (the phone's Mavlink.java record). */
    static void pack(FcTelemetry t, int millivolts) throws IOException {
        DataWriter w = new DataWriter(true);
        w.writeByte((byte) Math.round(millivolts / 4100f));
        w.writeShort((short) millivolts);
        w.writeByte((byte) 80);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        TelemetryRecords.write(new TelemetryData(FcCommon.DD_MAVLINK_SYS_STATUS, w.getData()), ROVER, new DataOutputStream(bytes));
        t.parse(new DataReader(bytes.toByteArray(), true), ROVER);
    }

    static RoverOsdItems.Item item(String key) {
        RoverOsdItems.Item i = RoverOsdItems.find(key);
        assertNotNull(i, key + " joined");
        return i;
    }

    static final Rectangle P = new Rectangle(0, 0, 1280, 720);

    @Test
    void twoMovableSizedElementsTopLeftInTheRoverSection() {
        for (String key : List.of(RoverBatteryOsd.CELL_VOLTS, RoverBatteryOsd.METER)) {
            RoverOsdItems.Item i = item(key);
            assertTrue(i.movable() && i.sized() && i.hideable() && i.defaultOn(), key + ": movable, sized, on / off, on at first");
            OsdLayout.Placement at = OsdLayout.defaultPlacement(i);
            assertTrue(at.x() < 1 / 3.0 && at.y() < 0.12, key + " top left: " + at);
            assertTrue(OsdSettingsDialog.sectionItems(true).contains(i), key + " in the editor's ROVER section");
            assertFalse(OsdSettingsDialog.sectionItems(false).contains(i), key + " not in the DRONE section");
            assertFalse(OsdLayout.defaults().isOn(i), key + ": never on a drone's layout");
            assertTrue(OsdLayout.forGround(OsdLayout.defaults()).isOn(i), key + ": on a rover's");
        }
        Rectangle2D volts = RoverOsdItems.boxIn(P, OsdLayout.forGround(OsdLayout.defaults()), RoverBatteryOsd.CELL_VOLTS);
        Rectangle2D meter = RoverOsdItems.boxIn(P, OsdLayout.forGround(OsdLayout.defaults()), RoverBatteryOsd.METER);
        assertTrue(meter.getY() >= volts.getMaxY(), "the meter under the volts: " + volts + " " + meter);
    }

    @Test
    void movedResizedOrHiddenAndFoundAgainAfterARestart() {
        OsdLayout l = OsdLayout.defaults()
                .with(item(RoverBatteryOsd.CELL_VOLTS), new OsdLayout.Placement(true, 0.03, 0.30, OsdLayout.SIZE_LARGE))
                .with(item(RoverBatteryOsd.METER), new OsdLayout.Placement(false, RoverBatteryOsd.X, RoverBatteryOsd.METER_Y));
        Map<String, String> file = new HashMap<>(l.toSettings());
        assertEquals("on,0.03000,0.30000,large", file.get("osd." + RoverBatteryOsd.CELL_VOLTS));
        assertTrue(file.get("osd." + RoverBatteryOsd.METER).startsWith("off,"));
        OsdLayout again = OsdLayout.forGround(OsdLayout.load(file::get)); // the next start, a rover connected
        Rectangle2D b = RoverOsdItems.boxIn(P, again, RoverBatteryOsd.CELL_VOLTS);
        assertEquals(0.03 * 1280, b.getX(), 1e-9);
        assertEquals(0.30 * 720, b.getY(), 1e-9);
        assertEquals(1.3 * RoverBatteryOsd.HEIGHT_SHARE * 720, b.getHeight(), 1e-9, "large");
        assertNull(RoverOsdItems.boxIn(P, again, RoverBatteryOsd.METER), "hidden, and hidden after a restart");
    }

    // ------------------------------------------------------------------ drawn from the rover's telemetry and count

    final FcTelemetry t = new FcTelemetry();
    final Map<String, String> settings = new HashMap<>();

    RoverDriving roverAlpha() {
        RoverDriving d = RoverLinkDownDisconnectTest.drivingAsTheWindowBuildsIt(true);
        d.settings(new RoverSettings(settings::get, settings::putAll));
        d.name("RoverAlpha");
        return d;
    }

    static int lit(BufferedImage img, Rectangle2D r) {
        return RoverNoEfficiencyTest.lit(img, r);
    }

    /** One element painted, as the layout system paints it, at its default box; the picture. */
    BufferedImage paint(String key, RoverOsdElement.Context c) {
        BufferedImage img = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        item(key).e().painter().paint(g, RoverOsdItems.boxIn(P, OsdLayout.forGround(OsdLayout.defaults()), key), c);
        g.dispose();
        return img;
    }

    @Test
    void theReadingIsThePackOverTheRoversOwnCount() throws IOException {
        RoverDriving d = roverAlpha();
        pack(t, 15_480);
        RoverOsdElement.Context c = new RoverOsdElement.Context(d, null, t, false, false, MonoClock.ms(), P);
        assertEquals("3.87V", RoverBatteryOsd.reading(c).voltsText(), "4S: the default");
        assertEquals("79%", RoverBatteryOsd.reading(c).percentText());
        settings.putAll(RoverBattery.setting("RoverAlpha", 3)); // ROVER > WARNINGS > Battery cells: 3S
        assertEquals("5.16V", RoverBatteryOsd.reading(c).voltsText(), "its own count from the next frame");
        assertEquals("100%", RoverBatteryOsd.reading(c).percentText());
        assertEquals("--%", RoverBatteryOsd.reading(new RoverOsdElement.Context(null, null, t, false, false, MonoClock.ms(), P)).percentText(),
                "no driving (no rover's count): --, never a guess");
        assertEquals("--%", RoverBatteryOsd.reading(new RoverOsdElement.Context(d, null, t, true, false, MonoClock.ms(), P)).percentText(),
                "the flight controller lost: --");
        assertEquals("79%", RoverBatteryOsd.reading(new RoverOsdElement.Context(null, null, null, false, true, 0, P)).percentText(),
                "the editor's sample");
    }

    @Test
    void drawnInsideItsBoxOnlyAndGreyWhenOld() throws IOException {
        RoverDriving d = roverAlpha();
        pack(t, 15_480);
        for (String key : List.of(RoverBatteryOsd.CELL_VOLTS, RoverBatteryOsd.METER)) {
            Rectangle2D box = RoverOsdItems.boxIn(P, OsdLayout.forGround(OsdLayout.defaults()), key);
            BufferedImage img = paint(key, new RoverOsdElement.Context(d, null, t, false, false, MonoClock.ms(), P));
            int in = lit(img, box), all = lit(img, P);
            assertTrue(in > 150, key + " drawn: " + in);
            assertEquals(all, in, key + ": nothing outside its box");
            BufferedImage old = paint(key, new RoverOsdElement.Context(d, null, t, false, false, MonoClock.ms() + RoverBattery.STALE_MS + 1, P));
            assertTrue(lit(old, box) > 100, key + ": an old voltage is still drawn (grey, \"--\")");
        }
        RoverBattery.Reading fine = new RoverBattery.Reading(3.87, false), low = new RoverBattery.Reading(3.18, false),
                critical = new RoverBattery.Reading(2.95, false), old = new RoverBattery.Reading(3.87, true);
        assertEquals(OsdRenderer.WHITE, RoverBatteryOsd.textColor(fine));
        assertEquals(Theme.OK, RoverBatteryOsd.barColor(fine));
        assertEquals(OsdRenderer.YELLOW, RoverBatteryOsd.textColor(low), "LOW at 3.2 V a cell: the warning's colour");
        assertEquals(OsdRenderer.RED, RoverBatteryOsd.textColor(critical), "CRITICAL at 3.0 V a cell");
        assertEquals(OsdRenderer.RED, RoverBatteryOsd.barColor(critical));
        assertEquals(Theme.MUTED, RoverBatteryOsd.textColor(old), "old: grey");
        assertNull(RoverBatteryOsd.barColor(old), "old: the bar empty");
        assertNull(RoverBatteryOsd.barColor(RoverBattery.Reading.NONE));
    }

    // ------------------------------------------------------------------ the ROVER menu: WARNINGS > Battery cells

    RoverMenu menu;
    String chosen = "RoverAlpha";

    @AfterEach
    void stop() {
        if (menu != null) menu.stop();
    }

    @Test
    void theCountIsSetPerRoverInTheRoverMenusWarnings() throws Exception {
        SwingUtilities.invokeAndWait(() -> menu = new RoverMenu(() -> null, null, settings::get, settings::putAll, () -> chosen, () -> { }, () -> { }));
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.menu(); // round 9: WARNINGS is a page of the tab, Battery cells a - / + row on it
            menu.open(RoverMenu.WARNINGS);
            MenuRows.StepRow row = (MenuRows.StepRow) RoverTabTest.row(m, "BATTERY CELLS");
            assertNotNull(row, "ROVER > WARNINGS > Battery cells");
            assertEquals("4S", row.value(), "never set: 4");
            for (int i = 0; i < 5; i++) RoverTabTest.step(m, "BATTERY CELLS", -1);
            assertEquals("1S", row.value(), "1S the fewest");
            for (int i = 0; i < 20; i++) RoverTabTest.step(m, "BATTERY CELLS", 1);
            assertEquals("14S", row.value(), "14S the most");
            for (int i = 0; i < 8; i++) RoverTabTest.step(m, "BATTERY CELLS", -1);
        });
        assertEquals("6", settings.get("rover.battery.RoverAlpha.cells"), "kept in this PC's settings by the rover's name");
        assertEquals(6, RoverBattery.cells(settings::get, "RoverAlpha"));
        assertEquals(4, RoverBattery.cells(settings::get, "RoverBravo"), "another rover: its own");
        chosen = "RoverBravo";
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.menu();
            menu.open(RoverMenu.WARNINGS);
            assertEquals("4S", ((MenuRows.StepRow) RoverTabTest.row(m, "BATTERY CELLS")).value(), "RoverBravo's");
            chosen = "RoverAlpha";
            menu.open(RoverMenu.WARNINGS);
            assertEquals("6S", ((MenuRows.StepRow) RoverTabTest.row(m, "BATTERY CELLS")).value(), "RoverAlpha's, read back");
        });
        chosen = "MobileWhiskey";
        SwingUtilities.invokeAndWait(() -> {
            JPopupMenu m = menu.menu();
            menu.open(RoverMenu.WARNINGS);
            assertFalse(RoverTabTest.titles(m).contains("BATTERY CELLS"), "no rover chosen: no row");
        });
    }
}
