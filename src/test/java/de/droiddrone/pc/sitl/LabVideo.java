package de.droiddrone.pc.sitl;

import de.droiddrone.common.PacketIds;
import de.droiddrone.common.UdpCommon;
import de.droiddrone.pc.fleet.LabCameraView;
import de.droiddrone.pc.fleet.LabGround;
import de.droiddrone.pc.video.H264Encoder;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.SocketAddress;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Supplier;

/**
 * The SITL lab's video made on the PC (2026-11-24, the pilot: the picture lagged the OSD by most of a second - the
 * emulator's software H.265 encoder held a dozen frames): the phone drone's link stays the phone app's (its session,
 * sticks, telemetry, flight controller), but its video is swapped in the lab's relay ({@link PhoneRelay}) for the real
 * ground drawn from its SITL drone's pose ({@link LabCameraView}) and encoded here (H.264, the virtual drones' encoder).
 * <ul>
 *   <li>The phone's {@code VideoInitialFrame} keeps its number (numbered and acknowledged in a pilot session: DRAUPNE
 *       Link's acks still match) and gets this stream's size and config instead; a key frame follows at once.</li>
 *   <li>The phone's frames, XOR / RS parity and FRAME_TIME are dropped; this stream's frames go to every PC socket the
 *       phone was sending video to (the pilot's link, an observer's).</li>
 *   <li>DRAUPNE Link's KEY_FRAME_REQUEST and GetVideoConfig go on to the phone as ever, and make the next frame here a key
 *       frame. To an observer (its config unnumbered) the config goes again ahead of every key frame, as the phone's.</li>
 * </ul>
 * Not swapped: the phone's own overwatch preview and clips (its encoders, its grey picture).
 */
final class LabVideo implements AutoCloseable {
    /** Sends a datagram to a DRAUPNE Link socket (the relay's front socket). */
    interface Out {
        void send(byte[] data, SocketAddress pc) throws IOException;
    }

    static final int FPS = 30, BIT_RATE = 4_000_000;
    /** A PC socket that saw the phone's video within this long still gets this stream's. */
    static final long ACTIVE_MS = 1500;

    private final LabCameraView view;
    private final Supplier<SitlCamera.Pose> pose;
    private final Out out;
    private final Thread thread;
    private final Object lock = new Object();
    private final Map<SocketAddress, Dest> dests = new ConcurrentHashMap<>();
    private H264Encoder enc; // under lock
    private BufferedImage img;
    private int frameNum; // under lock: 0 = a restarted stream (its key frame is 1)
    private volatile boolean keyWanted = true, open = true;
    private volatile long frames;

    /** One PC socket the phone sends video to. */
    private static final class Dest {
        volatile long seenAt;
        volatile boolean numbered; // its config came numbered: the pilot's session (never sent a config of our own)
    }

    LabVideo(String name, Supplier<SitlCamera.Pose> pose, LabGround ground, Out out) {
        this.view = new LabCameraView(name, ground);
        this.pose = pose;
        this.out = out;
        thread = new Thread(this::run, "labVideo-" + name);
        thread.setDaemon(true);
        thread.start();
    }

    /** The other drones to draw in the picture: each {north, east, height, roll, pitch, heading}. */
    void showOthers(Supplier<List<double[]>> others) {
        view.setOthers(others);
    }

    long frames() {
        return frames;
    }

    /**
     * A datagram from the phone to DRAUPNE Link's socket pc: what to forward instead (the config rewritten), the
     * same, or null (the phone's own video: dropped).
     */
    byte[] fromPhone(byte[] d, int len, SocketAddress pc) {
        if (len < 1) return java.util.Arrays.copyOf(d, len);
        byte type = d[0];
        // a socket that had a video config stays live while the phone talks to it at all (its telemetry never stops):
        // with the phone's own video as the sign (a few grey pictures a second, in bursts) this stream stopped and
        // started, DRAUPNE Link asked for the stream again and again, and each restart held up the phone (2026-11-24)
        Dest known = dests.get(pc);
        if (known != null) known.seenAt = System.currentTimeMillis();
        if (type == UdpCommon.VideoInitialFrame && len >= 7) {
            int num = ((d[1] & 0xff) << 8) | (d[2] & 0xff);
            int w = ((d[3] & 0xff) << 8) | (d[4] & 0xff), h = ((d[5] & 0xff) << 8) | (d[6] & 0xff);
            Dest dest = dests.computeIfAbsent(pc, k -> new Dest());
            dest.seenAt = System.currentTimeMillis();
            dest.numbered = num != 0;
            try {
                byte[] config;
                int ew, eh;
                synchronized (lock) {
                    // one size for the session (the first config's): an observer's smaller config made it again each time
                    H264Encoder e = enc != null ? enc : encoderFor(w, h);
                    config = e.config();
                    ew = e.width();
                    eh = e.height();
                    frameNum = 0; // a restarted stream: its key frame is 1
                }
                keyWanted = true;
                return configPacket(num, ew, eh, config);
            } catch (IOException | RuntimeException e) {
                return java.util.Arrays.copyOf(d, len); // no encoder here: the phone's own config (its video is dropped anyway)
            }
        }
        if (type == UdpCommon.VideoFrame || type == UdpCommon.KeyFrame || type == PacketIds.VIDEO_PARITY_GROUP
                || type == PacketIds.VIDEO_PARITY_RS || type == PacketIds.FRAME_TIME) {
            return null;
        }
        return java.util.Arrays.copyOf(d, len);
    }

