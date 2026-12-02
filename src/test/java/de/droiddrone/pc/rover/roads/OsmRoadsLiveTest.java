package de.droiddrone.pc.rover.roads;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The real Overpass server, for a public forest area north of Sognsvann, Oslo (two tiles). Skipped unless
 * DRAUPNE_ROADS_LIVE=1: it asks a public server, and a busy server is not a failure of ours.
 */
@EnabledIfEnvironmentVariable(named = "DRAUPNE_ROADS_LIVE", matches = "1")
class OsmRoadsLiveTest {
    static final double[] FROM = {59.9850, 10.7000}, TO = {59.9950, 10.7200};

    @Test
    void aRealFetchAndAPath(@TempDir Path dir) {
        OsmRoads osm = new OsmRoads(dir, "DRAUPNE-Link-test (+https://github.com/MelonNO/draupne-link)", URI.create(OsmRoads.OVERPASS),
                () -> false, Duration.ofSeconds(90), OsmRoads.GAP_MS, OsmRoads.BUSY_WAITS_MS);
        Roads roads = new Roads(osm);
        OsmRoads.Report r = roads.fetch(FROM, TO);
        System.out.println("fetch: " + r);
        assertTrue(r.ok(), r.message());
        RoadPath p = roads.plan(FROM, TO);
        System.out.println("plan: " + p.status() + " " + p.summary() + " " + p.message());
        assertTrue(p.status() != RoadPath.Status.NO_ROADS, p.message());
    }
}
