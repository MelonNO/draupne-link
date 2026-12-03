package de.droiddrone.rover.pi.health;

import de.droiddrone.rover.RoverLanWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.PiPart;

import java.nio.file.Path;

/**
 * Round 8: the setup's check of the rover's router, from the Pi (it sits on the router's network). Work in progress.
 */
public final class LanCheck implements PiPart {
    /** Opens a TCP connection (and closes it): true when it was taken. */
    public interface Tcp {
        boolean open(String host, int port, int timeoutMs);
    }

    LanCheck(CommandRunner runner, Path root, Tcp tcp, String cameraUrl, String pixhawkIp) {
    }

    public static LanCheck virtual() {
        return new LanCheck(CommandRunner.NONE, null, (h, p, ms) -> false, null, null);
    }

    public RoverLanWire.Lan checkNow() {
        return new RoverLanWire.Lan(0, 0, 0, 0, 0, 0, 0, 0, 0, "");
    }

    @Override
    public int set(int item, int value, long nowMs) {
        return NOT_MINE;
    }

    @Override
    public void fill(RoverWire.State state, long nowMs) {
    }
}
