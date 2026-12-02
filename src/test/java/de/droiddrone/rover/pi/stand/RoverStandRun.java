package de.droiddrone.rover.pi.stand;

import de.droiddrone.common.FcInfo;
import de.droiddrone.pc.ArmSwitch;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.RcSession;
import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.GamepadInput;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverLinkPort;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.Reader;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.function.BooleanSupplier;

/**
 * The rover on its stand (wheels free), driven through the REAL PC classes as the app drives it - ControlLink with its
 * rover hello, RcSession with the PC's rover rules, DriveInput / RoverDriving / GamepadInput fed made-up pad readings in
 * place of GLFW (the same code path as the owner's pad, minus the hardware) - step by step, printing what each step did
 * and what ROVER_STATE and the telemetry showed, with times. Test sources only: never shipped.
 * <pre>
 * gradlew roverStand -Pargs="--pi &lt;address&gt; --port 6286 --key-file &lt;file with key=...&gt; --steps connect,unlock,arm,... --log stand.log"
 * </pre>
 * Steps: connect | unlock | lock | state | arm-offcentre | arm | view | disarm | steer | throttle=&lt;pct&gt;,&lt;ms&gt; |
 * reverse=&lt;pct&gt;,&lt;ms&gt; | limit=&lt;pct&gt; | front=on|off | rear=on|off | lights=on|off | interlock | aim |
 * linkcut=&lt;ms&gt; | video=&lt;s&gt; | watch=&lt;s&gt; | sleep=&lt;ms&gt;. Round 4 (the pilot: no STOP, no GO for the driver, no gear):
 * "view" checks that View's tap and hold leave the driver's MANUAL alone; "disarm" is Menu held 1 s.
 * <p>
 * Safety: throttle and reverse at most 20 % for at most 2 s, and only while ROVER_STATE shows the diffs at an end and
 * FLAG_THROTTLE_BLOCKED clear; any failure, exception or Ctrl-C: the pad at rest, STOP, DISARM (SET_DISARM), then
 * closed; a watchdog does the same when a step runs 2 s past its time. The pad is always let go at the end of a step.
 * <p>
 * The PC's packets go through a small relay in this program, so {@code linkcut} can stop EVERYTHING from the PC (pings,
 * sticks, all) for a while - the rover sees a dead PC.
 */
public final class RoverStandRun implements AutoCloseable {
    static final int MAX_PCT = 20;
    static final long MAX_MS = 2000, OVERRUN_MS = 2000;
    static final Joystick.Info PAD = new Joystick.Info(0, "stand pad", "stand-run");

    private final PrintWriter log;
    private final long t0 = MonoClock.ms();
    private final InetSocketAddress pi;
    private final String key;
    private Relay relay;
    private ControlLink link;
    private RcSession session;
    private DriveInput drive;
    private RoverDriving driving;
    private volatile PadState pad = PadState.rest();
    private volatile boolean padOn, padPaused, closed;
    private Thread padThread, watchdog;
    private volatile long stepDeadline = Long.MAX_VALUE;
    private volatile String stepName = "";
    private volatile RoverWire.State state;
    private volatile long stateAt;
    private int failures;
    // video, packet level
    private volatile int videoConfigs, videoFragments, videoKeyFragments;
    private volatile long videoBytes, videoFirstAt;
    private volatile String videoCodec = "-";
    /** The step's StartVideo (restartVideo) and the first VideoInitialFrame / key frame fragment after it (0: none). */
    private volatile long videoAskedAt, videoConfigAt, videoKeyAt;

    public RoverStandRun(InetSocketAddress pi, String key, PrintWriter log) {
        this.pi = pi;
        this.key = key;
        this.log = log;
    }

    // ------------------------------------------------------------------ printing

    void say(String line) {
        String l = String.format("%7.2f s  %s", (MonoClock.ms() - t0) / 1000.0, line);
        System.out.println(l);
        if (log != null) {
            log.println(l);
            log.flush();
        }
    }

    static String flags(RoverWire.State s) {
        if (s == null) return "-";
        List<String> f = new ArrayList<>();
        if (s.has(RoverWire.FLAG_LOCKED)) f.add("LOCKED");
        if (s.has(RoverWire.FLAG_FC_LINK)) f.add("FC");
        if (s.has(RoverWire.FLAG_ARMED)) f.add("ARMED");
        if (s.has(RoverWire.FLAG_THROTTLE_BLOCKED)) f.add("THROTTLE_BLOCKED");
        if (s.has(RoverWire.FLAG_CAMERA)) f.add("CAMERA");
        if (s.has(RoverWire.FLAG_GIMBAL)) f.add("GIMBAL");
        return String.join("|", f);
    }