    /** A datagram from DRAUPNE Link to the phone (forwarded as it is): a key frame or the config asked for. */
    void fromPc(byte[] d, int len) {
        if (len >= 1 && (d[0] == PacketIds.KEY_FRAME_REQUEST || d[0] == UdpCommon.GetVideoConfig)) keyWanted = true;
    }

    /** The encoder for w x h (made again at another size), under lock. */
    private H264Encoder encoderFor(int w, int h) throws IOException {
        w = Math.max(16, w) & ~1;
        h = Math.max(16, h) & ~1;
        if (enc == null || enc.width() != w || enc.height() != h) {
            if (enc != null) enc.close();
            enc = new H264Encoder(w, h, FPS, BIT_RATE);
            img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        }
        return enc;
    }

    static byte[] configPacket(int num, int w, int h, byte[] config) {
        ByteArrayOutputStream b = new ByteArrayOutputStream(16 + config.length);
        try (DataOutputStream o = new DataOutputStream(b)) {
            o.writeByte(UdpCommon.VideoInitialFrame);
            o.writeShort(num);
            o.writeShort(w);
            o.writeShort(h);
            o.writeBoolean(false); // H.264
            o.writeBoolean(false); // the back camera
            o.write(config);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return b.toByteArray();
    }

    private void run() {
        long next = System.nanoTime();
        while (open) {
            long now = System.currentTimeMillis();
            List<Map.Entry<SocketAddress, Dest>> live = dests.entrySet().stream().filter(e -> now - e.getValue().seenAt < ACTIVE_MS).toList();
            if (live.isEmpty()) { // nobody gets the phone's video: nothing to make
                LockSupport.parkNanos(50_000_000L);
                next = System.nanoTime();
                continue;
            }
            try {
                synchronized (lock) {
                    if (enc != null) frame(live, now);
                }
            } catch (IOException | RuntimeException e) {
                // one picture lost; the next tries again
            }
            next += 1_000_000_000L / FPS;
            long wait = next - System.nanoTime();
            if (wait > 0) LockSupport.parkNanos(wait);
            else next = System.nanoTime(); // behind: no catching up in a burst
        }
    }

    /** One picture: drawn, encoded, sent to each live socket (under lock). */
    private void frame(List<Map.Entry<SocketAddress, Dest>> live, long now) throws IOException {
        SitlCamera.Pose p = pose.get();
        view.render(img, p.north(), p.east(), p.alt(), p.rollDeg(), p.pitchDeg(), p.headingDeg(), now);
        int[] px = ((DataBufferInt) img.getRaster().getDataBuffer()).getData();
        boolean key = keyWanted || frameNum == 0;
        keyWanted = false;
        for (H264Encoder.Packet pk : enc.encode(px, key)) {
            frameNum = frameNum == 0 ? 1 : frameNum >= Short.MAX_VALUE ? 2 : frameNum + 1; // the phone wraps to 2 (pc.26)
            for (Map.Entry<SocketAddress, Dest> e : live) {
                if (pk.keyFrame() && !e.getValue().numbered) out.send(configPacket(0, enc.width(), enc.height(), enc.config()), e.getKey());
                for (byte[] f : fragments(pk.keyFrame() ? UdpCommon.KeyFrame : UdpCommon.VideoFrame, pk.data(), frameNum)) out.send(f, e.getKey());
            }
            frames++;
        }
    }

    /** A frame's packets as the phone sends them: [type][frameNum i16][offset i32][size i32 on the first][bytes]. */
    static List<byte[]> fragments(byte type, byte[] data, int frameNum) {
        List<byte[]> outList = new java.util.ArrayList<>();
        int offset = 0;
        do {
            int header = offset == 0 ? 11 : 7;
            int n = Math.min(UdpCommon.packetLength - header, data.length - offset);
            ByteArrayOutputStream b = new ByteArrayOutputStream(header + n);
            try (DataOutputStream o = new DataOutputStream(b)) {
                o.writeByte(type);
                o.writeShort(frameNum);
                o.writeInt(offset);
                if (offset == 0) o.writeInt(data.length);
                o.write(data, offset, n);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            outList.add(b.toByteArray());
            offset += n;
        } while (offset < data.length);
        return outList;
    }

    @Override
    public void close() {
        open = false;
        thread.interrupt();
        synchronized (lock) {
            if (enc != null) enc.close();
            enc = null;
        }
    }
}
