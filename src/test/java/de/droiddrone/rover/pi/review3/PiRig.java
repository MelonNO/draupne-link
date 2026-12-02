package de.droiddrone.rover.pi.review3;

import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.pi.RoverLock;
import de.droiddrone.rover.pi.RoverPi;
import de.droiddrone.testing.Waits;

import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Review 3: the real Pi program on a {@link MiniPixhawk}, unlocked, no outputs part, a position, the self-driving speed on
 * the Pixhawk, and a rover-aware pilot ({@link ReviewPc}) whose centred frames flow 50 a second while {@link #sending}.
 */
final class PiRig implements AutoCloseable {
    final MiniPixhawk fc = new MiniPixhawk();
    RoverPi pi;
    ReviewPc pc;
    volatile boolean sending;
    volatile int steer = 1500, throttle = 1500, arm = 1000;
    private Thread radio;

    static long now() {
        return System.nanoTime() / 1_000_000L;
    }

    /** @param waitS the link-loss wait kept in the state folder (RoverDriveWire.SET_LINKLOSS_WAIT), or -1: none kept (off) */
    PiRig up(Path state, int waitS) throws Exception {
        Files.writeString(state.resolve(RoverLock.FILE), "unlocked");
        if (waitS >= 0) Files.writeString(state.resolve("rover-linkloss-wait"), String.valueOf(waitS)); // RoverDrive.WAIT_FILE
        RoverPi.Options o = new RoverPi.Options();
        o.bind = InetAddress.getLoopbackAddress();
        o.allowAnyNetwork = true;
        o.port = 0;
        o.key = "k";
        o.stateDir = state;
        o.outputs = null;
        pi = new RoverPi(o, fc).start();
        Waits.waitFor(() -> pi.fcLink().alive() && pi.sticks().mapKnown() && pi.positionOk() && pi.speedOnPixhawk(), 8000,
                "the Pixhawk, its map, a position, the self-driving speed");
        pc = ReviewPc.pilotOf(pi);
        sending = true;
        radio = new Thread(() -> {
            while (true) {
                try {
                    if (sending) pc.sticks(steer, 1500, 1500, throttle, arm, 1500, 1500, 1500);
                    Thread.sleep(20);
                } catch (Exception e) {
                    return;
                }
            }
        }, "review3Radio");
        radio.setDaemon(true);
        radio.start();
        return this;
    }

    /** The Pixhawk armed in this mode (as if armed before), the Pi seeing it. */
    void armedIn(int mode) throws Exception {
        fc.mode = mode;
        fc.armed = true;
        fc.heartbeat();
        Waits.waitFor(() -> pi.fcLink().armed() && pi.fcLink().mode() == mode, 3000, "armed in " + RoverRules.modeName(mode));
    }

    int phase() {
        return pi.driveState(now()).phase;
    }

    @Override
    public void close() {
        if (radio != null) radio.interrupt();
        if (pc != null) pc.close();
        if (pi != null) pi.close();
        fc.close();
    }
}
