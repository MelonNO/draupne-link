package de.droiddrone.pc;

import de.droiddrone.common.FleetProtocol;
import de.droiddrone.common.SleepSnapshot;

import java.awt.image.BufferedImage;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * 2026-11-25 (the pilot: a camera picture with each check-in of a drone in deep sleep or overwatch, taken every 30 min,
 * shown in the map's hover view): the newest picture of each sleeping drone, by its name, for as long as this PC runs -
 * a reconnect or another link keeps it ({@link SleepSnapshot} has the wire). G9 (review 2026-11-25): until its next
 * sleep begins, and not shown while it is {@link #MOVED_M} from where that picture's sleep was.
 * <p>
 * A check-in that says a picture this PC hasn't gets a GET ahead of its answer, and its "sleep on" is held back
 * ({@link Reply#holdSleepOn}) while the pieces come - the phone's window stays open for them, and the hello after them
 * gets the "sleep on". Asked {@link #TRIES} times without the whole picture, that one is left for {@link #REST_MS}: the
 * window closes as before. While a drone here may fly the GET waits for a turn of the PC's background budget
 * ({@link NetBudget}); with none free now it goes at a later check-in.
 * <p>
 * Thread-safe: the name service's and the links' receive threads write, the map's window reads.
 */
public final class SnapshotStore {
    /** The pieces of an ask are waited for this long before it is asked again. */
    static final long PIECES_WAIT_MS = 2000;
    /** Asked this often without the whole picture, that picture is left alone for REST_MS. */
    static final int TRIES = 3;
    static final long REST_MS = 10 * 60_000L;
    /** An ask nothing came for is forgotten after this (its phone sleeps on). */
    static final long FORGET_MS = 30 * 60_000L;
    /** At most this many pictures asked for at once (a fleet's check-ins; the oldest go first). */
    static final int PENDING_MAX = 64;

    /**
     * G9 (review 2026-11-25): a drone reported this far from where its picture's sleep was is somewhere else - that
     * picture isn't shown there (GPS wanders some metres in place).
     */
    static final double MOVED_M = 50;

    /**
     * A drone's picture: its JPEG, when it was taken (this PC's wall clock: the phone's age of it, not its clock; and
     * MonoClock, which orders them), and where it slept then (NaN: not known) by which GPS (FleetProtocol.Where's
     * source: 1 its FC's, 2 its phone's own, 0 not known).
     */
    public static final class Snapshot {
        /** G11: the biggest picture shown, either way round (the phone's are about 320 x 180). */
        static final int MAX_W = 1920, MAX_H = 1080;
        private final String name;
        private final long id, takenAtWall, takenAtMono;
        private final double lat, lon;
        private final int source;
        private final byte[] jpeg;
        private volatile BufferedImage image;
        private volatile boolean bad;

        Snapshot(String name, long id, byte[] jpeg, long takenAtWall) {
            this(name, id, jpeg, takenAtWall, 0, Double.NaN, Double.NaN, 0);
        }

        Snapshot(String name, long id, byte[] jpeg, long takenAtWall, long takenAtMono, double lat, double lon, int source) {
            this.name = name;
            this.id = id;
            this.jpeg = jpeg;
            this.takenAtWall = takenAtWall;
            this.takenAtMono = takenAtMono;
            this.lat = lat;
            this.lon = lon;
            this.source = source;
        }

        public String name() {
            return name;
        }

        public long id() {
            return id;
        }

        public long takenAtWall() {
            return takenAtWall;
        }

        public int bytes() {
            return jpeg.length;
        }

        /** The picture, decoded the first time it is asked for (the window's thread, never a link's); null: not a picture. */
        public BufferedImage image() {
            BufferedImage i = image;
            if (i != null || bad) return i;
            try {
                i = decode(jpeg);
            } catch (Throwable e) { // G11 (review 2026-11-25): an OutOfMemoryError too - it ended up on Swing's thread
                i = null;
            }
            if (i == null) bad = true; // not tried again: the hover's ticker asks each second
            image = i;
            return i;
        }

        /**
         * G11 (review 2026-11-25): its size read from its header first - a JPEG of a few hundred bytes may say it is
         * 30000 x 30000, and decoding it ran the PC out of memory. Bigger than MAX_W x MAX_H (either way round): null.
         */
        static BufferedImage decode(byte[] jpeg) throws java.io.IOException {
            try (javax.imageio.stream.ImageInputStream in = javax.imageio.ImageIO.createImageInputStream(new java.io.ByteArrayInputStream(jpeg))) {
                Iterator<javax.imageio.ImageReader> readers = in == null ? null : javax.imageio.ImageIO.getImageReaders(in);
                if (readers == null || !readers.hasNext()) return null;
                javax.imageio.ImageReader r = readers.next();
                try {
                    r.setInput(in, true, true);
                    int w = r.getWidth(0), h = r.getHeight(0);
                    boolean fits = w > 0 && h > 0 && (w <= MAX_W && h <= MAX_H || w <= MAX_H && h <= MAX_W);
                    return fits ? r.read(0) : null;
                } finally {
                    r.dispose();
                }
            }
        }
    }

    /** What a check-in gets: the GET to send ahead of the answer (null: none), and whether its "sleep on" waits. */
    public record Reply(byte[] get, boolean holdSleepOn) {
        public static final Reply NONE = new Reply(null, false);
    }

    /**
     * A picture asked for: its drone, which, how big, when it was taken (PC wall ms and MonoClock), where its check-in
     * came from (and by which GPS), the asks and the pieces so far.
     */
    private static final class Pending {
        final String name;
        final long id, takenAtWall, takenAtMono;
        final double lat, lon;
        final int source;
        final SleepSnapshot.Assembly pieces;
        int tries;
        long askedAt;

        Pending(String name, long id, int size, long takenAtWall, long takenAtMono, double lat, double lon, int source) {
            this.name = name;
            this.id = id;
            this.takenAtWall = takenAtWall;
            this.takenAtMono = takenAtMono;
            this.lat = lat;
            this.lon = lon;
            this.source = source;
            this.pieces = new SleepSnapshot.Assembly(id, size);
        }
    }

    private final Supplier<String> key;
    private final Names names;
    private final LongSupplier wallClock, monoClock;
    private final BooleanSupplier slowed;
    private final NetBudget budget;
    private final Map<String, Snapshot> pictures = new ConcurrentHashMap<>();
    /** By the address the check-in came from and the picture's id. */
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    /**
     * G10 (review 2026-11-25): the last picture of each drone (lower-case name) that came whole, kept or not. One not
     * kept (not a JPEG, or older than the one here) was asked for anew at every check-in - TRIES and REST_MS bypassed.
     */
    private final Map<String, Long> done = new ConcurrentHashMap<>();

    /** This PC's: its key, its name map, its clocks, its background budget while a drone may fly. */
    public SnapshotStore(Supplier<String> key, Names names) {
        this(key, names, System::currentTimeMillis, MonoClock::ms, PossiblyFlying::now, NetBudget.pc());
    }

    public SnapshotStore(Supplier<String> key, Names names, LongSupplier wallClock, LongSupplier monoClock, BooleanSupplier slowed,
                         NetBudget budget) {
        this.key = key;
        this.names = names;
        this.wallClock = wallClock;
        this.monoClock = monoClock;
        this.slowed = slowed;
        this.budget = budget;
    }

    /** The newest picture of this drone; null: none came while this PC ran. */
    public Snapshot latest(String name) {
        return name == null ? null : pictures.get(name.toLowerCase(Locale.ROOT));
    }

    /**
     * As above, for a drone now at lat / lon (NaN: not known): G9 (review 2026-11-25) - a picture of where it slept is
     * not shown while it is MOVED_M or more from there (awake and flown elsewhere, asleep somewhere else). Kept, not
     * dropped: a phone's GPS may wander that far in place, and the same picture is not asked for again.
     */
    public Snapshot latest(String name, double lat, double lon) {
        Snapshot s = latest(name);
        return s == null || moved(s, lat, lon, 0) ? null : s;
    }

    /**
     * As above, for a drone at the place it was last reported (its name reply or check-in; null: not known). 2026-11-25
     * (test day, AG-POWER): compared only with a picture's place by the same GPS - the FC's or the phone's own. In the
     * SITL lab the phone stands at the launch point and its drone kilometres off: a STANDBY reply with the phone's own
     * place (the FC's fix older than 10 s) hid a picture of where the drone slept. On a drone the two agree anyway.
     */
    public Snapshot latest(String name, Names.Position at) {
        Snapshot s = latest(name);
        if (s == null || at == null) return s;
        return moved(s, at.lat(), at.lon(), at.fromFc() ? 1 : 2) ? null : s;
    }

    /**
     * Whether the drone at lat / lon is MOVED_M or more from where the picture's sleep was (either not known, or by
     * another GPS than the picture's - source as FleetProtocol.Where's, 0 not known: no).
     */
    static boolean moved(Snapshot s, double lat, double lon, int source) {
        if (Double.isNaN(s.lat) || Double.isNaN(s.lon) || Double.isNaN(lat) || Double.isNaN(lon)) return false;
        if (source != 0 && s.source != 0 && source != s.source) return false;
        double north = (lat - s.lat) * 111_195, east = (lon - s.lon) * 111_195 * Math.cos(Math.toRadians(s.lat));
        return Math.hypot(north, east) >= MOVED_M;
    }

    /**
     * A sleeping phone's check-in from this address (as it came): the GET for a picture it says it has and this PC
     * hasn't, and whether the answer waits for its pieces. {@link Reply#NONE} for an older phone's (no picture said).
     */
    public Reply onHello(String ip, byte[] hello) {
        String k = key.get();
        if (ip == null || hello == null || k == null) return Reply.NONE;
        FleetProtocol.Where where = hello.length > 8 + FleetProtocol.STATUS_BYTES
                ? FleetProtocol.Where.read(hello, 8 + FleetProtocol.STATUS_BYTES, hello.length, k) : null;
        if (where == null || where.name.isEmpty()) return Reply.NONE;
        // filed as the PC files its check-ins: the SITL lab's 127.0.0.1 is its phone's relay address, and a check-in
        // from another address than the name map's gives that name nothing (NameService.checkInFiles)
        String at = NameService.sleeperAddress(ip, hello, k, names);
        if (names != null && !NameService.checkInFiles(names.get(where.name), at)) return Reply.NONE;
        double lat = where.hasPosition() ? where.lat : Double.NaN, lon = where.hasPosition() ? where.lon : Double.NaN;
        int source = where.hasPosition() ? where.source : 0;
        SleepSnapshot.Said said = SleepSnapshot.read(hello, hello.length, k);
        if (said == null) {
            // G9 (review 2026-11-25): no picture said - its new sleep dropped the one before (its sleep notice says
            // none either): so does this PC. An older phone says none ever: nothing of it is here to drop.
            // 2026-11-25 (test day, AG-POWER): a sleep's word only - STANDBY's notice says none too (a notice never
            // carries the block) while the phone keeps its picture: a drone put to STANDBY at a check-in lost it here
            if (newSleep(hello)) pictures.remove(where.name.toLowerCase(Locale.ROOT));
            return Reply.NONE;
        }
        Snapshot have = latest(said.name);
        if (have != null && have.id() == said.id) return Reply.NONE;
        Long finished = done.get(said.name.toLowerCase(Locale.ROOT));
        if (finished != null && finished == said.id) return Reply.NONE; // G10: came whole, not kept - not asked again
        long now = monoClock.getAsLong();
        String pk = ip + "|" + said.id;
        Pending p;
        synchronized (pending) {
            forgetOld(now);
            p = pending.get(pk);
            if (p != null && p.pieces.total() != said.size) p = null; // not the picture asked for before: anew
            if (p == null) {
                p = new Pending(said.name, said.id, said.size, wallClock.getAsLong() - said.ageS * 1000, now - said.ageS * 1000, lat, lon, source);
                pending.put(pk, p);
            }
            if (p.askedAt != 0 && now - p.askedAt < PIECES_WAIT_MS) return new Reply(null, true); // its pieces are on the way
            if (p.tries >= TRIES) {
                if (now - p.askedAt < REST_MS) return Reply.NONE;
                p.tries = 0;
            }
            // a turn of the background's budget while a drone here may fly; none now: the next check-in asks
            try (NetBudget.Permit permit = budget.tryTake(slowed.getAsBoolean(), said.size)) {
                if (permit == null) return Reply.NONE;
                permit.used(said.size);
            }
            p.tries++;
            p.askedAt = now;
        }
        return new Reply(SleepSnapshot.get(k, said.id), true);
    }

    /**
     * Whether a check-in (or sleep notice) with no picture is of a sleep - deep sleep or overwatch, whose start drops
     * the phone's picture (SnapshotTaker.sleepBegins) - not of STANDBY or normal mode, which keep it. A status with no
     * mode: by the check-in's own word, a sleep.
     */
    static boolean newSleep(byte[] hello) {
        FleetProtocol.Status st = FleetProtocol.Status.read(hello, 8, hello.length);
        return st == null || st.mode != ControlLink.POWER_STANDBY && st.mode != ControlLink.POWER_NORMAL;
    }

    /** A piece from this address (any of the PC's receive threads); kept when it is of a picture asked for from there. */
    public void onPiece(String ip, byte[] d, int len) {
        SleepSnapshot.Piece piece = SleepSnapshot.readPiece(d, len);
        if (ip == null || piece == null) return;
        Pending p;
        byte[] whole;
        synchronized (pending) {
            p = pending.get(ip + "|" + piece.id);
            if (p == null || !p.pieces.add(piece)) return;
            pending.remove(ip + "|" + piece.id);
            whole = p.pieces.bytes();
            done.put(p.name.toLowerCase(Locale.ROOT), p.id); // G10: kept or not, this one is not asked for again
        }
        if (!SleepSnapshot.looksLikeJpeg(whole)) return; // a picture that went wrong on the phone: its next one comes
        String k = p.name.toLowerCase(Locale.ROOT);
        // the newest kept: a late piece of an older picture (another PC's link, a slow path) doesn't replace a newer one.
        // G10 (review 2026-11-25): by MonoClock - the PC's wall clock stepped back made the newer one look older
        pictures.merge(k, new Snapshot(p.name, p.id, whole, p.takenAtWall, p.takenAtMono, p.lat, p.lon, p.source),
                (old, neu) -> neu.takenAtMono >= old.takenAtMono ? neu : old);
    }

    /** Asks nothing came for in a long time, and the oldest beyond PENDING_MAX (under pending's lock). */
    private void forgetOld(long now) {
        for (Iterator<Pending> i = pending.values().iterator(); i.hasNext(); ) {
            Pending p = i.next();
            if (p.askedAt != 0 && now - p.askedAt > FORGET_MS) i.remove();
        }
        while (pending.size() >= PENDING_MAX) {
            String oldest = null;
            long at = Long.MAX_VALUE;
            for (Map.Entry<String, Pending> e : pending.entrySet()) {
                if (e.getValue().askedAt < at) {
                    at = e.getValue().askedAt;
                    oldest = e.getKey();
                }
            }
            if (oldest == null) break;
            pending.remove(oldest);
        }
    }
}
