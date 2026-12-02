package de.droiddrone.rover.pi.cam;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The SIYI camera's web server for the files on its card, as SIYI's ZR10 manual v1.7 (3.5.7, p.69-75) and ArduPilot's
 * siyi-download.py describe it: GET http://camera:82/cgi-bin/media.cgi/api/v1/getmediacount and getmedialist, answers
 * {"code":200,"data":{...},"success":true}; each file at its "url". NOT PROVEN against the real ZR10 (docs/rover/CAMERA.md
 * has the probe plan): written to the manual's samples. media_type goes first in every query (a community SDK found the
 * server wants it so). Plain Java, no AWT, no JSON library (the Pi's bundle has none): a small reader for these answers.
 */
public final class SiyiMedia {
    private SiyiMedia() {}

    public static final int PORT = 82;
    static final String API = "/cgi-bin/media.cgi/api/v1/";

    /** One file of the list. */
    public record Entry(String name, String url) {}

    /** The camera's address from its RTSP URL (rtsp://host:8554/...), or null. */
    public static String hostOf(String rtspUrl) {
        if (rtspUrl == null || rtspUrl.isBlank()) return null;
        try {
            String h = URI.create(rtspUrl.trim()).getHost();
            return h == null || h.isBlank() ? null : h;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** One folder on the card (getdirectories): its name and the path the other calls take. */
    public record Dir(String name, String path) {}

    public static String directoriesUrl(String host, int media) {
        return "http://" + host + ":" + PORT + API + "getdirectories?media_type=" + media;
    }

    /**
     * A folder's count. Never an empty path: the real ZR10 (probed 2 Dec) refuses it ("Invalid parameter", code 401 in the
     * body) and wants a folder's path from getdirectories.
     */
    public static String countUrl(String host, int media, String path) {
        return "http://" + host + ":" + PORT + API + "getmediacount?media_type=" + media + "&path=" + enc(path);
    }

    /** A page of a folder's files (an empty path refused by the real ZR10 too, code 400). */
    public static String listUrl(String host, int media, String path, int start, int count) {
        return "http://" + host + ":" + PORT + API + "getmedialist?media_type=" + media + "&path=" + enc(path) + "&start=" + start + "&count=" + count;
    }

    /**
     * A file's URL with the camera's address put in (as ArduPilot's tool does: "correct incorrect ip address in returned
     * url"); a relative one is made whole on port 82. Null for nothing usable.
     */
    public static String fixUrl(String url, String host) {
        if (url == null || url.isBlank() || host == null) return null;
        String u = url.trim();
        try {
            if (u.startsWith("/")) return "http://" + host + ":" + PORT + u;
            URI in = URI.create(u.replace(" ", "%20"));
            if (in.getScheme() == null || in.getRawPath() == null) return null;
            int port = in.getPort();
            return in.getScheme() + "://" + host + (port > 0 ? ":" + port : "") + in.getRawPath()
                    + (in.getRawQuery() == null ? "" : "?" + in.getRawQuery());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** getdirectories' folders in the camera's order (the ZR10's: 101SIYI_IMG for pictures, 100SIYI_VID for videos). */
    public static List<Dir> directories(String json) throws IOException {
        Map<String, Object> data = data(json);
        List<Dir> out = new ArrayList<>();
        Object l = data.get("directories");
        if (l == null) return out;
        if (!(l instanceof List<?> items)) throw new IOException("directories is no list");
        for (Object o : items) {
            if (!(o instanceof Map<?, ?> m)) continue;
            Object name = m.get("name"), path = m.get("path");
            if (path instanceof String p && !p.isBlank()) out.add(new Dir(name instanceof String n ? n : p, p));
        }
        return out;
    }

    /**
     * getmediacount's count: -1 is what the real ZR10 says for a folder without files (with an empty list); an error
     * answer's message in the exception.
     */
    public static int count(String json) throws IOException {
        Map<String, Object> data = data(json);
        Object c = data.get("count");
        if (!(c instanceof Double d)) throw new IOException("no count in the answer");
        return (int) Math.round(d);
    }

    /** getmedialist's files in its order. */
    public static List<Entry> list(String json) throws IOException {
        Map<String, Object> data = data(json);
        List<Entry> out = new ArrayList<>();
        Object l = data.get("list");
        if (l == null) return out;
        if (!(l instanceof List<?> items)) throw new IOException("list is no list");
        for (Object o : items) {
            if (!(o instanceof Map<?, ?> m)) continue;
            Object name = m.get("name"), url = m.get("url");
            if (name instanceof String n && url instanceof String u) out.add(new Entry(n, u));
        }
        return out;
    }

    /** The answer's "data", or an IOException with the camera's own message when it said no. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> data(String json) throws IOException {
        Object root;
        try {
            root = new Reader(json).value();
        } catch (RuntimeException e) {
            throw new IOException("not JSON: " + e.getMessage());
        }
        if (!(root instanceof Map<?, ?> r)) throw new IOException("not an object");
        Object code = r.get("code"), ok = r.get("success");
        boolean good = (code == null || code instanceof Double d && Math.round(d) == 200) && !Boolean.FALSE.equals(ok);
        if (!good) throw new IOException("camera: " + (r.get("message") == null ? "code " + code : r.get("message")));
        Object data = r.get("data");
        if (!(data instanceof Map<?, ?>)) throw new IOException("no data in the answer");
        return (Map<String, Object>) data;
    }

    // ------------------------------------------------------------------ the camera's server

    /** A GET of at most maxBytes; longer: {@link TooBig}. */
    public interface Http {
        byte[] get(String url, int maxBytes) throws IOException;
    }

    public static final class TooBig extends IOException {
        public TooBig(String m) {
            super(m);
        }
    }

    /** The real one: HttpURLConnection, 3 s to connect, 10 s per read, no redirects to elsewhere. */
    public static final Http HTTP = (url, maxBytes) -> {
        HttpURLConnection c = (HttpURLConnection) URI.create(url).toURL().openConnection();
        c.setConnectTimeout(3000);
        c.setReadTimeout(10_000);
        c.setInstanceFollowRedirects(false);
        try {
            int code = c.getResponseCode();
            long length = c.getContentLengthLong();
            if (length > maxBytes) throw new TooBig(length + " bytes");
            try (InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream()) {
                byte[] body = in == null ? new byte[0] : read(in, maxBytes);
                if (code != 200) throw new IOException("HTTP " + code + ": " + new String(body, 0, Math.min(200, body.length), StandardCharsets.UTF_8));
                return body;
            }
        } finally {
            c.disconnect();
        }
    };

    static byte[] read(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) {
            if (out.size() + n > maxBytes) throw new TooBig("over " + maxBytes + " bytes");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ JSON, enough for these answers

    /** Objects to LinkedHashMap, arrays to ArrayList, numbers to Double, true / false / null, strings. */
    static final class Reader {
        private final String s;
        private int i;

        Reader(String s) {
            this.s = s == null ? "" : s;
        }

        Object value() {
            space();
            if (i >= s.length()) throw new IllegalArgumentException("end");
            char c = s.charAt(i);
            if (c == '{') return object();
            if (c == '[') return array();
            if (c == '"') return string();
            if (s.startsWith("true", i)) { i += 4; return Boolean.TRUE; }
            if (s.startsWith("false", i)) { i += 5; return Boolean.FALSE; }
            if (s.startsWith("null", i)) { i += 4; return null; }
            return number();
        }

        private Map<String, Object> object() {
            Map<String, Object> m = new LinkedHashMap<>();
            i++;
            space();
            if (peek() == '}') { i++; return m; }
            while (true) {
                space();
                String k = string();
                space();
                expect(':');
                m.put(k, value());
                space();
                char c = next();
                if (c == '}') return m;
                if (c != ',') throw new IllegalArgumentException("',' or '}' at " + i);
            }
        }

        private List<Object> array() {
            List<Object> l = new ArrayList<>();
            i++;
            space();
            if (peek() == ']') { i++; return l; }
            while (true) {
                l.add(value());
                space();
                char c = next();
                if (c == ']') return l;
                if (c != ',') throw new IllegalArgumentException("',' or ']' at " + i);
            }
        }

        private String string() {
            expect('"');
            StringBuilder b = new StringBuilder();
            while (true) {
                char c = next();
                if (c == '"') return b.toString();
                if (c != '\\') { b.append(c); continue; }
                char e = next();
                switch (e) {
                    case 'n' -> b.append('\n');
                    case 't' -> b.append('\t');
                    case 'r' -> b.append('\r');
                    case 'b' -> b.append('\b');
                    case 'f' -> b.append('\f');
                    case 'u' -> {
                        if (i + 4 > s.length()) throw new IllegalArgumentException("\\u at the end");
                        b.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                        i += 4;
                    }
                    default -> b.append(e); // \" \\ \/
                }
            }
        }

        private Double number() {
            int start = i;
            while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
            if (start == i) throw new IllegalArgumentException("a value at " + i);
            return Double.parseDouble(s.substring(start, i));
        }

        private void space() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        }

        private char peek() {
            return i < s.length() ? s.charAt(i) : '\0';
        }

        private char next() {
            if (i >= s.length()) throw new IllegalArgumentException("end");
            return s.charAt(i++);
        }

        private void expect(char c) {
            if (next() != c) throw new IllegalArgumentException("'" + c + "' at " + (i - 1));
        }
    }
}
