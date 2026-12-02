package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.roads.Mark;
import de.droiddrone.pc.rover.roads.RoadGraph;
import de.droiddrone.pc.rover.roads.RoadPath;
import de.droiddrone.pc.rover.roads.RoadPlanner;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static de.droiddrone.pc.gui.RoverRoadsBoxTest.at;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 3's marks on the map: a motorway driven against its one-way, a locked gate, a hard trail, drawn off screen.
 * With ROADS_SHOTS_DIR set, the picture is also written there to be looked at.
 */
class RoverRoadsLayerMarksTest {
    @Test
    void theNewMarksAreDrawn() throws Exception {
        RoadGraph g = new RoadGraph();
        double[][] p = {at(0, 0), at(300, 0), at(600, 0), at(1100, 0), at(1300, 0)};
        for (int i = 0; i < p.length; i++) g.node(i + 1, p[i][0], p[i][1], i == 1 ? Map.of("barrier", "gate", "locked", "yes") : null);
        g.way(10, new long[]{1, 2, 3}, Map.of("highway", "track", "tracktype", "grade2"));
        g.way(11, new long[]{4, 3}, Map.of("highway", "motorway", "oneway", "yes")); // driven 3 -> 4: against it
        g.way(12, new long[]{4, 5}, Map.of("highway", "path", "surface", "rock", "sac_scale", "alpine_hiking"));
        RoadPath path = new RoadPlanner(g).plan(at(0, 0), at(1300, 0), 10);
        assertTrue(path.found(), path.message());
        assertEquals("1.3 km, 8 min, 1 locked gate, 500 m public road, 500 m motorway, 500 m against one-way, 200 m hard trail", path.summary());
        double[] mid = at(650, 0);
        MapProjection proj = MapProjection.of(mid[0], mid[1], 14, 19, 400, 200);
        BufferedImage img = new BufferedImage(400, 200, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = img.createGraphics();
        g2.setColor(new Color(0x808080));
        g2.fillRect(0, 0, 400, 200);
        RoverRoadsLayer.paint(g2, path, proj);
        g2.dispose();
        // the motorway against its one-way: drawn last of its marks, the dashes pink over red; somewhere on it, pink
        assertTrue(anyNear(img, proj, at(700, 0), at(1000, 0), RoverRoadsLayer.AGAINST), "against one-way drawn");
        assertTrue(anyNear(img, proj, at(1150, 0), at(1250, 0), RoverRoadsLayer.HARD), "hard trail drawn");
        Point2D lock = proj.toScreen(at(300, 0)[0], at(300, 0)[1]);
        assertEquals(RoverRoadsLayer.POINT, new Color(img.getRGB((int) Math.round(lock.getX()), (int) Math.round(lock.getY()) - 6), true), "the locked gate's sign");
        assertEquals("L", RoverRoadsLayer.letter(Mark.LOCKED_GATE));
        String dir = System.getenv("ROADS_SHOTS_DIR");
        if (dir != null && !dir.isBlank()) {
            Files.createDirectories(Path.of(dir));
            ImageIO.write(img, "png", Path.of(dir, "j-roads-marks.png").toFile());
        }
    }

    /** Whether a pixel of this colour lies on the straight line between two places (every pixel along it looked at). */
    private static boolean anyNear(BufferedImage img, MapProjection proj, double[] a, double[] b, Color want) {
        Point2D pa = proj.toScreen(a[0], a[1]), pb = proj.toScreen(b[0], b[1]);
        int steps = (int) Math.max(1, pa.distance(pb));
        for (int i = 0; i <= steps; i++) {
            int x = (int) Math.round(pa.getX() + (pb.getX() - pa.getX()) * i / steps);
            int y = (int) Math.round(pa.getY() + (pb.getY() - pa.getY()) * i / steps);
            Color c = new Color(img.getRGB(x, y), true);
            if (Math.abs(c.getRed() - want.getRed()) < 30 && Math.abs(c.getGreen() - want.getGreen()) < 30 && Math.abs(c.getBlue() - want.getBlue()) < 30) return true;
        }
        return false;
    }
}
