package de.droiddrone.rover.pi.cam;

import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.PiPart;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The camera card's files for the pilot's PC (round 2, ROVER_CAM): a page of the card's list, then one file at a time,
 * fetched whole from the camera's web server ({@link SiyiMedia}) into memory (at most {@link RoverCamWire#FILE_MAX_BYTES})
 * and handed out in pieces as the PC asks. Nothing here touches the Pixhawk. The camera's server is asked only on the
 * Pi's slow thread; the asks and pieces go on the link's session thread. NOT PROVEN against the real ZR10.
 */
final class CamFiles {
    /** A file nobody asked for this long is dropped from memory. */
    static final long KEEP_MS = 5 * 60_000;

    private final PiPart.Host host;
    private final String camera;
    private final SiyiMedia.Http http;
    private final java.util.function.LongSupplier clock;
    /** The newest list's URLs by (media, index). */
    private final Map<Long, String> urls = new ConcurrentHashMap<>();

    private record Loaded(int media, int index, byte[] bytes) {}

    private volatile Loaded loaded;
    private volatile long loadedUsedAt;
    /** The file being fetched from the camera (key), and the last fetch's failure for a key (result). */
    private volatile long loading = -1;
    private final Map<Long, Integer> failed = new ConcurrentHashMap<>();

    /** @param camera the camera's address (null: none known - every ask is answered FILE_NO_CAMERA) */
    CamFiles(PiPart.Host host, String camera, SiyiMedia.Http http, java.util.function.LongSupplier clock) {
        this.host = host;
        this.camera = camera;
        this.http = http == null ? SiyiMedia.HTTP : http;
        this.clock = clock;
    }

    static long key(int media, int index) {
        return (long) media << 32 | (index & 0xFFFFFFFFL);
    }

    /** A ROVER_CAM payload from the pilot's session. */
    void handle(byte[] d, int off, int len, long now) {
        int kind = RoverCamWire.kind(d, off, len);
        if (kind == RoverCamWire.KIND_LIST_ASK) {
            RoverCamWire.ListAsk a = RoverCamWire.ListAsk.decode(d, off, len);
            if (a != null) list(a);
        } else if (kind == RoverCamWire.KIND_FETCH_ASK) {
            RoverCamWire.FetchAsk a = RoverCamWire.FetchAsk.decode(d, off, len);
            if (a != null) fetch(a, now);
        }
    }

    private void list(RoverCamWire.ListAsk a) {
        if (a.media() != RoverCamWire.MEDIA_PHOTO && a.media() != RoverCamWire.MEDIA_VIDEO) {
            reply(a, RoverCamWire.FILE_BAD, RoverCamWire.TOTAL_UNKNOWN, List.of());
            return;
        }
        if (camera == null) {
            reply(a, RoverCamWire.FILE_NO_CAMERA, RoverCamWire.TOTAL_UNKNOWN, List.of());
            return;
        }
        host.slow(() -> {
            // the real ZR10 (probed 2 Dec) wants a folder's path: the folders first, each one's count, then the page
            // across them in the camera's order; a folder's count -1 (no files) counts as none
            try {
                List<SiyiMedia.Dir> dirs = SiyiMedia.directories(text(SiyiMedia.directoriesUrl(camera, a.media())));
                int[] counts = new int[dirs.size()];
                long total = 0;
                for (int i = 0; i < dirs.size(); i++) {
                    counts[i] = Math.max(0, SiyiMedia.count(text(SiyiMedia.countUrl(camera, a.media(), dirs.get(i).path()))));
                    total += counts[i];
                }
                List<String> names = new ArrayList<>();
                int skip = a.start(), want = Math.min(RoverCamWire.LIST_MAX, a.count()), index = a.start();
                for (int i = 0; i < dirs.size() && names.size() < want; i++) {
                    if (skip >= counts[i]) {
                        skip -= counts[i];
                        continue;
                    }
                    int n = Math.min(want - names.size(), counts[i] - skip);
                    List<SiyiMedia.Entry> files = SiyiMedia.list(text(SiyiMedia.listUrl(camera, a.media(), dirs.get(i).path(), skip, n)));
                    for (int k = 0; k < files.size() && names.size() < want; k++) {
                        names.add(files.get(k).name());
                        String u = SiyiMedia.fixUrl(files.get(k).url(), camera);
                        if (u != null) urls.put(key(a.media(), index), u);
                        index++;
                    }
                    skip = 0;
                }
                reply(a, RoverCamWire.FILE_OK, (int) Math.min(0xFFFE, total), names);
            } catch (IOException | RuntimeException e) {
                host.log("camera files: list not read (" + e.getMessage() + ")");
                reply(a, RoverCamWire.FILE_CAMERA_FAILED, RoverCamWire.TOTAL_UNKNOWN, List.of());
            }
        });
    }

