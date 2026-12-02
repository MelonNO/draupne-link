package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.rover.pi.video.PiVideo;
import de.droiddrone.rover.pi.video.VideoPart;

import java.net.InetAddress;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The options a virtual rover needs (builder K): an external camera's PiVideo handed in and joined once, no router part,
 * no part that runs system commands; the gimbal and the video given out. The defaults stay as before.
 */
class RoverPiOptionsTest {
    @TempDir
    Path state;
    private RoverPi pi;
    private FakeArduRover rover;

    @AfterEach
    void down() {
        if (pi != null) pi.close();
        if (rover != null) rover.close();
    }

    private RoverPi.Options options() {
        RoverPi.Options o = new RoverPi.Options();
        o.bind = InetAddress.getLoopbackAddress();
        o.allowAnyNetwork = true;
        o.port = 0;
        o.key = "k";
        o.stateDir = state;
        o.outputs = null;
        return o;
    }

    private long count(Class<?> c) {
        return pi.parts().stream().filter(c::isInstance).count();
    }

    @Test
    void aVirtualRoversCameraOnceNoRouterNoSystemCommands() throws Exception {
        rover = new FakeArduRover();
        RoverPi.Options o = options();
        AtomicInteger made = new AtomicInteger();
        PiVideo[] mine = new PiVideo[1];
        o.externalVideo = out -> {
            made.incrementAndGet();
            return mine[0] = PiVideo.external(out, null);
        };
        o.router = false;
        o.systemCommands = false;
        pi = new RoverPi(o, rover);
        assertEquals(1, made.get());
        assertSame(mine[0], pi.video());
        assertNotNull(pi.gimbal());
        assertEquals(1, count(VideoPart.class), "the video joined once");
        assertEquals(0, count(de.droiddrone.rover.pi.health.RouterWatch.class), "no router part");
        assertEquals(0, count(de.droiddrone.rover.pi.health.PiHealth.class), "no system commands: no health part");
        assertEquals(0, count(de.droiddrone.rover.pi.park.ParkPart.class), "no system commands: no park part (the sleep's halt)");
    }

    @Test
    void theDefaultsAsBefore() throws Exception {
        rover = new FakeArduRover();
        pi = new RoverPi(options(), rover);
        assertNull(pi.video(), "no camera");
        assertEquals(1, count(de.droiddrone.rover.pi.health.RouterWatch.class));
        assertEquals(1, count(de.droiddrone.rover.pi.health.PiHealth.class));
        assertEquals(0, count(VideoPart.class));
    }
}
