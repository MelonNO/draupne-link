package de.droiddrone.pc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Rover work (2026-12-01): a rover's Pi says "2.3.0-pc.N-rover.M" - N gates the packets as a phone's, M is its own. */
class FcTelemetryRoverTest {
    @Test
    void thePcBuildReadsThroughTheRoverSuffix() {
        assertEquals(66, FcTelemetry.pcBuild("2.3.0-pc.66-rover.1"));
        assertEquals(1, FcTelemetry.roverBuild("2.3.0-pc.66-rover.1"));
        assertEquals(12, FcTelemetry.roverBuild("2.3.0-pc.70-rover.12"));
        assertEquals(65, FcTelemetry.pcBuild("2.3.0-pc.65-fleet"), "a phone's, as before");
        assertEquals(-1, FcTelemetry.roverBuild("2.3.0-pc.65-fleet"), "a phone's: no rover number");
        assertEquals(-1, FcTelemetry.roverBuild("2.3.0-pc.65-rover."), "no digits");
        assertEquals(-1, FcTelemetry.roverBuild(null));
    }

    @Test
    void aFreshTelemetryKnowsNoRover() {
        FcTelemetry t = new FcTelemetry();
        assertEquals(-1, t.getRoverBuild());
        assertFalse(t.isRoverApp());
    }
}
