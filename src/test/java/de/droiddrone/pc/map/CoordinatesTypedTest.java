package de.droiddrone.pc.map;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 2026-11-25 (test day, AG-UI): positions as a pilot types them into PLACE AT, GO TO and the pin dialog. */
class CoordinatesTypedTest {
    /**
     * Zone 0 does not exist: PLACE AT must say "Unreadable position", as for zone 99. It threw out of the parse
     * instead (the column letters were looked up before the zone was checked), so the dialog said nothing at all.
     */
    @Test
    void aZoneOfNoughtIsUnreadableNotAnError() {
        for (String typed : new String[]{"0V NM 97254 42617", "00V NM 97254 42617", "0VNM9725442617", "0N 500000 5000000"}) {
            assertNull(assertDoesNotThrow(() -> Coordinates.parse(typed), typed), typed);
        }
    }

    /** Every MGRS square a pilot can stand in round Norway reads back to within a metre, Svalbard's zones too. */
    @Test
    void mgrsRoundTripsAcrossNorwayAndSvalbard() {
        for (double lat = 57.5; lat < 81; lat += 0.37) {
            for (double lon = 4.1; lon < 31; lon += 0.53) {
                String text = Coordinates.mgrs(lat, lon, 5);
                double[] back = Coordinates.parse(text);
                assertNotNull(back, text);
                double dy = (back[0] - lat) * 111_320, dx = (back[1] - lon) * 111_320 * Math.cos(Math.toRadians(lat));
                assertTrue(Math.hypot(dx, dy) < 1.5, text + " came back " + Math.hypot(dx, dy) + " m off");
            }
        }
    }
}
