package de.droiddrone.pc.gui;

import de.droiddrone.pc.LastKnown;
import de.droiddrone.pc.flights.FlightRecord;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 2026-11-26 Q-99 demo (the pilot: "The demo must make it possible to fly with all the drones and seem like it is the
 * correct stuff"): while DEMO runs, its made-up drones' flights are saved as a real drone's are - the flight's record,
 * its track, its link log, its recordings when VIDEO > Record video is on - so PREVIOUS FLIGHTS, the debrief and LAST
 * KNOWN can be shown. END DEMO deletes exactly what DEMO wrote, as the tour's clean-up does (TourHost / TourTraces):
 * <ul>
 * <li>Every file is noted by its exact path as it is made: a demo flight's record ({@link FlightRecord}) names its
 * track, link log and recordings; what else a demo connection makes (a spectator's next track) is noted itself. Only
 * the files beside those that belong to them go with them (a track's notes, a recording's copy with the OSD and its
 * figures). Nothing is found by a name pattern or a time: the pilot's own flights are never touched.</li>
 * <li>A ledger on disk ({@link #LEDGER}) lists them as they come, held locked while DEMO runs, so a DEMO the app never
 * ended (killed, the PC off) is taken off at the next start ({@link #leftOvers}) - before the start's flight recovery
 * could take its flight for a real one lost armed.</li>
 * <li>LAST KNOWN: each demo drone's line goes back to what it was before DEMO (off when it had none).</li>
 * </ul>
 * Thread-safe; one at a time ({@link #current}).
 */
final class DemoSaves {
    /** The ledger's name in the app's data folder. */
    static final String LEDGER = "demo-saves.txt";
    /** Files that would not go at END DEMO (still open) are tried once more this much later. */
    static final long RETRY_MS = 5000;

    private static volatile DemoSaves current;

    private final Path ledger;
    private final LastKnown lastKnown;
    /** Every LAST KNOWN line at the start, by lower-case name. */
    private final Map<String, LastKnown.Entry> knownBefore = new HashMap<>();
    /** The demo drones that saved something, lower-case name -> as spelled. */
    private final Map<String, String> drones = new LinkedHashMap<>();
    private final List<FlightRecord> records = new CopyOnWriteArrayList<>();
    private final Set<Path> files = new LinkedHashSet<>();
    private FileChannel hold;

    private DemoSaves(Path ledgerDir, LastKnown lastKnown) {
        this.ledger = ledgerDir == null ? null : ledgerDir.resolve(LEDGER);
        this.lastKnown = lastKnown;
        if (lastKnown != null) for (LastKnown.Entry e : lastKnown.all()) knownBefore.put(key(e.name()), e);
    }

    /**
     * DEMO starts: from now on its made-up drones save, and what they save is noted. A ledger left by a DEMO that
     * never ended is taken off first.
     * @param ledgerDir the app's data folder (null: no ledger, the tests)
     * @param lastKnown this PC's LAST KNOWN (null: none)
     */
    static synchronized DemoSaves begin(Path ledgerDir, Supplier<? extends Collection<Path>> roots, LastKnown lastKnown, Consumer<String> log) {
        DemoSaves was = current;
        if (was != null) was.end(log, null);
        List<Path> left = ledgerDir == null ? List.of() : leftOvers(ledgerDir, roots, log);
        DemoSaves s = new DemoSaves(ledgerDir, lastKnown);
        s.openLedger();
        for (Path p : left) s.note(p); // a DEMO before that never ended: what would not go then goes with this one
        current = s;
        return s;
    }

    /** The one running now, or null: DEMO isn't. */
    static DemoSaves current() {
        return current;
    }

    /** DEMO runs: its made-up drones save. */
    static boolean on() {
        return current != null;
    }

    /**
     * MainWindow.savesNothing's question for a made-up drone: whether it saves now - yes while DEMO runs, and its name
     * is noted (END DEMO puts its LAST KNOWN line back). Ask it only for a made-up drone's name.
     */
    static boolean saves(String madeUpDrone) {
        DemoSaves s = current;
        if (s == null) return false;
        if (madeUpDrone != null && !madeUpDrone.isBlank()) {
            synchronized (s) {
                s.drones.putIfAbsent(key(madeUpDrone), madeUpDrone.trim());
            }
        }
        return true;
    }

    /** A demo connection's flight record: it and the files it names are DEMO's. */
    void noteRecord(FlightRecord r) {
        if (r == null) return;
        records.add(r);
        ledger("record", r.file());
    }

    /** A file a demo connection made (its link log, a spectator's next track). */
    void note(Path file) {
        if (file == null) return;
        synchronized (this) {
            if (!files.add(file.toAbsolutePath())) return;
        }
        ledger("file", file);
    }

    /** What DEMO's flights wrote so far, each by its exact path, with the files beside them that are theirs. */
    List<Path> written() {
        Set<Path> out = new LinkedHashSet<>();
        for (FlightRecord r : records) for (Path p : ofRecord(r)) out.add(normal(p));
        synchronized (this) {
            for (Path f : files) for (Path p : withOwn(f)) out.add(normal(p));
        }
        return new ArrayList<>(out);
    }

    static Path normal(Path p) {
        return p.toAbsolutePath().normalize();
    }

    /**
     * END DEMO (after its link has ended and its files are closed): every file DEMO wrote deleted, the demo drones'
     * LAST KNOWN lines put back, the ledger gone - or kept with what would not go, for the next start.
     * @param retryLater runs a task later off this thread (a file still open is tried again); null: no second try
     * @return every path DEMO wrote, gone or not (the map's kept flights of those go too)
     */
    List<Path> end(Consumer<String> log, Consumer<Runnable> retryLater) {
        synchronized (DemoSaves.class) {
            if (current == this) current = null;
        }
        FlightRecord.flush(); // nothing of a record still on its way to the disk
        List<Path> all = written();
        int there = 0;
        for (Path p : all) if (Files.exists(p)) there++;
        List<Path> left = deleteAll(all);
        restoreLastKnown();
        int gone = there - left.size();
        if (log != null && !all.isEmpty()) {
            log.accept("DEMO: its saved flights deleted (" + gone + " file" + (gone == 1 ? "" : "s") + ")"
                    + (left.isEmpty() ? "." : ", " + left.size() + " still open - tried again."));
        }
        if (left.isEmpty() || retryLater == null) {
            closeLedger(left);
        } else {
            retryLater.accept(() -> {
                List<Path> still = deleteAll(left);
                closeLedger(still);
                if (!still.isEmpty() && log != null) log.accept("DEMO: " + still.size() + " file(s) not deleted yet - at the next start.");
            });
        }
        return all;
    }

    /** For tests: as if the app was killed here - nothing deleted, the ledger let go and left on disk. */
    void abandon() {
        synchronized (DemoSaves.class) {
            if (current == this) current = null;
        }
        FileChannel c;
        synchronized (this) {
            c = hold;
            hold = null;
        }
        if (c != null) {
            try {
                c.close();
            } catch (IOException ignored) {
            }
        }
    }

    /** The demo drones' LAST KNOWN lines as before DEMO; one that had none goes. */
    private void restoreLastKnown() {
        if (lastKnown == null) return;
        long now = System.currentTimeMillis();
        List<Map.Entry<String, String>> noted;
        synchronized (this) {
            noted = new ArrayList<>(drones.entrySet());
        }
        for (Map.Entry<String, String> d : noted) {
            LastKnown.Entry before = knownBefore.get(d.getKey());
            if (before == null) lastKnown.forget(d.getValue(), now);
            else lastKnown.restore(before, now);
        }
    }

    // ------------------------------------------------------------------ the files

    /** A record's own files: itself and its open mark, its track, link log and recordings, with theirs. */
    static List<Path> ofRecord(FlightRecord r) {
        Set<Path> out = new LinkedHashSet<>();
        out.add(r.file());
        out.add(r.file().resolveSibling(r.file().getFileName() + ".open"));
        if (r.track() != null) out.addAll(withOwn(r.track()));
        if (r.linkLog() != null) out.add(r.linkLog());
        for (Path v : r.videos()) out.addAll(withOwn(v));
        return new ArrayList<>(out);
    }

    /**
     * A file and those beside it that are its own: a track's notes (track-X.notes.txt); a recording's copy with the
     * OSD (X-osd.mkv), its figures (X.csv) and its notes. Never anything else.
     */
    static List<Path> withOwn(Path f) {
        List<Path> out = new ArrayList<>();
        out.add(f);
        String name = f.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        if (name.endsWith(".gpx")) {
            out.add(f.resolveSibling(base + ".notes.txt"));
        } else if (name.endsWith(".mkv") && !name.endsWith("-osd.mkv")) {
            out.add(f.resolveSibling(base + "-osd.mkv"));
            out.add(f.resolveSibling(base + ".csv"));
            out.add(f.resolveSibling(base + ".notes.txt"));
        }
        return out;
    }

    /** @return the files that are still there (would not go) */
    static List<Path> deleteAll(Collection<Path> paths) {
        List<Path> left = new ArrayList<>();
        for (Path p : paths) {
            try {
                Files.deleteIfExists(p);
            } catch (IOException | RuntimeException e) {
                if (Files.exists(p)) left.add(p);
            }
        }
        return left;
    }

    // ------------------------------------------------------------------ the ledger

    private synchronized void openLedger() {
        if (ledger == null) return;
        try {
            Files.createDirectories(ledger.getParent());
            FileChannel c = FileChannel.open(ledger, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            if (c.tryLock() == null) { // another copy of the app runs a DEMO: its ledger is left as it is
                c.close();
                return;
            }
            c.truncate(0); // what an earlier one left was dealt with first (begin)
            hold = c;
        } catch (IOException | RuntimeException e) {
            hold = null; // no ledger: END DEMO still deletes; a killed app leaves them
        }
    }

    private synchronized void ledger(String kind, Path file) {
        FileChannel c = hold;
        if (c == null || file == null) return;
        try {
            c.write(java.nio.ByteBuffer.wrap((kind + "\t" + file.toAbsolutePath() + "\n").getBytes(StandardCharsets.UTF_8)));
            c.force(false);
        } catch (IOException | RuntimeException ignored) {
            // the ledger is for a DEMO that never ends; END DEMO knows its files anyway
        }
    }

    /** The ledger off: gone when nothing is left, else it lists what is (taken off at the next start). */
    private synchronized void closeLedger(List<Path> left) {
        FileChannel c = hold;
        hold = null;
        if (c != null) {
            try {
                c.close();
            } catch (IOException ignored) {
            }
        }
        if (ledger == null) return;
        try {
            if (left.isEmpty()) {
                Files.deleteIfExists(ledger);
            } else {
                List<String> lines = new ArrayList<>();
                for (Path p : left) lines.add("file\t" + p.toAbsolutePath());
                Files.write(ledger, lines, StandardCharsets.UTF_8);
            }
        } catch (IOException ignored) {
        }
    }

    /**
     * At the start (and before a DEMO): a ledger a DEMO left that never ended - its files, by the exact paths it
     * lists (a record's with the files it names), deleted, and the ledger. Only inside the folders DEMO's flights write
     * in (roots): a path elsewhere is never deleted. Not while another copy of the app holds it (its DEMO runs).
     * @return the files that would not go (the ledger stays with them)
     */
    static List<Path> leftOvers(Path dataDir, Supplier<? extends Collection<Path>> roots, Consumer<String> log) {
        Path ledger = dataDir.resolve(LEDGER);
        if (!Files.isRegularFile(ledger)) return List.of();
        DemoSaves s = current;
        if (s != null && ledger.equals(s.ledger)) return List.of(); // this program's own, running
        try (FileChannel c = FileChannel.open(ledger, StandardOpenOption.WRITE)) {
            FileLock lock = c.tryLock();
            if (lock == null) return List.of(); // another copy's DEMO runs
            lock.release();
        } catch (OverlappingFileLockException e) {
            return List.of();
        } catch (IOException | RuntimeException e) {
            return List.of();
        }
        Set<Path> paths = new LinkedHashSet<>();
        try {
            for (String line : Files.readAllLines(ledger, StandardCharsets.UTF_8)) {
                int tab = line.indexOf('\t');
                if (tab <= 0) continue;
                Path p;
                try {
                    p = Path.of(line.substring(tab + 1).trim());
                } catch (RuntimeException e) {
                    continue;
                }
                if (!p.isAbsolute()) continue;
                if (line.startsWith("record\t")) {
                    FlightRecord r = FlightRecord.read(p);
                    if (r != null) paths.addAll(ofRecord(r));
                    else paths.add(p);
                } else {
                    paths.addAll(withOwn(p));
                }
            }
        } catch (IOException e) {
            return List.of();
        }
        List<Path> inside = new ArrayList<>();
        Collection<Path> folders = roots == null ? null : roots.get(); // asked only when there is a ledger: no folder made for nothing
        for (Path p : paths) if (inside(normal(p), folders)) inside.add(normal(p));
        int before = 0;
        for (Path p : inside) if (Files.exists(p)) before++;
        List<Path> left = deleteAll(inside);
        int gone = before - left.size();
        try {
            if (left.isEmpty()) Files.deleteIfExists(ledger);
            else Files.write(ledger, left.stream().map(p -> "file\t" + p).toList(), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
        }
        if (log != null && gone > 0) log.accept("DEMO left " + gone + " file" + (gone == 1 ? "" : "s") + " (not ended): deleted.");
        return left;
    }

    /** Inside one of these folders. */
    static boolean inside(Path p, Collection<Path> roots) {
        if (roots == null) return false;
        for (Path r : roots) if (r != null && p.startsWith(normal(r))) return true;
        return false;
    }

    private static String key(String name) {
        return name.trim().toLowerCase(Locale.ROOT);
    }
}
