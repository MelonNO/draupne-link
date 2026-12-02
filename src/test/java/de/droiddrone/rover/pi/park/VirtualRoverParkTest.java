package de.droiddrone.rover.pi.park;

import de.droiddrone.rover.pi.health.CommandRunner;
import de.droiddrone.rover.pi.health.PiHealth;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static de.droiddrone.testing.Waits.waitFor;
import static org.junit.jupiter.api.Assertions.*;

/**
 * A virtual rover (DEMO, the tour) runs on the pilot's PC: it must never run a system command (no sudo, no vcgencmd)
 * nor ask a router. ParkJoin's virtual join gives its parts CommandRunner.NONE and no RouterWatch; the
 * overwatch's clip runs only the video's own ffmpeg.
 */
class VirtualRoverParkTest {
    @Test
    void noneRunsNothing() {
        CommandRunner.Result r = CommandRunner.NONE.run(List.of("sudo", "-n", "/usr/local/sbin/a-root-helper", "540"), 1000);
        assertFalse(r.ok());
        assertTrue(r.out().contains("virtual rover"), r.out());
    }

    @Test
    void theOverwatchsRunnerRunsOnlyTheVideosFfmpeg() {
        CommandRunner r = ParkJoin.onlyFfmpeg("C:/made-up/ffmpeg.exe");
        CommandRunner.Result sudo = r.run(List.of("sudo", "-n", "/usr/local/sbin/a-root-helper", "60"), 1000);
        assertFalse(sudo.ok());
        assertTrue(sudo.out().startsWith("not run"), sudo.out());
        CommandRunner.Result halt = r.run(List.of("halt"), 1000);
        assertTrue(halt.out().startsWith("not run"), halt.out());
    }

    @Test
    void aVirtualRoversHealthAsksNoProgram(@TempDir Path dir) {
        int[] ran = {0};
        CommandRunner counting = (c, ms) -> {
            ran[0]++;
            return CommandRunner.NONE.run(c, ms);
        };
        PiHealth h = new PiHealth(counting, dir.resolve("no-root"));
        h.readNow(dir);
        assertEquals(1, ran[0], "vcgencmd asked once, through the runner given");
        // the virtual join gives NONE: nothing runs (the runner is the only way out)
        assertFalse(CommandRunner.NONE.run(List.of("vcgencmd", "get_throttled"), 100).ok());
    }
}
