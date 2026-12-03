package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.RoverOsdElement;
import de.droiddrone.pc.rover.park.RoverZones;
import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 9 (R3, the pilot: "get a message in the osd in the same betaflight style select zone 1 by pressing A"): the
 * zones' line is a movable rover OSD element like the others - always on (it is the step the pilot is in), drawn only
 * while zones are chosen (and a few seconds after), in the warnings box's own text (the base OSD's value font,
 * outlined), left of the middle third. Pictures with the pilot's layout at 1280 x 720 go to round9\ (not the repo).
 */
class RoverZonesOsdTest {
    static RoverWire.State rover(int choosing, int of) {
        RoverWire.State s = new RoverWire.State();
        s.extras.put(RoverParkWire.EXTRA_PARK, new RoverParkWire.Park(RoverParkWire.Park.NORMAL, 1, 0, 0, 0, 0, 20,
                RoverParkWire.OVERWATCH_HOLD, choosing, of, 0, 1).encode());
        return s;
    }

    static int painted(BufferedImage img) {
        int n = 0;
        for (int x = 0; x < img.getWidth(); x++) for (int y = 0; y < img.getHeight(); y++) if ((img.getRGB(x, y) >>> 24) > 16) n++;
        return n;
    }

    @Test
    void anElementAlwaysOnLeftOfTheMiddleDrawnOnlyWhileZonesAreChosen() throws Exception {
        RoverOsdItems.Item item = RoverOsdItems.find(RoverParkUi.ZONES);
        assertNotNull(item, "declared as a rover OSD element");
        assertFalse(item.hideable(), "always on: it is the step the pilot is in");
        Rectangle p = new Rectangle(0, 0, 1280, 720);
        OsdLayout ground = OsdLayout.forGround(OsdLayout.defaults());
        Rectangle2D box = RoverOsdItems.boxIn(p, ground, RoverParkUi.ZONES);
        assertNotNull(box);
        assertTrue(box.getMaxX() < p.width / 3.0, "left of the middle third: " + box);

        BufferedImage none = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = none.createGraphics();
        item.e().painter().paint(g, box, new RoverOsdElement.Context(null, rover(0, 0), null, false, false, 0, p));
        g.dispose();
        assertEquals(0, painted(none), "no zones being chosen: nothing");

        BufferedImage on = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_ARGB);
        g = on.createGraphics();
        item.e().painter().paint(g, box, new RoverOsdElement.Context(null, rover(2, 4), null, false, false, 0, p));
        g.dispose();
        assertTrue(painted(on) > 500, "ZONE 2 OF 4 drawn (a watcher's PC too: the rover's own word)");
        assertEquals(List.of("ZONE 2 OF 4 - AIM, PRESS A", "VIEW CANCELS"), RoverParkUi.zoneLines(null, rover(2, 4)));
        assertEquals("ZONE 1 OF 8 - AIM, PRESS A", RoverZones.zoneLine(1, 8));

        // the pilot's layout over the base OSD, with the line - for the coordinator to look at
        File dir = new File(System.getenv().getOrDefault("LOCALAPPDATA", ""), "DraupneRover/round9");
        if (dir.isDirectory()) {
            for (int[] k : new int[][]{{1, 4}, {4, 4}}) {
                BufferedImage img = RoverMenuShots.picture(1280, 720, true);
                Graphics2D t = img.createGraphics();
                new OsdRenderer().paint(t, 0, 0, 1280, 720, new OsdPreview().data().withFleet(null), ground, null);
                RoverOsdElement.Context preview = new RoverOsdElement.Context(null, null, null, false, true, 0, p);
                for (RoverOsdItems.Item i : RoverOsdItems.all()) {
                    if (i.key().equals(RoverParkUi.ZONES) || i.key().equals(RoverDriveElements.WARNINGS)) continue;
                    Rectangle2D b = RoverOsdItems.boxIn(p, ground, i.key());
                    if (b != null) i.e().painter().paint(t, b, preview);
                }
                item.e().painter().paint(t, box, new RoverOsdElement.Context(null, rover(k[0], k[1]), null, false, false, 0, p));
                t.dispose();
                javax.imageio.ImageIO.write(img, "png", new File(dir, "r3-osd-zone-" + k[0] + "-of-" + k[1] + ".png"));
            }
        }
    }
}
