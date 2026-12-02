package de.droiddrone.pc.rover.cam;

import de.droiddrone.pc.rover.RoverLinkPort;
import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.rover.RoverWire;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Locale;
import java.util.function.LongSupplier;

/**
 * The rover camera card's files on the PC (round 2, ROVER_CAM): a page of the list, and one download at a time, pulled
 * in {@link RoverCamWire#CHUNK}-byte pieces, {@link #WINDOW} asked at once; what did not come is asked again after
 * {@link #RETRY_MS}. One per connection; thread-safe (the link's thread brings the answers, the window's timer calls
 * {@link #service}).
 */
public final class RoverCamFiles {
    /** Pieces asked at once (one ask). */
    public static final int WINDOW = RoverCamWire.FETCH_WANT_MAX;
    /** Nothing new this long: ask again (also while the Pi says LOADING). */
    public static final long RETRY_MS = 800;
    /** No answer at all this long: given up. */
    public static final long GIVE_UP_MS = 30_000;

    private final RoverLinkPort port;
    private final LongSupplier clock;
    private int req = 1;

    // ---- the list
    private int listMedia = -1, listReq = -1, listResult = -1, listTotal = RoverCamWire.TOTAL_UNKNOWN, listStart;
    private final List<String> names = new ArrayList<>();
    private long listAskedAt;

    // ---- the download
    private int media = -1, index = -1, fetchReq;
    private String name;
    private Path target;
    private byte[] bytes;
    private BitSet have;
    private long size, askedAt, heardAt, startedAt;
    private String words;
    private boolean done, failed;

    /** One per connection (round 3: the camera row went; the VIDEO menu's window and the link's sink share it). */
    private static final java.util.Map<de.droiddrone.pc.rover.RoverDriving, RoverCamFiles> BY =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /** This connection's card files (made at the first ask). */
    public static RoverCamFiles of(de.droiddrone.pc.rover.RoverDriving d) {
        return d == null ? null : BY.computeIfAbsent(d, k -> new RoverCamFiles(k.port(), k.drive()::now));
    }

    /**
     * For the link's ROVER_CAM sink (MainWindow): {@code link.setRoverCamSink(RoverCamFiles.sink(() -> roverDriving))} -
     * each answer to the connection's files now.
     */
    public static java.util.function.Consumer<byte[]> sink(java.util.function.Supplier<de.droiddrone.pc.rover.RoverDriving> driving) {
        return p -> {
            RoverCamFiles f = of(driving.get());
            if (f != null) f.onPacket(p);
        };
    }

    public RoverCamFiles(RoverLinkPort port, LongSupplier clock) {
        this.port = port;
        this.clock = clock;
    }

    private int nextReq() {
        req = req >= 0xFFFF ? 1 : req + 1;
        return req;
    }

    // ------------------------------------------------------------------ the list

    /** Asks for a page of the card's list (pictures or videos) from start. */
    public synchronized void askList(int media, int start) {
        listMedia = media;
        listReq = nextReq();
        listResult = -1;
        listStart = start;
        names.clear();
        listAskedAt = clock.getAsLong();
        port.send(RoverWire.ROVER_CAM, new RoverCamWire.ListAsk(listReq, media, start, RoverCamWire.LIST_MAX).encode());
    }

    /** The newest page's names (index = {@link #listStart()} + position). */
    public synchronized List<String> names() {
        return new ArrayList<>(names);
    }

    public synchronized int listStart() {
        return listStart;
    }

    /** The card's count of this kind, {@link RoverCamWire#TOTAL_UNKNOWN} when the camera did not say. */
    public synchronized int listTotal() {
        return listTotal;
    }

    /** The camera's answer for a card with no file of the kind (the real ZR10: count -1, an empty list). */
    public static final String NO_FILES = "No files on the camera's card";

    /** As {@link #listWords(long)} now. */
    public String listWords() {
        return listWords(clock.getAsLong());
    }

    /** The list's state in words: null while it is fine (or none asked). */
    public synchronized String listWords(long now) {
        if (listReq < 0) return null;
        if (listResult < 0) return now - listAskedAt > 5000 ? "NO ANSWER FROM THE ROVER" : "ASKING THE CAMERA...";
        if (listResult == RoverCamWire.FILE_OK) return listTotal == 0 && names.isEmpty() ? NO_FILES : null;
        return resultWords(listResult);
    }

    // ------------------------------------------------------------------ the download

    /** Downloads file index of this kind into target (a file; written whole once complete). Replaces one under way. */
    public synchronized void download(int media, int index, String name, Path target) {
        this.media = media;
        this.index = index;
        this.name = name;
        this.target = target;
        fetchReq = nextReq();
        bytes = null;
        have = new BitSet();
        size = 0;
        done = failed = false;
        words = name + ": ASKING...";
        startedAt = heardAt = clock.getAsLong();
        ask(0, clock.getAsLong());
    }

