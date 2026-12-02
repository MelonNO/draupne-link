package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.rover.RoverDriveWire;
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
 * The link-loss drive back in the Pi program, on the made-up Pixhawk: HOLD at 1 s, the wait (no own disarm meanwhile),
 * SMART_RTL (else RTL) at the self-driving limit, the arrival, the link back, and nothing of it when it is off.
 */
class RoverDriveBackPiTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    @TempDir
    Path state;
    private FakeArduRover rover;
    private MissionFakeWire wire;
    private RoverPi pi;
    private RawPc pc;
    private volatile boolean sending;
    private Thread radio;

    private void up(int waitS) throws Exception {
        Files.writeString(state.resolve(RoverLock.FILE), "unlocked");
        if (waitS != RoverDriveWire.WAIT_NEVER) Files.writeString(state.resolve(RoverDrive.WAIT_FILE), String.valueOf(waitS));
        RoverPi.Options o = new RoverPi.Options();
        o.bind = LOOP;
        o.allowAnyNetwork = true;
        o.port = 0;
        o.key = "k";
        o.stateDir = state;
        o.outputs = null;
        o.leftDisarmMs = 2000; // the pilot's 30 s, short: it must still wait for the drive back
        rover.groundspeed = 0;
        wire = new MissionFakeWire(rover);
        wire.gps = true;
        pi = new RoverPi(o, wire).start();
        Waits.waitFor(() -> pi.fcLink().alive() && pi.sticks().mapKnown() && pi.positionOk() && pi.speedOnPixhawk(), 8000,
                "the Pixhawk, its map, a position, the limit");
        pc = new RawPc(new InetSocketAddress(LOOP, pi.link().localPort()), LOOP, "k");
        long end = FcLink.now() + 5000;
        while (!pi.link().roverAware() && FcLink.now() < end) {
            if (!pi.link().inSession()) pc.connect();
            Thread.sleep(60);
            pc.hello(RoverWire.VERSION);
            Thread.sleep(60);
        }
        assertTrue(pi.link().roverAware());
        sending = true;
        radio = new Thread(() -> {
            while (true) {
                try {
                    if (sending) pc.sticks(1500, 1500, 1500, 1500, 1000, 1500, 1500, 1500);
                    Thread.sleep(20);
                } catch (Exception e) {
                    return;
                }
            }
        });
        radio.setDaemon(true);
        radio.start();
        rover.mode = RoverRules.MODE_MANUAL;
        rover.armed = true;
        rover.heartbeat();
        Waits.waitFor(() -> pi.fcLink().armed(), 3000, "armed");
        Thread.sleep(300);
    }

    @AfterEach
    void down() {
        if (radio != null) radio.interrupt();
        if (pc != null) pc.close();
        if (pi != null) pi.close();
        if (wire != null) wire.close();
    }

    private int phase() {
        return pi.driveState(FcLink.now()).phase;
    }

    private long modeAsks(int m) {
        return rover.commands(176).stream().filter(c -> Math.round(c.param2) == m).count();
    }

    @Test
    void holdWaitSmartRtlArriveNoOwnDisarmUntilThen() throws Exception {
        rover = new FakeArduRover();
        up(5);
        long cut = FcLink.now();
        sending = false;
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_HOLD, 2500, "HOLD at 1 s");
        Waits.waitFor(() -> phase() == RoverDriveWire.PHASE_WAITING, 2000, "waiting");
        int left = pi.driveState(FcLink.now()).leftS;
        assertTrue(left >= 3 && left <= 5, "seconds left " + left);
        Thread.sleep(2500);
        assertTrue(rover.armed, "no own disarm while a drive back counts down (left-disarm 2 s)");
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_SMART_RTL, 4000, "SMART_RTL after the wait");
        long at = FcLink.now() - cut;
        assertTrue(at >= 5800 && at < 8000, "drive back " + at + " ms after the cut");
        Waits.waitFor(() -> phase() == RoverDriveWire.PHASE_DRIVING_BACK, 2000, "driving back");
        Waits.waitFor(() -> rover.commands(178).stream().anyMatch(c -> Math.abs(c.param2 - 6 / 3.6 * RoverDrive.CRUISE_SHARE) < 1e-3), 2000, "at the limit");
        // the fake stands still (0 m/s): after 5 s in the mode and 3 s still, it has arrived: HOLD, BACK
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_HOLD && phase() == RoverDriveWire.PHASE_BACK, 9000, "back: HOLD");
        assertTrue(rover.armed, "armed on arrival");
        Waits.waitFor(() -> !rover.armed, 5000, "the own disarm, 2 s after it stood at the end");
        assertEquals(1, pi.linkLoss().drivesBack());
    }

    @Test
    void smartRtlRefusedRtl() throws Exception {
        rover = new FakeArduRover();
        rover.refusedModes.add(RoverRules.MODE_SMART_RTL);
        rover.groundspeed = 1;
        up(5);
        rover.groundspeed = 1; // moving: no arrival
        sending = false;
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_RTL, 12_000, "RTL after SMART_RTL was refused");
        assertTrue(modeAsks(RoverRules.MODE_SMART_RTL) >= 1);
        assertEquals(RoverDriveWire.PHASE_DRIVING_BACK, phase());
    }

    @Test
    void theLinkBackHoldAndItStays() throws Exception {
        rover = new FakeArduRover();
        up(5);
        rover.groundspeed = 1;
        sending = false;
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_SMART_RTL, 9000, "driving back");
        sending = true;
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_HOLD, 2500, "link back: HOLD, the drive back ends");
        // round 4: no longer "it stays" - with the driver's frames centred 0.5 s it is his again (MANUAL), still
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_MANUAL, 3000, "the driver's again");
        Thread.sleep(3000);
        assertEquals(RoverRules.MODE_MANUAL, rover.mode);
        assertEquals(1500, rover.lastOverride().chan2_raw, "still");
        assertEquals(RoverDriveWire.PHASE_NONE, phase());
        assertEquals(1, modeAsks(RoverRules.MODE_SMART_RTL), "no second drive back");
    }

    @Test
    void offItHoldsAndTheOwnDisarmAsToday() throws Exception {
        rover = new FakeArduRover();
        up(RoverDriveWire.WAIT_NEVER);
        sending = false;
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_HOLD, 2500, "HOLD");
        Waits.waitFor(() -> phase() == RoverDriveWire.PHASE_HOLDING, 2000, "holding");
        Waits.waitFor(() -> !rover.armed, 5000, "the own disarm after the left-disarm time");
        assertEquals(0, modeAsks(RoverRules.MODE_SMART_RTL) + modeAsks(RoverRules.MODE_RTL));
    }

    @Test
    void noPositionItHolds() throws Exception {
        rover = new FakeArduRover();
        up(5);
        wire.gps = false;
        Waits.waitFor(() -> !pi.positionOk(), 5000, "the GPS gone");
        sending = false;
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_HOLD, 2500, "HOLD");
        // at the end of the wait it cannot: HOLDING (then the own disarm, the pilot gone and nothing pending)
        Waits.waitFor(() -> phase() == RoverDriveWire.PHASE_HOLDING || !rover.armed, 8000, "holding");
        Thread.sleep(1500);
        assertEquals(0, modeAsks(RoverRules.MODE_SMART_RTL) + modeAsks(RoverRules.MODE_RTL));
    }
}
