package de.droiddrone.pc.gui;

import de.droiddrone.pc.LastKnown;
import de.droiddrone.pc.Names;
import de.droiddrone.pc.flights.FlightKeeper;
import de.droiddrone.pc.flights.FlightRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-26 Q-99 demo: DEMO's flights save (PREVIOUS FLIGHTS, the debrief, LAST KNOWN), and END DEMO deletes exactly
 * what DEMO wrote - by the paths it noted, never by a name: the pilot's own flights, an old real flight of a phone with
 * a demo drone's name, and a path outside DEMO's folders stay. A DEMO the app never ended goes at the next start.
 */
class DemoSavesTest {
    @TempDir
    Path dir;
    private Path tracks, videos, logs, data;
    private final List<String> log = new CopyOnWriteArrayList<>();
    /** The pilot's own files and their bytes before DEMO. */
    private final Map<Path, byte[]> pilots = new LinkedHashMap<>();
    private static final long T0 = 1_764_150_000_000L;

    @BeforeEach
    void folders() throws IOException {
        tracks = Files.createDirectories(dir.resolve("Tracks"));
        videos = Files.createDirectories(dir.resolve("Videos"));
        logs = Files.createDirectories(dir.resolve("data").resolve("logs"));
        data = dir.resolve("data");
    }

    @AfterEach
    void noDemoLeft() {
        DemoSaves s = DemoSaves.current();
        if (s != null) s.end(null, null);
    }

    private List<Path> roots() {
        return List.of(tracks, videos, logs);
    }

    private static Path file(Path folder, String name) throws IOException {
        Files.createDirectories(folder);
        return Files.writeString(folder.resolve(name), name + "\n", StandardCharsets.UTF_8);
    }

    /** The pilot's own flight from before: record, track and notes, recording with its OSD copy and figures, link log. */
    private void pilotsFlight() throws IOException {
        FlightRecord own = FlightRecord.start(tracks, "MobileAlpha", "100.64.0.7", "1.0.71", T0);
        Path track = file(tracks, "track-20261125-100000-MobileAlpha.gpx");
        Path video = file(videos, "flight-2026-11-25_10-00-00-MobileAlpha.mkv");
        Path link = file(logs, "link-20261125-100000.csv");
        own.track(track);
        own.video(video);
        own.linkLog(link);
        own.armed(T0 + 1000);
        own.end(FlightRecord.LOST_DRONE, T0 + 60_000);
        for (Path p : List.of(own.file(), track, file(tracks, "track-20261125-100000-MobileAlpha.notes.txt"), video,
                file(videos, "flight-2026-11-25_10-00-00-MobileAlpha-osd.mkv"), file(videos, "flight-2026-11-25_10-00-00-MobileAlpha.csv"),
                link, file(tracks, "last-position.txt"),
                // an old real flight of a phone once called MobileZulu - the demo drone's name, never DEMO's
                file(tracks, "track-20261101-080000-MobileZulu.gpx"), file(videos, "flight-2026-11-01_08-00-00-MobileZulu.mkv"))) {
            pilots.put(p, Files.readAllBytes(p));
        }
    }

    private void pilotsUntouched() throws IOException {
        for (Map.Entry<Path, byte[]> e : pilots.entrySet()) {
            assertTrue(Files.exists(e.getKey()), "the pilot's own stays: " + e.getKey().getFileName());
            assertArrayEquals(e.getValue(), Files.readAllBytes(e.getKey()), "unchanged: " + e.getKey().getFileName());
        }
    }

    /** A demo flight as MainWindow.connect saves it: its record names its files; a spectator's next track noted itself. */
    private List<Path> demoFlight(DemoSaves s, long at) throws IOException {
        FlightRecord r = FlightRecord.start(tracks, "MobileZulu", "127.0.0.11", "1.0.71", at);
        s.noteRecord(r);
        Path link = file(logs, "link-20261126-120000.csv");
        s.note(link);
        r.linkLog(link);
        Path track = file(tracks, "track-20261126-120000-MobileZulu.gpx");
        r.track(track);
        Path notes = file(tracks, "track-20261126-120000-MobileZulu.notes.txt"); // the debrief's bookmarks
        Path video = file(videos, "flight-2026-11-26_12-00-00-MobileZulu.mkv");
        r.video(video);
        Path osd = file(videos, "flight-2026-11-26_12-00-00-MobileZulu-osd.mkv");
        Path csv = file(videos, "flight-2026-11-26_12-00-00-MobileZulu.csv");
        Path watched = file(tracks, "track-20261126-121000-MobileYankee.gpx");
        s.note(watched);
        r.armed(at + 1000);
        r.end(FlightRecord.LINK_LOST, at + 30_000);
        return List.of(r.file(), link, track, notes, video, osd, csv, watched);
    }

