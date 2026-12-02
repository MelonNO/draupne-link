package de.droiddrone.rover.pi.health;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.droiddrone.rover.RoverParkWire;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import java.util.Locale;

/**
 * The Teltonika router's RutOS web API (RutOS 7.x, the RUTX50's), READ ONLY, with a read-only user: what the 4G link
 * does. NOT PROVEN ON A REAL ROUTER - built from the API as Teltonika's own Python client for Home Assistant uses it
 * (teltasync 0.4.1: POST {@code /api/login} {"username","password"} -> {"success":true,"data":{"username","token",
 * "expires":299}}; then {@code Authorization: Bearer <token>}; GET {@code /api/modems/status} -> {"success":true,
 * "data":[{"id","primary","operator","conntype","ntype","rssi","rsrp","rsrq","sinr","data_conn_state","txbytes",
 * "rxbytes", ...}]}; "N/A" for a value not known; a refused session: HTTP 401, or "success":false with error code 120
 * or 123). The router's user needs read rights on the modem's information only.
 *
 * <p>The router serves HTTPS with its own self-signed certificate: this client takes the certificate of the one router
 * it is pointed at (the rover's own, on the rover's own network, 192.168.144.1 by default) without checking it -
 * nothing else is ever asked with it. Blocking calls with short timeouts: only ever on RouterWatch's own thread.
 */
public final class RutosApi implements RouterApi {
    static final int CONNECT_MS = 3000, READ_MS = 4000;
    /** RutOS's error codes for a session it no longer takes. */
    static final int UNAUTHORIZED_ACCESS = 120, INVALID_JWT_TOKEN = 123;

    private final String base;
    private final String user, password;
    private String token;
    private long tokenUntilMs;

    /** @param baseUrl "https://192.168.144.1" (no /api) */
    public RutosApi(String baseUrl, String user, String password) {
        String b = baseUrl == null || baseUrl.isBlank() ? "https://192.168.144.1" : baseUrl.trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        this.base = b;
        this.user = user;
        this.password = password;
    }

    @Override
    public synchronized Reading read() throws IOException {
        if (user == null || user.isEmpty() || password == null) throw new NoCredentials();
        long now = System.nanoTime() / 1_000_000L;
        if (token == null || now >= tokenUntilMs) login(now);
        Answer a = call("GET", "/api/modems/status", null, token);
        if (refused(a)) { // the session went stale: once more with a new one
            token = null;
            login(System.nanoTime() / 1_000_000L);
            a = call("GET", "/api/modems/status", null, token);
            if (refused(a)) throw new LoginRefused("the router refused the session");
        }
        if (a.status != 200) throw new IOException("modems/status: HTTP " + a.status);
        return parseModems(a.body);
    }

    private void login(long now) throws IOException {
        JsonObject body = new JsonObject();
        body.addProperty("username", user);
        body.addProperty("password", password);
        Answer a = call("POST", "/api/login", body.toString(), null);
        JsonObject o = object(a.body);
        if (a.status == 401 || o == null || !o.has("success") || !o.get("success").getAsBoolean()) {
            throw new LoginRefused("login: HTTP " + a.status + (o != null && o.has("errors") ? " " + firstError(o) : ""));
        }
        JsonObject d = o.getAsJsonObject("data");
        if (d == null || !d.has("token")) throw new IOException("login: no token in the answer");
        token = d.get("token").getAsString();
        int expires = d.has("expires") ? d.get("expires").getAsInt() : 299;
        tokenUntilMs = now + Math.max(10, expires - 10) * 1000L; // a little before the router drops it
    }

    static boolean refused(Answer a) {
        if (a.status == 401) return true;
        JsonObject o = object(a.body);
        if (o == null || !o.has("success") || o.get("success").getAsBoolean()) return false;
        JsonElement errs = o.get("errors");
        if (errs == null || !errs.isJsonArray()) return false;
        for (JsonElement e : errs.getAsJsonArray()) {
            if (e.isJsonObject() && e.getAsJsonObject().has("code")) {
                int c = e.getAsJsonObject().get("code").getAsInt();
                if (c == UNAUTHORIZED_ACCESS || c == INVALID_JWT_TOKEN) return true;
            }
        }
        return false;
    }

    private static String firstError(JsonObject o) {
        try {
            JsonObject e = o.getAsJsonArray("errors").get(0).getAsJsonObject();
            return (e.has("code") ? e.get("code").getAsInt() + " " : "") + (e.has("error") ? e.get("error").getAsString() : "");
        } catch (RuntimeException e) {
            return "";
        }
    }

    record Answer(int status, String body) {}

