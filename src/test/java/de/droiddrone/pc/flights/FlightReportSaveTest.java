package de.droiddrone.pc.flights;

import de.droiddrone.pc.flights.FlightFiles.Pt;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25 (test day, AG-UI): REPORT as a pilot uses it after a fleet flight - one report per drone, saved with the
 * name the "Save report" dialog offers, into the one Exports folder.
 */
class FlightReportSaveTest {
    static final String T0 = "2026-11-08T14:05:00";

    @TempDir
    Path root;

    private static FlightLibrary.Flight flown(String drone, long startMs, long seconds) {
        return new FlightLibrary.Flight(startMs, startMs + seconds * 1000, drone, null, null, null, null, null, Double.NaN);
    }

    /**
     * A fleet's drones take off in the same minute, so their flights' reports were offered the same name - and the
     * second SAVE replaced the first drone's report without a word (the dialog asks nothing). The name offered is
     * one not taken yet in that folder, as EXPORT's folders are ("-2", "-3").
     */
    @Test
    void theSecondDronesReportOfTheSameMinuteDoesNotReplaceTheFirst() throws IOException {
        Path exports = Files.createDirectories(root.resolve("Exports"));
        long t0 = FlightFiles.at(T0);
        FlightLibrary.Flight alpha = flown("MobileAlpha", t0, 300), bravo = flown("MobileBravo", t0 + 20_000, 280);
        String first = FlightReport.fileName(alpha, exports);
        assertEquals("flight-2026-11-08_1405-report.html", first, "a free folder: the usual name");
        FlightReport.write(exports.resolve(first), FlightData.load(alpha), null, List.of(), null, null);

        String second = FlightReport.fileName(bravo, exports);
        assertNotEquals(first, second, "the name offered for the second drone's report is not the first one's");
        assertEquals("flight-2026-11-08_1405-2-report.html", second);
        FlightReport.write(exports.resolve(second), FlightData.load(bravo), null, List.of(), null, null);
        assertTrue(Files.readString(exports.resolve(first), StandardCharsets.UTF_8).contains("MobileAlpha"), "the first report is still the first drone's");
        assertTrue(Files.readString(exports.resolve(second), StandardCharsets.UTF_8).contains("MobileBravo"));
        assertEquals("flight-2026-11-08_1405-3-report.html", FlightReport.fileName(bravo, exports));
        assertEquals(first, FlightReport.fileName(alpha, root.resolve("not there yet")), "a folder not made yet: the usual name");
    }

    /**
     * SAVE onto a report that can't be replaced (read-only): REPORT says why (the dialog's "Report failed"), the
     * report there stays as it was, and nothing half-made is left beside it - a ".part" was.
     */
    @Test
    void aReportThatCannotReplaceTheOldOneLeavesNothingBeside() throws IOException {
        Path exports = Files.createDirectories(root.resolve("Exports"));
        FlightLibrary.Flight alpha = flown("MobileAlpha", FlightFiles.at(T0), 300);
        Path target = exports.resolve(FlightReport.fileName(alpha));
        Files.writeString(target, "the report kept");
        assertTrue(target.toFile().setReadOnly());
        try {
            assertThrows(IOException.class, () -> FlightReport.write(target, FlightData.load(alpha), null, List.of(), null, null));
            assertEquals("the report kept", Files.readString(target));
            try (var s = Files.list(exports)) {
                assertEquals(List.of(target), s.toList(), "nothing left beside it");
            }
        } finally {
            target.toFile().setWritable(true);
        }
    }

    /** A flight over an hour: its figures and the graphs' time axis say hours, the track's figures are there. */
    @Test
    void anHourLongFlightReadsInHours() throws IOException {
        Path tracks = Files.createDirectories(root.resolve("Tracks"));
        int seconds = 3723; // 1:02:03
        FlightFiles.gpx(tracks, T0, seconds + 1, s -> new Pt(59.91 + s * 0.00001, 10.73, 100 + s % 50, s > 2 && s < seconds - 2));
        List<FlightLibrary.Flight> flights = FlightLibrary.scan(tracks, Files.createDirectories(root.resolve("Videos")), Files.createDirectories(root.resolve("logs")));
        assertEquals(1, flights.size());
        FlightData d = FlightData.load(flights.get(0));
        FlightSummary s = FlightSummary.of(d);
        assertEquals("1:02:03", s.durationText());
        String html = FlightReport.html(d, s, List.of(), null, null);
        assertTrue(html.contains("<dt>DURATION</dt><dd>1:02:03</dd>"), "the figure");
        assertTrue(html.contains(">1:02:03</text>"), "the graphs' time axis ends at the flight's length");
        assertTrue(html.contains("<dt>MAX GPS ALT</dt><dd>149 M</dd>"), html.substring(0, Math.min(2000, html.length())));
        // 3720 s armed one metre-ish apart each second north: about 4.1 km
        assertTrue(html.matches("(?s).*<dt>DISTANCE</dt><dd>4\\.1\\d KM</dd>.*"), "the way flown while armed");
    }
}
