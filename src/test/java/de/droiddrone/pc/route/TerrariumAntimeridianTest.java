package de.droiddrone.pc.route;

import de.droiddrone.pc.map.Mercator;
import de.droiddrone.pc.map.TileCache;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25 (test day, AG-UI): longitude 180 exactly (a route point there; a grid node rounded up to it) is the
 * first tile column, as -180 is - it asked for a tile one column past the world's last, which no server has.
 */
class TerrariumAntimeridianTest {
    @Test
    void longitude180IsTheFirstColumnsTile(@TempDir Path dir) throws Exception {
        double lat = -16.5;
        int z = 13, ty = (int) Math.floor(Mercator.y(lat, z) / Mercator.TILE);
        double v = 120 + 32768;
        BufferedImage img = new BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 256; y++) for (int x = 0; x < 256; x++) img.setRGB(x, y, (int) (v / 256) << 16 | (int) (v % 256) << 8);
        Path f = dir.resolve(TerrariumLookup.ID).resolve(Integer.toString(z)).resolve("0").resolve(ty + ".png");
        Files.createDirectories(f.getParent());
        ImageIO.write(img, "png", f.toFile());
        TerrariumLookup t = new TerrariumLookup(TileCache.heldWhile(dir, () -> true)); // the disk only
        assertEquals(120, t.heightM(lat, -180.0), 0.05, "-180: the first column");
        Double at180 = t.heightM(lat, 180.0);
        assertNotNull(at180, "180: the same column's tile");
        assertEquals(120, at180, 0.05);
    }
}