    /** The download's words ("IMG_0002.jpg 45%", "... SAVED", "... TOO BIG"), null: none. */
    public synchronized String downloadWords() {
        return words;
    }

    public synchronized boolean downloading() {
        return media >= 0 && !done && !failed;
    }

    public synchronized boolean done() {
        return done;
    }

    /** A ROVER_CAM payload from the rover. */
    public void onPacket(byte[] p) {
        if (p == null) return;
        int kind = RoverCamWire.kind(p, 0, p.length);
        if (kind == RoverCamWire.KIND_LIST) onList(RoverCamWire.ListReply.decode(p, 0, p.length));
        else if (kind == RoverCamWire.KIND_DATA) onData(RoverCamWire.Data.decode(p, 0, p.length));
    }

    private synchronized void onList(RoverCamWire.ListReply r) {
        if (r == null || r.req() != listReq) return;
        listResult = r.result();
        listTotal = r.total();
        names.clear();
        names.addAll(r.names());
    }

    private synchronized void onData(RoverCamWire.Data d) {
        if (d == null || !downloading() || d.media() != media || d.index() != index) return;
        long now = clock.getAsLong();
        heardAt = now;
        if (d.result() == RoverCamWire.FILE_LOADING) {
            words = name + ": THE ROVER IS FETCHING IT...";
            return; // asked again by service
        }
        if (d.result() != RoverCamWire.FILE_OK) {
            failed = true;
            words = name + ": " + resultWords(d.result());
            return;
        }
        if (bytes == null) {
            if (d.size() > RoverCamWire.FILE_MAX_BYTES) {
                failed = true;
                words = name + ": " + resultWords(RoverCamWire.FILE_TOO_BIG);
                return;
            }
            size = d.size();
            bytes = new byte[(int) size];
        }
        if (d.size() != size || d.offset() + d.bytes().length > size) return; // not this file's
        System.arraycopy(d.bytes(), 0, bytes, (int) d.offset(), d.bytes().length);
        have.set((int) (d.offset() / RoverCamWire.CHUNK));
        int pieces = pieces();
        if (have.cardinality() >= pieces) {
            finish();
            return;
        }
        words = String.format(Locale.ROOT, "%s %d%%", name, Math.round(100.0 * have.cardinality() / pieces));
        // the window's last piece in: the next window at once (the link's pace, not the timer's)
        int next = have.nextClearBit(0);
        long windowEnd = askedFrom + (long) WINDOW * RoverCamWire.CHUNK;
        if ((long) next * RoverCamWire.CHUNK >= windowEnd || d.offset() + RoverCamWire.CHUNK >= windowEnd) ask(next, now);
    }

    private long askedFrom;

    private int pieces() {
        return (int) Math.max(1, (size + RoverCamWire.CHUNK - 1) / RoverCamWire.CHUNK);
    }

    private void ask(int piece, long now) {
        askedFrom = (long) piece * RoverCamWire.CHUNK;
        askedAt = now;
        port.send(RoverWire.ROVER_CAM, new RoverCamWire.FetchAsk(fetchReq, media, index, askedFrom, WINDOW).encode());
    }

    private void finish() {
        try {
            Files.createDirectories(target.getParent());
            Path tmp = target.resolveSibling(target.getFileName() + ".part");
            Files.write(tmp, bytes);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            done = true;
            words = name + " SAVED";
        } catch (IOException | RuntimeException e) {
            failed = true;
            words = name + ": NOT SAVED (" + e.getMessage() + ")";
        }
        bytes = null;
    }

    /** The window's timer: what did not come is asked again; a silent rover is given up. */
    public synchronized void service() {
        long now = clock.getAsLong();
        if (!downloading()) return;
        if (now - heardAt > GIVE_UP_MS) {
            failed = true;
            words = name + ": NO ANSWER FROM THE ROVER";
            return;
        }
        if (now - askedAt >= RETRY_MS) ask(have.nextClearBit(0), now);
    }

    /** Where downloads go: the folder, and a name that is safe on this PC. */
    public static Path targetFor(Path folder, String name) {
        String safe = name == null ? "file" : name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").strip();
        if (safe.isEmpty() || safe.equals(".") || safe.equals("..")) safe = "file";
        return folder.resolve(safe);
    }

    static String resultWords(int result) {
        return switch (result) {
            case RoverCamWire.FILE_NOT_FOUND -> "NOT ON THE LIST (REFRESH)";
            case RoverCamWire.FILE_TOO_BIG -> "TOO BIG TO FETCH OVER THE LINK (64 MB)";
            case RoverCamWire.FILE_CAMERA_FAILED -> "THE CAMERA DID NOT ANSWER";
            case RoverCamWire.FILE_NO_CAMERA -> "NO CAMERA ADDRESS ON THE ROVER";
            case RoverCamWire.FILE_LOADING -> "THE ROVER IS FETCHING IT...";
            default -> "REFUSED (" + result + ")";
        };
    }
}
