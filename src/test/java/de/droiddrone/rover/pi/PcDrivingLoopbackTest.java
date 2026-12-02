package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.common.FcCommand;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.RcSession;
import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.DriveSettings;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.pc.rover.PadMapper;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.RoverLinkPort;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.testing.Waits;

import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The PC's driving end to end against the real Pi program on loopback, its Pixhawk a made-up ArduRover with a GPS when
 * told: the pad's state through PadMapper and DriveInput, the PC's own ControlLink (the port below does what
 * MainWindow's roverPort does), the Pi's mode rule, the Pixhawk's mode - and back as the screen's words.
 */
class PcDrivingLoopbackTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    @TempDir
    Path state;
    FakeArduRover rover;
    MissionFakeWire wire;
    RoverPi pi;
    ControlLink pc;
    DriveInput drive;
    final PadMapper mapper = new PadMapper();
    /** The pad as the pilot holds it; the frame pump reads it every 20 ms (null: the pad unplugged). */
    volatile PadState pad = PadState.rest();
    /** Set: this throttle goes out instead of the pad's (a frame the PC's own check never saw). */
    volatile int throttleOnTheWire = -1;
    volatile boolean pumping;
    Thread pump;

    /** What MainWindow's roverPort does with the link: the same calls. */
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
            public boolean stickMode(int mode) {
                return link.sendRoverStickMode(mode);
            }

            @Override
            public ModeAnswer modeAnswer() {
                FcTelemetry.CommandAck a = link.getTelemetry().getLastCommandAck();
                return a == null || a.command() != 176 ? null : new ModeAnswer(a.result(), a.receivedAt());
            }

            @Override
            public FcTelemetry telemetry() {
                return link.getTelemetry();
            }
        };
    }

    void up() throws Exception {
        Files.writeString(state.resolve(RoverLock.FILE), "unlocked");
        Files.writeString(state.resolve(RoverPi.LIMIT_FILE), "100");
        PcConfig config = PcConfig.defaults();
        rover = new FakeArduRover();
        wire = new MissionFakeWire(rover);
        RoverPi.Options o = new RoverPi.Options();
        o.bind = LOOP;
        o.allowAnyNetwork = true;
        o.port = 0;
        o.key = config.getKey();
        o.stateDir = state;
        o.outputs = null;
        o.name = "RoverAlpha";
        pi = new RoverPi(o, wire).start();
        pc = new ControlLink(config, LOOP, pi.link().localPort(), 0);
        pc.start();
        Waits.waitFor(() -> pc.getState() == ControlLink.State.READY, 10_000, "the link READY");
        drive = new DriveInput(port(pc), DriveInput.Layout.DEFAULT, MonoClock::ms, pc::nextRoverSeq);
        pc.setRoverStateSink(drive::onRoverState);
        Waits.waitFor(() -> pi.link().roverAware(), 8000, "the PC's own hello taken");
        Waits.waitFor(() -> pc.isGroundVehicle() && pc.getTelemetry().getPhonePcBuild() == RoverPi.PHONE_LEVEL, 8000, "the PC knows a rover");
        pumping = true;
        pump = new Thread(() -> {
            while (pumping) {
                PadState p = pad;
                short[] f = drive.tick(p == null ? null : mapper.next(p, MonoClock.ms()));
                if (f != null) {
                    int t = throttleOnTheWire;
                    if (t > 0) f[3] = (short) t;
                    pc.sendRc(f);
                }
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "testPad");
        pump.setDaemon(true);
        pump.start();
        Waits.waitFor(() -> pi.sticks().frames() > 5, 5000, "the pad's frames at the Pi");
    }

    @AfterEach
    void down() throws Exception {
        pumping = false;
        if (pump != null) pump.join(2000);
        if (pc != null) pc.close();
        if (pi != null) pi.close();
        if (wire != null) wire.close();
        if (rover != null) {
            assertEquals(0, rover.badStickFields.get());
            rover.close();
        }
    }

    /** Armed in MANUAL, as after ARM and GO, the PC knowing it. */
    void drivingInManual() throws Exception {
        rover.mode = RoverRules.MODE_MANUAL;
        rover.armed = true;
        rover.heartbeat();
        Waits.waitFor(() -> drive.driveModeOffered() && drive.modeNow() == RoverRules.MODE_MANUAL, 5000, "MANUAL, armed, at the PC");
    }

    void dpadUp() throws Exception {
        pad = PadState.rest().press(PadState.LEFT_THUMB, true);
        Thread.sleep(80);
        pad = PadState.rest();
        Thread.sleep(40);
    }

    long asks(int mode) {
        return rover.commands(176).stream().filter(c -> Math.round(c.param2) == mode).count();
    }

    @Test
    void speedAndBackByThePadsButtonTheScreenShowingWhatTheRoverReports() throws Exception {
        up();
        wire.gps = true;
        Waits.waitFor(() -> pi.positionOk(), 3000, "a position at the Pi");
        drivingInManual();
        Thread.sleep(1100); // past the Pi's guard after a session's HOLD
        dpadUp();
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_ACRO, 3000, "SPEED at the Pixhawk");
        Waits.waitFor(() -> drive.modeNow() == RoverRules.MODE_ACRO && drive.modeAsked() < 0, 3000, "SPEED reported at the PC");
        assertEquals("SPEED", drive.note(MonoClock.ms()));
        assertNull(drive.modeRefusal(MonoClock.ms()));
        // the sticks drive in SPEED
        pad = PadState.rest().with(PadState.RIGHT_TRIGGER, 0.2f);
        Waits.waitFor(() -> rover.lastOverride() != null && rover.lastOverride().chan2_raw > 1550, 3000, "throttle in SPEED");
        // off centre: the PC asks nothing
        long manualAsks = asks(RoverRules.MODE_MANUAL);
        pad = PadState.rest().with(PadState.RIGHT_TRIGGER, 0.2f).press(PadState.LEFT_THUMB, true);
        Thread.sleep(80);
        pad = PadState.rest().with(PadState.RIGHT_TRIGGER, 0.2f);
        Thread.sleep(300);
        assertEquals(manualAsks, asks(RoverRules.MODE_MANUAL), "nothing asked with the throttle on");
        assertEquals("MANUAL: centre sticks", drive.modeRefusal(MonoClock.ms()));
        assertEquals(RoverRules.MODE_ACRO, rover.mode);
        // at rest: back to MANUAL
        pad = PadState.rest();
        Thread.sleep(200);
        dpadUp();
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_MANUAL && drive.modeNow() == RoverRules.MODE_MANUAL, 3000, "MANUAL again");
    }

    @Test
    void thePisRefusalReachesTheScreenInWords() throws Exception {
        up();
        wire.gps = true;
        Waits.waitFor(() -> pi.positionOk(), 3000, "a position at the Pi");
        drivingInManual();
        Thread.sleep(1100);
        // the PC's sticks at rest, but the frames on the wire carry throttle: the Pi's own rule refuses
        throttleOnTheWire = 1650;
        Thread.sleep(200);
        assertTrue(drive.askDriveMode(RoverRules.MODE_ACRO, "Screen"));
        Waits.waitFor(() -> drive.modeRefusal(MonoClock.ms()) != null, 3000, "an answer");
        assertEquals("SPEED refused: sticks not at rest", drive.modeRefusal(MonoClock.ms()));
        assertEquals(0, asks(RoverRules.MODE_ACRO), "never reached the Pixhawk");
        assertEquals(RoverRules.MODE_MANUAL, rover.mode);
    }

    @Test
    void noGpsNoSpeedAndTheScreenSaysSo() throws Exception {
        up();
        drivingInManual();
        Thread.sleep(1100);
        dpadUp();
        Thread.sleep(300);
        assertEquals("SPEED: needs GPS", drive.modeRefusal(MonoClock.ms()), "the rover's own word: no position");
        assertEquals(0, asks(RoverRules.MODE_ACRO));
        // past the PC (as an older PC would ask): the Pi refuses it as well
        PcHello.rawCommand(pc, pi, FcCommand.mode(RoverRules.MODE_ACRO));
        Waits.waitFor(() -> pc.getTelemetry().getLastCommandAck() != null && pc.getTelemetry().getLastCommandAck().result() == 2, 3000, "DENIED");
        assertEquals(0, asks(RoverRules.MODE_ACRO));
        assertEquals(RoverRules.MODE_MANUAL, rover.mode);
    }

    @Test
    void theLimitsAndDriveBackSetOnTheRoverAndShownAsItReports() throws Exception {
        up();
        DriveSettings settings = new DriveSettings(drive);
        Waits.waitFor(() -> settings.reported() != null, 3000, "the rover's driving entry at the PC");
        assertEquals(RoverDriveWire.DEFAULT_HAND_LIMIT_X10, settings.reported().handLimitX10);
        assertEquals(RoverDriveWire.WAIT_NEVER, settings.reported().waitS, "driving back off on a new rover");
        assertTrue(settings.setHandKmh(12));
        Waits.waitFor(() -> pi.drive().handLimitX10() == 120, 3000, "the hand limit on the Pi");
        Waits.waitFor(() -> settings.reported().handLimitX10 == 120, 3000, "and reported back");
        assertTrue(settings.setAutoKmh(8));
        Waits.waitFor(() -> pi.drive().autoLimitX10() == 80 && settings.reported().autoLimitX10 == 80, 3000, "the self-driving limit");
        // driving back: two presses, then 30 s; longer; off
        assertFalse(settings.pressDriveBack());
        Thread.sleep(300);
        assertEquals(RoverDriveWire.WAIT_NEVER, pi.drive().waitS(), "one press switches nothing on");
        assertTrue(settings.pressDriveBack());
        Waits.waitFor(() -> pi.drive().waitS() == 30 && settings.reported().waitS == 30, 3000, "30 s");
        assertTrue(settings.stepWait(1));
        Waits.waitFor(() -> pi.drive().waitS() == 45 && settings.reported().waitS == 45, 3000, "45 s");
        assertTrue(settings.pressDriveBack());
        Waits.waitFor(() -> pi.drive().waitS() == RoverDriveWire.WAIT_NEVER && !DriveSettings.driveBackOn(settings.reported()), 3000, "off");
        assertNull(drive.refusal(MonoClock.ms()), "nothing refused");
        // every number from the link's one source: the Pi took each
        assertTrue(pi.link().roverAware());
    }

    @Test
    void thePadUnpluggedStopsTheFramesTheRoverHoldsAndThePcSaysSo() throws Exception {
        up();
        drivingInManual();
        pad = PadState.rest().with(PadState.RIGHT_TRIGGER, 0.3f);
        Waits.waitFor(() -> rover.lastOverride() != null && rover.lastOverride().chan2_raw > 1550, 3000, "driving");
        pad = null; // unplugged: one centred frame, then none
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_HOLD, 3000, "the Pi's link-loss rule: HOLD");
        assertEquals(1500, rover.lastOverride().chan2_raw, "neutral");
        Waits.waitFor(() -> {
            DriveSettings.Banner b = DriveSettings.linkLoss(RoverDriveWire.State.of(drive.freshState()));
            return b != null && b.text().equals("LINK LOST - HOLDING");
        }, 3000, "the rover's phase at the PC, large");
    }

    /** A TX16S as EdgeTX shows it: steering axis 0, throttle axis 2, ARM switch axis 4, SPEED switch button 3. */
    static final de.droiddrone.pc.rover.RadioControls TX = de.droiddrone.pc.rover.RadioControls.parse(
            "steer=a0+;throttle=a2+;arm=a4+;speed=b3+");
    static final de.droiddrone.pc.Joystick.Info TX16S = new de.droiddrone.pc.Joystick.Info(2, "EdgeTX Radiomaster TX16S Joystick", "tx");
    volatile float[] radioAxes;

    @Test
    void theRadioArmsAndDrivesAndUnpluggedTheFramesStopAndThePiHolds() throws Exception {
        up();
        pumping = false; // the pad's pump off: the radio drives through RoverDriving here
        pump.join(2000);
        de.droiddrone.pc.rover.GamepadInput.Source noPads = new de.droiddrone.pc.rover.GamepadInput.Source() {
            @Override
            public java.util.List<de.droiddrone.pc.Joystick.Info> pads() {
                return java.util.List.of();
            }

            @Override
            public PadState read(de.droiddrone.pc.Joystick.Info pad) {
                return null;
            }

            @Override
            public boolean isPad(de.droiddrone.pc.Joystick.Info device) {
                return false;
            }
        };
        de.droiddrone.pc.rover.RoverDriving driving = new de.droiddrone.pc.rover.RoverDriving(port(pc), drive,
                new de.droiddrone.pc.rover.GamepadInput(noPads), () -> de.droiddrone.pc.rover.RoverDriving.Pick.AUTO, MonoClock::ms);
        de.droiddrone.pc.rover.RoverSettings settings = de.droiddrone.pc.rover.RoverSettings.inMemory();
        settings.radio(TX);
        driving.settings(settings);
        radioAxes = new float[]{0, 0, 0, 0, -1f, 0, 0, 0}; // at rest, ARM off
        java.util.concurrent.atomic.AtomicInteger framesOut = new java.util.concurrent.atomic.AtomicInteger();
        pumping = true;
        Thread radioThread = new Thread(() -> {
            while (pumping) {
                float[] a = radioAxes;
                de.droiddrone.pc.Joystick.State st = a == null ? null : new de.droiddrone.pc.Joystick.State(a.clone(), new boolean[24]);
                de.droiddrone.pc.rover.RoverDriving.Out o = driving.poll(st, a == null ? null : TX16S);
                if (o != null && o.frame() != null) {
                    pc.sendRc(o.frame());
                    framesOut.incrementAndGet();
                }
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "testRadio");
        radioThread.setDaemon(true);
        radioThread.start();
        pump = radioThread;
        Waits.waitFor(() -> framesOut.get() > 20 && pi.sticks().frames() > 20, 5000, "the radio's frames at the Pi");
        Thread.sleep(300);
        float[] armed = radioAxes.clone();
        armed[4] = 1f; // the ARM switch on, sticks at rest
        radioAxes = armed;
        Waits.waitFor(() -> rover.armed, 5000, "armed by the radio's ARM switch");
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_MANUAL, 5000, "MANUAL by itself after the ARM");
        Thread.sleep(400); // a centred frame after the change into MANUAL
        float[] forward = armed.clone();
        forward[2] = 0.5f; // throttle stick up half
        radioAxes = forward;
        Waits.waitFor(() -> rover.lastOverride() != null && rover.lastOverride().chan2_raw > 1550, 3000, "driving forward (40 % limit)");
        int sent = framesOut.get();
        long unplugged = FcLink.now();
        radioAxes = null; // the radio unplugged
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_HOLD, 3000, "the Pi's link-loss rule: HOLD");
        long holdMs = FcLink.now() - unplugged;
        assertTrue(holdMs <= 2000, "HOLD " + holdMs + " ms after the radio went");
        assertEquals(1500, rover.lastOverride().chan2_raw, "neutral");
        Thread.sleep(500);
        assertTrue(framesOut.get() - sent <= 2, "one centred frame, then none: " + (framesOut.get() - sent));
    }
}