    static String pos(int p) {
        return switch (p) {
            case RoverWire.POS_OFF -> "off";
            case RoverWire.POS_ON -> "on";
            case RoverWire.POS_BETWEEN -> "BETWEEN";
            default -> "?";
        };
    }

    String stateLine() {
        RoverWire.State s = state;
        if (s == null) return "no ROVER_STATE";
        return "state " + flags(s) + ", mode " + RoverRules.modeName(mode()) + ", aux front " + pos(s.aux[0]) + " rear " + pos(s.aux[1])
                + " lights " + pos(s.aux[3]) + ", out1-6 " + java.util.Arrays.toString(s.servoUs)
                + ", limit " + s.throttleLimitPct + " %, set " + s.lastSetSeq + "=" + s.lastSetResult + ", sticks " + s.stickAgeMs + " ms old"
                + ", gimbal " + s.gimbalYawCd / 100.0 + "/" + s.gimbalPitchCd / 100.0 + " deg zoom " + s.zoomX10 / 10.0;
    }

    String telemetryLine() {
        FcTelemetry t = link.getTelemetry();
        FcTelemetry.Status st = t.getStatus();
        return "telemetry: mode " + t.getArduMode() + (st == null ? "" : st.armed() ? " ARMED" : " disarmed") + ", app " + t.getPhoneAppVersion();
    }

    int mode() {
        FcTelemetry t = link.getTelemetry();
        FcTelemetry.Status st = t.getStatus();
        return st != null && MonoClock.ms() - st.receivedAt() < RcSession.FC_ARMED_FRESH_MS ? t.getArduMode() : -1;
    }

    // ------------------------------------------------------------------ the PC, as the app makes it

    void connectPc(boolean hello) throws IOException {
        relay = new Relay(pi);
        PcConfig config = PcConfig.load(null);
        config.set("key", key);
        link = new ControlLink(config, InetAddress.getLoopbackAddress(), relay.pcSidePort(), 0);
        if (!hello) link.setRoverHello(false);
        link.setVideoListener(new ControlLink.VideoListener() {
            @Override
            public void onVideoConfig(int width, int height, boolean hevc, boolean frontCamera, byte[] codecConfig) {
                videoConfigs++;
                if (videoAskedAt != 0 && videoConfigAt == 0) videoConfigAt = MonoClock.ms();
                videoCodec = (hevc ? "H.265 " : "H.264 ") + width + "x" + height;
            }

            @Override
            public void onVideoFragment(boolean keyFrame, short frameNum, int offset, int frameSize, byte[] buf, int dataOffset, int length) {
                if (videoFirstAt == 0) videoFirstAt = MonoClock.ms();
                if (keyFrame && offset == 0 && videoAskedAt != 0 && videoKeyAt == 0) videoKeyAt = MonoClock.ms();
                videoFragments++;
                if (keyFrame) videoKeyFragments++;
                videoBytes += length;
            }
        }, true);
        RoverLinkPort port = new RoverLinkPort() {
            @Override
            public boolean send(byte packetId, byte[] payload) {
                return link.sendRover(packetId, payload);
            }

            @Override
            public boolean stop() {
                return link.sendFcCommand(de.droiddrone.common.FcCommand.mode(RoverRules.MODE_HOLD));
            }

            @Override
            public boolean go() {
                return link.sendFcCommand(de.droiddrone.common.FcCommand.mode(RoverRules.MODE_MANUAL));
            }

            @Override
            public int mode() {
                return RoverStandRun.this.mode();
            }

            @Override
            public boolean isGroundVehicle() {
                return link.isGroundVehicle();
            }

            @Override
            public void event(String line) {
                say("  pc: " + line);
            }
        };
        drive = new DriveInput(port, DriveInput.Layout.DEFAULT, MonoClock::ms);
        GamepadInput pads = new GamepadInput(new GamepadInput.Source() {
            @Override
            public List<Joystick.Info> pads() {
                return List.of(PAD);
            }

            @Override
            public PadState read(Joystick.Info p) {
                return pad;
            }

            @Override
            public boolean isPad(Joystick.Info device) {
                return device != null && device.sameDevice(PAD);
            }
        });
        driving = new RoverDriving(port, drive, pads, () -> RoverDriving.Pick.PAD, MonoClock::ms);
        link.setRoverStateSink(s -> {
            state = s;
            stateAt = MonoClock.ms();
            drive.onRoverState(s);
        });
        link.start();
        // the RC session as the app makes it for an ArduPilot vehicle with ARM on AUX1 (frame index 4)
        session = new RcSession(link, config.createMapper(), m -> say("  rc: " + m), ArmSwitch.parse(config.getString(ArmSwitch.KEY)));
        session.setArduArmGate(4, -1, () -> {
            FcTelemetry.Status st = link.getTelemetry().getStatus();
            return link.getTelemetry().fromArduPilot() || st != null && st.isArduPilot();
        });
        padOn = true;
        padThread = new Thread(this::padLoop, "standPad");
        padThread.setDaemon(true);
        padThread.start();
        watchdog = new Thread(this::watchdogLoop, "standWatchdog");
        watchdog.setDaemon(true);
        watchdog.start();
    }

