package de.droiddrone.pc.video;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * L15 (2026-11-26, SITL flights pressing the buttons): a STANAG 4609 stream the lab scene caught on this PC's loopback,
 * written to a file in its sandbox, read back with {@link TsReader} - its pictures, and of each KLV packet what
 * LabStanagScenario holds against ArduPilot: when (the packet's own time stamp, ST 0601 tag 2), the platform's name,
 * where the sensor is and how high (tags 10, 13 - 15). The tags are this package's; the scene's package can't read them.
 */
public final class StanagLabRead {
    private StanagLabRead() {
    }

    /** One KLV packet: its time (wall clock ms; -1 none), the platform's name, the sensor's place (NaN where it had none). */
    public record Place(long timeMs, String designation, double lat, double lon, double altM) {
        public boolean placed() {
            return !Double.isNaN(lat) && !Double.isNaN(lon);
        }
    }

    /** What the file held: the format, its video (H.264, pictures, how many decoded) and its KLV packets in order. */
    public record Stream(String format, boolean h264, boolean klvStream, int pictures, long decoded, boolean timesRise, List<Place> places) {
    }

    public static Stream read(Path ts) {
        TsReader r = TsReader.read(ts, 0, 0, 0);
        List<Place> places = new ArrayList<>();
        for (TsReader.Meta m : r.meta) {
            if (m.items() == null) continue; // a packet whose checksum failed
            byte[] time = m.items().get(Klv.TAG_TIME), alt = m.items().get(Klv.TAG_SENSOR_ALT);
            places.add(new Place(time == null ? -1 : Klv.be(time, false) / 1000, m.designation(), m.sensorLat(), m.sensorLon(),
                    alt == null ? Double.NaN : Klv.decodeAltitude(alt)));
        }
        return new Stream(r.format, r.h264, r.klvStream, r.pictures.size(), r.decoded(), r.timesRise(), places);
    }
}
