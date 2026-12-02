package de.droiddrone.pc.gui;

import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** The rover's camera gone mid-session: "No camera stream" over a frozen last picture, 5 s after the flag went. */
class RoverCameraGoneTest {
    static RoverWire.State state(boolean camera) {
        RoverWire.State s = new RoverWire.State();
        if (camera) s.flags |= RoverWire.FLAG_CAMERA;
        return s;
    }

    @Test
    void fiveSecondsWithoutTheFlagClearTheFrozenPictureOnce() {
        RoverCameraGone g = new RoverCameraGone();
        AtomicInteger clears = new AtomicInteger();
        assertFalse(g.look(state(true), 0, clears::incrementAndGet), "streaming");
        assertFalse(g.look(state(false), 1000, clears::incrementAndGet), "the flag just went");
        assertFalse(g.look(state(false), 6000, clears::incrementAndGet), "5 s exactly: not yet");
        assertEquals(0, clears.get());
        assertTrue(g.look(state(false), 6001, clears::incrementAndGet), "past 5 s: gone");
        assertEquals(1, clears.get(), "the picture cleared");
        assertTrue(g.look(state(false), 9000, clears::incrementAndGet));
        assertEquals(1, clears.get(), "once per loss: a picture that comes meanwhile is shown");
    }

    @Test
    void theFlagBackEndsTheLossAndANewLossCountsAgain() {
        RoverCameraGone g = new RoverCameraGone();
        AtomicInteger clears = new AtomicInteger();
        g.look(state(false), 0, clears::incrementAndGet);
        assertTrue(g.look(state(false), 5001, clears::incrementAndGet));
        assertFalse(g.look(state(true), 5200, clears::incrementAndGet), "the camera is back");
        assertFalse(g.look(state(false), 6000, clears::incrementAndGet), "a new loss starts its own 5 s");
        assertFalse(g.look(state(false), 11000, clears::incrementAndGet));
        assertTrue(g.look(state(false), 11001, clears::incrementAndGet));
        assertEquals(2, clears.get());
    }

    @Test
    void noStateYetIsNeverGone() {
        RoverCameraGone g = new RoverCameraGone();
        assertFalse(g.look(null, 0, null));
        assertFalse(g.look(null, 60_000, null));
    }

    @Test
    void theSameFiveSecondsAsTheStartText() {
        assertEquals(MainWindow.ROVER_NO_CAMERA_MS, RoverCameraGone.MS);
    }
}
