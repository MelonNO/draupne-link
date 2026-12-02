package de.droiddrone.rover.pi.video;

import de.droiddrone.common.Observe;
import de.droiddrone.common.ObserveGate;
import de.droiddrone.common.UdpCommon;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.function.Consumer;

/**
 * OBSERVATION of the rover, as a phone gives it (Observe, ObserveGate; phone app pc.37 on): other PCs' observer tiles
 * send OBSERVE to the rover's link port once a second and get the small H.264 stream - never a session, never sticks.
 * The same rules as the phone's: refused while a pilot is connected (or was heard within ObserveGate.AFTER_PILOT_MS,
 * unless it is that very PC back at its grid), while the Pixhawk isn't known DISARMED, and while the rover is in
 * overwatch or deep sleep; at most {@link Observe#MAX_OBSERVERS}; an observer silent for
 * {@link Observe#OBSERVER_EXPIRES_MS} is dropped; one stream for all of them, the biggest any asks (the grid's 640x360
 * at 15 fps 1 Mbit/s, or 720p for a selected tile). The observation ends for all of them (told why) when a pilot
 * connects, the rover is not known disarmed, or it leaves normal power.
 *
 * <p>The stream: the camera's pictures re-encoded ({@link Transcoder}, the observers' size, frame rate and bitrate),
 * sent as the phone sends its observers' - VideoInitialFrame (its number left 0), KeyFrame / VideoFrame with a parity
 * per group of packets, key frames once - to each observer's address from the link's port; the observer record
 * ({@link Observe#RECORD}: where the rover is and which way it looks) five times a second, and FcInfo once a second
 * (each tile's OSD reads the Pixhawk's records only knowing it). No sound (the rover has none).
 *
 * <p>Threads: {@link #onPacket} on the link's receive thread (never blocks: the answer is one datagram); {@link #tick}
 * on the Pi's state thread; the pictures on the camera's and the transcoder's threads.
 */
public final class ObserverTiles implements AutoCloseable {
    /** What the Pi's core gives the observation (PiLink and the parts; tests: a made-up one). */
    public interface Link {
        /** The link key: an OBSERVE with another is dropped. */
        String key();

        /** A whole packet from the link's port to there. */
        void sendTo(InetSocketAddress to, byte[] packet);

        boolean pilotConnected();

        /** ms since the pilot's last packet (a large number: none heard). */
        long pilotSilentMs();

        /** The address of the PC the rover last had a pilot session with, or null. */
        InetAddress lastPilotIp();

        boolean disarmedKnown();

        /** Not in overwatch or deep sleep (standby counts as normal: an observer is somebody watching). */
        boolean normalPower();

        boolean overwatching();

        /** The FcInfo packet as the pilot gets it (PiLink.fcInfoPacket), or null before the Pixhawk is known. */
        byte[] fcInfoPacket();

        /** The observer record now, or null without a position. */
        Observe.Position position();
    }

    private final Link link;
    private final RtspSource camera;
    private final Transcoder.Options small;
    private final Observe.Observers<InetSocketAddress> table = new Observe.Observers<>(Observe.MAX_OBSERVERS);
    private final Consumer<AnnexB.AccessUnit> tap = this::fromCamera;
    private Consumer<String> log = s -> {};

    // under this
    private volatile InetSocketAddress[] targets = new InetSocketAddress[0];
    private PiVideoSender sender;
    private Transcoder transcoder;
    private Observe.Request applied;
    private long recordAt, fcInfoAt;
    private volatile boolean streaming;

    /**
     * @param camera the camera's stream (its pictures are tapped while observers watch)
     * @param small  the re-encoder's ffmpeg and encoder (the Pi's: libx264)
     */
    public ObserverTiles(Link link, RtspSource camera, Transcoder.Options small) {
        this.link = link;
        this.camera = camera;
        this.small = small;
    }

    public void log(Consumer<String> l) {
        log = l == null ? s -> {} : l;
    }

    /** Somebody observes (for the standby rule: the camera's stream stays open). */
    public boolean watched() {
        synchronized (this) {
            return !table.isEmpty();
        }
    }

    public int observers() {
        synchronized (this) {
            return table.size();
        }
    }

    /** The stream to the observers is running. */
    public boolean streaming() {
        return streaming;
    }

    /** The observers' transcoder now (tests), or null. */
    public synchronized Transcoder transcoder() {
        return transcoder;
    }

    /**
     * A packet that came to the link's port from outside the session (the link's receive thread).
     * @return true: an OBSERVE or OBSERVE_STOP (handled here, whatever the answer)
     */
    public boolean onPacket(byte[] d, int len, InetSocketAddress from) {
        if (d == null || len < 1 || (d[0] != Observe.OBSERVE && d[0] != Observe.STOP)) return false;
        String k = Observe.keyOf(d, len);
        if (k == null || !k.equals(link.key())) return true; // another key: dropped without a word
        long now = now();
        if (d[0] == Observe.STOP) {
            boolean was;
            synchronized (this) {
                was = table.remove(from);
                refreshTargets();
            }
            if (was) log.accept("observer " + from.getAddress().getHostAddress() + " left");
            answer(from, Observe.STOPPED);
            return true;
        }
        Observe.Request r = Observe.decodeRequest(d, len);
        if (r == null) return true;
        int state = ObserveGate.request(link.pilotConnected(), link.pilotSilentMs(), from.getAddress().equals(link.lastPilotIp()),
                link::disarmedKnown, link.normalPower(), link.overwatching());
        boolean added = false;
        if (state == Observe.STREAMING) {
            synchronized (this) {
                added = !table.who().contains(from);
                state = table.onRequest(from, r, now);
                if (state != Observe.STREAMING) added = false;
                refreshTargets();
            }
        }
        if (added) log.accept("observer " + from.getAddress().getHostAddress() + " watches (" + r.width + "x" + r.height + ")");
        answer(from, state);
        if (state == Observe.STREAMING && r.videoConfig()) {
            PiVideoSender s;
            synchronized (this) {
                s = sender;
            }
            if (s != null) s.resendConfig(); // and the small stream's next key frame comes within its second
        }
        return true;
    }

