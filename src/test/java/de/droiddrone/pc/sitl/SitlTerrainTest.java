package de.droiddrone.pc.sitl;

import com.MAVLink.common.msg_sim_state;
import com.MAVLink.common.msg_terrain_report;
import de.droiddrone.common.group.GeoLocal;
import de.droiddrone.pc.fleet.LabBtr;
import de.droiddrone.pc.fleet.LabGround;
import de.droiddrone.pc.setup.ardu.MavSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The SITL lab's terrain on real ArduPilot Copter (2026-11-25, AG-TERRAIN; SITL instances 55 and 56): a drone set up
 * with the lab's terrain (SitlLab.TERRAIN_PARAMS, its terrain folder fresh) and answered by the lab's TerrainServer
 * takes off from high ground, is flown down (DO_REPOSITION below its home's height, as LabForBench.flyIntoBtr flies)
 * to lower ground and LANDs there - and stands at the lab's ground's height there (SITL's own truth, SIM_STATE), not
 * at its home's, and not metres above it as at ArduPilot's 100 m grid (the pilot: a drone flown down to the BTR "lands"
 * in mid-air). Real time, a few minutes. gradlew fleetSitl --tests "*SitlTerrainTest*".
 */
@Tag("ardusitl")
class SitlTerrainTest {
    /** The made-up place: a plateau at home, a valley 150 m east (its floor 40 m wide, 30 m down, sides 1:2), running north. */
    static final double LAT = 59.9, LON = 10.7, PLATEAU = 250, DEPTH = 30, FLOOR_HALF_M = 20, SIDE_SLOPE = 0.5;
    /** Within this of the lab's ground (m): ArduPilot's heights are whole metres, its grid blends its points. */
    static final double WITHIN_M = 2.0;

    private ArduSitl sitl;
    private final List<String> texts = new CopyOnWriteArrayList<>();

    @AfterEach
    void close() {
        if (sitl != null) sitl.close();
    }

    /** The valley's middle (east of home, m): put halfway between two of ArduPilot's 100 m points, where its old grid blends most. */
    static double valleyEast() {
        double e = 150;
        double[] at = GeoLocal.offset(LAT, LON, e, 0);
        ArduTerrainGrid.Info i = new ArduTerrainGrid(100).info(at[0], at[1]);
        return e + (0.5 - i.fy()) * 100;
    }

    /** The made-up ground (m above sea level). */
    static BiFunction<Double, Double, Double> valley(double centreEastM) {
        return (lat, lon) -> {
            double off = Math.abs(GeoLocal.east(LAT, LON, lat, lon) - centreEastM);
            return PLATEAU - DEPTH + Math.min(DEPTH, SIDE_SLOPE * Math.max(0, off - FLOOR_HALF_M));
        };
    }

    @Test
    void aDroneFlownDownIntoAValleyLandsOnItsFloorNotAtHomesHeight() throws Exception {
        Assumptions.assumeTrue(ArduSitl.installed(), "ArduPilot SITL not installed");
        double ce = valleyEast();
        BiFunction<Double, Double, Double> ground = valley(ce);
        double[] target = GeoLocal.offset(LAT, LON, ce, 40);
        Landing l = flyDownAndLand(55, LAT, LON, ground, target);
        double floor = ground.apply(target[0], target[1]);
        assertEquals(PLATEAU - DEPTH, floor, 1e-6);
        assertTrue(l.trueAmsl < PLATEAU - DEPTH / 2, "came down into the valley, not stopped at its home's height: " + l);
        assertEquals(floor, l.trueAmsl, WITHIN_M, "landed on the valley's floor: " + l);
        assertEquals(floor, l.reportTerrain, WITHIN_M, "ArduPilot's own terrain there is the lab's: " + l);
        assertEquals(0, l.reportOver, WITHIN_M, "and it says it stands on it: " + l);
    }

    /**
     * The pilot's place (this PC's lab settings and the map's own height tiles, read only; skipped without them): from
     * phone 1's post down to the BTR's road in front of it - 14 m under the post, a dip ArduPilot's 100 m grid had 7 m
     * higher - and landed on it.
     */
    @Test
    void atRenaADroneLandsOnTheBtrsRoadInFrontOfPostOne() throws Exception {
        Assumptions.assumeTrue(ArduSitl.installed(), "ArduPilot SITL not installed");
        Path settingsFile = Path.of(System.getenv().getOrDefault("LOCALAPPDATA", ""), "DraupneBench", "sitl-lab.settings");
        Path tiles = Path.of(System.getenv().getOrDefault("APPDATA", ""), "DraupneLink", "tiles");
        Assumptions.assumeTrue(Files.isRegularFile(settingsFile) && Files.isDirectory(tiles.resolve("terrarium")), "no lab settings or height tiles here");
        SitlLabSettings s = SitlLabSettings.read(settingsFile, Map.of());
        Assumptions.assumeTrue(s.placeGiven() && !s.posts().isEmpty(), "the lab has no place and posts here");
        double lat = s.lat(), lon = s.lon();
        de.droiddrone.pc.map.TileCache cache = de.droiddrone.pc.map.TileCache.neverLoading(tiles);
        Double h0 = new de.droiddrone.pc.route.TerrariumLookup(cache).heightM(lat, lon);
        Assumptions.assumeTrue(h0 != null && !h0.isNaN(), "no height tile at the lab's place");
        LabGround g = LabGround.build(lat, lon, h0, cache);
        BiFunction<Double, Double, Double> ground = (la, lo) -> h0 + g.heightAt(GeoLocal.north(lat, lon, la, lo), GeoLocal.east(lat, lon, la, lo));
        SitlLabSettings.Post w = s.posts().get(0);
        double[][] st = LabBtr.seenStretch(g, GeoLocal.north(lat, lon, w.lat(), w.lon()), GeoLocal.east(lat, lon, w.lat(), w.lon()), w.headingDeg(), SitlLab.BTR_HALF_M);
        // the road's lowest point of its 21
        double[] low = null;
        double lowH = Double.MAX_VALUE;
        for (int i = 0; i <= 20; i++) {
            double n = st[0][0] + i / 20.0 * (st[1][0] - st[0][0]), e = st[0][1] + i / 20.0 * (st[1][1] - st[0][1]);
            double[] ll = GeoLocal.offset(lat, lon, e, n);
            double h = ground.apply(ll[0], ll[1]);
            if (h < lowH) {
                lowH = h;
                low = ll;
            }
        }
        double home = ground.apply(w.lat(), w.lon());
        Assumptions.assumeTrue(home - lowH > 5, "the road isn't lower than the post here");
        Landing l = flyDownAndLand(56, w.lat(), w.lon(), ground, low);
        assertTrue(l.trueAmsl < home - (home - lowH) / 2, "came down to the road, not stopped near its home's height: " + l);
        assertEquals(lowH, l.trueAmsl, WITHIN_M, "landed on the road the camera draws and the BTR drives on: " + l);
        assertEquals(0, l.reportOver, WITHIN_M, "ArduPilot says it stands on its terrain: " + l);
    }

    /** What the drone said when it had landed. */
    record Landing(double groundAmsl, double homeAmsl, double trueAmsl, double ekfAmsl, double reportTerrain, double reportOver,
                   int reportSpacing, int pending, int loaded, long answered) {
        @Override
        public String toString() {
            return String.format(Locale.ROOT, "lab ground %.2f m (home %.2f): SITL's drone at %.2f m (EKF %.2f); ArduPilot's terrain %.2f m,"
                            + " it %.2f m over it, spacing %d, %d pending, %d loaded; %d TERRAIN_DATA sent",
                    groundAmsl, homeAmsl, trueAmsl, ekfAmsl, reportTerrain, reportOver, reportSpacing, pending, loaded, answered);
        }
    }

    /**
     * SITL instance n at home (lat, lon) on the ground there, set up with the lab's terrain and answered with ground; up
     * 15 m, flown 5 m over the target's ground, LAND; its heights once disarmed.
     */
    private Landing flyDownAndLand(int n, double lat, double lon, BiFunction<Double, Double, Double> ground, double[] target) throws Exception {
        double homeAmsl = ground.apply(lat, lon), targetAmsl = ground.apply(target[0], target[1]);
        Files.deleteIfExists(ArduSitl.home().resolve("run" + n).resolve("eeprom.bin"));
        SitlLab.freshTerrain(n);
        sitl = ArduSitl.start(n, lat, lon, homeAmsl, 1);
        SitlLab.labTerrain(sitl.fc);
        sitl.close();
        sitl = ArduSitl.start(n, lat, lon, homeAmsl, 1); // the eeprom kept: the terrain's grid and cache made at boot
        MavSession fc = sitl.fc;
        fc.onText(texts::add);
        double[] truth = {Double.NaN};
        fc.onPacket(p -> {
            if (p.msgid == msg_sim_state.MAVLINK_MSG_ID_SIM_STATE) truth[0] = new msg_sim_state(p).alt;
        });
        TerrainServer t = TerrainServer.attach(fc, ground);
        fc.stream(msg_sim_state.MAVLINK_MSG_ID_SIM_STATE, 4);
        sitl.awaitReady(120_000);
        assertEquals(1f, fc.readParam("TERRAIN_ENABLE", 3000));
        int spacing = TerrainServerTest.labSpacing();
        assertEquals((float) spacing, fc.readParam("TERRAIN_SPACING", 3000));
        until(() -> t.report() != null && t.report().spacing == spacing && t.report().pending == 0, 90_000,
                () -> "ArduPilot's terrain round home loaded: " + describe(t.report()) + ", " + t.answered() + " sent");
        assertEquals(0, new de.droiddrone.pc.setup.ardu.ArduTools(fc).simpleAccelCal(), "accelerometer");
        assertEquals(0, fc.command(176, 1, LabForBench.GUIDED, 0, 0, 0, 0, 0, 3000), "GUIDED");
        try {
            sitl.awaitPreArm(120_000);
        } catch (java.io.IOException e) {
            fail(e.getMessage() + " - ArduPilot said: " + texts);
        }
        long end = System.currentTimeMillis() + 60_000;
        while (!fc.armedFlag() && System.currentTimeMillis() < end) {
            fc.command(400, 1, 0, 0, 0, 0, 0, 0, 2000);
            Thread.sleep(1500);
        }
        until(fc::armedFlag, 1000, () -> "armed - ArduPilot said: " + texts);
        assertEquals(0, fc.command(22, 0, 0, 0, 0, 0, 0, 15, 3000), "take-off");
        until(() -> fc.position() != null && fc.position()[3] > 13, 40_000, () -> "15 m up");
        // down below its home's height, as LabForBench.flyIntoBtr flies into the BTR on lower ground
        double over = targetAmsl + 5 - homeAmsl;
        assertEquals(0, LabForBench.flyTo(fc, target[0], target[1], over), "DO_REPOSITION " + Math.round(over) + " m over home - ArduPilot said: " + texts);
        until(() -> GeoLocal.distance(target[0], target[1], fc.position()[0], fc.position()[1]) < 3 && Math.abs(fc.position()[3] - over) < 2, 120_000,
                () -> "5 m over the target's ground (" + Math.round(over) + " m over home): at " + java.util.Arrays.toString(fc.position()) + " " + describe(t.report()));
        assertEquals(0, fc.command(176, 1, LabForBench.LAND, 0, 0, 0, 0, 0, 3000), "LAND");
        until(() -> !fc.armedFlag(), 120_000, () -> "landed and disarmed: at " + java.util.Arrays.toString(fc.position()) + " " + describe(t.report()) + " " + texts);
        Thread.sleep(2000);
        msg_terrain_report r = t.report();
        double[] p = fc.position();
        Landing l = new Landing(targetAmsl, homeAmsl, Double.isNaN(truth[0]) ? p[2] : truth[0], p[2], r.terrain_height, r.current_height, r.spacing,
                r.pending, r.loaded, t.answered());
        System.out.println("SITL TERRAIN " + n + ": " + l + (Double.isNaN(truth[0]) ? " (no SIM_STATE: the EKF's height)" : ""));
        return l;
    }

    private static String describe(msg_terrain_report r) {
        return r == null ? "no TERRAIN_REPORT" : String.format(Locale.ROOT, "TERRAIN_REPORT terrain %.1f, over it %.1f, spacing %d, pending %d, loaded %d",
                r.terrain_height, r.current_height, r.spacing, r.pending, r.loaded);
    }

    private static void until(BooleanSupplier ok, long ms, java.util.function.Supplier<String> what) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            if (ok.getAsBoolean()) return;
            Thread.sleep(200);
        }
        fail("waited " + ms / 1000 + " s for: " + what.get());
    }
}
