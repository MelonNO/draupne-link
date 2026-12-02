package de.droiddrone.pc.sitl;

import static org.junit.jupiter.api.Assertions.*;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_servo_output_raw;
import com.MAVLink.minimal.msg_heartbeat;
import de.droiddrone.common.FcCommand;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.RcSession;
import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.DriveSettings;
import de.droiddrone.pc.rover.PadMapper;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.RoverLinkPort;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.FcWires;
import de.droiddrone.rover.pi.RoverPi;

import java.net.InetAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The PC's driving on real ArduRover (SITL instance 42 only): the pad's state through PadMapper and DriveInput, the PC's
 * own ControlLink (the port as MainWindow's roverPort), the Pi program in-process on the simulator's SERIAL1. The pad
 * unlocks (screen), arms and goes (Menu held), MANUAL to SPEED and back by D-pad up with the simulator's own mode as
 * the judge, throttle in SPEED; the speed limits and driving back set and reported back; STOP and disarm.
 * gradlew roverSitl --tests '*PcDrivingSitlTest*' (tag roversitl, never in the normal suite). About a minute.
 */
@Tag("roversitl")
class PcDrivingSitlTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    static final int INSTANCE = 42;
    @TempDir
    Path state;
    private final List<String> texts = new CopyOnWriteArrayList<>();
    /** What the simulator says on its own console (SERIAL0). */
    private volatile int mode = -1, out3;
    private volatile boolean armed;
    private volatile PadState pad = PadState.rest();
    private volatile boolean pumping;

    private void seen(MAVLinkPacket p) {
        if (p.msgid == 0) {
            msg_heartbeat h = new msg_heartbeat(p);
            if (h.type != 6) {
                mode = (int) h.custom_mode;
                armed = (h.base_mode & 128) != 0;
            }
        } else if (p.msgid == 36) {
            msg_servo_output_raw s = new msg_servo_output_raw(p);
            if (s.port == 0) out3 = s.servo3_raw;
        }
    }

    static long now() {
        return System.nanoTime() / 1_000_000L;
    }

    private void until(BooleanSupplier ok, long ms, String what) throws InterruptedException {
        long end = now() + ms;
        while (now() < end) {
            if (ok.getAsBoolean()) return;
            Thread.sleep(20);
        }
        fail("waited " + ms + " ms for: " + what + " - ArduRover said: " + texts.subList(Math.max(0, texts.size() - 12), texts.size()));
    }

    private static void say(String line) {
        System.out.println("SITL: " + line);
    }

    private void hold(PadState p, long ms) throws InterruptedException {
        pad = p;
        Thread.sleep(ms);
    }

    @Test
    void thePadsSpeedModeAndTheDrivingSettingsOnArduRover() throws Exception {
        Assumptions.assumeTrue(RoverSitl.installed(), "ArduRover SITL not installed");
        Assumptions.assumeFalse(RoverSitl.portTaken(RoverSitl.consolePort(INSTANCE)), "SITL instance 42 is in use");
        PcConfig config = PcConfig.defaults();
        try (RoverSitl sitl = RoverSitl.start(INSTANCE, RoverSitlExperiments.RECOMMENDED)) {
            sitl.fc.onText(texts::add);
            sitl.fc.onPacket(this::seen);
            sitl.fc.stream(0, 10);
            sitl.fc.stream(36, 20);
            RoverPi.Options o = new RoverPi.Options();
            o.bind = LOOP;
            o.allowAnyNetwork = true;
            o.port = 0;
            o.key = config.getKey();
            o.stateDir = state;
            o.fc = "tcp:" + LOOP.getHostAddress() + ":" + RoverSitl.serial1Port(INSTANCE);
            o.outputs = null; // SITL's throttle is output 3, the real front diff's
            RoverPi pi = new RoverPi(o, FcWires.open(o.fc)).start();
            ControlLink pc = new ControlLink(config, LOOP, pi.link().localPort(), 0);
            Thread pump = null;
            try {
                pc.start();
                until(() -> pc.getState() == ControlLink.State.READY && pc.getFcInfo() != null, 20_000, "the PC's link READY");
                DriveInput drive = new DriveInput(port(pc), DriveInput.Layout.DEFAULT, MonoClock::ms, pc::nextRoverSeq);
                pc.setRoverStateSink(drive::onRoverState);
                until(() -> pi.link().roverAware(), 8000, "the PC's own hello");
                until(() -> pi.sticks().mapKnown(), 10_000, "the stick map read from ArduRover");
                PadMapper mapper = new PadMapper();
                pumping = true;
                pump = new Thread(() -> {
                    while (pumping) {
                        short[] f = drive.tick(mapper.next(pad, MonoClock.ms()));
                        if (f != null) pc.sendRc(f);
                        try {
                            Thread.sleep(20);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                }, "sitlPad");
                pump.setDaemon(true);
                pump.start();
                until(() -> drive.freshState() != null, 5000, "the rover's state at the PC");
                assertTrue(drive.setLock(false), "UNLOCK from the screen");
                until(() -> !pi.lock().locked(), 5000, "unlocked");
                assertTrue(sitl.awaitPreArm(90_000), "pre-arm: " + texts);
                sitl.awaitReady(90_000);
                until(() -> {
                    RoverDriveWire.State d = RoverDriveWire.State.of(drive.freshState());
                    return d != null && d.has(RoverDriveWire.FLAG_POSITION_OK);
                }, 20_000, "the rover reports a position");

                // the pad: Menu held a second - ARM, then MANUAL asked (round 4: no GO)
                hold(PadState.rest().press(PadState.MENU, true), 1300);
                hold(PadState.rest(), 300);
                until(() -> armed && mode == RoverRules.MODE_MANUAL, 8000, "armed and in MANUAL by the pad");
                until(() -> drive.modeNow() == RoverRules.MODE_MANUAL && drive.driveModeOffered(), 5000, "MANUAL at the PC");
                say("pad: armed, MANUAL");
                Thread.sleep(1200); // past the Pi's guard after a session's HOLD

                // the left-stick click (round 4): SPEED, the simulator's own mode the judge
                hold(PadState.rest().press(PadState.LEFT_THUMB, true), 100);
                hold(PadState.rest(), 100);
                until(() -> mode == RoverRules.MODE_ACRO, 5000, "SPEED (ACRO) at the simulator");
                until(() -> drive.modeNow() == RoverRules.MODE_ACRO && drive.modeAsked() < 0, 5000, "SPEED reported at the PC");
                assertNull(drive.modeRefusal(MonoClock.ms()), "nothing refused");
                say("left-stick click: SPEED at the simulator and the PC");
                hold(PadState.rest().with(PadState.RIGHT_TRIGGER, 0.7f), 0);
                until(() -> out3 > 1530, 8000, "the throttle output in SPEED (output 3): " + out3);
                say("throttle in SPEED: output 3 at " + out3);
                // off centre: nothing asked
                hold(PadState.rest().with(PadState.RIGHT_TRIGGER, 0.4f).press(PadState.LEFT_THUMB, true), 100);
                hold(PadState.rest().with(PadState.RIGHT_TRIGGER, 0.4f), 200);
                assertEquals("MANUAL: release the trigger", drive.modeRefusal(MonoClock.ms()));
                assertEquals(RoverRules.MODE_ACRO, mode, "still SPEED");
                hold(PadState.rest(), 1500);
                hold(PadState.rest().press(PadState.LEFT_THUMB, true), 100);
                hold(PadState.rest(), 100);
                until(() -> mode == RoverRules.MODE_MANUAL && drive.modeNow() == RoverRules.MODE_MANUAL, 5000, "MANUAL again");
                say("off centre: nothing asked; at rest: MANUAL again");

                // the driving settings, set and reported back
                DriveSettings settings = new DriveSettings(drive);
                until(() -> settings.reported() != null, 3000, "the driving entry");
                assertTrue(settings.setAutoKmh(7)); // round 4: no hand limit
                until(() -> settings.reported().autoLimitX10 == 70, 3000, "self limit 7 km/h");
                assertFalse(settings.pressDriveBack());
                assertTrue(settings.pressDriveBack());
                until(() -> settings.reported().waitS == RoverDriveWire.OFFERED_WAIT_S, 3000, "drive back after 30 s");
                assertTrue(settings.pressDriveBack());
                until(() -> settings.reported().waitS == RoverDriveWire.WAIT_NEVER, 3000, "drive back off");
                say("self limit 7 km/h and drive back on, off: reported back");

                // round 4: View held does nothing to a rover the driver drives; Menu held 1 s disarms
                hold(PadState.rest().press(PadState.VIEW, true), 2400);
                hold(PadState.rest(), 200);
                assertTrue(armed, "View held: still armed (only Menu disarms)");
                hold(PadState.rest().press(PadState.MENU, true), 1300);
                hold(PadState.rest(), 200);
                until(() -> !armed, 5000, "disarmed by Menu held");
                say("View held: nothing; Menu held 1 s: disarmed");
            } finally {
                pumping = false;
                if (pump != null) pump.join(2000);
                pc.close();
                pi.close();
            }
        }
    }

    /** As MainWindow's roverPort. */
    static RoverLinkPort port(ControlLink link) {
        return new RoverLinkPort() {
            @Override
            public boolean send(byte packetId, byte[] payload) {
                return link.sendRover(packetId, payload);
            }

            @Override
            public boolean stop() {
                return link.sendFcCommand(FcCommand.mode(RoverRules.MODE_HOLD));
            }

            @Override
            public boolean go() {
                return link.sendFcCommand(FcCommand.mode(RoverRules.MODE_MANUAL));
            }

            @Override
            public int mode() {
                FcTelemetry t = link.getTelemetry();
                FcTelemetry.Status st = t.getStatus();
                return st != null && MonoClock.ms() - st.receivedAt() < RcSession.FC_ARMED_FRESH_MS ? t.getArduMode() : -1;
            }

            @Override
            public boolean isGroundVehicle() {
                return link.isGroundVehicle();
            }

            @Override
            public boolean stickMode(int m) {
                return link.sendRoverStickMode(m);
            }

            @Override
            public ModeAnswer modeAnswer() {
                FcTelemetry.CommandAck a = link.getTelemetry().getLastCommandAck();
                return a == null || a.command() != 176 ? null : new ModeAnswer(a.result(), a.receivedAt());
            }
        };
    }
}