    /** The app's joystick loop: 50 polls a second, the pad's frame through the RC session's rules. */
    private void padLoop() {
        while (padOn) {
            try {
                if (!padPaused) {
                    RoverDriving.Out out = driving.poll(null, null);
                    if (out != null) {
                        if (out.frame() != null) session.onStandIn(out.frame());
                        else session.onInput(null);
                    }
                }
                Thread.sleep(20);
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                say("  pad loop: " + e);
            }
        }
    }

    private void watchdogLoop() {
        while (padOn) {
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                return;
            }
            if (MonoClock.ms() > stepDeadline + OVERRUN_MS) {
                say("WATCHDOG: step " + stepName + " ran 2 s past its time - STOP and DISARM");
                stepDeadline = Long.MAX_VALUE;
                safeStop();
            }
        }
    }

    // ------------------------------------------------------------------ the pad

    void padRest() {
        pad = PadState.rest();
    }

    void hold(int button, long ms) throws InterruptedException {
        pad = pad.press(button, true);
        Thread.sleep(ms);
        pad = pad.press(button, false);
        Thread.sleep(100);
    }

    /** A trigger axis for a share of full throttle (PadMapper: 5 % dead zone, the rest stretched). */
    static float triggerAxis(int pct) {
        if (pct <= 0) return -1f;
        float t = 0.05f + 0.95f * Math.min(1f, pct / 100f);
        return 2f * t - 1f;
    }

    // ------------------------------------------------------------------ waiting

    boolean until(BooleanSupplier ok, long ms) throws InterruptedException {
        long end = MonoClock.ms() + ms;
        while (MonoClock.ms() < end) {
            if (ok.getAsBoolean()) return true;
            Thread.sleep(20);
        }
        return ok.getAsBoolean();
    }

    long timeUntil(BooleanSupplier ok, long ms) throws InterruptedException {
        long start = MonoClock.ms();
        return until(ok, ms) ? MonoClock.ms() - start : -1;
    }

    boolean has(int flag) {
        RoverWire.State s = state;
        return s != null && MonoClock.ms() - stateAt < 2000 && s.has(flag);
    }

    void check(boolean ok, String what) {
        if (ok) {
            say("  OK   " + what);
        } else {
            failures++;
            say("  FAIL " + what);
        }
    }

    /** Throttle steps only with both diffs at an end and the interlock clear (round 4: no gear). */
    boolean throttleSafe() {
        RoverWire.State s = state;
        if (s == null || MonoClock.ms() - stateAt > 1000) return false;
        for (int i : new int[]{RoverWire.FRONT_DIFF, RoverWire.REAR_DIFF}) {
            if (s.aux[i] != RoverWire.POS_OFF && s.aux[i] != RoverWire.POS_ON) return false;
        }
        return !s.has(RoverWire.FLAG_THROTTLE_BLOCKED) && !s.has(RoverWire.FLAG_LOCKED);
    }

    // ------------------------------------------------------------------ the steps

    /** @return false: the run is to stop (the rover was made safe) */
    boolean step(String step) throws Exception {
        String name = step, arg = null;
        int eq = step.indexOf('=');
        if (eq > 0) {
            name = step.substring(0, eq);
            arg = step.substring(eq + 1);
        }
        stepName = step;
        say("== " + step);
        int before = failures;
        try {
            switch (name) {
                case "connect" -> connectStep();
                case "unlock" -> lockStep(false);
                case "lock" -> lockStep(true);
                case "state" -> {
                    deadline(4000);
                    for (int i = 0; i < 6; i++) {
                        say("  " + stateLine());
                        say("  " + telemetryLine());
                        Thread.sleep(500);
                    }
                }
                case "arm-offcentre" -> {
                    deadline(5000);
                    pad = PadState.rest().with(PadState.RIGHT_TRIGGER, triggerAxis(30));
                    hold(PadState.MENU, 1500);
                    padRest();
                    check(!until(() -> has(RoverWire.FLAG_ARMED), 2000), "ARM with a trigger at 30 % refused (" + stateLine() + ")");
                }
                case "arm" -> {
                    deadline(9000);
                    padRest();
                    Thread.sleep(300);
                    hold(PadState.MENU, 1200);
                    long armed = timeUntil(() -> has(RoverWire.FLAG_ARMED), 3000);
                    check(armed >= 0, "armed after " + armed + " ms");
                    long manual = timeUntil(() -> mode() == RoverRules.MODE_MANUAL, 4000);
                    check(manual >= 0, "MANUAL after " + manual + " ms more (" + stateLine() + ")");
                }
                case "view" -> {
                    deadline(6000);
                    hold(PadState.VIEW, 150);
                    hold(PadState.VIEW, 2300);
                    check(has(RoverWire.FLAG_ARMED) && mode() == RoverRules.MODE_MANUAL,
                            "View's tap and hold: still armed in MANUAL (" + stateLine() + ")");
                }
                case "disarm" -> {
                    deadline(6000);
                    padRest();
                    hold(PadState.MENU, 1300);
                    long t = timeUntil(() -> !has(RoverWire.FLAG_ARMED), 3000);
                    check(t >= 0, "DISARM: disarmed after " + t + " ms (" + stateLine() + ")");
                }
                case "steer" -> {
                    deadline(6000);
                    float[] at = {-0.6f, 0f, 0.6f, 0f};
                    for (float v : at) {
                        pad = PadState.rest().with(PadState.LEFT_X, v);
                        for (int i = 0; i < 4; i++) {
                            Thread.sleep(250);
                            RoverWire.State s = state;
                            say("  stick " + v + ": output 1 = " + (s == null ? "?" : s.servoUs[0]) + " us");
                        }
                    }
                    padRest();
                }
                case "throttle", "reverse" -> throttleStep(name.equals("reverse"), arg);
                case "limit" -> {
                    deadline(4000);
                    int pct = Integer.parseInt(arg);
                    drive.setThrottleLimit(pct);
                    check(until(() -> state != null && state.throttleLimitPct == pct, 3000), "limit " + pct + " % (" + stateLine() + ")");
                }
                case "front", "rear", "lights" -> outputStep(name, arg);
                case "interlock" -> interlockStep();
                case "aim" -> aimStep();
                case "zoom" -> zoomStep(arg);
                case "linkcut" -> linkCutStep(Long.parseLong(arg));
                case "video" -> videoStep(Integer.parseInt(arg));
                case "watch" -> watchStep(Integer.parseInt(arg));
                case "sleep" -> {
                    long ms = Long.parseLong(arg);
                    deadline(ms + 500);
                    Thread.sleep(ms);
                }
                default -> {
                    say("  unknown step: " + step);
                    failures++;
                }
            }
        } finally {
            padRest();
            stepDeadline = Long.MAX_VALUE;
        }
        return failures == before || !name.equals("connect");
    }

    void deadline(long ms) {
        stepDeadline = MonoClock.ms() + ms;
    }

    void connectStep() throws Exception {
        deadline(20_000);
        connectPc(true);
        long ready = timeUntil(() -> link.getState() == ControlLink.State.READY, 10_000);
        check(ready >= 0, "session up after " + ready + " ms");
        long hello = timeUntil(link::roverHelloAnswered, 5000);
        check(hello >= 0, "hello answered after " + hello + " ms more");
        long fc = timeUntil(() -> link.getFcInfo() != null && link.isGroundVehicle(), 8000);
        FcInfo f = link.getFcInfo();
        check(fc >= 0, "FcInfo: " + (f == null ? "none" : f.getFcName() + " " + f.getFcVersionStr() + ", MAV_TYPE " + f.getPlatformType()));
        until(() -> state != null, 3000);
        say("  " + stateLine());
        say("  " + telemetryLine());
    }

    void lockStep(boolean lock) throws Exception {
        deadline(5000);
        if (has(RoverWire.FLAG_LOCKED) == lock) {
            say("  already " + (lock ? "locked" : "unlocked"));
            return;
        }
        drive.setLock(lock);
        long t = timeUntil(() -> has(RoverWire.FLAG_LOCKED) == lock, 4000);
        check(t >= 0, (lock ? "LOCKED" : "unlocked") + " after " + t + " ms");
    }

    void throttleStep(boolean reverse, String arg) throws Exception {
        String[] a = arg == null ? new String[0] : arg.split(",");
        if (a.length != 2) {
            check(false, "throttle needs <pct>,<ms>");
            return;
        }
        int pct = Integer.parseInt(a[0].trim());
        long ms = Long.parseLong(a[1].trim());
        if (pct < 0 || pct > MAX_PCT || ms < 0 || ms > MAX_MS) {
            check(false, "refused: at most " + MAX_PCT + " % for " + MAX_MS + " ms");
            return;
        }
        deadline(ms + 6000);
        if (!until(this::throttleSafe, 3000)) { // a diff just switched settles 1.5 s: waited for, never overridden
            check(false, "refused: diffs not at an end, interlock set or locked (" + stateLine() + ")");
            return;
        }
        pad = PadState.rest().with(reverse ? PadState.LEFT_TRIGGER : PadState.RIGHT_TRIGGER, triggerAxis(pct));
        long end = MonoClock.ms() + ms;
        while (MonoClock.ms() < end) {
            if (!throttleSafe()) {
                padRest();
                check(false, "aborted: " + stateLine());
                return;
            }
            Thread.sleep(200);
            RoverWire.State s = state;
            say("  " + (reverse ? "reverse " : "throttle ") + pct + " %: outputs 1-2 = " + (s == null ? "?" : s.servoUs[0] + " / " + s.servoUs[1]));
        }
        padRest();
        long n = timeUntil(() -> state != null && Math.abs(state.servoUs[1] - 1500) <= 15, 2000);
        say("  released: output 2 at rest after " + n + " ms (" + stateLine() + ")");
    }

    void outputStep(String name, String arg) throws Exception {
        deadline(9000);
        int item = switch (name) {
            case "front" -> RoverWire.FRONT_DIFF;
            case "rear" -> RoverWire.REAR_DIFF;
            default -> RoverWire.LIGHTS;
        };
        int button = switch (name) { // the pad's one table (round 5: Y the lights)
            case "front" -> de.droiddrone.pc.rover.PadButtons.button(de.droiddrone.pc.rover.PadButtons.Act.FRONT_DIFF);
            case "rear" -> de.droiddrone.pc.rover.PadButtons.button(de.droiddrone.pc.rover.PadButtons.Act.REAR_DIFF);
            default -> de.droiddrone.pc.rover.PadButtons.button(de.droiddrone.pc.rover.PadButtons.Act.LIGHTS);
        };
        int want = "on".equals(arg) ? RoverWire.POS_ON : RoverWire.POS_OFF;
        RoverWire.State s = state;
        if (s != null && s.aux[item] == want) {
            say("  " + name + " is " + pos(want) + " already");
            return;
        }
        int seqBefore = s == null ? -1 : s.lastSetSeq;
        hold(button, 150);
        long t = timeUntil(() -> state != null && state.lastSetSeq != seqBefore && state.lastSetResult != RoverWire.RESULT_WORKING
                && state.lastSetResult != RoverWire.RESULT_NONE, 7000);
        RoverWire.State n = state;
        check(t >= 0 && n.aux[item] == want, name + " " + arg + ": result " + (n == null ? "?" : n.lastSetResult + " " + de.droiddrone.pc.rover.RoverSets.text(n.lastSetResult))
                + " after " + t + " ms, position " + (n == null ? "?" : pos(n.aux[item])));
    }

    void interlockStep() throws Exception {
        deadline(14_000);
        if (!until(this::throttleSafe, 4000)) {
            check(false, "refused: not every output at an end (" + stateLine() + ")");
            return;
        }
        pad = PadState.rest().with(PadState.RIGHT_TRIGGER, triggerAxis(10));
        Thread.sleep(1000);
        RoverWire.State s = state;
        say("  throttle 10 %: outputs 1-2 = " + s.servoUs[0] + " / " + s.servoUs[1]);
        long asked = MonoClock.ms();
        pad = pad.press(PadState.X, true); // the front diff, the trigger still held
        Thread.sleep(150);
        pad = pad.press(PadState.X, false);
        long blocked = timeUntil(() -> has(RoverWire.FLAG_THROTTLE_BLOCKED), 2000);
        long neutral = timeUntil(() -> state != null && Math.abs(state.servoUs[1] - 1500) <= 15, 2000);
        check(blocked >= 0, "FLAG_THROTTLE_BLOCKED after " + blocked + " ms");
        check(neutral >= 0 && has(RoverWire.FLAG_THROTTLE_BLOCKED) || neutral >= 0,
                "throttle output at 1500 after " + (MonoClock.ms() - asked) + " ms (" + stateLine() + ")");
        long free = timeUntil(() -> !has(RoverWire.FLAG_THROTTLE_BLOCKED), 6000);
        say("  interlock let go " + (MonoClock.ms() - asked) + " ms after the press (" + stateLine() + ")");
        check(free >= 0, "throttle free again once the diff reads an end and settled");
        padRest();
    }

    void zoomStep(String arg) throws Exception {
        String[] a = arg == null ? new String[0] : arg.split(",");
        if (a.length != 2 || !(a[0].equals("in") || a[0].equals("out"))) {
            check(false, "zoom needs in|out,<ms>");
            return;
        }
        long ms = Math.min(5000, Long.parseLong(a[1].trim()));
        deadline(ms + 3000);
        say("  before: " + gimbalLine());
        hold(a[0].equals("in") ? PadState.RB : PadState.LB, ms);
        Thread.sleep(1500); // after the once-a-second zoom poll
        say("  zoom " + a[0] + " " + ms + " ms: " + gimbalLine());
    }

    void aimStep() throws Exception {
        deadline(14_000);
        Object[][] moves = {{"pan right", PadState.RIGHT_X, 1f}, {"pan back", PadState.RIGHT_X, -1f},
                {"tilt down", PadState.RIGHT_Y, 1f}, {"tilt back", PadState.RIGHT_Y, -1f}};
        for (Object[] m : moves) {
            pad = PadState.rest().with((Integer) m[1], (Float) m[2]);
            Thread.sleep(1000);
            padRest();
            Thread.sleep(200);
            say("  " + m[0] + ": " + gimbalLine());
        }
        hold(PadState.RB, 1000);
        Thread.sleep(1500); // the zoom level is polled once a second: read after the poll
        say("  zoom in: " + gimbalLine());
        hold(PadState.LB, 1000);
        Thread.sleep(1500);
        say("  zoom out: " + gimbalLine());
        hold(PadState.RIGHT_THUMB, 150);
        Thread.sleep(1000);
        say("  look forward: " + gimbalLine());
    }

    String gimbalLine() {
        RoverWire.State s = state;
        if (s == null) return "no state";
        return (s.has(RoverWire.FLAG_GIMBAL) ? "gimbal yaw " + s.gimbalYawCd / 100.0 + " pitch " + s.gimbalPitchCd / 100.0 : "no gimbal")
                + " deg, zoom " + s.zoomX10 / 10.0 + "x";
    }

    void linkCutStep(long ms) throws Exception {
        if (ms > 10_000) {
            check(false, "refused: at most 10 s");
            return;
        }
        deadline(ms + 10_000);
        boolean drove = throttleSafe() && has(RoverWire.FLAG_ARMED);
        if (drove) pad = PadState.rest().with(PadState.RIGHT_TRIGGER, triggerAxis(10));
        Thread.sleep(1000);
        RoverWire.State s = state;
        say("  before the cut" + (drove ? " (10 % throttle)" : "") + ": outputs 1-2 = " + s.servoUs[0] + " / " + s.servoUs[1] + ", mode "
                + RoverRules.modeName(mode()));
        relay.cut(true); // nothing from the PC reaches the rover, nothing comes back
        Thread.sleep(ms);
        // round 4 (the pilot: no GO): the trigger still held as the link comes back - the rover stays in HOLD, still, until
        // the sticks are centred; then it is the driver's again by itself (the Pi's rule: 0.5 s of fresh, centred frames)
        relay.cut(false);
        long back = timeUntil(() -> MonoClock.ms() - stateAt < 300, 4000);
        long modeBack = timeUntil(() -> mode() >= 0, 4000); // the PC's telemetry fresh again (its session may have restarted)
        say("  link back after " + ms + " ms; first ROVER_STATE " + back + " ms later, the mode " + modeBack + " ms later: " + stateLine());
        if (!has(RoverWire.FLAG_ARMED)) {
            check(false, "still armed after the cut (" + stateLine() + ")");
            padRest();
            return;
        }
        if (drove) {
            Thread.sleep(1500);
            check(mode() == RoverRules.MODE_HOLD, "the trigger held: still in HOLD 1.5 s after the link came back (" + stateLine() + ")");
            check(state != null && Math.abs(state.servoUs[1] - 1500) <= 15, "and the throttle output at rest");
        }
        long centred = MonoClock.ms();
        padRest();
        long manual = timeUntil(() -> mode() == RoverRules.MODE_MANUAL, 4000);
        check(manual >= 0, "sticks centred: MANUAL again by itself after " + (MonoClock.ms() - centred) + " ms (" + stateLine() + ")");
        long rest = timeUntil(() -> state != null && Math.abs(state.servoUs[1] - 1500) <= 15, 2000);
        check(rest >= 0, "throttle output at rest (" + stateLine() + ")");
    }

    void videoStep(int seconds) throws Exception {
        deadline(seconds * 1000L + 3000);
        int c0 = videoConfigs, f0 = videoFragments, k0 = videoKeyFragments;
        long b0 = videoBytes, start = MonoClock.ms();
        videoConfigAt = 0;
        videoKeyAt = 0;
        videoAskedAt = start;
        link.restartVideo(); // StartVideo goes out again: what the pilot waits for after it
        Thread.sleep(seconds * 1000L);
        say("  StartVideo -> VideoInitialFrame " + (videoConfigAt == 0 ? "none" : (videoConfigAt - start) + " ms")
                + ", -> first KEY frame fragment " + (videoKeyAt == 0 ? "none" : (videoKeyAt - start) + " ms")
                + " (the step's start; the link sends StartVideo on its next turn)");
        int frags = videoFragments - f0;
        long bytes = videoBytes - b0;
        say("  video (packet level; no decoding here): VideoInitialFrame packets " + (videoConfigs - c0) + " (" + videoCodec + "), fragments " + frags
                + ", key-frame fragments " + (videoKeyFragments - k0) + ", " + Math.round(bytes * 8.0 / Math.max(1, MonoClock.ms() - start)) + " kbit/s"
                + (videoFirstAt > 0 ? ", first fragment " + (videoFirstAt - t0) + " ms after start" : "") + ", FLAG_CAMERA " + has(RoverWire.FLAG_CAMERA));
    }

    void watchStep(int seconds) throws Exception {
        deadline(seconds * 1000L + 15_000);
        try (RoverStandRun w = new RoverStandRun(pi, key, log)) {
            w.say("  watcher: a second PC without the hello");
            w.connectPc(false);
            boolean up = w.until(() -> w.link.getState() == ControlLink.State.READY, 10_000);
            boolean st = w.until(() -> w.state != null, 3000);
            w.pad = PadState.rest().with(PadState.RIGHT_TRIGGER, triggerAxis(20));
            RoverWire.State before = state;
            Thread.sleep(seconds * 1000L);
            w.padRest();
            RoverWire.State after = state;
            say("  watcher: session " + (up ? "up" : "NOT up") + ", ROVER_STATE " + (st ? "seen" : "NOT seen") + ", video fragments " + w.videoFragments
                    + "; the rover's output 2 " + (before == null ? "?" : before.servoUs[1]) + " -> " + (after == null ? "?" : after.servoUs[1]));
            check(after == null || Math.abs(after.servoUs[1] - 1500) <= 15, "the watcher's trigger moved nothing");
        }
    }

    /** The pad at rest, STOP, DISARM - the safe end of anything. */
    void safeStop() {
        try {
            padRest();
            if (drive != null) {
                drive.stop("Stand run");
                drive.disarm("Stand run");
            }
            long end = MonoClock.ms() + 2500;
            while (MonoClock.ms() < end && has(RoverWire.FLAG_ARMED)) Thread.sleep(50);
            say("  safe stop: " + stateLine());
        } catch (RuntimeException | InterruptedException e) {
            say("  safe stop: " + e);
        }
    }

    public int failures() {
        return failures;
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        padOn = false;
        if (padThread != null) padThread.interrupt();
        if (watchdog != null) watchdog.interrupt();
        if (link != null) link.close();
        if (relay != null) relay.close();
    }

    /**
     * Runs the steps in order; on a failed connect, a watchdog's stop or an exception the rover is made safe and the rest
     * is skipped. The pad is let go after each step. @return the failures (0: all as expected)
     */
    public int run(List<String> steps) {
        Thread hook = new Thread(() -> {
            if (!closed) {
                say("interrupted: STOP and DISARM");
                safeStop();
                close();
            }
        }, "standShutdown");
        Runtime.getRuntime().addShutdownHook(hook);
        try {
            for (String s : steps) {
                if (!step(s.trim())) {
                    say("stopping the run: " + s + " failed");
                    break;
                }
            }
        } catch (Exception e) {
            failures++;
            say("ERROR in " + stepName + ": " + e);
            safeStop();
        } finally {
            if (has(RoverWire.FLAG_ARMED)) safeStop();
            close();
            try {
                Runtime.getRuntime().removeShutdownHook(hook);
            } catch (IllegalStateException ignored) {
                // shutting down
            }
        }
        say("done: " + failures + " failure(s)");
        return failures;
    }

    // ------------------------------------------------------------------ the relay (linkcut)

    /** PC <-> rover through two sockets of this program; {@link #cut} drops everything both ways. */
    static final class Relay implements AutoCloseable {
        private final DatagramSocket pcSide, piSide;
        private final InetSocketAddress pi;
        private volatile InetSocketAddress pc;
        private volatile boolean cut, open = true;

        Relay(InetSocketAddress pi) throws IOException {
            this.pi = pi;
            pcSide = new DatagramSocket(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
            piSide = new DatagramSocket(0);
            Thread a = new Thread(() -> pump(pcSide, true), "standRelayPc");
            Thread b = new Thread(() -> pump(piSide, false), "standRelayPi");
            a.setDaemon(true);
            b.setDaemon(true);
            a.start();
            b.start();
        }

        int pcSidePort() {
            return pcSide.getLocalPort();
        }

        void cut(boolean on) {
            cut = on;
        }

        private void pump(DatagramSocket in, boolean fromPc) {
            byte[] buf = new byte[2048];
            while (open) {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    in.receive(p);
                    if (fromPc) pc = new InetSocketAddress(p.getAddress(), p.getPort());
                    if (cut) continue;
                    InetSocketAddress to = fromPc ? pi : pc;
                    if (to == null) continue;
                    (fromPc ? piSide : pcSide).send(new DatagramPacket(p.getData(), p.getLength(), to));
                } catch (IOException e) {
                    if (!open) return;
                }
            }
        }

        @Override
        public void close() {
            open = false;
            pcSide.close();
            piSide.close();
        }
    }

    // ------------------------------------------------------------------ main

    public static void main(String[] args) throws Exception {
        java.util.Map<String, String> a = new java.util.HashMap<>();
        for (int i = 0; i + 1 < args.length; i += 2) a.put(args[i].replaceFirst("^--", ""), args[i + 1]);
        if (!a.containsKey("pi") || !a.containsKey("key-file") || !a.containsKey("steps")) {
            System.err.println("usage: --pi <address> [--port 6286] --key-file <properties with key=> --steps <a,b,...> [--log <file>]");
            System.exit(2);
        }
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(Path.of(a.get("key-file")), StandardCharsets.UTF_8)) {
            p.load(r);
        }
        String key = p.getProperty("key", "").trim();
        if (key.isEmpty()) {
            System.err.println("no key= in the key file"); // never printed: the key itself
            System.exit(2);
        }
        int port = Integer.parseInt(a.getOrDefault("port", "6286"));
        PrintWriter log = a.containsKey("log") ? new PrintWriter(Files.newBufferedWriter(Path.of(a.get("log")), StandardCharsets.UTF_8)) : null;
        int failures;
        try (RoverStandRun run = new RoverStandRun(new InetSocketAddress(InetAddress.getByName(a.get("pi")), port), key, log)) {
            failures = run.run(splitSteps(a.get("steps")));
        } finally {
            if (log != null) log.close();
        }
        System.exit(failures == 0 ? 0 : 1);
    }

    /** "throttle=15,1500" keeps its comma: a new step starts only at a comma followed by a letter. */
    static List<String> splitSteps(String steps) {
        List<String> out = new ArrayList<>();
        for (String s : steps.split(",(?=[a-z])")) if (!s.isBlank()) out.add(s.trim());
        return out;
    }
}
