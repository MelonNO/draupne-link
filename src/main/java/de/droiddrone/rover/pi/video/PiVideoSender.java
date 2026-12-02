package de.droiddrone.rover.pi.video;

import de.droiddrone.common.Bytes;
import de.droiddrone.common.CaptureClock;
import de.droiddrone.common.Fec;
import de.droiddrone.common.FecSender;
import de.droiddrone.common.PacketIds;
import de.droiddrone.common.UdpCommon;
import de.droiddrone.common.UdpPacketData;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.concurrent.locks.LockSupport;

/**
 * The rover camera's pictures (AnnexB access units, passed through unchanged) sent to the PC as the phone sends its
 * encoder's: VideoInitialFrame [0][num][w i16][h i16][hevc u8][front u8][Annex-B parameter sets] (numbered: the link's
 * sender resends it until the PC has it), then each picture cut into KeyFrame/VideoFrame packets [1|2][frameNum i16]
 * [offset i32][size i32 on the first][data] of at most UdpCommon.packetLength bytes, with the parity the PC's video
 * profile asks for - XOR per group of 8 (VIDEO_PARITY_GROUP) or per frame (VIDEO_PARITY), or Reed-Solomon (Common's
 * FecSender, VIDEO_PARITY_RS) - and key frames twice in bad coverage mode. Wire-identical to the phone's Udp, so the PC
 * needs no change.
 *
 * <p>What a passed-through stream cannot do: a key frame can't be forced (KEY_FRAME_REQUEST resends the config and
 * notes the wait - the camera's own key-frame interval decides, {@link #keyFrameIntervalMs()}), the bitrate can't be
 * set (SET_BITRATE / ChangeBitRate are counted and ignored) and the codec is the camera's (the profile's "H.264 please"
 * is ignored; the config packet says which one comes, and the PC decodes that). FRAME_TIME goes as the phone's when
 * the profile asks; its picture age is only known with {@link #setCameraDelayMs}.
 *
 * <p>Threads: {@link #accessUnit} on the source's reader thread (never blocks: a mailbox); the packets leave on this
 * sender's own thread, paced as the phone paces them; the control calls from the link's thread.
 * <p>Latency: a picture waits in the mailbox only while the one before is still being sent. Its packets are spread
 * over at most half a frame time (plain) / one frame time (key; the phone uses three) at four / two times the stream's
 * bitrate, never slower; once a newer picture is waiting the rest goes at the plain-frame pace. At most
 * {@link #MAX_WAITING} pictures wait, none longer than {@link #MAX_WAIT_MS}; past that the waiting ones are dropped and
 * plain frames are skipped up to the next key frame (a decoder can't use them without the ones dropped) - a delay that
 * grows is never kept.
 */
public final class PiVideoSender implements AutoCloseable {
    /** Where the packets go: the link's sender (as UdpSender.sendPacket - a numbered packet gets its number there). */
    public interface PacketOut {
        void send(byte[] packet);
    }

    /**
     * More pictures than this waiting, or the oldest older than {@link #MAX_WAIT_MS}: they are dropped and plain frames
     * skipped up to the next key frame (see the class comment). Normally none or one waits; a few only behind a key
     * frame's two copies in bad coverage mode, and they drain at the plain-frame pace.
     */
    public static final int MAX_WAITING = 6;
    public static final long MAX_WAIT_MS = 250;
    /** Parity per group of this many packets (the PC's FrameAssembler.PARITY_GROUP). */
    static final int PARITY_GROUP = 8;
    /** A key frame's packets are spread over at most this many frame times (the phone: 3; latency first here). */
    static final int KEY_FRAME_TIMES = 1;
    /** In bad coverage mode, at about the bitrate, over at most this many (the phone: 10). */
    static final int KEY_FRAME_TIMES_WEAK = 3;

    private final PacketOut out;
    private final Object lock = new Object();
    private final ArrayDeque<AnnexB.AccessUnit> waiting = new ArrayDeque<>();
    private final Thread thread;
    private volatile boolean closed;