    /** The Pi's state thread, several times a second: expiry, the end rules, the picture they want, the records. */
    public void tick(long now) {
        List<InetSocketAddress> ended = null;
        int endState = Observe.STREAMING;
        Observe.Request want;
        synchronized (this) {
            for (InetSocketAddress gone : table.expire(now)) log.accept("observer " + gone.getAddress().getHostAddress() + " went silent");
            if (!table.isEmpty()) {
                endState = ObserveGate.ended(link.pilotConnected(), link.disarmedKnown(), link.normalPower(), link.overwatching());
                if (endState != Observe.STREAMING) ended = table.clear();
            }
            refreshTargets();
            want = table.wanted();
            if (want == null) {
                stopStream();
            } else {
                apply(want);
            }
        }
        if (ended != null) {
            log.accept("observation ended: " + Observe.stateName(endState));
            for (InetSocketAddress who : ended) answer(who, endState);
        }
        if (want != null) records(now);
    }

    // ------------------------------------------------------------------ the stream (under this)

    private void apply(Observe.Request want) {
        if (applied != null && applied.width == want.width && applied.height == want.height && applied.fps == want.fps
                && applied.maxKbps == want.maxKbps && transcoder != null && transcoder.running()) return;
        applied = want;
        if (sender == null) {
            sender = new PiVideoSender(this::toObservers);
            sender.setProfile(2); // a parity per group, key frames once: the phone's observers' profile
            sender.start();
            camera.addPictureListener(tap);
            streaming = true;
            log.accept("observation: streaming to observers");
        }
        if (transcoder != null) transcoder.close();
        transcoder = null; // made at the next camera picture (its codec known then)
    }

    private void stopStream() {
        if (sender == null) return;
        camera.removePictureListener(tap);
        if (transcoder != null) transcoder.close();
        transcoder = null;
        sender.close();
        sender = null;
        applied = null;
        streaming = false;
        log.accept("observation: nobody watches now");
    }

    /** A camera picture (the camera's reader thread): into the observers' transcoder, made for its codec. */
    private void fromCamera(AnnexB.AccessUnit au) {
        Transcoder t;
        synchronized (this) {
            if (applied == null || sender == null) return;
            t = transcoder;
            if (t == null || !t.running() || t.inputCodec() != au.codec) {
                if (t != null) t.close();
                Observe.Request a = applied;
                int w = Math.max(16, a.width / 2 * 2), h = Math.max(16, a.height / 2 * 2);
                VideoAsk.Small spec = new VideoAsk.Small(w, h, a.fps, a.maxKbps);
                Transcoder.Options o = new Transcoder.Options();
                o.ffmpeg = small.ffmpeg;
                o.encoder = small.encoder;
                o.keyFrameSeconds = small.keyFrameSeconds;
                o.log = log;
                int fps = camera.fps();
                o.inputFps = fps > 0 ? fps : small.inputFps;
                PiVideoSender s = sender;
                t = new Transcoder(o, spec, au.codec, s::accessUnit);
                transcoder = t;
            }
        }
        t.feed(au);
    }

    private void toObservers(byte[] packet) {
        for (InetSocketAddress to : targets) link.sendTo(to, packet);
    }

    private void refreshTargets() {
        targets = table.who().toArray(new InetSocketAddress[0]);
    }

    // ------------------------------------------------------------------ records and answers

    private void records(long now) {
        if (now - recordAt >= de.droiddrone.common.ObservePace.RECORD_EVERY_MS) {
            recordAt = now;
            Observe.Position p = link.position();
            if (p != null) {
                try {
                    ByteArrayOutputStream b = new ByteArrayOutputStream();
                    DataOutputStream out = new DataOutputStream(b);
                    out.writeByte(UdpCommon.TelemetryData);
                    Observe.writeRecord(out, p);
                    toObservers(b.toByteArray());
                } catch (IOException ignored) {
                    // not on a byte array
                }
            }
        }
        if (now - fcInfoAt >= de.droiddrone.common.ObservePace.FC_INFO_EVERY_MS) {
            fcInfoAt = now;
            byte[] f = link.fcInfoPacket();
            if (f != null) toObservers(f);
        }
    }

    private void answer(InetSocketAddress who, int state) {
        RtspSource c = camera;
        String size = c.reportedSize();
        int w = 0, h = 0;
        if (size != null && size.contains("x")) {
            try {
                w = Integer.parseInt(size.substring(0, size.indexOf('x')));
                h = Integer.parseInt(size.substring(size.indexOf('x') + 1));
            } catch (NumberFormatException ignored) {
                // unknown
            }
        }
        link.sendTo(who, Observe.encodeState(state, w, h, c.fps(), observers()));
    }

    private static long now() {
        return System.nanoTime() / 1_000_000L;
    }

    @Override
    public void close() {
        List<InetSocketAddress> all;
        synchronized (this) {
            all = table.clear();
            refreshTargets();
            stopStream();
        }
        for (InetSocketAddress who : all) answer(who, Observe.STOPPED);
    }
}
