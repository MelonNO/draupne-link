package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Q-6 (2026-11-25, the pilot): GUIDED POINT from the map checks the map's ground at the point - a height asked that is
 * under 15 m over it is asked about: "35 m over home is 5 m over the ground there - go higher?". The map's terrain may
 * be offline: then nothing is asked. Heights made up.
 */
class GuidedPointGroundTest {
    private final List<String> asked = new ArrayList<>();

    @Test
    void aPointLowOverTheGroundThereIsAskedAboutAndGoesHigher() {
        double h = GuidedPoint.groundChecked(35, 100, 130, q -> asked.add(q));
        assertEquals(List.of("35 m over home is 5 m over the ground there - go higher?"), asked);
        assertEquals(45, h, 1e-9, "15 m over the ground there: 130 + 15 - 100");
    }

    @Test
    void noSendsTheHeightAsked() {
        assertEquals(35, GuidedPoint.groundChecked(35, 100, 130, q -> !asked.add(q)), 1e-9);
        assertEquals(1, asked.size());
    }

    @Test
    void highEnoughIsNotAsked() {
        assertEquals(45, GuidedPoint.groundChecked(45, 100, 130, q -> asked.add(q)), 1e-9);
        assertEquals(60, GuidedPoint.groundChecked(60, 100, 100, q -> asked.add(q)), 1e-9);
        assertEquals(List.of(), asked);
    }

    @Test
    void underTheGroundThereSaysUnder() {
        GuidedPoint.groundChecked(20, 100, 130, q -> asked.add(q));
        assertEquals(List.of("20 m over home is 10 m under the ground there - go higher?"), asked);
    }

    /** The map offline (no ground known at the point), or the drone's home not known: nothing asked, sent as asked. */
    @Test
    void groundOrHomeNotKnownIsNotAsked() {
        assertEquals(35, GuidedPoint.groundChecked(35, 100, Double.NaN, q -> asked.add(q)), 1e-9);
        assertEquals(35, GuidedPoint.groundChecked(35, Double.NaN, 130, q -> asked.add(q)), 1e-9);
        assertEquals(List.of(), asked);
    }

    @Test
    void higherStaysInTheLimits() {
        assertEquals(GuidedPoint.MAX_HEIGHT_M, GuidedPoint.higher(0, 900), 1e-9);
        assertEquals(GuidedPoint.MIN_HEIGHT_M, GuidedPoint.higher(100, 90), 1e-9);
    }
}