    // control state (link thread -> sender thread)
    private volatile boolean streaming;
    private volatile boolean configWanted;
    private volatile int profileFlags;
    private volatile int rsPlain, rsKey;
    private volatile boolean front;
    private volatile int defaultWidth = 1280, defaultHeight = 720;
    private volatile boolean paceKey = true, pacePlain = true;
    /** The camera's own delay, capture to its stream's output, ms; -1 = not known (FRAME_TIME says "unknown"). */
    private volatile int cameraDelayMs = -1;
    private final CaptureClock.PingEcho pingEcho = new CaptureClock.PingEcho();

    // sender thread state
    private final FecSender fec = new FecSender();
    private int frameNum;
    private boolean waitKey = true, restartNumbering = true;
    private volatile AnnexB.Codec codec;
    private final byte[][] params = new byte[3][];
    private byte[] config;
    private volatile int width, height;

    // measured
    private volatile long keyFrameIntervalMs = -1, keyFrameIntervalFrames = -1;
    private long lastKeyAtNs, framesSinceKey;
    private volatile long framesIn, framesSent, keyFramesSent, framesDropped, configsSent, keyRequests, bitrateRequestsIgnored;
    /** Of those dropped: for lateness only (behind a full mailbox or one too old - a sender that can't keep up). */
    private volatile long lateDrops;
    private volatile boolean keyFrameAwaited;
    private volatile long keyRequestedAtNs;
    private volatile long lastKeyWaitMs = -1;
    private volatile int fpsIn = 30, kbpsIn;
    private long windowStartNs, windowFrames, windowBytes;
    private volatile double waitMsAvg, sendMsAvg, waitMsMax, sendMsMax;
    private volatile String state = "waiting for StartVideo";

    public PiVideoSender(PacketOut out) {
        this.out = out;
        thread = new Thread(this::run, "piVideoSend");
        thread.setDaemon(true);
        thread.setPriority(Thread.MAX_PRIORITY);
        thread.start();
    }

    // ------------------------------------------------------------------ from the source (reader thread)

    /** A picture from the camera. Never blocks. */
    public void accessUnit(AnnexB.AccessUnit au) {
        framesIn++;
        countIn(au);
        synchronized (lock) {
            AnnexB.AccessUnit oldest = waiting.peek();
            if (waiting.size() >= MAX_WAITING || (oldest != null && au.closedNs - oldest.closedNs > MAX_WAIT_MS * 1_000_000L)) {
                framesDropped += waiting.size();
                lateDrops += waiting.size() + (au.keyFrame ? 0 : 1);
                waiting.clear();
                if (!au.keyFrame) {
                    framesDropped++;
                    waitKey = true; // the sender thread skips plain frames up to the next key frame
                    return;
                }
            }
            waiting.add(au);
            lock.notifyAll();
        }
    }

    /** The source started a new stream (ffmpeg restarted): plain frames up to its first key frame are useless. */
    public void sourceRestarted() {
        synchronized (lock) {
            framesDropped += waiting.size();
            waiting.clear();
            waitKey = true;
        }
    }

    // ------------------------------------------------------------------ from the PC (link thread)

    /** StartVideo: streaming from the next key frame (frame 1), the config first; again while streaming = the config again. */
    public void start() {
        if (streaming) {
            configWanted = true;
            return;
        }
        synchronized (lock) {
            waiting.clear();
            waitKey = true;
            restartNumbering = true;
            pingEcho.restart(); // a new session: its PC's clock may be another
            streaming = true;
            configWanted = true;
            state = "waiting for a key frame";
            lock.notifyAll();
        }
    }

    /**
     * The camera's own delay from capture to the first byte of a picture reaching the Pi, ms (to be measured on the
     * rover: a clock filmed and shown side by side). With it, FRAME_TIME (asked for by profile bit 8) carries that
     * plus the Pi's own hold, and the PC shows a glass-to-glass figure; without it (-1, the default) FRAME_TIME says
     * "not known" and the PC shows none - a figure without the camera's part would read too low.
     */
    public void setCameraDelayMs(int ms) {
        cameraDelayMs = ms;
    }

