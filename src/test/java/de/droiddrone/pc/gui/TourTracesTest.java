package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TourTracesTest {
    @Test
    void theTourIsTakenOffAndThePilotsOwnStays(@TempDir Path dir) throws Exception {
        Path videos = Files.createDirectories(dir.resolve("Videos"));
        Path clips = Files.createDirectories(dir.resolve("Overwatch"));
        Path tracks = Files.createDirectories(dir.resolve("Tracks"));
        Path lastPosition = tracks.resolve("last-position.txt");
        Files.writeString(lastPosition, "the pilot's last flight");
        Path ownVideo = Files.writeString(videos.resolve("flight-own.mkv"), "own");
        Path ownClip = Files.writeString(Files.createDirectories(clips.resolve("MobileAlpha")).resolve("own.mp4"), "own");
        // the pilot's own virtual fleet once had a MobileZulu: its old clip stays
        Path oldZulu = Files.createDirectories(clips.resolve("MobileZulu")).resolve("old.mp4");
        Files.writeString(oldZulu, "old");
        Files.setAttribute(oldZulu, "creationTime", java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - 3_600_000));
        Files.setAttribute(ownVideo, "creationTime", java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - 3_600_000));

        Map<String, String> settings = new HashMap<>();
        settings.put(de.droiddrone.pc.Names.PHONE_NAME_KEY, "MobileAlpha");
        settings.put("ip", "100.64.0.1");
        settings.put("audio.muted.MobileZulu", "false");
        settings.put("osd.layout", "mine");
        TourTraces t = new TourTraces(List.of("MobileZulu", "MobileYankee"), System.currentTimeMillis(), settings, lastPosition);

        assertTrue(t.isTour("mobilezulu"));
        assertFalse(t.isTour("MobileAlpha"));
        // the tour's flight: connected to Zulu, its files made
        t.connected(System.currentTimeMillis());
        Path log = Files.writeString(dir.resolve("link-tour.csv"), "x");
        t.note(log);
        Path tourVideo = Files.writeString(videos.resolve("flight-tour.mkv"), "tour");
        t.note(tourVideo); // as the recording's file listener does, by its exact path
        Path ownDuringTour = Files.writeString(videos.resolve("flight-own-same-time.mkv"), "own, not noted");
        Path tourClip = Files.writeString(clips.resolve("MobileZulu").resolve("event.mp4"), "tour");
        Files.writeString(lastPosition, "the tour's flight");
        Path track = Files.writeString(tracks.resolve("track-tour.gpx"), "tour");
        t.note(track);
        t.disconnected(System.currentTimeMillis());

        Map<String, String> now = new HashMap<>(settings);
        now.put(de.droiddrone.pc.Names.PHONE_NAME_KEY, "MobileZulu");
        now.put("ip", "127.0.0.11");
        now.put("audio.muted.MobileZulu", "true");
        now.put("names.MobileYankee", "virtual entry");
        now.put("osd.layout", "changed meanwhile by the pilot");
        Map<String, String> restore = t.settingsToRestore(now);
        assertEquals("MobileAlpha", restore.get(de.droiddrone.pc.Names.PHONE_NAME_KEY));
        assertEquals("100.64.0.1", restore.get("ip"));
        assertEquals("false", restore.get("audio.muted.MobileZulu"));
        assertEquals("", restore.get("names.MobileYankee"), "a key that came with the tour is taken off");
        assertFalse(restore.containsKey("osd.layout"), "the pilot's own settings are not touched");

        List<Path> gone = t.filesToDelete(videos, clips, System.currentTimeMillis());
        assertTrue(gone.containsAll(List.of(log, track, tourVideo, tourClip)), gone.toString());
        assertFalse(gone.contains(ownVideo));
        assertFalse(gone.contains(ownDuringTour), "only noted recordings go, never one by its time alone");
        assertFalse(gone.contains(ownClip));
        assertFalse(gone.contains(oldZulu), "a clip from before the tour stays");

        t.restoreLastPosition();
        assertEquals("the pilot's last flight", Files.readString(lastPosition));
    }

    @Test
    void withoutATourFlightNothingIsTakenFromVideosOrLastPosition(@TempDir Path dir) throws Exception {
        Path videos = Files.createDirectories(dir.resolve("Videos"));
        Path lastPosition = dir.resolve("last-position.txt");
        TourTraces t = new TourTraces(List.of("MobileZulu"), System.currentTimeMillis(), Map.of(), lastPosition);
        Path recent = Files.writeString(videos.resolve("flight-own-now.mkv"), "own, made during the tour");
        Files.writeString(lastPosition, "written by the pilot's own flight during the tour");
        assertTrue(t.filesToDelete(videos, null, System.currentTimeMillis()).isEmpty());
        assertTrue(Files.exists(recent));
        t.restoreLastPosition();
        assertTrue(Files.exists(lastPosition), "not the tour's: no tour flight happened");
    }

    @Test
    void theFilesGoAndOneThatWontIsToldWhileTheRestGoOn(@TempDir Path dir) throws Exception {
        Path a = Files.writeString(dir.resolve("a.mkv"), "a");
        Path b = Files.writeString(dir.resolve("b.mkv"), "b");
        Path full = Files.createDirectories(dir.resolve("full"));
        Files.writeString(full.resolve("inside"), "x"); // a folder with something in it can't be deleted
        List<Path> failed = new java.util.ArrayList<>();
        int deleted = TourTraces.delete(List.of(a, full, dir.resolve("gone.mkv"), b), (f, e) -> failed.add(f));
        assertEquals(2, deleted, "a missing file isn't counted");
        assertEquals(List.of(full), failed);
        assertFalse(Files.exists(a));
        assertFalse(Files.exists(b));
    }

    /**
     * 2026-11-27 Q-99 demo (the DEMO bench scene, demo-2323): a demo drone's overwatch clip still being written at End demo
     * (held open, as the hub's writer holds it: no deleting while open) is looked for again and goes once closed - and
     * the .properties written as it closes goes with it. The pilot's own clips stay.
     */
    @Test
    void aClipStillOpenAtTheCleanUpGoesOnceClosed(@TempDir Path dir) throws Exception {
        Path clips = Files.createDirectories(dir.resolve("Overwatch"));
        Path own = Files.writeString(Files.createDirectories(clips.resolve("MobileAlpha")).resolve("own.mp4"), "own");
        TourTraces t = new TourTraces(List.of("MobileWhiskey"), System.currentTimeMillis(), new HashMap<>(), null);
        Path folder = Files.createDirectories(clips.resolve("MobileWhiskey"));
        Path preview = Files.writeString(folder.resolve("20261126-232646-preview.mkv"), "clip");
        java.nio.channels.FileChannel open = java.nio.channels.FileChannel.open(preview, java.nio.file.StandardOpenOption.WRITE,
                com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE);
        List<Path> failed = new java.util.ArrayList<>();
        TourTraces.delete(t.filesToDelete(null, clips, System.currentTimeMillis()), (f, e) -> failed.add(f));
        assertEquals(List.of(preview), failed, "open: it won't go now");
        Thread closer = new Thread(() -> {
            try {
                Thread.sleep(150);
                open.close(); // the hub closes it a moment later
                Files.writeString(folder.resolve("20261126-232646.properties"), "id=1"); // and writes its index
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        closer.start();
        List<Path> left = t.deleteAgain(null, clips, 50, 400, 200);
        closer.join();
        assertEquals(List.of(), left, "nothing of it left");
        assertFalse(Files.exists(preview));
        assertFalse(Files.exists(folder.resolve("20261126-232646.properties")), "nor its .properties");
        assertTrue(Files.exists(own), "the pilot's own clip stays");
    }

    /**
     * The tour's six drones of the PILOT and OBSERVER steps first, the finale's later (2026-11-09): one tour, one
     * clean-up - the later drones' settings go back to how they were when the tour began.
     */
    @Test
    void dronesAddedLaterAreCleanedUpAsTheFirst() {
        Map<String, String> start = new HashMap<>();
        start.put("audio.muted.MobileWhiskey", "false"); // the pilot's own setting from long ago
        TourTraces t = new TourTraces(List.of("MobileZulu"), System.currentTimeMillis(), start, null);
        assertFalse(t.isTour("MobileWhiskey"));
        t.addDrones(List.of("MobileZulu", "MobileWhiskey"));
        assertTrue(t.isTour("mobilewhiskey"));
        assertEquals(List.of("MobileZulu", "MobileWhiskey"), t.names(), "Zulu once");
        Map<String, String> now = new HashMap<>(start);
        now.put("audio.muted.MobileWhiskey", "true");
        now.put("observe.volume.MobileWhiskey", "40");
        Map<String, String> restore = t.settingsToRestore(now);
        assertEquals("false", restore.get("audio.muted.MobileWhiskey"), "as when the tour began");
        assertEquals("", restore.get("observe.volume.MobileWhiskey"), "made by the tour: taken off");
    }
}
