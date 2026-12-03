package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import java.awt.Graphics2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 11 (D1, the pilot: "Age sticks from OSD", for "Rovers and drones"): PICTURE AGE ("AGE 24MS") and STICKS AGE
 * ("STICKS 12 MS") are off by default on a drone's and a rover's OSD, and still in SETTINGS > OSD to switch on. A pilot
 * whose saved layout has them on (every pilot who ever saved it: the file keeps every element's line) gets them off
 * once; the settings file is marked, and what he chooses after that is kept.
 */
class OsdAgesOffTest {
    /** The pilot's two lines as his settings file has them today (round6\pilot-osd-layout.properties, 2 Dec 22:32). */
    static Map<String, String> pilotsFileBefore() {
        Map<String, String> m = new HashMap<>();
        m.put("osd.pictureAge", "on,0.98594,0.23056");
        m.put("osd.sticksAge", "on,0.98594,0.26667");
        m.put("osd.ping", "on,0.98594,0.05556");
        m.put("osd.clock", "off,0.50000,0.15278");
        m.put("osd.g2g", "on,0.98594,0.30278"); // an extra he could have switched on: kept
        return m;
    }

    @Test
    void offByDefaultForDronesAndRoversAndStillThereToSwitchOn() {
        for (OsdLayout l : new OsdLayout[]{OsdLayout.defaults(), OsdLayout.forGround(OsdLayout.defaults())}) {
            assertFalse(l.isOn(OsdElement.PICTURE_AGE), "PICTURE AGE off" + (l.ground() ? " (rover)" : " (drone)"));
            assertFalse(l.isOn(OsdElement.STICKS_AGE), "STICKS AGE off" + (l.ground() ? " (rover)" : " (drone)"));
        }
        assertTrue(OsdSettingsDialog.sectionItems(false).contains(OsdElement.PICTURE_AGE), "listed in SETTINGS > OSD");
        assertTrue(OsdSettingsDialog.sectionItems(false).contains(OsdElement.STICKS_AGE));
        for (OsdElement e : new OsdElement[]{OsdElement.PICTURE_AGE, OsdElement.STICKS_AGE}) {
            assertTrue(e.hideable && e.movable, e + ": switched and moved as before");
            OsdLayout.Placement d = OsdLayout.defaults().get(e);
            OsdLayout on = OsdLayout.defaults().with(e, new OsdLayout.Placement(true, d.x(), d.y()));
            assertTrue(on.isOn(e), e + " switched on");
            assertTrue(OsdLayout.forGround(on).isOn(e), e + " on a rover's OSD too once on");
        }
    }

    @Test
    void theDronesOsdDrawsNeitherByDefaultTheRestAsBefore() {
        for (OsdLayout l : new OsdLayout[]{OsdLayout.defaults(), OsdLayout.forGround(OsdLayout.defaults())}) {
            Map<OsdElement, Rectangle2D> drawn = drawn(l);
            assertFalse(drawn.containsKey(OsdElement.PICTURE_AGE), "no AGE .. MS");
            assertFalse(drawn.containsKey(OsdElement.STICKS_AGE), "no STICKS .. MS");
            assertTrue(drawn.containsKey(OsdElement.PING) && drawn.containsKey(OsdElement.VIDEO) && drawn.containsKey(OsdElement.BANNER),
                    "the elements round them still drawn: " + drawn.keySet());
        }
        OsdLayout.Placement p = OsdLayout.defaults().get(OsdElement.STICKS_AGE);
        Map<OsdElement, Rectangle2D> on = drawn(OsdLayout.defaults().with(OsdElement.STICKS_AGE, new OsdLayout.Placement(true, p.x(), p.y())));
        assertTrue(on.containsKey(OsdElement.STICKS_AGE), "switched on: drawn where it always was");
    }

    @Test
    void aSavedOnFromBeforeIsSwitchedOffOnceAndTheFileIsMarked() {
        Map<String, String> file = pilotsFileBefore();
        assertTrue(OsdLayout.agesOffDue(file::get), "his file has not had it yet");
        OsdLayout l = OsdLayout.load(file::get);
        assertFalse(l.isOn(OsdElement.PICTURE_AGE), "his saved 'on' read as off");
        assertFalse(l.isOn(OsdElement.STICKS_AGE));
        assertEquals(0.98594, l.get(OsdElement.PICTURE_AGE).x(), 1e-5, "where he put it is kept");
        assertEquals(0.23056, l.get(OsdElement.PICTURE_AGE).y(), 1e-5);
        assertTrue(l.isOn(OsdElement.PING), "his other lines as saved");
        assertFalse(l.isOn(OsdElement.CLOCK));
        assertTrue(l.isOn(OsdElement.G2G));
        // the window's one save at its first start: the two lines off where they stand, and the mark
        Map<String, String> once = OsdLayout.agesOff(file::get);
        assertEquals(Map.of("osd.pictureAge", "off,0.98594,0.23056", "osd.sticksAge", "off,0.98594,0.26667",
                OsdLayout.AGES_OFF_KEY, "done"), once);
        file.putAll(once);
        assertFalse(OsdLayout.agesOffDue(file::get), "done once");
        OsdLayout again = OsdLayout.load(file::get);
        assertEquals(l, again, "the file now says what he sees");
        assertEquals(OsdElement.values().length, again.toSettings().size(), "the OSD's own save writes its lines as before");
    }

    @Test
    void aLaterChoiceOfThePilotIsKept() {
        Map<String, String> file = pilotsFileBefore();
        file.putAll(OsdLayout.agesOff(file::get)); // the window's one save at its first start
        OsdLayout.Placement p = OsdLayout.load(file::get).get(OsdElement.PICTURE_AGE);
        OsdLayout on = OsdLayout.load(file::get).with(OsdElement.PICTURE_AGE, new OsdLayout.Placement(true, p.x(), p.y()));
        file.putAll(on.toSettings()); // SETTINGS > OSD: he switches PICTURE AGE on again
        OsdLayout back = OsdLayout.load(file::get); // the next start
        assertTrue(back.isOn(OsdElement.PICTURE_AGE), "his choice after the change is kept");
        assertFalse(back.isOn(OsdElement.STICKS_AGE), "the other stays off");
        assertFalse(OsdLayout.agesOffDue(file::get), "nothing written again");
    }

    @Test
    void aNewPcGetsOnlyTheMark() {
        Map<String, String> none = new HashMap<>();
        OsdLayout l = OsdLayout.load(none::get);
        assertFalse(l.isOn(OsdElement.PICTURE_AGE));
        assertFalse(l.isOn(OsdElement.STICKS_AGE));
        assertTrue(OsdLayout.agesOffDue(none::get));
        assertEquals(Map.of(OsdLayout.AGES_OFF_KEY, "done"), OsdLayout.agesOff(none::get), "no OSD line written for it");
        none.putAll(OsdLayout.agesOff(none::get));
        OsdLayout.Placement p = OsdLayout.defaults().get(OsdElement.STICKS_AGE);
        none.putAll(l.with(OsdElement.STICKS_AGE, new OsdLayout.Placement(true, p.x(), p.y())).toSettings()); // switched on later
        assertTrue(OsdLayout.load(none::get).isOn(OsdElement.STICKS_AGE), "kept");
        Map<String, String> off = Map.of("osd.pictureAge", "off,0.98594,0.23056");
        assertEquals(Map.of(OsdLayout.AGES_OFF_KEY, "done"), OsdLayout.agesOff(off::get), "off already: only the mark");
    }

    static Map<OsdElement, Rectangle2D> drawn(OsdLayout l) {
        BufferedImage img = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        Map<OsdElement, Rectangle2D> bounds = new EnumMap<>(OsdElement.class);
        new OsdRenderer().paint(g, 0, 0, 1280, 720, new OsdPreview().data(), l, bounds);
        g.dispose();
        return bounds;
    }
}
