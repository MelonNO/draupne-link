package de.droiddrone.pc.route;

import de.droiddrone.pc.map.Mercator;
import de.droiddrone.pc.map.TileCache;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-24: DISPATCH and a reserve's return height in flight - "looking up 847 terrain heights" then "the terrain
 * there isn't known": heights from the height tiles on this PC's disk, a tile at a time, while a drone may fly.
 */
class TerrariumLookupTest {
    private static final double LAT = 61.1859, LON = 11.3738;

    /** A Terrarium tile of one height everywhere, on disk where the tile cache keeps it. */
    private static void tile(Path dir, int z, double heightM) throws Exception {
        int tx = (int) Math.floor(Mercator.x(LON, z) / Mercator.TILE), ty = (int) Math.floor(Mercator.y(LAT, z) / Mercator.TILE);
        double v = heightM + 32768;
        int r = (int) Math.floor(v / 256), g = (int) Math.floor(v % 256), b = (int) Math.round((v - Math.floor(v)) * 256);
        BufferedImage img = new BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 256; y++) for (int x = 0; x < 256; x++) img.setRGB(x, y, r << 16 | g << 8 | b);
        Path f = dir.resolve(TerrariumLookup.ID).resolve(Integer.toString(z)).resolve(Integer.toString(tx)).resolve(ty + ".png");
        Files.createDirectories(f.getParent());
        ImageIO.write(img, "png", f.toFile());
    }

    @Test
    void heightsComeFromTheTilesOnDiskWhileADroneMayFly(@TempDir Path dir) throws Exception {
        tile(dir, 13, 251.5);
        TileCache held = TileCache.heldWhile(dir, () -> true); // a drone here may fly: the disk only
        TerrariumLookup t = new TerrariumLookup(held);
        assertEquals(251.5, t.heightM(LAT, LON), 0.05);
        assertNull(t.heightM(LAT + 1, LON + 1), "no tile on disk: not known (and nothing fetched in flight)");
    }

    /**
     * 2026-11-25 (review R16): a tile not on the disk while a drone may fly was never asked for again this run (the
     * window keeps one lookup): the map fetched it later, and the routes still had no ground there. Asked again after
     * a while.
     */
    @Test
    void aTileMissingOnceIsAskedForAgainLater(@TempDir Path dir) throws Exception {
        long[] now = {1_000_000};
        TerrariumLookup t = new TerrariumLookup(TileCache.heldWhile(dir, () -> true));
        t.clock = () -> now[0];
        assertNull(t.heightM(LAT, LON), "not on disk yet");
        tile(dir, 13, 251.5); // the map fetched it since
        now[0] += 10_000;
        assertNull(t.heightM(LAT, LON), "a moment later: not asked again yet (a route's thousands of nodes, one look)");
        now[0] += TerrariumLookup.MISSING_AGAIN_MS;
        assertEquals(251.5, t.heightM(LAT, LON), 0.05, "a while later: asked again, and there");
    }

    /**
     * D1 (review 2026-11-25): Terrarium carries the seabed - a fjord read -150 m, and FLY HERE / DISPATCH over the water
     * planned waypoints below sea level. Below 0 is sea level (errs high). A height at the decoder's cap (3276.7 m) is
     * not known, not the cap: higher ground was planned at it.
     */
    @Test
    void theSeabedReadsAsSeaLevelAndTheCapAsNotKnown(@TempDir Path dir) throws Exception {
        tile(dir, 13, -150);
        TerrariumLookup t = new TerrariumLookup(TileCache.heldWhile(dir, () -> true));
        assertEquals(0, t.heightM(LAT, LON), 0.05, "a fjord's bottom: sea level");
        Path high = dir.resolve("high");
        tile(high, 13, 4000);
        tile(high, 12, 4000);
        assertNull(new TerrariumLookup(TileCache.heldWhile(high, () -> true)).heightM(LAT, LON), "over the cap: not known");
        TerrainStore store = new TerrainStore(null);
        store.put(LAT, LON, -150); // kept from before (an older run's file)
        assertEquals(0, store.heightM(LAT, LON), 1e-9, "below sea level in the store: sea level");
    }

    @Test
    void zoom12WhenThere13IsNone(@TempDir Path dir) throws Exception {
        tile(dir, 12, 300);
        TerrariumLookup t = new TerrariumLookup(TileCache.heldWhile(dir, () -> true));
        assertEquals(300, t.heightM(LAT, LON), 0.05);
    }

    @Test
    void fillTakesTheTilesFirstThenTheService(@TempDir Path dir) throws Exception {
        tile(dir, 13, 120);
        TerrainStore store = new TerrainStore(dir.resolve("store"));
        int[] asked = {0};
        TerrainFill.Lookup service = (la, lo) -> {
            asked[0]++;
            return 999.0;
        };
        List<double[]> nodes = List.of(new double[]{LAT, LON}, new double[]{LAT + 0.0001, LON}, new double[]{LAT + 1, LON + 1});
        int found = TerrariumLookup.fill(store, nodes, new TerrariumLookup(TileCache.heldWhile(dir, () -> true)), service);
        assertEquals(3, found);
        assertEquals(1, asked[0], "only the node off the tiles went to the service");
        assertEquals(120, store.heightM(LAT, LON), 0.5);
    }
}