    @Test
    void endDemoDeletesExactlyWhatDemoWroteAndNothingOfThePilots() throws Exception {
        pilotsFlight();
        LastKnown known = new LastKnown(null);
        known.place("MobileAlpha", 60.90, 11.40, T0);
        known.place("MobileZulu", 60.80, 11.30, T0 - 86_400_000L); // a real phone of that name, days ago
        LastKnown.Entry zuluBefore = known.get("MobileZulu"), alphaBefore = known.get("MobileAlpha");

        DemoSaves s = DemoSaves.begin(data, this::roots, known, log::add);
        assertTrue(DemoSaves.on());
        Path ledger = data.resolve(DemoSaves.LEDGER);
        assertTrue(Files.exists(ledger), "the ledger, while DEMO runs");

        // MainWindow.savesNothing: a made-up drone saves in DEMO; a real phone always did
        Names.Entry zulu = new Names.Entry("MobileZulu", Names.Kind.PHONE, "127.0.0.11", "VIRTUAL DRONE", "virtual fleet", "", T0, true);
        Names.Entry alpha = new Names.Entry("MobileAlpha", Names.Kind.PHONE, "100.64.0.7", "", "phone", "", T0, true);
        assertFalse(MainWindow.savesNothing(zulu), "DEMO's drone saves");
        assertFalse(MainWindow.savesNothing(alpha));
        assertTrue(DemoSaves.saves("MobileYankee"));
        long now = System.currentTimeMillis();
        known.place("MobileZulu", 60.95, 11.45, now);
        known.place("MobileYankee", 60.96, 11.46, now);
        known.mode("MobileYankee", "DEEP SLEEP", now);

        List<Path> demo = demoFlight(s, now);
        FlightRecord.flush();
        assertTrue(FlightRecord.readAll(tracks).stream().anyMatch(r -> r.drone().equals("MobileZulu") && r.wasArmed()),
                "PREVIOUS FLIGHTS has the demo flight meanwhile");
        assertTrue(s.written().containsAll(demo.stream().map(DemoSaves::normal).toList()), "every file of it noted");
        // (the ledger is held locked meanwhile - Windows lets nobody read it; the next test reads it after a kill)

        List<Path> written = s.end(log::add, null);
        assertFalse(DemoSaves.on(), "DEMO ended");
        for (Path p : demo) {
            assertFalse(Files.exists(p), "DEMO's goes: " + p.getFileName());
            assertTrue(written.contains(DemoSaves.normal(p)), "and is told: " + p.getFileName());
        }
        assertFalse(Files.exists(demo.get(0).resolveSibling(demo.get(0).getFileName() + ".open")), "its record's open mark");
        pilotsUntouched();
        assertFalse(Files.exists(ledger), "the ledger goes with them");
        assertTrue(log.stream().anyMatch(l -> l.startsWith("DEMO: its saved flights deleted")), String.join("\n", log));

        // LAST KNOWN: the demo drones' lines as before DEMO, the pilot's own untouched
        assertEquals(zuluBefore, known.get("MobileZulu"), "MobileZulu's line from before DEMO, back");
        assertNull(known.get("MobileYankee"), "a line DEMO brought: off");
        assertEquals(alphaBefore, known.get("MobileAlpha"));

        // after DEMO a made-up drone saves nothing again
        assertTrue(MainWindow.savesNothing(zulu));
    }

    @Test
    void aDemoTheAppNeverEndedIsTakenOffAtTheNextStart() throws Exception {
        pilotsFlight();
        DemoSaves s = DemoSaves.begin(data, this::roots, null, log::add);
        List<Path> demo = demoFlight(s, System.currentTimeMillis());
        s.abandon(); // the app killed: no END DEMO, the ledger left on disk
        Path ledger = data.resolve(DemoSaves.LEDGER);
        assertTrue(Files.exists(ledger));
        // a line naming a file outside DEMO's folders (written by hand, say): never deleted
        Path outside = file(dir.resolve("Documents"), "track-20261126-120000-MobileZulu.gpx");
        Files.writeString(ledger, "file\t" + outside.toAbsolutePath() + "\n", StandardCharsets.UTF_8, StandardOpenOption.APPEND);

        List<Path> left = DemoSaves.leftOvers(data, this::roots, log::add); // MainWindow.recoverFlights, at the start
        assertTrue(left.isEmpty(), "all went: " + left);
        for (Path p : demo) assertFalse(Files.exists(p), "DEMO's goes: " + p.getFileName());
        assertTrue(Files.exists(outside), "outside DEMO's folders: stays");
        pilotsUntouched();
        assertFalse(Files.exists(ledger));
        // so the start's recovery finds no demo flight to take for a real one lost armed (PossiblyFlying.recovered)
        assertTrue(FlightKeeper.recover(tracks).stream().noneMatch(r -> r.drone().equals("MobileZulu")));
    }

    @Test
    void aRunningDemosLedgerIsNotTakenOff() throws Exception {
        DemoSaves s = DemoSaves.begin(data, this::roots, null, log::add);
        Path track = file(tracks, "track-20261126-130000-MobileZulu.gpx");
        s.note(track);
        assertTrue(DemoSaves.leftOvers(data, this::roots, log::add).isEmpty());
        assertTrue(Files.exists(track), "its own DEMO runs: nothing taken");
        s.end(null, null);
        assertFalse(Files.exists(track));
    }

    @Test
    void aFileStillOpenAtTheEndIsTriedAgainLater() throws Exception {
        DemoSaves s = DemoSaves.begin(data, this::roots, null, log::add);
        Path video = file(videos, "flight-2026-11-26_14-00-00-MobileZulu.mkv");
        s.note(video);
        List<Runnable> later = new CopyOnWriteArrayList<>();
        try (java.nio.channels.FileChannel open = java.nio.channels.FileChannel.open(video, StandardOpenOption.WRITE)) {
            java.nio.channels.FileLock lock = open.lock(); // as a recording not closed yet holds it (Windows: no delete)
            s.end(log::add, later::add);
            lock.release();
        }
        if (Files.exists(video)) { // Windows: it was held - the second try takes it
            assertEquals(1, later.size(), "tried again later");
            assertTrue(Files.exists(data.resolve(DemoSaves.LEDGER)), "the ledger keeps it meanwhile");
            later.get(0).run();
        }
        assertFalse(Files.exists(video));
        assertFalse(Files.exists(data.resolve(DemoSaves.LEDGER)));
    }
}
