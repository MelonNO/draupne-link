package de.droiddrone.rover.pi;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_command_ack;
import de.droiddrone.common.FcCommand;
import de.droiddrone.common.FleetProtocol;
import de.droiddrone.common.MavTunnel;
import de.droiddrone.common.TailscaleOnly;
import de.droiddrone.pc.setup.ardu.MavSession;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.Reader;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * The rover's Raspberry Pi program: in place of a drone's phone, between DRAUPNE Link (the PC, over Tailscale) and the
 * rover's Pixhawk (ArduRover, over USB). Headless, plain Java - started on the Pi as
 * <pre>
 * java -cp draupne.jar de.droiddrone.rover.pi.RoverPi --fc serial:/dev/serial/by-id/&lt;pixhawk-if00&gt; --state /var/lib/draupne-rover
 * </pre>
 * Options (each also as a line of {@code <state>/rover.properties}, the command line wins):
 * <ul>
 *   <li>{@code --fc serial:<device>[:baud] | udp:<listenPort> | tcp:<host>:<port>} (property {@code fc})</li>
 *   <li>{@code --bind <address>} - default: the Pi's own Tailscale address (waited for); property {@code bind}</li>
 *   <li>{@code --port <n>} - default 6286, the phone's; property {@code port}</li>
 *   <li>{@code --key <link key>} - the pilot's link key, as on the PC; property {@code key} (required)</li>
 *   <li>{@code --name <name>} - the name the PCs show until the master PC names it; property {@code name}</li>
 *   <li>{@code --arm-index <n>} - the ARM switch's index in the PC's stick frame (4 = AUX1, the default); property
 *       {@code armIndex}</li>
 *   <li>{@code --state <dir>} - the state folder (the name, the throttle limit, rover.properties); default
 *       {@code ./rover-state}</li>
 *   <li>{@code --camera <rtsp url>} - the camera's stream (property {@code camera}; empty or absent: no video part) and
 *       {@code --ffmpeg <path>} (property {@code ffmpeg}, default "ffmpeg")</li>
 *   <li>{@code --outputs on|off} - the switched outputs (diff locks, lights; OutputsConfig.defaults(); no gear since round 4), on by
 *       default; refused at run time (logged, aux unknown, throttle blocked) if an output's RC channel is the
 *       steering's or the throttle's</li>
 * </ul>
 * In-process (tests, the PC's virtual rover): {@code new RoverPi(options, wire).start()} ... {@code close()}.
 * <p>
 * Any PC on the tailnet with the link key may find, watch and pilot the rover; the Pi keeps no PC's address (PiLink:
 * the phone's session and take-over rules, in memory). Only a session that said ROVER_SET SET_HELLO drives it
 * (sticks, ARM, modes, the tunnel, ROVER_SET, camera aim); any other is a watcher. ARM never changes the mode: armed in
 * HOLD, the rover stays in HOLD until the PC sends a mode.
 */
public final class RoverPi implements AutoCloseable, PiPart.Host {
    /** The phone app level this program speaks (the PC's pc-build gates) and its own number: "2.3.0-pc.67-rover.1". */
    public static final int PHONE_LEVEL = 67, ROVER_SW = 1;
    public static final String VERSION = "2.3.0-pc." + PHONE_LEVEL + "-rover." + ROVER_SW;
    public static final String DEVICE = "DRAUPNE Rover Pi";
    static final long TICK_MS = 20, STATE_MS = 200, TELEMETRY_MS = 100;
    static final String NAME_FILE = "rover-name";
    /** MAV_CMD_MISSION_START, PREFLIGHT_CALIBRATION, DO_REPOSITION: the FcCommands' MAVLink numbers (for their answers). */
    static final int CMD_MISSION_START = 300, CMD_PREFLIGHT_CALIBRATION = 241, CMD_DO_REPOSITION = 192;

    /** What the Pi runs with. */
    public static final class Options {
        public String fc;
        /** null: the Pi's Tailscale address. */
        public InetAddress bind;
        public int port = PiLink.DEFAULT_PORT;
        public String key;
        public String name = "";
        public int armIndex = 4;
        public Path stateDir = Path.of("rover-state");
        /** The camera's stream (RTSP URL, from the Pi's conf); null: no video part. */
        public String camera;
        /** ffmpeg for the video part ("ffmpeg" on the PATH by default). */
        public String ffmpeg;
        /**
         * Found ARMED at start (the program restarted under an armed rover) and no rover-aware pilot's fresh frames this
         * long after the Pixhawk was first heard: a plain disarm (it is in HOLD, stopped). Tests shorten it.
         */
        public long startDisarmMs = 10_000;
        /** Tests and the bench: --bind may be an address off the tailnet (loopback). */
        public boolean allowAnyNetwork;
        /** The Pi's own cap on a stick frame's lateness over the session's best transit, ms (--max-stick-lag). */
        public int maxStickLagMs = 400;
        /** The pilot's standing decision: HOLD by link loss, still no pilot frames this long after the HOLD, stopped: disarm. */
        public long leftDisarmMs = 30_000;
        /**
         * A camera made elsewhere (a virtual rover's drawn one), given the link's packet way; used when {@link #camera}
         * is null. RoverPi wires it as the real camera's (the session's packets, the camera flag, observer tiles, ParkJoin
         * once). Null: none.
         */
        public java.util.function.Function<de.droiddrone.rover.pi.video.PiVideoSender.PacketOut, de.droiddrone.rover.pi.video.PiVideo> externalVideo;
        /** System commands (the Pi's health: vcgencmd; the park part: the deep sleep's halt helper). False: a virtual rover (CommandRunner.NONE). */
        public boolean systemCommands = true;
        /** The router's 4G part (RouterWatch). False: a virtual rover never asks a router. */
        public boolean router = true;
        /** The switched outputs (diff locks, lights); null: no outputs part ({@code --outputs off}). */
        public de.droiddrone.rover.pi.outputs.OutputsConfig outputs = de.droiddrone.rover.pi.outputs.OutputsConfig.defaults();

        /** From the command line, over {@code <state>/rover.properties}. */
        public static Options parse(String[] args) throws IOException {
            java.util.Map<String, String> a = new java.util.HashMap<>();
            for (int i = 0; i < args.length; i++) {
                String k = args[i];
                if (!k.startsWith("--") || i + 1 >= args.length) throw new IllegalArgumentException("unknown option " + k);
                a.put(k.substring(2), args[++i]);
            }
            Options o = new Options();
            if (a.containsKey("state")) o.stateDir = Path.of(a.get("state"));
            Properties p = new Properties();
            Path file = o.stateDir.resolve("rover.properties");
            if (Files.exists(file)) {
                try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                    p.load(r);
                }
            }
            for (String k : List.of("fc", "bind", "port", "key", "name", "arm-index", "camera", "ffmpeg", "outputs")) {
                String prop = k.equals("arm-index") ? "armIndex" : k;
                if (!a.containsKey(k) && p.getProperty(prop) != null) a.put(k, p.getProperty(prop).trim());
            }
            for (String k : a.keySet()) {
                if (!Set.of("fc", "bind", "port", "key", "name", "arm-index", "state", "camera", "ffmpeg", "outputs", "max-stick-lag",
                        "allow-any-network").contains(k)) {
                    throw new IllegalArgumentException("unknown option --" + k);
                }
            }
            o.fc = a.get("fc");
            if (a.containsKey("bind")) o.bind = InetAddress.getByName(a.get("bind"));
            if (a.containsKey("port")) o.port = Integer.parseInt(a.get("port"));
            o.key = a.get("key");
            if (a.containsKey("name")) o.name = a.get("name");
            if (a.containsKey("arm-index")) o.armIndex = Integer.parseInt(a.get("arm-index"));
            String cam = a.get("camera");
            if (cam != null && !cam.isBlank()) o.camera = cam.trim();
            if (a.containsKey("ffmpeg")) o.ffmpeg = a.get("ffmpeg");
            if (a.containsKey("max-stick-lag")) o.maxStickLagMs = Integer.parseInt(a.get("max-stick-lag"));
            if (a.containsKey("allow-any-network")) o.allowAnyNetwork = Boolean.parseBoolean(a.get("allow-any-network"));
            String out = a.get("outputs");
            if (out != null) {
                if (out.equals("off")) o.outputs = null;
                else if (!out.equals("on")) throw new IllegalArgumentException("--outputs on|off");
            }
            return o;
        }
    }

    private final Options options;
    private final FcLink fc;
    private final PiLink link;
    private final RoverLinkLoss linkLoss = new RoverLinkLoss();
    private final RoverSticks sticks;
    private final PiTelemetry telemetry;
    /** The driving settings (RoverDriveWire: limits, link-loss wait, continue without link). */
    private final RoverDrive drive;
    /** The pilot's routes into the Pixhawk (MissionBlock). */
    private final PiMissions missions;
    /** A ROVER_STATE is owed now (an answer to a SET): the state thread sends it on its next round (at most TICK_MS). */
    private volatile boolean stateDue;
    private volatile AuxPort auxPort = AuxPort.NONE;
    private final List<Consumer<RoverWire.State>> stateFillers = new CopyOnWriteArrayList<>();
    private final Set<Integer> awaitingAck = ConcurrentHashMap.newKeySet();
    private volatile String name;
    private volatile long tunnelUsedAt = Long.MIN_VALUE / 2;
    private volatile boolean open = true;
    private Thread ticker, stickThread;
    // ROVER_SET: the last one's sequence and answer (under this)
    private int lastSetSeq = -1, lastSetResult = RoverWire.RESULT_NONE, lastSetItem = -1;
    /** The session's hello, kept apart from the SETs; the session it was for; a SET taken since. */
    private int helloSeq = -1, helloResult = RoverWire.RESULT_NONE, helloSessionNo = -1;
    private boolean setSinceHello;

    /** seq is newer than last in 16-bit serial-number arithmetic. */
    static boolean newer(int seq, int last) {
        int d = (seq - last) & 0xFFFF;
        return d != 0 && d < 0x8000;
    }
    /** The throttle limit kept in the state folder (percent; 40 when no file). */
    static final String LIMIT_FILE = "rover-throttle-limit";
    static final int DEFAULT_LIMIT_PCT = 40;
    /** The parts the Pi joins (each may be absent: no camera configured, no outputs, no mount on the Pixhawk). */
    private final de.droiddrone.rover.pi.video.PiVideo video;
    private final FcMavPort mavPort;
    private final de.droiddrone.rover.pi.cam.GimbalControl.Options gimbalOptions = new de.droiddrone.rover.pi.cam.GimbalControl.Options();
    private final de.droiddrone.rover.pi.cam.GimbalControl gimbal;
    /** The switched outputs as configured (null: no outputs part); started once the Pixhawk's stick map is read. */
    private final de.droiddrone.rover.pi.outputs.OutputsConfig outputsConfig;
    private volatile de.droiddrone.rover.pi.outputs.SwitchedOutputs outputs;
    private volatile de.droiddrone.rover.pi.outputs.ThrottleInterlock interlock;
    static final String RCMAP_YAW = "RCMAP_YAW", RCMAP_PITCH = "RCMAP_PITCH";
    /** The outputs part refused to run: an output's RC channel is the steering's or the throttle's (null: it runs or isn't there). */
    private volatile String outputsRefused;
    private final java.util.concurrent.ExecutorService slow = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "roverPiSlow");
        t.setDaemon(true);
        return t;
    });
    static final String MNT_TYPE = "MNT1_TYPE", MNT_YAW_MIN = "MNT1_YAW_MIN", MNT_YAW_MAX = "MNT1_YAW_MAX",
            MNT_PITCH_MIN = "MNT1_PITCH_MIN", MNT_PITCH_MAX = "MNT1_PITCH_MAX";

    /** With the wire from the options' --fc. */
    public RoverPi(Options o) throws IOException {
        this(o, FcWires.open(o.fc));
    }

    /** With a wire of the caller's (tests: a made-up Pixhawk). */
    public RoverPi(Options o, MavSession.Wire wire) throws IOException {
        this.options = o;
        name = readName(o);
        fc = new FcLink(wire);
        sticks = new RoverSticks(fc, linkLoss, o.armIndex);
        telemetry = new PiTelemetry(fc, VERSION);
        drive = new RoverDrive(o.stateDir);
        missions = new PiMissions(fc, telemetry, drive::autoCruiseMs);
        missions.onNewRoute(drive::endContinue); // "continue without link" ends with its route (review 3, 7)
        InetAddress bind = o.bind;
        boolean tailscaleOnly = false;
        if (bind == null) {
            bind = tailscaleAddress();
            if (bind == null) throw new IOException("no Tailscale address on this Pi (is tailscale up?)");
            tailscaleOnly = true;
        } else if (TailscaleOnly.inRange(bind)) {
            tailscaleOnly = true; // a tailnet address given by hand: the same filter
        } else if (!o.allowAnyNetwork) {
            // off the tailnet the Tailscale-only filter is off: any device on that network could drive the rover
            throw new IllegalArgumentException("--bind " + bind.getHostAddress() + " is not a Tailscale address (tests and the bench: --allow-any-network)");
        }
        link = new PiLink(bind, o.port, o.key, tailscaleOnly);
        link.maxStickLagMs(o.maxStickLagMs);
        link.fcInfo(fc::fcInfo).disarmed(fc::disarmedKnown).sticks(new PiLink.Sticks() {
            @Override
            public void frame(short[] channels, int count, long nowMs) {
                sticks.frame(channels, count, nowMs);
                if (link.roverAware()) {
                    pilotFrameAt = nowMs; // kept across sessions: the left-in-HOLD clock
                    throttleEndsSelfDriving(nowMs);
                }
            }

            @Override
            public void newSession() {
                sticks.newSession();
            }
        }).names(new Names());
        link.on(FcCommand.PACKET, this::fcCommand);
        link.on(MavTunnel.PACKET, this::tunnelFromPc);
        link.on(RoverWire.ROVER_SET, this::roverSet);
        link.on(de.droiddrone.common.MissionBlock.PACKET, (d, off, len) -> {
            if (link.roverAware()) missions.part(d, off, len); // PiLink keeps a watcher's out already (PILOT_ONLY)
        });
        fc.rawFrames(this::tunnelToPc);
        fc.onMessage(msg_command_ack.MAVLINK_MSG_ID_COMMAND_ACK, this::commandAck);
        sticks.limitPct(readLimit(o.stateDir));

        // the switched outputs (agent F): their channels in every frame, the interlock as the throttle gate
        outputsConfig = o.outputs == null ? null : o.outputs.copy();
        if (outputsConfig != null) {
            fc.requestParam(RCMAP_YAW);
            fc.requestParam(RCMAP_PITCH);
            fc.onMessage(com.MAVLink.common.msg_servo_output_raw.MAVLINK_MSG_ID_SERVO_OUTPUT_RAW, this::servoOutput);
            sticks.aux(this::auxChannel);
            sticks.gate(this::throttleAllowed);
            sticks.frameHooks(now -> {
                de.droiddrone.rover.pi.outputs.SwitchedOutputs so = outputs;
                if (so != null) so.onConditions(fc.groundSpeedMs(), fc.armed(), false, fc.alive(), now); // no lock (round 6)
            }, (us, now) -> {
                de.droiddrone.rover.pi.outputs.SwitchedOutputs so = outputs;
                if (so != null) so.onThrottleSent(us, now);
            });
            for (int i = 1; i <= 8; i++) fc.requestParam("SERVO" + i + "_FUNCTION");
            auxPort = this::auxSet;
        }
        // the camera's aim and zoom (agent D): through FcLink's choke point, only with a mount on the Pixhawk
        mavPort = new FcMavPort(fc);
        gimbalOptions.yawMinDeg = -80;
        gimbalOptions.yawMaxDeg = 80;
        gimbalOptions.pitchMinDeg = -90;
        gimbalOptions.pitchMaxDeg = 25;
        gimbal = new de.droiddrone.rover.pi.cam.GimbalControl(mavPort, gimbalOptions);
        for (String p : List.of(MNT_TYPE, MNT_YAW_MIN, MNT_YAW_MAX, MNT_PITCH_MIN, MNT_PITCH_MAX)) fc.requestParam(p);
        link.on(RoverWire.ROVER_AIM, (d, off, len) -> {
            RoverWire.Aim a = RoverWire.Aim.decode(d, off, len);
            if (a != null && mountThere()) gimbal.onAim(a);
        });
        addStateFiller(st -> {
            if (mountThere()) gimbal.fill(st);
        });
        add(new de.droiddrone.rover.pi.cam.CamPart(gimbal)); // the camera's part (L): look back, photo, recording
        add(new de.droiddrone.rover.pi.boot.BootPart()); // ROVER > BOOT (round 9, R1): LEVEL and COMPASS, run here on the Pixhawk
        // the video (agent D): from the camera's RTSP stream to every session, a watcher's too
        if (o.camera != null) {
            de.droiddrone.rover.pi.video.RtspSource.Options v = new de.droiddrone.rover.pi.video.RtspSource.Options();
            v.url = o.camera;
            if (o.ffmpeg != null && !o.ffmpeg.isBlank()) v.ffmpeg = o.ffmpeg;
            v.log = line -> {
            };
            video = new de.droiddrone.rover.pi.video.PiVideo(v, link::sendPacket);
        } else if (o.externalVideo != null) {
            video = o.externalVideo.apply(link::sendPacket); // a camera made elsewhere (a virtual rover's drawn one)
        } else {
            video = null;
        }
        if (video != null) {
            link.onEveryPacket((d, off, len) -> video.handle(d, d.length));
            link.onSessionEnd(video::sessionEnded);
            addStateFiller(video::fill); // after the gimbal's filler: it sets OR clears FLAG_CAMERA
        }
        // other PCs' observer tiles (OBSERVE from outside the session: watchers, never a pilot) - with a camera only
        de.droiddrone.rover.pi.video.ObserverTiles tiles = null;
        if (video != null) {
            tiles = new de.droiddrone.rover.pi.video.ObserverTiles(observeLink(), video.source(), video.smallOptions());
            link.observe(tiles::onPacket);
        }
        // builder N's parts: the Pi's health, the router's 4G, and with a camera the video extra, standby, overwatch, sleep
        // (a virtual rover: no system command - no halt, no vcgencmd - and no router: Options.systemCommands / router)
        parkPart = de.droiddrone.rover.pi.park.ParkJoin.join(this, video, gimbal, tiles,
                o.systemCommands ? de.droiddrone.rover.pi.health.CommandRunner.SYSTEM : de.droiddrone.rover.pi.health.CommandRunner.NONE, o.router);
        if (parkPart != null) link.park(parkPart.wired()::onPacket); // overwatch COMMAND and SLEEP_ANSWER, from outside the session
        add(o.systemCommands ? new de.droiddrone.rover.pi.health.LanCheck(o.camera) : de.droiddrone.rover.pi.health.LanCheck.virtual()); // round 8 (P3): the setup's router check, on ROVER_SET 160
    }

    /** Builder N's park part (standby, overwatch, deep sleep), null: no camera. */
    private volatile de.droiddrone.rover.pi.park.ParkPart parkPart;

    /** What the observer tiles are given: the link's key and port, the pilot's session, the Pixhawk's word, the park state. */
    private de.droiddrone.rover.pi.video.ObserverTiles.Link observeLink() {
        return new de.droiddrone.rover.pi.video.ObserverTiles.Link() {
            @Override
            public String key() {
                return options.key;
            }

            @Override
            public void sendTo(java.net.InetSocketAddress to, byte[] packet) {
                link.sendTo(to, packet);
            }

            @Override
            public boolean pilotConnected() {
                return link.inSession();
            }

            @Override
            public long pilotSilentMs() {
                return link.pilotSilentMs();
            }

            @Override
            public InetAddress lastPilotIp() {
                return link.lastPilotIp();
            }

            @Override
            public boolean disarmedKnown() {
                return fc.disarmedKnown();
            }

            @Override
            public boolean normalPower() {
                de.droiddrone.rover.pi.park.ParkPart p = parkPart;
                return p == null || p.normalPower();
            }

            @Override
            public boolean overwatching() {
                de.droiddrone.rover.pi.park.ParkPart p = parkPart;
                return p != null && p.overwatching();
            }

            @Override
            public byte[] fcInfoPacket() {
                de.droiddrone.common.FcInfo f = fc.fcInfo();
                try {
                    return f == null ? null : PiLink.fcInfoPacket(f);
                } catch (IOException e) {
                    return null;
                }
            }

            @Override
            public de.droiddrone.common.Observe.Position position() {
                double[] p = telemetry.position();
                if (p == null) return null;
                double h = telemetry.headingDeg();
                int flags = de.droiddrone.common.Observe.POS_VALID | de.droiddrone.common.Observe.POS_FROM_FC
                        | (fc.armed() ? de.droiddrone.common.Observe.ARMED : 0) | (fc.alive() ? 0 : de.droiddrone.common.Observe.ARMED_UNKNOWN);
                return new de.droiddrone.common.Observe.Position(flags, p[0], p[1], 0, (int) Math.min(255, p[2] / 1000),
                        Double.isNaN(h) ? Double.NaN : h, Double.NaN, -1, -1, 0);
            }
        };
    }

    /** A line for the Pi's log (the service's journal): what was refused and why, never per frame. */
    static void logLine(String line) {
        // never written on the caller's thread (the stick thread, inside a lock): one logging thread, in order (review 3, 10)
        try {
            LOG.execute(() -> System.out.println("RoverPi: " + line));
        } catch (java.util.concurrent.RejectedExecutionException e) {
            // never shut down
        }
    }

    private static final java.util.concurrent.ExecutorService LOG = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "roverPiLog");
        t.setDaemon(true);
        return t;
    });

    // ------------------------------------------------------------------ the parts (PiPart) and what the core gives them

    private final List<PiPart> parts = new CopyOnWriteArrayList<>();
    /** Packet numbers a part listens to (one handler per number), and the core's own, never a part's. */
    private final Set<Byte> partPackets = ConcurrentHashMap.newKeySet();
    static final Set<Byte> CORE_PACKETS = Set.of(FcCommand.PACKET, MavTunnel.PACKET, RoverWire.ROVER_SET, RoverWire.ROVER_AIM,
            de.droiddrone.common.MissionBlock.PACKET);
    /** A part's throw logged once per part and call kind (never per frame), then only counted. */
    private final Set<String> partThrowLogged = ConcurrentHashMap.newKeySet();
    private final java.util.concurrent.atomic.AtomicInteger partThrows = new java.util.concurrent.atomic.AtomicInteger();

    /**
     * A part joins the Pi program (one line per part, before or after {@link #start}): its {@link PiPart#start} now; its
     * ROVER_SET items, its state entry, its tick and its close from here on. A part that throws is skipped for that call.
     */
    public RoverPi add(PiPart part) {
        if (part == null || !open) return this;
        // a virtual rover never asks a router, whoever adds the part (ParkJoin leaves it out by Options.router already)
        if (!options.router && part instanceof de.droiddrone.rover.pi.health.RouterWatch) return this;
        parts.add(part);
        partCall(part, "start", () -> part.start(this));
        return this;
    }

    /** The parts joined, in order (tests, the virtual rover). */
    public List<PiPart> parts() {
        return Collections.unmodifiableList(parts);
    }

    /** The camera's aim and zoom through the Pixhawk (the virtual rover's gimbal). */
    public de.droiddrone.rover.pi.cam.GimbalControl gimbal() {
        return gimbal;
    }

    /** The video part (the real camera's or the external one), null: none. */
    public de.droiddrone.rover.pi.video.PiVideo video() {
        return video;
    }

    /** How often a part threw since start (each is skipped for that call). */
    public int partThrows() {
        return partThrows.get();
    }

    private void partCall(PiPart part, String what, Runnable r) {
        try {
            r.run();
        } catch (RuntimeException | LinkageError | AssertionError e) {
            partThrows.incrementAndGet();
            if (partThrowLogged.add(part.getClass().getName() + "/" + what)) {
                logLine("part " + part.getClass().getSimpleName() + " threw in " + what + " (skipped; logged once): " + e);
            }
        }
    }

    @Override
    public boolean pilotFresh() {
        return pilotFresh(FcLink.now());
    }

    @Override
    public boolean sendToPilot(byte packet, byte[] payload) {
        return link.sendToPilot(packet, payload);
    }

    /** Packets of this number from the rover-aware pilot's session only; one part per number, never a core number. */
    @Override
    public void on(byte packet, PiLink.Handler handler) {
        if (handler == null) return;
        if (CORE_PACKETS.contains(packet) || !partPackets.add(packet)) {
            logLine("packet 0x" + Integer.toHexString(packet & 0xFF) + " is taken already: a part's second handler refused");
            return;
        }
        link.on(packet, (d, off, len) -> {
            if (link.roverAware()) handler.handle(d, off, len);
        });
    }

    @Override
    public void slow(Runnable work) {
        if (work == null) return;
        try {
            slow.execute(work);
        } catch (java.util.concurrent.RejectedExecutionException e) {
            // closing
        }
    }

    @Override
    public Path stateDir() {
        return options.stateDir;
    }

    @Override
    public void log(String line) {
        logLine(line);
    }

    // ------------------------------------------------------------------ the outputs part

    private boolean outputsRunning() {
        return outputs != null && outputsRefused == null;
    }

    /**
     * Starts the outputs part once the Pixhawk's stick map is read - never when an output's RC channel is the
     * steering's or the throttle's (logged; aux unknown, throttle blocked). An output on the yaw or pitch channel
     * (RCMAP_YAW / RCMAP_PITCH; the rear diff is on RC4 = yaw on the rover) rests at 1500, not at the configured idle:
     * ArduRover refuses to arm with that channel off its centre ("Arm: Yaw (RC4) is not neutral", measured in SITL with
     * 1000), and 1500 is below the script's 1600 re-arm all the same.
     */
    private void checkOutputs() {
        if (outputsConfig == null || outputs != null || outputsRefused != null) return;
        int[] stick = sticks.stickChannels(); // the frozen map's
        Float y = fc.param(RCMAP_YAW), p = fc.param(RCMAP_PITCH);
        if (stick[0] < 1 || y == null || p == null) return;
        int sc = stick[0], tc = stick[1], yc = Math.round(y), pc = Math.round(p);
        // every channel the outputs drive must have no RC option on the Pixhawk (RCn_OPTION 0): a press on a channel
        // with an option would switch that option (an arm switch, a mode, a relay) as well
        for (de.droiddrone.rover.pi.outputs.OutputsConfig.Output out : outputsConfig.outputs) {
            if (out == null) continue;
            String name = "RC" + out.rcChannel + "_OPTION";
            fc.requestParam(name);
            Float opt = fc.param(name);
            if (opt == null) return; // read first
            if (Math.round(opt) != 0) {
                outputsRefused = name + " is " + Math.round(opt) + " (an output's channel must have no RC option)";
                log("outputs part NOT started: " + outputsRefused + " - aux unknown, throttle blocked");
                return;
            }
        }
        de.droiddrone.rover.pi.outputs.OutputsConfig c = outputsConfig.copy();
        boolean onYawOrPitch = false;
        for (de.droiddrone.rover.pi.outputs.OutputsConfig.Output out : c.outputs) {
            if (out == null) continue;
            if (out.rcChannel == sc || out.rcChannel == tc) {
                outputsRefused = "an output's RC channel is the steering's (" + sc + ") or the throttle's (" + tc + ")";
                log("outputs part NOT started: " + outputsRefused + " - aux unknown, throttle blocked");
                return;
            }
            if (out.rcChannel == yc || out.rcChannel == pc) onYawOrPitch = true;
        }
        if (onYawOrPitch && c.idleUs != 0 && Math.abs(c.idleUs - RoverRules.NEUTRAL_US) > RoverRules.CENTRE_BAND_US) {
            log("outputs: idle " + c.idleUs + " -> 1500 (an output is on the yaw channel " + yc + " or the pitch channel " + pc
                    + ": ArduRover arms only with them centred)");
            c.idleUs = RoverRules.NEUTRAL_US;
        }
        // the throttle outputs' read-back for the interlock's press lead (SERVOn_FUNCTION 70, 73, 74); none found: empty
        java.util.List<Integer> thr = new java.util.ArrayList<>();
        for (int i = 1; i <= 8; i++) {
            Float fn = fc.param("SERVO" + i + "_FUNCTION");
            if (fn == null) return; // read first
            int f = Math.round(fn);
            if (f == 70 || f == 73 || f == 74) thr.add(i);
        }
        c.throttleOutputs = thr.stream().mapToInt(Integer::intValue).toArray();
        try {
            de.droiddrone.rover.pi.outputs.SwitchedOutputs so = new de.droiddrone.rover.pi.outputs.SwitchedOutputs(c, (item, wantOn, result) ->
                    log("output " + item + " -> " + (wantOn == 1 ? "on" : "off") + ": result " + result));
            interlock = new de.droiddrone.rover.pi.outputs.ThrottleInterlock(so);
            outputs = so;
        } catch (IllegalArgumentException e) {
            outputsRefused = "its settings: " + e.getMessage();
            log("outputs part NOT started: " + outputsRefused + " - aux unknown, throttle blocked");
        }
    }

    /** An output's channel is the (frozen) steering's or throttle's: checked on every frame, not once. */
    private boolean outputsOverlap() {
        de.droiddrone.rover.pi.outputs.SwitchedOutputs so = outputs;
        if (so == null) return false;
        int[] stick = sticks.stickChannels();
        return so.owns(stick[0]) || so.owns(stick[1]);
    }

    private int auxChannel(int rcChannel) {
        if (!outputsRunning() || rcChannel > 8 || outputsOverlap()) return AuxChannels.LEAVE;
        return outputs.channelUs(rcChannel, FcLink.now());
    }

    private boolean throttleAllowed(long now) {
        if (outputsConfig == null) return true;
        de.droiddrone.rover.pi.outputs.SwitchedOutputs so = outputs;
        if (so == null || outputsRefused != null || outputsOverlap()) return false; // configured but not running: blocked
        return interlock.throttleAllowed(now); // the frame builder's own question, once a frame (onConditions: frameStart)
    }

    /** Why throttle is held now, for the log and the tests: "free", the interlock's reason, or why the outputs part isn't running. */
    public String throttleWhy() {
        if (outputsConfig == null) return "free (no outputs part)";
        if (outputsRefused != null) return "outputs part refused: " + outputsRefused;
        de.droiddrone.rover.pi.outputs.ThrottleInterlock i = interlock;
        if (outputs == null || i == null) return "outputs part not started yet (the stick map not read)";
        return i.check(FcLink.now()).toString();
    }

    private int auxSet(int item, int value, long now) {
        if (!outputsRunning()) return RoverWire.RESULT_UNKNOWN_ITEM;
        return outputs.request(item, value != 0 ? 1 : 0, fc.groundSpeedMs(), fc.armed(), false, fc.alive(), now);
    }

    private void servoOutput(com.MAVLink.MAVLinkPacket p) {
        de.droiddrone.rover.pi.outputs.SwitchedOutputs outputs = this.outputs;
        if (outputs == null || p.compid != 1) return;
        com.MAVLink.common.msg_servo_output_raw m = new com.MAVLink.common.msg_servo_output_raw(p);
        if (m.port != 0) return;
        outputs.onServoOutput(new int[]{m.servo1_raw, m.servo2_raw, m.servo3_raw, m.servo4_raw, m.servo5_raw, m.servo6_raw,
                m.servo7_raw, m.servo8_raw, m.servo9_raw, m.servo10_raw, m.servo11_raw, m.servo12_raw, m.servo13_raw,
                m.servo14_raw, m.servo15_raw, m.servo16_raw}, FcLink.now());
    }

    /** A mount on the Pixhawk (MNT1_TYPE read and not 0): only then the camera part sends anything. */
    private boolean mountThere() {
        Float t = fc.param(MNT_TYPE);
        return t != null && t >= 0.5f;
    }

    static int readLimit(Path stateDir) {
        try {
            Path f = stateDir.resolve(LIMIT_FILE);
            if (Files.exists(f)) {
                int v = Integer.parseInt(Files.readString(f, StandardCharsets.UTF_8).trim());
                return Math.max(5, Math.min(100, v));
            }
        } catch (IOException | RuntimeException ignored) {
            // the default
        }
        return DEFAULT_LIMIT_PCT;
    }

    public synchronized RoverPi start() {
        if (ticker != null) return this;
        fc.start();
        link.start();
        stickThread = new Thread(this::stickLoop, "roverPiSticks");
        stickThread.setDaemon(true);
        stickThread.setPriority(Thread.MAX_PRIORITY);
        stickThread.start();
        ticker = new Thread(this::tickLoop, "roverPiTick");
        ticker.setDaemon(true);
        ticker.start();
        gimbal.start();
        if (video != null) video.start();
        log("parts: outputs " + (outputsConfig == null ? "off" : "on (once the stick map is read)") + ", camera " + (video == null ? "none" : "on")
                + ", gimbal when the Pixhawk has a mount, throttle limit " + sticks.limitPct() + " %");
        return this;
    }

    // ------------------------------------------------------------------ for the other parts (camera, aux) and tests

    public FcPort fc() {
        return fc;
    }

    public FcLink fcLink() {
        return fc;
    }

    public PiLink link() {
        return link;
    }

    public RoverSticks sticks() {
        return sticks;
    }

    public RoverLinkLoss linkLoss() {
        return linkLoss;
    }

    public PiTelemetry telemetry() {
        return telemetry;
    }

    /** The switched outputs' ROVER_SET items 0..3 (agent F). */
    public void auxPort(AuxPort p) {
        auxPort = p == null ? AuxPort.NONE : p;
    }

    /** The override frame's other channels (agent F). */
    public void auxChannels(AuxChannels a) {
        sticks.aux(a);
    }

    /** The interlock (agent F). */
    public void throttleGate(ThrottleGate g) {
        sticks.gate(g);
    }

    /** Called for every ROVER_STATE before it goes (on the tick thread): the camera's and the outputs' parts fill theirs. */
    public void addStateFiller(Consumer<RoverWire.State> f) {
        if (f != null) stateFillers.add(f);
    }

    public String name() {
        return name;
    }

    // ------------------------------------------------------------------ the tick

    /**
     * The override frames' own thread, 50 times a round of {@link #TICK_MS}: the link-loss rule and the steady frame -
     * nothing else (no PC link, no file, no log): a gap of more than 0.5 s in the frames stops the rover (its
     * RC_FS_TIMEOUT), RoverSticks counts the late ones. The rule counts the silence from the Pi's start while no stick
     * frame has come since: a Pi started anew under an armed rover (it restarted on the way) stops it too - the Pi's
     * override frames hold the rover's sticks from the start, so no radio of its own drives it meanwhile.
     */
    private long mapHoldAt;
    private boolean armedSeen;
    private volatile long holdCmdAt;
    private volatile int holdCmdSession = -1;

    private void stickLoop() {
        final long startedAt = FcLink.now();
        while (open) {
            long now = FcLink.now();
            try {
                long lastFrame = sticks.lastFrameAt(), session = sticks.sessionAt();
                long base = lastFrame != 0 ? lastFrame : session != 0 ? session : startedAt;
                boolean wasActive = linkLoss.active();
                // the pilot drove again (fresh frames in a stick mode, armed) or armed anew: a later loss may drive back again
                boolean armedNow = fc.armed();
                if (armedNow && (!armedSeen || lastFrame != 0 && now - lastFrame < RoverRules.LINK_LOST_MS && RoverRules.isStickMode(fc.mode()))) {
                    linkLoss.pilotDroveOrArmed();
                }
                armedSeen = armedNow;
                unaskedSelfDriving(now);
                returnToDriver(now);
                // armed unless a fresh heartbeat says DISARMED: a gap in the heartbeat never loses a drive back's phase
                linkLossAsk(linkLoss.step(now, base, !fc.disarmedKnown() && fc.mode() >= 0, fc.mode(), drive.waitS(), drive.continueWithoutLink(),
                        () -> canDriveBack(FcLink.now()), arrivedBack(now)));
                // the stick map changed on the Pixhawk: HOLD, asked again every 1.5 s until shown
                if (sticks.mapChanged() && fc.armed() && fc.mode() != RoverRules.MODE_HOLD && now - mapHoldAt >= RoverLinkLoss.RETRY_MS) {
                    mapHoldAt = now;
                    fc.setMode(RoverRules.MODE_HOLD);
                }
                if (linkLoss.active() && !wasActive) sticks.sendNow(now); // neutral with the HOLD, not up to a repeat later
                else sticks.tick(now);
            } catch (RuntimeException e) {
                // the next round
            }
            try {
                Thread.sleep(TICK_MS);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    /**
     * The pilot's rule (round 4, "Dont use stop"): an armed rover in HOLD - not driving back, the stick map
     * good - goes back to the driver's stick mode by itself once the rover-aware driver's frames have been fresh AND
     * centred for {@link #RETURN_CENTRED_MS} (MANUAL, or SPEED if that was the driver's mode and its own conditions
     * hold). A held trigger or an off-centre stick keeps it in HOLD: it never starts moving by this. Never within 1 s
     * of the driver's own cancel (modeRefused's guard). Refused by the Pixhawk: asked again every 1.5 s, logged once.
     * This replaces "it stays in HOLD when the link returns".
     */
    static final long RETURN_CENTRED_MS = 500;
    /** The newest frame at most this old when the rover is returned (frames come 20 - 50 a second). */
    static final long RETURN_FRESH_MS = 150;
    /** A HOLD from the driver's own cancel (any path: the mode bar, PAUSE, the tunnel) is shown at least this long. */
    static final long RETURN_AFTER_CANCEL_MS = 1000;
    private long returnAskedAt;
    private boolean returnLogged;
    /** When the heartbeat first showed this HOLD (0: not in HOLD), when the last HOLD was left; this HOLD from a cancel. */
    private long holdShownAt, holdLeftAt;
    private boolean holdByCancel;
    private volatile int driverStickMode = RoverRules.MODE_MANUAL;

    private void returnToDriver(long now) {
        int m = fc.mode();
        if (fc.armed() && RoverRules.isStickMode(m)) driverStickMode = m; // the driver's mode, for after a HOLD
        // the clock starts when the heartbeat SHOWS HOLD (never before: the cancel's HOLD may show ~1 s late, round 4, I)
        if (m == RoverRules.MODE_HOLD) {
            if (holdShownAt == 0) {
                holdShownAt = now;
                long c = holdCmdAt;
                holdByCancel = c != 0 && c >= holdLeftAt; // the driver cancelled since the last HOLD was left
            }
        } else if (m >= 0) {
            if (holdShownAt != 0 || holdLeftAt == 0) holdLeftAt = now;
            holdShownAt = 0;
        }
        if (!fc.armed() || m != RoverRules.MODE_HOLD || !link.roverAware() || linkLoss.active()
                || linkLoss.driveBackPending() || sticks.mapChanged()) {
            if (m != RoverRules.MODE_HOLD) returnLogged = false;
            return;
        }
        long since = sticks.centredSince();
        // the frames THEMSELVES centred over 0.5 s without a gap since HOLD showed, the newest just now (a flapping link:
        // never); a cancel's HOLD shown 1 s
        long last = sticks.lastFrameAt();
        if (since == 0 || holdShownAt == 0 || last - Math.max(since, holdShownAt) < RETURN_CENTRED_MS || !pilotFresh(now)
                || now - last > RETURN_FRESH_MS) return;
        if (holdByCancel && now - holdShownAt < RETURN_AFTER_CANCEL_MS) return;
        int want = driverStickMode == RoverRules.MODE_ACRO && modeRefused(RoverRules.MODE_ACRO) == null ? RoverRules.MODE_ACRO
                : RoverRules.MODE_MANUAL;
        if (modeRefused(want) != null) return; // fresh centred frames, not within 1 s of the driver's cancel
        if (returnAskedAt != 0 && now - returnAskedAt < RoverLinkLoss.RETRY_MS) return;
        returnAskedAt = now;
        if (!returnLogged) {
            returnLogged = true;
            logLine("HOLD, the driver's sticks centred: back to " + RoverRules.modeName(want));
        }
        linkLoss.pilotPickedMode();
        sticks.manualGranted(now); // asked with the frames centred: no second centring owed
        fc.setMode(want);
    }

    /** What the link-loss rule asks: HOLD, or the drive back (SMART_RTL, else RTL) at the self-driving limit. */
    private void linkLossAsk(RoverLinkLoss.Ask ask) {
        switch (ask) {
            case HOLD -> fc.setMode(RoverRules.MODE_HOLD);
            case SMART_RTL, RTL -> {
                int m = ask == RoverLinkLoss.Ask.SMART_RTL ? RoverRules.MODE_SMART_RTL : RoverRules.MODE_RTL;
                askedSelf(m);
                logLine("link lost " + drive.waitS() + " s ago and more: driving back (" + RoverRules.modeName(m) + ")");
                if (fc.setMode(m)) selfDrivingSpeedNow();
            }
            default -> {
            }
        }
    }

    /**
     * Round 6, the pilot's order ("when in a automode, and the user presses either the brake or accelerator make the
     * automode end"): while the rover drives itself (GUIDED, AUTO, RTL, SMART_RTL) a fresh frame of the rover-aware
     * driver whose throttle is not at rest (RoverSticks.throttleAtRest) puts it in HOLD at once, as the driver's own
     * cancel; the round-4 rules then keep HOLD while the trigger is held and hand it back once at rest. Steering alone
     * does not. On the frame's own thread, as it comes: no wait added to the stick path (a few comparisons a frame; on a
     * press one MAVLink write), asked again every {@link #THROTTLE_CANCEL_RETRY_MS} while the mode still shows.
     */
    static final long THROTTLE_CANCEL_RETRY_MS = 300;
    private volatile long throttleCancelAt;

    private void throttleEndsSelfDriving(long now) {
        int m = fc.mode();
        if (!fc.armed() || !RoverRules.isSelfDriving(m) || sticks.throttleAtRestNow()) return;
        long last = throttleCancelAt;
        if (last != 0 && now - last < THROTTLE_CANCEL_RETRY_MS) return;
        throttleCancelAt = now;
        logLine("the driver's throttle: self-driving ended (" + RoverRules.modeName(m) + ", HOLD)");
        linkLoss.pilotPresent();
        heldByPilot(now);
        if (!linkLoss.active()) linkLoss.pilotPickedMode();
        fc.setMode(RoverRules.MODE_HOLD);
    }

    /** The link-loss drive back may start: armed, a position, both diffs at an end (no move under way), the speed limit on the Pixhawk. */
    boolean canDriveBack(long now) {
        boolean ok = fc.armed() && positionOk() && outputsAtEnds(now) && speedOnPixhawk();
        if (!ok) logLine("link lost: NOT driving back (" + (!fc.armed() ? "not ARMED" : !positionOk() ? "no GPS position"
                : !outputsAtEnds(now) ? "a diff not at an end" : "the speed limit not on the Pixhawk") + "): it stays in HOLD");
        return ok;
    }

    /** Driving back, its mode shown: stopped (under 0.2 m/s) for 3 s, at least 5 s after it was asked. */
    private long backStillSince;

    private boolean arrivedBack(long now) {
        long asked = linkLoss.backAskedAt();
        double v = fc.groundSpeedMs();
        if (asked == 0 || Double.isNaN(v) || v >= 0.2) {
            backStillSince = 0;
            return false;
        }
        if (backStillSince == 0) backStillSince = now;
        return now - backStillSince >= 3000 && now - asked >= 5000;
    }

    /** The PC's side: telemetry, the phone state record, ROVER_STATE. */
    /** A rover-aware pilot's frames are fresh now. */
    private boolean pilotFresh(long now) {
        long at = sticks.lastFrameAt();
        return link.roverAware() && at != 0 && now - at < RoverRules.LINK_LOST_MS;
    }

    /** Ground speed known and below 0.3 m/s, or not known: the rover counts as stopped. */
    private boolean stopped() {
        double v = fc.groundSpeedMs();
        return Double.isNaN(v) || v < 0.3;
    }

    private long fcFirstAliveAt, leftDisarmAt;
    private boolean startJudged, armedAtFirst;
    private final long startedAt = FcLink.now();
    /** The newest frame of a rover-aware pilot, any session (0: none since start). */
    private volatile long pilotFrameAt;

    /**
     * The two disarms of the Pi's own (on the tick thread, never on the stick thread), both plain (never forced), both
     * never while a pilot's frames are fresh: a program started anew under an armed rover with no pilot within
     * {@link Options#startDisarmMs}; a rover the pilot left - link-loss HOLD, no frames for {@link Options#leftDisarmMs}
     * after the HOLD, stopped.
     */
    void ownDisarms(long now) {
        if (fcFirstAliveAt == 0 && fc.alive()) {
            fcFirstAliveAt = now;
            armedAtFirst = fc.armed(); // FOUND armed: the program started anew under an armed rover
        }
        if (!startJudged && fcFirstAliveAt != 0 && now - fcFirstAliveAt >= options.startDisarmMs) {
            startJudged = true;
            // only a rover found armed at start; never one armed since (a pilot's), never under a drive back
            if (armedAtFirst && fc.armed() && !pilotFresh(now) && stopped() && !linkLoss.driveBackPending()) {
                log("found ARMED at start and no pilot within " + options.startDisarmMs / 1000 + " s: DISARM (mode "
                        + RoverRules.modeName(fc.mode()) + ")");
                fc.armDisarm(false);
            }
        }
        // from the pilot's last frame (a rover-aware pilot's survives a new session: a link cut starts one, and before its
        // first frame the clock counted from the program's start - round 4, G's stand pass); never a frame: from the start
        long last = Math.max(sticks.lastFrameAt(), pilotFrameAt);
        long lostSince = Math.max((last == 0 ? startedAt : last) + RoverRules.LINK_LOST_MS, linkLoss.backAt());
        // never while a drive back counts down or runs (or a route goes on without the link); after one, from its end
        if (fc.armed() && linkLoss.active() && !linkLoss.driveBackPending() && !pilotFresh(now) && fc.mode() == RoverRules.MODE_HOLD
                && now - lostSince >= options.leftDisarmMs && stopped()) {
            if (now - leftDisarmAt >= 2000) { // once, and again every 2 s while it stays armed
                if (leftDisarmAt == 0 || now - leftDisarmAt > 10_000) log("left in HOLD " + (now - lostSince) / 1000 + " s with no pilot, stopped: DISARM");
                leftDisarmAt = now;
                fc.armDisarm(false);
            }
        } else if (!fc.armed()) {
            leftDisarmAt = 0;
        }
        // whatever was ticked: a rover with no pilot, standing still this long even while "continuing", is disarmed in the end
        boolean stillNoPilot = fc.armed() && linkLoss.active() && !pilotFresh(now) && stopped();
        if (!stillNoPilot) {
            stillNoPilotSince = 0;
        } else if (stillNoPilotSince == 0) {
            stillNoPilotSince = now;
        } else if (now - stillNoPilotSince >= Math.max(options.leftDisarmMs, STILL_NO_PILOT_MS) && now - leftDisarmAt >= 2000) {
            log("standing " + (now - stillNoPilotSince) / 1000 + " s with no pilot (" + RoverRules.modeName(fc.mode()) + "): DISARM");
            leftDisarmAt = now;
            fc.armDisarm(false);
        }
    }

    /** A rover with no pilot standing still this long is disarmed whatever its mode or a route's tick (review 3, 7). */
    static final long STILL_NO_PILOT_MS = 300_000;
    private long stillNoPilotSince;

    private void tickLoop() {
        long stateAt = 0, telemetryAt = 0, phoneStateAt = 0, partsAt = 0;
        boolean wasAlive = false, mountUp = false;
        while (open) {
            long now = FcLink.now();
            try {
                ownDisarms(now);
                armToDriveAnswer(now);
                if (now - partsAt >= 100) {
                    partsAt = now;
                    boolean alive = fc.alive();
                    checkOutputs();
                    if (outputsRunning()) outputs.onConditions(fc.groundSpeedMs(), fc.armed(), false, alive, now);
                    // the camera part: limits as read, and the look-forward (MAVLink targeting) at every link up
                    if (mountThere()) {
                        Float y0 = fc.param(MNT_YAW_MIN), y1 = fc.param(MNT_YAW_MAX), p0 = fc.param(MNT_PITCH_MIN), p1 = fc.param(MNT_PITCH_MAX);
                        gimbal.setLimits(y0 == null ? -80 : y0, y1 == null ? 80 : y1, p0 == null ? -90 : p0, p1 == null ? 25 : p1);
                        gimbalOptions.targetSystem = Math.max(1, fc.fcSysId());
                        if (alive && !mountUp) {
                            mountUp = true;
                            gimbal.fcLinkUp();
                        }
                    }
                    if (!alive && wasAlive) mountUp = false;
                    wasAlive = alive;
                }
                if (now - phoneStateAt >= 100) { // ten a second, as the phone (pc.26 on): the PC adds the record's own age
                    phoneStateAt = now;
                    long frameAt = sticks.lastFrameAt(); // the newest pilot frame, written to the Pixhawk as it came
                    telemetry.queuePhoneState(sticks.mapKnown(), link.lastRcSeq(), frameAt == 0 ? -1 : now - frameAt);
                }
                if (now - telemetryAt >= TELEMETRY_MS) {
                    telemetryAt = now;
                    for (byte[] t : telemetry.drain()) link.sendTelemetry(t);
                }
                if (now - stateAt >= STATE_MS) {
                    stateAt = now;
                    stateRound(now);
                    stateDue = false;
                    sendStateNow();
                } else if (stateDue) {
                    stateDue = false;
                    sendStateNow();
                }
            } catch (RuntimeException e) {
                // the next tick
            }
            if (!open) return;
            java.util.concurrent.locks.LockSupport.parkNanos(TICK_MS * 1_000_000L); // an owed state wakes it (sendState)
            if (Thread.interrupted() && !open) return;
        }
    }

    /**
     * Five times a second on the state thread: "continue without link" watched, the routes' uploads, a diff or gear
     * request ended while the Pixhawk drives itself (no press while it makes its own throttle), the parts' ticks.
     */
    private void stateRound(long now) {
        int mode = fc.mode();
        drive.watch(fc.alive() ? mode : -1, fc.armed(), fc.disarmedKnown());
        if (missions.routeComplete() && drive.continueWithoutLink()) {
            logLine("the route ended: continue without link ends with it");
            drive.endContinue();
        }
        missions.tick(now);
        keepSelfDrivingSpeed(now);
        if (outputsRunning() && selfDrivingAskedOrShown() && outputs.busy()) {
            logLine("a diff request ended: the rover drives itself (" + RoverRules.modeName(mode) + ")");
            outputs.cancel(RoverWire.RESULT_REFUSED_MODE, now);
        }
        for (PiPart p : parts) partCall(p, "tick", () -> p.tick(now));
    }

    /** ROVER_STATE as it is now. */
    public RoverWire.State state() {
        long now = FcLink.now();
        RoverWire.State s = new RoverWire.State();
        if (fc.alive()) s.flags |= RoverWire.FLAG_FC_LINK;
        if (fc.armed()) s.flags |= RoverWire.FLAG_ARMED;
        if (sticks.throttleBlocked()) s.flags |= RoverWire.FLAG_THROTTLE_BLOCKED;
        s.throttleLimitPct = sticks.limitPct();
        for (int i = 0; i < 6; i++) s.servoUs[i] = fc.servoUs(i + 1);
        synchronized (this) {
            boolean hello = !setSinceHello && helloSeq >= 0;
            s.lastSetSeq = Math.max(0, hello ? helloSeq : lastSetSeq);
            s.lastSetResult = hello ? helloResult : lastSetResult;
            // a switched output's request goes on after its first answer: its result as it is now
            if (!hello && lastSetResult == RoverWire.RESULT_WORKING && lastSetItem >= 0 && lastSetItem < RoverWire.AUX_COUNT && outputsRunning()) {
                s.lastSetResult = outputs.result(lastSetItem);
            }
        }
        if (outputsConfig != null) for (int i = 0; i < RoverWire.AUX_COUNT; i++) s.aux[i] = outputsRunning() && !outputsOverlap() ? outputs.position(i, now) : RoverWire.POS_UNKNOWN;
        s.piTempC = piTempC();
        long at = sticks.lastFrameAt();
        s.stickAgeMs = at == 0 ? 0xFFFF : (int) Math.min(0xFFFE, Math.max(0, now - at));
        s.roverSw = ROVER_SW;
        s.extras.put(de.droiddrone.rover.RoverDriveWire.EXTRA_ID, driveState(now).encode());
        for (Consumer<RoverWire.State> f : stateFillers) {
            try {
                f.accept(s);
            } catch (RuntimeException ignored) {
                // its own problem
            }
        }
        for (PiPart p : parts) partCall(p, "fill", () -> p.fill(s, now));
        return s;
    }

    /** The driving part's entry (RoverDriveWire, extras 1): the settings, what the rover does about a lost link, its flags. */
    public de.droiddrone.rover.RoverDriveWire.State driveState(long now) {
        int flags = 0;
        if (positionOk()) flags |= de.droiddrone.rover.RoverDriveWire.FLAG_POSITION_OK;
        if (outputsAtEnds(now)) flags |= de.droiddrone.rover.RoverDriveWire.FLAG_OUTPUTS_OK;
        int phase = fc.armed() && linkLoss.active() ? linkLoss.phase() : de.droiddrone.rover.RoverDriveWire.PHASE_NONE;
        if (phase == de.droiddrone.rover.RoverDriveWire.PHASE_NONE && fc.armed() && linkLoss.active()) {
            phase = de.droiddrone.rover.RoverDriveWire.PHASE_HOLDING; // asking HOLD, not shown yet
        }
        return drive.state(phase, linkLoss.leftS(now), flags);
    }

    /** The driving settings (tests, other parts). */
    public RoverDrive drive() {
        return drive;
    }

    /** The state thread: ROVER_STATE filled and sent. */
    private void sendStateNow() {
        RoverWire.State st = state();
        link.sendToPilot(RoverWire.ROVER_STATE, st.encode());
    }

    /** A ROVER_STATE now: the state thread sends it on its next round (within TICK_MS), the parts' entries filled there. */
    private void sendState() {
        stateDue = true;
        Thread t = ticker;
        if (t != null) java.util.concurrent.locks.LockSupport.unpark(t);
    }

    private static int piTempC() {
        try {
            Path t = Path.of("/sys/class/thermal/thermal_zone0/temp");
            if (!Files.isReadable(t)) return 0;
            return (int) Math.round(Integer.parseInt(Files.readString(t).trim()) / 1000.0);
        } catch (IOException | RuntimeException e) {
            return 0;
        }
    }

    // ------------------------------------------------------------------ the pilot's packets

    /** ROVER_SET: set one thing; a repeat of the last seq is answered from its result (not done again). */
    private void roverSet(byte[] d, int off, int len) {
        RoverWire.Set s = RoverWire.Set.decode(d, off, len);
        if (s == null) return;
        if (s.item == RoverWire.SET_HELLO) {
            // the session's PC knows rovers (value: its RoverWire.VERSION); 0 is no such PC. Answered on its own path:
            // ROVER_STATE names the hello's seq until the session's first other SET (ControlLink matches it there)
            if (s.value >= 1) link.hello();
            synchronized (this) {
                int session = link.sessions();
                if (session != helloSessionNo) { // a new session's hello: its SETs are ordered from here (a repeat changes nothing)
                    helloSessionNo = session;
                    setSinceHello = false;
                    lastSetSeq = -1;
                }
                helloSeq = s.seq;
                helloResult = s.value >= 1 ? RoverWire.RESULT_DONE : RoverWire.RESULT_UNKNOWN_ITEM;
            }
            sendState();
            return;
        }
        if (!link.roverAware()) return; // a watcher sets nothing
        linkLoss.pilotPresent(); // during a loss: the pilot is there - no drive back (review 3, 2)
        synchronized (this) {
            // unnumbered and sent again until answered: only a NEWER seq runs (16-bit serial numbers); an older or the
            // same one is answered from the stored result - a late copy of SET 9 never runs after SET 10
            if (lastSetSeq >= 0 && !newer(s.seq, lastSetSeq)) {
                sendState();
                return;
            }
            setSinceHello = true;
            lastSetSeq = s.seq;
            lastSetItem = s.item;
            lastSetResult = RoverWire.RESULT_WORKING;
        }
        int result = s.item == RoverWire.SET_DISARM ? disarm(s.seq)
                : s.item == RoverWire.SET_ARM_TO_DRIVE ? armToDrive(s.seq, s.value) : set(s.item, s.value);
        synchronized (this) {
            // WORKING is set above already, and its final answer is another thread's (DISARM: the slow thread, ARM TO
            // DRIVE: the tick thread) - which may have written it by now: never overwritten with WORKING (round 11)
            if (lastSetSeq == s.seq && result != RoverWire.RESULT_WORKING) lastSetResult = result;
        }
        if (result != RoverWire.RESULT_DONE && result != RoverWire.RESULT_WORKING) log("ROVER_SET item " + s.item + " value " + s.value + ": result " + result);
        sendState(); // the answer at once, not up to 200 ms later
    }

    /**
     * SET_DISARM: the plain disarm (COMPONENT_ARM_DISARM 0, never forced), answered WORKING, then
     * DONE when the Pixhawk acknowledges it or its heartbeat says disarmed within 2 s, DID_NOT_MOVE if it stays armed.
     */
    private int disarm(int seq) {
        fc.armDisarm(false); // always tried first: the link may be back by the time it arrives
        if (!fc.alive()) return RoverWire.RESULT_NO_FC;
        slow.execute(() -> {
            int r;
            try {
                int ack = fc.command(FcLink.CMD_COMPONENT_ARM_DISARM, 0, 0, 0, 0, 0, 0, 0, 2000);
                long end = FcLink.now() + 2000;
                while (ack != FcPort.RESULT_ACCEPTED && fc.armed() && FcLink.now() < end) Thread.sleep(50);
                r = ack == FcPort.RESULT_ACCEPTED || fc.disarmedKnown() ? RoverWire.RESULT_DONE
                        : fc.alive() ? RoverWire.RESULT_DID_NOT_MOVE : RoverWire.RESULT_NO_FC;
            } catch (InterruptedException e) {
                return;
            }
            synchronized (RoverPi.this) {
                if (lastSetSeq == seq) lastSetResult = r;
            }
            if (r != RoverWire.RESULT_DONE) log("DISARM asked by the PC: result " + r);
            sendState();
        });
        return RoverWire.RESULT_WORKING;
    }

    /** Round 11 (G1): the approvals' stamps taken (any result), newest last - one approval arms once. Under this. */
    private final java.util.LinkedHashSet<Integer> armStamps = new java.util.LinkedHashSet<>();

    /**
     * Round 11 (G1, the pilot: "GO arms and drives"): SET_ARM_TO_DRIVE - GO HERE approved on a disarmed rover. Its stamp
     * (the PC's next stick-frame number at GO) taken once: used before or old (ARM_APPROVAL_FRAMES): BAD_VALUE. Then the
     * arming rule and GUIDED's own ({@link #armToDriveRefused}): REFUSED_MODE, why in the log. Else the plain ARM
     * (COMPONENT_ARM_DISARM 1, never forced) sent at once, answered WORKING, then DONE once the heartbeat says ARMED
     * (ARM_SHOWS_MS), DID_NOT_MOVE when it does not - the Pixhawk said no (its "Arm: ..." text goes to the PC).
     * Already armed: DONE, nothing sent. The mode is not changed: the drive follows as GO HERE's own (GUIDED's rule).
     */
    private int armToDrive(int seq, int stamp) {
        if (!fc.alive()) return RoverWire.RESULT_NO_FC;
        synchronized (this) {
            boolean fresh = armStamps.add(stamp);
            while (armStamps.size() > 16) armStamps.remove(armStamps.iterator().next());
            if (!fresh) {
                log("ARM TO DRIVE refused: approval " + stamp + " was taken before");
                return RoverWire.RESULT_BAD_VALUE;
            }
        }
        if (fc.armed()) return RoverWire.RESULT_DONE;
        String old = approvalOld(stamp);
        if (old != null) {
            log("ARM TO DRIVE refused: " + old);
            return RoverWire.RESULT_BAD_VALUE;
        }
        String why = armToDriveRefused(FcLink.now());
        if (why != null) {
            log("ARM TO DRIVE refused: " + why);
            return RoverWire.RESULT_REFUSED_MODE;
        }
        // sent here, at once (never queued behind the slow thread's work: an approval goes now or not at all)
        log("ARM TO DRIVE: GO HERE approved, sticks at rest - ARM");
        long sentAt = FcLink.now();
        if (!fc.armDisarm(true)) return RoverWire.RESULT_NO_FC;
        synchronized (this) {
            armSeq = seq;
            armSentAt = sentAt;
        }
        return RoverWire.RESULT_WORKING;
    }

    /** The arm to drive shows ARMED in the heartbeat within this, or the Pixhawk said no. */
    static final long ARM_SHOWS_MS = 3000;
    /** The arm to drive waiting for its answer: its SET's seq (-1: none) and when it went. Under this. */
    private int armSeq = -1;
    private long armSentAt;

    /**
     * The tick thread: the arm to drive's answer - DONE once the heartbeat says ARMED, DID_NOT_MOVE (or NO_FC) when it
     * has not in ARM_SHOWS_MS. Never on the slow thread: its other work (the router, the health) may block for seconds.
     */
    private void armToDriveAnswer(long now) {
        int r;
        synchronized (this) {
            if (armSeq < 0) return;
            if (fc.armed()) r = RoverWire.RESULT_DONE;
            else if (now - armSentAt >= ARM_SHOWS_MS) r = fc.alive() ? RoverWire.RESULT_DID_NOT_MOVE : RoverWire.RESULT_NO_FC;
            else return;
            if (lastSetSeq == armSeq) lastSetResult = r;
            armSeq = -1;
        }
        if (r != RoverWire.RESULT_DONE) log("ARM TO DRIVE: the Pixhawk did not arm in " + ARM_SHOWS_MS / 1000 + " s (its reason went to the PC)");
        sendState();
    }

    /** The approval's stamp too old (or from no frame yet): why; null: fresh. */
    private String approvalOld(int stamp) {
        int last = link.lastRcSeq();
        if (last < 0) return "no numbered stick frame from the pilot";
        int since = (short) (last - stamp); // frames since the approval's own (16-bit numbers)
        if (since > ARM_APPROVAL_FRAMES || since < -ARM_APPROVAL_AHEAD) return "approval " + stamp + " is " + since + " stick frames old";
        return null;
    }

    /**
     * Round 11 (G1): why the rover may not be armed for GO HERE now; null: it may - the rover-aware pilot's session, known
     * DISARMED, in MANUAL or HOLD (the arming rule's modes), the pilot's frames fresh and at rest with his ARM switch off
     * (RoverSticks.armToDriveWhy), and everything GUIDED will ask once armed (a position, the diffs at an end, the speed
     * limit on the Pixhawk): it never arms for a drive it would refuse.
     */
    String armToDriveRefused(long now) {
        if (!link.roverAware()) return "not from the rover-aware pilot";
        if (!fc.disarmedKnown()) return "not known DISARMED";
        int m = fc.mode();
        if (m != RoverRules.MODE_MANUAL && m != RoverRules.MODE_HOLD) return "arming only in MANUAL or HOLD (" + RoverRules.modeName(m) + ")";
        String sticksWhy = sticks.armToDriveWhy(now);
        if (sticksWhy != null) return sticksWhy;
        return driveRefused(now, RoverRules.MODE_GUIDED);
    }

    int set(int item, int value) {
        switch (item) {
            case RoverWire.SET_THROTTLE_LIMIT -> {
                sticks.limitPct(value);
                int kept = sticks.limitPct();
                slow.execute(() -> { // the file off the session thread
                    try {
                        Files.createDirectories(options.stateDir);
                        Files.writeString(options.stateDir.resolve(LIMIT_FILE), String.valueOf(kept), StandardCharsets.UTF_8);
                    } catch (IOException | RuntimeException e) {
                        log("throttle limit not kept in the state folder: " + e);
                    }
                });
                return RoverWire.RESULT_DONE;
            }
            default -> {
                // the gear servo is removed (round 4); the rover lock (SET_LOCK 32) is removed (round 6)
                if (item == RoverWire.GEAR || item == RoverWire.SET_LOCK) return RoverWire.RESULT_UNKNOWN_ITEM;
                if (item >= 0 && item < RoverWire.AUX_COUNT) {
                    // the pilot's rule: a diff never changes while the Pixhawk drives itself (it makes its
                    // own throttle, the interlock cannot hold it); the lights may
                    if (item != RoverWire.LIGHTS && selfDrivingAskedOrShown()) {
                        logLine("output " + item + " refused: the rover drives itself (" + RoverRules.modeName(fc.mode()) + "), STOP first");
                        return RoverWire.RESULT_REFUSED_MODE;
                    }
                    try {
                        return auxPort.set(item, value, FcLink.now());
                    } catch (RuntimeException e) {
                        return RoverWire.RESULT_UNKNOWN_ITEM;
                    }
                }
                int d = drive.set(item, value, fc.alive() ? fc.mode() : -1, this::slow);
                if (d == RoverWire.RESULT_DONE && item == de.droiddrone.rover.RoverDriveWire.SET_SPEED_LIMIT_AUTO) routeFasterThanTheLimit();
                if (d >= 0) return d;
                long now = FcLink.now();
                for (PiPart p : parts) {
                    int[] r = {PiPart.NOT_MINE};
                    partCall(p, "set", () -> r[0] = p.set(item, value, now));
                    if (r[0] != PiPart.NOT_MINE) return r[0];
                }
                return RoverWire.RESULT_UNKNOWN_ITEM;
            }
        }
    }

    /**
     * The self-driving limit lowered below what the running route asks (its own speed items would take the rover back
     * above it): HOLD at once (review 3, 1b). The limit itself is taken; the route must be sent again to go on.
     */
    private void routeFasterThanTheLimit() {
        if (!fc.armed() || fc.mode() != RoverRules.MODE_AUTO) return;
        if (missions.routeSpeedMs() <= drive.autoCruiseMs() + 0.005) return;
        logLine("route is faster than the new limit (" + Math.round(missions.routeSpeedMs() * 36) / 10.0 + " km/h): HOLD - send it again");
        heldByPilot(FcLink.now());
        mode(RoverRules.MODE_HOLD, FcLink.CMD_DO_SET_MODE);
    }

    /** A 3D GPS fix and a position from it within the last 3 s: the rover may drive itself, and SPEED (ACRO) has its speed. */
    public boolean positionOk() {
        double[] p = telemetry.position();
        return fc.alive() && p != null && p[2] <= 3000;
    }

    /**
     * Both diffs at an end and no switch move under way or settling (the interlock's own word); with no
     * outputs part configured: true. Configured but not running (refused, map not read): false.
     */
    boolean outputsAtEnds(long now) {
        if (outputsConfig == null) return true;
        if (!outputsRunning() || outputsOverlap()) return false;
        de.droiddrone.rover.pi.outputs.ThrottleInterlock i = interlock;
        return i != null && i.check(now).allowed();
    }

    /** The PC's mode bar and route buttons (FcCommand), as the phone's Mavlink.command - with ArduRover's modes. */
    private void fcCommand(byte[] d, int off, int len) {
        if (!link.roverAware()) return; // PiLink keeps them from a watcher already; never a copter's mode numbers
        linkLoss.pilotPresent(); // during a loss: the pilot is there - no drive back (review 3, 2-3)
        FcCommand k = FcCommand.read(d, d.length);
        if (k == null) return;
        switch (k.kind) {
            case FcCommand.MODE -> {
                String why = modeRefused(k.mode);
                if (why != null) {
                    answer(FcLink.CMD_DO_SET_MODE, FcPort.RESULT_DENIED);
                    log("mode " + RoverRules.modeName(k.mode) + " from the PC refused: " + why);
                    return;
                }
                long t = FcLink.now();
                if (k.mode == RoverRules.MODE_HOLD) heldByPilot(t);
                if (!linkLoss.active()) linkLoss.pilotPickedMode(); // frames away: the rule's HOLD stays the rule's
                if (RoverRules.isStickMode(k.mode)) sticks.manualGranted(t); // asked with the frames centred
                mode(k.mode, FcLink.CMD_DO_SET_MODE);
            }
            case FcCommand.MISSION_START, FcCommand.CONTINUE -> {
                // the route on the Pixhawk: AUTO under the self-driving rule; START from its first item
                String why = modeRefused(RoverRules.MODE_AUTO);
                if (why != null) {
                    answer(FcLink.CMD_DO_SET_MODE, FcPort.RESULT_DENIED);
                    log((k.kind == FcCommand.MISSION_START ? "route START" : "route CONTINUE") + " from the PC refused: " + why);
                    return;
                }
                if (k.kind == FcCommand.MISSION_START) missionFromStart();
                linkLoss.pilotPickedMode();
                mode(RoverRules.MODE_AUTO, FcLink.CMD_DO_SET_MODE);
            }
            case FcCommand.PAUSE -> {
                heldByPilot(FcLink.now());
                mode(RoverRules.MODE_HOLD, FcLink.CMD_DO_SET_MODE);
            }
            case FcCommand.GO_LOOK -> answer(CMD_DO_REPOSITION, FcPort.RESULT_UNSUPPORTED);
            case FcCommand.BARO_CAL -> answer(CMD_PREFLIGHT_CALIBRATION, FcPort.RESULT_UNSUPPORTED);
            default -> {
            }
        }
    }

    /**
     * The modes a PC may ask (RoverRules.pilotMayAsk) and their conditions. Null: allowed, else why not.
     * <ul>
     *   <li>HOLD: always.</li>
     *   <li>MANUAL and SPEED (ACRO): the pilot's frames arriving, the newest centred (RoverSticks.modeAllowed: HOLD to
     *       MANUAL with the throttle off centre moves the rover within 89 ms), not within 1 s of the session's HOLD (a
     *       late copy of an earlier GO must not undo a STOP). SPEED also needs the GPS (ArduRover's ACRO holds a speed:
     *       it needs a velocity, and refuses without one on a rover that steers).</li>
     *   <li>GUIDED, AUTO, RTL, SMART_RTL (the Pixhawk drives itself and makes its own throttle): ARMED, the
     *       rover-aware pilot's frames fresh, not within 1 s of a HOLD, a position, both diffs at an end
     *       with no switch move under way or settling (no outputs part: no such rule).</li>
     *   <li>Nothing else (LOITER, FOLLOW, STEERING, ...).</li>
     * </ul>
     */
    public String modeRefused(int mode) {
        if (mode == RoverRules.MODE_HOLD) return null;
        if (!RoverRules.pilotMayAsk(mode)) return RoverRules.modeName(mode) + " is not a mode the rover takes";
        long now = FcLink.now();
        if (holdCmdSession == link.sessions() && now - holdCmdAt < HOLD_GUARD_MS) return (now - holdCmdAt) + " ms after a STOP (a late copy)";
        if (RoverRules.isStickMode(mode)) {
            if (!sticks.modeAllowed(mode, now)) return "the sticks are not centred, or no fresh frame comes";
            if (mode == RoverRules.MODE_ACRO && !positionOk()) return "SPEED needs the GPS";
            return null;
        }
        return selfDrivingRefused(now, mode);
    }

    /** A mode asked within this of the session's HOLD is refused: every command goes twice, unnumbered. */
    static final long HOLD_GUARD_MS = 1000;

    /**
     * Round 11 (G1): an arm-to-drive approval counts this many of the pilot's stick frames after its own (2 - 5 s at 20 - 50
     * frames a second; the PC sends it for 2 s at most), and at most ARM_APPROVAL_AHEAD before it arrived; else it is old.
     */
    static final int ARM_APPROVAL_FRAMES = 100, ARM_APPROVAL_AHEAD = 20;

    /** The rule for anything that makes the Pixhawk drive itself (a mode, a route's start, a guided target). Null: allowed. */
    String selfDrivingRefused(long now, int mode) {
        // ArduRover 4.7.3 refuses RTL disarmed AND raises "Internal Errors 0x100000": no ARM until it restarts (K, SITL)
        if (!fc.armed()) return "arm first (the rover is not known ARMED)";
        return driveRefused(now, mode);
    }

    /** selfDrivingRefused's rules after ARMED - also what an arm to drive must find first (round 11). Null: allowed. */
    private String driveRefused(long now, int mode) {
        if (!link.roverAware()) return "not from the rover-aware pilot";
        if (!pilotFresh(now) || linkLoss.active()) return "no fresh frame from the pilot";
        if (!positionOk()) return "no GPS position";
        if (!outputsAtEnds(now)) return "a diff or the gear is not at an end, or is moving (" + throttleWhy() + ")";
        if (!speedOnPixhawk()) return "the self-driving speed limit is not on the Pixhawk yet (WP_SPEED, RTL_SPEED)";
        if (mode == RoverRules.MODE_AUTO && !missions.routeVerified()) {
            return "send the route again (only a route this Pi sent and read back may start)";
        }
        double route = missions.routeSpeedMs();
        if (mode == RoverRules.MODE_AUTO && route > drive.autoCruiseMs() + 0.005) {
            return "the route asks " + Math.round(route * 36) / 10.0 + " km/h, above the self-driving speed: send it again";
        }
        return null;
    }

    // ------------------------------------------------------------------ the self-driving speed limit

    /**
     * ArduRover 4.7.3 (SITL, docs/rover/SITL-FINDINGS.md "Self-driving speed"): GUIDED, AUTO and SMART_RTL drive at
     * WP_SPEED from the moment they are entered, RTL at RTL_SPEED (0: WP_SPEED); a DO_CHANGE_SPEED holds only until the
     * next change of mode and is refused in HOLD and in GUIDED before its first target. So the limit lives in the
     * Pixhawk's own WP_SPEED (and RTL_SPEED not above it) - true also when the Pi is gone - at RoverDrive.CRUISE_SHARE
     * of the limit (the speed controller's overshoot), and a DO_CHANGE_SPEED to it follows every change into a
     * self-driving mode (a route's own speed item) and every change of the limit.
     */
    static final String WP_SPEED = "WP_SPEED", RTL_SPEED = "RTL_SPEED";

    static final int CMD_DO_CHANGE_SPEED_ = 178;
    private long speedWrittenAt, driveWaitWrittenAt, speedReadAt;
    /** WP_SPEED and RTL_SPEED are read again this often (a change by another ground station is announced; others not). */
    static final long SPEED_READ_MS = 1000;
    /** A self-driving start takes WP_SPEED / RTL_SPEED only as read back this recently (not a cache a script went behind). */
    static final long SPEED_FRESH_MS = 2500;
    /** The drive-back script's wait (only there when the script runs on the Pixhawk). */
    static final String DRV_WAIT = "DRV_WAIT";
    private int selfModeSeen = -1, limitSentX10 = -1;

    /** WP_SPEED read back at the self-driving limit, RTL_SPEED 0 (= WP_SPEED) or not above it. */
    public boolean speedOnPixhawk() {
        Float wp = fc.param(WP_SPEED), rtl = fc.param(RTL_SPEED);
        double want = drive.autoCruiseMs();
        return wp != null && rtl != null && Math.abs(wp - want) <= 0.005 && rtl <= want + 0.005
                && fc.paramAgeMs(WP_SPEED) <= SPEED_FRESH_MS && fc.paramAgeMs(RTL_SPEED) <= SPEED_FRESH_MS;
    }

    /** The state round: WP_SPEED / RTL_SPEED kept (every 2 s at most), the speed sent on a change into self-driving. */
    private void keepSelfDrivingSpeed(long now) {
        if (!fc.alive()) {
            selfModeSeen = -1;
            return;
        }
        fc.requestParam(WP_SPEED);
        fc.requestParam(RTL_SPEED);
        if (now - speedReadAt >= SPEED_READ_MS) { // read again now and then: changed behind the Pi's back without a word
            speedReadAt = now;
            fc.refreshParam(WP_SPEED);
            fc.refreshParam(RTL_SPEED);
        }
        float want = (float) drive.autoCruiseMs();
        Float wp = fc.param(WP_SPEED), rtl = fc.param(RTL_SPEED);
        if (now - speedWrittenAt >= 2000 && wp != null && rtl != null) {
            boolean wrote = false;
            if (Math.abs(wp - want) > 0.005f) {
                logLine("WP_SPEED " + wp + " -> " + want + " m/s (" + Math.round(RoverDrive.CRUISE_SHARE * 100) + " % of the self-driving limit "
                        + drive.autoLimitX10() / 10.0 + " km/h)");
                wrote = fc.setParam(WP_SPEED, want);
            }
            if (rtl > want + 0.005f) {
                logLine("RTL_SPEED " + rtl + " -> 0 (= WP_SPEED, the self-driving limit)");
                wrote |= fc.setParam(RTL_SPEED, 0f);
            }
            if (wrote) speedWrittenAt = now;
        }
        // the Pixhawk's own drive back when the Pi is dead (tools/rover/draupne-driveback.lua): the pilot's wait, 0 = off
        fc.requestParam(DRV_WAIT);
        Float dw = fc.param(DRV_WAIT);
        int waitWant = drive.waitS() == de.droiddrone.rover.RoverDriveWire.WAIT_NEVER ? 0 : drive.waitS();
        if (dw != null && Math.round(dw) != waitWant && now - driveWaitWrittenAt >= 2000) {
            logLine("DRV_WAIT " + Math.round(dw) + " -> " + waitWant + " s (the Pixhawk's own drive back when the Pi is gone)");
            if (fc.setParam(DRV_WAIT, waitWant)) driveWaitWrittenAt = now;
        }
        int mode = fc.mode();
        if (RoverRules.isSelfDriving(mode) && fc.armed()) {
            if (mode != selfModeSeen || drive.autoLimitX10() != limitSentX10) selfDrivingSpeedNow();
            selfModeSeen = mode;
        } else {
            selfModeSeen = -1;
        }
    }

    /** DO_CHANGE_SPEED to the self-driving limit (ground speed, throttle unchanged); its answer is nobody's. */
    private void selfDrivingSpeedNow() {
        limitSentX10 = drive.autoLimitX10();
        fc.commandNoWait(CMD_DO_CHANGE_SPEED_, 1, (float) drive.autoCruiseMs(), -1, 0, 0, 0, 0);
    }

    /**
     * A frame of the PC's MAVLink tunnel (MavTunnel's own filter passed already). Null: may pass.
     * <ul>
     *   <li>A mode (COMMAND_LONG / COMMAND_INT DO_SET_MODE, SET_MODE): the same rule as the mode command.</li>
     *   <li>A guided target (SET_POSITION_TARGET_GLOBAL_INT, a position only, never a velocity) and DO_REPOSITION: the
     *       rule for GUIDED (armed, the pilot's fresh frames, a position, diffs and gear at an end, not just after a
     *       STOP). DO_REPOSITION's speed and DO_CHANGE_SPEED's are capped at the self-driving limit
     *       ({@link #tunnelCapped}); a DO_CHANGE_SPEED below 0 is refused.</li>
     *   <li>The mission protocol passes; a route item only from the allow list
     *       (PiMissions.itemRefused: waypoints, home, a wait, a jump, reverse, a speed up to the self-driving limit), no
     *       fence, rally points only in the rally list. The old MISSION_ITEM (39) never: MavTunnel's filter drops it.</li>
     *   <li>MISSION_START and DO_PAUSE_CONTINUE never: a route starts by the mode bar's START (FcCommand) and its rule.</li>
     * </ul>
     */
    String tunnelRefused(byte[] f, int off, int len) {
        int id = MavTunnel.msgId(f, off, len);
        if (id != 75 && id != 76 && id != 23 && id != 323 && id != 11 && id != 86 && id != 73) return null;
        com.MAVLink.Parser parser = new com.MAVLink.Parser();
        com.MAVLink.MAVLinkPacket p = null;
        for (int i = off; i < off + len && p == null; i++) p = parser.mavlink_parse_char(f[i] & 0xff);
        if (p == null) return "unreadable";
        p = FcLink.padded(p);
        if (id == 86) { // SET_POSITION_TARGET_GLOBAL_INT
            com.MAVLink.common.msg_set_position_target_global_int t = new com.MAVLink.common.msg_set_position_target_global_int(p);
            // a position only: latitude and longitude given (bits 0, 1 clear), velocity, acceleration, yaw and yaw rate
            // ignored (0x8-0x100, 0x400, 0x800 set): a yaw-rate-only target turns the rover in place (review 3, 8)
            if ((t.type_mask & GUIDED_IGNORE_REST) != GUIDED_IGNORE_REST || (t.type_mask & 0x3) != 0) {
                return "a guided target that is not a position only (type mask 0x" + Integer.toHexString(t.type_mask) + ")";
            }
            if (t.lat_int == 0 && t.lon_int == 0 || Math.abs(t.lat_int) > 900_000_000 || Math.abs(t.lon_int) > 1_800_000_000) {
                return "a guided target with no place";
            }
            String why = modeRefused(RoverRules.MODE_GUIDED);
            return why == null ? null : "a guided target: " + why;
        }
        if (id == 73) { // MISSION_ITEM_INT
            com.MAVLink.common.msg_mission_item_int m = new com.MAVLink.common.msg_mission_item_int(p);
            if (m.current == 2) { // a guided waypoint, not a route item: GUIDED's rule, a place only
                String g = modeRefused(RoverRules.MODE_GUIDED);
                if (g != null) return "a guided waypoint: " + g;
                if (m.command != 16 || m.x == 0 && m.y == 0) return "a guided waypoint that is not a place";
                return null;
            }
            String why = PiMissions.itemRefused(m.mission_type, m.command, m.param2, drive.autoCruiseMs());
            if (why == null && m.mission_type == 0 && m.command == CMD_DO_CHANGE_SPEED) missions.tunnelRouteSpeed(m.param2);
            return why;
        }
        if (id == 23 || id == 323) { // PARAM_SET, PARAM_EXT_SET
            String name = id == 23 ? new com.MAVLink.common.msg_param_set(p).getParam_Id()
                    : new String(new com.MAVLink.common.msg_param_ext_set(p).param_id, java.nio.charset.StandardCharsets.US_ASCII);
            name = name == null ? "" : name.replace("\0", "").trim();
            if (ParamGuard.denied(name)) return "parameter " + name + ": never through the tunnel (stick map, failsafes, modes, outputs)";
            if (!fc.disarmedKnown()) return "parameter " + name + ": only while the rover is known DISARMED";
            return null;
        }
        if (id == 11) { // SET_MODE: the custom-mode bit and a mode this build takes
            com.MAVLink.common.msg_set_mode m = new com.MAVLink.common.msg_set_mode(p);
            if ((m.base_mode & 1) == 0) return "SET_MODE without the custom-mode bit";
            return modeRefused((int) m.custom_mode);
        }
        int command;
        float p1, p2;
        if (id == 76) {
            com.MAVLink.common.msg_command_long c = new com.MAVLink.common.msg_command_long(p);
            command = c.command;
            p1 = c.param1;
            p2 = c.param2;
        } else {
            com.MAVLink.common.msg_command_int c = new com.MAVLink.common.msg_command_int(p);
            command = c.command;
            p1 = c.param1;
            p2 = c.param2;
        }
        switch (command) {
            case 176: // ArduPilot truncates: 3.7 would pass as HOLD and become STEERING - whole numbers, the custom-mode bit
                if (((int) p1 & 1) == 0 || p1 != Math.rint(p1)) return "DO_SET_MODE without the custom-mode bit";
                if (p2 != Math.rint(p2) || p2 < 0 || p2 > 255) return "DO_SET_MODE with mode " + p2;
                return modeRefused((int) p2);
            case 180:
                return "DO_SET_PARAMETER (a parameter by its index): never through the tunnel";
            case 300:
            case 193:
                return "command " + command + ": a route starts and goes on by the mode bar (START / CONTINUE), not the tunnel";
            case 192: { // DO_REPOSITION: GUIDED to a point (it changes the mode itself)
                String why = modeRefused(RoverRules.MODE_GUIDED);
                return why == null ? null : "DO_REPOSITION: " + why;
            }
            case 178: { // DO_CHANGE_SPEED
                if (!Float.isFinite(p2) || p2 < 0) return "DO_CHANGE_SPEED of " + p2 + ": not a speed (reverse only by DO_SET_REVERSE)";
                return null;
            }
            default:
                return null;
        }
    }

    static final int CMD_DO_CHANGE_SPEED = 178;
    /** SET_POSITION_TARGET's type mask bits that must say "ignore": velocity, acceleration, force, yaw, yaw rate. */
    static final int GUIDED_IGNORE_REST = 0x8 | 0x10 | 0x20 | 0x40 | 0x80 | 0x100 | 0x400 | 0x800;

    /**
     * A COMMAND_LONG / COMMAND_INT DO_CHANGE_SPEED or DO_REPOSITION whose speed is above the self-driving speed, as a new
     * message with that speed (sent as the Pi's); DO_CHANGE_SPEED not a number: that speed; DO_REPOSITION not a number:
     * -1, no speed (the rover drives at WP_SPEED). Null: the frame goes as it came.
     */
    com.MAVLink.MAVLinkPacket tunnelCapped(byte[] f, int off, int len) {
        int id = MavTunnel.msgId(f, off, len);
        if (id != 75 && id != 76) return null;
        com.MAVLink.Parser parser = new com.MAVLink.Parser();
        com.MAVLink.MAVLinkPacket p = null;
        for (int i = off; i < off + len && p == null; i++) p = parser.mavlink_parse_char(f[i] & 0xff);
        if (p == null) return null;
        p = FcLink.padded(p);
        float cap = (float) drive.autoCruiseMs();
        if (id == 76) {
            com.MAVLink.common.msg_command_long c = new com.MAVLink.common.msg_command_long(p);
            if (c.command == CMD_DO_CHANGE_SPEED && (c.param2 > cap || Float.isNaN(c.param2))) c.param2 = cap;
            else if (c.command == CMD_DO_REPOSITION && Float.isNaN(c.param1)) c.param1 = -1; // no speed: WP_SPEED, under the limit
            else if (c.command == CMD_DO_REPOSITION && c.param1 > cap) c.param1 = cap;
            else return null;
            c.isMavlink2 = true;
            return c.pack();
        }
        com.MAVLink.common.msg_command_int c = new com.MAVLink.common.msg_command_int(p);
        if (c.command == CMD_DO_CHANGE_SPEED && (c.param2 > cap || Float.isNaN(c.param2))) c.param2 = cap;
        else if (c.command == CMD_DO_REPOSITION && Float.isNaN(c.param1)) c.param1 = -1; // no speed (a speed of NaN: FAILED in 4.7.3)
        else if (c.command == CMD_DO_REPOSITION && c.param1 > cap) c.param1 = cap; // ArduRover 4.7.3 FAILs any positive speed (I, SITL)
        else return null;
        c.isMavlink2 = true;
        return c.pack();
    }

    /** A tunnel frame that is the pilot's STOP (DO_SET_MODE / SET_MODE to HOLD). */
    static boolean tunnelHold(byte[] f, int off, int len) {
        return tunnelMode(f, off, len) == RoverRules.MODE_HOLD;
    }

    /** The mode a tunnel frame asks (DO_SET_MODE, SET_MODE; DO_REPOSITION: GUIDED), -1: none. */
    static int tunnelMode(byte[] f, int off, int len) {
        int id = MavTunnel.msgId(f, off, len);
        if (id != 75 && id != 76 && id != 11) return -1;
        com.MAVLink.Parser parser = new com.MAVLink.Parser();
        com.MAVLink.MAVLinkPacket p = null;
        for (int i = off; i < off + len && p == null; i++) p = parser.mavlink_parse_char(f[i] & 0xff);
        if (p == null) return -1;
        p = FcLink.padded(p);
        if (id == 11) return (int) new com.MAVLink.common.msg_set_mode(p).custom_mode;
        int command;
        float p2;
        if (id == 76) {
            com.MAVLink.common.msg_command_long c = new com.MAVLink.common.msg_command_long(p);
            command = c.command;
            p2 = c.param2;
        } else {
            com.MAVLink.common.msg_command_int c = new com.MAVLink.common.msg_command_int(p);
            command = c.command;
            p2 = c.param2;
        }
        if (command == FcLink.CMD_DO_SET_MODE) return Math.round(p2);
        if (command == CMD_DO_REPOSITION) return RoverRules.MODE_GUIDED;
        return -1;
    }

    /** The pilot's STOP (HOLD, PAUSE, by the mode bar or the tunnel): for 1 s no other mode is taken (a late GO copy). */
    private void heldByPilot(long now) {
        holdCmdAt = now;
        holdCmdSession = link.sessions();
    }

    /** The route from its first item: the Pixhawk's current mission item set to 1 (item 0 is home) before AUTO. */
    private void missionFromStart() {
        missions.routeStarted();
        fc.send(new com.MAVLink.common.msg_mission_set_current(1, fc.target(), (short) FcLink.TARGET_COMPONENT, FcLink.GCS_SYSID,
                FcLink.GCS_COMPID, true).pack());
    }

    /**
     * The self-driving modes this Pi run has asked for (the pilot's command, the tunnel, its own drive back) since the
     * heartbeat last showed HOLD or a stick mode. A self-driving mode the heartbeat shows that is not among them (the
     * Pixhawk's own drive-back script, another ground station) is nobody's here (review 3, 4).
     */
    private final Set<Integer> askedSelfModes = ConcurrentHashMap.newKeySet();
    private long unaskedHoldAt, unaskedSince;
    private int unaskedMode = -1;
    static final long UNASKED_CONFIRM_MS = 300;

    void askedSelf(int mode) {
        lastSelfAskAt = FcLink.now();
        askedSelfModes.add(mode);
    }

    private volatile long lastSelfAskAt;
    /** A mode change shows in the heartbeat (10 a second) within this: an older HOLD seen after an ask is no answer to it. */
    static final long ASK_SHOWS_MS = 3000;

    /**
     * The Pi has asked a self-driving mode and the heartbeat has not shown HOLD or a stick mode since (or shows a
     * self-driving one now): no diff or gear may move (review 3, 6) - the heartbeat lags the ask by about 100 ms.
     */
    boolean selfDrivingAskedOrShown() {
        return !askedSelfModes.isEmpty() || fc.alive() && RoverRules.isSelfDriving(fc.mode());
    }

    /**
     * The stick thread, every round: the heartbeat shows a self-driving mode this Pi run did not ask for, armed - with
     * the pilot's frames fresh, HOLD at once (asked again every 1.5 s until shown); with no pilot, the link-loss rule
     * decides (HOLD, then its own drive back only if that is on and its conditions hold).
     */
    private void unaskedSelfDriving(long now) {
        int m = fc.mode();
        if (!fc.alive()) return;
        if (!RoverRules.isSelfDriving(m)) {
            // HOLD or a stick mode shown well after the last ask: the self-driving is over (not the old heartbeat before it)
            if ((m == RoverRules.MODE_HOLD || RoverRules.isStickMode(m)) && now - lastSelfAskAt > ASK_SHOWS_MS) askedSelfModes.clear();
            return;
        }
        if (!fc.armed() || askedSelfModes.contains(m) || !pilotFresh(now)) {
            unaskedSince = 0;
            return;
        }
        // seen for UNASKED_CONFIRM_MS (three heartbeats at 10 a second): never on one stale heartbeat after the wire came back
        if (unaskedSince == 0 || unaskedMode != m) {
            unaskedSince = now;
            unaskedMode = m;
        }
        if (now - unaskedSince < UNASKED_CONFIRM_MS) return;
        if (now - unaskedHoldAt < RoverLinkLoss.RETRY_MS) return;
        unaskedHoldAt = now;
        logLine(RoverRules.modeName(m) + " shown that this Pi did not ask, the pilot here: HOLD");
        fc.setMode(RoverRules.MODE_HOLD);
    }

    private boolean mode(int mode, int command) {
        if (RoverRules.isSelfDriving(mode)) askedSelf(mode);
        if (!fc.alive()) {
            answer(command, FcCommand.NO_FC);
            return false;
        }
        awaitingAck.add(command);
        if (fc.setMode(mode)) return true;
        awaitingAck.remove(command);
        answer(command, refusedResult());
        return false;
    }

    /** A command the choke point (or a gone wire) kept from the Pixhawk: DENIED, as the PC shows a refused command. */
    private int refusedResult() {
        return fc.alive() ? FcPort.RESULT_DENIED : FcCommand.NO_FC;
    }

    private void answer(int command, int result) {
        telemetry.queueRecord(FcCommand.ACK_RECORD, FcCommand.ack(command, result));
    }

    private void commandAck(MAVLinkPacket p) {
        msg_command_ack a = new msg_command_ack(p);
        if (a.result == FcPort.RESULT_IN_PROGRESS) return;
        if (awaitingAck.remove(a.command)) answer(a.command, a.result);
    }

    /** The PC's MAVLink frames for the Pixhawk: MavTunnel's filter, then FcLink's choke point. */
    private void tunnelFromPc(byte[] d, int off, int len) {
        if (!link.roverAware()) return;
        linkLoss.pilotPresent(); // during a loss: the pilot is there - no drive back
        tunnelUsedAt = FcLink.now();
        boolean disarmed = fc.disarmedKnown();
        MavTunnel.split(d, off, len, (f, o, l) -> {
            if (!MavTunnel.toFc(f, o, l, disarmed)) return;
            String why = tunnelRefused(f, o, l);
            if (why != null) {
                log("a tunnel frame from the PC refused: " + why);
                return;
            }
            if (tunnelHold(f, o, l)) heldByPilot(FcLink.now());
            int asked = tunnelMode(f, o, l);
            if (RoverRules.isSelfDriving(asked)) askedSelf(asked);
            int mid = MavTunnel.msgId(f, o, l);
            if (mid == 44 || mid == 45 || mid == 73) missions.routeTouched(); // a route written past the Pi: never started
            com.MAVLink.MAVLinkPacket capped = tunnelCapped(f, o, l);
            if (capped != null) {
                log("a speed from the PC capped at the self-driving speed " + Math.round(drive.autoCruiseMs() * 36) / 10.0 + " km/h");
                fc.send(capped);
            } else {
                fc.sendFrame(f, o, l);
            }
        });
    }

    /** The Pixhawk's frames the tunnel passes, to the PC while it uses the tunnel. */
    private void tunnelToPc(byte[] frame) {
        if (FcLink.now() - tunnelUsedAt > MavTunnel.OPEN_MS) return;
        if (!MavTunnel.toPc(MavTunnel.msgId(frame, 0, frame.length))) return;
        link.sendToPilot(MavTunnel.PACKET, frame);
    }

    // ------------------------------------------------------------------ names

    private static String readName(Options o) {
        try {
            Path f = o.stateDir.resolve(NAME_FILE);
            if (Files.exists(f)) {
                String n = Files.readString(f, StandardCharsets.UTF_8).trim();
                if (PiLink.nameForm(n)) return n;
            }
        } catch (IOException | RuntimeException ignored) {
            // the option's
        }
        // a rover with no name still shows in the PCs' lists, as "RoverNew": the pilot renames it (NAME_ASSIGN keeps it)
        return o.name == null || o.name.isBlank() ? DEFAULT_NAME : o.name;
    }

    /** No name configured or kept: the PCs list it as this, and the master PC names it (Names.ROVER_NEW). */
    static final String DEFAULT_NAME = de.droiddrone.pc.Names.ROVER_NEW;

    private final class Names implements PiLink.NameSource {
        @Override
        public String name() {
            return name;
        }

        @Override
        public String device() {
            return DEVICE;
        }

        @Override
        public String version() {
            return VERSION;
        }

        /** As the phone's Udp.answerName: the position block, the status block, the flight block. */
        @Override
        public void writeBlocks(DataOutputStream out) throws IOException {
            double[] pos = telemetry.position();
            out.writeByte(1);
            out.writeByte(pos == null ? 0 : 1);
            out.writeInt(pos == null ? 0 : (int) Math.round(pos[0] * 1e7));
            out.writeInt(pos == null ? 0 : (int) Math.round(pos[1] * 1e7));
            out.writeShort(pos == null ? 0 : (int) Math.min(65535, pos[2] / 1000));
            out.writeByte(fc.alive() ? (fc.armed() ? 1 : 0) : 2);
            java.net.InetSocketAddress pilot = link.pilot();
            out.writeByte(pilot != null ? 1 : 0);
            byte[] a = pilot == null ? new byte[0] : pilot.getAddress().getAddress();
            out.writeByte(a.length);
            out.write(a);
            out.writeByte(0); // power mode: normal (a Pi has no standby or sleep)
            new FleetProtocol.Status(FleetProtocol.UNKNOWN, false, FleetProtocol.UNKNOWN, FleetProtocol.UNKNOWN, FleetProtocol.UNKNOWN,
                    Short.MIN_VALUE, 0, 0, 0).writeTo(out);
            new FleetProtocol.Flight(telemetry.headingDeg(), fc.alive() ? fc.mode() : -1).writeTo(out);
        }

        @Override
        public void assign(String n) {
            // kept first, then taken: whoever sees the new name finds it in the state folder too
            try {
                Files.createDirectories(options.stateDir);
                Files.writeString(options.stateDir.resolve(NAME_FILE), n, StandardCharsets.UTF_8);
            } catch (IOException | RuntimeException ignored) {
                // kept in memory only: named again after a restart
            }
            name = n;
        }
    }

    // ------------------------------------------------------------------ Tailscale

    /** The Pi's own Tailscale address (interface tailscale0, or a tunN), as TailscaleOnly finds the phone's; null: none. */
    static InetAddress tailscaleAddress() {
        List<TailscaleOnly.Seen> seen = new ArrayList<>();
        try {
            for (NetworkInterface i : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!i.isUp()) continue;
                boolean vpn = i.getName().startsWith("tailscale") || TailscaleOnly.vpnName(i.getName());
                for (InetAddress a : Collections.list(i.getInetAddresses())) seen.add(new TailscaleOnly.Seen(i.getName(), vpn, a));
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
        return TailscaleOnly.own(seen);
    }

    @Override
    public void close() {
        if (!open) return;
        open = false;
        Thread t = ticker, st = stickThread;
        if (t != null) t.interrupt();
        if (st != null) {
            st.interrupt();
            try {
                st.join(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        try {
            sticks.stop(); // a last neutral frame: the rover stops now, not after its failsafe's timeout
        } catch (RuntimeException ignored) {
            // closing anyway
        }
        for (PiPart p : parts) partCall(p, "close", p::close);
        try {
            gimbal.close();
            mavPort.close();
            if (video != null) video.close();
        } catch (RuntimeException ignored) {
            // closing anyway
        }
        slow.shutdownNow();
        link.close();
        fc.close();
    }

    // ------------------------------------------------------------------ main

    public static void main(String[] args) throws Exception {
        Options o;
        try {
            o = Options.parse(args);
            if (o.fc == null) throw new IllegalArgumentException("--fc is required");
            if (o.key == null || o.key.isEmpty()) throw new IllegalArgumentException("--key is required (or key= in rover.properties)");
        } catch (IllegalArgumentException e) {
            System.err.println("RoverPi: " + e.getMessage());
            System.err.println("usage: RoverPi --fc serial:<device>[:baud]|udp:<port>|tcp:<host>:<port> --key <link key>"
                    + " [--bind <address>] [--port 6286] [--name <name>] [--arm-index 4] [--state <dir>]");
            System.exit(2);
            return;
        }
        if (o.bind == null) {
            long saidAt = 0;
            while (tailscaleAddress() == null) { // Tailscale comes up after this program at boot
                long now = System.currentTimeMillis();
                if (now - saidAt > 10_000) {
                    saidAt = now;
                    System.out.println("RoverPi: waiting for Tailscale");
                }
                Thread.sleep(500);
            }
        }
        RoverPi pi = new RoverPi(o).start();
        Runtime.getRuntime().addShutdownHook(new Thread(pi::close, "roverPiShutdown"));
        System.out.println("RoverPi " + VERSION + " on " + pi.link().localAddress() + ", flight controller " + o.fc);
        long saidAt = 0;
        while (true) { // a line a minute: what the service log shows
            Thread.sleep(1000);
            long now = System.currentTimeMillis();
            if (now - saidAt >= 60_000) {
                saidAt = now;
                FcLink f = pi.fcLink();
                System.out.println("RoverPi: fc " + (f.alive() ? "up, mode " + RoverRules.modeName(f.mode()) + (f.armed() ? ", ARMED" : "") : "DOWN")
                        + ", pilot " + (pi.link().inSession() ? "connected" : "none")
                        + ", refused at the choke point " + f.refusedOut() + ", worst override gap " + pi.sticks().takeWorstGapMs()
                        + " ms, late frames " + pi.sticks().lateFrames() + ", stick frames dropped as late " + pi.link().lateFrames()
                        + " (lag now " + pi.link().stickLagMs() + " ms)" + (pi.sticks().mapChanged() ? ", STICK MAP CHANGED" : ""));
            }
        }
    }
}
