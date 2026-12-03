package de.droiddrone.pc;

import de.droiddrone.common.Bytes;
import de.droiddrone.common.DataReader;
import de.droiddrone.common.DetectionAreas;
import de.droiddrone.common.FcCommon;
import de.droiddrone.common.FcInfo;
import de.droiddrone.common.Fec;
import de.droiddrone.common.PacketIds;
import de.droiddrone.common.ReceiverBuffer;
import de.droiddrone.common.SavedPacket;
import de.droiddrone.common.SessionGate;
import de.droiddrone.common.SettingsCommon;
import de.droiddrone.common.UdpCommon;
import de.droiddrone.common.UdpPacketData;
import de.droiddrone.common.UdpSender;
import de.droiddrone.pc.audio.AudioConfig;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import static de.droiddrone.common.Log.log;

/**
 * The PC side of a DroidDrone link: plays the role of the upstream Control app towards the Flight app.
 * Ported from upstream Control/Udp.java and MainActivity's connection thread (RC + handshake only, no video yet).
 */
public class ControlLink {
    public static final int MIN_RC_RATE = 10;
    public static final int MAX_RC_RATE = 250;
    /** As in the settings template. */
    public static final int DEFAULT_RC_RATE = 250;
    /**
     * RC rate we announce to the Flight app. Its only use there is Msp.setRawRc's minimum gap of 1000 / rate / 2 ms
     * (integer maths): frames arriving closer together are DROPPED, and over 4G frames often arrive bunched, so the drop
     * would discard the newest sticks. 255, the largest value the packet's unsigned byte holds, shrinks that window to
     * 1 ms. How often we actually send is our own rcRate.
     */
    static final int ANNOUNCED_RC_RATE = 255;
    /** Betaflight's MSP_RX_MAP has 8 entries (roll, pitch, yaw, throttle, AUX1-4). */
    static final int RX_MAP_SIZE = 8;

    /** SPECTATING / SPECTATOR_WAITING: another PC flies; this one watches through it (see {@link Spectate}). */
    public enum State { CONNECTING, CONFIGURING, READY, VERSION_MISMATCH, SPECTATING, SPECTATOR_WAITING, CLOSED }

    /** No FC data for this long while the link is up: the phone has lost the flight controller. */
    static final long FC_SILENCE_MS = 1500;
    /**
     * Nothing at all from the phone for this long while the link is up (video, telemetry and pongs normally arrive many
     * times a second): a stall. Betaflight has RXLOSS after 100 ms; the link only counts as lost after about 4 s.
     */
    static final long STALL_MS = 300;
    /** A pong older than this: no ping shown (it would look fine while the link is stuck). */
    static final long PING_STALE_MS = 500;
    /** Time after the link comes up for the first FC data to arrive. */
    static final long FC_GRACE_MS = 3000;

    /** Receives the video stream. Called on the network receive thread: copy what you keep, return quickly. */
    public interface VideoListener {
        /** Stream (re)starts: size, codec and the codec config (Annex-B VPS/SPS/PPS). */
        void onVideoConfig(int width, int height, boolean hevc, boolean frontCamera, byte[] codecConfig);

        /** One UDP fragment of a frame; frameSize is only known (> 0) on the fragment at offset 0. */
        void onVideoFragment(boolean keyFrame, short frameNum, int offset, int frameSize, byte[] buf, int dataOffset, int length);

        /** A frame's parity packet (bad coverage mode, phone app 2.3.0-pc.15): a single lost packet can be rebuilt. */
        default void onVideoParity(boolean keyFrame, short frameNum, int frameSize, byte[] buf, int dataOffset, int length) {
        }

        /**
         * The parity of one group of a frame's packets (bad coverage mode, phone app 2.3.0-pc.26): any one lost
         * packet of that group can be rebuilt, so a frame survives one loss per group, not one in all.
         */
        default void onVideoParityGroup(boolean keyFrame, short frameNum, int frameSize, int group, byte[] buf, int dataOffset, int length) {
        }

        /** The decoder's time per frame over the time between frames; above 1 it falls behind (0 = unknown). */
        default double decodeLoad() {
            return 0;
        }

        /**
         * 1.0.64: the share of the last seconds' frames that came lost, damaged or rebuilt from parity, 0-1 (0 = none,
         * or unknown): AUTO goes to bad coverage mode on it (TierPolicy.LOSSY_FRAMES).
         */
        default double frameLossRatio() {
            return 0;
        }

        /**
         * 1.0.70 (phone app pc.53, asked for by profile bit 3): a frame's times, come right before its first fragment -
         * how old the picture was as it left the phone and the Ping the phone had last taken (video.GlassToGlass).
         * @param captureToSendMs 65535 = the phone knows none
         * @param pingEcho        that Ping's stamp, its low 32 bits; pingHoldMs how long the phone held it, 65535 = none taken
         * @param arriveMs        when the packet came, on GlassToGlass.clockMs (the Pings' clock, not MonoClock)
         */
        default void onFrameTime(short frameNum, int captureToSendMs, long pingEcho, int pingHoldMs, long arriveMs) {
        }

        /** 1.0.70: a Pong's round trip, ms, at clockMs (GlassToGlass.clockMs): the link's best is the lowest of them. */
        default void onRoundTrip(int ms, long clockMs) {
        }

        /** 1.0.70: the link is up (again): what was learned of its times belongs to the session before. */
        default void onLinkSession() {
        }

        /**
         * 1.0.71 (phone app pc.53, asked for by profile bit 4 and VIDEO_FEC): a block's Reed-Solomon parity, the whole
         * VIDEO_PARITY_RS packet - its header as Fec.putHeader writes it, checked by Fec.valid before it comes here.
         */
        default void onVideoParityRs(byte[] d, int len) {
        }

        /** 1.0.71: this listener mends frames with RS parity - the profile says so (bit 4) in bad coverage mode and under. */
        default boolean mendsRs() {
            return false;
        }

        /**
         * 1.0.71: the parity the phone is to add now, for the tier (video.FecPolicy, ticked on the session thread beside
         * TierPolicy with the loss the listener measured); null for none to ask for.
         */
        default de.droiddrone.pc.video.FecPolicy.Choice fecChoice(long now, Tier tier) {
            return null;
        }
    }

    /**
     * Receives the phone's live audio (1.0.45): its config and its raw AAC frames. Called on the link's receive and
     * buffer threads (or, watching, the spectator thread): hand the data on and return at once.
     */
    public interface AudioListener {
        void onAudioConfig(AudioConfig config);

        /**
         * One raw AAC frame (a copy, the listener's to keep) of the stream config describes; arrivedMs on
         * MonoClock.ms, as the video's (1.0.49).
         */
        void onAudioFrame(AudioConfig config, byte[] frame, long arrivedMs);
    }

    /** The first phone app build that sends live audio on request (AUDIO, PcAudio). */
    public static final int AUDIO_MIN_PC_BUILD = 34;

    /** What the live audio does now, for the main window. */
    public enum AudioState {
        /** Not flying with a link up (and, watching, no sound from the pilot PC). */
        NONE,
        /** The phone app is older than pc.34. */
        OLD_PHONE,
        /** Asked for (or the phone's version not said yet), nothing yet. */
        WAITING,
        /** The sound comes. */
        ON,
        /** The phone holds it back: its flight controller isn't known disarmed (armed, or no fresh status). */
        HELD,
        /** The phone couldn't start its microphone or encoder. */
        FAILED,
        /** Muted long enough that the phone was asked to stop. */
        STOPPED
    }

    /**
     * The camera always runs at a steady 30 fps. A range (30-60) let it switch with the light, which looked jumpy, and
     * 60 is dark indoors. Not a setting. Phone app 2.3.0-pc.12 matches it to the camera's nearest supported range.
     */
    static final int CAMERA_FPS = 30;
    /** A frame's parity packet: [0x6C][frame number i16][frame size i32][key frame u8][parity] (phone app pc.15). */
    static final byte VIDEO_PARITY = PacketIds.VIDEO_PARITY;
    /**
     * The parity of one group of {@link de.droiddrone.pc.video.FrameAssembler#PARITY_GROUP} packets of a frame:
     * [0x71][frame number i16][frame size i32][key frame u8][group u8][parity] (phone app pc.26, asked for by
     * profile bit 1; older PCs drop the packet).
     */
    static final byte VIDEO_PARITY_GROUP = PacketIds.VIDEO_PARITY_GROUP;
    /**
     * Sets the phone's bitrate step outright: [0x72][step u8], the index into BitrateControl.STEPS_BPS (phone app
     * pc.26; older apps drop it and get the relative ChangeBitRate instead). A filling uplink queue is answered with
     * one packet to the floor, not one step per second.
     */
    static final byte SET_BITRATE = PacketIds.SET_BITRATE;
    /** The first phone app build that takes SET_BITRATE, the group parity, the 16-bit stick sequence and profile bit 2. */
    static final int PC26_BUILD = 26;
    /** Asks the phone for a key frame (DRAUPNE Flight 2.3.0-pc.13 on; older apps ignore it). */
    static final byte KEY_FRAME_REQUEST = PacketIds.KEY_FRAME_REQUEST;
    /**
     * Key frame requests at most this often. Each answer is the biggest burst there is: at 0.5 s the far link of
     * 2026-11-01 asked 1.3-1.5 times a second and its key frames came damaged in turn.
     */
    static final long KEY_FRAME_REQUEST_MS = 1500;
    /**
     * Bad coverage mode: 640x360 (at most 3/4 of the set size), up to 1 Mbit/s, key frames sent twice (phone app 2.3.0-pc.15
     * on; the PC waits a moment for the second copy). Small, light frames in short bursts: far less is lost on a weak
     * uplink. Under it (1.0.33) the survival tier: 480x270 at 15 fps, up to 250 kbit/s, for a link that can't even
     * carry bad coverage mode - some picture rather than none. Above the normal picture (1.0.34) the sharp tier: the
     * sharp size and bitrate limit from the settings (1920x1080, up to 8 Mbit/s), for a link that carries them.
     * VIDEO > Video: AUTO goes sharp after SHARP_AFTER_MS calm at the normal top bitrate and leaves it at the
     * first stall, and goes to bad coverage mode and under when it must. Every tier AUTO can pick is a choice of its
     * own too (1.0.39, the pilot: "include buttons for all the video adjustments that the program may change it to"):
     * SHARP, NORMAL, ROBUST (bad coverage mode) and SURVIVAL hold that tier, whatever the link, from the moment they
     * are chosen - from any tier (up to 1.0.38 ROBUST did nothing while the sharp tier was on).
     */
    public enum VideoMode { AUTO, SHARP, NORMAL, ROBUST, SURVIVAL;
        public static VideoMode parse(String s) {
            for (VideoMode m : values()) if (m.name().equalsIgnoreCase(s == null ? "" : s.trim())) return m;
            for (VideoMode m : values()) if (VideoNames.of(m).equalsIgnoreCase(s == null ? "" : s.trim())) return m; // round 11: "high" too
            return AUTO;
        }

        /** The tier this choice holds; null for AUTO. */
        public Tier forced() {
            return switch (this) {
                case AUTO -> null;
                case SHARP -> Tier.SHARP;
                case NORMAL -> Tier.NORMAL;
                case ROBUST -> Tier.ROBUST;
                case SURVIVAL -> Tier.SURVIVAL;
            };
        }
    }
    /** How much of the picture the link gets, best first: the sharp tier, the normal picture, bad coverage mode, the survival tier (see VideoMode). */
    public enum Tier { SHARP, NORMAL, ROBUST, SURVIVAL }
    public static final String VIDEO_MODE_KEY = "videoMode";
    static final int ROBUST_WIDTH = 640, ROBUST_HEIGHT = 360;
    static final int SURVIVAL_WIDTH = 480, SURVIVAL_HEIGHT = 270;
    static final int SURVIVAL_FPS = 15;
    /** The bitrate step bad coverage mode stays at or under: 1 Mbit/s (BitrateControl.STEPS_BPS). */
    public static final int ROBUST_MAX_STEP = 3;
    /** The survival tier's top: 250 kbit/s; its floor is the phone's lowest, 150 kbit/s (phone app pc.26). */
    public static final int SURVIVAL_MAX_STEP = 1;
    /**
     * Tells the phone the video profile: [0x6B][flags]. Bit 0 = send key frames twice (pc.15), bit 1 = a parity
     * packet per group of packets instead of one per frame (pc.26), bit 2 = encode H.264 instead of H.265 (pc.26:
     * FFmpeg conceals a damaged H.264 frame from the one before; its H.265 decoder shows the damage).
     */
    static final byte VIDEO_PROFILE = PacketIds.VIDEO_PROFILE;
    static final int PROFILE_KEY_FRAMES_TWICE = 1, PROFILE_GROUP_PARITY = 2, PROFILE_AVC = 4;
    /**
     * 1.0.70 (phone app pc.53; an older one reads bits 0-2 by mask and never sees it): profile bit 3 = frame times
     * wanted - in every tier, whenever this PC shows the video. The phone then sends FRAME_TIME [0x53][frameNum i16]
     * [captureToSendMs u16][pingEcho u32][pingHoldMs u16] (65535 = not known) right before each frame's first
     * fragment, unnumbered: the picture's delay from the camera to this screen (video.GlassToGlass, the OSD's G2G).
     * The phone forgets the bit with every new session (bits 0-2 it keeps), so a PC that doesn't ask never gets one.
     */
    static final int PROFILE_FRAME_TIMES = 8;
    static final byte FRAME_TIME = PacketIds.FRAME_TIME;
    /**
     * 1.0.71 (phone app pc.53; older ones read bits 0-2 and go on with the XOR groups and key frames twice): profile bit
     * 4 = this PC mends frames with Reed-Solomon parity - set beside bits 0-2 in bad coverage mode and under, never
     * outside them. A phone that knows it takes it, with VIDEO_FEC [0x54][mPlain u8][mKey u8] (m > 0), as "send
     * VIDEO_PARITY_RS behind each block in place of the XOR groups, key frames once" (Fec; video.FrameAssembler mends).
     * VIDEO_FEC goes at every change of video.FecPolicy's choice (FEC_REPEATS times more) and once a second while it
     * asks for parity; the phone forgets both with every new session. While a spectator that mends no RS watches (a PC
     * of 1.0.66 or before: its HELLO has no Spectate.HELLO_MENDS_RS), the choice is 0 0: the phone sends the XOR
     * groups and key frames twice, as to an older PC (sendFecIfDue).
     */
    static final int PROFILE_RS = 16;
    static final byte VIDEO_FEC = PacketIds.VIDEO_FEC;
    static final byte VIDEO_PARITY_RS = PacketIds.VIDEO_PARITY_RS;
    static final int FEC_REPEATS = 2;
    static final long FEC_REPEAT_MS = 100, FEC_EVERY_MS = 1000;
    /** The parity last told the phone this session (session thread; null: none yet), and its copies still to go. */
    private de.droiddrone.pc.video.FecPolicy.Choice fecSent;
    private int fecRepeats;
    private long fecSentAt;
    /** 1.0.71: the phone was last told to send RS parity this session (written by the session thread). */
    private volatile boolean rsAsked;
    /** 1.0.71: the parity the policy asks for is held back for an older spectator (session thread). */
    private boolean rsHeld;
    /** 1.0.71: a spectator that mends no RS joined while the phone sent it: its key frame is asked for behind the 0 0. */
    private volatile boolean keyFrameAfterFec;
    static final int FRAME_TIME_BYTES = 11;
    /**
     * Frame times asked for and none come while the video does: the profile goes again this often, at most this many
     * times a session. It is unnumbered; lost with its copies, the phone would send none for the whole session. An
     * older phone app gets the few packets too and finds its flags as they were.
     */
    static final long PROFILE_REFRESH_MS = 3000;
    static final int PROFILE_REFRESHES = 5;
    private int profileRefreshes;
    private long lastProfileAt;
    /** When the last FRAME_TIME came (MonoClock.ms); 0 = none. */
    private volatile long lastFrameTimeAt;
    /** Upstream's Control app asks for the stream every 2.5 s until the codec config arrives. */
    private static final int START_VIDEO_RETRY_MS = 2500;
    /**
     * The link back after a loss: this long later the PC looks whether the video came back with it. The phone's
     * stream usually never stopped (the loss was the link, not the phone), and asking for it again would close and
     * rebuild the phone's encoder and camera session: 3-5 s of no picture. Only a stream that really stopped (the
     * phone app restarted) is asked for again.
     */
    static final long VIDEO_CHECK_MS = 1500;
    /** Telemetry comes but no video fragment for this long: the phone's camera or encoder died; StartVideo again. */
    static final long VIDEO_DEAD_MS = 3000;
    /** A size or codec switch was sent: the video watchdog waits this long for the phone's restart. */
    private static final long VIDEO_SWITCH_QUIET_MS = 5000;
    /**
     * The flight controller's state (FcInfo, the mode names the armed flag is read by) is kept this long into a
     * link loss: a short loss ends with the same FC, and the sticks' armed-resume rule needs the state. Longer, and
     * a different FC or a restarted phone app is likely enough to read it all again.
     */
    static final long FC_STATE_KEEP_MS = 60_000;
    /** Connect goes out this often while reconnecting: for RECONNECT_FAST_MS after a loss, then every CONNECT_MS. */
    static final long CONNECT_FAST_MS = 150, CONNECT_MS = 500, RECONNECT_FAST_MS = 5000;
    /** Config goes out this often until the phone has taken it. */
    static final long CONFIG_RETRY_MS = 250;
    /**
     * F-112: VERSION_MISMATCH is not for good - the handshake goes on at this pace: the Config while the link is up
     * (the phone judges the version by it), a Connect while it is down. A phone that can't serve this version answers
     * each Config with VersionMismatch again; one that takes it ends the mismatch, and the link goes on to READY.
     */
    static final long VERSION_RETRY_MS = 5000;
    /** The session thread's tick while connecting: a Connect answered is followed by the Config within this. */
    private static final long SESSION_TICK_MS = 50;
    /**
     * The mode names are asked for this often until they come (1.0.64: was 2 s). Their answer rides an unnumbered
     * telemetry packet, and without them the armed state is unknown - which the sticks' start now waits for
     * (RcSession.FC_READ_WAIT_MS): on a link that loses packets 2 s a try left that wait too little.
     */
    static final long BOX_NAMES_RETRY_MS = 1000;

