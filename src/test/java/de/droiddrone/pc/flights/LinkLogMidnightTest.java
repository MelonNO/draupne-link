package de.droiddrone.pc.flights;

import de.droiddrone.pc.flights.FlightFiles.Link;
import de.droiddrone.pc.flights.FlightFiles.Pt;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static de.droiddrone.pc.flights.FlightFiles.at;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25 (test day, AG-UI): a connection made in the first minute after midnight. Its link log's rows were put on
 * the next day ("one minute before the start" wrapped round to 23:59): the flight's LINK LOSSES, FAILSAFES and the
 * report's PING graph had nothing, and a flight of only a link log lasted a day.
 */
class LinkLogMidnightTest {
    @TempDir
    Path root;

    @Test
    void aRowOfALogBegunJustAfterMidnightIsOnThatDay() {
        long start = at("2026-11-09T00:00:30");
        assertEquals(at("2026-11-09T00:05:00"), FlightLibrary.timeOnDay(start, "00:05:00.000"));
        assertEquals(at("2026-11-09T00:00:31"), FlightLibrary.timeOnDay(start, "00:00:31.000"));
        assertEquals(at("2026-11-09T00:00:00"), FlightLibrary.timeOnDay(start, "00:00:00.000"), "a moment before its name's second");
        assertEquals(at("2026-11-09T23:59:00"), FlightLibrary.timeOnDay(start, "23:59:00.000"), "the same day's evening");
        // as before: a log begun before midnight runs on into the next day
        assertEquals(at("2026-11-09T00:00:05"), FlightLibrary.timeOnDay(at("2026-11-08T23:59:50"), "00:00:05.000"));
        assertEquals(at("2026-11-08T23:59:45"), FlightLibrary.timeOnDay(at("2026-11-08T23:59:50"), "23:59:45.000"));
    }

    @Test
    void aFlightBegunJustAfterMidnightHasItsLinkFigures() throws IOException {
        Path tracks = Files.createDirectories(root.resolve("Tracks")), videos = Files.createDirectories(root.resolve("Videos")),
                logs = Files.createDirectories(root.resolve("logs"));
        FlightFiles.gpx(tracks, "2026-11-09T00:00:40", 60, s -> new Pt(59.91 + s * 0.0001, 10.73, 100, s > 2 && s < 57));
        // up all the way but for one second at second 30 of the flight (row 400 = 40 s after the log's start)
        FlightFiles.linkLog(logs, "2026-11-09T00:00:30", 75, List.of("Connecting to MobileAlpha (192.0.2.7:8888)"),
                i -> i >= 400 && i < 410 ? Link.down() : Link.ready(i == 300 ? 250 : 40));
        List<FlightLibrary.Flight> flights = FlightLibrary.scan(tracks, videos, logs);
        assertEquals(1, flights.size(), "one flight: " + flights);
        FlightData d = FlightData.load(flights.get(0));
        assertNotNull(d.flight.linkLog(), "the link log is the flight's");
        FlightSummary s = FlightSummary.of(d);
        assertEquals("1", s.linkLossesText(), "the loss in the air");
        assertEquals("250 MS", s.worstPingText());
        String html = FlightReport.html(d, s, List.of(), null, null);
        assertTrue(html.contains("RED: LINK DOWN"), "the report's ping graph shows the loss");
        assertTrue(flights.get(0).durationMs() < 120_000, "a minute's flight: " + flights.get(0).durationMs());
    }
}
