package de.droiddrone.pc.gui;

import de.droiddrone.pc.FcTelemetry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-12-01 (F-175): the Route window plans a drone in the air from its own height - its home's ground on the map and
 * its height over home - and plans again before UPLOAD or GO when it has come lower since (its first leg was checked
 * from where it was), or when that height wasn't known at the plan and is now.
 */
class RouteWindowHeightTest {
    @Test
    void theDronesHeightIsItsHomesGroundAndItsHeightOverHome() {
        assertEquals(125.0, RouteWindow.startAmsl(100, new FcTelemetry.Altitude(25, 0)), 1e-9);
        assertTrue(Double.isNaN(RouteWindow.startAmsl(Double.NaN, new FcTelemetry.Altitude(25, 0))), "its home's ground not looked up");
        assertTrue(Double.isNaN(RouteWindow.startAmsl(100, null)), "no height yet");
    }

    @Test
    void lowerThanPlannedOrNotKnownThenIsPlannedAgain() {
        assertTrue(RouteWindow.heightFits(125, 125));
        assertTrue(RouteWindow.heightFits(125, 160), "higher: clear of the way planned");
        assertTrue(RouteWindow.heightFits(125, 125 - RouteWindow.REPLAN_LOWER_M + 1), "the baro's drift");
        assertFalse(RouteWindow.heightFits(125, 125 - RouteWindow.REPLAN_LOWER_M - 1), "come lower: planned again");
        assertFalse(RouteWindow.heightFits(Double.NaN, 125), "planned not knowing it, known now: planned again");
        assertTrue(RouteWindow.heightFits(125, Double.NaN), "not known now: as before (UPLOAD looks the home's ground up)");
        assertTrue(RouteWindow.heightFits(Double.NaN, Double.NaN));
    }
}
