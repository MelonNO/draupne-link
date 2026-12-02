package de.droiddrone.pc.rover.roads;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.net.ConnectException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * OpenStreetMap's ways for rovers, through Overpass, kept on this PC per area for use without internet - the pattern
 * of route/PowerLines, in fixed tiles ({@link #TILE_LAT} x {@link #TILE_LON} degrees, about 3 x 3 km in Norway) so the
 * next path nearby needs nothing new. Fetched only when the pilot asks ({@link #fetch}), NEVER while a vehicle on this
 * PC may be armed (the held flag, this PC's {@code PossiblyFlying}: checked before each request and while one is under
 * way - one in flight is dropped). Planning reads the disk only ({@link #load}), whatever the tiles' age.
 * <p>
 * Every way the server can fail ends in a plain message within {@link #deadline}, never a hang: no connection, no
 * answer in time, "too busy" (HTTP 429, 502 - what overpass-api.de says at capacity -, 503, 504), another HTTP error,
 * an answer cut off, or Overpass's own "runtime error"
 * remark (it ran out of time or memory and sent part of the area): a part answer is never kept.
 */
public final class OsmRoads {
    public static final String OVERPASS = "https://overpass-api.de/api/interpreter";
    /** One tile's size in degrees: 3.3 km north-south, 3.3 km east-west at 60 N. */
    public static final double TILE_LAT = 0.03, TILE_LON = 0.06;
    /** Tiles older than this are fetched again when the pilot asks (still used without internet). */
    static final int KEEP_DAYS = 30;
    /** The most tiles one path may need: about 16 x 20 km in Norway. */
    public static final int MAX_TILES = 30;
    /** Round the box of start and end: this much, or a quarter of their distance if more (paths go round). */
    static final double MARGIN_M = 1000;
    /** Between two requests to the server (its usage rules ask for restraint). */
    static final long GAP_MS = 1000;
    /** The highway values a rover may use (WayRules): only these are asked for. */
    static final String HIGHWAYS = "trunk|trunk_link|primary|primary_link|secondary|secondary_link|tertiary|tertiary_link"
            + "|unclassified|residential|living_street|road|service|track|path|bridleway|cycleway|footway|pedestrian";
    public static final String HELD = "Not while a vehicle is armed: roads kept on this PC only.";
    public static final String BUSY = "The map server is too busy. Try again in a minute.";
    /**
     * A busy server is asked again after these waits (it asks for that: "retry using exponential backoff"); the held
     * flag is watched while waiting.
     */
    static final long[] BUSY_WAITS_MS = {3000, 8000, 20_000};

    /** One tile: rows of TILE_LAT from the equator, columns of TILE_LON from Greenwich. */
    public record Tile(int y, int x) {
        /** {south, west, north, east} */
        public double[] box() {
            return new double[]{y * TILE_LAT, x * TILE_LON, (y + 1) * TILE_LAT, (x + 1) * TILE_LON};
        }

        String fileName() {
            return "osm_" + y + "_" + x + ".json.gz";
        }
    }

    /**
     * What a fetch did: tiles asked, fetched now, already kept and fresh; message null when all are on this PC now,
     * else what stopped it, in plain words.
     */
    public record Report(int asked, int fetched, int fresh, String message) {
        public boolean ok() {
            return message == null;
        }
    }

    /** What a load found on disk: the tiles read, the tiles not kept (never fetched), and those that could not be read. */
    public record Loaded(int read, int missing, int broken) {}

    private final Path dir;
    private final String userAgent;
    private final URI server;
    private final BooleanSupplier held;
    private final Duration deadline;
    private final long gapMs;
    private final long[] busyWaitsMs;
    private final HttpClient http;
    private long lastRequest;

    /**
     * @param held     true while nothing may be fetched (this PC's PossiblyFlying flag)
     * @param deadline the longest one request may take, answer included
     */
    public OsmRoads(Path dir, String userAgent, URI server, BooleanSupplier held, Duration deadline, long gapMs) {
        this(dir, userAgent, server, held, deadline, gapMs, new long[0]);
    }

    /** @param busyWaitsMs after "too busy", ask again after each of these waits (none: give up at once) */
    public OsmRoads(Path dir, String userAgent, URI server, BooleanSupplier held, Duration deadline, long gapMs, long[] busyWaitsMs) {
        this.busyWaitsMs = busyWaitsMs.clone();
        this.dir = dir;
        this.userAgent = userAgent;
        this.server = server;
        this.held = held;
        this.deadline = deadline;
        this.gapMs = gapMs;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(Math.min(10_000, deadline.toMillis()))).build();
    }

    /** This PC's: %APPDATA%\DraupneLink\roads, the public Overpass server, held while a vehicle here may be armed. */
    public static OsmRoads forThisPc() {
        return new OsmRoads(de.droiddrone.pc.AppPaths.dataDir().resolve("roads"),
                "DRAUPNE-Link/" + de.droiddrone.pc.AppInfo.version() + " (+https://github.com/MelonNO/draupne-link)",
                URI.create(de.droiddrone.pc.Outside.url(OVERPASS)), de.droiddrone.pc.PossiblyFlying::now, Duration.ofSeconds(60), GAP_MS,
                BUSY_WAITS_MS);
    }

    public Path dir() {
        return dir;
    }

    // ---- which tiles a path needs

    /** The tiles round a start and an end ({lat, lon}); more than {@link #MAX_TILES}: null (too far for one path). */
    public static List<Tile> tiles(double[] from, double[] to) {
        double d = Geo.distanceM(from[0], from[1], to[0], to[1]);
        double m = Math.max(MARGIN_M, d / 4);
        double s = Math.min(from[0], to[0]), n = Math.max(from[0], to[0]);
        double w = Math.min(from[1], to[1]), e = Math.max(from[1], to[1]);
        double dLat = m / Geo.M_PER_DEG, dLon = m / (Geo.M_PER_DEG * Math.max(0.1, Math.cos(Math.toRadians((s + n) / 2))));
        return tiles(new double[]{s - dLat, w - dLon, n + dLat, e + dLon});
    }

    /** The tiles over a box {south, west, north, east}; null when more than {@link #MAX_TILES}. */
    public static List<Tile> tiles(double[] box) {
        int y0 = (int) Math.floor(box[0] / TILE_LAT), y1 = (int) Math.floor(box[2] / TILE_LAT);
        int x0 = (int) Math.floor(box[1] / TILE_LON), x1 = (int) Math.floor(box[3] / TILE_LON);
        if ((long) (y1 - y0 + 1) * (x1 - x0 + 1) > MAX_TILES) return null;
        List<Tile> out = new ArrayList<>();
        for (int y = y0; y <= y1; y++) for (int x = x0; x <= x1; x++) out.add(new Tile(y, x));
        return out;
    }

    static String query(Tile t) {
        double[] b = t.box();
        String bb = String.format(Locale.ROOT, "(%.5f,%.5f,%.5f,%.5f)", b[0], b[1], b[2], b[3]);
        return "[out:json][timeout:25];way[\"highway\"~\"^(" + HIGHWAYS + ")$\"]" + bb + ";(._;>;);out body qt;";
    }

    // ---- the disk

    Path file(Tile t) {
        return dir.resolve(t.fileName());
    }

    /** Whether this tile is kept (any age). */
    public boolean kept(Tile t) {
        return Files.isRegularFile(file(t));
    }

    private boolean fresh(Tile t) {
        try {
            return kept(t) && System.currentTimeMillis() - Files.getLastModifiedTime(file(t)).toMillis() < KEEP_DAYS * 86_400_000L;
        } catch (IOException e) {
            return false;
        }
    }

    /** The kept tiles into the graph (the disk only, never the network). */
    public Loaded load(List<Tile> tiles, RoadGraph into) {
        int read = 0, missing = 0, broken = 0;
        for (Tile t : tiles) {
            if (!kept(t)) {
                missing++;
                continue;
            }
            try (Reader r = new InputStreamReader(new GZIPInputStream(Files.newInputStream(file(t))), StandardCharsets.UTF_8)) {
                addTo(JsonParser.parseReader(r).getAsJsonObject(), into);
                read++;
            } catch (IOException | RuntimeException e) {
                broken++;
            }
        }
        return new Loaded(read, missing, broken);
    }

    /** Overpass's answer into the graph: the points first, then the ways through them. */
    static void addTo(JsonObject answer, RoadGraph g) {
        JsonArray els = answer.getAsJsonArray("elements");
        if (els == null) return;
        List<JsonObject> ways = new ArrayList<>();
        for (JsonElement el : els) {
            if (!el.isJsonObject()) continue;
            JsonObject o = el.getAsJsonObject();
            String type = o.has("type") ? o.get("type").getAsString() : "";
            if (type.equals("node") && o.has("lat") && o.has("lon")) {
                g.node(o.get("id").getAsLong(), o.get("lat").getAsDouble(), o.get("lon").getAsDouble(), tags(o));
            } else if (type.equals("way")) {
                ways.add(o);
            }
        }
        for (JsonObject w : ways) {
            JsonArray nodes = w.getAsJsonArray("nodes");
            if (nodes == null) continue;
            long[] ids = new long[nodes.size()];
            for (int i = 0; i < ids.length; i++) ids[i] = nodes.get(i).getAsLong();
            g.way(w.get("id").getAsLong(), ids, tags(w));
        }
    }

    private static Map<String, String> tags(JsonObject o) {
        if (!o.has("tags") || !o.get("tags").isJsonObject()) return null;
        Map<String, String> m = new HashMap<>();
        for (Map.Entry<String, JsonElement> e : o.getAsJsonObject("tags").entrySet()) {
            if (e.getValue().isJsonPrimitive()) m.put(e.getKey(), e.getValue().getAsString());
        }
        return m;
    }

    // ---- the network: only on the pilot's request

    /**
     * The pilot's FETCH ROADS: every tile not kept, or older than {@link #KEEP_DAYS}, from the server, one after the
     * other; stops at the first failure (the rest is the same server) with its message. Held: nothing is asked.
     * Blocking: call it off the Swing thread.
     */
    public Report fetch(List<Tile> tiles) {
        if (tiles == null) return new Report(0, 0, 0, "Too far for one path: pick a nearer end point.");
        int fetched = 0, fresh = 0;
        for (Tile t : tiles) {
            if (fresh(t)) {
                fresh++;
                continue;
            }
            if (held.getAsBoolean()) return new Report(tiles.size(), fetched, fresh, HELD);
            String fail = fetchOne(t);
            for (int i = 0; BUSY.equals(fail) && i < busyWaitsMs.length; i++) {
                String w = pause(busyWaitsMs[i]);
                fail = w != null ? w : fetchOne(t);
            }
            if (fail != null) return new Report(tiles.size(), fetched, fresh, fail);
            fetched++;
        }
        return new Report(tiles.size(), fetched, fresh, null);
    }

    /** A wait before asking a busy server again; null when waited, else why it stopped (armed meanwhile). */
    private String pause(long ms) {
        long end = System.nanoTime() + ms * 1_000_000;
        try {
            while (System.nanoTime() < end) {
                if (held.getAsBoolean()) return HELD;
                Thread.sleep(Math.max(1, Math.min(200, (end - System.nanoTime()) / 1_000_000)));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "Stopped.";
        }
        return held.getAsBoolean() ? HELD : null;
    }

    /** One tile from the server, kept when whole; null when done, else what went wrong. */
    String fetchOne(Tile t) {
        try {
            synchronized (this) {
                long wait = lastRequest + gapMs - System.currentTimeMillis();
                if (wait > 0) Thread.sleep(wait);
                lastRequest = System.currentTimeMillis();
            }
            if (held.getAsBoolean()) return HELD;
            HttpRequest req = HttpRequest.newBuilder(server).timeout(deadline)
                    .header("Content-Type", "application/x-www-form-urlencoded").header("User-Agent", userAgent)
                    .POST(HttpRequest.BodyPublishers.ofString("data=" + URLEncoder.encode(query(t), StandardCharsets.UTF_8))).build();
            CompletableFuture<HttpResponse<String>> f = http.sendAsync(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            long end = System.nanoTime() + deadline.toNanos();
            HttpResponse<String> r = null;
            while (r == null) {
                if (held.getAsBoolean()) {
                    f.cancel(true);
                    return HELD;
                }
                long left = end - System.nanoTime();
                if (left <= 0) {
                    f.cancel(true);
                    return "The map server did not answer in time. Try again later.";
                }
                try {
                    r = f.get(Math.min(TimeUnit.NANOSECONDS.toMillis(left) + 1, 200), TimeUnit.MILLISECONDS);
                } catch (TimeoutException e) {
                    // still waiting: look at the held flag and the deadline again
                }
            }
            return keep(t, r);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "Stopped.";
        } catch (ExecutionException e) {
            Throwable c = e.getCause();
            if (c instanceof HttpTimeoutException) return "The map server did not answer in time. Try again later.";
            if (c instanceof ConnectException) return "No connection to the map server.";
            return "No connection to the map server.";
        } catch (IllegalArgumentException e) {
            return "The map server's address is not valid.";
        }
    }

    private String keep(Tile t, HttpResponse<String> r) {
        int code = r.statusCode();
        if (code == 429 || code == 502 || code == 503 || code == 504) return BUSY;
        if (code != 200) return "The map server answered with error " + code + ".";
        String body = r.body();
        JsonObject answer;
        try {
            JsonElement el = JsonParser.parseString(body);
            if (!el.isJsonObject() || !el.getAsJsonObject().has("elements")) return "The map server's answer was not understood.";
            answer = el.getAsJsonObject();
        } catch (JsonParseException | IllegalStateException e) {
            return "The map server's answer was cut off. Try again.";
        }
        if (answer.has("remark") && answer.get("remark").getAsString().toLowerCase(Locale.ROOT).contains("error")) {
            return "The map server sent only part of the area (it ran out of time). Try again later.";
        }
        try {
            Files.createDirectories(dir);
            Path tmp = Files.createTempFile(dir, "osm_", ".part");
            try (OutputStream o = new GZIPOutputStream(Files.newOutputStream(tmp))) {
                o.write(body.getBytes(StandardCharsets.UTF_8));
            }
            Files.move(tmp, file(t), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            return null;
        } catch (IOException e) {
            return "The roads could not be kept on this PC: " + e.getMessage();
        }
    }

    /** For tests: the raw kept answer. */
    static String read(Path gz) throws IOException {
        try (InputStream in = new GZIPInputStream(Files.newInputStream(gz))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
