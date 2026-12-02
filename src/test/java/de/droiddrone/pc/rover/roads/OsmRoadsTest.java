package de.droiddrone.pc.rover.roads;

import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import de.droiddrone.testing.Ports;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * OpenStreetMap's ways through Overpass, kept per tile: a recorded answer (a small public area by Sognsvann, Oslo,
 * fetched 2026-12-02; © OpenStreetMap contributors, ODbL) and a made-up server on this PC that answers, is busy, is
 * slow, sends part of an answer, or is not there. Every failure must end in a plain message, never a hang.
 */
class OsmRoadsTest {
    /** Two points in the recorded area, about 1.4 km apart, both beside its paths. */
    static final double[] FROM = {59.9707, 10.7225}, TO = {59.9797, 10.7389};
    static final OsmRoads.Tile TILE = new OsmRoads.Tile(1999, 178);

    private HttpServer server;
    private ExecutorService pool;
    private final AtomicInteger asked = new AtomicInteger();

    static String recorded() throws IOException {
        try (InputStream in = new GZIPInputStream(OsmRoadsTest.class.getResourceAsStream("/roads/osm-sognsvann.json.gz"))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    interface Answer {
        void answer(HttpExchange x) throws Exception;
    }

    /** A server on a free port of this PC answering every request so. */
    private URI serve(Answer a) throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        pool = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "fake-overpass");
            t.setDaemon(true);
            return t;
        });
        server.setExecutor(pool);
        server.createContext("/", x -> {
            asked.incrementAndGet();
            try (x) {
                x.getRequestBody().readAllBytes();
                a.answer(x);
            } catch (Exception e) {
                // the client went away (cancelled): nothing to do
            }
        });
        server.start();
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/api/interpreter");
    }

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
        if (pool != null) pool.shutdownNow();
    }

    static void send(HttpExchange x, int code, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        x.sendResponseHeaders(code, b.length);
        try (OutputStream o = x.getResponseBody()) {
            o.write(b);
        }
    }

    private static OsmRoads roads(Path dir, URI uri, java.util.function.BooleanSupplier held, long deadlineMs) {
        return new OsmRoads(dir, "test", uri, held, Duration.ofMillis(deadlineMs), 0);
    }

    @Test
    void theRecordedAnswerMakesAGraphAndAPath() throws IOException {
        RoadGraph g = new RoadGraph();
        OsmRoads.addTo(JsonParser.parseString(recorded()).getAsJsonObject(), g);
        assertEquals(1390, g.nodeCount());
        assertTrue(g.segmentCount() > 1300, "" + g.segmentCount());
        RoadPath p = new RoadPlanner(g).plan(FROM, TO);
        assertTrue(p.found(), p.message());
        double straight = Geo.distanceM(FROM[0], FROM[1], TO[0], TO[1]);
        assertTrue(p.lengthM() >= straight && p.lengthM() < 2.5 * straight, p.summary());
        assertEquals(0, p.count(Mark.PUBLIC_ROAD), "no road with traffic in a forest by a lake");
        assertTrue(p.summary().matches("\\d\\.\\d km, \\d+ min.*"), p.summary());
    }

    @Test
    void tilesRoundStartAndEnd() {
        List<OsmRoads.Tile> t = OsmRoads.tiles(FROM, TO);
        assertNotNull(t);
        assertTrue(t.contains(TILE), t.toString());
        for (double[] p : new double[][]{FROM, TO}) {
            assertTrue(t.stream().anyMatch(x -> x.box()[0] <= p[0] && p[0] < x.box()[2] && x.box()[1] <= p[1] && p[1] < x.box()[3]));
        }
        assertTrue(t.size() <= 9, t.toString());
        assertNull(OsmRoads.tiles(FROM, new double[]{FROM[0] + 1, FROM[1] + 1}), "100 km: too far for one path");
        String q = OsmRoads.query(TILE);
        assertTrue(q.contains("[out:json]") && q.contains("way[\"highway\"~\"^(motorway|") && q.contains("(59.97000,10.68000,60.00000,10.74000)")
                && q.contains("(._;>;);out body qt;"), q);
        // round 3: motorways and ways under construction are used (and marked); steps never
        assertTrue(q.contains("|motorway_link|") && q.contains("|construction|"), q);
        assertFalse(q.contains("steps"), "never asked for");
    }

    @Test
    void aWholeAnswerIsKeptAndNotAskedAgain(@TempDir Path dir) throws Exception {
        String body = recorded();
        OsmRoads osm = roads(dir, serve(x -> send(x, 200, body)), () -> false, 5000);
        OsmRoads.Report r = osm.fetch(List.of(TILE));
        assertTrue(r.ok(), r.message());
        assertEquals(1, r.fetched());
        assertTrue(osm.kept(TILE));
        assertEquals(body, OsmRoads.read(osm.file(TILE)));
        OsmRoads.Report again = osm.fetch(List.of(TILE));
        assertTrue(again.ok());
        assertEquals(1, again.fresh());
        assertEquals(1, asked.get(), "kept and fresh: not asked again");
        RoadGraph g = new RoadGraph();
        OsmRoads.Loaded l = osm.load(List.of(TILE, new OsmRoads.Tile(1999, 179)), g);
        assertEquals(new OsmRoads.Loaded(1, 1, 0), l);
        assertEquals(1390, g.nodeCount());
        try (var files = Files.list(dir)) {
            assertEquals(List.of(osm.file(TILE)), files.toList(), "no part files left");
        }
    }

    @Test
    void nothingIsAskedWhileAVehicleMayBeArmed(@TempDir Path dir) throws Exception {
        OsmRoads osm = roads(dir, serve(x -> send(x, 200, recorded())), () -> true, 5000);
        OsmRoads.Report r = osm.fetch(List.of(TILE));
        assertEquals(OsmRoads.HELD, r.message());
        assertEquals(0, asked.get());
        assertFalse(osm.kept(TILE));
        // kept tiles are still read: planning needs no network
        Files.createDirectories(dir);
        try (var o = new java.util.zip.GZIPOutputStream(Files.newOutputStream(osm.file(TILE)))) {
            o.write(recorded().getBytes(StandardCharsets.UTF_8));
        }
        RoadPath p = new Roads(osm).plan(FROM, TO);
        assertTrue(p.found(), p.message());
        assertEquals(0, asked.get());
    }

    @Test
    void armedWhileAskingDropsTheAnswer(@TempDir Path dir) throws Exception {
        AtomicBoolean armed = new AtomicBoolean();
        String body = recorded();
        OsmRoads osm = roads(dir, serve(x -> {
            armed.set(true); // the pilot arms while the server works
            Thread.sleep(3000);
            send(x, 200, body);
        }), armed::get, 10_000);
        long t0 = System.nanoTime();
        OsmRoads.Report r = osm.fetch(List.of(TILE));
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertEquals(OsmRoads.HELD, r.message());
        assertTrue(ms < 2000, ms + " ms");
        assertFalse(osm.kept(TILE));
    }

    @Test
    void noAnswerInTime(@TempDir Path dir) throws Exception {
        OsmRoads osm = roads(dir, serve(x -> {
            Thread.sleep(10_000);
            send(x, 200, "{}");
        }), () -> false, 800);
        long t0 = System.nanoTime();
        OsmRoads.Report r = osm.fetch(List.of(TILE));
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertEquals("The map server did not answer in time. Try again later.", r.message());
        assertTrue(ms < 3000, ms + " ms");
        assertFalse(osm.kept(TILE));
    }

    @Test
    void anAnswerThatStopsHalfWayIsNotAHang(@TempDir Path dir) throws Exception {
        byte[] body = recorded().getBytes(StandardCharsets.UTF_8);
        OsmRoads osm = roads(dir, serve(x -> {
            x.sendResponseHeaders(200, body.length);
            OutputStream o = x.getResponseBody();
            o.write(body, 0, body.length / 2);
            o.flush();
            Thread.sleep(10_000); // and nothing more
        }), () -> false, 1000);
        long t0 = System.nanoTime();
        OsmRoads.Report r = osm.fetch(List.of(TILE));
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertEquals("The map server did not answer in time. Try again later.", r.message());
        assertTrue(ms < 3000, ms + " ms");
        assertFalse(osm.kept(TILE));
    }

    @Test
    void aBusyServerSaysSo(@TempDir Path dir) throws Exception {
        String busy;
        try (InputStream in = getClass().getResourceAsStream("/roads/overpass-busy-502.txt")) {
            busy = new String(in.readAllBytes(), StandardCharsets.UTF_8); // what overpass-api.de said on 2026-12-02
        }
        for (int code : new int[]{429, 502, 503, 504}) {
            OsmRoads osm = roads(dir, serve(x -> send(x, code, code == 502 ? busy : "")), () -> false, 5000);
            OsmRoads.Report r = osm.fetch(List.of(TILE));
            assertEquals("The map server is too busy. Try again in a minute.", r.message(), "HTTP " + code);
            assertFalse(osm.kept(TILE));
            stop();
        }
        OsmRoads osm = roads(dir, serve(x -> send(x, 400, "bad query")), () -> false, 5000);
        assertEquals("The map server answered with error 400.", osm.fetch(List.of(TILE)).message());
    }

    @Test
    void aBusyServerIsAskedAgainAfterAWait(@TempDir Path dir) throws Exception {
        String body = recorded();
        URI uri = serve(x -> {
            if (asked.get() <= 2) send(x, 502, "busy");
            else send(x, 200, body);
        });
        OsmRoads osm = new OsmRoads(dir, "test", uri, () -> false, Duration.ofMillis(5000), 0, new long[]{50, 50, 50});
        OsmRoads.Report r = osm.fetch(List.of(TILE));
        assertTrue(r.ok(), r.message());
        assertEquals(3, asked.get());
        // armed while waiting to ask again: not asked again
        asked.set(0);
        AtomicBoolean armed = new AtomicBoolean();
        stop();
        URI busy = serve(x -> {
            armed.set(true);
            send(x, 429, "");
        });
        OsmRoads held = new OsmRoads(dir.resolve("b"), "test", busy, armed::get, Duration.ofMillis(5000), 0, new long[]{5000, 5000});
        long t0 = System.nanoTime();
        assertEquals(OsmRoads.HELD, held.fetch(List.of(TILE)).message());
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 1500);
        assertEquals(1, asked.get());
    }

    @Test
    void aPartAnswerIsNeverKept(@TempDir Path dir) throws Exception {
        String rec = recorded();
        // Overpass's own words when it runs out of time half way: the elements so far, and a remark
        String part = rec.substring(0, rec.indexOf("\"elements\"")) + "\"elements\": [{\"type\":\"node\",\"id\":1,\"lat\":59.97,\"lon\":10.73}],"
                + "\"remark\": \"runtime error: Query timed out in \\\"query\\\" at line 1 after 26 seconds.\"}";
        assertTrue(JsonParser.parseString(part).isJsonObject(), "a well-formed part answer");
        OsmRoads osm = roads(dir, serve(x -> send(x, 200, part)), () -> false, 5000);
        assertEquals("The map server sent only part of the area (it ran out of time). Try again later.", osm.fetch(List.of(TILE)).message());
        assertFalse(osm.kept(TILE));
        stop();
        // cut off in the middle, the connection closed
        OsmRoads cut = roads(dir, serve(x -> send(x, 200, rec.substring(0, rec.length() / 3))), () -> false, 5000);
        assertEquals("The map server's answer was cut off. Try again.", cut.fetch(List.of(TILE)).message());
        assertFalse(cut.kept(TILE));
        stop();
        OsmRoads html = roads(dir, serve(x -> send(x, 200, "<html><body>Error</body></html>")), () -> false, 5000);
        assertNotNull(html.fetch(List.of(TILE)).message());
        assertFalse(html.kept(TILE));
    }

    @Test
    void noServerThere(@TempDir Path dir) {
        URI nowhere = URI.create("http://127.0.0.1:" + Ports.freeTcp() + "/api/interpreter");
        long t0 = System.nanoTime();
        OsmRoads.Report r = roads(dir, nowhere, () -> false, 5000).fetch(List.of(TILE));
        assertEquals("No connection to the map server.", r.message());
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 6000);
    }

    @Test
    void theFirstFailureStopsTheRest(@TempDir Path dir) throws Exception {
        String body = recorded();
        OsmRoads osm = roads(dir, serve(x -> {
            if (asked.get() == 1) send(x, 200, body);
            else send(x, 429, "");
        }), () -> false, 5000);
        OsmRoads.Report r = osm.fetch(List.of(TILE, new OsmRoads.Tile(1999, 179), new OsmRoads.Tile(2000, 178)));
        assertEquals(1, r.fetched());
        assertEquals(2, asked.get(), "not asked a third time");
        assertEquals("The map server is too busy. Try again in a minute.", r.message());
        assertEquals("Too far for one path: pick a nearer end point.", osm.fetch(null).message());
    }

    @Test
    void roadsPlanFromTheDiskOnly(@TempDir Path dir) throws Exception {
        String body = recorded();
        Roads roads = new Roads(roads(dir, serve(x -> send(x, 200, body)), () -> false, 5000));
        RoadPath before = roads.plan(FROM, TO);
        assertEquals(RoadPath.Status.NO_ROADS, before.status());
        assertEquals(Roads.FETCH_FIRST, before.message());
        assertEquals(0, asked.get(), "planning never asks the network");
        assertFalse(roads.kept(FROM, TO));
        OsmRoads.Report r = roads.fetch(FROM, TO);
        assertTrue(r.ok(), r.message());
        assertTrue(roads.kept(FROM, TO));
        int fetched = asked.get();
        RoadPath p = roads.plan(FROM, TO);
        assertTrue(p.found(), p.message());
        assertEquals("", p.message());
        assertEquals(fetched, asked.get());
        // one tile gone: the path from the rest, with a note
        Files.delete(dir.resolve(OsmRoads.tiles(FROM, TO).get(OsmRoads.tiles(FROM, TO).size() - 1).fileName()));
        RoadPath part = new Roads(roads(dir, URI.create("http://127.0.0.1:9/"), () -> false, 1000)).plan(FROM, TO);
        assertEquals(Roads.PART_MISSING, part.message());
        assertEquals(RoadPath.Status.TOO_FAR, roads.plan(FROM, new double[]{FROM[0] + 1, FROM[1]}).status());
    }
}
