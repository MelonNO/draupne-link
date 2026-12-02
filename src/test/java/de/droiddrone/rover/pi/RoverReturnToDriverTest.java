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
 * The pilot's rule (round 4, "Dont use stop"): an armed rover in HOLD - not driving back - goes back to the driver's
 * stick mode by itself once the driver's frames have been fresh AND centred for 0.5 s; a held trigger or an off-centre
 * stick keeps it in HOLD, so it can never start moving by this; never for a watcher, never locked, never within 1 s
 * of the driver's own cancel.
 */
class RoverReturnToDriverTest {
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

    private void up(boolean unlocked, boolean hello) throws Exception {
        if (unlocked) Files.writeString(state.resolve(RoverLock.FILE), "unlocked");
        Files.writeString(state.resolve(RoverPi.LIMIT_FILE), "100");
        rover = new FakeArduRover();
        rover.groundspeed = 0;
        rover.mode = RoverRules.MODE_HOLD;
        wire = new MissionFakeWire(rover);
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
    }

    @AfterEach
    void down() {
        if (radio != null) radio.interrupt();
        if (pc != null) pc.close();
        if (pi != null) pi.close();
        if (wire != null) wire.close();
    }

    private void armedInHold() throws Exception {
        rover.mode = RoverRules.MODE_HOLD;
        rover.armed = true;
        rover.heartbeat();
        Waits.waitFor(() -> pi.fcLink().armed() && pi.fcLink().mode() == RoverRules.MODE_HOLD, 3000, "armed in HOLD");
    }

    private long asks(int m) {
        return rover.commands(176).stream().filter(c -> Math.round(c.param2) == m).count();
    }

    @Test
    void armedInHoldCentredFramesTheDriversModeWithin1sStill() throws Exception {
        up(true, true);
        armedInHold();
        long t0 = FcLink.now();
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_MANUAL, 2000, "MANUAL by itself");
        long ms = FcLink.now() - t0;
        assertTrue(ms >= 450, "not before 0.5 s centred: " + ms);
        Thread.sleep(300);
        assertEquals(1500, rover.lastOverride().chan2_raw, "the wheels still");
    }

    @Test
    void linkBackWithATriggerHeldStaysInHoldUntilReleasedThenStillUntilPressedAgain() throws Exception {
        up(true, true);
        armedInHold();
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_MANUAL, 2000, "MANUAL");
        throttle = 1700;
        Thread.sleep(500);
        sending = false; // the link cut, the trigger held through it
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_HOLD, 3000, "the link-loss HOLD");
        long manualAsks = asks(RoverRules.MODE_MANUAL);
        sending = true; // back, the trigger still held
        Thread.sleep(2500);
        assertEquals(RoverRules.MODE_HOLD, rover.mode, "a held trigger keeps it in HOLD");
        assertEquals(manualAsks, asks(RoverRules.MODE_MANUAL));
        assertEquals(1500, rover.lastOverride().chan2_raw, "no throttle in HOLD");
        throttle = 1500; // released
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_MANUAL, 2000, "MANUAL once released");
        Thread.sleep(300);
        assertEquals(1500, rover.lastOverride().chan2_raw, "still until pressed again");
        throttle = 1650;
        Waits.waitFor(() -> rover.lastOverride().chan2_raw > 1500, 2000, "a fresh press drives");
    }

    @Test
    void aFlappingLinkNeverYieldsMotion() throws Exception {
        up(true, true);
        armedInHold();
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_MANUAL, 2000, "MANUAL");
        throttle = 1700;
        long end = FcLink.now() + 8000;
        while (FcLink.now() < end) { // 0.3 s of frames, 1.3 s without
            sending = true;
            Thread.sleep(300);
            sending = false;
            Thread.sleep(1300);
        }
        assertEquals(RoverRules.MODE_HOLD, rover.mode);
        // centred, still flapping: never 0.5 s of fresh frames
        throttle = 1500;
        long manualAsks = asks(RoverRules.MODE_MANUAL);
        long t00 = FcLink.now();
        StringBuilder flaps = new StringBuilder();
        end = FcLink.now() + 5000;
        while (FcLink.now() < end) {
            flaps.append(" on@").append(FcLink.now() - t00);
            sending = true;
            Thread.sleep(300);
            sending = false;
            Thread.sleep(1300);
        }
        StringBuilder dbg = new StringBuilder();
        for (int i = 0; i < rover.fromPi.size(); i++) {
            com.MAVLink.MAVLinkPacket p = rover.fromPi.get(i);
            if (p.msgid == 76) {
                com.MAVLink.common.msg_command_long c = new com.MAVLink.common.msg_command_long(p);
                if (c.command == 176) dbg.append(" ").append(Math.round(c.param2)).append("@").append(rover.fromPiAt.get(i)[0] - t00);
            }
        }
        assertEquals(manualAsks, asks(RoverRules.MODE_MANUAL), "never back on 0.3 s of frames:" + dbg + " flaps at " + flaps);
    }

    @Test
    void aWatchersSessionNeverTriggersIt() throws Exception {
        up(true, false);
        armedInHold();
        Thread.sleep(2500);
        assertEquals(0, asks(RoverRules.MODE_MANUAL));
        assertEquals(RoverRules.MODE_HOLD, rover.mode);
    }

    @Test
    void notWithin1sOfTheDriversCancelNorLocked() throws Exception {
        up(true, true);
        armedInHold();
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_MANUAL, 2000, "MANUAL");
        rover.mode = RoverRules.MODE_GUIDED; // say it drove itself (asked as GUIDED)
        pi.askedSelf(RoverRules.MODE_GUIDED);
        rover.heartbeat();
        Waits.waitFor(() -> pi.fcLink().mode() == RoverRules.MODE_GUIDED, 2000, "GUIDED");
        long t0 = FcLink.now();
        pc.raw(FcCommand.mode(RoverRules.MODE_HOLD)); // the driver's cancel
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_HOLD, 2000, "cancelled");
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_MANUAL, 3000, "the driver's again");
        assertTrue(FcLink.now() - t0 >= 1000, "not within 1 s of the cancel: " + (FcLink.now() - t0));
        // locked (disarmed first, as the lock asks): never
        rover.armed = false;
        rover.mode = RoverRules.MODE_HOLD;
        rover.heartbeat();
        Waits.waitFor(() -> pi.fcLink().disarmedKnown(), 2000, "disarmed");
        assertTrue(pi.lock().set(true));
        armedInHold();
        long asks = asks(RoverRules.MODE_MANUAL);
        Thread.sleep(2000);
        assertEquals(asks, asks(RoverRules.MODE_MANUAL), "locked: nothing");
    }

    @Test
    void speedIfItWasTheDriversModeElseManualAndAskedAgainWhenRefused() throws Exception {
        up(true, true);
        rover.mode = RoverRules.MODE_ACRO;
        rover.armed = true;
        rover.heartbeat();
        Waits.waitFor(() -> pi.fcLink().mode() == RoverRules.MODE_ACRO && pi.positionOk(), 3000, "armed in SPEED, a position");
        Thread.sleep(300);
        sending = false;
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_HOLD, 3000, "the link-loss HOLD");
        rover.refusedModes.add(RoverRules.MODE_ACRO);
        sending = true;
        Waits.waitFor(() -> asks(RoverRules.MODE_ACRO) >= 2, 5000, "SPEED asked again while refused");
        rover.refusedModes.clear();
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_ACRO, 3000, "back in SPEED");
    }
}
