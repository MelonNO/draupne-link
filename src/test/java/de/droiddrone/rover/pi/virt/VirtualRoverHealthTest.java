package de.droiddrone.rover.pi.virt;

import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.rover.park.RoverHealth;
import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.PiPart;
import de.droiddrone.rover.pi.health.PiHealth;
import de.droiddrone.testing.Waits;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 7 night (the rover walk's log): a virtual rover - the walk's, DEMO's and the tour's - runs on the pilot's PC and
 * must not start a program there (the Pi's health asked vcgencmd every 5 s). Its health is made up instead: a healthy
 * Pi's figures, nothing read from this PC and nothing run, so its OSD health line says what a healthy rover's does.
 */
class VirtualRoverHealthTest {
    private VirtualRover rover;

    @AfterEach
    void down() {
        if (rover != null) rover.close();
    }

    private RoverParkWire.Health health() {
        RoverWire.State s = rover.state();
        return s == null ? null : RoverParkWire.Health.decode(s.extra(RoverParkWire.EXTRA_HEALTH));
    }

    @Test
    void aVirtualRoversHealthIsAHealthyPisMadeUpFigures() throws Exception {
        rover = VirtualRover.onLoopback(PcConfig.defaults().getKey(), "RoverYankee");
        Waits.waitFor(() -> health() != null, 10_000, "the health in the rover's state");
        RoverParkWire.Health h = health();
        assertEquals(0, h.throttled(), "throttling known, and nothing wrong (not \"not known\")");
        assertTrue(h.diskFreeMb() >= 8 * 1024, "a card with room: " + h.diskFreeMb() + " MB");
        assertTrue(h.memFreeMb() >= 1024, "memory free: " + h.memFreeMb() + " MB");
        assertTrue(h.loadPct() > 0 && h.loadPct() < 50, "a Pi with some work: " + h.loadPct() + " %");
        String line = RoverHealth.line(rover.state());
        assertTrue(line.startsWith("disk ") || line.contains(" · disk "), "the PC's health line: " + line);
        assertFalse(line.matches(".*\\b(PI|DISK) [A-Z0-9].*"), "no warning on the line: " + line);
    }

    @Test
    void itsUptimeGrowsAndNoPartReadsThisPcsSystem() throws Exception {
        rover = VirtualRover.onLoopback(PcConfig.defaults().getKey(), "RoverXray");
        Waits.waitFor(() -> health() != null, 10_000, "the health in the rover's state");
        for (PiPart p : rover.pi().parts()) {
            assertFalse(p instanceof PiHealth, "no part of a virtual rover reads this PC's system or runs vcgencmd: " + p.getClass().getSimpleName());
        }
        long first = health().uptimeS();
        Waits.waitFor(() -> health().uptimeS() > first, 8_000, "the made-up uptime to grow");
    }
}
