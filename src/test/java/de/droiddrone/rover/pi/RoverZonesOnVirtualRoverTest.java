package de.droiddrone.rover.pi;

import de.droiddrone.common.SleepCheck;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.park.RoverParkText;
import de.droiddrone.pc.rover.park.RoverZones;
import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.virt.VirtualArduRover;
import de.droiddrone.rover.pi.virt.VirtualRover;
import de.droiddrone.testing.Waits;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 9 (R3) end to end on a virtual rover (DEMO's kind: the real Pi program, a made-up Pixhawk and gimbal, the PC's
 * own link): CONFIRM's zones request -> the rover asks zone 1 of 2 -> the camera aimed, A (the PC's take) -> zone 2 ->
 * the last A: the watch is started as a drone's (POWER_MODE 3) and sweeps the two zones, 10 s each -> DISCONNECT: it
 * watches on -> another PC connects and reads the same watch. And: the link lost gives a choosing up with nothing
 * started; STATIC (HOLD) watches always listening and the camera stays where it is.
 */
class RoverZonesOnVirtualRoverTest {
    private VirtualRover rover;
    private ControlLink pc, pc2;
    private volatile boolean on;
    private Thread joystick;

    @AfterEach
    void down() throws Exception {
        on = false;
        if (joystick != null) joystick.join(2000);
        if (pc != null) pc.close();
        if (pc2 != null) pc2.close();
        if (rover != null) rover.close();
    }