    private final PcConfig config;
    private final InetAddress remoteIp;
    private final int remotePort;
    private final int localPort;
    private final String key;
    private DatagramSocket socket;
    private UdpSender udpSender;
    private volatile ReceiverBuffer receiverBuffer;
    private volatile boolean running;
    private volatile boolean configReceived;
    private volatile long readyAt;
    /** The link has been READY once: from then on the sticks and pings go out whether or not the phone is heard. */
    private volatile boolean everReady;
    /** When the link was last lost (MonoClock.ms); 0 = never. */
    private volatile long lostAt;
    /** When the link last came back after a loss; 0 = never. */
    private volatile long reconnectedAt;
    /** Ask the phone for FcInfo and the mode names once more (the link came back: kept meanwhile, refreshed now). */
    private boolean refreshFc;
    /**
     * When that refresh was asked and not answered yet (0 = none open): asked again every FC_REFRESH_RETRY_MS. The
     * transport's acknowledgement doesn't promise the answer was used (a skipped gap is acknowledged too).
     */
    private volatile long fcRefreshAskedAt;
    static final long FC_REFRESH_RETRY_MS = 1500;
    /** When to look whether the video came back with the link (0 = not due). */
    private long videoCheckAt;
    /** The video watchdog is quiet until then (a switch was sent). */
    private long videoQuietUntil;
    /** When the last video fragment and the last telemetry packet came from the phone; 0 = none yet. */
    private volatile long lastVideoFragmentAt, lastTelemetryAt;
    /** Tailscale's way to the phone is a relay (DERP): the sticks ride TCP there, and AUTO holds bad coverage mode. */
    private volatile boolean relayed;
    private volatile long lastVideoConfigRequest;
    /**
     * The phone said it can't take this version's Config: counted only while this session's Config is not taken yet,
     * ended when the phone takes one (F-112; asked again every VERSION_RETRY_MS).
     */
    private volatile boolean versionMismatch;
    /** When a version answer that changed nothing was last said in the log (buffer thread). */
    private long versionAnswerSaidAt;
    private volatile FcInfo fcInfo;
    private volatile int pingMs;
    private volatile long lastPingTimestamp;
    /** When anything last arrived from the phone (MonoClock.ms); 0 = nothing yet. */
    private volatile long lastReceivedAt;
    private long lastRcErrorLog;
    private final AtomicLong rcFramesSent = new AtomicLong();
    private final AtomicLong telemetryPacketsReceived = new AtomicLong();
    /** Longest pause between two RC frames sent / telemetry packets received since last taken (link log). */
    private final AtomicLong maxRcGapNs = new AtomicLong();
    private final AtomicLong maxTelemetryGapNs = new AtomicLong();
    private final AtomicLong maxPingMs = new AtomicLong();
    private long lastRcNs;
    private long lastTelemetryNs;
    private final FcTelemetry telemetry = new FcTelemetry();
    private volatile long lastKeyFrameRequest;
    private final AtomicLong keyFrameRequests = new AtomicLong();
    /** The video tier and AUTO's choice of it (see VideoMode, Tier). */
    private final TierPolicy tierPolicy = new TierPolicy();
    private volatile VideoMode videoMode;
    private int profileSends;
    private long nextProfileSend;
    /** The profile goes this many times more after a session's first config, the first this soon after it. */
    static final int PROFILE_REPEATS = 2;
    static final long PROFILE_REPEAT_MS = 150;
    private int configResends;
    private long nextConfigResend;
    /** The picture width of the phone's last video stream (its VideoInitialFrame); 0 before the first. */
    private volatile int videoWidth;
    /** A size switch not yet seen in the phone's stream: checked from this time on, at most VERIFY_TRIES times. */
    private long verifyFrom = -1;
    private int verifyTries;
    static final long VERIFY_AFTER_MS = 3000;
    static final int VERIFY_TRIES = 3;
    private volatile VideoListener videoListener;
    private volatile AudioListener audioListener;
    /** The phone's audio config (its AudioInitialFrame), or null: none came on this link. */
    private volatile AudioConfig audioConfig;
    /** When the last audio frame came (MonoClock.ms); 0 = none. */
    private volatile long lastAudioFrameAt;
    private final AudioRequest audioRequest = new AudioRequest();
    private volatile boolean videoHevc = true;
    private volatile boolean videoConfigReceived;
    /** Spectators may watch through this PC (direct phone mode only: the phone points them here). */
    private boolean spectatorsEnabled;
    private boolean spectatorsAllowed;
    private int spectatorDelayMs = SpectatorClient.DEFAULT_DELAY_MS;
    private volatile SpectatorHost host;
    /** Set once the phone said another PC flies: from then on this link only watches. */
    private volatile SpectatorClient spectator;
    /** Connected as a spectator on purpose (Connect as: Spectator): never asks the phone to fly, from the start. */
    private boolean watchOnly;
    private volatile Consumer<String> events = msg -> log(msg);

    public ControlLink(PcConfig config, InetAddress remoteIp, int remotePort, int localPort) {
        this.config = config;
        this.remoteIp = remoteIp;
        this.remotePort = remotePort;
        this.localPort = localPort;
        this.key = config.getKey();
        // rover work: the vehicle picked is a rover's (RoverAlpha ...) - its sticks wait for its FC's word from the start
        this.roverNamed = Names.kindOf(config.getString(Names.PHONE_NAME_KEY)) == Names.Kind.ROVER;
    }

    /** Ask for the video stream (call before start). hevc = request H.265, else H.264. */
    public void setVideoListener(VideoListener listener, boolean hevc) {
        videoListener = listener;
        videoHevc = hevc;
    }

    /** The live audio's listener (1.0.45); may be set while the link runs. */
    public void setAudioListener(AudioListener listener) {
        audioListener = listener;
    }

    /**
     * Spectator mode (call before start): a PC that connects while another flies is told so by the phone and watches
     * through that PC. allowed = false: this PC lets nobody watch (a spectator is told so).
     */
    public void enableSpectators(boolean allowed, int delayMs) {
        spectatorsEnabled = true;
        spectatorsAllowed = allowed;
        spectatorDelayMs = delayMs;
    }

    /**
     * Connect as a spectator (call before start, after {@link #enableSpectators}): this link never asks the phone to
     * connect; it asks who flies and watches through that PC, and waits while nobody does.
     */
    public void watchOnly() {
        watchOnly(false);
    }

    /**
     * @param pilotPc the address this link was given is the pilot PC's (1.0.35: a PC picked by name), not the phone's:
     *                its stream is asked for straight (HELLO), without asking a phone who flies
     */
    public void watchOnly(boolean pilotPc) {
        watchOnly = true;
        watchPilotPc = pilotPc;
    }

    private boolean watchPilotPc;

    /**
     * Fleet FL-6 (call before start): this link is the group's hand-over to its new lead - the pilot's sticks must be on
     * it within 500 ms. Until the link is first READY, two things differ, nothing after:
     * <ul>
     * <li>The session thread turns every {@link #HANDOVER_TICK_MS} rather than {@link #SESSION_TICK_MS}: the Config goes
     * out the moment the phone's answer is in, and READY is seen the moment it is.</li>
     * <li>The sticks go as soon as the phone's session is up (its answer to the Connect) - the phone takes stick frames
     * from then on, the Config's round trip is not waited for. Until the phone's version is read they go in the layout
     * every phone app takes (no sequence), as to an older app.</li>
     * </ul>
     * And its Connects go at the pace of a reconnect ({@link #CONNECT_FAST_MS}). The pings and the stick path itself are
     * as on any link.
     */
    public void handOver() {
        handOver = true;
    }

    private volatile boolean handOver;
    /** The session thread's turn while a hand-over's link comes up. */
    static final long HANDOVER_TICK_MS = 5;

    private long sessionTickMs() {
        return handOver && !everReady ? HANDOVER_TICK_MS : SESSION_TICK_MS;
    }

    /** A hand-over's link before its first READY: the phone's session is up (its answer came), the version not refused. */
    private boolean handOverLive() {
        return handOver && !everReady && !versionMismatch && isConnected();
    }

    /** Connected as a spectator on purpose, rather than turned into one because another PC flies. */
    public boolean isWatchOnly() {
        return watchOnly;
    }

    /** Allow spectators switched while connected: from now on (off sends those watching away). */
    public void setSpectatorsAllowed(boolean allowed) {
        spectatorsAllowed = allowed;
        SpectatorHost h = host;
        if (h != null) h.setAllowed(allowed);
    }

    /** Where spectator news goes (joined, left, paused); the app log otherwise. */
    public void setEvents(Consumer<String> events) {
        this.events = events;
    }

    /**
     * 1.0.56: the address the link's sockets bind to (call before start): the virtual fleet's pilot PC, on a loopback
     * address of its own, answers from it. Null (the default): chosen by the peer (S-LINK-2, {@link LinkPlace}).
     */
    public void setLocalAddress(InetAddress address) {
        localAddress = address;
    }

    private InetAddress localAddress;

    /** S-LINK-2: where this PC's Tailscale address is read (call before start); this PC's own adapters by default. */
    public void setOwnTailscale(OwnTailscale own) {
        ownTailscale = own;
    }

    private OwnTailscale ownTailscale = OwnTailscale.pc();

    /** The link socket's options, on every socket it opens (a reopen's on a new address too). */
    private static void setUp(DatagramSocket s) throws IOException {
        s.setReceiveBufferSize(UdpCommon.packetLength * 300);
        // room for a burst (config, requests, pings and a stick frame in the same moment): with one packet's
        // worth, the second packet in a tick is dropped by the socket, not delayed
        s.setSendBufferSize(64 * 1024);
        s.setTrafficClass(0x10);
    }

    public void start() throws IOException {
        // S-LINK-2: bound by the peer, never on every address - a phone or PC on Tailscale on this PC's own Tailscale
        // address (parked, nothing sent, while there is none: "No Tailscale", opened there when it comes), this PC's
        // own (the virtual fleet, the test bench) on loopback; any other address is refused (LinkPlace.NotTailscale)
        PeerSocket s = localAddress != null ? PeerSocket.at(localAddress, localPort, ControlLink::setUp)
                : PeerSocket.forPeer(remoteIp, localPort, ownTailscale, ControlLink::setUp);
        socket = s;
        s.onMoved(this::onSocketMoved);
        if (localPort == lastClosedPort) lastClosedPort = -1; // this port is a live session of this PC again
        udpSender = new UdpSender(socket);
        udpSender.connect(remoteIp, remotePort);
        receiverBuffer = new ReceiverBuffer(udpSender, false, key, key);
        if (watchOnly) {
            // asks the phone who flies (PILOT_QUERY, never a Connect), then joins that PC
            spectator = new SpectatorClient(socket, remoteIp, remotePort, key, spectatorDelayMs,
                    watchPilotPc ? new Spectate.Address(remoteIp, remotePort) : null, this::playSpectated, this::spectatorHelloFlags);
            if (watchPilotPc) spectator.pilotIsFixed();
        } else if (spectatorsEnabled) {
            try {
                host = new SpectatorHost(key, spectatorsAllowed, socket, () -> getState() == State.READY, this::getPing,
                        msg -> events.accept(msg), this::spectatorJoined); // a new spectator starts at a key frame
            } catch (IOException e) {
                log("Spectators can't watch: " + e); // flying works as before
            }
        }
        running = true;
        startThread(this::receiverRun, "receiverThread", Thread.MAX_PRIORITY);
        startThread(this::bufferRun, "bufferThread", Thread.NORM_PRIORITY);
        startThread(this::pingRun, "pingThread", Thread.NORM_PRIORITY);
        startThread(this::sessionRun, "sessionThread", Thread.NORM_PRIORITY);
    }

    /**
     * S-LINK-2: this PC has no Tailscale address and the link's peer is on Tailscale - its socket is parked, nothing goes
     * out, and it opens on the address when it comes.
     */
    public boolean waitsForTailscale() {
        return socket instanceof PeerSocket p && !p.isClosed() && p.waitsForTailscale();
    }

    /** S-LINK-2: the link's socket was opened anew where it belongs (the address watch's thread): said in the log. */
    private void onSocketMoved(LinkPlace at) {
        events.accept(at.parked() ? LinkPlace.NO_TAILSCALE + " on this PC: the link waits for it." : "Tailscale is up: the link goes on.");
    }

    private void startThread(Runnable run, String name, int priority) {
        Thread t = new Thread(run, name);
        t.setDaemon(true);
        t.setPriority(priority);
        t.start();
    }

    private void receiverRun() {
        // room for the phone's packets and, when watching, the same with the pilot PC's STREAM header in front: a
        // datagram longer than the buffer is cut off without a word, and a cut video packet breaks its frame
        byte[] buf = new byte[UdpCommon.packetLength + Spectate.STREAM_HEADER + 16];
        DatagramPacket packet = new DatagramPacket(buf, buf.length);
        while (running) {
            try {
                socket.receive(packet);
                if (!packet.getAddress().equals(remoteIp) || packet.getPort() != remotePort) {
                    onForeignPacket(packet);
                    continue;
                }
                byte[] d = packet.getData();
                if (packet.getLength() > 0 && d[0] == SLEEP_HELLO) { // the sleeping phone's check: answered at once;
                    onSleepHello(d, packet.getLength());               // not a sign of the link, which is down on purpose
                    continue;
                }
                if (roverFarEnd() && de.droiddrone.common.OverwatchProtocol.isFromPhone(d, packet.getLength())) {
                    OverwatchSink sink = overwatchSink; // round 5 (N): a rover's overwatch packets come from its link port
                    if (sink != null) sink.offer(d, packet.getLength(), packet.getAddress(), packet.getPort());
                    continue;
                }
                if (de.droiddrone.common.SleepSnapshot.isPiece(d, packet.getLength())) { // 2026-11-25: its camera picture,
                    SnapshotStore s = snapshots;                                          // asked for at its check-in: nor this
                    if (s != null) s.onPiece(remoteIp.getHostAddress(), d, packet.getLength());
                    continue;
                }
                lastReceivedAt = MonoClock.ms();
                if (packet.getLength() > 0 && d[0] == UdpCommon.Connect) {
                    // the phone's answer is this link's own Connect sent back: a damaged one is none - the buffer refuses
                    // it, and it counts for nothing here either (2026-11-24, the protocol fuzz)
                    if (!answerTakenByTheBuffer(d, packet.getLength())) continue;
                    if (answerOfAnOlderTry(d, packet.getLength(), lastReceivedAt)) continue; // 1.0.71: it starts nothing
                    connectAnsweredAt = lastReceivedAt; // it hears us again
                    sessionStarts.incrementAndGet();
                }
                if (handleVideoFragment(packet)) continue;
                if (packet.getLength() > 0 && d[0] == UdpCommon.AudioFrame) { // unnumbered: the queue adds nothing
                    if (isConnected()) onAudioFrame(d, packet.getLength(), true);
                    continue;
                }
                if (packet.getLength() > 0 && (d[0] == Spectate.PILOT_AT || d[0] == Spectate.NO_PILOT)) {
                    onPhoneSpectateAnswer(d, packet.getLength());
                    continue;
                }
                int unanswered = receiverBuffer.getUnansweredStarts();
                receiverBuffer.addPacket(packet);
                if (receiverBuffer.getUnansweredStarts() != unanswered) onSessionWithoutAnswer();
            } catch (Exception e) {
                if (running) log("Receiver error: " + e);
            }
        }
    }

    /** The reply to another PC's NAME_QUERY (1.0.35): set by the main window, which knows this PC's name. */
    private volatile java.util.function.Supplier<byte[]> nameReply;

    public void setNameReply(java.util.function.Supplier<byte[]> reply) {
        nameReply = reply;
    }

    /** Not from the phone: a spectator asking this PC, (when this PC watches) the pilot PC, or a PC asking who this is. */
    /** Another phone's sleep check-in while this link holds the port: the handler's answer (MainWindow: sleep on). */
    private volatile java.util.function.BiFunction<String, byte[], Boolean> foreignSleepHandler;

    public void setForeignSleepHandler(java.util.function.BiFunction<String, byte[], Boolean> handler) {
        foreignSleepHandler = handler;
    }

    /** FLEET MANAGEMENT (1.0.52): a sleeping phone's check-in (address, hello) - its queued FLEET_MODE, or null. */
    private volatile java.util.function.BiFunction<String, byte[], byte[]> fleetHello;

    public void setFleetHello(java.util.function.BiFunction<String, byte[], byte[]> hook) {
        fleetHello = hook;
    }

    /**
     * 2026-11-25: the sleeping phones' camera pictures (the window's SnapshotStore) - asked for at their check-ins on
     * this port, their pieces taken here. Null: none asked for.
     */
    private volatile SnapshotStore snapshots;

    public void setSnapshots(SnapshotStore store) {
        snapshots = store;
    }

    /** A check-in's ask for its camera picture (SnapshotStore.Reply.NONE without a store). */
    private SnapshotStore.Reply snapshotAsk(InetAddress from, byte[] hello) {
        SnapshotStore s = snapshots;
        return s == null || from == null ? SnapshotStore.Reply.NONE : s.onHello(from.getHostAddress(), hello);
    }

    /**
     * 1.0.47: where a phone's overwatch packets go (OverwatchHub.offer: a copy into its queue, nothing more). They come
     * from the phone's own overwatch socket, never the link's port, so they arrive here as foreign packets.
     */
    private volatile OverwatchSink overwatchSink;

    public interface OverwatchSink {
        void offer(byte[] d, int len, java.net.InetAddress from, int port);
    }

    public void setOverwatchSink(OverwatchSink sink) {
        overwatchSink = sink;
    }

    /** 1.0.56: where a spectator's MIRROR_HELLO goes while this link holds the port (the window's MirrorHost). */
    private volatile MirrorHost mirrorHost;

    public void setMirrorHost(MirrorHost m) {
        mirrorHost = m;
    }

