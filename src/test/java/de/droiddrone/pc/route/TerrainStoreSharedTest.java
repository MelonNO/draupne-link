package de.droiddrone.pc.route;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25 (test day, AG-UI): the offline terrain heights as the window uses them - the route window keeps one store
 * for as long as it is open, every DISPATCH plan makes a store of its own, both on the one folder.
 */
class TerrainStoreSharedTest {
    @TempDir
    Path dir;

    /**
     * The route window's store read a tile, DISPATCH's store then saved heights into it, and the route window's next
     * save wrote the tile back as it knew it: DISPATCH's heights were gone from the disk - looked up again online,
     * and offline the dispatch was refused.
     */
    @Test
    void aStoreThatReadATileEarlierDoesNotWipeWhatAnotherSavedSince() throws Exception {
        TerrainStore routeWindow = new TerrainStore(dir), dispatch = new TerrainStore(dir);
        double lat = 59.9100, lon = 10.7300;
        assertTrue(Double.isNaN(routeWindow.heightM(lat, lon)), "nothing there yet (the tile is read now)");
        dispatch.put(lat + 0.0010, lon, 120);
        dispatch.flush();
        routeWindow.put(lat + 0.0020, lon, 130);
        routeWindow.flush();
        TerrainStore later = new TerrainStore(dir);
        assertEquals(120, later.heightM(lat + 0.0010, lon), 0.05, "DISPATCH's height is still on the disk");
        assertEquals(130, later.heightM(lat + 0.0020, lon), 0.05, "and the route window's");
        assertEquals(List.of(), later.missing(List.of(new double[]{lat + 0.0010, lon}, new double[]{lat + 0.0020, lon})));
    }

    /** A save that failed (the folder not there to be made: a file in its place) is made by the next one. */
    @Test
    void heightsASaveCouldNotWriteGoWithTheNextSave() throws Exception {
        Path folder = dir.resolve("terrain");
        Files.writeString(folder, "not a folder"); // a file where the folder goes: the save fails
        TerrainStore s = new TerrainStore(folder);
        s.put(59.91, 10.73, 88);
        assertThrows(java.io.IOException.class, s::flush);
        Files.delete(folder);
        s.flush(); // nothing new put since: what failed is written now
        assertEquals(88, new TerrainStore(folder).heightM(59.91, 10.73), 0.05, "the height reached the disk");
    }
}