    private DriveInput connect(PcConfig config) throws Exception {
        pc = new ControlLink(config, rover.address(), rover.port(), 0);
        pc.start();
        Waits.waitFor(() -> pc.getState() == ControlLink.State.READY, 10_000, "the link READY");
        PcHello.say(pc, rover.pi());
        Waits.waitFor(() -> pc.isGroundVehicle() && pc.roverHelloAnswered(), 8000, "a rover");
        DriveInput drive = new DriveInput(TrackOnVirtualRoverTest.port(pc), DriveInput.Layout.DEFAULT, MonoClock::ms, pc::nextRoverSeq);
        pc.setRoverStateSink(drive::onRoverState);
        on = true;
        joystick = new Thread(() -> { // the window's joystick thread: the requests' repeats
            while (on) {
                drive.service();
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "testJoystick");
        joystick.start();
        Waits.waitFor(() -> drive.freshState() != null && drive.freshState().has(RoverWire.FLAG_GIMBAL)
                && park(drive.freshState()) != null && rover.pi().gimbal().fcLinkUps() >= 1, 10_000, "the rover's gimbal and park entry at the PC");
        return drive;
    }

    private void up() throws Exception {
        VirtualRover.Options o = new VirtualRover.Options();
        o.key = PcConfig.defaults().getKey();
        o.name = "RoverSierra";
        o.unlocked = true;
        o.camera = true;
        o.cameraWidth = 160;
        o.cameraHeight = 90;
        rover = VirtualRover.start(o);
        Waits.waitFor(() -> rover.pi().fcLink().disarmedKnown(), 8000, "the Pixhawk known DISARMED");
    }

    static RoverParkWire.Park park(RoverWire.State s) {
        return s == null ? null : RoverParkWire.Park.decode(s.extra(RoverParkWire.EXTRA_PARK));
    }

    /** The made-up camera to this aim, as the pilot's stick would leave it (lookAt: the mount's limits read first). */
    private void aimAt(double yaw, double pitch) throws Exception {
        Waits.waitFor(() -> rover.pi().gimbal().lookAt(yaw, pitch), 5000, "the look taken");
        Waits.waitFor(() -> Math.abs(rover.pi().gimbal().getYawCd() / 100.0 - yaw) < 1.5
                && Math.abs(rover.pi().gimbal().getPitchCd() / 100.0 - pitch) < 1.5, 5000, "the Pi reads " + yaw + " / " + pitch);
    }

    private boolean gimbalAt(double yaw, double pitch) {
        VirtualArduRover.Snapshot s = rover.fc().snapshot();
        return Math.abs(s.gimbalYawDeg() - yaw) < 1.5 && Math.abs(s.gimbalPitchDeg() - pitch) < 1.5;
    }

    @Test
    void twoZonesByAThenTheSweepAndAnotherPcSeesTheWatchAfterADisconnect() throws Exception {
        up();
        PcConfig config = PcConfig.defaults();
        DriveInput drive = connect(config);
        RoverZones zones = new RoverZones(drive::freshState, (i, v) -> drive.sets().request(i, v, MonoClock.ms()), MonoClock::ms);
        AtomicInteger starts = new AtomicInteger();
        zones.onDone(() -> { // the window's start: OVERWATCH as for a drone (its POWER_MODE 3 with a token)
            starts.incrementAndGet();
            pc.sendOverwatch(SleepCheck.ALWAYS, 2, 0, 0x5eed0909);
        });
        assertNull(zones.begin(2, 10, true), "CONFIRM: 2 zones, 10 s each");
        Waits.waitFor(() -> { zones.tick(true); return zones.takesA(); }, 5000, "the rover asks zone 1");
        assertEquals(RoverZones.zoneLine(1, 2), zones.lines().get(0));

        aimAt(35, -10);
        assertTrue(zones.take(), "A");
        Waits.waitFor(() -> { zones.tick(true); return park(drive.freshState()).choosing() == 2; }, 5000, "zone 2 asked");
        aimAt(-25, 0);
        assertTrue(zones.take(), "A");
        Waits.waitFor(() -> { zones.tick(true); return starts.get() == 1; }, 5000, "the last zone: the watch starts by itself");
        Waits.waitFor(() -> park(drive.freshState()).power() == RoverParkWire.Park.OVERWATCH, 5000, "watching");
        RoverParkWire.Park p = park(drive.freshState());
        assertEquals(RoverParkWire.OVERWATCH_SWEEP, p.overwatch());
        assertEquals(2, p.views());
        assertEquals(10, p.sweepS());
        Waits.waitFor(() -> gimbalAt(35, -10), 5000, "zone 1 first (the pilot's last aim was zone 2: handed over, not held 30 s)");
        Waits.waitFor(() -> gimbalAt(-25, 0), 15_000, "then zone 2 after its 10 s");
        assertEquals(1, starts.get(), "started once");

        pc.close(); // DISCONNECT
        on = false;
        joystick.join(2000);
        Thread.sleep(4000); // the session quiet: a choosing would be given up now; a watch is not
        RoverParkWire.Park after = park(rover.state());
        assertEquals(RoverParkWire.Park.OVERWATCH, after.power(), "it watches on without a PC");

        pc2 = new ControlLink(config, rover.address(), rover.port(), 0); // another PC
        java.util.concurrent.atomic.AtomicReference<RoverWire.State> seen = new java.util.concurrent.atomic.AtomicReference<>();
        pc2.setRoverStateSink(seen::set);
        pc2.start();
        Waits.waitFor(() -> pc2.getState() == ControlLink.State.READY, 10_000, "the second PC's link");
        PcHello.say(pc2, rover.pi());
        Waits.waitFor(() -> park(seen.get()) != null, 5000, "the rover's state at the second PC");
        RoverParkWire.Park other = park(seen.get());
        assertEquals(RoverParkWire.Park.OVERWATCH, other.power(), "the same watch");
        assertEquals(RoverParkWire.OVERWATCH_SWEEP, other.overwatch());
        assertEquals(2, other.views());
        assertEquals(10, other.sweepS());
        assertTrue(RoverParkText.osdLine(seen.get()).startsWith("sweeping "), RoverParkText.osdLine(seen.get()));
    }

    @Test
    void theLinkLostGivesAChoosingUpWithNothingStarted() throws Exception {
        up();
        DriveInput drive = connect(PcConfig.defaults());
        RoverZones zones = new RoverZones(drive::freshState, (i, v) -> drive.sets().request(i, v, MonoClock.ms()), MonoClock::ms);
        assertNull(zones.begin(3, 20, true));
        Waits.waitFor(() -> { zones.tick(true); return zones.takesA(); }, 5000, "the rover asks zone 1");
        pc.close(); // the link gone
        on = false;
        Waits.waitFor(() -> park(rover.state()).ended() == RoverParkWire.ENDED_LINK, 8000, "given up by the rover");
        assertFalse(park(rover.state()).choosingZones());
        assertEquals(RoverParkWire.Park.NORMAL == park(rover.state()).power() || RoverParkWire.Park.STANDBY == park(rover.state()).power(), true,
                "nothing started");
    }

    @Test
    void staticHoldsWhereTheCameraLooksAlwaysListening() throws Exception {
        up();
        DriveInput drive = connect(PcConfig.defaults());
        aimAt(20, -5);
        drive.sets().request(RoverParkWire.SET_OVERWATCH, RoverParkWire.OVERWATCH_HOLD, MonoClock.ms()); // STATIC
        Waits.waitFor(() -> !drive.sets().pending(RoverParkWire.SET_OVERWATCH), 3000, "HOLD taken");
        pc.sendOverwatch(SleepCheck.ALWAYS, 2, 0, 0x5eed0910);
        Waits.waitFor(() -> pc.getTelemetry().getPhonePower() != null && pc.getTelemetry().getPhonePower().mode() == 3, 5000, "OVERWATCH said");
        assertTrue(SleepCheck.isAlways(pc.getTelemetry().getPhonePower().checkIntervalMin()), "always listening (no CHECK EVERY)");
        Waits.waitFor(() -> park(drive.freshState()).overwatch() == RoverParkWire.OVERWATCH_HOLD, 3000, "watching, HOLD");
        Thread.sleep(2500);
        assertTrue(gimbalAt(20, -5), "the camera holds its view");
    }
}