    /** The session ended (Disconnect, link lost): nothing more is sent. */
    public void stop() {
        streaming = false;
        state = "stopped";
        synchronized (lock) {
            waiting.clear();
        }
    }

    /** GetVideoConfig: the config again. */
    public void resendConfig() {
        configWanted = true;
        wake();
    }

    /** KEY_FRAME_REQUEST: the config again, and the wait for the camera's next key frame noted. */
    public void requestKeyFrame() {
        keyRequests++;
        if (!keyFrameAwaited) {
            keyFrameAwaited = true;
            keyRequestedAtNs = System.nanoTime();
        }
        configWanted = true;
        wake();
    }

    /** VIDEO_PROFILE's flags: 1 key frames twice, 2 parity per group, 4 H.264 wanted (ignored), 8 frame times, 16 RS parity understood. */
    public void setProfile(int flags) {
        profileFlags = flags & 0xFF;
    }

    /** VIDEO_FEC: RS parity packets a block of a plain / a key frame gets. */
    public void setFec(int plain, int key) {
        rsPlain = Math.max(0, Math.min(Fec.MAX_PARITY, plain));
        rsKey = Math.max(0, Math.min(Fec.MAX_PARITY, key));
    }

    /** The camera's size when its SPS can't be read (never seen on a real camera; the config packet must name one). */
    public void setDefaultSize(int w, int h) {
        defaultWidth = w;
        defaultHeight = h;
    }

    /**
     * The phone's pacing (on by default): a key frame's packets spread over up to a frame time, a plain frame's over
     * up to half of one at four times the bitrate (at least 4 Mbit/s). Off: each picture leaves as one burst - the
     * least delay, but a weak 4G uplink drops the ends of bursts (why the phone paces).
     */
    public void setPacing(boolean keyFrames, boolean plainFrames) {
        paceKey = keyFrames;
        pacePlain = plainFrames;
    }

    /** The config's "front camera" bit (the PC mirrors the picture): false for the rover's camera. */
    public void setFront(boolean f) {
        front = f;
    }

