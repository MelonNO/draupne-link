package de.droiddrone.pc.rover.roads;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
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
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Norway's road database (NVDB) and Kartverket's routes: recorded answers for the same public area by Sognsvann, Oslo
 * (fetched 2026-12-02; NVDB: Statens vegvesen, NLOD; routes: © Kartverket, CC BY 4.0), made-up segments, and a
 * made-up server for the fetching.
 */
class NorwayRoadsTest {
    private HttpServer server;
    private final List<String> asked = new CopyOnWriteArrayList<>();

    static String resource(String name) throws IOException {
        try (InputStream in = new GZIPInputStream(NorwayRoadsTest.class.getResourceAsStream("/roads/" + name))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    static JsonObject seg(String typeVeg, String kat, String fase, String... lanes) {
        JsonObject o = new JsonObject();
        o.addProperty("typeVeg", typeVeg);
        JsonObject sys = new JsonObject();
        sys.addProperty("vegkategori", kat);
        sys.addProperty("fase", fase);
        JsonObject ref = new JsonObject();
        ref.add("vegsystem", sys);
        o.add("vegsystemreferanse", ref);
        if (lanes.length > 0) {
            JsonArray a = new JsonArray();
            for (String l : lanes) a.add(l);
            o.add("feltoversiktMetreringsretning", a);
        }
        return o;
    }

    @Test
    void nvdbSegmentsAsWays() {
        assertEquals(Map.of("highway", "trunk"), NorwayRoads.nvdbTags(seg("Enkel bilveg", "E", "V", "1", "2")));
        assertEquals(Map.of("highway", "unclassified"), NorwayRoads.nvdbTags(seg("Enkel bilveg", "K", "V")));
        assertEquals(Map.of("highway", "service", "access", "private"), NorwayRoads.nvdbTags(seg("Enkel bilveg", "P", "V")));
        assertEquals(Map.of("highway", "track", "tracktype", "grade2", "surface", "gravel"), NorwayRoads.nvdbTags(seg("Enkel bilveg", "S", "V")));
        assertEquals(Map.of("highway", "cycleway"), NorwayRoads.nvdbTags(seg("Gang- og sykkelveg", "P", "V")));
        assertEquals(Map.of("highway", "track", "tracktype", "grade3"), NorwayRoads.nvdbTags(seg("Traktorveg", "P", "V")));
        assertEquals(Map.of("highway", "path"), NorwayRoads.nvdbTags(seg("Sti", "P", "V")));
        assertEquals("steps", NorwayRoads.nvdbTags(seg("Trapp", "K", "V")).get("highway"));
        assertNull(NorwayRoads.nvdbTags(seg("Bilferje", "R", "V")), "a ferry");
        assertNull(NorwayRoads.nvdbTags(seg("Passasjerferje", "K", "V")));
        assertNull(NorwayRoads.nvdbTags(seg("Enkel bilveg", "K", "P")), "only planned");
        assertNull(NorwayRoads.nvdbTags(seg("Enkel bilveg", "K", "A")), "being built");
        // one-way from the lanes: odd numbers with the line, even against it
        assertEquals("yes", NorwayRoads.nvdbTags(seg("Kanalisert veg", "E", "V", "1", "3")).get("oneway"));
        assertEquals("-1", NorwayRoads.nvdbTags(seg("Rampe", "R", "V", "2")).get("oneway"));
        assertNull(NorwayRoads.nvdbTags(seg("Enkel bilveg", "F", "V", "1", "2K")).get("oneway"));
        // the steps never make a way of the graph
        assertNull(WayRules.way(NorwayRoads.nvdbTags(seg("Trapp", "K", "V"))));
    }

    @Test
    void wktLatitudeFirst() {
        List<double[]> p = NorwayRoads.wkt("LINESTRING Z (59.97001307 10.72405448 183.872,59.97003198 10.72393864 183.662)");
        assertEquals(2, p.size());
        assertArrayEquals(new double[]{59.97001307, 10.72405448}, p.get(0), 1e-9);
        assertEquals(2, NorwayRoads.wkt("LINESTRING (60 10, 60.1 10.1)").size());
        assertEquals(0, NorwayRoads.wkt("POINT EMPTY").size());
    }

    @Test
    void kartverketRoutesAsWays() throws Exception {
        List<NorwayRoads.Route> r = NorwayRoads.routes(resource("tur-sognsvann.xml.gz"));
        assertEquals(3, r.size());
        for (NorwayRoads.Route x : r) {
            assertEquals("Fotrute", x.type());
            assertTrue(x.points().size() >= 2);
            assertEquals(36, x.id().length(), "the route's own id: " + x.id());
            assertTrue(x.points().get(0)[0] > 59.9 && x.points().get(0)[0] < 60.0 && x.points().get(0)[1] > 10.6, "latitude first");
        }
        assertEquals(List.of("ST", "SB", "BV"), r.stream().map(NorwayRoads.Route::ruteFolger).toList());
        assertEquals(Map.of("highway", "path"), NorwayRoads.turTags("ST", "", ""));
        assertEquals(Map.of("highway", "track", "tracktype", "grade2", "surface", "gravel"), NorwayRoads.turTags("SB", "2", "H"));
        assertEquals(Map.of("highway", "path", "sac_scale", "mountain_hiking", "surface", "ground"), NorwayRoads.turTags("US", "3", "S"));
        for (String never : new String[]{"VV", "IT", "SF"}) assertNull(NorwayRoads.turTags(never, "", ""), never);
        assertNull(NorwayRoads.turTags("ST", "", "V"), "winter only");
    }

    @Test
    void anAnswerNeverReadsAFileOfThisPc(@TempDir Path dir) throws Exception {
        Path secret = Files.writeString(dir.resolve("secret.txt"), "59.1 10.1 59.2 10.2");
        String xml = "<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"" + secret.toUri() + "\">]>"
                + "<wfs:FeatureCollection xmlns:wfs=\"http://www.opengis.net/wfs/2.0\" xmlns:gml=\"http://www.opengis.net/gml/3.2\">"
                + "<wfs:member><app:Fotrute xmlns:app=\"" + NorwayRoads.TUR_NS + "\"><gml:posList>&e;</gml:posList></app:Fotrute></wfs:member>"
                + "</wfs:FeatureCollection>";
        try {
            List<NorwayRoads.Route> r = NorwayRoads.routes(xml);
            assertTrue(r.stream().allMatch(x -> x.points().isEmpty()), "the file's text was read in");
        } catch (javax.xml.stream.XMLStreamException e) {
            // refused: as good
        }
    }

    @Test
    void joinedToOpenStreetMapOnlyWhatItLacks() throws Exception {
        RoadGraph alone = new RoadGraph();
        int nvdbAlone = NorwayRoads.addNvdb(JsonParser.parseString(resource("nvdb-sognsvann.json.gz")).getAsJsonObject(), alone);
        JsonArray recorded = JsonParser.parseString(resource("nvdb-sognsvann.json.gz")).getAsJsonObject().getAsJsonArray("objekter");
        assertEquals(29, recorded.size());
        for (var s : recorded) assertNotNull(NorwayRoads.nvdbTags(s.getAsJsonObject()), "every recorded segment is a way a rover may use");
        assertTrue(nvdbAlone >= 27, "all but a copy lying on another: " + nvdbAlone);
        RoadPath onNvdb = new RoadPlanner(alone).plan(OsmRoadsTest.FROM, OsmRoadsTest.TO);
        assertNotEquals(RoadPath.Status.NO_ROADS, onNvdb.status());

        RoadGraph g = new RoadGraph();
        OsmRoads.addTo(JsonParser.parseString(OsmRoadsTest.recorded()).getAsJsonObject(), g);
        int osmSegs = g.segmentCount();
        int nvdb = NorwayRoads.addNvdb(JsonParser.parseString(resource("nvdb-sognsvann.json.gz")).getAsJsonObject(), g);
        int tur = NorwayRoads.addTur(resource("tur-sognsvann.xml.gz"), g);
        assertTrue(nvdb < 29 / 2, "most of the road database is in OpenStreetMap already: " + nvdb + " added");
        assertTrue(tur <= 3);
        assertTrue(g.segmentCount() >= osmSegs);
        RoadPath p = new RoadPlanner(g).plan(OsmRoadsTest.FROM, OsmRoadsTest.TO);
        assertTrue(p.found(), p.message());
    }

    @Test
    void onlyNorwegianTilesAreAsked() {
        assertTrue(NorwayRoads.inNorway(OsmRoadsTest.TILE));
        assertTrue(NorwayRoads.inNorway(new OsmRoads.Tile((int) (69.65 / OsmRoads.TILE_LAT), (int) (18.95 / OsmRoads.TILE_LON))), "Tromsø");
        assertFalse(NorwayRoads.inNorway(new OsmRoads.Tile((int) (48.1 / OsmRoads.TILE_LAT), (int) (11.6 / OsmRoads.TILE_LON))), "Munich");
        assertFalse(NorwayRoads.inNorway(new OsmRoads.Tile((int) (78.2 / OsmRoads.TILE_LAT), (int) (15.6 / OsmRoads.TILE_LON))), "Svalbard");
    }

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    interface Handler {
        void answer(String pathAndQuery, OutputStreamSender send) throws IOException;
    }

    interface OutputStreamSender {
        void send(int code, String body) throws IOException;
    }

    private URI serve(Handler h) throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "fake-norway");
            t.setDaemon(true);
            return t;
        }));
        server.createContext("/", x -> {
            String pq = x.getRequestURI().getRawPath() + "?" + x.getRequestURI().getRawQuery();
            asked.add(pq);
            try (x) {
                h.answer(pq, (code, body) -> {
                    byte[] b = body.getBytes(StandardCharsets.UTF_8);
                    x.sendResponseHeaders(code, b.length);
                    try (OutputStream o = x.getResponseBody()) {
                        o.write(b);
                    }
                });
            }
        });
        server.start();
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    private static NorwayRoads norway(Path dir, URI base, java.util.function.BooleanSupplier held) {
        Net net = new Net("test", held, Duration.ofSeconds(5), 0, new long[0]);
        return new NorwayRoads(dir, net, base.resolve("/nvdb"), base.resolve("/tur"));
    }

    /** A page of n made-up segments, numbered from first, with the next page's start. */
    private static String page(int first, int n, String next) {
        JsonArray objs = new JsonArray();
        for (int i = 0; i < n; i++) {
            JsonObject s = seg("Sti", "P", "V");
            s.addProperty("referanse", "1-1-" + (first + i));
            JsonObject geo = new JsonObject();
            double lat = 59.975 + (first + i) * 1e-5;
            geo.addProperty("wkt", "LINESTRING Z (" + lat + " 10.72 0," + lat + " 10.73 0)");
            s.add("geometri", geo);
            objs.add(s);
        }
        JsonObject o = new JsonObject();
        o.add("objekter", objs);
        JsonObject meta = new JsonObject();
        meta.addProperty("returnert", n);
        JsonObject nx = new JsonObject();
        nx.addProperty("start", next);
        meta.add("neste", nx);
        o.add("metadata", meta);
        return o.toString();
    }

    @Test
    void fetchedPageAfterPageAndKept(@TempDir Path dir) throws Exception {
        String tur = resource("tur-sognsvann.xml.gz");
        URI base = serve((pq, send) -> {
            if (pq.startsWith("/nvdb")) send.send(200, pq.contains("start=") ? page(NorwayRoads.PAGE, 3, "c:d") : page(0, NorwayRoads.PAGE, "a:b"));
            else send.send(200, tur);
        });
        NorwayRoads n = norway(dir, base, () -> false);
        OsmRoads.Report r = n.fetch(List.of(OsmRoadsTest.TILE, new OsmRoads.Tile(0, 0)));
        assertTrue(r.ok(), r.message());
        assertEquals(1, r.fetched());
        assertEquals(3, asked.size(), "two NVDB pages, one route answer; nothing for a tile outside Norway: " + asked);
        assertTrue(asked.get(0).contains("srid=4326") && asked.get(0).contains("detaljniva=VT,VTKB") && asked.get(0).contains("kartutsnitt=10.68000,59.97000,10.74000,60.00000"), asked.get(0));
        assertTrue(asked.get(1).contains("start=a%3Ab"), asked.get(1));
        assertTrue(asked.get(2).contains("typeNames=app:Fotrute,app:Sykkelrute,app:AnnenRute") && asked.get(2).contains("bbox=59.97000%2C10.68000"), asked.get(2));
        assertTrue(n.kept(OsmRoadsTest.TILE));
        assertEquals(NorwayRoads.PAGE + 3, JsonParser.parseString(NorwayRoads.read(n.nvdbFile(OsmRoadsTest.TILE))).getAsJsonObject().getAsJsonArray("objekter").size());
        RoadGraph g = new RoadGraph();
        assertEquals(new OsmRoads.Loaded(2, 0, 0), n.load(List.of(OsmRoadsTest.TILE), g));
        assertFalse(g.isEmpty());
        // kept and fresh: not asked again
        assertTrue(n.fetch(List.of(OsmRoadsTest.TILE)).ok());
        assertEquals(3, asked.size());
    }

    @Test
    void heldAsksNothingAndFailuresArePlain(@TempDir Path dir) throws Exception {
        URI base = serve((pq, send) -> send.send(pq.startsWith("/nvdb") ? 429 : 200, "busy"));
        assertEquals(Net.HELD, norway(dir, base, () -> true).fetch(List.of(OsmRoadsTest.TILE)).message());
        assertEquals(0, asked.size());
        assertEquals("The road database's server is too busy. Try again in a minute.", norway(dir, base, () -> false).fetch(List.of(OsmRoadsTest.TILE)).message());
        stop();
        String tur = resource("tur-sognsvann.xml.gz");
        URI cut = serve((pq, send) -> send.send(200, pq.startsWith("/nvdb") ? page(0, 2, "x") : tur.substring(0, tur.length() / 2)));
        NorwayRoads n = norway(dir, cut, () -> false);
        assertEquals("Kartverket's route server's answer was cut off. Try again.", n.fetch(List.of(OsmRoadsTest.TILE)).message());
        assertFalse(Files.exists(n.turFile(OsmRoadsTest.TILE)), "a part answer is never kept");
        stop();
        URI broken = serve((pq, send) -> send.send(200, "{\"objekter\": [{\"typeVeg\""));
        assertEquals("The road database's server's answer was cut off. Try again.", norway(dir.resolve("b"), broken, () -> false).fetch(List.of(OsmRoadsTest.TILE)).message());
    }
}
