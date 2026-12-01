package de.droiddrone.pc.sitl;

import de.droiddrone.common.group.GeoLocal;
import de.droiddrone.pc.fleet.LabBtr;
import de.droiddrone.pc.fleet.LabGround;
import de.droiddrone.pc.setup.ardu.FakeArduPilot;
import de.droiddrone.pc.setup.ardu.MavSession;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The SITL lab's uses of its terrain (2026-11-25, AG-TERRAIN): the drones' setup, a drone flown into the BTR on a road
 * lower than its post, the BTR's hits once SITL's ground is the lab's, and - with this PC's lab place and map tiles -
 * SITL's ground on every post's BTR road.
 */
class LabTerrainTest {
    @Test
    void eachDroneIsSetUpWithTheLabsTerrain() throws Exception {
        FakeArduPilot fake = new FakeArduPilot();
        fake.params.put("TERRAIN_ENABLE", 0f); // Drone setup's
        fake.params.put("SIM_TERRAIN", 1f); // SITL Copter 4.7.3's defaults (its lab logs)
        fake.params.put("TERRAIN_SPACING", 100f);
        fake.params.put("TERRAIN_CACHE_SZ", 12f);
        try (MavSession fc = new MavSession(fake)) {
            assertTrue(fc.awaitHeartbeat(5000));
            SitlLab.labTerrain(fc);
        }
        assertEquals(1f, fake.params.get("TERRAIN_ENABLE"), "Drone setup's 0 undone in the lab");
        assertEquals(1f, fake.params.get("SIM_TERRAIN"));
        assertEquals((float) LabGround.GRID_M, fake.params.get("TERRAIN_SPACING"), "the camera's grid");
        assertEquals(128f, fake.params.get("TERRAIN_CACHE_SZ"));
    }

    @Test
    void anEarlierLabsTerrainIsGoneAtTheStart() throws Exception {
        Assumptions.assumeTrue(ArduSitl.installed(), "ArduPilot SITL not installed");
        Path t = ArduSitl.home().resolve("run57").resolve("terrain"); // the agents' own instances 55 - 58
        Files.createDirectories(t);
        Files.writeString(t.resolve("N61E011.DAT"), "an earlier lab's ground");
        SitlLab.freshTerrain(57);
        assertFalse(Files.exists(t.resolve("N61E011.DAT")));
        SitlLab.freshTerrain(57); // nothing there: nothing to do
    }

    /**
     * Rena's post 1 stands 14 m over the BTR's road: flown into the BTR, the drone goes down to 1 m over the road - 13 m
     * under its home - not to 0.5 m over its home (13 m over the BTR, where it "landed in the air").
     */
    @Test
    void aDroneFlownIntoTheBtrGoesDownToItsRoadBelowItsHome() {
        assertEquals(229.4 + 1 - 243.7, LabForBench.intoBtrOverHome(229.4, 243.7), 1e-9);
        assertEquals(1.0, LabForBench.intoBtrOverHome(243.7, 243.7), 1e-9, "on its home's ground: 1 m over it");
        assertEquals(6.0, LabForBench.intoBtrOverHome(248.7, 243.7), 1e-9, "higher ground: over it");
    }

    /**
     * With the lab's terrain a drone has no floor of its home's height any more: 9 m over the BTR (5 m under its home,
     * once "as low as it can go") is over it, not in it; 1 m over the road it is in it. Without the terrain (SITL flat at
     * home) the floor is kept.
     */
    @Test
    void withTheLabsTerrainADroneOverTheBtrBelowItsHomeIsNoHit() {
        double[][] s = LabBtr.across(0, 0, 0, 60, 40);
        LabBtr b = new LabBtr(null, s[0], s[1]); // the road at the lab's ground (0)
        b.start(0);
        double[] q = b.pose(5000);
        double homeOverLab = 14;
        assertTrue(Double.isNaN(SitlLab.floor(true, homeOverLab)));
        assertEquals(homeOverLab, SitlLab.floor(false, homeOverLab));
        double floor = SitlLab.floor(true, homeOverLab);
        assertFalse(b.touches(q[0], q[1], 9, floor, 5000), "9 m over the BTR: over it");
        assertTrue(b.touches(q[0], q[1], 1, floor, 5000), "1 m over the road: in it");
        assertTrue(b.touches(q[0], q[1], 9, SitlLab.floor(false, homeOverLab), 5000), "SITL flat at home: as low as it can go");
    }

    /**
     * This PC's lab (its settings' place and posts, the map's own height tiles, read only; skipped without them): SITL's
     * ground on each post's BTR road - ArduPilot's grid at the lab's spacing, from the drone's home - within 2 m of the
     * road the camera draws and the BTR drives on. At ArduPilot's own 100 m it was 7.6 m over the road in front of post 1.
     */
    @Test
    void onEveryPostsBtrRoadSitlsGroundIsTheLabsGround() throws Exception {
        Path settingsFile = Path.of(System.getenv().getOrDefault("LOCALAPPDATA", ""), "DraupneBench", "sitl-lab.settings");
        Path tiles = Path.of(System.getenv().getOrDefault("APPDATA", ""), "DraupneLink", "tiles");
        Assumptions.assumeTrue(Files.isRegularFile(settingsFile) && Files.isDirectory(tiles.resolve("terrarium")), "no lab settings or height tiles here");
        SitlLabSettings set = SitlLabSettings.read(settingsFile, Map.of());
        Assumptions.assumeTrue(set.placeGiven() && !set.posts().isEmpty(), "no place and posts");
        double lat = set.lat(), lon = set.lon();
        de.droiddrone.pc.map.TileCache cache = de.droiddrone.pc.map.TileCache.neverLoading(tiles);
        Double h0 = new de.droiddrone.pc.route.TerrariumLookup(cache).heightM(lat, lon);
        Assumptions.assumeTrue(h0 != null && !h0.isNaN(), "no height tile at the place");
        LabGround g = LabGround.build(lat, lon, h0, cache);
        BiFunction<Double, Double, Double> ground = (la, lo) -> h0 + g.heightAt(GeoLocal.north(lat, lon, la, lo), GeoLocal.east(lat, lon, la, lo));
        List<SitlLabSettings.Post> posts = set.posts();
        for (int k = 0; k < posts.size(); k++) {
            SitlLabSettings.Post w = posts.get(k);
            double[] home = {w.lat(), w.lon()};
            double[][] st = LabBtr.seenStretch(g, GeoLocal.north(lat, lon, w.lat(), w.lon()), GeoLocal.east(lat, lon, w.lat(), w.lon()), w.headingDeg(), SitlLab.BTR_HALF_M);
            ArduTerrainGrid lab = new ArduTerrainGrid(TerrainServerTest.labSpacing());
            for (int i = 0; i <= 20; i++) {
                double n = st[0][0] + i / 20.0 * (st[1][0] - st[0][0]), e = st[0][1] + i / 20.0 * (st[1][1] - st[0][1]);
                double[] at = GeoLocal.offset(lat, lon, e, n);
                double want = ground.apply(at[0], at[1]);
                assertEquals(want, TerrainServerTest.sitlGround(lab, home, at, ground), 2.0, "post " + (k + 1) + ", the road's point " + i);
            }
        }
    }
}
