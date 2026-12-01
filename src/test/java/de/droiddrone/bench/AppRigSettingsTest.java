package de.droiddrone.bench;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-26 (lab-0200's STANAG scene: "the settings file has both loopback addresses: 127.0.0.1\:62204, ..."): the
 * scenes read the app's settings file as the app means it - java.util.Properties' escapes decoded (the app writes them,
 * PcConfig.escape), in the file's order. Made-up values.
 */
class AppRigSettingsTest {
    @Test
    void theSettingsAreReadAsTheAppMeansThem() {
        Map<String, String> s = AppRig.readSettings(List.of(
                "# DRAUPNE Link settings",
                "pcName=PCAlpha",
                "stanag.target=127.0.0.1\\:62204",
                "stanag.to.MobileAlpha=127.0.0.1\\:62203",
                "map.keptFlights=MobileAlpha 02\\:03>C\\:\\\\Users\\\\Pilot\\\\track.gpx",
                "drone.name\\=odd=x\\#1",
                "stanag.missionId="));
        assertEquals(List.of("pcName", "stanag.target", "stanag.to.MobileAlpha", "map.keptFlights", "drone.name=odd", "stanag.missionId"),
                List.copyOf(s.keySet()), "the file's order");
        assertEquals("127.0.0.1:62204", s.get("stanag.target"));
        assertEquals("127.0.0.1:62203", s.get("stanag.to.MobileAlpha"));
        assertEquals("MobileAlpha 02:03>C:\\Users\\Pilot\\track.gpx", s.get("map.keptFlights"));
        assertEquals("x#1", s.get("drone.name=odd"));
        assertEquals("", s.get("stanag.missionId"));
    }
}