    private void onForeignPacket(DatagramPacket packet) {
        if (packet.getLength() < 1) return;
        if (de.droiddrone.common.OverwatchProtocol.isFromPhone(packet.getData(), packet.getLength())) {
            OverwatchSink sink = overwatchSink;
            if (sink != null) sink.offer(packet.getData(), packet.getLength(), packet.getAddress(), packet.getPort());
            return;
        }
        if (de.droiddrone.common.SleepSnapshot.isPiece(packet.getData(), packet.getLength())) {
            SnapshotStore s = snapshots; // 2026-11-25: another phone's camera picture, asked for at its check-in
            if (s != null) s.onPiece(packet.getAddress().getHostAddress(), packet.getData(), packet.getLength());
            return;
        }
        if (packet.getLength() >= 6 && packet.getData()[0] == SLEEP_HELLO) {
            java.util.function.BiFunction<String, byte[], Boolean> h = foreignSleepHandler;
            byte[] hello = java.util.Arrays.copyOf(packet.getData(), packet.getLength());
            String from = packet.getAddress().getHostAddress();
            java.util.function.BiFunction<String, byte[], byte[]> f = fleetHello;
            byte[] mode = f == null ? null : f.apply(from, hello); // a fleet mode queued for this phone
            try {
                if (mode != null) socket.send(new DatagramPacket(mode, mode.length, packet.getAddress(), packet.getPort()));
            } catch (IOException ignored) {
                // again at its next hello
            }
            // 2026-11-25: its camera picture, when this PC hasn't that one - asked for ahead of the answer too
            SnapshotStore.Reply picture = snapshotAsk(packet.getAddress(), hello);
            try {
                if (picture.get() != null) socket.send(new DatagramPacket(picture.get(), picture.get().length, packet.getAddress(), packet.getPort()));
            } catch (IOException ignored) {
                // again at its next hello
            }
            Boolean wake = h == null ? null : h.apply(from, hello);
            if (wake != null && sleepAnswerDue(mode != null || picture.holdSleepOn(), wake)) {
                try {
                    socket.send(new DatagramPacket(new byte[]{SLEEP_ANSWER, (byte) (wake ? 1 : 0)}, 2, packet.getAddress(), packet.getPort()));
                } catch (IOException ignored) {
                }
            }
            return;
        }
        if (packet.getData()[0] == Names.NAME_QUERY) {
            java.util.function.Supplier<byte[]> r = nameReply;
            if (r != null) NameService.answer(socket, packet, config.getKey(), r);
            return;
        }
        if (packet.getData()[0] == Mirror.HELLO) { // 1.0.56: a spectator asks for this PC's own view
            MirrorHost m = mirrorHost;
            if (m != null) m.onHello(packet, socket);
            return;
        }
        SpectatorHost h = host;
        SpectatorClient c = spectator;
        if (h != null && packet.getData()[0] == Spectate.HELLO) {
            h.onHello(packet);
        } else if (c != null) {
            c.onPacket(packet);
        }
    }

    /**
     * The phone serves another PC. Answer to our Connect (or, once watching, to a PILOT_QUERY): this link turns into
     * a spectator for good - it stops asking the phone to connect, so it can't take the drone over.
     */
    private void onPhoneSpectateAnswer(byte[] d, int len) {
        if (isConnected() || !spectatorsEnabled) return;
        SpectatorClient c = spectator;
        if (d[0] == Spectate.NO_PILOT) {
            if (c != null) c.onNoPilot();
            return;
        }
        Spectate.Address pilot = Spectate.readPilotAt(d, len);
        if (pilot == null) return;
        if (isThisPc(pilot) || mayBeThisPcMoved(MonoClock.ms())) {
            // the phone still holds this PC's previous session (seen 2026-11-02 after a link loss: it named this
            // very PC as the pilot, and this PC sat as a spectator of itself, never asking to connect again). Not
            // a pilot to watch: keep asking, a little faster, until the phone lets go
            long now = MonoClock.ms();
            if (now - ownSessionNamedLog >= 2000) {
                ownSessionNamedLog = now;
                events.accept("Device still holds this PC's old session - reconnecting.");
            }
            ownSessionNamedAt = now;
            return;
        }
        if (c != null) {
            c.onPilotAt(pilot);
            return;
        }
        synchronized (this) {
            if (spectator != null || !running) return;
            spectator = new SpectatorClient(socket, remoteIp, remotePort, key, spectatorDelayMs, pilot, this::playSpectated,
                    this::spectatorHelloFlags);
        }
        events.accept("Another PC (" + pilot.ip().getHostAddress() + ") flies: spectating, "
                + spectatorDelayMs + " ms behind. No sticks sent.");
    }

    /**
     * 1.0.71 (a reader of the link code, 2026-11-20): this link flew the phone and lost it moments ago - the pilot the
     * phone names may be this very PC at its old address. This PC's Tailscale address can change under a session (the
     * link follows it, S-LINK-2), and the phone then names the old one, which this PC no longer has as its own: before,
     * it turned spectator of itself for good, the drone without sticks. For RECENT_SESSION_MS after
     * the loss it keeps asking; the phone lets it in by its session ids once the old address is silent (pc.55,
     * SessionGate.pilotMoved). Another PC that really flies is watched once that time is up.
     */
    private boolean mayBeThisPcMoved(long now) {
        long lost = lostAt;
        return everReady && lost > 0 && now - lost <= RECENT_SESSION_MS;
    }

    /** A session of this PC closed this recently may still be the phone's idea of the pilot. */
    static final long RECENT_SESSION_MS = 10_000;
    /** Connect goes out this often while the phone names this PC's old session as the pilot (500 ms otherwise). */
    static final long OWN_SESSION_RETRY_MS = 250;
    private volatile long ownSessionNamedAt, ownSessionNamedLog;
    /** This PC's addresses, read from the interfaces when first needed (the Tailscale 100.x one among them). */
    private volatile java.util.Set<InetAddress> ownAddresses;
    /** The last session's local port and when it closed, process-wide: a new link may be asked about the old one. */
    private static volatile int lastClosedPort = -1;
    private static volatile long lastClosedAt;

    /**
     * The pilot the phone names is this PC: one of its own addresses, at this link's port or at a session's that
     * closed within RECENT_SESSION_MS. Another PC on the same machine's address at another port (a second DRAUPNE
     * Link, as the tests run) is a pilot like any other.
     */
    boolean isThisPc(Spectate.Address pilot) {
        boolean ownPort = pilot.port() == localPort
                || pilot.port() == lastClosedPort && MonoClock.ms() - lastClosedAt <= RECENT_SESSION_MS;
        return ownPort && ownAddresses().contains(pilot.ip());
    }

    private java.util.Set<InetAddress> ownAddresses() {
        java.util.Set<InetAddress> own = ownAddresses;
        if (own != null) return own;
        own = new java.util.HashSet<>();
        try {
            for (java.net.NetworkInterface nif : java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
                own.addAll(java.util.Collections.list(nif.getInetAddresses()));
            }
        } catch (IOException e) {
            log("Own addresses unknown: " + e); // then only another PC can be the pilot, as before
        }
        own.add(InetAddress.getLoopbackAddress());
        ownAddresses = own;
        return own;
    }

    /** A packet the pilot PC passed on, played at its time (spectator thread). */
    private void playSpectated(byte[] d) {
        if (d.length < 1) return;
        if (d[0] == UdpCommon.VideoFrame || d[0] == UdpCommon.KeyFrame || d[0] == VIDEO_PARITY || d[0] == VIDEO_PARITY_GROUP
                || d[0] == VIDEO_PARITY_RS) {
            deliverVideoFragment(d, d.length);
            return;
        }
        if (d[0] == UdpCommon.TelemetryData) telemetryPacketsReceived.incrementAndGet();
        lastReceivedAt = MonoClock.ms();
        if (d[0] == UdpCommon.AudioFrame) {
            onAudioFrame(d, d.length, false);
            return;
        }
        processData(d);
    }

    /**
     * Video fragments are unnumbered fire-and-forget packets, so the reliability buffer adds nothing for them but a
     * queue: its thread polls every ~1-2 ms. They go straight to the listener from the receive thread instead.
     * Layout (upstream Flight Udp.sendVideoFrame): [1|2][frameNum i16][offset i32][frameSize i32 if offset == 0][data].
     */
    private boolean handleVideoFragment(DatagramPacket packet) {
        byte[] d = packet.getData();
        int len = packet.getLength();
        if (len == FRAME_TIME_BYTES && d[0] == FRAME_TIME) {
            // 1.0.70: a frame's times, ahead of its fragments - to the video side with its arrival on the Pings' clock.
            // Never passed on to spectators (the times are this link's), and nothing while this PC only watches
            VideoListener v = videoListener;
            if (v != null && spectator == null) {
                lastFrameTimeAt = lastReceivedAt;
                v.onFrameTime((short) (((d[1] & 0xff) << 8) | (d[2] & 0xff)), ((d[3] & 0xff) << 8) | (d[4] & 0xff),
                        Bytes.readInt(d, 5) & 0xFFFFFFFFL, ((d[9] & 0xff) << 8) | (d[10] & 0xff), de.droiddrone.pc.video.GlassToGlass.clockMs());
            }
            return true;
        }
        if (len < 1 || (d[0] != UdpCommon.VideoFrame && d[0] != UdpCommon.KeyFrame && d[0] != VIDEO_PARITY && d[0] != VIDEO_PARITY_GROUP
                && d[0] != VIDEO_PARITY_RS)) return false;
        // shown whenever the stream's config is known: before 1.0.33 the fragments were thrown away while the link
        // counted as lost (2 s of silence), so a picture that was arriving again stayed black until the handshake
        if (!isConnected() && !videoConfigReceived) return true;
        lastVideoFragmentAt = MonoClock.ms();
        deliverVideoFragment(d, len);
        SpectatorHost h = host;
        if (h != null) h.forward(d, len); // after our own picture: a copy into a queue, nothing without spectators
        return true;
    }

    private void deliverVideoFragment(byte[] d, int len) {
        deliverVideo(videoListener, d, len);
    }

    /**
     * A video packet (fragment or parity) to a listener; the observation's links (1.0.48) read the phone's packets the
     * same way.
     */
    public static void deliverVideo(VideoListener listener, byte[] d, int len) {
        if (listener == null || len < 7) return;
        if (d[0] == VIDEO_PARITY) {
            if (len > 8) listener.onVideoParity(d[7] != 0, (short) (((d[1] & 0xff) << 8) | (d[2] & 0xff)), Bytes.readInt(d, 3), d, 8, len - 8);
            return;
        }
        if (d[0] == VIDEO_PARITY_GROUP) {
            if (len > 9) listener.onVideoParityGroup(d[7] != 0, (short) (((d[1] & 0xff) << 8) | (d[2] & 0xff)), Bytes.readInt(d, 3), d[8] & 0xff, d, 9, len - 9);
            return;
        }
        if (d[0] == VIDEO_PARITY_RS) { // 1.0.71: one that doesn't agree with itself is dropped (a rebuilt packet has no checksum)
            if (Fec.valid(d, len)) listener.onVideoParityRs(d, len);
            return;
        }
        short frameNum = (short) (((d[1] & 0xff) << 8) | (d[2] & 0xff));
        int offset = Bytes.readInt(d, 3);
        int frameSize = 0;
        int header = 7;
        if (offset == 0) {
            if (len < 11) return;
            frameSize = Bytes.readInt(d, 7);
            header = 11;
        }
        listener.onVideoFragment(d[0] == UdpCommon.KeyFrame, frameNum, offset, frameSize, d, header, len - header);
    }

    /**
     * The phone's audio frame, [13][raw AAC frame] (upstream Flight Udp.sendAudioFrame): to the listener, and to the
     * spectators (a copy into their queue). Not played until the stream's config has come: it can't be decoded.
     */
    private void onAudioFrame(byte[] d, int len, boolean forward) {
        if (len < 2) return;
        lastAudioFrameAt = MonoClock.ms();
        AudioConfig c = audioConfig;
        AudioListener l = audioListener;
        if (c != null && l != null) l.onAudioFrame(c, java.util.Arrays.copyOfRange(d, 1, len), MonoClock.ms());
        SpectatorHost h = host;
        if (forward && h != null) h.forward(d, len);
    }

    private void bufferRun() {
        while (running) {
            SavedPacket packet = null;
            try {
                do {
                    packet = receiverBuffer.getNextPacket();
                    if (packet != null) processData(packet.data);
                } while (packet != null);
                receiverBuffer.processTimer();
                Thread.sleep(1);
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                log("Receiver buffer error: " + e + ", packetName: " + (packet == null ? -1 : packet.packetName));
            }
        }
    }

