package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.RoverUiPart;
import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 3: builder N's UI part joins by META-INF/services, draws the parked rover's short line above the health line
 * and out of the picture's centre (offscreen; PNGs with DRAUPNE_SHOTS).
 */
class RoverParkUiTest {
    static RoverWire.State parked(int power, int running, int view, int views, int alerts) {
        RoverWire.State s = RoverHealthShotTest.everyWarning();
        s.extras.put(RoverParkWire.EXTRA_PARK, new RoverParkWire.Park(power, 1, running, view, views, alerts, 20, running).encode());
        return s;
    }

    /** The PARKED items in G's own menu painter (the drive items beside them as G's shot has them). */
    @Test
    void theParkedItemsInThePadMenu() throws Exception {
        java.util.List<de.droiddrone.pc.rover.PadMenu.Line> lines = new java.util.ArrayList<>();
        lines.add(new de.droiddrone.pc.rover.PadMenu.Line("DRIVING", "THROTTLE LIMIT", "40 %", true));
        for (RoverWire.State s : new RoverWire.State[]{parked(RoverParkWire.Park.NORMAL, 0, 0, 1, 0), parked(RoverParkWire.Park.NORMAL, 0, 0, 3, 0)}) {
            de.droiddrone.pc.rover.park.RoverParkMenu m = new de.droiddrone.pc.rover.park.RoverParkMenu(() -> s, (i, v) -> {});
            java.util.List<de.droiddrone.pc.rover.PadMenu.Line> all = new java.util.ArrayList<>(lines);
            for (de.droiddrone.pc.rover.PadMenu.Item it : m.items()) all.add(new de.droiddrone.pc.rover.PadMenu.Line(it.section(), it.label(), it.value(), it.enabled()));
            de.droiddrone.pc.rover.PadMenu.View v = new de.droiddrone.pc.rover.PadMenu.View(true, all, 1);
            String dir = System.getenv("DRAUPNE_SHOTS");
            for (int[] size : new int[][]{{1280, 720}, {1920, 1080}}) {
                BufferedImage img = RoverHealthShotTest.picture(size[0], size[1], true);
                Graphics2D g = img.createGraphics();
                assertTrue(RoverOsd.paintMenu(g, new Rectangle(0, 0, size[0], size[1]), v));
                g.dispose();
                if (dir != null && !dir.isBlank()) {
                    Files.createDirectories(Path.of(dir));
                    String views = all.get(2).value().startsWith("3") ? "3views" : "1view";
                    javax.imageio.ImageIO.write(img, "png", Path.of(dir, "N-menu-parked-" + views + "-" + size[0] + "x" + size[1] + ".png").toFile());
                }
            }
        }
    }

    @Test
    void itJoinsByItsServiceLine() {
        assertTrue(RoverUiPart.all().stream().anyMatch(p -> p instanceof RoverParkUi), "listed in META-INF/services");
    }

    @Test
    void theLineDrawsAboveTheHealthLineAndOutOfTheCentre() throws Exception {
        String dir = System.getenv("DRAUPNE_SHOTS");
        for (int[] size : new int[][]{{1280, 720}, {1920, 1080}}) {
            for (boolean busy : new boolean[]{false, true}) {
                RoverWire.State s = parked(RoverParkWire.Park.OVERWATCH, RoverParkWire.OVERWATCH_SWEEP, 1, 4, 1);
                BufferedImage img = RoverHealthShotTest.picture(size[0], size[1], busy), before = RoverHealthShotTest.picture(size[0], size[1], busy);
                Graphics2D g = img.createGraphics();
                Rectangle pic = new Rectangle(0, 0, size[0], size[1]);
                assertTrue(RoverParkUi.paintLine(g, pic, de.droiddrone.pc.rover.park.RoverParkText.osdLine(s)));
                assertTrue(RoverOsd.paintHealth(g, pic, s));
                g.dispose();
                for (int x = size[0] / 2 - 80; x < size[0] / 2 + 80; x += 4)
                    for (int y = size[1] / 2 - 80; y < size[1] / 2 + 80; y += 4) assertEquals(before.getRGB(x, y), img.getRGB(x, y), "the centre left alone");
                if (dir != null && !dir.isBlank()) {
                    Files.createDirectories(Path.of(dir));
                    javax.imageio.ImageIO.write(img, "png", Path.of(dir, "N-parked-line-" + size[0] + "x" + size[1] + (busy ? "-busy" : "-grey") + ".png").toFile());
                }
            }
        }
        assertFalse(RoverParkUi.paintLine(RoverHealthShotTest.picture(10, 10, false).createGraphics(), new Rectangle(0, 0, 10, 10), ""));
    }
}
