package de.droiddrone.pc.rover.setup;

import de.droiddrone.common.FcCommand;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.RcSession;
import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.PadMapper;
import de.droiddrone.pc.rover.PadReading;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.RoverLinkPort;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;

import java.net.InetAddress;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Round 8: the setup's own link to the new rover, built as the window builds a rover's connection (MainWindow's
 * roverPort / roverDriving / connect): the app's ControlLink (its hello, ROVER_SET, stick frames), an RcSession with the
 * rover's ARM gate on AUX1 (frames only from centred sticks, ARM only centred), a DriveInput (Menu held 1 s arms and
 * disarms, SET_DISARM again until taken) fed by the pad's own mapping (PadMapper) every 20 ms - the pad being the
 * check's, held by {@link #pad}. Its own link because the guide is modal (no CONNECT in the main window meanwhile) and
 * the check must own the frames for the cut. A rover the main window holds a live session with refuses this one
 * (the Pi's take-over rule): CONNECT then says so.
 */
public final class AppBench implements RoverBench {
    /** Where the rover is: its name, address and link port. */
    public record Target(String name, InetAddress ip, int port) {}

    /** The stick frames' pace, as the joystick thread's. */
    static final long TICK_MS = 20;
    /** The rover's ARM channel (AUX1, frame index 4: the Pi's arm-index), as MainWindow.ROVER_ARM_INDEX. */
    static final int ARM_INDEX = 4;

    private final PcConfig config;
    private final Supplier<Target> target;
    private final Consumer<String> events;
    private final PadMapper mapper = new PadMapper();
    private volatile PadState pad = PadState.rest();
    private volatile boolean frames = true;
    private volatile ControlLink link;
    private volatile DriveInput drive;
    private volatile RcSession session;
    private volatile Thread ticker;

    /**
     * @param target where the rover is (null result: none known yet)
     * @param events the link's and the rules' lines (the app log)
     */
    public AppBench(PcConfig config, Supplier<Target> target, Consumer<String> events) {
        this.config = config;
        this.target = target;
        this.events = events == null ? l -> { } : events;
    }

    @Override
    public synchronized String connect(long timeoutMs) throws InterruptedException {
        if (connected()) return null;
        close();
        Target t = target == null ? null : target.get();
        if (t == null || t.ip() == null) return "No rover yet: install its Pi first (PI INSTALL finds it by its name).";
        ControlLink l = new ControlLink(config, t.ip(), t.port(), 0);
        l.setRoverNamed(true); // the setup's link is a rover's: the hello goes before its Pixhawk is known
        l.setEvents(events);
        DriveInput d = new DriveInput(port(l), new DriveInput.Layout(0, PcConfig.THROTTLE_INDEX, ARM_INDEX, -1), MonoClock::ms, l::nextRoverSeq);
        d.source("Setup");
        l.setRoverStateSink(d::onRoverState);
        l.setVideoListener(video, false); // the rover's picture, counted (PICTURE); the Pi sends its camera's H.264 as it is
        RcSession s = new RcSession(l, null, events, null);
        s.setArduArmGate(ARM_INDEX, -1, () -> true); // as MainWindow gives a rover's link: ARM only from centred sticks
        try {
            l.start();
        } catch (java.io.IOException | RuntimeException e) {
            l.close();
            return "No link: " + e.getMessage();
        }
        link = l;
        drive = d;
        session = s;
        pad = PadState.rest();
        frames = true;
        Thread th = new Thread(this::tick, "roverSetupSticks");
        th.setDaemon(true);
        ticker = th;
        th.start();
        long end = MonoClock.ms() + timeoutMs;
        while (MonoClock.ms() < end) {
            if (connected()) return null;
            Thread.sleep(50);
        }
        String why = l.getState() != ControlLink.State.READY ? t.name() + " does not answer (on, on Tailscale, the same link key? "
                + "Connected in the main window? Then DISCONNECT there first.)"
                : !l.isGroundVehicle() ? t.name() + " answers, but not as a rover."
                : !l.roverHelloAnswered() ? t.name() + " answers, but takes no commands from this PC yet."
                : t.name() + " sends no rover state.";
        close();
        return why;
    }

    private void tick() {
        Thread me = Thread.currentThread();
        while (ticker == me) {
            long now = MonoClock.ms();
            DriveInput d = drive;
            RcSession s = session;
            if (d != null && s != null) {
                PadReading r = mapper.next(pad, now);
                short[] f = d.tick(r);
                if (frames && f != null) s.onStandIn(f);
            }
            try {
                Thread.sleep(TICK_MS);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    /** The rover's video on this link: whole frames counted (a frame's first fragment), the stream's size. */
    private final java.util.concurrent.atomic.AtomicInteger frameCount = new java.util.concurrent.atomic.AtomicInteger();
    private volatile int videoWidth, videoHeight;
    private final ControlLink.VideoListener video = new ControlLink.VideoListener() {
        @Override
        public void onVideoConfig(int width, int height, boolean hevc, boolean frontCamera, byte[] codecConfig) {
            videoWidth = width;
            videoHeight = height;
        }

        @Override
        public void onVideoFragment(boolean keyFrame, short frameNum, int offset, int frameSize, byte[] buf, int dataOffset, int length) {
            if (offset == 0) frameCount.incrementAndGet();
        }
    };

    @Override
    public boolean ask(int item, int value) {
        DriveInput d = drive;
        if (d == null || !connected()) return false;
        d.sets().request(item, value, MonoClock.ms());
        return true;
    }

    @Override
    public int answer(int item) {
        DriveInput d = drive;
        de.droiddrone.pc.rover.RoverSets.Outcome o = d == null ? null : d.sets().outcome();
        return o == null || o.item() != item ? -1 : o.result();
    }

    @Override
    public Picture picture(long ms) throws InterruptedException {
        if (link == null) return null;
        int before = frameCount.get();
        Thread.sleep(ms);
        return new Picture(frameCount.get() - before, videoWidth, videoHeight, ms);
    }

    @Override
    public String name() {
        Target t = target == null ? null : target.get();
        return t == null || t.name() == null ? "the rover" : t.name();
    }

    @Override
    public boolean connected() {
        ControlLink l = link;
        DriveInput d = drive;
        return l != null && d != null && l.getState() == ControlLink.State.READY && l.isGroundVehicle() && l.roverHelloAnswered()
                && d.freshState() != null;
    }

    @Override
    public RoverWire.State state() {
        DriveInput d = drive;
        return d == null ? null : d.freshState();
    }

    @Override
    public int mode() {
        ControlLink l = link;
        if (l == null) return -1;
        FcTelemetry t = l.getTelemetry();
        FcTelemetry.Status st = t.getStatus();
        return st != null && MonoClock.ms() - st.receivedAt() < RcSession.FC_ARMED_FRESH_MS ? t.getArduMode() : -1;
    }

    @Override
    public void pad(PadState p) {
        pad = p == null ? PadState.rest() : p;
    }

    @Override
    public void frames(boolean on) {
        frames = on;
    }

    @Override
    public void disarm() {
        DriveInput d = drive;
        if (d != null) d.disarm("Setup");
    }

    @Override
    public synchronized void close() {
        Thread th = ticker;
        ticker = null;
        if (th != null) {
            th.interrupt();
            try {
                th.join(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        ControlLink l = link;
        link = null;
        drive = null;
        session = null;
        if (l != null) l.close();
    }

    /** As MainWindow.roverPort, without the self-driving box (the setup starts none). */
    private RoverLinkPort port(ControlLink l) {
        return new RoverLinkPort() {
            @Override
            public boolean send(byte packetId, byte[] payload) {
                return l.sendRover(packetId, payload);
            }

            @Override
            public boolean stop() {
                return l.sendFcCommand(FcCommand.mode(RoverRules.MODE_HOLD));
            }

            @Override
            public boolean go() {
                return l.sendFcCommand(FcCommand.mode(RoverRules.MODE_MANUAL));
            }

            @Override
            public int mode() {
                return AppBench.this.mode();
            }

            @Override
            public boolean isGroundVehicle() {
                return l.isGroundVehicle();
            }

            @Override
            public boolean stickMode(int mode) {
                return l.sendRoverStickMode(mode);
            }

            @Override
            public ModeAnswer modeAnswer() {
                FcTelemetry.CommandAck a = l.getTelemetry().getLastCommandAck();
                return a == null || a.command() != 176 ? null : new ModeAnswer(a.result(), a.receivedAt());
            }

            @Override
            public FcTelemetry telemetry() {
                return l.getTelemetry();
            }

            @Override
            public void event(String line) {
                events.accept(line);
            }
        };
    }
}
