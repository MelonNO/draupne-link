package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.common.FcCommand;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.PadMapper;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.RoverLinkPort;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.virt.VirtualArduRover;
import de.droiddrone.rover.pi.virt.VirtualRover;
import de.droiddrone.testing.Waits;

import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Round 3 (B) end to end on a virtual rover (DEMO's kind): the pad's readings into the real DriveInput, its frames and
 * packets over the PC's own link to the real Pi program and the made-up ArduRover - Menu held: UNLOCK, ARM (then MANUAL
 * by itself); round 4 (the pilot: no STOP, no GO): View's tap and View held do nothing to a rover the driver drives,
 * Menu held DISARMs, then View held 2 s LOCKs.
 */
class PadLadderOnVirtualRoverTest {
    private VirtualRover rover;
    private ControlLink pc;
    private DriveInput drive;
    private final PadMapper mapper = new PadMapper();
    private volatile PadState pad = PadState.rest();
    private volatile boolean on;
    private Thread loop;

    @AfterEach
    void down() throws Exception {
        on = false;
        if (loop != null) loop.join(2000);
        if (pc != null) pc.close();
        if (rover != null) rover.close();
    }

    /** As the window's own port (MainWindow.roverPort), without its self-driving box. */
    static RoverLinkPort port(ControlLink link) {
        return new RoverLinkPort() {
            public boolean send(byte packetId, byte[] payload) {
                return link.sendRover(packetId, payload);
            }

            public boolean stop() {
                return link.sendFcCommand(FcCommand.mode(RoverRules.MODE_HOLD));
            }

            public boolean go() {
                return link.sendFcCommand(FcCommand.mode(RoverRules.MODE_MANUAL));
            }

            public int mode() {
                FcTelemetry t = link.getTelemetry();
                FcTelemetry.Status st = t.getStatus();
                return st != null && MonoClock.ms() - st.receivedAt() < 3000 ? t.getArduMode() : -1;
            }

            public boolean isGroundVehicle() {
                return link.isGroundVehicle();
            }

            public boolean stickMode(int mode) {
                return link.sendRoverStickMode(mode);
            }
        };
    }

    private VirtualArduRover.Snapshot s() {
        return rover.fc().snapshot();
    }

    private void hold(int button, long ms) throws InterruptedException {
        pad = PadState.rest().press(button, true);
        Thread.sleep(ms);
        pad = PadState.rest();
        Thread.sleep(150);
    }

    private void until(BooleanSupplier c, String what) throws Exception {
        Waits.waitFor(c, 5000, what + " (rover: " + s().mode() + (s().armed() ? " armed" : "") + ", texts " + rover.fc().texts() + ")");
    }

    @Test
    void theLadderUpAndDownOnAVirtualRover() throws Exception {
        PcConfig config = PcConfig.defaults();
        VirtualRover.Options o = new VirtualRover.Options();
        o.key = config.getKey();
        o.name = "RoverVictor";
        o.unlocked = true; // round 6: no lock - until builder H's Pi change, the virtual rover's lock file says unlocked (ignored after it)
        rover = VirtualRover.start(o);
        pc = new ControlLink(config, rover.address(), rover.port(), 0);
        pc.start();
        Waits.waitFor(() -> pc.getState() == ControlLink.State.READY, 10_000, "the link READY");
        PcHello.say(pc, rover.pi());
        Waits.waitFor(() -> pc.isGroundVehicle() && pc.roverHelloAnswered(), 8000, "a rover");
        drive = new DriveInput(port(pc), DriveInput.Layout.DEFAULT, MonoClock::ms, pc::nextRoverSeq);
        pc.setRoverStateSink(drive::onRoverState);
        on = true;
        loop = new Thread(() -> { // the window's joystick thread: a reading, a frame, every 20 ms
            while (on) {
                short[] f = drive.tick(mapper.next(pad, MonoClock.ms()));
                if (f != null) pc.sendRc(f);
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "testPadLoop");
        loop.setDaemon(true);
        loop.start();
        Waits.waitFor(() -> rover.pi().state().aux[0] >= 0 && drive.freshState() != null, 8000, "the rover's state at the PC");
        // round 6 (the pilot: the lock removed completely): never LOCKED, and this ladder has no UNLOCK any more
        assertFalse(rover.state().has(RoverWire.FLAG_LOCKED), "never LOCKED");
        // the Pi arms only in MANUAL or HOLD: past the Pixhawk's INITIALISING (~1.1 s after boot)
        until(() -> s().mode() == RoverRules.MODE_MANUAL || s().mode() == RoverRules.MODE_HOLD, "booted: MANUAL or HOLD");
        hold(PadState.MENU, 1300);
        until(() -> s().armed() && s().mode() == RoverRules.MODE_MANUAL, "Menu held: ARM, then MANUAL by itself");
        hold(PadState.VIEW, 100);
        hold(PadState.VIEW, 2400);
        assertTrue(s().armed() && s().mode() == RoverRules.MODE_MANUAL, "View's tap and hold: no STOP, no DISARM");
        hold(PadState.MENU, 1300);
        until(() -> !s().armed(), "Menu held 1 s: DISARM");
        Thread.sleep(400);
        hold(PadState.VIEW, 2400);
        assertFalse(rover.state().has(RoverWire.FLAG_LOCKED), "disarmed, View held: no LOCK (round 6)");
    }
}