    private String text(String url) throws IOException {
        return new String(http.get(url, 1 << 20), StandardCharsets.UTF_8);
    }

    private void reply(RoverCamWire.ListAsk a, int result, int total, List<String> names) {
        host.sendToPilot(RoverWire.ROVER_CAM, new RoverCamWire.ListReply(a.req(), result, a.media(), total, a.start(), names).encode());
    }

    private void fetch(RoverCamWire.FetchAsk a, long now) {
        long k = key(a.media(), a.index());
        Loaded l = loaded;
        if (l != null && l.media() == a.media() && l.index() == a.index()) {
            loadedUsedAt = now;
            long size = l.bytes().length;
            if (a.offset() >= size && size > 0) {
                data(a, RoverCamWire.FILE_BAD, size, a.offset(), null);
                return;
            }
            for (int i = 0; i < a.want(); i++) {
                long off = a.offset() + (long) i * RoverCamWire.CHUNK;
                if (off >= size) break;
                int n = (int) Math.min(RoverCamWire.CHUNK, size - off);
                byte[] piece = new byte[n];
                System.arraycopy(l.bytes(), (int) off, piece, 0, n);
                data(a, RoverCamWire.FILE_OK, size, off, piece);
            }
            if (size == 0) data(a, RoverCamWire.FILE_OK, 0, 0, new byte[0]);
            return;
        }
        if (camera == null) {
            data(a, RoverCamWire.FILE_NO_CAMERA, 0, a.offset(), null);
            return;
        }
        String url = urls.get(k);
        if (url == null) { // not in a list this Pi has read
            data(a, RoverCamWire.FILE_NOT_FOUND, 0, a.offset(), null);
            return;
        }
        Integer f = failed.remove(k);
        if (f != null) { // the last fetch failed: said once, the next ask tries again
            data(a, f, 0, a.offset(), null);
            return;
        }
        if (loading != k) {
            if (loading >= 0) { // another file is coming: one at a time
                data(a, RoverCamWire.FILE_LOADING, 0, a.offset(), null);
                return;
            }
            loading = k;
            host.slow(() -> {
                try {
                    byte[] bytes = http.get(url, RoverCamWire.FILE_MAX_BYTES);
                    loaded = new Loaded(a.media(), a.index(), bytes);
                    loadedUsedAt = clock.getAsLong();
                } catch (SiyiMedia.TooBig e) {
                    failed.put(k, RoverCamWire.FILE_TOO_BIG);
                } catch (IOException | RuntimeException e) {
                    host.log("camera files: " + url + " not fetched (" + e.getMessage() + ")");
                    failed.put(k, RoverCamWire.FILE_CAMERA_FAILED);
                } finally {
                    loading = -1;
                }
            });
        }
        data(a, RoverCamWire.FILE_LOADING, 0, a.offset(), null);
    }

    private void data(RoverCamWire.FetchAsk a, int result, long size, long offset, byte[] bytes) {
        host.sendToPilot(RoverWire.ROVER_CAM, new RoverCamWire.Data(a.req(), result, a.media(), a.index(), size, offset, bytes).encode());
    }

    /** The state thread: a file nobody asked for in {@link #KEEP_MS} leaves memory. */
    void tick(long now) {
        if (loaded != null && now - loadedUsedAt > KEEP_MS) loaded = null;
    }

    /** For the tests: the file in memory (null: none). */
    byte[] loadedBytes() {
        Loaded l = loaded;
        return l == null ? null : l.bytes();
    }
}
