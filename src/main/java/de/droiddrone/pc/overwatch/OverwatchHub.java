package de.droiddrone.pc.overwatch;

import de.droiddrone.common.OverwatchProtocol;
import de.droiddrone.common.UnitAssembler;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.map.CameraFootprint;
import de.droiddrone.pc.video.StreamRecorder;
import de.droiddrone.pc.video.VideoDecoder;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * This PC's side of OVERWATCH SLEEP (1.0.47): every drone it put to overwatch calls here when its camera sees
 * something. The link's receive threads (ControlLink, NameService's answer thread - whichever holds the link port)
 * hand each overwatch datagram over as it is ({@link #offer}: a copy into a queue, nothing more), so they never wait
 * for any of this. One thread of its own at the lowest priority does the rest: answers the alert, keeps the live
 * preview coming while its card is open, decodes it in software on one thread ({@link VideoDecoder#oneThread}),
 * records it to an MKV (the event's clip until the phone's own arrives), stores the 5 s before the alert, and pulls
 * the phone's full-quality clip once the motion has ended - never while a drone on this PC is armed
 * ({@link #setFlying}). It answers from a socket of its own to wherever the phone's packets came from.
 * <p>
 * The drones are known by the token this PC gave each with its OVERWATCH request ({@link #watch}); a datagram with
 * another token is dropped.
 */
public final class OverwatchHub implements AutoCloseable {
    static final long TICK_MS = 100;
    /** The card's picture is made at most this often (the preview comes at 10-15 a second; the card is a glance). */
    static final long PICTURE_EVERY_MS = 125;
    /** The card's picture at most this wide. */
    static final int PICTURE_MAX_W = 640;
    private static final int QUEUE_MAX = 4000;

    /**
     * What this PC keeps of what a phone sends. A clip (a segment of an event; a whole event from a phone before
     * pc.38) is fetched up to the size the phone's whole clip folder may have ({@link de.droiddrone.common.ClipStore#QUOTA_BYTES},
     * 2 GB): a segment of 60 s is tens of MB. Of the pictures before an alert, an event keeps twice what the phone
     * sends ({@link de.droiddrone.common.PreRoll}: 5 s of them, two a second, 256 KB in all): 20 pictures, 1 MB.
     */
    static final long MAX_CLIP_BYTES = ClipTransfer.MAX_BYTES;
    static final int MAX_PRE_ROLL_PICTURES = 2 * (int) (de.droiddrone.common.PreRoll.KEEP_MS / de.droiddrone.common.PreRoll.EVERY_MS);
    static final long MAX_PRE_ROLL_BYTES = 4L * de.droiddrone.common.PreRoll.MAX_BYTES;
    /**
     * With less free room than this on the clips' disk nothing of overwatch is written - no picture, no preview, no
     * clip: what is left is the flight's (its recording and track; {@link de.droiddrone.pc.DiskSpace#LOW_BYTES}, where
     * the pilot is told the disk is low).
     */
    static final long DISK_FLOOR_BYTES = de.droiddrone.pc.DiskSpace.LOW_BYTES;
    /** Tests: the free room on the clips' disk, instead of the disk's own word. */
    java.util.function.LongSupplier freeBytesOverride;

    /** A drone this PC put to overwatch: its token, and how it stood and looked then (null: not known). */
    public record Watched(String drone, int token, CameraFootprint.Pose pose) {}

    /** 1.0.64: what is wrong with a drone's overwatch - its camera gives no pictures, or it left overwatch for deep sleep by itself. */
    public enum Trouble { NONE, BLIND, DROPPED }

    /**
     * 1.0.64: a drone's last word on its overwatch and when it came (wall ms). reason: OverwatchProtocol's BLIND_ code
     * for BLIND, PowerFloor's reason for DROPPED, else 0.
     */
    public record Word(Trouble trouble, int reason, long at) {}

    /** The DISMISS goes this often, this far apart: the phone doesn't answer it (1.0.64; it went once). */
    static final int DISMISS_SENDS = 3;
    static final long DISMISS_GAP_MS = 300;

    /**
     * What the map window shows of one drone, once a refresh. picture: the latest preview picture (or pre-roll
     * picture), null before one; alertAtWall / endedAtWall: wall-clock times (endedAtWall -1 while it goes on);
     * held: why the live preview and the clip wait, in plain words (a drone here may be flying; 1.0.50), null when they
     * don't; preRolls: the pictures before the alert that came. boxes: the detector's boxes now ({x, y, w, h, light}),
     * from a pc.40 phone's live preview - null when none came lately (an older phone: the alert's box is all there is).
     */
    public record View(String drone, AlertCard.Shown shown, boolean ended, long alertAtWall, long endedAtWall,
                       BufferedImage picture, OverwatchProtocol.Alert alert, CameraFootprint.Pose pose, String clipLine,
                       boolean live, String held, int preRolls, float[][] boxes) {
        public View(String drone, AlertCard.Shown shown, boolean ended, long alertAtWall, long endedAtWall, BufferedImage picture,
                    OverwatchProtocol.Alert alert, CameraFootprint.Pose pose, String clipLine, boolean live, String held, int preRolls) {
            this(drone, shown, ended, alertAtWall, endedAtWall, picture, alert, pose, clipLine, live, held, preRolls, null);
        }
    }

    /** The phone's boxes count as now for this long (it sends them 4 a second, an empty set when nothing is seen). */
    static final long BOXES_FRESH_MS = 1500;

    public interface Listener {
        /** A new alert (or the same one again after a dismiss's 10 min): sound it and draw attention, unless flying. */
        void onNews(String drone);

        /** The phone left overwatch for deep sleep by itself (PowerFloor's reason). */
        void onDropped(String drone, int reason, int batteryPercent, int tempDeci);

        /** A clip came and checked, or an event's facts changed: the clip list again. */
        void onClips(String drone);

        void log(String line);
    }

    private final ClipIndex index;
    private final Map<Integer, Watched> byToken = new ConcurrentHashMap<>();
    /**
     * 1.0.64: tokens of an OVERWATCH that FLEET has queued and the phone hasn't taken yet. The drone's token in force
     * (byToken) stays as it is meanwhile - the phone still alerts with it.
     */
    private final Map<Integer, Watched> pending = new ConcurrentHashMap<>();
    /** 1.0.64: each drone's last STATUS word, by its name in lower case (any thread reads). */
    private final Map<String, Word> words = new ConcurrentHashMap<>();
    private final LinkedBlockingQueue<Object> queue = new LinkedBlockingQueue<>(QUEUE_MAX);
    /**
     * The pilot's clicks (DISMISS, CONNECT, a badge closed): a queue of their own (1.0.49, M9), never full of a
     * preview's datagrams, so they never run on the caller's thread - the Swing thread - beside the hub's.
     */
    private final LinkedBlockingQueue<Runnable> controls = new LinkedBlockingQueue<>();
    private final Map<String, Session> sessions = new ConcurrentHashMap<>(); // the hub thread's (tests: the caller's)
    private volatile List<View> views = List.of();
    /** A drone on this PC may be flying (PossiblyFlying, 1.0.49): no clip, no preview, alerts quietly. */
    private volatile java.util.function.BooleanSupplier flying = de.droiddrone.pc.PossiblyFlying::now;
    /** Why it may be flying, in plain words (PossiblyFlying's reason): the card says so. */
    private volatile java.util.function.Supplier<String> flyingWhy = de.droiddrone.pc.PossiblyFlying::reasonNow;
    private volatile boolean running;
    private volatile Listener listener;
    private Thread thread;
    /** S-LINK-2: the answers' sockets, one per side (this PC's Tailscale address, loopback for the virtual fleet). */
    private de.droiddrone.pc.SideSockets socket;
    private final Consumer<byte[]> sendHook; // tests: what would be sent, instead of the socket
    private long dropped;

    private record In(byte[] data, InetAddress from, int port) {}

    public OverwatchHub(ClipIndex index) {
        this(index, null);
    }

    /** @param sendHook tests: every datagram this hub would send goes here instead (no socket is opened) */
    OverwatchHub(ClipIndex index, Consumer<byte[]> sendHook) {
        this.index = index;
        this.sendHook = sendHook;
    }

    public ClipIndex index() {
        return index;
    }

    public void setListener(Listener l) {
        listener = l;
    }

    public synchronized void start() throws IOException {
        if (running) return;
        if (sendHook == null) socket = new de.droiddrone.pc.SideSockets(de.droiddrone.pc.OwnTailscale.pc(), null);
        running = true;
        thread = new Thread(this::run, "overwatch");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY); // never before the sticks or the pilot's picture
        thread.start();
    }

    @Override
    public void close() {
        Thread t;
        synchronized (this) {
            boolean wasRunning = running;
            running = false;
            t = thread;
            if (t != null) t.interrupt();
            thread = null;
            if (!wasRunning) cleanUp(); // no thread to do it (tests)
            if (socket != null) socket.close();
            socket = null;
        }
        // the thread's cleanUp closes the clip files: wait for it (outside the lock it may need), 1 s at most
        if (t != null && t != Thread.currentThread()) {
            try {
                t.join(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * The drone was put to overwatch with this token (and stood like this). Kept until {@link #forget}. 1.0.64: the
     * name whatever its case - "mobilealpha" left MobileAlpha's old token beside the new one.
     */
    public void watch(String drone, int token, CameraFootprint.Pose pose) {
        watch(drone, token, pose, true);
    }

    /** As above; own: a token this PC issued (F-212) - false for another PC's, taken up from its alert. */
    private void watch(String drone, int token, CameraFootprint.Pose pose, boolean own) {
        boolean again = byToken.containsKey(token);
        long now = now();
        for (Watched w : new ArrayList<>(byToken.values())) {
            if (!w.drone().equalsIgnoreCase(drone) || w.token() == token) continue;
            byToken.remove(w.token(), w);
            owned.computeIfPresent(w.token(), (k, o) -> new Owned(o.drone(), now)); // F-212: replaced now - still ours a while
        }
        byToken.put(token, new Watched(drone, token, pose));
        pending.remove(token);
        if (own) owned(token, drone, now);
        if (!again) words.remove(id(drone)); // a new overwatch: the last one's word is over
    }

    /** F-212: this PC issued the token now; the ones long out of force and of the queue are forgotten. */
    private void owned(int token, String drone, long now) {
        owned.entrySet().removeIf(e -> now - e.getValue().at() > OWN_TOKEN_MS && !byToken.containsKey(e.getKey())
                && !pending.containsKey(e.getKey()));
        owned.put(token, new Owned(drone, now));
    }

    /**
     * F-212 (2026-11-26, the pilot's SITL session: "MobileNovember: overwatch set by another PC" after two OVERWATCH
     * requests from this PC - the LINK card's, then the BTR scenario's; a packet with the older token came after the
     * newer one was in force, was taken for another PC's overwatch, and replaced it): every token this PC issued (watch,
     * expect) is its own for {@link #OWN_TOKEN_MS} after it last stood - in force, expected, replaced or dropped. A packet
     * with one is this drone's overwatch, nothing said, the token in force kept.
     */
    static final long OWN_TOKEN_MS = 10 * 60_000L;

    private record Owned(String drone, long at) {}

    private final Map<Integer, Owned> owned = new ConcurrentHashMap<>();

    /** F-212: the drone's overwatch for a token this PC issued lately, or null (none, or long ago). */
    private Watched ownedLately(int token, long now) {
        Owned o = token == 0 ? null : owned.get(token);
        if (o == null || now - o.at() > OWN_TOKEN_MS) return null;
        Watched now0 = null; // the drone's overwatch as it stands here: its name and its camera's view
        for (Watched w : byToken.values()) if (w.drone().equalsIgnoreCase(o.drone())) now0 = w;
        if (now0 == null) for (Watched w : pending.values()) if (w.drone().equalsIgnoreCase(o.drone())) now0 = w;
        return new Watched(now0 != null ? now0.drone() : o.drone(), token, now0 != null ? now0.pose() : null);
    }

    /**
     * 1.0.64: FLEET queued an OVERWATCH with this token; the phone takes it at its next check-in. Until then the token
     * in force stays valid with its view: {@link #watch} replaced it at once, so an alert meanwhile came with a token
     * not known, was taken up as "set by another PC" without a view - and that deleted the new token too.
     */
    public void expect(String drone, int token, CameraFootprint.Pose pose) {
        if (byToken.containsKey(token)) return;
        pending.put(token, new Watched(drone, token, pose));
        owned(token, drone, now()); // F-212: this PC's own
    }

    /** Whether this token waits for its phone ({@link #expect}). */
    public boolean expected(int token) {
        return pending.containsKey(token);
    }

    /** The queued OVERWATCH was dropped untaken: its token is forgotten, the one in force stays. */
    public void unexpect(int token) {
        pending.remove(token);
        long now = now();
        owned.computeIfPresent(token, (k, o) -> new Owned(o.drone(), now)); // F-212: dropped now - its phone may have it
    }

    /**
     * The phone took the queued OVERWATCH: its token is the drone's now, the one before goes.
     * @return false when the token wasn't expected (or is in force already: the phone's own packets said so first)
     */
    public boolean taken(int token) {
        Watched p = pending.remove(token);
        if (p == null) return false;
        watch(p.drone(), token, p.pose());
        return true;
    }

    /**
     * 1.0.64: a view for a drone watched, or about to be, without one (its sleep notice says where it looks).
     * @return true when the watched list changed (to be saved)
     */
    public boolean poseIfNone(String drone, CameraFootprint.Pose pose) {
        boolean changed = false;
        for (Watched w : watched()) {
            if (!w.drone().equalsIgnoreCase(drone) || w.pose() != null) continue;
            byToken.replace(w.token(), w, new Watched(w.drone(), w.token(), pose));
            changed = true;
        }
        for (Watched w : new ArrayList<>(pending.values())) {
            if (w.drone().equalsIgnoreCase(drone) && w.pose() == null) pending.replace(w.token(), w, new Watched(w.drone(), w.token(), pose));
        }
        return changed;
    }

    public void forget(String drone) {
        byToken.values().removeIf(w -> w.drone().equalsIgnoreCase(drone));
        pending.values().removeIf(w -> w.drone().equalsIgnoreCase(drone));
        words.remove(id(drone));
    }

    public List<Watched> watched() {
        return new ArrayList<>(byToken.values());
    }

    private static String id(String drone) {
        return drone == null ? "" : drone.toLowerCase(Locale.ROOT);
    }

    /**
     * 1.0.64, for the lists (any thread): the drone's own last word on its overwatch - WATCHING again (NONE), BLIND (its
     * camera gives no pictures; the phone opens it again by itself), DROPPED (it left overwatch for deep sleep) - or
     * null when it said nothing since its overwatch was set.
     */
    public Word word(String drone) {
        return drone == null ? null : words.get(id(drone));
    }

    /**
     * 1.0.64: a rename (the name map's): the drone's tokens and its open alert go on under the new name - under the old
     * one nothing found them (no address, no CONNECT). The files of an event that runs stay where they began.
     */
    public void rename(String from, String to) {
        if (from == null || to == null || from.equalsIgnoreCase(to)) return;
        for (Watched w : watched()) {
            if (w.drone().equalsIgnoreCase(from)) byToken.replace(w.token(), w, new Watched(to, w.token(), w.pose()));
        }
        for (Watched w : new ArrayList<>(pending.values())) {
            if (w.drone().equalsIgnoreCase(from)) pending.replace(w.token(), w, new Watched(to, w.token(), w.pose()));
        }
        owned.replaceAll((k, o) -> o.drone().equalsIgnoreCase(from) ? new Owned(to, o.at()) : o); // F-212
        Word word = words.remove(id(from));
        if (word != null) words.put(id(to), word);
        task(() -> {
            for (String key : new ArrayList<>(sessions.keySet())) {
                if (!key.equalsIgnoreCase(from)) continue;
                Session s = sessions.remove(key);
                if (s.filedAs == null) s.filedAs = s.drone();
                s.watched = new Watched(to, s.watched.token(), s.watched.pose());
                sessions.put(to, s);
            }
            publish();
        });
    }

    /** Tests: whether a drone on this PC may be flying (else this PC's PossiblyFlying flag). */
    void setFlying(boolean armed) {
        flying = () -> armed;
        flyingWhy = () -> armed ? "a drone here may be flying" : null;
    }

    /** Which flag it reads (tests: one of their own; this PC's by default). */
    public void setFlag(de.droiddrone.pc.PossiblyFlying flag) {
        flying = flag::holds;
        flyingWhy = flag::reason;
    }

    /**
     * A drone on this PC may be flying (PossiblyFlying): no clip is pulled and no preview asked for meanwhile, and a
     * new alert comes quietly.
     */
    public boolean isFlying() {
        return flying.getAsBoolean();
    }

    /** Why it may be flying, in plain words. */
    private String heldWhy() {
        String why = flyingWhy.get();
        return why == null || why.isBlank() ? "a drone here may be flying" : why;
    }

    /**
     * From the link's receive threads: an overwatch datagram (OverwatchProtocol.isFromPhone). Copied and queued; a
     * full queue drops it (the phone sends again what matters).
     */
    public void offer(byte[] d, int len, InetAddress from, int port) {
        if (!running || !OverwatchProtocol.isFromPhone(d, len)) return;
        if (!queue.offer(new In(Arrays.copyOf(d, len), from, port))) dropped++;
    }

    public void dismiss(String drone) {
        task(() -> {
            Session s = sessions.get(drone);
            if (s == null) return;
            long now = now();
            s.card.dismiss(now);
            send(s, OverwatchProtocol.command(s.token, s.event, OverwatchProtocol.CMD_DISMISS));
            // 1.0.64: the phone doesn't answer a DISMISS - one lost, and the card was closed here while the phone went on
            // alerting. Twice more, from the tick (never a wait on the caller's thread)
            s.dismissEvent = s.event;
            s.dismissLeft = DISMISS_SENDS - 1;
            s.dismissAt = now;
            log(drone + ": alert dismissed; silent until new motion.");
            publish();
        });
    }

    /** CONNECT on the card: the phone wakes fully, and the caller connects to it as its pilot. */
    public void connect(String drone) {
        task(() -> {
            Session s = sessions.get(drone);
            if (s == null) return;
            for (int i = 0; i < 3; i++) send(s, OverwatchProtocol.command(s.token, s.event, OverwatchProtocol.CMD_CONNECT));
            s.dismissLeft = 0;
            s.card.dismiss(now()); // the pilot answers it: the card closes, the link takes over
            publish();
        });
    }

    /**
     * The drone gone from this PC altogether (1.0.52: the tour's drones at the tour's end): its watch forgotten, its
     * card and event taken off, its open files closed. Its clips on disk are the caller's to keep or delete.
     */
    public void drop(String drone) {
        forget(drone);
        owned.values().removeIf(o -> o.drone().equalsIgnoreCase(drone)); // F-212: gone altogether - no token of it ours
        task(() -> {
            Session s = sessions.remove(drone);
            if (s != null) {
                s.closeMedia();
                if (s.transfer != null) s.transfer.close();
                s.transfer = null;
            }
            publish();
        });
    }

    public void closeBadge(String drone) {
        task(() -> {
            Session s = sessions.get(drone);
            if (s != null) s.card.closeBadge();
            publish();
        });
    }

    /** Everything to show, as of the last tick. */
    public List<View> views() {
        return views;
    }

    private void task(Runnable r) {
        if (running) controls.add(r); // unbounded: the pilot's clicks are few
        else r.run(); // no thread (tests): at once
    }

    // ------------------------------------------------------------------ the hub's thread

    private void run() {
        long nextTick = 0;
        while (running) {
            try {
                for (Runnable r; (r = controls.poll()) != null; ) r.run(); // the pilot's clicks before the datagrams
                Object o = queue.poll(TICK_MS, TimeUnit.MILLISECONDS);
                if (o instanceof In in) handle(in.data(), in.from(), in.port());
                long now = now();
                if (now >= nextTick) {
                    nextTick = now + TICK_MS;
                    tick(now);
                }
            } catch (InterruptedException e) {
                if (!running) break;
            } catch (RuntimeException e) {
                log("Overwatch: " + e);
            }
        }
        cleanUp();
    }

    private void cleanUp() {
        for (Session s : sessions.values()) {
            s.closeMedia();
            if (s.transfer != null) s.transfer.close(); // the .part file stays: the next start goes on from it
            s.transfer = null;
        }
    }

    /** Tests: one datagram handled at once, on the caller's thread. */
    void handleNow(byte[] d, InetAddress from, int port) {
        handle(d, from, port);
    }

    /** Tests: one tick at a given time. */
    void tickNow(long now) {
        tick(now);
    }

    long nowOverride = -1;

    private long now() {
        return nowOverride >= 0 ? nowOverride : MonoClock.ms();
    }

    // ------------------------------------------------------------------ the clips' disk

    /** The disk is asked for its free room at most this often: between two asks a phone's uplink brings a few MB. */
    static final long DISK_CHECK_MS = 1000;
    private long diskCheckedAt = Long.MIN_VALUE / 2, diskFree = -1;
    private boolean diskIsLow;

    /** The free room on the clips' disk, as last asked; under 0: not known (then nothing is held back, as DiskSpace does). */
    private long freeBytes(long now) {
        if (now - diskCheckedAt < DISK_CHECK_MS && now >= diskCheckedAt) return diskFree;
        diskCheckedAt = now;
        java.util.function.LongSupplier made = freeBytesOverride;
        if (made != null) return diskFree = made.getAsLong();
        try {
            Path p = index.root().toAbsolutePath();
            while (p != null && !Files.exists(p)) p = p.getParent(); // no clip yet: the folder it will be in
            return diskFree = p == null ? -1 : Files.getFileStore(p).getUsableSpace();
        } catch (IOException | RuntimeException e) {
            return diskFree = -1;
        }
    }

    /**
     * Less free room than {@link #DISK_FLOOR_BYTES}: nothing of overwatch is written. Said once when it begins and
     * once when there is room again.
     */
    private boolean diskLow(long now) {
        long free = freeBytes(now);
        boolean low = free >= 0 && free < DISK_FLOOR_BYTES;
        if (low != diskIsLow) {
            diskIsLow = low;
            log(low ? String.format(Locale.ROOT, "LOW DISK: %.1f GB free. Overwatch pictures and clips are not saved.", free / 1e9)
                    : "Disk has room again: overwatch pictures and clips are saved.");
        }
        return low;
    }

    private void handle(byte[] d, InetAddress from, int port) {
        int token = OverwatchProtocol.token(d);
        Watched known0 = byToken.get(token);
        if (known0 == null && taken(token)) {
            // 1.0.64: the phone took the queued OVERWATCH - its packets say so before FLEET hears it
            known0 = byToken.get(token);
        }
        if (known0 == null) known0 = ownedLately(token, now()); // F-212: an earlier token of this PC's - ours, nothing said
        if (known0 == null) {
            // 1.0.64 (the pilot: alerts go to "every pc"; phone app pc.50 sends them to each PC that knows it): an
            // alert of an overwatch another PC set, from a phone of ours at its own address - taken up here too
            // (the alert names the phone). Anything else with a token not known: dropped, as before.
            if (d[0] != OverwatchProtocol.ALERT || token == 0) return;
            OverwatchProtocol.Alert a = OverwatchProtocol.readAlert(d, d.length);
            java.util.function.BiPredicate<String, InetAddress> known = ourPhone;
            if (a == null || a.name == null || a.name.isEmpty() || known == null || !known.test(a.name, from)) return;
            watch(a.name, token, null, false); // another PC's token: never one of this PC's own (F-212)
            known0 = byToken.get(token);
            log(a.name + ": overwatch set by another PC - its alerts come here too.");
        }
        final Watched w = known0;
        Session s = sessions.computeIfAbsent(w.drone(), k -> new Session(w));
        if (s.token != token) { // a new overwatch (a new token): its camera's word is new too, and it can drop again
            s.blindSaid = false;
            s.droppedSaid = false;
        }
        s.token = token;
        s.watched = w;
        s.from = from;
        s.port = port;
        long now = now();
        switch (d[0]) {
            case OverwatchProtocol.ALERT -> onAlert(s, OverwatchProtocol.readAlert(d, d.length), now);
            case OverwatchProtocol.PREVIEW -> onFragment(s, OverwatchProtocol.readFragment(d, d.length), now);
            case OverwatchProtocol.CLIP -> onClip(s, d, now);
            case OverwatchProtocol.STATUS -> onStatus(s, OverwatchProtocol.readStatus(d, d.length));
            default -> {
            }
        }
    }

    /** 1.0.64: whether this name is a phone of ours at this address (the name map); null: no foreign alert is taken. */
    private volatile java.util.function.BiPredicate<String, InetAddress> ourPhone;

    public void setOurPhone(java.util.function.BiPredicate<String, InetAddress> known) {
        ourPhone = known;
    }

    /** Tests: the wall clock (an alert's start is the phone's wall time). */
    long wallOverride = -1;

    private long wallNow() {
        return wallOverride >= 0 ? wallOverride : System.currentTimeMillis();
    }

    /**
     * 1.0.64: an alert that reached this PC late (the phone tells an unacknowledged one on after its event, pc.50):
     * ", 4 min ago" - nothing for one that is fresh (under 90 s, the clocks' difference included).
     */
    static String lateText(long startedAtWall, long nowWall) {
        long ago = nowWall - startedAtWall;
        if (ago < 90_000) return "";
        return ", " + (ago < 3_600_000 ? ago / 60_000 + " min" : ago / 3_600_000 + " h") + " ago (the alert came late)";
    }

    private void onAlert(Session s, OverwatchProtocol.Alert a, long now) {
        if (a == null) return;
        send(s, OverwatchProtocol.command(s.token, a.event, OverwatchProtocol.CMD_ACK));
        // 1.0.64: its start time too - a phone's next overwatch counts its events from 1 again, and "event 1" after
        // an earlier event 1 was acknowledged and never shown (no ring, no card)
        boolean newEvent = a.event != s.event || s.alert == null || s.alert.startedAt != a.startedAt;
        if (newEvent) {
            s.card.forget();
            s.closeMedia();
            if (s.filedAs != null) { // renamed while the event before ran: this one is filed under the new name
                s.filedAs = null;
                s.idsByStart.clear();
            }
            s.id = null;
            s.storeFailedSaid = false;
            s.endedSaid = false;
            s.live = false;
            s.event = a.event;
            s.alert = a;
            s.preRollSaved = 0;
            s.preRollBytes = 0;
            s.preRollLimitSaid = false;
            s.recordStopped = false;
            s.clipNote = null;
            s.picture = null;
            s.boxes = null;
            s.boxesAt = Long.MIN_VALUE / 2;
            s.assembler.clear();
        }
        if (s.id == null) {
            // 1.0.64: stored or not (the disk full, the folder locked), the alert rings and its card opens - it was
            // acknowledged above, so the phone stops sending it, and with no event stored it then returned here: no
            // ring, no card. Storing is tried again with each alert of the event; a clip says its own failure
            s.id = idForOrNull(s, a.event, a.startedAt);
            if (s.id != null) saveMeta(s, a);
        }
        s.alert = a;
        boolean news = s.card.onAlert(a.event, a.alertNo, now);
        if (news) {
            s.dismissLeft = 0; // new motion: the dismiss before isn't sent on
            log(s.drone() + ": MOTION " + (a.light() ? "(a light) " : "") + "- overwatch alert"
                    + (a.alertNo > 0 ? " again (new motion)" : "") + lateText(a.startedAt, wallNow()) + ".");
            Listener l = listener;
            if (l != null) l.onNews(s.drone());
        }
        if (s.card.previewWanted(now) && !isFlying()) askPreview(s, now);
        publish();
    }

    private void askPreview(Session s, long now) {
        s.previewAskedAt = now;
        send(s, OverwatchProtocol.command(s.token, s.event, OverwatchProtocol.CMD_PREVIEW));
    }

    private void onFragment(Session s, OverwatchProtocol.Fragment f, long now) {
        if (f == null || f.event != s.event) return; // 1.0.64: also for an event that couldn't be stored - its card shows
        s.card.onHeard(now);
        UnitAssembler.Unit u = s.assembler.add(f);
        if (u == null) return;
        BufferedImage before = s.picture;
        switch (u.type) {
            case OverwatchProtocol.UNIT_PREROLL -> savePreRoll(s, u.data);
            case OverwatchProtocol.UNIT_CONFIG -> {
                if (!Arrays.equals(s.config, u.data)) {
                    s.closeDecoder();
                    s.config = u.data;
                }
            }
            case OverwatchProtocol.UNIT_KEY_FRAME, OverwatchProtocol.UNIT_FRAME -> onFrame(s, u.data, u.type == OverwatchProtocol.UNIT_KEY_FRAME, now);
            case OverwatchProtocol.UNIT_BOXES -> {
                float[][] b = OverwatchProtocol.readBoxes(u.data);
                if (b != null) {
                    s.boxes = b;
                    s.boxesAt = now;
                    publish();
                }
            }
            default -> {
            }
        }
        if (s.picture != before) publish();
    }

    private void onFrame(Session s, byte[] frame, boolean key, long now) {
        if (s.config == null) return;
        if (s.decoder == null) {
            if (!key) return;
            try {
                s.decoder = VideoDecoder.oneThread(false, s.config);
            } catch (RuntimeException e) {
                log(s.drone() + ": preview can't be decoded: " + e.getMessage());
                return;
            }
        }
        boolean picture = s.decoder.decode(frame, frame.length);
        int w = s.decoder.width(), h = s.decoder.height();
        if (picture && w > 0 && h > 0 && s.recorder == null && key && s.id != null && !s.recordStopped && !diskLow(now)) {
            try {
                Path file = index.folder(s.filed()).resolve(s.id + "-preview.mkv");
                s.recorder = new StreamRecorder(file, false, w, h, s.config);
                s.recordStart = now;
            } catch (IOException e) {
                log(s.drone() + ": preview not recorded: " + e.getMessage());
                s.recordFailed = true;
            }
        }
        if (s.recorder != null) {
            try {
                s.recorder.write(frame, key, now);
                s.recordEnd = now;
            } catch (IOException e) {
                log(s.drone() + ": preview recording stopped: " + e.getMessage());
                s.closeRecorder();
            }
        }
        if (picture && w > 0 && h > 0 && now - s.pictureAt >= PICTURE_EVERY_MS) {
            s.pictureAt = now;
            int pw = Math.min(PICTURE_MAX_W, w), ph = Math.max(1, Math.round(h * (float) pw / w));
            BufferedImage img = new BufferedImage(pw, ph, BufferedImage.TYPE_INT_RGB);
            try {
                s.decoder.convert(((DataBufferInt) img.getRaster().getDataBuffer()).getData(), pw, ph);
                s.picture = img;
                s.live = true;
                s.liveAt = now;
            } catch (RuntimeException ignored) {
                // a picture that can't be converted: the last one stays
            }
        }
    }

    private void savePreRoll(Session s, byte[] unit) {
        if (unit.length < 9) return;
        long at = 0;
        for (int i = 0; i < 8; i++) at = (at << 8) | (unit[i] & 0xff);
        byte[] jpeg = Arrays.copyOfRange(unit, 8, unit.length);
        try {
            if (s.id != null) { // an event that couldn't be stored: shown, not kept
                Path dir = index.folder(s.filed());
                Path f = dir.resolve(String.format(Locale.ROOT, "%s-pre-%013d.jpg", s.id, at));
                if (Files.exists(f) || diskLow(now())) {
                    // here already, or no room (said for the disk): shown below all the same
                } else if (s.preRollSaved >= MAX_PRE_ROLL_PICTURES || s.preRollBytes + jpeg.length > MAX_PRE_ROLL_BYTES) {
                    if (!s.preRollLimitSaid) {
                        log(s.drone() + ": more pictures before the alert than an event keeps (" + MAX_PRE_ROLL_PICTURES + ", "
                                + ClipIndex.sizeText(MAX_PRE_ROLL_BYTES) + "): the rest not kept.");
                    }
                    s.preRollLimitSaid = true;
                } else {
                    Files.write(f, jpeg);
                    s.preRollSaved++;
                    s.preRollBytes += jpeg.length;
                }
            }
            if (!s.live) { // until the live preview comes, the card shows the latest picture before the alert
                BufferedImage img = ImageIO.read(new ByteArrayInputStream(jpeg));
                if (img != null && (s.preRollShownAt <= at)) {
                    s.picture = img;
                    s.preRollShownAt = at;
                }
            }
        } catch (IOException e) {
            log(s.drone() + ": pre-alert picture not saved: " + e.getMessage());
        }
    }

    private void onClip(Session s, byte[] d, long now) {
        int type = OverwatchProtocol.clipType(d, d.length);
        // cut short: no type, or a chunk without its offset (each threw on the hub's thread, its tick skipped)
        if (type < 0 || type == OverwatchProtocol.CLIP_CHUNK && d.length < OverwatchProtocol.CHUNK_DATA_AT) return;
        int event = OverwatchProtocol.clipEvent(d);
        switch (type) {
            case OverwatchProtocol.CLIP_ENDED -> {
                long[] e = OverwatchProtocol.readClipEnded(d, d.length);
                send(s, OverwatchProtocol.command(s.token, event, OverwatchProtocol.CMD_ENDED_ACK));
                if (event != s.event || e == null) return;
                boolean first = !s.endedSaid;
                s.card.onEnded(now);
                if (first) {
                    s.endedSaid = true;
                    s.closeMedia();
                    updateMeta(s, m -> {
                        m.setProperty("endedAt", Long.toString(e[0]));
                        if (e[1] == 0) m.setProperty("clip", "none");
                    });
                    log(s.drone() + ": motion ended" + (e[1] != 0 ? "; clip comes " + (isFlying() ? "when no drone may be flying (" + heldWhy() + ")." : "now.") : "."));
                    Listener l = listener;
                    if (l != null) l.onClips(s.drone());
                }
                publish();
            }
            case OverwatchProtocol.CLIP_INFO -> onClipInfo(s, OverwatchProtocol.readClipInfo(d, d.length));
            case OverwatchProtocol.CLIP_CHUNK -> onChunk(s, d, event);
            case OverwatchProtocol.CLIP_NONE -> {
                String why = OverwatchProtocol.readClipNone(d, d.length);
                log(s.drone() + ": no full-quality clip (" + why + "); the preview is kept as the clip.");
            }
            default -> {
            }
        }
    }

    private void onClipInfo(Session s, OverwatchProtocol.ClipInfo info) {
        if (info == null) return;
        Transfer t = s.transfer;
        if (t != null && t.info.event == info.event && t.info.startedAt == info.startedAt && Arrays.equals(t.info.sha256, info.sha256)) return;
        if (t != null) t.close();
        s.transfer = null;
        String hex = hex(info.sha256);
        try {
            // pc.38: an event comes in 60 s segments, all filed under the event (its start), each a part of its own
            String id = idFor(s, info.event, info.eventStartedAt);
            int part = Math.max(1, info.part);
            String sfx = ClipIndex.partSuffix(part);
            Path dir = index.folder(s.filed());
            Path done = dir.resolve(ClipIndex.partFile(id, part));
            if (Files.isRegularFile(done) && hasChecked(s, id, part, done, info, hex)) {
                send(s, OverwatchProtocol.clipDone(s.token, info.event, true, info.startedAt)); // here already
                return;
            }
            ClipIndex.Clip known = index.clip(s.filed(), id);
            if (known != null && hex.equals(known.meta().getProperty(BAD_SHA + sfx))) {
                send(s, OverwatchProtocol.clipDone(s.token, info.event, false, info.startedAt)); // given up on: not again
                return;
            }
            if (info.size > MAX_CLIP_BYTES) {
                // larger than any clip can be: not a byte asked for; the phone is told, and goes on to its next clip
                send(s, OverwatchProtocol.clipDone(s.token, info.event, false, info.startedAt));
                s.clipNote = "Clip refused: over " + ClipIndex.sizeText(MAX_CLIP_BYTES);
                if (s.refused.size() >= 64) s.refused.clear();
                if (s.refused.add(hex)) { // announced again: told again, said once
                    log(s.drone() + ": clip refused (" + ClipIndex.sizeText(info.size) + "): over " + ClipIndex.sizeText(MAX_CLIP_BYTES) + ".");
                }
                return;
            }
            Path partFile = dir.resolve(ClipIndex.partFile(id, part) + ".part");
            long now = now(), free = freeBytes(now);
            long toCome = info.size - (Files.isRegularFile(partFile) ? Math.min(info.size, Files.size(partFile)) : 0);
            if (diskLow(now) || free >= 0 && free - toCome < DISK_FLOOR_BYTES) {
                // no room for it above the floor: nothing begun and nothing said to the phone, which keeps its clip
                // and announces it again - it is fetched when there is room
                if (!diskIsLow && !hex.equals(s.waitSaid)) {
                    log(s.drone() + ": clip (" + ClipIndex.sizeText(info.size) + ") waits: it would leave under "
                            + ClipIndex.sizeText(DISK_FLOOR_BYTES) + " free.");
                }
                s.waitSaid = hex;
                s.clipNote = "Clip waits: LOW DISK";
                return;
            }
            s.waitSaid = null;
            s.clipNote = null;
            ClipTransfer ct = new ClipTransfer(partFile, done, info.size, info.sha256);
            s.storeFailedClip = null; // stored now: a failure later is said again
            s.transfer = new Transfer(info, id, ct);
            updateMeta(s, id, m -> {
                m.setProperty("clipSize" + sfx, Long.toString(info.size));
                m.setProperty("clipDurationMs" + sfx, Long.toString(info.durationMs));
                m.setProperty("clipSound", Boolean.toString(info.sound));
                m.setProperty("clipSize.wh", info.width + "x" + info.height);
            });
            log(s.drone() + ": clip" + (part > 1 ? " (part " + part + ")" : "") + " (" + ClipIndex.sizeText(info.size)
                    + (ct.received() > 0 ? ", resuming at " + ClipIndex.sizeText(ct.received()) : "")
                    + ") comes" + (isFlying() ? " when no drone may be flying (" + heldWhy() + ")." : " now."));
        } catch (IOException e) {
            // the phone announces the clip again every 5 s: said once a clip (the test bench's full disk, 2026-11-24,
            // said it every 5 s), and "comes now" when it can be stored
            if (!hex.equals(s.storeFailedClip)) log(s.drone() + ": clip can't be stored: " + e.getMessage());
            s.storeFailedClip = hex;
        }
    }

    private void onChunk(Session s, byte[] d, int event) {
        Transfer t = s.transfer;
        if (t == null || t.info.event != event) return;
        try {
            if (t.clip.checked()) return; // in and checked: only its rename is left (the tick tries it)
            if (diskLow(now())) return; // no room: a chunk still on its way is not written either; asked for again later
            t.clip.onChunk(OverwatchProtocol.chunkOffset(d), d, OverwatchProtocol.CHUNK_DATA_AT, d.length - OverwatchProtocol.CHUNK_DATA_AT, now());
            if (!t.clip.complete()) return;
        } catch (IOException e) {
            log(s.drone() + ": clip can't be written: " + e.getMessage());
            return;
        }
        finishClip(s, t, now());
    }

    /** All of the clip is in: checked once, then renamed (again every RENAME_RETRY_MS while the rename fails). */
    private void finishClip(Session s, Transfer t, long now) {
        t.renameTriedAt = now;
        int event = t.info.event;
        String sfx = ClipIndex.partSuffix(Math.max(1, t.info.part));
        ClipTransfer.Result r;
        try {
            r = t.clip.finish();
        } catch (IOException e) {
            if (!t.renameFailedSaid) log(s.drone() + ": clip in but can't be " + (t.clip.checked() ? "renamed" : "checked") + " (" + e.getMessage() + "): retrying.");
            t.renameFailedSaid = true;
            return;
        }
        switch (r) {
            case OK -> {
                send(s, OverwatchProtocol.clipDone(s.token, event, true, t.info.startedAt));
                t.close();
                s.transfer = null;
                updateMeta(s, t.id, m -> {
                    m.setProperty("clip", "full");
                    m.setProperty(CHECKED_SHA + sfx, hex(t.info.sha256)); // the phone may announce it again: no second hashing
                });
                log(s.drone() + ": full-quality clip" + (t.info.part > 1 ? " (part " + t.info.part + ")" : "") + " is here ("
                        + ClipIndex.sizeText(t.info.size) + ", checked); the " + (de.droiddrone.pc.Names.kindOf(s.drone()) == de.droiddrone.pc.Names.Kind.ROVER ? "rover" : "drone") + " deletes its copy."); // round 11: a rover's word
                Listener l = listener;
                if (l != null) l.onClips(s.drone());
            }
            case MISMATCH -> log(s.drone() + ": clip damaged (SHA-256 differs): fetching again (" + t.clip.mismatches()
                    + " of " + ClipTransfer.MAX_RETRIES + " retries).");
            case FAILED -> {
                send(s, OverwatchProtocol.clipDone(s.token, event, false, t.info.startedAt));
                t.close();
                s.transfer = null;
                updateMeta(s, t.id, m -> m.setProperty(BAD_SHA + sfx, hex(t.info.sha256)));
                log(s.drone() + ": clip damaged " + t.clip.mismatches() + " times: gave up. The preview is kept as the clip.");
                Listener l = listener;
                if (l != null) l.onClips(s.drone());
            }
        }
    }

    /** The event's facts: the SHA-256 of its clip (".2", ".3" ... added for later parts), checked when it came (1.0.49: no reading 50 MB again at every resend). */
    static final String CHECKED_SHA = "clipSha256";
    /** The SHA-256 of a clip given up on after its retries: announced again, it is not fetched again. */
    static final String BAD_SHA = "clipBadSha256";
    /** A checked clip whose rename failed is renamed again this often. */
    static final long RENAME_RETRY_MS = 1000;

    /**
     * The clip at done is this one: the hash checked when it came, in the event's facts, says so (and the size
     * agrees); a clip from 1.0.47 / 1.0.48 has none - it is hashed once and the hash kept.
     */
    private boolean hasChecked(Session s, String id, int part, Path done, OverwatchProtocol.ClipInfo info, String hex) throws IOException {
        String key = CHECKED_SHA + ClipIndex.partSuffix(part);
        ClipIndex.Clip c = index.clip(s.filed(), id);
        String stored = c == null ? null : c.meta().getProperty(key);
        if (stored != null) return stored.equals(hex) && Files.size(done) == info.size;
        byte[] actual = ClipTransfer.sha256(done);
        updateMeta(s, id, m -> m.setProperty(key, hex(actual)));
        return Arrays.equals(actual, info.sha256);
    }

    static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
        return sb.toString();
    }

    private void onStatus(Session s, int[] st) {
        if (st == null) return;
        send(s, OverwatchProtocol.command(s.token, 0, OverwatchProtocol.CMD_STATUS_ACK));
        // 1.0.64: its word kept for the lists (word)
        Trouble said = st[0] == OverwatchProtocol.STATE_BLIND ? Trouble.BLIND : st[0] == OverwatchProtocol.STATE_DROPPED ? Trouble.DROPPED
                : st[0] == OverwatchProtocol.STATE_WATCHING ? Trouble.NONE : null;
        if (said != null) words.put(id(s.drone()), new Word(said, said == Trouble.NONE ? 0 : st[1], wallNow()));
        // phone app pc.49: its camera gave no pictures and it opens it again by itself; then pictures again - once each
        if (st[0] == OverwatchProtocol.STATE_BLIND && !s.blindSaid) {
            s.blindSaid = true;
            log(s.drone() + ": overwatch camera stopped (" + OverwatchProtocol.describeBlind(st[1]) + "). The drone restarts it.");
        } else if (st[0] == OverwatchProtocol.STATE_WATCHING && s.blindSaid) {
            s.blindSaid = false;
            log(s.drone() + ": overwatch camera back.");
        }
        if (st[0] != OverwatchProtocol.STATE_DROPPED || s.droppedSaid) return;
        s.droppedSaid = true;
        Listener l = listener;
        if (l != null) l.onDropped(s.drone(), st[1], st[2], st[3]);
    }

    private void tick(long now) {
        for (Session s : sessions.values()) {
            boolean flies = isFlying(); // the uplink is the sticks' and the picture's meanwhile: no preview, no clip
            if (s.dismissLeft > 0 && now - s.dismissAt >= DISMISS_GAP_MS) { // 1.0.64: the DISMISS again (see dismiss)
                s.dismissLeft--;
                s.dismissAt = now;
                send(s, OverwatchProtocol.command(s.token, s.dismissEvent, OverwatchProtocol.CMD_DISMISS));
            }
            if (s.card.previewWanted(now) && now - s.previewAskedAt >= 1000 && !flies) askPreview(s, now);
            if (s.card.ended(now) && (s.recorder != null || s.decoder != null)) s.closeMedia(); // lost: what came is kept
            if (s.live && now - s.liveAt > 3000) s.live = false;
            Transfer t = s.transfer;
            // the clips' disk, looked at while something is written or waits for room (once a second at most)
            boolean noRoom = (diskIsLow || t != null || s.recorder != null) && diskLow(now);
            if (noRoom && s.recorder != null) { // the preview's recording ends where it is; what came is kept
                s.closeRecorder();
                s.recordStopped = true;
            }
            // all of it in, checked or not (2026-11-20, a reader of this code): finished from here too. A clip whose
            // .part was already whole when it was announced (the PC restarted after its last chunk), or whose check
            // could not read it once (a virus scanner holding it), had nothing more to ask and no chunk to come - it
            // stayed "coming" for good, and the phone kept its copy
            if (t != null && (t.clip.checked() || t.clip.complete()) && now - t.renameTriedAt >= RENAME_RETRY_MS) {
                finishClip(s, t, now); // in and checked, its rename failed: again (1.0.49; it stuck forever)
            } else if (t != null) {
                long[] ask = t.clip.next(now, flies || noRoom);
                if (ask != null) send(s, OverwatchProtocol.command(s.token, t.info.event, OverwatchProtocol.CMD_CLIP_GET, ask[0], (int) ask[1]));
            }
        }
        publish();
    }

    private void publish() {
        long now = now();
        long wallOffset = System.currentTimeMillis() - now;
        boolean flies = isFlying();
        String held = flies ? heldWhy() : null;
        List<View> out = new ArrayList<>();
        for (Session s : sessions.values()) {
            if (s.event < 0) continue;
            String clipLine = null;
            Transfer t = s.transfer;
            if (t != null) {
                clipLine = "Clip " + (flies ? "paused" : diskIsLow ? "waits (LOW DISK)" : "coming") + ": " + ClipIndex.sizeText(t.clip.received())
                        + " of " + ClipIndex.sizeText(t.clip.size());
            } else if (s.clipNote != null) {
                clipLine = s.clipNote; // refused, or waiting for room
            }
            long ended = s.card.endedAt(now);
            out.add(new View(s.drone(), s.card.shown(now), s.card.ended(now), s.card.alertAt() + wallOffset, ended < 0 ? -1 : ended + wallOffset,
                    s.picture, s.alert, s.watched.pose(), clipLine, s.live, held, s.preRollSaved,
                    now - s.boxesAt <= BOXES_FRESH_MS ? s.boxes : null));
        }
        views = List.copyOf(out);
    }

    // ------------------------------------------------------------------ the event's files

    private String idForOrNull(Session s, int event, long startedAt) {
        try {
            return idFor(s, event, startedAt);
        } catch (IOException e) {
            if (!s.storeFailedSaid) log(s.drone() + ": event can't be stored: " + e.getMessage());
            s.storeFailedSaid = true; // once an event: it is tried again with each of its alerts
            return null;
        }
    }

    /** The id of this drone's event: the one whose facts name the phone's start time, else a new one. */
    private String idFor(Session s, int event, long startedAt) throws IOException {
        if (s.id != null && s.event == event && s.alert != null && s.alert.startedAt == startedAt) return s.id;
        String known = s.idsByStart.get(startedAt);
        if (known != null) return known;
        for (ClipIndex.Clip c : index.clips(s.filed(), true)) { // removed ones too: a removed event must not come back
            if (c.longOf("phoneStartedAt", -1) == startedAt) {
                s.idsByStart.put(startedAt, c.id());
                return c.id();
            }
        }
        String id = index.newId(s.filed(), startedAt);
        Properties m = new Properties();
        m.setProperty("drone", s.drone());
        m.setProperty("event", Integer.toString(event));
        m.setProperty("phoneStartedAt", Long.toString(startedAt));
        m.setProperty("startedAt", Long.toString(startedAt));
        index.save(s.filed(), id, m);
        s.idsByStart.put(startedAt, id);
        return id;
    }

    private void saveMeta(Session s, OverwatchProtocol.Alert a) {
        CameraFootprint.Pose p = s.watched.pose();
        updateMeta(s, m -> {
            m.setProperty("startedAt", Long.toString(a.startedAt));
            m.setProperty("phoneStartedAt", Long.toString(a.startedAt));
            m.setProperty("light", Boolean.toString(a.light()));
            m.setProperty("angleDeg", Float.toString(a.angleDeg));
            if (a.hfovDeg > 0) m.setProperty("hfovDeg", Float.toString(a.hfovDeg));
            if (p != null) {
                m.setProperty("lat", Double.toString(p.lat()));
                m.setProperty("lon", Double.toString(p.lon()));
                m.setProperty("altM", Double.toString(p.altM()));
                m.setProperty("headingDeg", Double.toString(p.headingDeg()));
                m.setProperty("pitchDeg", Double.toString(p.pitchDeg()));
                m.setProperty("rollDeg", Double.toString(p.rollDeg()));
                m.setProperty("tiltDeg", Double.toString(p.tiltDeg()));
                if (a.hfovDeg <= 0) m.setProperty("hfovDeg", Double.toString(p.hfovDeg()));
                m.setProperty("vfovDeg", Double.toString(p.vfovDeg()));
            } else if (a.hasPosition()) {
                m.setProperty("lat", Double.toString(a.latE7 / 1e7));
                m.setProperty("lon", Double.toString(a.lonE7 / 1e7));
            }
        });
    }

    private void updateMeta(Session s, Consumer<Properties> change) {
        if (s.id != null) updateMeta(s, s.id, change);
    }

    private void updateMeta(Session s, String id, Consumer<Properties> change) {
        try {
            ClipIndex.Clip c = index.clip(s.filed(), id);
            Properties m = c == null ? new Properties() : c.meta();
            change.accept(m);
            if (s.id != null && s.id.equals(id) && s.recordStart > 0 && s.recordEnd > s.recordStart) {
                m.setProperty("previewDurationMs", Long.toString(s.recordEnd - s.recordStart));
            }
            index.save(s.filed(), id, m);
        } catch (IOException e) {
            log(s.drone() + ": event details not saved: " + e.getMessage());
        }
    }

    private void send(Session s, byte[] p) {
        if (sendHook != null) {
            sendHook.accept(p);
            return;
        }
        de.droiddrone.pc.SideSockets sock = socket;
        if (sock == null || s.from == null) return;
        try {
            sock.send(new DatagramPacket(p, p.length, s.from, s.port));
        } catch (IOException ignored) {
            // the phone's again in a moment
        }
    }

    private void log(String line) {
        Listener l = listener;
        if (l != null) l.log(line);
    }

    // ------------------------------------------------------------------ per drone

    private static final class Transfer {
        final OverwatchProtocol.ClipInfo info;
        final String id;
        final ClipTransfer clip;
        long renameTriedAt = Long.MIN_VALUE / 2;
        boolean renameFailedSaid;

        Transfer(OverwatchProtocol.ClipInfo info, String id, ClipTransfer clip) {
            this.info = info;
            this.id = id;
            this.clip = clip;
        }

        void close() {
            clip.close();
        }
    }

    private final class Session {
        Watched watched;
        int token;
        InetAddress from;
        int port;
        final AlertCard card = new AlertCard();
        final UnitAssembler assembler = new UnitAssembler();
        final Map<Long, String> idsByStart = new HashMap<>();
        int event = -1;
        String id;
        OverwatchProtocol.Alert alert;
        long previewAskedAt = Long.MIN_VALUE / 2;
        byte[] config;
        VideoDecoder decoder;
        StreamRecorder recorder;
        boolean recordFailed;
        long recordStart, recordEnd;
        volatile BufferedImage picture;
        long pictureAt = Long.MIN_VALUE / 2, preRollShownAt;
        boolean live;
        long liveAt;
        /** The phone's boxes now (pc.40, with the preview) and when they came. */
        float[][] boxes;
        long boxesAt = Long.MIN_VALUE / 2;
        int preRollSaved;
        /** The event's kept pictures in bytes; whether their limit was said; the preview's recording ended for want of room. */
        long preRollBytes;
        boolean preRollLimitSaid, recordStopped;
        /** The card's word on a clip that is not coming now (refused, waiting for room), or null. */
        String clipNote;
        /** The clip (its SHA-256) whose wait for room was said; the clips refused for their size. */
        String waitSaid;
        /** The clip (its SHA-256) that could not be stored, said once; null since one was stored. */
        String storeFailedClip;
        final java.util.Set<String> refused = new java.util.HashSet<>();
        boolean endedSaid, droppedSaid, blindSaid, storeFailedSaid;
        Transfer transfer;
        /** 1.0.64: DISMISS still to send again, for which event, and when the last went. */
        int dismissLeft, dismissEvent;
        long dismissAt;
        /** 1.0.64: the name the running event's files are under, when the drone was renamed meanwhile; else null. */
        String filedAs;

        Session(Watched w) {
            this.watched = w;
            this.token = w.token();
        }

        String drone() {
            return watched.drone();
        }

        /** The name this event's files are filed under. */
        String filed() {
            return filedAs != null ? filedAs : watched.drone();
        }

        void closeDecoder() {
            if (decoder != null) decoder.close();
            decoder = null;
        }

        void closeRecorder() {
            if (recorder == null) return;
            try {
                recorder.close();
            } catch (RuntimeException ignored) {
            }
            recorder = null;
        }

        void closeMedia() {
            boolean recorded = recorder != null;
            closeRecorder();
            closeDecoder();
            config = null;
            live = false;
            if (recorded && id != null) updateMeta(this, id, m -> { });
        }
    }

    /** Tests: datagrams dropped because the queue was full. */
    long dropped() {
        return dropped;
    }
}