    /**
     * A packet from the PC, whole as it came (with its number if numbered): the video ones are acted on. A Ping is
     * noted for FRAME_TIME and left to the link (false).
     * @return true if it was a video packet
     */
    public boolean handle(byte[] d, int len) {
        if (d == null || len < 1) return false;
        byte name = d[0];
        if (name == UdpCommon.Ping) {
            // [10][toEndPoint u8][time i64]: its stamp's low half, as the phone's Udp.receiverRun notes it
            if (len >= 10) pingEcho.received(Bytes.readInt(d, 6) & 0xFFFFFFFFL, System.nanoTime());
            return false;
        }
        int p = UdpCommon.isPacketNumbered(name) ? 3 : 1;
        switch (name) {
            case UdpCommon.StartVideo -> start();
            case UdpCommon.GetVideoConfig -> resendConfig();
            case UdpCommon.Disconnect -> stop();
            case PacketIds.KEY_FRAME_REQUEST -> requestKeyFrame();
            case PacketIds.VIDEO_PROFILE -> setProfile(len > p ? d[p] : 0);
            case PacketIds.VIDEO_FEC -> {
                if (len >= p + 2) setFec(FecSender.parityOf(d[p]), FecSender.parityOf(d[p + 1]));
            }
            case PacketIds.SET_BITRATE, UdpCommon.ChangeBitRate -> bitrateRequestsIgnored++; // the camera's bitrate is its own
            default -> {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------ readouts

    /** "streaming H.265 1280x720 30 fps 1400 kbit/s", "waiting for a key frame", ... */
    public String state() {
        return state;
    }

    public boolean streaming() {
        return streaming;
    }

    /** The camera's key frames, the last interval: ms and pictures; -1 before two were seen. */
    public long keyFrameIntervalMs() {
        return keyFrameIntervalMs;
    }

    public long keyFrameIntervalFrames() {
        return keyFrameIntervalFrames;
    }

    /** A KEY_FRAME_REQUEST came and the camera's next key frame hasn't yet. */
    public boolean keyFrameAwaited() {
        return keyFrameAwaited;
    }

    /** How long the last KEY_FRAME_REQUEST waited for the camera's key frame, ms; -1 none yet. */
    public long lastKeyFrameWaitMs() {
        return lastKeyWaitMs;
    }

    public long framesIn() {
        return framesIn;
    }

    public long framesSent() {
        return framesSent;
    }

    public long keyFramesSent() {
        return keyFramesSent;
    }

    /** Pictures not sent: before the first key frame, behind a full mailbox, or skipped up to a key frame. */
    public long framesDropped() {
        return framesDropped;
    }

    /** Pictures dropped because the sender fell behind (MAX_WAITING, MAX_WAIT_MS): a starved CPU, a stalled link. */
    public long lateDrops() {
        return lateDrops;
    }

    public long configsSent() {
        return configsSent;
    }

    public long keyFrameRequests() {
        return keyRequests;
    }

    public long bitrateRequestsIgnored() {
        return bitrateRequestsIgnored;
    }

    public int fpsIn() {
        return fpsIn;
    }

    public int kbpsIn() {
        return kbpsIn;
    }

    /** The codec of the stream sent, null before the first picture. */
    public AnnexB.Codec codec() {
        return codec;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    /** Mean / highest ms a picture waited in the mailbox (closed by the parser -> its first packet out). */
    public double waitMsAvg() {
        return waitMsAvg;
    }

    public double waitMsMax() {
        return waitMsMax;
    }

    /** Mean / highest ms from a picture's first packet to its last (the pacing). */
    public double sendMsAvg() {
        return sendMsAvg;
    }

    public double sendMsMax() {
        return sendMsMax;
    }

    @Override
    public void close() {
        closed = true;
        streaming = false;
        wake();
        thread.interrupt();
    }

    // ------------------------------------------------------------------ the sender thread

    private void wake() {
        synchronized (lock) {
            lock.notifyAll();
        }
    }

    private void run() {
        while (!closed) {
            AnnexB.AccessUnit au;
            synchronized (lock) {
                while (!closed && waiting.isEmpty() && !(configWanted && streaming && config != null)) {
                    try {
                        lock.wait(200);
                    } catch (InterruptedException e) {
                        if (closed) return;
                    }
                }
                if (closed) return;
                au = waiting.poll();
            }
            try {
                if (au != null) take(au);
                if (configWanted && streaming && config != null) sendConfig();
                if (au != null && streaming) sendPicture(au);
            } catch (IOException | RuntimeException e) {
                state = "send error: " + e;
            }
        }
    }

    /** Parameter sets and codec of a picture taken in; a change starts a new stream at the PC. */
    private void take(AnnexB.AccessUnit au) {
        boolean changed = codec != au.codec;
        codec = au.codec;
        if (au.hasParameterSets) {
            for (byte[] nal : nals(au.data)) {
                int slot = paramSlot(codec, nal);
                if (slot >= 0 && !Arrays.equals(params[slot], nal)) {
                    params[slot] = nal;
                    changed = true;
                }
            }
        }
        if (changed) {
            byte[] c = buildConfig();
            if (c != null && !Arrays.equals(c, config)) {
                boolean had = config != null;
                config = c;
                SpsInfo s = SpsInfo.parse(codec, codec == AnnexB.Codec.H265 ? params[1] : params[0]);
                width = s != null ? s.width : defaultWidth;
                height = s != null ? s.height : defaultHeight;
                configWanted = true;
                if (had) {
                    // new parameter sets: a new stream for the PC, from its first key frame (number 1)
                    synchronized (lock) {
                        waitKey = true;
                        restartNumbering = true;
                    }
                }
            }
        }
        if (au.keyFrame) {
            long now = au.closedNs;
            if (lastKeyAtNs != 0) {
                keyFrameIntervalMs = (now - lastKeyAtNs) / 1_000_000L;
                keyFrameIntervalFrames = framesSinceKey;
            }
            lastKeyAtNs = now;
            framesSinceKey = 0;
            if (keyFrameAwaited) {
                lastKeyWaitMs = (now - keyRequestedAtNs) / 1_000_000L;
                keyFrameAwaited = false;
            }
        }
        framesSinceKey++;
    }

    private void sendConfig() throws IOException {
        configWanted = false;
        UdpPacketData p = new UdpPacketData(UdpCommon.VideoInitialFrame);
        p.daos.writeShort(width);
        p.daos.writeShort(height);
        p.daos.writeBoolean(codec == AnnexB.Codec.H265);
        p.daos.writeBoolean(front);
        p.daos.write(config);
        out.send(p.getData());
        configsSent++;
    }

    private void sendPicture(AnnexB.AccessUnit au) throws IOException {
        synchronized (lock) {
            if (waitKey && au.keyFrame) waitKey = false;
            if (waitKey || config == null) {
                framesDropped++; // counted under the lock: the reader thread counts here too
                return;
            }
        }
        byte[] data = au.data;
        if (au.keyFrame && !au.hasParameterSets) data = withParameterSets(data); // each key frame decodable on its own
        boolean restart;
        synchronized (lock) {
            restart = restartNumbering && au.keyFrame;
            if (restart) restartNumbering = false;
        }
        if (restart) {
            frameNum = 0;
            sendConfig(); // right ahead of frame 1, as the phone's stream start
        }
        if (frameNum >= Short.MAX_VALUE) frameNum = 1;
        frameNum++;
        long startNs = System.nanoTime();
        double waitMs = (startNs - au.closedNs) / 1e6;
        int flags = profileFlags;
        boolean twice = (flags & 1) != 0, groups = (flags & 2) != 0, rsOk = (flags & 16) != 0;
        int rs = rsOk && twice ? (au.keyFrame ? rsKey : rsPlain) : 0;
        int copies = au.keyFrame && twice && rs == 0 ? 2 : 1;
        if ((flags & 8) != 0) sendFrameTime(frameNum, au);
        for (int c = 0; c < copies && streaming; c++) {
            if (c > 0 && newerKeyFrameWaiting()) break; // as the phone: no second copy once a newer key frame waits
            sendFragments(au.keyFrame ? UdpCommon.KeyFrame : UdpCommon.VideoFrame, data, au.keyFrame, frameNum,
                    twice, groups, c == 0 ? rs : 0);
        }
        framesSent++;
        if (au.keyFrame) keyFramesSent++;
        double sendMs = (System.nanoTime() - startNs) / 1e6;
        waitMsAvg = waitMsAvg == 0 ? waitMs : waitMsAvg * 0.95 + waitMs * 0.05;
        sendMsAvg = sendMsAvg == 0 ? sendMs : sendMsAvg * 0.95 + sendMs * 0.05;
        waitMsMax = Math.max(waitMsMax, waitMs);
        sendMsMax = Math.max(sendMsMax, sendMs);
        state = "streaming " + (codec == AnnexB.Codec.H265 ? "H.265 " : "H.264 ") + width + "x" + height + " " + fpsIn + " fps "
                + kbpsIn + " kbit/s";
    }

    /**
     * FRAME_TIME [0x53][frameNum i16][captureToSendMs u16][pingEcho u32][pingHoldMs u16] right ahead of the frame's
     * first packet, as the phone's Udp.sendFrameTime: the picture's age (the camera's delay, when known, and the Pi's
     * hold since its first byte came) and the last Ping taken.
     */
    private void sendFrameTime(int num, AnnexB.AccessUnit au) {
        long now = System.nanoTime();
        int cam = cameraDelayMs;
        int age = cam < 0 ? CaptureClock.UNKNOWN : (int) Math.min(CaptureClock.MAX_MS, cam + Math.max(0, now - au.firstByteNs) / 1_000_000L);
        long ping = pingEcho.at(now);
        int hold = CaptureClock.PingEcho.holdMs(ping);
        byte[] d = new byte[11];
        d[0] = PacketIds.FRAME_TIME;
        d[1] = (byte) (num >> 8);
        d[2] = (byte) num;
        d[3] = (byte) (age >> 8);
        d[4] = (byte) age;
        Bytes.putInt(d, 5, (int) CaptureClock.PingEcho.echo(ping));
        d[9] = (byte) (hold >> 8);
        d[10] = (byte) hold;
        out.send(d);
    }

    private boolean newerKeyFrameWaiting() {
        synchronized (lock) {
            for (AnnexB.AccessUnit a : waiting) if (a.keyFrame) return true;
        }
        return false;
    }

    private boolean pictureWaiting() {
        synchronized (lock) {
            return !waiting.isEmpty();
        }
    }

    /**
     * A frame's packets, as the phone's Udp.sendFragments: with parity (withParity = bad coverage mode) per group of
     * 8 or per frame, or rs RS parity packets behind each block in place of the XOR.
     */
    private void sendFragments(byte type, byte[] buf, boolean keyFrame, int num, boolean withParity, boolean groups, int rs)
            throws IOException {
        int size = buf.length;
        int rsPackets = withParity && rs > 0 ? fec.begin(buf, size, num, keyFrame, rs) : 0;
        int packets = Math.max(1, (size + UdpCommon.packetLength - 1) / UdpCommon.packetLength) + rsPackets;
        long gapNs = gapNs(packets, keyFrame, withParity || groups);
        long fastGapNs = gapNs(packets, false, false);
        byte[] parity = withParity && rsPackets == 0 ? new byte[UdpCommon.packetLength - 9] : null;
        boolean parityUsed = false;
        int offset = 0, packet = 0;
        long due = System.nanoTime(); // each packet's time: a late wake (a coarse timer) is caught up, never added up
        while (offset < size && streaming) {
            UdpPacketData p = new UdpPacketData(type);
            p.daos.writeShort(num);
            p.daos.writeInt(offset);
            int header = 9;
            if (offset == 0) {
                p.daos.writeInt(size);
                header += 4;
            }
            int n = Math.min(UdpCommon.packetLength - header, size - offset);
            p.daos.write(buf, offset, n);
            if (parity != null) {
                for (int i = 0; i < n; i++) parity[i] ^= buf[offset + i];
                parityUsed = true;
            }
            offset += n;
            out.send(p.getData());
            packet++;
            if (parity != null && groups && (packet % PARITY_GROUP == 0 || offset >= size)) {
                UdpPacketData q = new UdpPacketData(PacketIds.VIDEO_PARITY_GROUP);
                q.daos.writeShort(num);
                q.daos.writeInt(size);
                q.daos.writeByte(keyFrame ? 1 : 0);
                q.daos.writeByte((packet - 1) / PARITY_GROUP);
                q.daos.write(parity, 0, parity.length);
                out.send(q.getData());
                Arrays.fill(parity, (byte) 0);
                parityUsed = false;
            }
            int block = rsPackets > 0 ? fec.blockEndingAt(packet - 1) : -1;
            if (block >= 0) {
                int length = fec.encode(block);
                for (int i = 0; i < fec.m(); i++) {
                    due += pictureWaiting() ? Math.min(gapNs, fastGapNs) : gapNs;
                    waitUntil(due);
                    out.send(Arrays.copyOf(fec.packet(i), length));
                }
            }
            if (offset < size) {
                due += pictureWaiting() ? Math.min(gapNs, fastGapNs) : gapNs;
                waitUntil(due);
            }
        }
        if (parity != null && !groups && parityUsed) {
            UdpPacketData q = new UdpPacketData(PacketIds.VIDEO_PARITY);
            q.daos.writeShort(num);
            q.daos.writeInt(size);
            q.daos.writeByte(keyFrame ? 1 : 0);
            q.daos.write(parity, 0, parity.length);
            out.send(q.getData());
        }
    }

    /** The phone's packetGapNs, with the stream's measured bitrate as the target and shorter key frame spreads. */
    private long gapNs(int packets, boolean keyFrame, boolean weak) {
        long frameNs = 1_000_000_000L / Math.max(1, fpsIn);
        long rate = Math.max(100_000L, kbpsIn * 1000L);
        long bits = UdpCommon.packetLength * 8L * 1_000_000_000L;
        if (packets <= 2 || !(keyFrame ? paceKey : pacePlain)) return 0;
        if (keyFrame && weak) {
            long gap = bits / Math.max(150_000L, rate * 5 / 4);
            long fastest = bits / Math.max(1_000_000L, 2L * rate);
            long spread = frameNs * KEY_FRAME_TIMES_WEAK / packets;
            return Math.max(200_000L, Math.max(fastest, Math.min(gap, spread)));
        }
        long gap = bits / (keyFrame ? Math.max(1_000_000L, 2L * rate) : Math.max(4_000_000L, 4L * rate));
        long spread = keyFrame ? frameNs * KEY_FRAME_TIMES / packets : frameNs / 2 / packets;
        return Math.max(200_000L, Math.min(gap, spread));
    }

    /** Parks until then (System.nanoTime); at once if that has passed. */
    private static void waitUntil(long dueNs) {
        long ns = dueNs - System.nanoTime();
        if (ns > 0) LockSupport.parkNanos(Math.min(ns, 5_000_000L));
    }

    /** The stream's frame rate and bitrate, over windows of a second (reader thread). */
    private void countIn(AnnexB.AccessUnit au) {
        long now = au.closedNs;
        if (windowStartNs == 0) windowStartNs = now;
        windowFrames++;
        windowBytes += au.data.length;
        long span = now - windowStartNs;
        if (span >= 1_000_000_000L) {
            fpsIn = (int) Math.max(1, Math.round(windowFrames * 1e9 / span));
            kbpsIn = (int) (windowBytes * 8L * 1_000_000L / span);
            windowFrames = 0;
            windowBytes = 0;
            windowStartNs = now;
        }
    }

    // ------------------------------------------------------------------ Annex-B helpers

    private byte[] buildConfig() {
        int n = codec == AnnexB.Codec.H265 ? 3 : 2;
        int len = 0;
        for (int i = 0; i < n; i++) {
            if (params[i] == null) return null;
            len += 4 + params[i].length;
        }
        byte[] c = new byte[len];
        int p = 0;
        for (int i = 0; i < n; i++) {
            c[p + 3] = 1;
            System.arraycopy(params[i], 0, c, p + 4, params[i].length);
            p += 4 + params[i].length;
        }
        return c;
    }

    private byte[] withParameterSets(byte[] au) {
        if (config == null) return au;
        byte[] d = new byte[config.length + au.length];
        System.arraycopy(config, 0, d, 0, config.length);
        System.arraycopy(au, 0, d, config.length, au.length);
        return d;
    }

    /** The slot of a parameter set NAL: H.264 SPS 0, PPS 1; H.265 VPS 0, SPS 1, PPS 2; -1 for any other NAL. */
    static int paramSlot(AnnexB.Codec codec, byte[] nal) {
        if (nal.length < 2) return -1;
        if (codec == AnnexB.Codec.H264) {
            int t = nal[0] & 0x1F;
            return t == 7 ? 0 : t == 8 ? 1 : -1;
        }
        int t = (nal[0] >> 1) & 0x3F;
        return t >= 32 && t <= 34 ? t - 32 : -1;
    }

    /** The NAL units of an access unit as AnnexB writes it (4-byte start codes), without them. */
    static java.util.List<byte[]> nals(byte[] au) {
        java.util.List<byte[]> list = new java.util.ArrayList<>();
        int start = -1;
        for (int i = 0; i + 3 < au.length; i++) {
            if (au[i] == 0 && au[i + 1] == 0 && au[i + 2] == 0 && au[i + 3] == 1) {
                if (start >= 0) list.add(Arrays.copyOfRange(au, start, i));
                start = i + 4;
                i += 3;
            }
        }
        if (start >= 0 && start <= au.length) list.add(Arrays.copyOfRange(au, start, au.length));
        return list;
    }
}
