package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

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
 * Round 6, the pilot's order: "when in a automode, and the user presses either the brake or accelerator make the
 * automode end". While the rover drives itself (GUIDED, AUTO, RTL, SMART_RTL) a fresh frame of the rover-aware driver
 * whose throttle is not at rest puts it in HOLD at once, as the driver's own cancel. Then the round-4 rules: HOLD while
 * the trigger is held, the stick mode once at rest, and a fresh press drives. Steering alone does not cancel.
 */
class RoverThrottleCancelTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    @TempDir
    Path state;
    private FakeArduRover rover;
    private MissionFakeWire wire;
    private RoverPi pi;
    private RawPc pc;
    private volatile int steer = 1500, throttle = 1500;
    private volatile boolean sending;
    private Thread radio;

    private void up(boolean hello) throws Exception {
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
        while ((hello ? !pi.link().roverAware() : !pi.link().inSession()) && FcLink.now() < end) {
            if (!pi.link().inSession()) pc.connect();
            Thread.sleep(60);
            if (hello) pc.hello(RoverWire.VERSION);
            Thread.sleep(60);
        }
        sending = true;
        radio = new Thread(() -> {
            while (true) {
                try {
                    if (sending) pc.sticks(steer, 1500, 1500, throttle, 1000, 1500, 1500, 1500);
                    Thread.sleep(20);
                } catch (Exception e) {
                    return;
                }
            }
        });
        radio.setDaemon(true);
        radio.start();
        rover.heartbeat();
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

    /** Driving itself in this mode (asked by the Pi), the driver's frames centred. */
    private void drivingItself(int mode) throws Exception {
        Waits.waitFor(() -> pi.fcLink().armed(), 3000, "armed");
        Thread.sleep(300);
        rover.mode = mode;
        pi.askedSelf(mode);
        rover.heartbeat();
        Waits.waitFor(() -> pi.fcLink().mode() == mode, 2000, RoverRules.modeName(mode));
        Thread.sleep(300);
    }

    private void aPressEndsIt(int mode) throws Exception {
        up(true);
        drivingItself(mode);
        long holds = asks(RoverRules.MODE_HOLD);
        long t0 = FcLink.now();
        throttle = 1600; // the accelerator
        Waits.waitFor(() -> asks(RoverRules.MODE_HOLD) > holds, 1000, RoverRules.modeName(mode) + ": HOLD asked on the press");
        long ms = FcLink.now() - t0;
        assertTrue(ms < 200, "at once: " + ms + " ms");
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_HOLD, 1000, "HOLD");
        // held: it stays in HOLD, no throttle
        Thread.sleep(2000);
        assertEquals(RoverRules.MODE_HOLD, rover.mode, "the trigger held: HOLD");
        assertEquals(0, asks(RoverRules.MODE_MANUAL), "no stick mode while held");
        assertEquals(1500, rover.lastOverride().chan2_raw, "no throttle in HOLD");
        // released: the driver's stick mode, still
        throttle = 1500;
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_MANUAL, 3000, "MANUAL once released");
        Thread.sleep(200);
        assertEquals(1500, rover.lastOverride().chan2_raw, "still");
        // a fresh press drives
        throttle = 1600;
        Waits.waitFor(() -> rover.lastOverride().chan2_raw > 1530, 2000, "a fresh press drives in MANUAL");
    }

    @Test
    void aPressEndsGuided() throws Exception {
        aPressEndsIt(RoverRules.MODE_GUIDED);
    }

    @Test
    void aPressEndsAuto() throws Exception {
        aPressEndsIt(RoverRules.MODE_AUTO);
    }

    @Test
    void aPressEndsRtl() throws Exception {
        aPressEndsIt(RoverRules.MODE_RTL);
    }

    @Test
    void aPressEndsSmartRtl() throws Exception {
        aPressEndsIt(RoverRules.MODE_SMART_RTL);
    }

    @Test
    void theBrakeEndsItToo() throws Exception {
        up(true);
        drivingItself(RoverRules.MODE_AUTO);
        throttle = 1400; // the brake (reverse)
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_HOLD, 1000, "HOLD on the brake");
    }

    @Test
    void steeringAloneDoesNotEndIt() throws Exception {
        up(true);
        drivingItself(RoverRules.MODE_GUIDED);
        long holds = asks(RoverRules.MODE_HOLD);
        steer = 1900;
        Thread.sleep(1500);
        assertEquals(RoverRules.MODE_GUIDED, rover.mode);
        assertEquals(holds, asks(RoverRules.MODE_HOLD));
    }
}
