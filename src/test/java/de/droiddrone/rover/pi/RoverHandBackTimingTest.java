package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.common.FcCommand;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.testing.Waits;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Round 4, builder I's simulator run: after the driver's cancel of a self-driving action the first mode seen was
 * already MANUAL - the driver's centred frames had flowed long before, and the heartbeat showed HOLD only about 1 s
 * after the cancel, when the 1 s guard had run out. The 0.5 s of fresh centred frames counts from the moment the
 * heartbeat shows HOLD, and a HOLD that comes from the driver's cancel (any path) is shown for at least 1 s.
 */
class RoverHandBackTimingTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    @TempDir
    Path state;
    private FakeArduRover rover;
    private MissionFakeWire wire;
    private RoverPi pi;
    private RawPc pc;
    private Thread radio;

    private void up() throws Exception {
        Files.writeString(state.resolve(RoverLock.FILE), "unlocked");
        Files.writeString(state.resolve(RoverPi.LIMIT_FILE), "100");
        rover = new FakeArduRover();
        rover.groundspeed = 0;
        rover.mode = RoverRules.MODE_HOLD;
        rover.armed = true;
        wire = new MissionFakeWire(rover);
        rover.params.put("RC2_DZ", 30f);
        wire.gps = true;
        RoverPi.Options o = new RoverPi.Options();
        o.bind = LOOP;
        o.allowAnyNetwork = true;
        o.port = 0;
        o.key = "k";
        o.stateDir = state;
        o.outputs = null;
        pi = new RoverPi(o, wire).start();
        Waits.waitFor(() -> pi.fcLink().alive() && pi.sticks().mapKnown(), 5000, "the Pixhawk and its map");
        pc = new RawPc(new InetSocketAddress(LOOP, pi.link().localPort()), LOOP, "k");
        long end = FcLink.now() + 5000;
        while (!pi.link().roverAware() && FcLink.now() < end) {
            if (!pi.link().inSession()) pc.connect();
            Thread.sleep(60);
            pc.hello(RoverWire.VERSION);
            Thread.sleep(60);
        }
        radio = new Thread(() -> {
            while (true) {
                try {
                    pc.sticks(1500, 1500, 1500, 1500, 1000, 1500, 1500, 1500); // centred all along
                    Thread.sleep(20);
                } catch (Exception e) {
                    return;
                }
            }
        });
        radio.setDaemon(true);
        radio.start();
        rover.heartbeat();
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_MANUAL, 3000, "MANUAL, centred");
        rover.mode = RoverRules.MODE_GUIDED; // driving itself (asked as GUIDED)
        pi.askedSelf(RoverRules.MODE_GUIDED);
        rover.heartbeat();
        Waits.waitFor(() -> pi.fcLink().mode() == RoverRules.MODE_GUIDED, 2000, "GUIDED");
        Thread.sleep(1500); // the centred frames long before
    }

    @AfterEach
    void down() {
        if (radio != null) radio.interrupt();
        if (pc != null) pc.close();
        if (pi != null) pi.close();
        if (wire != null) wire.close();
    }

    private long asks(int m) {
        return rover.commands(176).stream().filter(c -> Math.round(c.param2) == m).count();
    }

    /** HOLD shown by the heartbeat now; how long until MANUAL is asked. */
    private long holdShownThenManualMs() throws Exception {
        long manual = asks(RoverRules.MODE_MANUAL);
        rover.mode = RoverRules.MODE_HOLD;
        rover.heartbeat();
        long shown = FcLink.now();
        Waits.waitFor(() -> asks(RoverRules.MODE_MANUAL) > manual, 4000, "MANUAL asked");
        return FcLink.now() - shown;
    }

    private void cancelShownLate(byte[] cancel) throws Exception {
        up();
        rover.refusedModes.add(RoverRules.MODE_HOLD); // the HOLD shows late: the heartbeat ~0.9 s after the cancel
        long t0 = FcLink.now();
        pc.raw(cancel);
        pc.raw(cancel);
        while (FcLink.now() - t0 < 900) Thread.sleep(10);
        rover.refusedModes.clear();
        long ms = holdShownThenManualMs();
        assertTrue(ms >= 950, "a cancel's HOLD shown at least 1 s: MANUAL asked " + ms + " ms after HOLD showed");
    }

    @Test
    void theSelfDrivingStopsHoldShownLateIsShownASecond() throws Exception {
        cancelShownLate(FcCommand.mode(RoverRules.MODE_HOLD)); // LinkAutoPort.stop
    }

    @Test
    void aPauseShownLateIsShownASecond() throws Exception {
        cancelShownLate(FcCommand.simple(FcCommand.PAUSE));
    }

    @Test
    void anArrivalsHoldIsShownHalfASecondFromWhenItShows() throws Exception {
        up();
        long ms = holdShownThenManualMs(); // ArduRover's own HOLD (an arrival): no cancel
        assertTrue(ms >= 480, "0.5 s of centred frames from HOLD shown: MANUAL asked " + ms + " ms after");
        assertTrue(ms < 1500, "and then back: " + ms);
    }
}
