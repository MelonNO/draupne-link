package de.droiddrone.rover.pi.cam;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The SIYI ZR10's web server as the real one answered (probed read-only from the rover's Pi, 2 Dec, round 3):
 * getdirectories gives one folder per kind (101SIYI_IMG, 100SIYI_VID); getmediacount and getmedialist REFUSE an empty
 * or missing path inside a delivered answer ({"code":401 / 400, "success":false, "message":"Invalid parameter"}); with
 * a folder's path they work, and a folder without files says count -1 and an empty list. The files themselves (their
 * url and how they come) could not be probed - no file on the card - so the url form here is made up.
 */
final class FakeZr10 implements SiyiMedia.Http {
    /** Folders per kind (0 pictures, 1 videos), in the camera's order, each with its files' names and bytes. */
    final Map<Integer, Map<String, Map<String, byte[]>>> folders = new LinkedHashMap<>();
    final List<String> asked = new ArrayList<>();
    /** The camera off or its server gone: every ask fails as a dead connection does. */
    volatile boolean down;

    FakeZr10() {
        folder(0, "101SIYI_IMG");
        folder(1, "100SIYI_VID");
    }

    /** A folder of this kind (empty to start). */
    Map<String, byte[]> folder(int media, String name) {
        return folders.computeIfAbsent(media, k -> new LinkedHashMap<>()).computeIfAbsent(name, k -> new LinkedHashMap<>());
    }

    private static byte[] json(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public byte[] get(String url, int maxBytes) throws IOException {
        asked.add(url);
        if (down) throw new IOException("connect timed out");
        URI u = URI.create(url);
        String path = u.getRawPath(), q = u.getRawQuery() == null ? "" : u.getRawQuery();
        Map<String, String> p = new LinkedHashMap<>();
        for (String kv : q.split("&")) {
            if (kv.isEmpty()) continue;
            int i = kv.indexOf('=');
            p.put(i < 0 ? kv : kv.substring(0, i), i < 0 ? "" : java.net.URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8));
        }
        String api = "/cgi-bin/media.cgi/api/v1/";
        if (path.startsWith(api)) {
            String call = path.substring(api.length());
            int media = Integer.parseInt(p.getOrDefault("media_type", "-1"));
            Map<String, Map<String, byte[]>> kind = folders.getOrDefault(media, Map.of());
            String folder = p.get("path");
            switch (call) {
                case "getdirectories" -> {
                    StringBuilder b = new StringBuilder();
                    for (String f : kind.keySet()) b.append(b.length() == 0 ? "" : ",").append("{\"name\":\"").append(f).append("\",\"path\":\"").append(f).append("\"}");
                    return json("{\"code\":200,\"data\":{\"media_type\":" + media + ",\"directories\":[" + b + "]},\"success\":true}");
                }
                case "getmediacount" -> {
                    if (folder == null || folder.isEmpty() || !kind.containsKey(folder)) return json("{\"code\":401,\"success\":false,\"message\":\"Invalid parameter\"}");
                    int n = kind.get(folder).size();
                    return json("{\"code\":200,\"data\":{\"media_type\":" + media + ",\"count\":" + (n == 0 ? -1 : n) + ",\"path\":\"" + folder + "\"},\"success\":true}");
                }
                case "getmedialist" -> {
                    if (folder == null || folder.isEmpty() || !kind.containsKey(folder)) return json("{\"code\":400,\"success\":false,\"message\":\"Invalid parameter\"}");
                    int start = Integer.parseInt(p.getOrDefault("start", "0")), count = Integer.parseInt(p.getOrDefault("count", "0"));
                    List<String> names = new ArrayList<>(kind.get(folder).keySet());
                    StringBuilder b = new StringBuilder();
                    for (int i = start; i < Math.min(names.size(), start + count); i++) {
                        b.append(b.length() == 0 ? "" : ",").append("{\"name\":\"").append(names.get(i)).append("\",\"url\":\"http://198.51.100.7:82/")
                                .append(media == 0 ? "photo/" : "video/").append(folder).append('/').append(names.get(i)).append("\"}");
                    }
                    return json("{\"code\":200,\"data\":{\"media_type\":" + media + ",\"path\":\"" + folder + "\",\"list\":[" + b + "]},\"success\":true}");
                }
                default -> throw new IOException("HTTP 404");
            }
        }
        // a file: /photo/<folder>/<name> or /video/<folder>/<name>
        String[] parts = path.split("/");
        if (parts.length == 4) {
            int media = parts[1].equals("photo") ? 0 : parts[1].equals("video") ? 1 : -1;
            byte[] b = folders.getOrDefault(media, Map.of()).getOrDefault(parts[2], Map.of()).get(parts[3]);
            if (b != null) {
                if (b.length > maxBytes) throw new SiyiMedia.TooBig(b.length + " bytes");
                return b;
            }
        }
        throw new IOException("HTTP 404");
    }
}
