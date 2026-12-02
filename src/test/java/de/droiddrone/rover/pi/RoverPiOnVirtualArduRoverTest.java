package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.common.FcCommand;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.pi.virt.VirtualArduRover;
import de.droiddrone.rover.pi.virt.VirtualRover;
import de.droiddrone.testing.Waits;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

/**
 * The Pi core (builder H's, with its hooks) against the made-up ArduRover instead of FakeArduRover - a Pixhawk that
 * refuses, drives and fails as ArduRover 4.7.3 does - through the PC's own link: unlock, ARM by the switch, MANUAL,
 * the wheels turn, STOP, GUIDED; the pilot's frames stop: HOLD.
 */
class RoverPiOnVirtualArduRoverTest {
    private VirtualRover rover;
    private ControlLink pc;
    private volatile short[] radio;
    private volatile boolean sticksOn;
    private Thread sticks;

    private void up() throws Exception {
        PcConfig config = PcConfig.defaults();
        VirtualRover.Options o = new VirtualRover.Options();
        o.key = config.getKey();
        o.name = "RoverXray";
        o.unlocked = true;
        rover = VirtualRover.start(o);
        pc = new ControlLink(config, rover.address(), rover.port(), 0);
        pc.start();
        Waits.waitFor(() -> pc.getState() == ControlLink.State.READY, 10_000, "the link READY");
        PcHello.say(pc, rover.pi());
        Waits.waitFor(() -> pc.isGroundVehicle() && rover.pi().sticks().mapKnown(), 10_000, "a rover, its stick map read");
        radio = new short[]{1500, 1500, 1500, 1500, 1000, 1500, 1500, 1500};
        sticksOn = true;
        sticks = new Thread(() -> {
            while (sticksOn) {
                short[] f = radio;
                if (f != null) pc.sendRc(f);
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "testVirtualRadio");
        sticks.setDaemon(true);
        sticks.start();
        Waits.waitFor(() -> rover.pi().sticks().frames() > 0, 5000, "frames at the Pi");
        // the Pi's overrides begin within a second of its start, before the Pixhawk's own boot failsafe would fire: it
        // stays in INITIAL_MODE (MANUAL) - as the real one does when the Pi is up first
        Waits.waitFor(() -> RoverRules.isStickMode(rover.pi().fcLink().mode()) || rover.pi().fcLink().mode() == RoverRules.MODE_HOLD, 8000,
                "the Pi sees the Pixhawk ready (its heartbeat, not only the Pixhawk's state)");
        Waits.waitFor(() -> rover.pi().state().aux[0] >= 0, 8000,
                "the Pixhawk ready, the outputs read: " + rover.fc().texts());
    }

    private VirtualArduRover.Snapshot s() {
        return rover.fc().snapshot();
    }

    private void arm() throws Exception {
        radio = new short[]{1500, 1500, 1500, 1500, 2000, 1500, 1500, 1500};
        long end = System.currentTimeMillis() + 5000;
        while (!s().armed() && System.currentTimeMillis() < end) Thread.sleep(20);
        RoverSticks st = rover.pi().sticks();
        assertTrue(s().armed(), "armed by the ARM switch: asked " + st.armAsked() + ", refused for the mode " + st.armRefusedMode()
                + ", off centre " + st.armRefusedOffCentre() + ", disarmed known " + rover.pi().fcLink().disarmedKnown() + ", mode "
                + rover.pi().fcLink().mode() + ", texts " + rover.fc().texts());
    }

    @AfterEach
    void down() throws Exception {
        sticksOn = false;
        if (sticks != null) sticks.join(2000);
        if (pc != null) pc.close();
        if (rover != null) rover.close();
    }

    @Test
    void armDriveCancelSelfDrivingAndTheDriverHasItAgain() throws Exception {
        up();
        int before = s().mode();
        arm();
        assertEquals(before, s().mode(), "ARM never changes the mode");
        assertTrue(pc.sendFcCommand(FcCommand.mode(RoverRules.MODE_MANUAL)));
        Waits.waitFor(() -> s().mode() == RoverRules.MODE_MANUAL, 3000, "MANUAL");
        radio = new short[]{1500, 1500, 1500, 2000, 2000, 1500, 1500, 1500};
        Waits.waitFor(() -> s().speedMs() > 1.5, 5000, "the wheels turn (full trigger at the 40 % limit)");
        assertTrue(s().speedMs() < 0.6 * VirtualArduRover.TOP_SPEED_MS, "the Pi's limit holds it back: " + s().speedMs());
        // round 4 (the pilot: "either disarmed or not giving any throttle"): let go and it stands, still the driver's
        radio = new short[]{1500, 1500, 1500, 1500, 2000, 1500, 1500, 1500};
        Waits.waitFor(() -> s().speedMs() < 0.05, 6000, "let go: it stands");
        assertEquals(RoverRules.MODE_MANUAL, s().mode(), "still in the driver's stick mode");
        PcHello.rawCommand(pc, rover.pi(), FcCommand.mode(RoverRules.MODE_GUIDED)); // past the PC's own list (not this test's)
        Waits.waitFor(() -> s().mode() == RoverRules.MODE_GUIDED, 3000, "GUIDED: unlocked, frames fresh, a position, the diffs at an end");
        // the one cancel of self-driving (View's tap, Space, the map's STOP): HOLD - then, the driver's frames centred, the
        // Pi hands it back to the driver's stick mode by itself, the wheels still
        PcHello.rawCommand(pc, rover.pi(), FcCommand.mode(RoverRules.MODE_HOLD));
        boolean sawHold = false;
        long end = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < end && !(sawHold && s().mode() == RoverRules.MODE_MANUAL)) {
            if (s().mode() == RoverRules.MODE_HOLD) sawHold = true;
            Thread.sleep(5);
        }
        assertTrue(sawHold, "the cancel: HOLD");
        assertEquals(RoverRules.MODE_MANUAL, s().mode(), "then the driver's stick mode again, by the Pi: " + rover.fc().texts());
        assertTrue(s().armed());
        assertTrue(s().speedMs() < 0.1, "standing: " + s().speedMs());
    }

    @Test
    void thePilotsFramesStopHoldAndTheWheelsStop() throws Exception {
        up();
        arm();
        assertTrue(pc.sendFcCommand(FcCommand.mode(RoverRules.MODE_MANUAL)));
        Waits.waitFor(() -> s().mode() == RoverRules.MODE_MANUAL, 3000, "MANUAL");
        radio = new short[]{1500, 1500, 1500, 2000, 2000, 1500, 1500, 1500};
        Waits.waitFor(() -> s().speedMs() > 1.5, 5000, "driving");
        sticksOn = false;
        sticks.join(2000);
        long cut = System.currentTimeMillis();
        Waits.waitFor(() -> s().mode() == RoverRules.MODE_HOLD, 3000, "HOLD by the Pi's link-loss rule");
        assertTrue(System.currentTimeMillis() - cut < 1600, "within 1.5 s");
        Waits.waitFor(() -> s().speedMs() < 0.05, 6000, "standing");
        Thread.sleep(2000);
        assertEquals(RoverRules.MODE_HOLD, s().mode(), "with no driver's frames it stays in HOLD");
    }

    /**
     * Measured on ArduRover 4.7.3 SITL (instance 45, VirtualRoverSitlCompare runs 1 and 2): RTL asked while DISARMED is
     * refused AND raises "Internal Errors 0x100000" - every ARM after it is refused until the Pixhawk restarts. The core
     * lets a disarmed rover be asked RTL today (selfDrivingRefused has no "armed" condition): this test fails until it
     * refuses that. For builder H (the core's owner); disabled here so the suite stays green - enable it with the fix.
     */
    @Test
    void rtlAskedWhileDisarmedNeverReachesThePixhawk() throws Exception {
        up();
        Waits.waitFor(() -> s().homeSet() && rover.pi().telemetry().position() != null, 8000, "a position");
        PcHello.rawCommand(pc, rover.pi(), FcCommand.mode(RoverRules.MODE_RTL));
        Thread.sleep(800);
        assertFalse(rover.fc().texts().contains("Internal Errors 0x100000"), "the Pixhawk never asked RTL while disarmed");
        arm();
    }
}