    private void pingRun() {
        while (running) {
            try {
                // also while the phone isn't heard, once the link has been up: on a one-way outage (the phone's
                // uplink dead, its downlink fine) the pings keep the phone's session alive for the sticks
                if (isConnected() || everReady && !dormant && spectator == null) udpSender.sendPing(true);
                repeatKeyFrameRequest(); // 1.0.64: on this tick, never a wait on the thread that asked
                // 20 a second: the bitrate control watches the ping for queueing on the uplink, and the link log
                // sees stalls of 0.1 s and more (where Betaflight flags RXLOSS) as the age of the last pong
                Thread.sleep(50);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    /**
     * Same order as upstream MainActivity.startConnectionThread: connect, send config, then start the video stream
     * (if wanted) and ask for FC info. After a loss (1.0.33): Connect every CONNECT_FAST_MS, the Config the moment
     * the phone answers, the FC's state and the video config kept - the sticks never stopped (see sendRc).
     */
    private void sessionRun() {
        boolean wasConnected = false;
        long lastStartVideo = 0;
        long lastFcInfoRequest = 0;
        long lastModesRequest = 0;
        long lastConnect = 0;
        long lastConfig = 0;
        while (running) {
            try {
                Runnable hook = sessionTurnHook; // tests only: a failure at every turn (F-025)
                if (hook != null) hook.run();
                if (spectator != null) { // watching: the spectator thread does the talking, never a Connect again
                    Thread.sleep(250);
                    continue;
                }
                long now = MonoClock.ms();
                boolean connected = isConnected();
                if (wasConnected && !connected) {
                    log(phoneHearsNothing(now) ? "The device hears nothing from here (it still sends): reconnecting. Sticks still sent."
                            : "Link lost, reconnecting..." + (everReady ? " Sticks still sent." : ""));
                    lostAt = now;
                    configReceived = false;
                    // kept: the flight controller's state (for FC_STATE_KEEP_MS, see below) and the video config -
                    // the phone's stream usually never stopped, and asking for it again would rebuild its encoder
                }
                if (!wasConnected && connected) {
                    audioRequest.newSession(); // the audio request goes out at once
                    VideoListener v = videoListener;
                    if (v != null) v.onLinkSession(); // 1.0.70: the picture delay's figures start over (1.0.71: and the parity's choice)
                    profileRefreshes = PROFILE_REFRESHES;
                    fecSent = null; // 1.0.71: the phone forgot it with the new session
                    fecRepeats = 0;
                    rsAsked = false;
                }
                if (!wasConnected && connected && lostAt > 0) {
                    log("Link back after " + (now - lostAt) + " ms.");
                    tierPolicy.outage(now); // 1.0.64: a loss counts for AUTO as a stall does
                    refreshFc = fcInfo != null;
                    reconnectedAt = now;
                    videoCheckAt = videoListener != null && videoConfigReceived ? now + VIDEO_CHECK_MS : 0;
                }
                wasConnected = connected;
                if (connected && !watchOnly) roverHelloTick(now); // rover work: the hello, until the rover answers it
                if (connected) { // the next loss starts its Connects at once
                    connectRoundAt = 0;
                    connectRoundLen = 0;
                    trying = false;
                    // 1.0.71: the id is a session's now - the Connect after the next loss takes another. Here, not at
                    // the answer: a Connect this thread sends between the answer and seeing the link up keeps the id,
                    // and the phone drops it as the session's own (a new id there was a session more)
                    sessionIds.sessionUp();
                }
                if (!connected && lostAt > 0 && fcInfo != null && now - lostAt > FC_STATE_KEEP_MS) {
                    log("No link for " + FC_STATE_KEEP_MS / 1000 + " s: FC state is re-read on reconnect.");
                    fcInfo = null;
                    telemetry.forgetBoxIds(); // a restarted phone app has to read them again
                    telemetry.forgetBoxNames(); // and a different FC has its modes on other bits: read them again too
                }
                // F-112: a version mismatch is no stop - the handshake goes on at VERSION_RETRY_MS (was: a sleep until DISCONNECT)
                boolean mismatch = versionMismatch;
                if (!connected && (dormant || holdConnects)) {
                    Thread.sleep(250); // the phone sleeps on purpose: a Connect in its listening window would wake it
                } else if (!connected) {
                    boolean phoneHoldsOldSession = now - ownSessionNamedAt < RECENT_SESSION_MS;
                    long every = mismatch ? VERSION_RETRY_MS : phoneHoldsOldSession ? OWN_SESSION_RETRY_MS
                            : lostAt > 0 && now - lostAt < RECONNECT_FAST_MS || handOver && !everReady ? CONNECT_FAST_MS : CONNECT_MS;
                    long sinceRound = connectRoundAt == 0 ? Long.MAX_VALUE : now - connectRoundAt;
                    // F-001: the phone heard again after a try's id was kept for not being heard - the new id at once,
                    // not at the next turn of the pace
                    boolean heardAgain = !mismatch && trying && lastReceivedAt > lastConnect && sessionIds.renewDue(now, lastReceivedAt);
                    if ((now - lastConnect >= every || heardAgain) && !connectHeld(sinceRound, connectRoundLen)) {
                        if (sinceRound >= connectRoundLen) { // a new round begins (see SLOW_PATH_PING_MS)
                            long pong = lastPingTimestamp;
                            connectRoundAt = now;
                            connectRoundLen = connectRoundMs(pingMs, pong == 0 ? Long.MAX_VALUE : now - pong);
                        }
                        trying = true;
                        sendConnect();
                        lastConnect = now;
                    }
                    Thread.sleep(sessionTickMs());
                } else if (!configReceived) {
                    if (now - lastConfig >= (mismatch ? VERSION_RETRY_MS : CONFIG_RETRY_MS)) {
                        decideForcedTier(now); // ROBUST set: the first config already carries the small size
                        sendProfile(); // the phone keeps its profile across sessions (pc.26): told every time, normal too
                        sendConfig();
                        lastConfig = now;
                        // 1.0.64: and again once the config is taken (adjustResolution sends them). The profile is
                        // unnumbered and went once per config: lost while the config's resend got through, the phone
                        // kept the last session's flags (key frames twice, parity, H.264) under a PC on the normal picture
                        profileSends = Math.max(profileSends, PROFILE_REPEATS);
                        nextProfileSend = now + PROFILE_REPEAT_MS;
                    }
                    Thread.sleep(sessionTickMs());
                } else {
                    boolean refreshUnanswered = fcRefreshAskedAt > 0 && now - fcRefreshAskedAt >= FC_REFRESH_RETRY_MS;
                    if (refreshFc || refreshUnanswered) { // the same FC, most likely: its state was kept, and is asked for once more
                        refreshFc = false;
                        fcRefreshAskedAt = now;
                        sendRequest(UdpCommon.FcInfo);
                        sendRequest(UdpCommon.BoxNames);
                        lastFcInfoRequest = lastModesRequest = now;
                    }
                    if (videoListener != null) {
                        if (videoCheckAt > 0 && now >= videoCheckAt) {
                            videoCheckAt = 0;
                            if (lastVideoFragmentAt < reconnectedAt) {
                                log("No video since link came back: requesting stream.");
                                videoConfigReceived = false;
                            }
                        }
                        boolean telemetryFlows = now - lastTelemetryAt < 1000;
                        // the phone's own watchdog is reopening its camera (1.5-2.6 s): a StartVideo now would only
                        // restart that open, so this one waits for it
                        FcTelemetry.PhoneState ps = telemetry.getPhoneState();
                        boolean phoneRestarting = ps != null && now - ps.receivedAt() < 1000 && ps.videoRestarting();
                        boolean videoDead = videoConfigReceived && telemetryFlows && now - lastVideoFragmentAt > VIDEO_DEAD_MS
                                && now >= videoQuietUntil && !phoneRestarting;
                        if (!videoConfigReceived && now - lastStartVideo >= START_VIDEO_RETRY_MS) {
                            sendStartVideo();
                            lastStartVideo = now;
                        } else if (videoDead && now - lastStartVideo >= START_VIDEO_RETRY_MS) {
                            log("Telemetry but no video for " + (now - lastVideoFragmentAt) + " ms: requesting stream.");
                            sendStartVideo();
                            lastStartVideo = now;
                        }
                    }
                    adjustResolution(now);
                    sendAudioRequest(now);
                    sendDetectionIfDue(now);
                    if (fcInfo == null && now - lastFcInfoRequest >= 1000) {
                        sendRequest(UdpCommon.FcInfo);
                        lastFcInfoRequest = now;
                    } else if (fcInfo != null && !telemetry.hasBoxNames() && now - lastModesRequest >= BOX_NAMES_RETRY_MS) {
                        sendRequest(UdpCommon.BoxNames); // names of the flight modes, to read MSP_STATUS mode flags
                        lastModesRequest = now;
                    } else if (fcInfo != null && !telemetry.hasBoxIds() && now - lastModesRequest >= 2000) {
                        // the Flight app finds ARM by the mode IDs and only reads them when asked (the original Control
                        // app asks): without them it never sees the drone armed, so its fly time, travelled distance
                        // and camera switch recording stay off. Once per connection, a few small MSP requests.
                        sendRequest(UdpCommon.BoxIds);
                        lastModesRequest = now;
                    }
                    Thread.sleep(100);
                }
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                // F-025: an error that comes back at every turn (a setting that was no number threw before the turn's
                // own wait) is said once in 5 s, and the turn waits as any other does - it filled the log at 6 MB a second
                String what = String.valueOf(e);
                long at = MonoClock.ms();
                if (!what.equals(sessionErrorSaid) || at - sessionErrorSaidAt >= 5000) {
                    sessionErrorSaid = what;
                    sessionErrorSaidAt = at;
                    log("Session thread error: " + e);
                }
                try {
                    Thread.sleep(SESSION_TICK_MS);
                } catch (InterruptedException interrupted) {
                    return;
                }
            }
        }
    }

    private String sessionErrorSaid;
    private long sessionErrorSaidAt;
    /** Tests only (never set by the app): run at the start of every turn of the session thread. */
    volatile Runnable sessionTurnHook;

    /**
     * 1.0.64: Connects on a slow path. The phone takes the Connects of one second as one session
     * (SessionGate.SAME_SESSION_MS) and starts a new one on any after it; this side starts its numbering over at each
     * answer. With a round trip over a second the Connects kept going out (every 150 ms) until the first answer was
     * back, the late ones each made a session more, and the handshake started over with every one. So where the last
     * ping was over SLOW_PATH_PING_MS, the Connects go in a round: as ever for CONNECT_BURST_MS, then none until the
     * answer has had its time - 1.5 round trips, SLOW_PATH_WAIT_MAX_MS at most. A fast path gets them as before.
     * <p>
     * And never past PHONE_SESSION_MS after that last pong: that long the phone keeps its session by itself and takes
     * the sticks without a Connect, so the wait keeps no sticks from a drone. Once it may have let go, every Connect
     * goes at full pace (in practice the round is the first one after a loss, which is seen 2 s after the last packet).
     */
    static final int SLOW_PATH_PING_MS = 700;
    static final long CONNECT_BURST_MS = 600;
    static final long SLOW_PATH_WAIT_MAX_MS = 2000;
    /** The phone's session timeout (ReceiverBuffer's disconnectTimeMs): without a packet from here it lets go then. */
    static final long PHONE_SESSION_MS = 4000;
    /** When the Connects' current round began (session thread; 0 = none since the link was last up), and how long it lasts (0: no wait). */
    private long connectRoundAt;
    private long connectRoundLen;

    /**
     * How long a round of Connects beginning now lasts, the last ping pingMs and its pong pongAgeMs old: 0 on a path
     * not known slow (no wait between Connects).
     */
    static long connectRoundMs(int pingMs, long pongAgeMs) {
        if (pingMs <= SLOW_PATH_PING_MS) return 0;
        return Math.max(0, Math.min(Math.min(SLOW_PATH_WAIT_MAX_MS, pingMs * 3L / 2), PHONE_SESSION_MS - pongAgeMs));
    }

    /** No Connect now: the round's burst is over and its answer may still be on the way. */
    static boolean connectHeld(long sinceRoundMs, long roundMs) {
        return sinceRoundMs >= CONNECT_BURST_MS && sinceRoundMs < roundMs;
    }

    /** The Connect, sent on this thread (upstream's sendConnect starts a thread per call). */
    private void sendConnect() throws IOException {
        byte[] connect = buildConnectPacket(MonoClock.ms(), connectRoundLen);
        ReceiverBuffer rb = receiverBuffer;
        if (rb != null) rb.awaitAnswer(); // F-057: the phone's new session may come without its answer
        udpSender.sendPacket(connect);
    }

    /**
     * F-057 (receive thread): the receive buffer took the phone's new session from its first packets - the session
     * this side's Connect began, its answer lost on the way back (a one-way cut of 2 - 4 s). Counted as the answer
     * to the try in hand: a late copy of the real answer then starts nothing ({@link #answerOfAnOlderTry}).
     */
    private void onSessionWithoutAnswer() {
        olderAnswers = 0;
        answeredId = sessionIds.current();
        connectAnsweredAt = lastReceivedAt;
        sessionStarts.incrementAndGet();
        log("Connect: the device's new session came without its answer - taken as the answer.");
    }

    /**
     * 1.0.71, the session id: the Connect, upstream's [8][num i16 = -1][client type u8 = 1][key UTF][version i16],
     * goes on with [sessionId u32][byId u8 = 0]. Every released phone app takes the key by its own length and reads
     * nothing behind it, and its answer - the Connect sent back - brings the tail home as it went.
     * <p>
     * Why: the phone told the Connects of one try from a new session by the clock (SessionGate.SAME_SESSION_MS: a
     * second), and this side starts its numbering over at each answer. On a slow or reordering path the late Connects
     * of a try each made a session more, and the handshake started over with every answer (the reconnect storm).
     * With the id (phone app pc.53) the Connects of one try are one session however late they come, and a new id - a
     * try unanswered for a second (or the slow path's round), and every try after a session that was up - is a new
     * session at once (SessionGate.Ids). The phone says in its answer that it judged by the id (byId = 1): then an
     * older try's answer, come late, starts nothing here ({@link #answerOfAnOlderTry}). An answer without the mark -
     * an older phone app, upstream's relay - is taken whatever it carries, as before 1.0.71.
     * @param roundMs the slow path's round the Connect belongs to (connectRoundLen; 0: none)
     */
    byte[] buildConnectPacket(long now, long roundMs) throws IOException {
        UdpPacketData packetData = new UdpPacketData(UdpCommon.Connect, -1);
        packetData.daos.writeByte(1);
        packetData.daos.writeUTF(key);
        packetData.daos.writeShort(SettingsCommon.versionCompatibleCode);
        packetData.daos.writeInt((int) sessionIds.next(now, roundMs, lastReceivedAt)); // F-001: a new id a second only if the phone is heard
        packetData.daos.writeByte(0);
        return packetData.getData();
    }

    /** One id for the Connects of a try, a new one for the next try: counted up from a seed that is another at every start of the app. */
    private final SessionGate.Ids sessionIds = new SessionGate.Ids(new java.security.SecureRandom().nextInt());
    /** Answers of older tries in a row while trying (receive thread), and how many of them start nothing. */
    private int olderAnswers;
    static final int OLDER_ANSWERS_DROPPED = 2;
    /** The id of the answer that last started this side's session (receive thread); NO_ID: none yet, or an answer without the phone's mark. */
    private long answeredId = SessionGate.NO_ID;
    /** The session thread is sending Connects - a try is in hand, its answer on the way - until it sees the link up. */
    private volatile boolean trying;
    private final AtomicLong sessionStarts = new AtomicLong();

    /**
     * The phone's answer to a Connect (receive thread): true if it is to start nothing. Only for a phone that told
     * the session by the id (its mark): such a phone starts a session once for an id and never for an older try's
     * (SessionGate), so every answer says which session it began, and its sessions follow this side's tries in order.
     * <ul>
     * <li>While this side is trying, the answer to an older try starts nothing: that try was given up as unanswered,
     * the newest try's Connects are on their way or there, and the phone answers them from a session of their own.
     * Taken, this side would start in a session the phone is leaving and start over a moment later - the storm. The
     * ids are kept longer from here on (Ids.olderAnswer), so the newest try's answer finds its id still in use. Not
     * for ever: the third such answer in a row is taken as before 1.0.71 - a way so slow that every answer comes
     * late must not keep the link down.</li>
     * <li>With the link up (no Connects going out), an answer starts this side over only if its session is newer
     * than the one this side is in: the phone has gone on, and no other answer may come to say so. One this side
     * has had, or an older one still (a copy on the network, a try's late answer), starts nothing.</li>
     * <li>2026-11-24: and only an answer to one of this side's own recent tries - its id one of the last this side
     * gave out (SessionGate.Ids keeps eight). Any other id answers no Connect of this PC's (one of an earlier run
     * of the app, say): it starts nothing and changes nothing here.</li>
     * </ul>
     */
    private boolean answerOfAnOlderTry(byte[] d, int len, long now) {
        long id = SessionGate.sessionId(d, len);
        if (id == SessionGate.NO_ID || !SessionGate.answeredById(d, len)) { // an older phone app, upstream's relay: as ever
            olderAnswers = 0;
            answeredId = SessionGate.NO_ID;
            return false;
        }
        if (!sessionIds.givenLately(id)) return true; // no try of this side's: nothing counted from it
        // the session this side is in, or an older one still (a copy on the network, an older try's answer after it)
        if (answeredId != SessionGate.NO_ID && (int) (id - answeredId) <= 0) return true;
        if (trying && id != sessionIds.current()) {
            long took = sessionIds.olderAnswer(id, now);
            if (++olderAnswers <= OLDER_ANSWERS_DROPPED) {
                log("Connect: the answer to an older try came" + (took < 0 ? "" : ", " + took + " ms after its Connect") + " - waiting for this try's.");
                return true;
            }
            log("Connect: the third late answer in a row - taken (a very slow way to the device).");
        }
        olderAnswers = 0;
        answeredId = id;
        return false;
    }

    /**
     * A Connect the receive buffer takes as the phone's answer: [8][num i16, -1 or more][client type 0-2][key UTF, this
     * link's] - as ReceiverBuffer.addPacket reads it (this side's buffer has the one key for both kinds of client).
     */
    private boolean answerTakenByTheBuffer(byte[] d, int len) {
        if (len < 6 || (short) (((d[1] & 0xff) << 8) | (d[2] & 0xff)) < -1 || d[3] < 0 || d[3] > 2) return false;
        int n = ((d[4] & 0xff) << 8) | (d[5] & 0xff);
        return n > 0 && 6 + n <= len && key != null && key.equals(new String(d, 6, n, java.nio.charset.StandardCharsets.UTF_8));
    }

    /** How often the phone's answer to a Connect started this side's session (over) since start(): one a (re)connect when all is well. */
    public long getSessionStarts() {
        return sessionStarts.get();
    }

    private void processData(byte[] data) {
        DataReader buffer = new DataReader(data, true);
        byte packetName = buffer.readByte();
        if (UdpCommon.isPacketNumbered(packetName)) buffer.readShort();
        switch (packetName) {
            case UdpCommon.Pong -> {
                boolean toEndPoint = buffer.readBoolean();
                long time = buffer.readLong();
                if (toEndPoint) {
                    long clock = UdpSender.pingClockMs();
                    pingMs = (int) (clock - time); // 1.0.49: UdpSender's monotonic stamp, not the wall clock
                    lastPingTimestamp = MonoClock.ms();
                    maxPingMs.accumulateAndGet(pingMs, Math::max);
                    VideoListener v = videoListener;
                    if (v != null && spectator == null) v.onRoundTrip(pingMs, clock); // 1.0.70: the picture delay's "link at its best"
                }
            }
            case de.droiddrone.common.MavTunnel.PACKET -> { // fleet: the FC's answers through the phone's tunnel
                if (!tunnelListeners.isEmpty() && spectator == null) {
                    byte[] frames = new byte[buffer.getRemaining()];
                    buffer.read(frames, 0, frames.length);
                    for (java.util.function.Consumer<byte[]> t : tunnelListeners) t.accept(frames);
                }
            }
            case UdpCommon.ConfigReceived -> {
                if (!configReceived) readyAt = MonoClock.ms();
                configReceived = true;
                everReady = true;
                versionMismatch = false; // F-112: the phone took this version's Config
            }
            case UdpCommon.VersionMismatch -> {
                // F-112: the phone's answer to a Config it can't take - it counts while this session's Config is not
                // taken yet; with the link up it changes nothing
                if (configReceived) {
                    long now = MonoClock.ms();
                    if (now - versionAnswerSaidAt >= 5000) {
                        versionAnswerSaidAt = now;
                        log("Link: a version answer from the device while the link is up - nothing changed.");
                    }
                    return;
                }
                versionMismatch = true;
            }
            case de.droiddrone.rover.RoverWire.ROVER_STATE -> onRoverState(data); // rover work: the rover's own parts
            case UdpCommon.FcInfo -> {
                fcRefreshAskedAt = 0;
                fcInfo = new FcInfo(buffer.readByte(), buffer.readByte(), buffer.readByte(),
                        buffer.readByte(), buffer.readByte(), buffer.readByte(), buffer.readByte(), buffer.readByte());
                SpectatorHost h = host;
                if (h != null) {
                    h.rememberFcInfo(data);
                    h.forward(data, data.length);
                }
            }
            case UdpCommon.TelemetryData -> {
                if (spectator == null) telemetryPacketsReceived.incrementAndGet(); // a spectator counts on play
                long now = System.nanoTime();
                if (lastTelemetryNs != 0) maxTelemetryGapNs.accumulateAndGet(now - lastTelemetryNs, Math::max);
                lastTelemetryNs = now;
                lastTelemetryAt = MonoClock.ms();
                boolean hadNames = telemetry.hasBoxNames();
                boolean hadIds = telemetry.hasBoxIds();
                telemetry.parse(buffer, fcInfo);
                SpectatorHost h = host;
                if (h != null) {
                    if (!hadNames && telemetry.hasBoxNames()) h.rememberBoxNames(data);
                    if (!hadIds && telemetry.hasBoxIds()) h.rememberBoxIds(data);
                    h.forward(data, data.length);
                }
            }
            case UdpCommon.VideoInitialFrame -> {
                int width = buffer.readShort();
                int height = buffer.readShort();
                boolean hevc = buffer.readBoolean();
                boolean front = buffer.readBoolean();
                videoWidth = width;
                byte[] codecConfig = new byte[buffer.getRemaining()];
                buffer.read(codecConfig, 0, codecConfig.length);
                videoConfigReceived = true;
                VideoListener listener = videoListener;
                if (listener != null) listener.onVideoConfig(width, height, hevc, front, codecConfig);
                SpectatorHost h = host;
                if (h != null) {
                    h.rememberVideoConfig(data);
                    h.forward(data, data.length);
                }
            }
            case UdpCommon.AudioInitialFrame -> {
                AudioConfig c = AudioConfig.parse(data, 3, data.length - 3);
                if (c == null) return;
                if (!c.sameAs(audioConfig)) log("Live audio: AAC " + c.sampleRate() + " Hz, " + (c.channels() == 1 ? "mono" : c.channels() + " channels"));
                audioConfig = c;
                AudioListener l = audioListener;
                if (l != null) l.onAudioConfig(c);
                SpectatorHost h = host;
                if (h != null) {
                    h.rememberAudioConfig(data);
                    h.forward(data, data.length);
                }
            }
            default -> {
                // the phone's OSD packets are not used: this PC draws its OSD from the telemetry
            }
        }
    }

    /**
     * The live audio's request to the phone (AUDIO, PcAudio; phone app pc.34 on): on unless muted for 10 s
     * (AudioRequest), at every change and every second. Unnumbered and straight out, like the video profile: the next
     * one follows within a second. Not to an older phone app, which would drop it anyway.
     */
    private void sendAudioRequest(long now) {
        if (spectator != null || telemetry.getPhonePcBuild() < AUDIO_MIN_PC_BUILD) return;
        boolean missingConfig = audioConfig == null && lastAudioFrameAt != 0 && now - lastAudioFrameAt < 1000;
        byte[] p = audioRequest.due(now, missingConfig);
        if (p == null) return;
        try {
            socket.send(new DatagramPacket(p, p.length, remoteIp, remotePort));
        } catch (IOException e) {
            // sent again within a second
        }
    }

    /**
     * MUTE (1.0.45): the caller silences this PC's speakers at once (LiveAudio); the phone is asked to stop sending
     * after AudioRequest.STOP_AFTER_MUTED_MS muted, and to start again at the unmute.
     */
    public void setAudioMuted(boolean muted) {
        audioRequest.setMuted(muted, MonoClock.ms());
    }

    /** The live audio now (see AudioState). */
    public AudioState audioState() {
        long now = MonoClock.ms();
        boolean flowing = lastAudioFrameAt != 0 && now - lastAudioFrameAt < 1000;
        if (spectator != null) return flowing ? AudioState.ON : AudioState.NONE;
        if (getState() != State.READY) return AudioState.NONE;
        int build = telemetry.getPhonePcBuild();
        if (build < 0) return AudioState.WAITING;
        if (build < AUDIO_MIN_PC_BUILD) return AudioState.OLD_PHONE;
        if (!audioRequest.streamWanted(now)) return AudioState.STOPPED;
        if (flowing) return AudioState.ON;
        FcTelemetry.PhoneState ps = telemetry.getPhoneState();
        if (ps != null && now - ps.receivedAt() < 1000) {
            if (ps.audioHeld()) return AudioState.HELD;
            if (ps.audioFailed()) return AudioState.FAILED;
        }
        return AudioState.WAITING;
    }

    private void sendRequest(byte packetName) throws IOException {
        udpSender.sendPacket(new UdpPacketData(packetName).getData());
    }

    private void sendStartVideo() throws IOException {
        UdpPacketData packetData = new UdpPacketData(UdpCommon.StartVideo);
        packetData.daos.writeBoolean(wantHevc());
        udpSender.sendPacket(packetData.getData());
    }

    /** H.265 as set, but H.264 in bad coverage mode and under (see PROFILE_AVC). */
    private boolean wantHevc() {
        return videoHevc && !isRobust();
    }

    /**
     * Asks the phone for the stream's config again (GetVideoConfig; it answers from its cache, nothing restarts):
     * a stream (re)started but its VideoInitialFrame never came, or frames don't decode under the config in hand.
     * At most once a second; not while watching.
     */
    public void requestVideoConfig() {
        long now = MonoClock.ms();
        if (!running || spectator != null || !isConnected() || now - lastVideoConfigRequest < 1000) return;
        lastVideoConfigRequest = now;
        try {
            sendRequest(UdpCommon.GetVideoConfig);
        } catch (IOException e) {
            // asked again with the next frame that needs it
        }
    }

    /**
     * Tailscale's way to the phone, from the main window's checks ("direct", "relay fra", ...): over a relay the
     * sticks ride TCP (one lost segment holds every frame behind it), so AUTO holds bad coverage mode there.
     */
    public void setLinkPath(String path) {
        relayed = path != null && path.startsWith("relay");
    }

    /** The way to the phone goes over a Tailscale relay now (RELAY on the OSD). */
    public boolean isRelayed() {
        return relayed;
    }

    /**
     * The phone's power mode (phone app pc.21 on; older apps drop the packet): [0x6E][mode u8][checkIntervalMin u8].
     * Mode 0 = normal, 1 = STANDBY (no video, GPS and telemetry slowed, screen dimmed; the link stays), 2 = DEEP
     * SLEEP (the phone drops the link, sleeps, and listens for this PC's Connect for 20 s every checkIntervalMin
     * minutes). The phone answers with its PHONE_POWER record; the caller repeats this until it does. checkIntervalMin
     * SleepCheck.ALWAYS (1.0.50, CHECK EVERY "0 min") is a window that never closes; it goes only to pc.39 on - an older
     * app is sent 1 min instead (sendPowerMode and sendOverwatch see to it).
     */
    public static final byte POWER_MODE = PacketIds.POWER_MODE;
    public static final int POWER_NORMAL = 0, POWER_STANDBY = 1, POWER_DEEP_SLEEP = 2;
    /**
     * 1.0.47 (phone app pc.36 on): OVERWATCH SLEEP - deep sleep with the camera and the motion detection on; a
     * detection calls this PC (OverwatchHub). The request carries more: OverwatchProtocol.request.
     */
    public static final int POWER_OVERWATCH = de.droiddrone.common.OverwatchProtocol.MODE;

    /**
     * A remote update of the phone app (phone app pc.32 on; an older one drops it): [0x77][version UTF][APK url UTF]
     * [its SHA-256 UTF], unnumbered; the caller repeats it until the phone's PHONE_UPDATE record answers. The phone
     * takes it only for a newer version and with the flight controller known to be disarmed.
     */
    public static final byte REMOTE_UPDATE = PacketIds.REMOTE_UPDATE;

    public void sendRemoteUpdate(String version, String url, String sha256) {
        if (!running || !isConnected() || spectator != null) return;
        try {
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            java.io.DataOutputStream out = new java.io.DataOutputStream(bytes);
            out.writeByte(REMOTE_UPDATE);
            out.writeUTF(version);
            out.writeUTF(url);
            out.writeUTF(sha256);
            udpSender.sendPacket(bytes.toByteArray());
        } catch (IOException e) {
            log("sendRemoteUpdate error: " + e);
        }
    }

    public void sendPowerMode(int mode, int checkIntervalMin) {
        if (!running || !isConnected() || spectator != null) return;
        udpSender.sendPacket(new byte[]{POWER_MODE, (byte) mode, (byte) intervalForPhone(checkIntervalMin)});
    }

    /** The check interval as this phone app can take it: SleepCheck.ALWAYS only to pc.39 on (an older one would read 255 min). */
    int intervalForPhone(int checkIntervalMin) {
        return de.droiddrone.common.SleepCheck.forPhone(checkIntervalMin, telemetry.getPhonePcBuild());
    }

    /**
     * OVERWATCH (1.0.47): [0x6E][3][checkIntervalMin u8][sensitivity u8][flags u8][token u32] - only to a phone of
     * pc.36 or newer (an older one says "no such mode" and stays as it is).
     */
    public void sendOverwatch(int checkIntervalMin, int sensitivity, int flags, int token) {
        if (!running || !isConnected() || spectator != null) return;
        udpSender.sendPacket(de.droiddrone.common.OverwatchProtocol.request(POWER_MODE, intervalForPhone(checkIntervalMin), sensitivity, flags, token,
                detectionAreas));
    }

    /**
     * Dormant: the phone is in deep sleep and must not be woken - no Connect goes out while the link is down. WAKE
     * clears it, and the Connects resume at once (the phone takes one in its next listening window).
     */
    private volatile boolean dormant;

    public void setDormant(boolean dormant) {
        setDormant(dormant, false);
    }

    /** As above; overwatch: the phone overwatches (F-200, 2026-11-26: it was logged "Phone in DEEP SLEEP" all the same). */
    public void setDormant(boolean dormant, boolean overwatch) {
        this.dormant = dormant;
        if (dormant) log(dormantLine(overwatch, isGroundVehicle())); // round 11: a rover's own words
    }

    /** The log's line for a phone gone quiet (dormant). */
    static String dormantLine(boolean overwatch) {
        return "Drone in " + (overwatch ? "OVERWATCH" : "DEEP SLEEP") + ": quiet until it is woken.";
    }

    /** Round 11 (O1): a rover's link ends when its watch starts - it never sleeps. */
    static String dormantLine(boolean overwatch, boolean rover) {
        return rover && overwatch ? "Rover in OVERWATCH: the link ends; it watches on its own." : dormantLine(overwatch);
    }

    /**
     * 1.0.64 (the pilot: "for deep sleep and overwatch phones no command from the PC's need to be faster than the check
     * every interval"): PILOT UAV on a phone that checks in every few minutes sent a Connect every 0.5 s until its
     * window - each one woke its radio for nothing. Held, the Connects wait for the expected check-in (the window sets
     * it each refresh); its hello is answered "wake" all the same.
     */
    private volatile boolean holdConnects;

    public void setHoldConnects(boolean hold) {
        holdConnects = hold;
    }

    public boolean isDormant() {
        return dormant;
    }

    /** After STANDBY: the phone stopped its stream, so StartVideo goes out again as if the stream never started. */
    public void restartVideo() {
        videoConfigReceived = false;
    }

    /**
     * The sleeping phone's "still here" from each check window (phone app pc.22 on): [0x6F][battery % u8, 255 =
     * unknown][charging u8][nextCheckMin u8][mV u16]. This PC answers [0x70][wake u8] at once: 0 while dormant (the
     * phone closes its window and sleeps on, saving the 20 s of listening), 1 after WAKE (it wakes fully).
     */
    public static final byte SLEEP_HELLO = PacketIds.SLEEP_HELLO, SLEEP_ANSWER = PacketIds.SLEEP_ANSWER;

    /**
     * owFlags (pc.36 on; 0 before): OverwatchProtocol.HELLO_OVERWATCH - it overwatches, HELLO_EVENT - an event runs;
     * floorReason: why it left overwatch for deep sleep by itself (PowerFloor.REASON_*, 0 none).
     */
    public record SleepHello(int batteryPercent, boolean charging, int nextCheckMin, int milliVolts, long receivedAt,
                             int owFlags, int floorReason, de.droiddrone.common.FleetProtocol.Status status) {
        public SleepHello(int batteryPercent, boolean charging, int nextCheckMin, int milliVolts, long receivedAt) {
            this(batteryPercent, charging, nextCheckMin, milliVolts, receivedAt, 0, 0, null);
        }

        public boolean overwatch() {
            return (owFlags & de.droiddrone.common.OverwatchProtocol.HELLO_OVERWATCH) != 0;
        }

        /** pc.47: an overwatching phone that says its motion detection gets no pictures (an older one says nothing). */
        public boolean watchesBlind() {
            int f = owFlags;
            return (f & de.droiddrone.common.OverwatchProtocol.HELLO_OVERWATCH) != 0 && (f & de.droiddrone.common.OverwatchProtocol.HELLO_PICTURES) != 0
                    && (f & de.droiddrone.common.OverwatchProtocol.HELLO_ANALYSING) == 0;
        }

        /**
         * The hello's bytes: [0x6F][battery][charging][nextCheckMin][mV u16], then (pc.36) [owFlags][floorReason], then
         * (pc.40) the fleet status block (FleetProtocol.Status; null without it).
         */
        public static SleepHello read(byte[] d, int len, long receivedAt) {
            int pct = d[1] & 0xff;
            return new SleepHello(pct == 255 ? -1 : pct, d[2] != 0, d[3] & 0xff, ((d[4] & 0xff) << 8) | (d[5] & 0xff), receivedAt,
                    len >= 7 ? d[6] & 0xff : 0, len >= 8 ? d[7] & 0xff : 0, de.droiddrone.common.FleetProtocol.Status.read(d, 8, len));
        }
    }

    private volatile SleepHello sleepHello;

    /** The latest "still here" from the sleeping phone, or null. */
    public SleepHello getSleepHello() {
        return sleepHello;
    }

    private void onSleepHello(byte[] d, int len) {
        if (len < 6) return;
        sleepHello = SleepHello.read(d, len, MonoClock.ms());
        // 1.0.64 / phone pc.50: this link's own phone's sleep notice (in its countdown) goes where every other's does
        if (len >= 7 && (d[6] & de.droiddrone.common.OverwatchProtocol.HELLO_NOTICE) != 0 && remoteIp != null) {
            java.util.function.BiFunction<String, byte[], Boolean> h = foreignSleepHandler;
            if (h != null) h.apply(remoteIp.getHostAddress(), java.util.Arrays.copyOf(d, len));
        }
        java.util.function.BiFunction<String, byte[], byte[]> f = fleetHello;
        byte[] mode = f == null || remoteIp == null ? null : f.apply(remoteIp.getHostAddress(), java.util.Arrays.copyOf(d, len));
        if (mode != null) udpSender.sendPacket(mode); // a fleet mode queued for this dormant phone: ahead of the answer
        // 2026-11-25: its camera picture, when this PC hasn't that one - asked for ahead of the answer too
        SnapshotStore.Reply picture = snapshotAsk(remoteIp, java.util.Arrays.copyOf(d, len));
        if (picture.get() != null) udpSender.sendPacket(picture.get());
        boolean wake = !dormant;
        if (sleepAnswerDue(mode != null || picture.holdSleepOn(), wake)) udpSender.sendPacket(new byte[]{SLEEP_ANSWER, (byte) (wake ? 1 : 0)});
    }

    /**
     * 1.0.64: no "sleep on" for a hello that got a fleet mode. The answer closes the phone's window at once: with the
     * mode packet lost and the answer through, the mode waited a whole check interval more. Unanswered, the phone's
     * next hellos of the same window (1.5 s apart) get the mode again, and "sleep on" once it shows the mode taken.
     * "Wake" goes as ever. 2026-11-25: the same for a hello whose camera picture this PC asked for (SnapshotStore):
     * the window stays open for its pieces, and the hello after them gets the "sleep on".
     */
    static boolean sleepAnswerDue(boolean modeSent, boolean wake) {
        return wake || !modeSent;
    }

    /** Asks the phone's encoder for a lower or higher bitrate (upstream steps through a fixed list of rates). */
    public void sendChangeBitRate(boolean increase) {
        if (!running || !isConnected() || spectator != null) return;
        try {
            UdpPacketData packetData = new UdpPacketData(UdpCommon.ChangeBitRate);
            packetData.daos.writeBoolean(increase);
            udpSender.sendPacket(packetData.getData());
        } catch (IOException e) {
            log("sendChangeBitRate error: " + e);
        }
    }

    /**
     * Sets the phone's bitrate step outright (SET_BITRATE, phone app pc.26 on): straight to the floor when the uplink
     * queue fills, instead of one step a second. An older phone app gets one relative step towards it.
     * @param from the step the PC counts the phone on now
     */
    public void sendBitrateStep(int step, int from) {
        if (!running || !isConnected() || spectator != null || step == from) return;
        if (telemetry.getPhonePcBuild() < PC26_BUILD) {
            sendChangeBitRate(step > from);
            return;
        }
        try {
            socket.send(new DatagramPacket(new byte[]{SET_BITRATE, (byte) step}, 2, remoteIp, remotePort));
        } catch (IOException e) {
            log("sendBitrateStep error: " + e);
        }
    }

    /** What the flight controller reports (armed state, modes, arming blockers, battery). */
    public FcTelemetry getTelemetry() {
        return telemetry;
    }

    public boolean isVideoConfigReceived() {
        return videoConfigReceived;
    }

    /** Field-for-field the same packet as upstream Control Udp.sendConfig, filled from draupne-link.properties. */
    byte[] buildConfigPacket() throws IOException {
        UdpPacketData packetData = new UdpPacketData(UdpCommon.Config);
        packetData.daos.writeShort(SettingsCommon.versionCompatibleCode);
        // cameras: only the first one is used for now
        for (int i = 0; i < SettingsCommon.maxCamerasCount; i++) {
            if (i > 0) packetData.daos.writeBoolean(false);
            packetData.daos.writeUTF(i == 0 ? config.getCameraId() : SettingsCommon.cameraId[i]);
            packetData.daos.writeShort(cameraWidth());
            packetData.daos.writeShort(cameraHeight());
            packetData.daos.writeShort(cameraFps()); // min = max: steady
            packetData.daos.writeShort(cameraFps());
            packetData.daos.writeBoolean(SettingsCommon.useUsbCamera);
            packetData.daos.writeByte(SettingsCommon.usbCameraFrameFormat);
            packetData.daos.writeBoolean(SettingsCommon.usbCameraReset);
        }
        // video
        packetData.daos.writeByte(bitrateLimitMbps()); // the tier's: the phone allows no step over it
        packetData.daos.writeBoolean(SettingsCommon.useExtraEncoder);
        packetData.daos.writeByte(SettingsCommon.videoRecorderCodec);
        packetData.daos.writeByte(SettingsCommon.recordedVideoBitrate / 1000000);
        // audio
        packetData.daos.writeBoolean(SettingsCommon.sendAudioStream);
        packetData.daos.writeShort(SettingsCommon.audioStreamBitrate / 1000);
        packetData.daos.writeBoolean(SettingsCommon.recordAudio);
        packetData.daos.writeShort(SettingsCommon.recordedAudioBitrate / 1000);
        // fc
        packetData.daos.writeByte(config.getTelemetryRate());
        packetData.daos.writeByte(ANNOUNCED_RC_RATE);
        packetData.daos.writeInt(config.getSerialBaudRate());
        packetData.daos.writeByte(SettingsCommon.usbSerialPortIndex);
        packetData.daos.writeBoolean(SettingsCommon.useNativeSerialPort);
        packetData.daos.writeUTF(SettingsCommon.nativeSerialPort);
        // fleet AP-1: AUTO - the phone takes MAVLink for a board that calls itself ArduPilot / PX4 on USB, or that sends
        // a MAVLink heartbeat while MSP gets no answer (MavlinkSniff); Betaflight and INAV boards answer MSP as before.
        // The phone applies a change of it only with its FC known disarmed (F-070a)
        packetData.daos.writeByte(FcCommon.FC_PROTOCOL_AUTO);
        packetData.daos.writeByte(SettingsCommon.mavlinkTargetSysId);
        packetData.daos.writeByte(SettingsCommon.mavlinkGcsSysId);
        packetData.daos.writeByte(SettingsCommon.MavlinkUdpBridge.disabled);
        packetData.daos.writeUTF(SettingsCommon.mavlinkUdpBridgeIp);
        packetData.daos.writeShort(SettingsCommon.mavlinkUdpBridgePort);
        return packetData.getData();
    }

    /** The camera width asked for: the sharp tier's, as set, the bad coverage size, or the survival tier's. */
    int cameraWidth() {
        return switch (getTier()) {
            case SHARP -> config.getSharpWidth();
            case NORMAL -> config.getCameraWidth();
            case ROBUST -> Math.min(ROBUST_WIDTH, config.getCameraWidth() * 3 / 4) / 2 * 2;
            case SURVIVAL -> Math.min(SURVIVAL_WIDTH, config.getCameraWidth() / 2) / 2 * 2;
        };
    }

    int cameraHeight() {
        return switch (getTier()) {
            case SHARP -> config.getSharpHeight();
            case NORMAL -> config.getCameraHeight();
            case ROBUST -> Math.min(ROBUST_HEIGHT, config.getCameraHeight() * 3 / 4) / 2 * 2;
            case SURVIVAL -> Math.min(SURVIVAL_HEIGHT, config.getCameraHeight() / 2) / 2 * 2;
        };
    }

    /** The camera's frame rate asked for: steady 30, 15 in the survival tier (twice the bits per frame). */
    int cameraFps() {
        return getTier() == Tier.SURVIVAL ? SURVIVAL_FPS : CAMERA_FPS;
    }

    /** SETTINGS > Video, also while connected. */
    public void setVideoMode(VideoMode mode) {
        videoMode = mode;
    }

    private VideoMode videoMode() {
        VideoMode m = videoMode;
        return m != null ? m : VideoMode.parse(config.getString(VIDEO_MODE_KEY));
    }

    /**
     * The highest bitrate step now: 1 Mbit/s in bad coverage mode, 250 kbit/s in the survival tier, the sharp limit
     * in the sharp tier, else the set limit.
     */
    public int maxBitrateStep() {
        if (getTier() == Tier.SURVIVAL) return SURVIVAL_MAX_STEP;
        if (getTier() == Tier.ROBUST) return ROBUST_MAX_STEP;
        return stepFor(bitrateLimitMbps());
    }

    /** The bitrate limit the tier allows, Mbit/s: the sharp tier's or the set one (the config packet carries it). */
    int bitrateLimitMbps() {
        return getTier() == Tier.SHARP ? config.getSharpBitrateLimitMbps() : config.getBitrateLimitMbps();
    }

    /** The highest step at or under a limit in Mbit/s. */
    static int stepFor(int limitMbps) {
        int limit = limitMbps * 1_000_000;
        int[] steps = de.droiddrone.pc.video.BitrateControl.STEPS_BPS;
        int s = 0;
        while (s < steps.length - 1 && steps[s + 1] <= limit) s++;
        return s;
    }

    /** The settings give the sharp tier something over the normal picture: a bigger size or a higher limit. */
    private boolean sharpAvailable() {
        return config.getSharpWidth() > config.getCameraWidth() || config.getSharpBitrateLimitMbps() > config.getBitrateLimitMbps();
    }

    /** Tests: AUTO's wait before the sharp tier. */
    void setSharpAfterMsForTest(long ms) {
        tierPolicy.setSharpAfterMs(ms);
    }

    /**
     * The tier (see VideoMode, Tier): the size and frame rate go out as a config (the phone changes them on the open
     * camera, phone app 2.3.0-pc.15), the profile as a packet of its own; both sent again until the phone's stream
     * shows it.
     */
    private void adjustResolution(long now) throws IOException {
        if (configResends > 0 && now >= nextConfigResend) {
            configResends--;
            nextConfigResend = now + 1000;
            sendConfig();
        }
        if (profileSends > 0 && now >= nextProfileSend) {
            profileSends--;
            nextProfileSend = now + 700;
            sendProfile();
        }
        // 1.0.70: frame times asked for, the video comes and no FRAME_TIME with it: the profile once more (see PROFILE_REFRESH_MS)
        if (profileRefreshes > 0 && videoListener != null && spectator == null && now - lastProfileAt >= PROFILE_REFRESH_MS
                && lastFrameTimeAt < readyAt && now - lastVideoFragmentAt < 1000) {
            profileRefreshes--;
            sendProfile();
        }
        // did the phone really switch? Its new stream says (2026-11-01: a switch back to 720p never happened, and PC
        // and phone disagreed for 3 minutes). If not, the size goes out again
        if (verifyFrom >= 0 && now >= verifyFrom) {
            boolean switched = videoWidth > 0 && switch (getTier()) {
                case SHARP -> videoWidth >= config.getSharpWidth();
                case NORMAL -> videoWidth >= config.getCameraWidth()
                        && (config.getSharpWidth() <= config.getCameraWidth() || videoWidth < config.getSharpWidth());
                case ROBUST -> videoWidth < config.getCameraWidth();
                case SURVIVAL -> videoWidth <= Math.min(ROBUST_WIDTH, config.getCameraWidth() * 3 / 4); // or the nearest size it has
            };
            if (switched || verifyTries >= VERIFY_TRIES) {
                if (!switched) events.accept("Video: the device kept the picture size (" + videoWidth + " wide).");
                verifyFrom = -1;
            } else {
                verifyTries++;
                verifyFrom = now + VERIFY_AFTER_MS;
                log("Video size not applied yet: resending (" + verifyTries + ")");
                sendConfig();
                sendProfile();
            }
        }
        if (spectator != null) return;
        VideoListener v = videoListener;
        TierPolicy.Link link = new TierPolicy.Link(msSinceLastPong(), telemetry.getPhoneTargetBitRate(),
                de.droiddrone.pc.video.BitrateControl.STEPS_BPS[stepFor(config.getBitrateLimitMbps())], relayed, watched(),
                v == null ? 0 : v.decodeLoad(), sharpAvailable(), v == null ? 0 : v.frameLossRatio());
        tierPolicy.groundVehicle(isGroundVehicle()); // rover work (N): a rover goes weak on what is measured, not on the relay
        TierPolicy.Change change = tierPolicy.tick(now, videoMode(), link);
        if (change != null) {
            events.accept(tierMessage(change.to(), change.from(), change.why()));
            sendTier(now);
        }
        sendFecIfDue(now, v);
    }

    /**
     * 1.0.71: the RS parity the phone is to add (FecPolicy, ticked here beside TierPolicy) - VIDEO_FEC at a change,
     * FEC_REPEATS times more FEC_REPEAT_MS apart (unnumbered, as the key frame request), and once a second while it asks
     * for parity. Nothing in the normal and sharp tiers but the 0 0 at the change out of the weak ones: there the wire
     * is as it was. Only for a listener that mends with it (and so a profile with bit 4).
     * <p>
     * While a spectator that mends no RS watches (a PC of 1.0.66 or before), the choice is 0 0 - at the next tick after
     * it joined (100 ms at most), and once a second after the change while it watches: the phone sends the XOR groups
     * and key frames twice, which that spectator mends. The tick after it left (BYE; a silent one after
     * SpectatorHost.TIMEOUT_MS) the policy's choice goes out again. A spectator that mends RS changes nothing.
     */
    private void sendFecIfDue(long now, VideoListener v) {
        if (v != null && mendsRs()) {
            de.droiddrone.pc.video.FecPolicy.Choice c = v.fecChoice(now, getTier());
            if (c != null) sendFec(now, c);
        }
        // an older spectator joined while the phone sent RS: its first key frame now, behind the 0 0 (spectatorJoined)
        if (keyFrameAfterFec && (!rsAsked || allSpectatorsMendRs())) {
            keyFrameAfterFec = false;
            requestKeyFrame();
        }
    }

    private void sendFec(long now, de.droiddrone.pc.video.FecPolicy.Choice wanted) {
        boolean wants = wanted.mPlain() > 0 || wanted.mKey() > 0;
        boolean held = wants && !allSpectatorsMendRs();
        if (held != rsHeld) {
            rsHeld = held;
            if (held) events.accept("Video: older spectator watching - stronger parity off.");
            else if (wants) events.accept("Video: stronger parity on again.");
        }
        de.droiddrone.pc.video.FecPolicy.Choice c = held ? de.droiddrone.pc.video.FecPolicy.Choice.NONE : wanted;
        boolean asks = c.mPlain() > 0 || c.mKey() > 0;
        if (fecSent == null ? asks : !c.sameParity(fecSent)) {
            fecSent = c;
            fecRepeats = FEC_REPEATS;
            rsAsked = asks;
        } else if (fecRepeats > 0 && now - fecSentAt >= FEC_REPEAT_MS) {
            fecRepeats--;
        } else if (!((asks || held && fecSent != null) && now - fecSentAt >= FEC_EVERY_MS)) {
            return;
        }
        fecSentAt = now;
        try {
            socket.send(new DatagramPacket(new byte[]{VIDEO_FEC, (byte) c.mPlain(), (byte) c.mKey()}, 3, remoteIp, remotePort));
        } catch (IOException e) {
            // again with the next copy, or within the second
        }
    }

    /** 1.0.71: no spectator watches through this PC, or every one mends RS parity (SpectatorHost.allMendRs). */
    private boolean allSpectatorsMendRs() {
        SpectatorHost h = host;
        return h == null || h.allMendRs();
    }

    /**
     * A spectator joined (the link's receive thread): its picture starts at a key frame, asked for now. 1.0.71: one
     * that mends no RS while the phone sends it gets it after the 0 0 of the next tick (sendFecIfDue), so it comes twice
     * with the XOR groups, as from an older pilot PC.
     */
    private void spectatorJoined() {
        if (rsAsked && !allSpectatorsMendRs()) keyFrameAfterFec = true;
        else requestKeyFrame();
    }

    /** 1.0.71: what this PC's spectator HELLO says - it mends RS parity when its video listener does. */
    private int spectatorHelloFlags() {
        return mendsRs() ? Spectate.HELLO_MENDS_RS : 0;
    }

    /** 1.0.71: this PC asks for RS parity in the weak tiers - its video listener mends with it (an older PC's never did). */
    boolean mendsRs() {
        VideoListener v = videoListener;
        return v != null && v.mendsRs();
    }

    /** What the log says when the tier changes. */
    private String tierMessage(Tier want, Tier was, String why) { // 1.0.64: the tiers by the VIDEO menu's names (the OSD's tag too)
        return switch (want) {
            case SHARP -> "Video: " + VideoNames.of(want) + " (" + why + "): " + cameraWidth() + "x" + cameraHeight() + ", max "
                    + config.getSharpBitrateLimitMbps() + " Mbit/s.";
            case ROBUST -> was.ordinal() < Tier.ROBUST.ordinal()
                    ? "Video: " + VideoNames.of(want) + " (" + why + "): " + cameraWidth() + "x" + cameraHeight()
                            + ", max 1 Mbit/s, key frames doubled."
                    : "Video: " + VideoNames.of(want) + " again (" + why + "): " + cameraWidth() + "x" + cameraHeight() + ".";
            case SURVIVAL -> "Video: " + VideoNames.of(want) + " (" + why + "): " + cameraWidth() + "x" + cameraHeight() + " at " + cameraFps()
                    + " fps, max 250 kbit/s.";
            case NORMAL -> was == Tier.SHARP
                    ? "Video: " + VideoNames.of(want) + " (" + why + "): " + cameraWidth() + "x" + cameraHeight() + ", max "
                            + config.getBitrateLimitMbps() + " Mbit/s."
                    : "Video: " + VideoNames.of(want) + " again (" + why + "): " + cameraWidth() + "x" + cameraHeight() + ".";
        };
    }

    /**
     * VIDEO is a tier of its own (SHARP, NORMAL, ROBUST, SURVIVAL): decided before the first config goes out, so it already carries the size.
     * Before 1.0.33 the first config said 1280x720 and the small size came while the phone's camera was still
     * opening - which the phone took as done; every ROBUST session then ran at the full size. The caller sends the
     * profile for the tier right after this, before the config.
     */
    private void decideForcedTier(long now) {
        // a session (re)starts: TierPolicy counts the calm from now, and AUTO starts on the normal picture
        TierPolicy.Change change = tierPolicy.sessionStart(now, videoMode());
        if (change != null) {
            events.accept(tierMessage(change.to(), change.from(), change.why()));
            if (isRobust()) { // its profile (key frames twice, parity) with the first config
                profileSends = 2;
                nextProfileSend = now + 700;
            }
            verifyFrom = videoListener == null ? -1 : now + VERIFY_AFTER_MS;
            verifyTries = 0;
        }
    }

    /** The tier's size, frame rate and profile to the phone, again until its stream shows the change. */
    private void sendTier(long now) throws IOException {
        configResends = 1;
        nextConfigResend = now + 1000;
        profileSends = 2;
        nextProfileSend = now + 700;
        verifyFrom = videoListener == null ? -1 : now + VERIFY_AFTER_MS; // without video there is nothing to check
        verifyTries = 0;
        videoQuietUntil = now + VIDEO_SWITCH_QUIET_MS; // the phone restarts its encoder for it: no watchdog meanwhile
        sendProfile(); // first: the phone's restart for the config reads the codec from it
        sendConfig();
    }

    /**
     * The phone's video profile (phone app 2.3.0-pc.15 on; older ones drop it): in bad coverage mode and under, key
     * frames twice, a parity per group of packets and H.264 (pc.26; older apps read bit 0 only). Sent with the first config
     * of every session, the normal profile too (1.0.34): the phone keeps the flags of the session before, so a phone left
     * in bad coverage mode would send key frames twice, parity and H.264 to a PC that takes it for normal.
     */
    private void sendProfile() {
        lastProfileAt = MonoClock.ms();
        try {
            socket.send(new DatagramPacket(new byte[]{VIDEO_PROFILE, (byte) profileFlags()}, 2, remoteIp, remotePort));
        } catch (IOException e) {
            // sent again with the next round
        }
    }

    int profileFlags() {
        int asked = videoListener != null ? PROFILE_FRAME_TIMES : 0; // 1.0.70: in every tier; bits 0-2 as they were
        if (!isRobust()) return asked;
        if (mendsRs()) asked |= PROFILE_RS; // 1.0.71: beside bits 0-2, which an older phone goes on by
        return asked | PROFILE_KEY_FRAMES_TWICE | PROFILE_GROUP_PARITY | (videoHevc ? PROFILE_AVC : 0);
    }

    /** Bad coverage mode (or the survival tier) is on. */
    public boolean isRobust() {
        return getTier().ordinal() >= Tier.ROBUST.ordinal();
    }

    public Tier getTier() {
        return tierPolicy.tier();
    }

    /**
     * Asks the phone for a key frame now (phone app 2.3.0-pc.13 on; older ones drop the packet): a frame came
     * damaged or lost, a recording or a spectator starts. At most every KEY_FRAME_REQUEST_MS; not while watching.
     */
    public void requestKeyFrame() {
        long now = MonoClock.ms();
        if (!running || spectator != null || !isConnected() || now - lastKeyFrameRequest < KEY_FRAME_REQUEST_MS) return;
        lastKeyFrameRequest = now;
        if (sendKeyFrameRequest()) keyFrameRequests.incrementAndGet();
        keyFrameRepeats.set(KEY_FRAME_REPEATS);
    }

    /**
     * 1.0.64: a key frame request goes this many times more, a ping tick (50 ms) apart. It went once, unnumbered, and
     * counted as sent: lost on the way - on the very link that just damaged a frame - the next was 1.5-6 s off. The
     * phone makes one key frame per 300 ms whatever comes (StreamEncoder.requestKeyFrame), so the copies cost nothing.
     */
    static final int KEY_FRAME_REPEATS = 2;
    private final java.util.concurrent.atomic.AtomicInteger keyFrameRepeats = new java.util.concurrent.atomic.AtomicInteger();

    private boolean sendKeyFrameRequest() {
        try {
            socket.send(new DatagramPacket(new byte[]{KEY_FRAME_REQUEST}, 1, remoteIp, remotePort));
            return true;
        } catch (IOException e) {
            return false; // the next damaged frame asks again
        }
    }

    /** The ping thread's tick: one more copy of the last key frame request while some are due. */
    private void repeatKeyFrameRequest() {
        if (keyFrameRepeats.get() <= 0) return;
        keyFrameRepeats.decrementAndGet();
        if (spectator == null && isConnected()) sendKeyFrameRequest();
    }

    public long getKeyFrameRequests() {
        return keyFrameRequests.get();
    }

    private void sendConfig() throws IOException {
        udpSender.sendPacket(buildConfigPacket());
        for (String note : config.takeNotes()) events.accept(note); // a setting that was no number: said in the window's log
    }

    /**
     * Sends stick values (AETR+AUX order) right now, on the caller's thread: no queue or timer between reading the
     * joystick and the packet leaving. Call once per input tick; frames only go out while the caller keeps calling,
     * so a stalled input loop means no RC, the phone stops feeding MSP and Betaflight fails safe.
     * <p>
     * Once the link has been up, frames go out whether or not the phone is heard (1.0.33): on 4G the phone's uplink
     * is the weak direction, and a drone whose sticks still arrive is a drone under control while its video and
     * telemetry are gone. The phone takes them as long as it has a session for this PC (its own 4 s timer), and the
     * Connects that reconnect it go out meanwhile. Before, the sticks stopped 2 s into every silence from the phone.
     * @return true if a frame was sent (false while not connected/configured)
     */
    public boolean sendRc(short[] channels) {
        if (channels.length < 4 || channels.length > FcCommon.MAX_SUPPORTED_RC_CHANNEL_COUNT) {
            throw new IllegalArgumentException("RC channel count must be 4.." + FcCommon.MAX_SUPPORTED_RC_CHANNEL_COUNT);
        }
        if (!sticksWanted() || !(everReady || configReceived && isConnected() || handOverLive())) return false;
        short[] frame = padForRxMap(channels);
        try {
            int build = telemetry.getPhonePcBuild();
            byte[] data = build >= RC_LAG_MIN_PC_BUILD ? rcFrame(frame, rcSeq, (int) MonoClock.ms(), maxStickLagMs)
                    : rcFrame(frame, build >= RC_SEQ_MIN_PC_BUILD ? rcSeq : -1, build >= PC26_BUILD);
            rcSeq = (rcSeq + 1) & 0xffff;
            // straight out, once: upstream's sendPacket retries ten times and swallows the error, so a dead adapter
            // looked like frames sent - and a frame late is a frame wrong
            socket.send(new DatagramPacket(data, data.length, remoteIp, remotePort));
            rcFramesSent.incrementAndGet();
            long now = System.nanoTime();
            if (lastRcNs != 0) maxRcGapNs.accumulateAndGet(now - lastRcNs, Math::max);
            lastRcNs = now;
            return true;
        } catch (IOException e) {
            long now = MonoClock.ms();
            if (now - lastRcErrorLog >= 1000) { // 250 a second otherwise
                lastRcErrorLog = now;
                log("sendRc error: " + e);
            }
            return false;
        }
    }

    /**
     * The stick frame as upstream lays it out, [24][count u8][count x int16], plus one byte DRAUPNE Flight 2.3.0-pc.19
     * and newer read: a sequence number (0-255, wrapping) that lets the phone drop a frame overtaken by a newer one on
     * the way - over 4G frames arrive bunched and out of order, and a frame late is a frame wrong. Older phone apps
     * refuse a frame with a byte too many, so they get the old layout (seq &lt; 0). Phone app pc.26 and newer read
     * two bytes (0-65535): with one, a frame 128 or more behind looked newer (a cell handover flushing old packets),
     * and the fresh frames after it were dropped until the count passed it - up to half a second without sticks.
     */
    static byte[] rcFrame(short[] frame, int seq, boolean wide) throws IOException {
        UdpPacketData packetData = new UdpPacketData(UdpCommon.RcFrame);
        packetData.daos.writeByte(frame.length);
        for (short channel : frame) packetData.daos.writeShort(channel);
        if (seq >= 0 && wide) packetData.daos.writeShort(seq);
        else if (seq >= 0) packetData.daos.writeByte(seq);
        return packetData.getData();
    }

    static byte[] rcFrame(short[] frame, int seq) throws IOException {
        return rcFrame(frame, seq, false);
    }

    /**
     * Phone app pc.31 on: the 16-bit sequence frame plus [sentMs u16][maxLagCs u8] - this PC's monotonic ms (low 16
     * bits) when the frame left, and the lateness past which the phone drops it, in 10 ms steps (0 = never). The phone
     * measures each frame's delay over the quickest of the last few seconds (the clocks needn't agree: only the
     * difference counts) and reports it (FcTelemetry.PHONE_RC_LAG). A frame seconds late is a command for a drone
     * that has moved on; with a limit set, Betaflight's failsafe takes over instead.
     */
    static byte[] rcFrame(short[] frame, int seq, int sentMs, int maxLagMs) throws IOException {
        UdpPacketData packetData = new UdpPacketData(UdpCommon.RcFrame);
        packetData.daos.writeByte(frame.length);
        for (short channel : frame) packetData.daos.writeShort(channel);
        packetData.daos.writeShort(seq);
        packetData.daos.writeShort(sentMs & 0xffff);
        packetData.daos.writeByte(Math.max(0, Math.min(255, (maxLagMs + 9) / 10)));
        return packetData.getData();
    }

    /**
     * The idle sticks (1.0.44, phone app pc.33 on; an older one drops it): [0x78][count u8][count x int16], unnumbered,
     * again each second (RcSession). The phone keeps the last ones while it runs and feeds them to Betaflight
     * only while it knows the drone DISARMED, from a status read after its last stick frame from the PC, and no frame
     * has come for a moment - so a disarmed drone on the phone never sees its receiver lost, and beeps only when the
     * phone's USB is out. Never while armed: a link lost then is Betaflight's failsafe, as before.
     */
    public static final byte IDLE_STICKS = PacketIds.IDLE_STICKS;
    /** The first phone app build that takes the idle sticks. */
    static final int IDLE_STICKS_MIN_PC_BUILD = 33;

    /** @return true if sent (a phone app that takes them, the link up) */
    public boolean sendIdleSticks(short[] channels) {
        if (channels.length < 4 || channels.length > FcCommon.MAX_SUPPORTED_RC_CHANNEL_COUNT) return false;
        // rover work: a ground vehicle's idle sticks rest in the centre - never full reverse
        ArduVehicle v = vehicleForCommands();
        if (v.ground() && !ArduVehicle.sticksSafe(channels, true, 0)) return false;
        if (!sticksWanted() || !(everReady || configReceived && isConnected())) return false;
        if (telemetry.getPhonePcBuild() < IDLE_STICKS_MIN_PC_BUILD) return false;
        try {
            byte[] data = idleSticksFrame(padForRxMap(channels));
            socket.send(new DatagramPacket(data, data.length, remoteIp, remotePort));
            return true;
        } catch (IOException e) {
            return false; // the stick frames log a dead adapter already
        }
    }

    /** The first phone app that takes {@link #sendBeep} (BEEPER while no stick frames go). */
    static final int BEEP_MIN_PC_BUILD = de.droiddrone.common.FleetProtocol.OUT_OF_ACTION_PC_BUILD;

    /**
     * 1.0.71 (the pilot: the drone beeps when "beeper is pressed", also in standby): BEEPER while this PC sends no
     * sticks - the phone holds its idle sticks back for that long and Betaflight beeps for its lost receiver (BEEP
     * [0x56][seconds u8], unnumbered, sent three times: one lost and the button would do nothing). 0: let go.
     * @return true if sent (the link up, a phone app that takes it)
     */
    public boolean sendBeep(int seconds) {
        if (!(everReady || configReceived && isConnected())) return false;
        if (telemetry.getPhonePcBuild() < BEEP_MIN_PC_BUILD) return false;
        try {
            UdpPacketData packetData = new UdpPacketData(PacketIds.BEEP);
            packetData.daos.writeByte(Math.max(0, Math.min(255, seconds)));
            byte[] data = packetData.getData();
            for (int i = 0; i < 3; i++) socket.send(new DatagramPacket(data, data.length, remoteIp, remotePort));
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Fleet: where the FC's answers through the phone's tunnel go (MavTunnel); null: nobody listens. */
    private final java.util.List<java.util.function.Consumer<byte[]>> tunnelListeners = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** Fleet: one more listener of the tunnel (a MavSession's TunnelWire). */
    public void addTunnelListener(java.util.function.Consumer<byte[]> listener) {
        if (listener != null) tunnelListeners.add(listener);
    }

    public void removeTunnelListener(java.util.function.Consumer<byte[]> listener) {
        tunnelListeners.remove(listener);
    }

    /**
     * Fleet (MavTunnel): whole MAVLink frames for an ArduPilot FC, through the phone - this PC's own pilot session only,
     * the phone app pc.65-fleet on. Unnumbered (sent once): MAVLink's mission and parameter protocols ask again themselves.
     * @return false: not sent (no such session, not ArduPilot, an older phone app)
     */
    public boolean sendTunnel(byte[] frames) {
        if (frames == null || frames.length == 0 || spectator != null || watchOnly || !isConnected()) return false;
        if (telemetry.getPhonePcBuild() < FC_COMMAND_MIN_PC_BUILD) return false;
        FcInfo fc = fcInfo;
        if (fc == null || fc.getFcVariant() != FcInfo.FC_VARIANT_ARDUPILOT) return false;
        // rover work (review A7): the Pi's whitelist mirrored - read commands, MANUAL / HOLD, parameters only DISARMED
        String refusal = vehicleForCommands().tunnelRefusal(frames, telemetry.isDisarmedNow(MonoClock.ms(), RcSession.FC_ARMED_FRESH_MS));
        if (refusal != null) {
            refusedForGround("Tunnel: " + refusal);
            return false;
        }
        try {
            UdpPacketData p = new UdpPacketData(de.droiddrone.common.MavTunnel.PACKET);
            p.daos.write(frames, 0, frames.length);
            byte[] data = p.getData();
            socket.send(new DatagramPacket(data, data.length, remoteIp, remotePort));
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Fleet RT-8: a whole route for the phone to upload to its ArduPilot FC (MissionBlock), this PC's own pilot session
     * only. One datagram (IP fragments it over 4G); the caller sends it again until the phone's status names the block.
     */
    public boolean sendMissionBlock(byte[] packet) {
        if (vehicleForCommands().ground()) { // rover work: routes are Copter's (heights, takeoff, landing) - not for a rover yet
            refusedForGround("Route");
            return false;
        }
        return sendTunnelLike(packet);
    }

    /**
     * Rover self-driving (round 2): a rover's route (MissionBlock) for its Pi to upload to the Pixhawk - this PC's pilot
     * session, a ground vehicle only (a drone's goes by {@link #sendMissionBlock}, as before). The Pi checks and uploads it;
     * nothing moves until START.
     */
    public boolean sendRoverMissionBlock(byte[] packet) {
        if (!isGroundVehicle()) return false;
        return sendTunnelLike(packet);
    }

    /**
     * Rover self-driving (round 2): a self-driving command to a rover's Pi (ArduVehicle.autoCommandAllowed: HOLD, GUIDED,
     * AUTO, RTL, SMART_RTL, START, PAUSE, CONTINUE, a place to drive to), this PC's pilot session only, sent twice as
     * {@link #sendFcCommand}. The Pi takes it only by its own rules. Never to a drone. @return true if sent
     */
    public boolean sendRoverAuto(byte[] command) {
        if (command == null || spectator != null || watchOnly || !isConnected() || !isGroundVehicle()) return false;
        if (!ArduVehicle.ROVER.autoCommandAllowed(command)) return false;
        FcInfo fc = fcInfo;
        if (fc == null || fc.getFcVariant() != FcInfo.FC_VARIANT_ARDUPILOT) return false;
        try {
            for (int i = 0; i < 2; i++) socket.send(new DatagramPacket(command, command.length, remoteIp, remotePort));
            log("Self-driving command to the rover: " + describe(command, ArduVehicle.ROVER));
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Rover round 2, click-to-go: MAVLink frames through a rover's tunnel for the self-driving controls - what
     * {@link #sendTunnel} takes, plus DO_REPOSITION (ArduVehicle.autoTunnelRefusal), which the rover's Pi judges by GUIDED's
     * rule. This PC's pilot session, a ground vehicle only. @return false: not sent
     */
    public boolean sendRoverTunnel(byte[] frames) {
        if (frames == null || frames.length == 0 || spectator != null || watchOnly || !isConnected() || !isGroundVehicle()) return false;
        FcInfo fc = fcInfo;
        if (fc == null || fc.getFcVariant() != FcInfo.FC_VARIANT_ARDUPILOT) return false;
        String refusal = ArduVehicle.ROVER.autoTunnelRefusal(frames, telemetry.isDisarmedNow(MonoClock.ms(), RcSession.FC_ARMED_FRESH_MS));
        if (refusal != null) {
            refusedForGround("Rover tunnel: " + refusal);
            return false;
        }
        try {
            UdpPacketData p = new UdpPacketData(de.droiddrone.common.MavTunnel.PACKET);
            p.daos.write(frames, 0, frames.length);
            byte[] data = p.getData();
            socket.send(new DatagramPacket(data, data.length, remoteIp, remotePort));
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private boolean sendTunnelLike(byte[] packet) {
        if (packet == null || spectator != null || watchOnly || !isConnected()) return false;
        if (telemetry.getPhonePcBuild() < FC_COMMAND_MIN_PC_BUILD) return false;
        FcInfo fc = fcInfo;
        if (fc == null || fc.getFcVariant() != FcInfo.FC_VARIANT_ARDUPILOT) return false;
        try {
            socket.send(new DatagramPacket(packet, packet.length, remoteIp, remotePort));
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Fleet AP-6: the first phone app that takes FcCommand: 2.3.0-pc.65-fleet (the fleet joined with main; was pc.58-fleet - main released pc.58 to pc.64 without it, so 58 would let RTL / LAND go to a phone that drops them). */
    public static final int FC_COMMAND_MIN_PC_BUILD = 65;

    /**
     * 2026-12-01 (Q-87, F-191): the first phone app that passes the mode channel's "ignore" (UINT16_MAX) on to ArduPilot
     * (RcOverride) - the one a mode kept after a take-over in the air needs (RcSession: Q-4). F-191's fix came in
     * 2.3.0-pc.58-fleet, but main released pc.58 to pc.64 without it (pc.64: DRAUPNE Link 1.0.73), so the number that
     * tells it is the fleet's next, 2.3.0-pc.65-fleet - as {@link #FC_COMMAND_MIN_PC_BUILD}. An older app gets the mode
     * switch's position, as before Q-4.
     */
    public static final int MODE_KEEP_MIN_PC_BUILD = 65;

    /**
     * Fleet AP-6 / G2: the pilot's command to an ArduPilot flight controller (FcCommand: a mode, mission START / PAUSE /
     * CONTINUE), in this PC's own pilot session only - never as a spectator or watcher. Sent twice (unnumbered: one lost
     * and the button would do nothing; a mode set twice is the same mode). The FC's answer comes back as
     * {@link FcTelemetry#getLastCommandAck()}.
     * @return true if sent
     */
    public boolean sendFcCommand(byte[] command) {
        if (command == null || spectator != null || watchOnly || !isConnected()) return false;
        if (telemetry.getPhonePcBuild() < FC_COMMAND_MIN_PC_BUILD) return false;
        FcInfo fc = fcInfo;
        if (fc == null || fc.getFcVariant() != FcInfo.FC_VARIANT_ARDUPILOT) return false;
        ArduVehicle v = vehicleForCommands();
        if (!v.commandAllowed(command)) { // rover work: a Copter number never goes to a rover
            de.droiddrone.common.FcCommand k = de.droiddrone.common.FcCommand.read(command, command.length);
            refusedForGround(k != null && k.kind == de.droiddrone.common.FcCommand.MODE ? "Mode number " + k.mode
                    : "Command " + describe(command, v));
            return false;
        }
        try {
            for (int i = 0; i < 2; i++) socket.send(new DatagramPacket(command, command.length, remoteIp, remotePort));
            log("Command to the FC: " + describe(command, v));
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Rover work (SPEED): a stick mode to a ground vehicle - MANUAL or SPEED (ArduRover's ACRO) - as the mode command,
     * past the mode bar's list (ArduVehicle.modeAllowed: MANUAL and HOLD); the rover's Pi takes it only while the pilot's
     * sticks are at rest. Nothing else, and nothing to a drone. Sent twice, as sendFcCommand.
     * @return true if sent
     */
    public boolean sendRoverStickMode(int mode) {
        if (!de.droiddrone.rover.RoverRules.isStickMode(mode) || !isGroundVehicle()) return false;
        if (spectator != null || watchOnly || !isConnected() || telemetry.getPhonePcBuild() < FC_COMMAND_MIN_PC_BUILD) return false;
        FcInfo fc = fcInfo;
        if (fc == null || fc.getFcVariant() != FcInfo.FC_VARIANT_ARDUPILOT) return false;
        byte[] command = de.droiddrone.common.FcCommand.mode(mode);
        try {
            for (int i = 0; i < 2; i++) socket.send(new DatagramPacket(command, command.length, remoteIp, remotePort));
            log("Command to the FC: " + ArduVehicle.ROVER.modeName(mode));
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static String describe(byte[] c, ArduVehicle v) {
        de.droiddrone.common.FcCommand k = de.droiddrone.common.FcCommand.read(c, c.length);
        if (k == null) return "?";
        return switch (k.kind) {
            case de.droiddrone.common.FcCommand.MODE -> v.ground() ? v.modeName(k.mode) : ArduModes.name(k.mode, 0);
            case de.droiddrone.common.FcCommand.MISSION_START -> "START";
            case de.droiddrone.common.FcCommand.PAUSE -> "PAUSE";
            case de.droiddrone.common.FcCommand.CONTINUE -> "CONTINUE";
            case de.droiddrone.common.FcCommand.GO_LOOK -> "GO LOOK";
            default -> "?";
        };
    }

    static byte[] idleSticksFrame(short[] frame) throws IOException {
        UdpPacketData packetData = new UdpPacketData(IDLE_STICKS);
        packetData.daos.writeByte(frame.length);
        for (short channel : frame) packetData.daos.writeShort(channel);
        return packetData.getData();
    }

    /**
     * The phone's motion detection (1.0.46, phone app pc.35 on; an older one drops it): DETECTION_SET [0x7C]
     * [sensitivity u8: 0 off, 1 low, 2 normal, 3 high], unnumbered, once a second from the session thread - never
     * from the stick thread. The phone switches it off itself 5 s after the last one, and only ever runs it while the
     * flight controller reads DISARMED; what it finds comes back as the DETECTION record (FcTelemetry.getMotion).
     */
    public static final byte DETECTION_SET = PacketIds.DETECTION_SET;
    /** The first phone app build with the motion detection. */
    static final int DETECTION_MIN_PC_BUILD = 35;
    static final long DETECTION_EVERY_MS = 1000;
    private volatile int detection;
    private long detectionSentAt;
    /** 1.0.58: the areas with a sensitivity of their own, after the level (a phone older than pc.46 reads the level only). */
    private volatile DetectionAreas detectionAreas = DetectionAreas.NONE;

    /** 0 off, 1 low, 2 normal, 3 high (MotionDetector's); told to the phone within a second. */
    public void setDetection(int sensitivity) {
        detection = Math.max(0, Math.min(3, sensitivity));
        detectionSentAt = 0;
    }

    public int getDetection() {
        return detection;
    }

    /** The detection areas (null: none), told to the phone within a second and with the overwatch request. */
    public void setDetectionAreas(DetectionAreas areas) {
        detectionAreas = areas == null ? DetectionAreas.NONE : areas;
        detectionSentAt = 0;
    }

    public DetectionAreas getDetectionAreas() {
        return detectionAreas;
    }

    /** The phone app takes DETECTION_SET (a phone of pc.35 or newer). */
    public boolean detectionSupported() {
        return telemetry.getPhonePcBuild() >= DETECTION_MIN_PC_BUILD;
    }

    /** From the session thread while READY: DETECTION_SET once a second to a phone that takes it. */
    private void sendDetectionIfDue(long now) {
        if (!detectionSupported() || now - detectionSentAt < DETECTION_EVERY_MS) return;
        detectionSentAt = now;
        try {
            byte[] areas = detectionAreas.encode();
            byte[] p = new byte[2 + areas.length];
            p[0] = DETECTION_SET;
            p[1] = (byte) detection;
            System.arraycopy(areas, 0, p, 2, areas.length);
            socket.send(new DatagramPacket(p, p.length, remoteIp, remotePort));
        } catch (IOException e) {
            // again in a second
        }
    }

    /** The first phone app build that takes the stick frame's send time and lateness limit. */
    static final int RC_LAG_MIN_PC_BUILD = 31;
    /** rc.maxLagMs (PcConfig.getMaxStickLagMs): 0 = the phone never drops a late frame. */
    private volatile int maxStickLagMs;

    public void setMaxStickLagMs(int ms) {
        maxStickLagMs = Math.max(0, Math.min(2550, ms));
    }

    /** The first phone app build that reads the stick frame's sequence byte. */
    static final int RC_SEQ_MIN_PC_BUILD = 19;
    /** The next stick frame's sequence number; the input thread alone touches it. */
    private int rcSeq;

    /** Rover round 11 (G1): the next stick frame's number - GO HERE's approval stamp (read from any thread, may lag a frame). */
    public int rcSeqNext() {
        return rcSeq;
    }

    /**
     * Stick frames are wanted: the link is up, or has been and may come back - never while watching, asleep on
     * purpose, or refused for the version. What RcSession's gate waits for; see {@link #sendRc}.
     */
    public boolean sticksWanted() {
        return running && spectator == null && !versionMismatch && !dormant && (everReady || getState() == State.READY || handOverLive());
    }

    /** The link has been READY once since start(). */
    public boolean wasEverReady() {
        return everReady;
    }

    /**
     * Anything at all came from the phone since start(): an answer, whatever it said - a session, who flies, an old
     * session's, a sleeping phone's check-in. Q-009: a phone that has said nothing to PILOT UAV while Tailscale's way to
     * it works is closed, or has another key (it stays silent to one, on purpose).
     */
    public boolean wasEverHeard() {
        return lastReceivedAt != 0 || sleepHello != null;
    }

    /**
     * 1.0.64: nothing says the phone hears this PC now - the link has been up and isn't READY, or pongs came on it and
     * none has for PONG_SILENCE_MS (one way only, perhaps: its telemetry may still arrive). The sticks go out all the
     * same (see {@link #sendRc}); a phone that gets none feeds Betaflight the idle sticks once it reads DISARMED, arm
     * switch off - and the next live frame can arm. RcSession's cue to watch what the flight controller says.
     */
    public boolean sticksUnheard() {
        if (!running || !everReady || spectator != null || dormant || versionMismatch) return false;
        if (getState() != State.READY) return true;
        long pong = lastPingTimestamp; // 0: a path that carries no pongs says nothing either way
        return pong != 0 && MonoClock.ms() - Math.max(pong, readyAt) > PONG_SILENCE_MS;
    }

    /**
     * Upstream Flight Msp.processRxMap reorders channels to Betaflight's channel map (8 entries), but silently skips
     * the reordering when a frame has fewer than 8 channels - with any map other than AETR1234 the sticks would then
     * land on the wrong channels. So frames are always at least 8 long; extra AUX channels idle at 1000.
     */
    static short[] padForRxMap(short[] channels) {
        if (channels.length >= RX_MAP_SIZE) return channels;
        short[] padded = java.util.Arrays.copyOf(channels, RX_MAP_SIZE);
        for (int i = channels.length; i < RX_MAP_SIZE; i++) padded[i] = (short) RcMapper.MIN_CHANNEL_LEVEL;
        return padded;
    }

    /**
     * Nothing at all from the phone for this long: the link is lost. Upstream's buffer only gives up after 4000 of its
     * ticks (4-5 s on a PC, longer with the coarse Windows timer); whichever comes first counts, so a reconnect
     * (Connect, config, video again) starts sooner after a real loss.
     */
    static final long LINK_LOST_MS = 2000;

    public boolean isConnected() {
        if (receiverBuffer == null || !receiverBuffer.isConnected()) return false;
        long last = lastReceivedAt, now = MonoClock.ms();
        return (last == 0 || now - last <= LINK_LOST_MS) && !phoneHearsNothing(now);
    }

    /**
     * 1.0.64: pongs came on this link and then none for this long while the phone's telemetry and video go on: the
     * phone hears nothing from here, and its own session has timed out (4 s) - from then on it takes nothing but a
     * Connect, and every stick frame is dropped. Its telemetry kept this side "connected", so no Connect was ever sent:
     * video and a red LINK STALL until a DISCONNECT by hand. Now it counts as a link loss, and the Connects go out.
     */
    static final long PONG_LOST_MS = 4500;
    /** When the phone last answered a Connect (MonoClock.ms): the new session's pongs get {@link #PONG_LOST_MS} to come. */
    private volatile long connectAnsweredAt;

    private boolean phoneHearsNothing(long now) {
        long pong = lastPingTimestamp, ready = readyAt;
        // only a phone that has answered a ping on this link (some path may carry none: that isn't a loss) - at any time:
        // 1.0.64, before only after the last READY, so the way to the phone dying right after a (re)connect, before
        // its first pong, was never seen (the old pongs didn't count, and no new one came)
        if (ready == 0 || pong == 0 || spectator != null) return false;
        return now - Math.max(pong, Math.max(connectAnsweredAt, ready)) > PONG_LOST_MS;
    }

    /**
     * The link to the phone is up, but the phone isn't passing on anything from the flight controller (USB/OTG
     * cable out, FC unpowered or rebooting). The sticks don't reach the drone then either.
     */
    public boolean isFcLost() {
        if (getState() != State.READY || isLinkStalled()) return false; // a stalled link explains the silence itself
        long now = MonoClock.ms();
        return now - readyAt > FC_GRACE_MS && telemetry.msSinceFcData(now) > FC_SILENCE_MS;
    }

    /**
     * 2026-11-30 F-239: how long since the phone took this session's Config - its FC's port may reopen then
     * (Udp.checkConfigUpdate -> serial.restart). Long.MAX_VALUE: not taken yet.
     */
    public long msSinceReady(long now) {
        long r = readyAt;
        return r == 0 ? Long.MAX_VALUE : now - r;
    }

    public State getState() {
        if (!running) return State.CLOSED;
        SpectatorClient c = spectator;
        if (c != null) return c.phase() == SpectatorClient.Phase.WATCHING ? State.SPECTATING : State.SPECTATOR_WAITING;
        if (versionMismatch) return State.VERSION_MISMATCH;
        if (!isConnected()) return State.CONNECTING;
        if (!configReceived) return State.CONFIGURING;
        return State.READY;
    }

    /** @return round-trip time to the Flight phone in ms, or -1 if no recent pong */
    public int getPing() {
        return MonoClock.ms() - lastPingTimestamp > PING_STALE_MS ? -1 : pingMs;
    }

    /**
     * The link is up but nothing has come from the phone for STALL_MS: the sticks most likely aren't getting through
     * either. Seen within a third of a second, long before the link counts as lost.
     */
    public boolean isLinkStalled() {
        long last = lastReceivedAt;
        if (getState() != State.READY) return false;
        long now = MonoClock.ms();
        if (last != 0 && now - last > STALL_MS) return true;
        // the phone app stuck while its telemetry keeps coming (2.3.0-pc.13 on a test phone): pings go unanswered,
        // and the sticks - handled by the same part of the app - don't reach the flight controller either. Only once
        // pongs came on this link and then stopped: a relay, or a phone that never answers pings, isn't a stall
        long pong = lastPingTimestamp;
        return pong > readyAt && now - pong > PONG_SILENCE_MS;
    }

    /** No pong for this long while the link is up (pings go out 20 times a second): the phone app isn't answering. */
    static final long PONG_SILENCE_MS = 1000;

    /** True once another PC flies and this one watches; it stays so until disconnected. */
    public boolean isSpectator() {
        return spectator != null;
    }

    /** While watching: what is going on, for the main window; null when flying. */
    public String spectatorStatus() {
        SpectatorClient c = spectator;
        if (c == null) return null;
        Spectate.Address p = c.pilot();
        String who = p == null ? "the pilot PC" : "the pilot PC (" + p.ip().getHostAddress() + ")";
        String phone = c.pilotPhone();
        String left = c.pilotLeft();
        PilotView view = c.pilotView();
        if (left != null) {
            return "SPECTATOR: pilot PC disconnected" + (left.isEmpty() ? "" : " from " + left) + " on purpose - not a link loss. "
                    + (watchOnly ? "Waiting for a pilot." : "Nobody flies: STANDBY MODE, then PILOT UAV to fly from here.");
        }
        if (c.phase() == SpectatorClient.Phase.WATCHING && view != null && !view.linkReady()) {
            return "SPECTATOR: " + who + " LINK LOST to " + (phone == null ? "the drone" : phone) + ", reconnecting.";
        }
        return switch (c.phase()) {
            case WATCHING -> "SPECTATOR: watching " + who + (phone == null ? "" : " fly " + phone) + ", " + c.delayMs()
                    + " ms behind. No sticks sent.";
            case JOINING -> p == null ? "SPECTATOR: asking the drone which PC flies..."
                    : "SPECTATOR: joining " + who + "...";
            case REFUSED_NOT_FLYING -> "SPECTATOR: " + who + " not flying yet - waiting.";
            case REFUSED_FULL -> "SPECTATOR: " + who + " has " + SpectatorHost.MAX_SPECTATORS + " spectators - waiting for a place.";
            case REFUSED_OFF -> "SPECTATOR: " + who + " allows no spectators.";
            case NO_PILOT -> watchOnly ? "SPECTATOR: nobody flies yet - waiting for a pilot."
                    : "SPECTATOR: nobody flies. STANDBY MODE, then PILOT UAV to fly from here.";
        };
    }

    /**
     * What a PC's own OSD warns of, for its spectators to show the same (1.0.41; the pilot: "it should just be a mirror
     * of the pilot pc" - a pilot without a radio showed RC OFF - NO RADIO, its spectator nothing).
     * @param rcWaiting what the sticks wait for (NO RADIO, THROTTLE DOWN ...) while not live, or null
     * @param banner    the pilot's live banner (STANDBY, STICKS LATE, LINK BACK ...), or null
     * @param linkHint  under LINK LOST: why, or null
     * @param channels  the sticks the pilot sends (the OSD's stick boxes), or null
     */
    public record PilotView(boolean linkReady, boolean rcLive, boolean radioFrozen, boolean armSwitchUnknown, boolean relayed,
                            boolean linkStalled, String rcWaiting, String banner, String linkHint, short[] channels,
                            String phoneName, boolean upsideDown) {
        /** Without the phone and the flip. */
        public PilotView(boolean linkReady, boolean rcLive, boolean radioFrozen, boolean armSwitchUnknown, boolean relayed,
                         boolean linkStalled, String rcWaiting, String banner, String linkHint, short[] channels) {
            this(linkReady, rcLive, radioFrozen, armSwitchUnknown, relayed, linkStalled, rcWaiting, banner, linkHint, channels, null, false);
        }
    }

    /** While watching: the pilot disconnected on purpose (not a link loss) and no pilot since - the phone it flew ("" unknown); else null. */
    public String getPilotLeft() {
        SpectatorClient c = spectator;
        return c == null ? null : c.pilotLeft();
    }

    /** While watching: the phone the pilot flies (or last flew), or null. */
    public String getPilotPhone() {
        SpectatorClient c = spectator;
        return c == null ? null : c.pilotPhone();
    }

    /** Flying with spectators: what this PC's OSD warns of now, passed on to them. */
    public void setPilotView(PilotView v) {
        SpectatorHost h = host;
        if (h != null && v != null) h.setPilotView(Spectate.pilotView(v));
    }

    /** While watching: what the pilot PC's own OSD warns of, or null (none yet, lapsed, or a pilot older than 1.0.41). */
    public PilotView getPilotView() {
        SpectatorClient c = spectator;
        return c == null ? null : c.pilotView();
    }

    /** While watching: the pilot PC holds its stream because its own link to the drone is slow (PAUSED on the OSD). */
    public boolean isSpectatorPaused() {
        SpectatorClient c = spectator;
        return c != null && c.isPaused();
    }

    /**
     * Someone watches through this PC: AUTO stays off the sharp tier (a SHARP chosen in VIDEO stays). The relay sends the
     * picture out again through this PC's upload; at 8 Mbit/s that clogged it and the ping to the drone - the sticks -
     * went from 50 ms to 300 - 700 ms (2026-11-05).
     */
    private boolean watched() {
        return getSpectatorCount() + watchersForTest > 0;
    }

    private volatile int watchersForTest;

    /** For tests: as if this many spectators watched. */
    void setWatchersForTest(int n) {
        watchersForTest = n;
    }

    /** How many PCs watch through this one. */
    public int getSpectatorCount() {
        SpectatorHost h = host;
        return h == null ? 0 : h.count();
    }

    public FcInfo getFcInfo() {
        return fcInfo;
    }

    // ------------------------------------------------------------------ rover work (2026-12-01)

    /** Whoever connected says the far end is a rover (its name is a rover's: Names.Kind.ROVER). */
    private volatile boolean roverNamed;

    /** Rover work: the far end's name is a rover's (Connection / MainWindow, when it connects by name). */
    public void setRoverNamed(boolean rover) {
        roverNamed = rover;
    }

    /** Rover work: something says the far end is a rover's Pi - its version ("-rover.M") or its name. */
    public boolean roverHint() {
        return roverNamed || telemetry.isRoverApp();
    }

    /**
     * Rover work: what this link drives or flies (ArduVehicle.resolve: the FC's MAV_TYPE, else the rover hint); null:
     * a rover's link whose FC isn't known yet. A drone's link with nothing known yet: COPTER, as before.
     */
    public ArduVehicle vehicle() {
        return ArduVehicle.resolve(fcInfo, roverHint());
    }

    /** What commands are judged by: the vehicle, or ROVER's rules while a rover's isn't known (the stricter). */
    ArduVehicle vehicleForCommands() {
        ArduVehicle v = vehicle();
        return v == null ? ArduVehicle.ROVER : v;
    }

    /**
     * Rover work: the connected vehicle drives (a rover or a boat, its FC's word or a rover's link not known yet counted
     * as not). A few volatile reads: safe on every RC tick from the joystick thread.
     */
    public boolean isGroundVehicle() {
        return vehicle() == ArduVehicle.ROVER;
    }

    /** The far end is a rover's Pi: its name or version says so, or its FC is a ground vehicle (whichever comes first). */
    boolean roverFarEnd() {
        return roverHint() || vehicle() == ArduVehicle.ROVER;
    }

    /**
     * Rover work: one rover packet to the far end in this session - RoverWire.ROVER_AIM or ROVER_SET, [id][payload],
     * unnumbered and once (RoverSets sends a ROVER_SET again until the rover answers it). False: no session, a watcher's
     * or a spectator's link, another id, or the far end isn't a rover's (a phone never gets them).
     */
    public boolean sendRover(byte id, byte[] payload) {
        if (id != de.droiddrone.rover.RoverWire.ROVER_AIM && id != de.droiddrone.rover.RoverWire.ROVER_SET) return false;
        if (spectator != null || watchOnly || !isConnected() || !roverFarEnd()) return false;
        try {
            UdpPacketData p = new UdpPacketData(id);
            if (payload != null) p.daos.write(payload);
            byte[] data = p.getData();
            socket.send(new DatagramPacket(data, data.length, remoteIp, remotePort));
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** The hello goes again this often until the rover's ROVER_STATE names its sequence number. */
    static final long ROVER_HELLO_EVERY_MS = 300;
    /** The session (sessionStarts) the hello is for; its sequence number (-1: none yet) and when it last went. */
    private volatile long roverHelloSession = -1;
    private volatile int roverHelloSeq = -1;
    private long roverHelloSentAt;
    /** The session whose hello the rover answered (-1: none): only this session's counts. */
    private volatile long roverHelloAnsweredIn = -1;
    private volatile java.util.function.Consumer<de.droiddrone.rover.RoverWire.State> roverStateSink;
    private volatile de.droiddrone.rover.RoverWire.State roverState;

    /**
     * Rover work (session thread, each turn while connected): ROVER_SET SET_HELLO = RoverWire.VERSION to a rover's Pi,
     * every {@link #ROVER_HELLO_EVERY_MS} until its ROVER_STATE says lastSetSeq = the hello's number - and again at the
     * start of every new session (each Connect answer). Without it the Pi takes no sticks from this PC: a PC without rover
     * support would send a copter's resting sticks (throttle 1000 = full reverse).
     */
    private void roverHelloTick(long now) {
        long session = sessionStarts.get();
        if (session != roverHelloSession) { // a new session: the Pi binds the hello to it
            roverHelloSeq = -1;
            roverHelloSession = session;
            roverHelloSentAt = 0;
        }
        if (!roverHello || roverHelloAnswered() || !roverFarEnd()) return;
        if (roverHelloSeq < 0) roverHelloSeq = nextRoverSeq(); // review A8: the session's first number, from the one source
        if (roverHelloSentAt != 0 && now - roverHelloSentAt < ROVER_HELLO_EVERY_MS) return;
        if (sendRover(de.droiddrone.rover.RoverWire.ROVER_SET, new de.droiddrone.rover.RoverWire.Set(roverHelloSeq,
                de.droiddrone.rover.RoverWire.SET_HELLO, de.droiddrone.rover.RoverWire.VERSION).encode())) {
            roverHelloSentAt = now;
        }
    }

    /**
     * Review A8: the last ROVER_SET number drawn on this link (1 - 0xFFFF; a random start per link, so a new link's
     * numbers don't look like an old one's).
     */
    private final java.util.concurrent.atomic.AtomicInteger roverSeqLast =
            new java.util.concurrent.atomic.AtomicInteger(1 + java.util.concurrent.ThreadLocalRandom.current().nextInt(0xFFFF));

    /**
     * Review A8 (rover work): the number for the next ROVER_SET on this link - the one source for the hello and every other
     * ROVER_SET (RoverSets draws from it): each newer than the last in 16-bit serial-number arithmetic, 0xFFFF wrapping to
     * 1, never 0 (a rover that took nothing yet says 0). Any thread.
     */
    public int nextRoverSeq() {
        while (true) {
            int last = roverSeqLast.get();
            int next = last >= 0xFFFF ? 1 : last + 1;
            if (roverSeqLast.compareAndSet(last, next)) return next;
        }
    }

    /** Rover work: the hello goes to a rover (the app: always). */
    private volatile boolean roverHello = true;

    /**
     * Rover work, tests only: false - this link never says hello, as a released app (without rover support) never does;
     * the rover then takes it as a watcher.
     */
    public void setRoverHello(boolean on) {
        roverHello = on;
    }

    /** Rover work: the rover answered this session's hello (its ROVER_STATE named the hello's number). */
    public boolean roverHelloAnswered() {
        long in = roverHelloAnsweredIn;
        return in >= 0 && in == sessionStarts.get(); // a new session (a reconnect) needs its own
    }

    /** Rover work: who gets each ROVER_STATE (on the link's session thread; must not block); null: nobody. */
    public void setRoverStateSink(java.util.function.Consumer<de.droiddrone.rover.RoverWire.State> sink) {
        roverStateSink = sink;
    }

    /** Rover work: the last ROVER_STATE from the rover, or null: none yet. */
    public de.droiddrone.rover.RoverWire.State getRoverState() {
        return roverState;
    }

    /** ROVER_STATE [0x48][payload], unnumbered: decoded, the hello's answer noted, handed on. */
    private void onRoverState(byte[] data) {
        de.droiddrone.rover.RoverWire.State s = data == null ? null : de.droiddrone.rover.RoverWire.State.decode(data, 1, data.length - 1);
        if (s == null) return;
        roverState = s;
        long session = roverHelloSession;
        int hello = roverHelloSeq;
        if (hello >= 0 && s.lastSetSeq == hello) roverHelloAnsweredIn = session;
        java.util.function.Consumer<de.droiddrone.rover.RoverWire.State> sink = roverStateSink;
        if (sink == null) return;
        try {
            sink.accept(s);
        } catch (RuntimeException e) {
            log("Rover state handler error: " + e);
        }
    }

    /** When a refusal for a ground vehicle was last logged: one line a second at most. */
    private volatile long groundRefusedSaidAt;

    private void refusedForGround(String what) {
        groundRefusedSaidAt = MonoClock.ms();
        log("Rover: " + what + " not sent - not for a ground vehicle."); // review A7: each refusal one line
    }

    public long getRcFramesSent() {
        return rcFramesSent.get();
    }

    public long getTelemetryPacketsReceived() {
        return telemetryPacketsReceived.get();
    }

    /** Longest pause between two RC frames sent since the last call, in ms (0 if fewer than two were sent). */
    public long takeMaxRcGapMs() {
        return maxRcGapNs.getAndSet(0) / 1_000_000;
    }

    /** Highest round trip since the last call, in ms (0 if no pong came back). */
    public long takeMaxPingMs() {
        return maxPingMs.getAndSet(0);
    }

    /** How long ago the last pong came back (pings go out 20 times a second), in ms; -1 before the first. */
    public long msSinceLastPong() {
        long last = lastPingTimestamp;
        return last == 0 ? -1 : MonoClock.ms() - last;
    }

    /** Longest pause between two telemetry packets received since the last call, in ms. */
    public long takeMaxTelemetryGapMs() {
        return maxTelemetryGapNs.getAndSet(0) / 1_000_000;
    }

    /** The Disconnect goes this often, this far apart (see {@link #close}). */
    static final int DISCONNECT_SENDS = 3;
    static final long DISCONNECT_GAP_MS = 20;

    /** Tells the Flight app we are leaving (it stops streaming), then closes the socket. */
    public void close() {
        if (!running) {
            if (socket != null) socket.close(); // start() may have stopped half way
            return;
        }
        try {
            if (isConnected()) {
                // 1.0.64: three times, 20 ms apart - it went once, unnumbered: lost, the phone streamed on to nobody
                // until its own 4 s timeout. On the caller's thread (the window's, never the sticks'): the port must
                // be free when this returns - the name service and a reconnect bind it at once
                byte[] bye = new UdpPacketData(UdpCommon.Disconnect).getData();
                for (int i = 0; i < DISCONNECT_SENDS; i++) {
                    if (i > 0) java.util.concurrent.locks.LockSupport.parkNanos(DISCONNECT_GAP_MS * 1_000_000L);
                    udpSender.sendPacket(bye);
                }
            }
        } catch (IOException e) {
            log("sendDisconnect error: " + e);
        }
        running = false;
        lastClosedPort = localPort;
        lastClosedAt = MonoClock.ms();
        SpectatorClient c = spectator;
        if (c != null) c.close();
        SpectatorHost h = host;
        if (h != null) h.close();
        if (udpSender != null) udpSender.close();
        if (receiverBuffer != null) receiverBuffer.close();
        if (socket != null) socket.close();
    }
}