    private Answer call(String method, String path, String json, String bearer) throws IOException {
        HttpURLConnection c = (HttpURLConnection) URI.create(base + path).toURL().openConnection();
        try {
            if (c instanceof HttpsURLConnection s) {
                s.setSSLSocketFactory(TRUST_THE_ROUTER.getSocketFactory());
                s.setHostnameVerifier((host, session) -> true); // the router's self-signed certificate names no address
            }
            c.setConnectTimeout(CONNECT_MS);
            c.setReadTimeout(READ_MS);
            c.setRequestMethod(method);
            c.setRequestProperty("Accept", "application/json");
            if (bearer != null) c.setRequestProperty("Authorization", "Bearer " + bearer);
            if (json != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                try (OutputStream o = c.getOutputStream()) {
                    o.write(json.getBytes(StandardCharsets.UTF_8));
                }
            }
            int status = c.getResponseCode();
            InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream();
            String body = in == null ? "" : new String(in.readNBytes(256 * 1024), StandardCharsets.UTF_8);
            return new Answer(status, body);
        } finally {
            c.disconnect();
        }
    }

    private static final SSLContext TRUST_THE_ROUTER;

    static {
        try {
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[]{new X509TrustManager() {
                @Override public void checkClientTrusted(X509Certificate[] chain, String authType) {}
                @Override public void checkServerTrusted(X509Certificate[] chain, String authType) {}
                @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            }}, null);
            TRUST_THE_ROUTER = ctx;
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ the answer, read

    static JsonObject object(String s) {
        try {
            JsonElement e = JsonParser.parseString(s == null ? "" : s);
            return e.isJsonObject() ? e.getAsJsonObject() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * modems/status's answer: the primary modem (else the first that is online), its signal, network, operator, data
     * connection and byte counters. An answer with no online modem: a reading with READ_OK and nothing known.
     */
    public static Reading parseModems(String json) throws IOException {
        JsonObject o = object(json);
        if (o == null || !o.has("success")) throw new IOException("modems/status: not an API answer");
        if (!o.get("success").getAsBoolean()) throw new IOException("modems/status: " + firstError(o));
        JsonElement data = o.get("data");
        JsonArray list = data != null && data.isJsonArray() ? data.getAsJsonArray() : new JsonArray();
        JsonObject pick = null;
        for (JsonElement e : list) {
            if (!e.isJsonObject()) continue;
            JsonObject m = e.getAsJsonObject();
            boolean online = !m.has("offline") && (m.has("rssi") || m.has("conntype") || m.has("operator"));
            if (!online) continue;
            if (pick == null || bool(m, "primary")) pick = m;
            if (bool(m, "primary")) break;
        }
        if (pick == null) return new Reading(false, RoverParkWire.Router.NONE, RoverParkWire.Router.NONE, RoverParkWire.Router.NONE,
                RoverParkWire.Router.NONE, RoverParkWire.Router.NET_UNKNOWN, "", -1, -1);
        String conn = str(pick, "data_conn_state");
        boolean connected = conn != null ? conn.toLowerCase(Locale.ROOT).startsWith("connected") : intOr(pick, "data_conn_state_id", 0) == 1;
        String type = str(pick, "conntype");
        if (type == null) type = str(pick, "ntype");
        return new Reading(connected, intOr(pick, "rssi", RoverParkWire.Router.NONE), intOr(pick, "rsrp", RoverParkWire.Router.NONE),
                intOr(pick, "rsrq", RoverParkWire.Router.NONE), intOr(pick, "sinr", RoverParkWire.Router.NONE), network(type),
                nz(str(pick, "operator")), longOr(pick, "txbytes", -1), longOr(pick, "rxbytes", -1));
    }

    /** RutOS's conntype / ntype: "LTE" (also inside longer names), "5G-NSA", "5G NSA", "5G-SA", "NR5G", "WCDMA", "HSPA+", "GSM", "EDGE" ... */
    static int network(String t) {
        if (t == null) return RoverParkWire.Router.NET_UNKNOWN;
        String s = t.toUpperCase(Locale.ROOT);
        if (s.contains("5G") || s.contains("NR")) return s.contains("SA") && !s.contains("NSA") ? RoverParkWire.Router.NET_5G_SA : RoverParkWire.Router.NET_5G_NSA;
        if (s.contains("LTE")) return RoverParkWire.Router.NET_4G;
        if (s.contains("WCDMA") || s.contains("UMTS") || s.contains("HSPA") || s.contains("HSDPA") || s.contains("3G")) return RoverParkWire.Router.NET_3G;
        if (s.contains("GSM") || s.contains("EDGE") || s.contains("GPRS") || s.contains("2G")) return RoverParkWire.Router.NET_2G;
        return RoverParkWire.Router.NET_UNKNOWN;
    }

    private static boolean bool(JsonObject o, String k) {
        try {
            return o.has(k) && o.get(k).getAsBoolean();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String str(JsonObject o, String k) {
        try {
            if (!o.has(k) || o.get(k).isJsonNull()) return null;
            String s = o.get(k).getAsString();
            return s.equals("N/A") ? null : s;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static int intOr(JsonObject o, String k, int or) {
        String s = str(o, k);
        if (s == null) return or;
        try {
            return (int) Math.round(Double.parseDouble(s.trim().replaceAll("[^0-9.+-].*$", "")));
        } catch (RuntimeException e) {
            return or;
        }
    }

    private static long longOr(JsonObject o, String k, long or) {
        String s = str(o, k);
        if (s == null) return or;
        try {
            return Long.parseLong(s.trim());
        } catch (RuntimeException e) {
            return or;
        }
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
