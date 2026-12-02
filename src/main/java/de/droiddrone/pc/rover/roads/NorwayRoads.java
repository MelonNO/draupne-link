package de.droiddrone.pc.rover.roads;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * Norway's own way data, beside OpenStreetMap's (docs/rover/ROADS.md has the licences and formats): the national road
 * database NVDB (Statens vegvesen, NLOD) through NVDB API Les v4, and Kartverket's hiking and outdoor routes
 * (Turrutebasen, CC BY 4.0) through its WFS. Kept per tile as OsmRoads' are (nvdb_..., tur_...), fetched with them
 * on the pilot's request for tiles that touch Norway, and joined to the graph after OpenStreetMap's ways
 * ({@link RoadGraph#line}): only what OpenStreetMap lacks is added.
 */
public final class NorwayRoads {
    public static final String NVDB = "https://nvdbapiles.atlas.vegvesen.no/vegnett/api/v4/veglenkesekvenser/segmentert";
    public static final String TUR = "https://wfs.geonorge.no/skwms1/wfs.turogfriluftsruter";
    static final String TUR_NS = "http://skjema.geonorge.no/SOSI/produktspesifikasjon/TurOgFriluftsruter/20171210";
    static final String NVDB_WHO = "the road database's server", TUR_WHO = "Kartverket's route server";
    /** Segments per NVDB page, and the most pages one tile may take. */
    static final int PAGE = 1000, MAX_PAGES = 40;
    /** Routes one WFS answer may hold; this many means some were left out. */
    static final int MAX_ROUTES = 5000;

    private final Path dir;
    private final Net net;
    private final URI nvdb, tur;

    NorwayRoads(Path dir, Net net, URI nvdb, URI tur) {
        this.dir = dir;
        this.net = net;
        this.nvdb = nvdb;
        this.tur = tur;
    }

    /** Beside this PC's OpenStreetMap tiles, asked through the same Net (held while a vehicle may be armed). */
    static NorwayRoads forThisPc(Path dir, Net net) {
        return new NorwayRoads(dir, net, URI.create(de.droiddrone.pc.Outside.url(NVDB)), URI.create(de.droiddrone.pc.Outside.url(TUR)));
    }

    Path nvdbFile(OsmRoads.Tile t) {
        return dir.resolve("nvdb_" + t.y() + "_" + t.x() + ".json.gz");
    }

    Path turFile(OsmRoads.Tile t) {
        return dir.resolve("tur_" + t.y() + "_" + t.x() + ".xml.gz");
    }

    /** Whether both of a Norwegian tile's files are kept (a tile outside Norway needs none). */
    boolean kept(OsmRoads.Tile t) {
        return !inNorway(t) || (Files.isRegularFile(nvdbFile(t)) && Files.isRegularFile(turFile(t)));
    }

    /**
     * The pilot's FETCH ROADS for Norway's sources: each Norwegian tile's NVDB roads and Kartverket routes not kept or
     * older than OsmRoads' keep time; stops at the first failure with its message.
     */
    OsmRoads.Report fetch(List<OsmRoads.Tile> tiles) {
        int fetched = 0, fresh = 0, asked = 0;
        for (OsmRoads.Tile t : tiles) {
            if (!inNorway(t)) continue;
            asked++;
            boolean nvdbFresh = OsmRoads.fresh(nvdbFile(t)), turFresh = OsmRoads.fresh(turFile(t));
            if (nvdbFresh && turFresh) {
                fresh++;
                continue;
            }
            if (net.held()) return new OsmRoads.Report(asked, fetched, fresh, Net.HELD);
            String fail = nvdbFresh ? null : fetchNvdb(t);
            if (fail == null && !turFresh) fail = fetchTur(t);
            if (fail != null) return new OsmRoads.Report(asked, fetched, fresh, fail);
            fetched++;
        }
        return new OsmRoads.Report(asked, fetched, fresh, null);
    }

    /** One tile's NVDB segments, page after page, kept as one answer; null when kept, else why not. */
    String fetchNvdb(OsmRoads.Tile t) {
        double[] b = t.box();
        String base = nvdb + String.format(Locale.ROOT, "?srid=4326&detaljniva=VT,VTKB&antall=%d&kartutsnitt=%.5f,%.5f,%.5f,%.5f",
                PAGE, b[1], b[0], b[3], b[2]);
        JsonArray all = new JsonArray();
        String start = null;
        for (int page = 0; ; page++) {
            if (page >= MAX_PAGES) return "Too many roads in one area for " + NVDB_WHO + ".";
            String url = start == null ? base : base + "&start=" + URLEncoder.encode(start, StandardCharsets.UTF_8);
            Net.Got g = net.get(HttpRequest.newBuilder(URI.create(url)).header("Accept", "application/json").header("X-Client", "DRAUPNE-Link").GET(), NVDB_WHO);
            if (!g.ok()) return g.fail();
            JsonObject o;
            try {
                JsonElement el = JsonParser.parseString(g.body());
                if (!el.isJsonObject() || !el.getAsJsonObject().has("objekter")) return Net.cap(NVDB_WHO) + "'s answer was not understood.";
                o = el.getAsJsonObject();
            } catch (JsonParseException | IllegalStateException e) {
                return Net.cap(NVDB_WHO) + "'s answer was cut off. Try again.";
            }
            JsonArray objs = o.getAsJsonArray("objekter");
            all.addAll(objs);
            JsonObject meta = o.has("metadata") && o.get("metadata").isJsonObject() ? o.getAsJsonObject("metadata") : new JsonObject();
            JsonObject next = meta.has("neste") && meta.get("neste").isJsonObject() ? meta.getAsJsonObject("neste") : null;
            if (objs.size() < PAGE || next == null || str(next, "start").isEmpty()) break;
            start = str(next, "start");
        }
        JsonObject keep = new JsonObject();
        keep.add("objekter", all);
        return OsmRoads.write(dir, nvdbFile(t), keep.toString());
    }

    /** One tile's Kartverket routes; null when kept, else why not. */
    String fetchTur(OsmRoads.Tile t) {
        double[] b = t.box();
        String crs = "urn:ogc:def:crs:EPSG::4326";
        String url = tur + "?service=WFS&version=2.0.0&request=GetFeature&typeNames=app:Fotrute,app:Sykkelrute,app:AnnenRute"
                + "&namespaces=" + URLEncoder.encode("xmlns(app," + TUR_NS + ")", StandardCharsets.UTF_8)
                + "&srsName=" + URLEncoder.encode(crs, StandardCharsets.UTF_8)
                + "&bbox=" + URLEncoder.encode(String.format(Locale.ROOT, "%.5f,%.5f,%.5f,%.5f,", b[0], b[1], b[2], b[3]) + crs, StandardCharsets.UTF_8)
                + "&count=" + MAX_ROUTES;
        Net.Got g = net.get(HttpRequest.newBuilder(URI.create(url)).GET(), TUR_WHO);
        if (!g.ok()) return g.fail();
        String xml = g.body();
        if (!xml.contains("FeatureCollection")) return Net.cap(TUR_WHO) + "'s answer was not understood.";
        List<Route> routes;
        try {
            routes = routes(xml);
        } catch (XMLStreamException | RuntimeException e) {
            return Net.cap(TUR_WHO) + "'s answer was cut off. Try again.";
        }
        if (routes.size() >= MAX_ROUTES) return "Too many routes in one area for " + TUR_WHO + ".";
        return OsmRoads.write(dir, turFile(t), xml);
    }

    /** The kept tiles' lines into the graph, after OpenStreetMap's: NVDB's first, then the routes. */
    OsmRoads.Loaded load(List<OsmRoads.Tile> tiles, RoadGraph g) {
        int read = 0, missing = 0, broken = 0;
        for (OsmRoads.Tile t : tiles) {
            if (!inNorway(t)) continue;
            Path f = nvdbFile(t);
            if (!Files.isRegularFile(f)) {
                missing++;
                continue;
            }
            try {
                addNvdb(JsonParser.parseString(read(f)).getAsJsonObject(), g);
                read++;
            } catch (IOException | RuntimeException e) {
                broken++;
            }
        }
        for (OsmRoads.Tile t : tiles) {
            if (!inNorway(t)) continue;
            Path f = turFile(t);
            if (!Files.isRegularFile(f)) {
                missing++;
                continue;
            }
            try {
                addTur(read(f), g);
                read++;
            } catch (IOException | XMLStreamException | RuntimeException e) {
                broken++;
            }
        }
        return new OsmRoads.Loaded(read, missing, broken);
    }

    static String read(Path gz) throws IOException {
        try (InputStream in = new GZIPInputStream(Files.newInputStream(gz))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** Whether a tile touches Norway's mainland box (Svalbard is not asked for). */
    public static boolean inNorway(OsmRoads.Tile t) {
        double[] b = t.box();
        return b[2] > 57.9 && b[0] < 71.3 && b[3] > 4.4 && b[1] < 31.2;
    }

    // ---- NVDB: road link segments to ways

    /** One page (or the kept tile) of NVDB segments into the graph; how many lines were added. */
    static int addNvdb(JsonObject page, RoadGraph g) {
        JsonArray objs = page.getAsJsonArray("objekter");
        if (objs == null) return 0;
        int added = 0;
        for (JsonElement el : objs) {
            if (!el.isJsonObject()) continue;
            JsonObject seg = el.getAsJsonObject();
            Map<String, String> tags = nvdbTags(seg);
            if (tags == null || !seg.has("geometri")) continue;
            List<double[]> pts = wkt(str(seg.getAsJsonObject("geometri"), "wkt"));
            String key = "nvdb:" + (seg.has("referanse") ? str(seg, "referanse") : str(seg, "kortform"));
            if (g.line(key, pts, tags) == RoadGraph.Taken.ADDED) added++;
        }
        return added;
    }

    /** An NVDB segment as OpenStreetMap's tags (null: a rover never uses it, or it does not exist yet). */
    static Map<String, String> nvdbTags(JsonObject seg) {
        JsonObject ref = seg.has("vegsystemreferanse") && seg.get("vegsystemreferanse").isJsonObject() ? seg.getAsJsonObject("vegsystemreferanse") : null;
        JsonObject sys = ref != null && ref.has("vegsystem") && ref.get("vegsystem").isJsonObject() ? ref.getAsJsonObject("vegsystem") : null;
        String fase = sys == null ? "V" : str(sys, "fase");
        if (!fase.isEmpty() && !fase.equals("V") && !fase.equals("A")) return null; // only planned, or made up: nothing on the ground
        String cat = sys == null ? "" : str(sys, "vegkategori");
        String type = norm(seg.has("typeVeg_sosi") ? str(seg, "typeVeg_sosi") : str(seg, "typeVeg"));
        if (type.isEmpty()) type = norm(str(seg, "typeVeg"));
        Map<String, String> t = new HashMap<>();
        switch (type) {
            case "enkelbilveg", "kanalisertveg", "rampe", "rundkjøring", "rundkjoring" -> {
                switch (cat) {
                    case "E" -> t.put("highway", "trunk");
                    case "R" -> t.put("highway", "primary");
                    case "F" -> t.put("highway", "secondary");
                    case "K" -> t.put("highway", "unclassified");
                    case "P" -> {
                        t.put("highway", "service");
                        t.put("access", "private");
                    }
                    case "S" -> {
                        t.put("highway", "track");
                        t.put("tracktype", "grade2");
                        t.put("surface", "gravel");
                    }
                    default -> t.put("highway", "road");
                }
            }
            case "gangogsykkelveg", "sykkelveg" -> t.put("highway", "cycleway");
            case "gangveg", "fortau", "gangfelt" -> t.put("highway", "footway");
            case "gågate", "gagate" -> t.put("highway", "pedestrian");
            case "gatetun" -> t.put("highway", "living_street");
            case "traktorveg" -> {
                t.put("highway", "track");
                t.put("tracktype", "grade3");
            }
            case "sti" -> t.put("highway", "path");
            case "trapp" -> t.put("highway", "steps");
            default -> {
                return null; // ferries, "other"
            }
        }
        // lanes: odd numbers run with the line, even against it
        JsonArray lanes = seg.has("feltoversiktMetreringsretning") && seg.get("feltoversiktMetreringsretning").isJsonArray()
                ? seg.getAsJsonArray("feltoversiktMetreringsretning") : seg.has("feltoversikt") && seg.get("feltoversikt").isJsonArray() ? seg.getAsJsonArray("feltoversikt") : null;
        if (lanes != null && !lanes.isEmpty()) {
            boolean with = false, against = false;
            for (JsonElement l : lanes) {
                String s = l.isJsonPrimitive() ? l.getAsString() : "";
                int i = 0;
                while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
                if (i == 0) continue;
                int no = Integer.parseInt(s.substring(0, i));
                if (no % 2 == 1) with = true;
                else against = true;
            }
            if (with && !against) t.put("oneway", "yes");
            else if (against && !with) t.put("oneway", "-1");
        }
        if (fase.equals("A") && !t.get("highway").equals("steps")) {
            // being built: used and marked (round 3, the pilot decides)
            t.put("construction", t.get("highway"));
            t.put("highway", "construction");
        }
        return t;
    }

    /** "LINESTRING Z (lat lon h, lat lon h)" (latitude first in EPSG:4326) to {lat, lon} points. */
    static List<double[]> wkt(String wkt) {
        List<double[]> out = new ArrayList<>();
        int a = wkt.indexOf('('), b = wkt.lastIndexOf(')');
        if (a < 0 || b <= a) return out;
        for (String p : wkt.substring(a + 1, b).split(",")) {
            String[] xyz = p.trim().replace("(", "").replace(")", "").split("\\s+");
            if (xyz.length < 2) continue;
            try {
                out.add(new double[]{Double.parseDouble(xyz[0]), Double.parseDouble(xyz[1])});
            } catch (NumberFormatException e) {
                // a broken point: left out
            }
        }
        return out;
    }

    private static String norm(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[^a-zæøå]", "");
    }

    private static String str(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : "";
    }

    // ---- Kartverket's routes to ways

    /** A WFS answer of routes into the graph; how many lines were added. */
    static int addTur(String xml, RoadGraph g) throws XMLStreamException {
        int added = 0;
        for (Route r : routes(xml)) {
            Map<String, String> tags = turTags(r.ruteFolger, r.underlag, r.sesong);
            if (tags != null && g.line("tur:" + r.id, r.points, tags) == RoadGraph.Taken.ADDED) added++;
        }
        return added;
    }

    /** One route of the answer: its id, centre line and the fields read. */
    record Route(String type, String id, List<double[]> points, String ruteFolger, String underlag, String sesong) {}

    /** The routes of a WFS 2.0 answer (Fotrute, Sykkelrute, AnnenRute; posList in EPSG:4326, latitude first). */
    static List<Route> routes(String xml) throws XMLStreamException {
        XMLInputFactory f = XMLInputFactory.newFactory();
        f.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        f.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        f.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, true);
        XMLStreamReader r = f.createXMLStreamReader(new StringReader(xml));
        List<Route> out = new ArrayList<>();
        String type = null, id = null, folger = "", underlag = "", sesong = "";
        List<double[]> pts = null;
        try {
            while (r.hasNext()) {
                int ev = r.next();
                if (ev != XMLStreamConstants.START_ELEMENT && ev != XMLStreamConstants.END_ELEMENT) continue;
                String name = r.getLocalName();
                if (ev == XMLStreamConstants.END_ELEMENT) {
                    if (name.equals(type) && pts != null) {
                        out.add(new Route(type, id, pts, folger, underlag, sesong));
                        type = null;
                    }
                    continue;
                }
                if (type == null) {
                    if (TUR_NS.equals(r.getNamespaceURI()) && (name.equals("Fotrute") || name.equals("Sykkelrute") || name.equals("AnnenRute"))) {
                        type = name;
                        id = r.getAttributeValue("http://www.opengis.net/gml/3.2", "id");
                        folger = underlag = sesong = "";
                        pts = null;
                    }
                    continue;
                }
                switch (name) {
                    case "lokalId" -> id = r.getElementText().trim();
                    case "ruteFølger" -> folger = r.getElementText().trim();
                    case "underlagstype" -> underlag = r.getElementText().trim();
                    case "sesong" -> sesong = r.getElementText().trim();
                    case "posList" -> pts = posList(r.getElementText());
                    default -> {
                    }
                }
            }
        } finally {
            r.close();
        }
        return out;
    }

    private static List<double[]> posList(String s) {
        String[] v = s.trim().split("\\s+");
        List<double[]> out = new ArrayList<>(v.length / 2);
        for (int i = 0; i + 1 < v.length; i += 2) {
            try {
                out.add(new double[]{Double.parseDouble(v[i]), Double.parseDouble(v[i + 1])});
            } catch (NumberFormatException e) {
                // a broken pair: left out
            }
        }
        return out;
    }

    /**
     * A route's fields as OpenStreetMap's tags (null: never - water, a lane on a road the other sources have, a
     * winter-only route over snow and ice). A route with no track on the ground is used as a hard trail.
     */
    static Map<String, String> turTags(String ruteFolger, String underlag, String sesong) {
        if ("V".equals(sesong)) return null;
        Map<String, String> t = new HashMap<>();
        switch (ruteFolger) {
            case "ST", "LT", "" -> t.put("highway", "path");
            case "TV" -> {
                t.put("highway", "path");
                t.put("surface", "compacted");
            }
            case "US" -> {
                t.put("highway", "path");
                t.put("sac_scale", "mountain_hiking");
            }
            case "TR" -> {
                t.put("highway", "track");
                t.put("tracktype", "grade3");
            }
            case "SB" -> {
                t.put("highway", "track");
                t.put("tracktype", "grade2");
            }
            case "GS", "SV" -> t.put("highway", "cycleway");
            case "FO" -> t.put("highway", "footway");
            case "BV" -> t.put("highway", "unclassified");
            case "IT" -> {
                t.put("highway", "path");
                t.put("sac_scale", "demanding_mountain_hiking"); // no track on the ground: a hard trail
            }
            default -> {
                return null; // VV water, SF a cycle lane on a road
            }
        }
        switch (underlag) {
            case "1" -> t.put("surface", "asphalt");
            case "2" -> t.put("surface", "gravel");
            case "3" -> t.put("surface", "ground");
            default -> {
            }
        }
        return t;
    }
}
