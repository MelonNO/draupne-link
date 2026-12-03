package de.droiddrone.rover.pi.health;

import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.park.ParkHost;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 7 night (the rover walk's log: "UNCAUGHT in thread roverPiSlow" six times, the test bench's fence refusing
 * vcgencmd): the Pi's health reading never lets a failing program out of its reading - a runner that throws (a missing
 * or forbidden program, a broken command) is "throttling not known", the program is not asked again, and the Pi's slow
 * thread goes on. The real runner itself returns a failure for a command it cannot start instead of throwing.
 */
class PiHealthNeverThrowsTest {
    @Test
    void aRunnerThatThrowsIsNotKnownAndNotAskedAgain(@TempDir Path dir) {
        int[] asked = {0};
        PiHealth h = new PiHealth((cmd, ms) -> {
            asked[0]++;
            throw new SecurityException("refused: program " + cmd.get(0));
        }, dir.resolve("no-root"));
        RoverParkWire.Health r = assertDoesNotThrow(() -> h.readNow(dir));
        assertEquals(RoverParkWire.Health.THROTTLED_UNKNOWN, r.throttled());
        assertFalse(r.underVoltageNow());
        assertDoesNotThrow(() -> h.readNow(dir));
        assertEquals(1, asked[0], "a program that cannot be run is not asked again every 5 s");
    }

    @Test
    void theSlowThreadsReadingNeverThrowsAndTheStateStillGetsTheRest(@TempDir Path dir) {
        PiHealth h = new PiHealth((cmd, ms) -> {
            throw new IllegalStateException("broken");
        }, dir.resolve("no-root"));
        ParkHost host = new ParkHost(dir); // its slow work runs at once, on this thread
        h.start(host);
        assertDoesNotThrow(() -> h.tick(10_000));
        RoverWire.State s = new RoverWire.State();
        h.fill(s, 10_000);
        RoverParkWire.Health got = RoverParkWire.Health.decode(s.extra(RoverParkWire.EXTRA_HEALTH));
        assertNotNull(got, "the reading came all the same");
        assertEquals(RoverParkWire.Health.THROTTLED_UNKNOWN, got.throttled());
        assertTrue(got.diskFreeMb() > 0, "the disk is still read");
    }

    @Test
    void theSystemRunnerSaysACommandItCannotStartInsteadOfThrowing() {
        CommandRunner.Result r = assertDoesNotThrow(() -> CommandRunner.SYSTEM.run(List.of(), 100));
        assertFalse(r.ok());
        assertTrue(r.out().startsWith("did not start"), r.out());
    }
}
