package de.droiddrone.pc;

import de.droiddrone.common.FleetProtocol;
import de.droiddrone.common.PacketIds;
import de.droiddrone.common.SleepSnapshot;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25: the PC's book of the sleeping drones' camera pictures - asked for once per picture at a check-in, the
 * check-in's "sleep on" held while the pieces come, the newest kept by the drone's name, the background's budget
 * kept while a drone may fly, and nothing asked of an older phone.
 */
class SnapshotStoreTest {
    private static final String KEY = "DD", AT = "100.64.0.5", ELSEWHERE = "100.64.0.66";
    private final AtomicLong wall = new AtomicLong(1_764_000_000_000L), mono = new AtomicLong(5_000_000);
    private final AtomicBoolean slowed = new AtomicBoolean();
    private final NetBudget budget = new NetBudget(mono::get);

    private SnapshotStore store(Names names) {
        return new SnapshotStore(() -> KEY, names, wall::get, mono::get, slowed::get, budget);
    }

    static byte[] hello(String name, byte[] block) {
        byte[] head = {PacketIds.SLEEP_HELLO, 80, 0, 5, 0x0F, (byte) 0xA0, 0, 0};
        FleetProtocol.Status status = new FleetProtocol.Status(80, false, 3, 1, 9, 251, 2, 5, 0);
        return FleetProtocol.hello(head, status, new FleetProtocol.Where(name, 2, 59.91, 10.75, 3), null, block, KEY);
    }

    static byte[] picture(int size, int seed) {
        byte[] b = new byte[size];
        new Random(seed).nextBytes(b);
        b[0] = (byte) 0xFF;
        b[1] = (byte) 0xD8;
        b[size - 2] = (byte) 0xFF;
        b[size - 1] = (byte) 0xD9;
        return b;
    }

    private static void deliver(SnapshotStore s, String ip, long id, byte[] jpeg) {
        for (byte[] p : SleepSnapshot.pieces(id, jpeg)) s.onPiece(ip, p, p.length);
    }

    @Test
    void aNewPictureIsAskedForOnceAndTheAnswerWaitsForItsPieces() {
        SnapshotStore s = store(null);
        byte[] jpeg = picture(14_000, 1);
        long id = wall.get() - 600_000;
        byte[] hello = hello("MobileAlpha", SleepSnapshot.block(id, 600, jpeg.length));
        SnapshotStore.Reply r = s.onHello(AT, hello);
        assertNotNull(r.get(), "asked for");
        assertEquals(id, SleepSnapshot.readGet(r.get(), r.get().length, KEY));
        assertTrue(r.holdSleepOn(), "no 'sleep on' behind the ask");
        mono.addAndGet(700);
        SnapshotStore.Reply again = s.onHello(AT, hello);
        assertNull(again.get(), "the pieces are on the way: not asked again at once");
        assertTrue(again.holdSleepOn(), "and the window kept open for them");
        assertNull(s.latest("MobileAlpha"));

        deliver(s, AT, id, jpeg);
        SnapshotStore.Snapshot got = s.latest("mobilealpha");
        assertNotNull(got, "by its name, any case");
        assertEquals(id, got.id());
        assertEquals(jpeg.length, got.bytes());
        assertEquals(wall.get() - 600_000, got.takenAtWall(), "its age as the phone said it, on this PC's clock");
        assertEquals(SnapshotStore.Reply.NONE, s.onHello(AT, hello), "had: the check-in is answered as ever");
    }

    @Test
    void anOlderPhoneIsAskedNothing() {
        SnapshotStore s = store(null);
        byte[] plain = FleetProtocol.hello(new byte[]{PacketIds.SLEEP_HELLO, 80, 0, 5, 0x0F, (byte) 0xA0, 0, 0},
                new FleetProtocol.Status(80, false, 3, 1, 9, 251, 2, 5, 0), new FleetProtocol.Where("MobileAlpha", 2, 59.9, 10.7, 3), KEY);
        assertEquals(SnapshotStore.Reply.NONE, s.onHello(AT, plain));
        byte[] pc22 = {PacketIds.SLEEP_HELLO, 80, 0, 5, 0x0F, (byte) 0xA0};
        assertEquals(SnapshotStore.Reply.NONE, s.onHello(AT, pc22));
    }

    @Test
    void piecesNobodyAskedForOrFromElsewhereAreDropped() {
        SnapshotStore s = store(null);
        byte[] jpeg = picture(3000, 2);
        deliver(s, AT, 77, jpeg);
        assertNull(s.latest("MobileAlpha"), "never asked for");
        s.onHello(AT, hello("MobileAlpha", SleepSnapshot.block(77, 5, jpeg.length)));
        deliver(s, ELSEWHERE, 77, jpeg);
        assertNull(s.latest("MobileAlpha"), "asked of AT, come from elsewhere");
        byte[] notJpeg = jpeg.clone();
        notJpeg[1] = 0;
        deliver(s, AT, 77, notJpeg);
        assertNull(s.latest("MobileAlpha"), "not a JPEG: not kept");
    }

    @Test
    void asked3TimesWithoutItThePictureRestsAndTheWindowClosesAsBefore() {
        SnapshotStore s = store(null);
        byte[] hello = hello("MobileAlpha", SleepSnapshot.block(5, 1, 9000));
        for (int i = 0; i < SnapshotStore.TRIES; i++) {
            assertNotNull(s.onHello(AT, hello).get(), "ask " + (i + 1));
            mono.addAndGet(SnapshotStore.PIECES_WAIT_MS);
        }
        assertEquals(SnapshotStore.Reply.NONE, s.onHello(AT, hello), "given up for now: 'sleep on' as ever");
        mono.addAndGet(SnapshotStore.REST_MS);
        assertNotNull(s.onHello(AT, hello).get(), "a later check-in asks again");
    }

    @Test
    void whileADroneMayFlyTheAskWaitsForTheBackgroundsTurn() {
        SnapshotStore s = store(null);
        byte[] hello = hello("MobileAlpha", SleepSnapshot.block(9, 1, 12_000));
        slowed.set(true);
        try (NetBudget.Permit tile = budget.tryTake(true, 10_000)) { // a map tile is being fetched
            assertNotNull(tile);
            assertEquals(SnapshotStore.Reply.NONE, s.onHello(AT, hello), "no turn now: the next check-in asks");
        }
        SnapshotStore.Reply r = s.onHello(AT, hello);
        assertNotNull(r.get(), "its turn");
        assertEquals(NetBudget.BURST_BYTES - 10_000 - 12_000, budget.tokensNow(), 1.0, "its bytes counted");
        assertEquals(0, budget.inFlightNow());
    }

    @Test
    void aNewerPictureReplacesTheOldAndALateOlderOneDoesNot() {
        SnapshotStore s = store(null);
        byte[] a = picture(2000, 3), b = picture(2500, 4);
        s.onHello(AT, hello("MobileAlpha", SleepSnapshot.block(100, 1800, a.length))); // 30 min old
        s.onHello(AT, hello("MobileAlpha", SleepSnapshot.block(200, 10, b.length)));
        deliver(s, AT, 200, b);
        deliver(s, AT, 100, a); // its pieces came late
        assertEquals(200, s.latest("MobileAlpha").id(), "the newest kept");
        // the next one replaces it
        byte[] c = picture(2100, 5);
        wall.addAndGet(30 * 60_000L);
        s.onHello(AT, hello("MobileAlpha", SleepSnapshot.block(300, 2, c.length)));
        deliver(s, AT, 300, c);
        assertEquals(300, s.latest("MobileAlpha").id());
        assertNull(s.latest("MobileBravo"));
    }

    /** As NameService files check-ins: one from another address than the name map's gives that name nothing. */
    @Test
    void aCheckInFromAnotherAddressOfAKnownNameIsNotFiled() {
        Map<String, String> saved = new HashMap<>();
        Names names = new Names(null, saved::putAll);
        names.seen(new Names.Reply(Names.Kind.PHONE, "MobileAlpha", "phone", "2.3.0-pc.58"), AT, "phone-a");
        SnapshotStore s = store(names);
        byte[] hello = hello("MobileAlpha", SleepSnapshot.block(11, 1, 1500));
        assertEquals(SnapshotStore.Reply.NONE, s.onHello(ELSEWHERE, hello));
        assertNotNull(s.onHello(AT, hello).get(), "from its own address: asked for");
        assertNotNull(s.onHello(AT, hello("MobileBravo", SleepSnapshot.block(12, 1, 1500))).get(), "a name the map hasn't: as NameService files it");
    }

    /** A check-in with no picture block: the phone has none (a new sleep, none taken yet), or it is an older one. */
    static byte[] helloWithout(String name, double lat, double lon) {
        return FleetProtocol.hello(new byte[]{PacketIds.SLEEP_HELLO, 80, 0, 5, 0x0F, (byte) 0xA0, 0, 0},
                new FleetProtocol.Status(80, false, 3, 1, 9, 251, 2, 5, 0), new FleetProtocol.Where(name, 2, lat, lon, 3), KEY);
    }

    static byte[] helloAt(String name, double lat, double lon, byte[] block) {
        byte[] head = {PacketIds.SLEEP_HELLO, 80, 0, 5, 0x0F, (byte) 0xA0, 0, 0};
        FleetProtocol.Status status = new FleetProtocol.Status(80, false, 3, 1, 9, 251, 2, 5, 0);
        return FleetProtocol.hello(head, status, new FleetProtocol.Where(name, 2, lat, lon, 3), null, block, KEY);
    }

    /**
     * G10 (review 2026-11-25): a picture that came whole and was not kept (not a JPEG) was asked for again at every
     * check-in - its ask was forgotten with its pieces, and the next hello made a new one, past TRIES and REST_MS.
     */
    @Test
    void aWholePictureNotKeptIsNotAskedForAgain() {
        SnapshotStore s = store(null);
        byte[] bad = picture(3000, 6);
        bad[1] = 0; // not a JPEG
        byte[] hello = hello("MobileAlpha", SleepSnapshot.block(41, 5, bad.length));
        assertNotNull(s.onHello(AT, hello).get());
        deliver(s, AT, 41, bad);
        assertNull(s.latest("MobileAlpha"));
        for (int i = 0; i < 5; i++) {
            mono.addAndGet(SnapshotStore.PIECES_WAIT_MS);
            assertEquals(SnapshotStore.Reply.NONE, s.onHello(AT, hello), "check-in " + i + ": that one came, it is not asked again");
        }
        // the phone's next picture is asked for as ever
        assertNotNull(s.onHello(AT, hello("MobileAlpha", SleepSnapshot.block(42, 5, 2000))).get());
    }

    /**
     * G10: the PC's wall clock stepped back an hour between two pictures - the newer one was taken for the older and
     * thrown away (then asked for again at every check-in). Ordered by when this PC heard their ages (MonoClock).
     */
    @Test
    void aNewerPictureIsKeptThoughThePcsClockSteppedBack() {
        SnapshotStore s = store(null);
        byte[] a = picture(2000, 7), b = picture(2100, 8);
        s.onHello(AT, hello("MobileAlpha", SleepSnapshot.block(500, 10, a.length)));
        deliver(s, AT, 500, a);
        mono.addAndGet(30 * 60_000L);
        wall.addAndGet(-3_600_000L); // NTP stepped the PC's clock back
        byte[] helloB = hello("MobileAlpha", SleepSnapshot.block(600, 10, b.length));
        assertNotNull(s.onHello(AT, helloB).get());
        deliver(s, AT, 600, b);
        assertEquals(600, s.latest("MobileAlpha").id(), "the newer one");
        mono.addAndGet(SnapshotStore.PIECES_WAIT_MS);
        assertEquals(SnapshotStore.Reply.NONE, s.onHello(AT, helloB), "had: not asked again");
    }

    /**
     * G9 (review 2026-11-25): a picture stayed by the drone's name for the whole run - shown "2 H AGO" for a drone
     * asleep somewhere else now. A check-in that says no picture (its new sleep dropped the one before) drops it here.
     */
    @Test
    void aNewSleepDropsThePictureOfBefore() {
        Map<String, String> saved = new HashMap<>();
        Names names = new Names(null, saved::putAll);
        names.seen(new Names.Reply(Names.Kind.PHONE, "MobileAlpha", "phone", "2.3.0-pc.58"), AT, "phone-a");
        SnapshotStore s = store(names);
        byte[] a = picture(2000, 9);
        s.onHello(AT, hello("MobileAlpha", SleepSnapshot.block(700, 60, a.length)));
        deliver(s, AT, 700, a);
        assertNotNull(s.latest("MobileAlpha"));
        s.onHello(ELSEWHERE, helloWithout("MobileAlpha", 59.91, 10.75));
        assertNotNull(s.latest("MobileAlpha"), "a check-in from another address than its own says nothing of it");
        s.onHello(AT, helloWithout("MobileAlpha", 59.91, 10.75));
        assertNull(s.latest("MobileAlpha"), "its new sleep has no picture yet: nor this PC");
    }

    /**
     * A sleep notice as the phone sends it in a mode change's countdown (Udp.sendSleepNotice): flagged, its mode in the
     * status block, the notice block - and never a picture block.
     */
    static byte[] noticeOf(String name, int mode, int intervalMin, int source, double lat, double lon) {
        byte[] head = {PacketIds.SLEEP_HELLO, 80, 0, (byte) intervalMin, 0x0F, (byte) 0xA0,
                (byte) (de.droiddrone.common.OverwatchProtocol.HELLO_NOTICE | (mode == 3 ? de.droiddrone.common.OverwatchProtocol.HELLO_OVERWATCH : 0)), 0};
        FleetProtocol.Status status = new FleetProtocol.Status(80, false, 3, 1, 9, 251, mode, intervalMin, 0);
        FleetProtocol.Notice n = new FleetProtocol.Notice(Double.NaN, FleetProtocol.Notice.HEADING_NONE, -1, -1, mode == 1 ? 0 : intervalMin * 60);
        return FleetProtocol.hello(head, status, new FleetProtocol.Where(name, source, lat, lon, 3), n, KEY);
    }

    /**
     * 2026-11-25 (test day, AG-POWER; the lab): a drone in deep sleep sent its picture at a check-in and was put to
     * STANDBY at its next one. Its standby notices say no picture (a notice never carries the block), and the PC dropped
     * the picture the phone still keeps (standby is no new sleep): its hover said NO PICTURE YET. A new deep sleep's or
     * overwatch's notice still drops it (the phone drops its own as that sleep begins).
     */
    @Test
    void aStandbyNoticeKeepsThePictureANewSleepsDropsIt() {
        SnapshotStore s = store(null);
        byte[] a = picture(2000, 12);
        s.onHello(AT, hello("MobileAlpha", SleepSnapshot.block(1000, 60, a.length)));
        deliver(s, AT, 1000, a);
        assertNotNull(s.latest("MobileAlpha"));
        for (int i = 0; i < 3; i++) assertEquals(SnapshotStore.Reply.NONE, s.onHello(AT, noticeOf("MobileAlpha", 1, 0, 2, 59.91, 10.75)));
        assertNotNull(s.latest("MobileAlpha"), "STANDBY's notices: the phone keeps its picture - so does this PC");
        assertEquals(1000, s.latest("MobileAlpha").id());
        s.onHello(AT, noticeOf("MobileAlpha", 3, 5, 2, 59.91, 10.75));
        assertNull(s.latest("MobileAlpha"), "OVERWATCH's notice: a new sleep, its picture of before goes");
        s.onHello(AT, hello("MobileAlpha", SleepSnapshot.block(1001, 60, a.length)));
        deliver(s, AT, 1001, a);
        s.onHello(AT, noticeOf("MobileAlpha", 2, 5, 2, 59.91, 10.75));
        assertNull(s.latest("MobileAlpha"), "DEEP SLEEP's notice: the same");
    }

    /**
     * 2026-11-25 (test day, AG-POWER; the lab): a drone's place is its FC's GPS or, without a fresh fix, its phone's own
     * (a name reply in STANDBY just after a deep sleep: the FC's fix is older than 10 s). In the lab the phone stands at
     * the launch point, its SITL drone kilometres off - a picture of a check-in that said the FC's place was hidden by a
     * reply that said the phone's. Two receivers' places say nothing of a move: compared only from the same one.
     */
    @Test
    void aPlaceFromTheOtherGpsDoesNotHideThePicture() {
        SnapshotStore s = store(null);
        byte[] a = picture(2000, 13);
        byte[] fromFc = FleetProtocol.hello(new byte[]{PacketIds.SLEEP_HELLO, 80, 0, 1, 0x0F, (byte) 0xA0, 0, 0},
                new FleetProtocol.Status(80, false, 3, 1, 9, 251, 2, 1, 0), new FleetProtocol.Where("MobileAlpha", 1, 60.95, 11.40, 40), null,
                SleepSnapshot.block(1100, 30, a.length), KEY);
        s.onHello(AT, fromFc);
        deliver(s, AT, 1100, a);
        Names.Position phoneFar = new Names.Position(false, 60.92, 11.40, 5, Boolean.FALSE, false, "", 1);
        Names.Position fcHere = new Names.Position(true, 60.9501, 11.4001, 1, Boolean.FALSE, false, "", 1);
        Names.Position fcFar = new Names.Position(true, 60.92, 11.40, 1, Boolean.FALSE, false, "", 0);
        assertNotNull(s.latest("MobileAlpha", phoneFar), "the phone's own place 3 km off: another receiver - shown");
        assertNotNull(s.latest("MobileAlpha", fcHere), "its FC's place there: shown");
        assertNull(s.latest("MobileAlpha", fcFar), "its FC's place 3 km off: elsewhere - not shown");
        assertNotNull(s.latest("MobileAlpha", (Names.Position) null), "its place not known: shown");
        // the other way round: a picture of a check-in that said the phone's own place
        byte[] b = picture(2000, 14);
        s.onHello(AT, helloAt("MobileAlpha", 59.91, 10.75, SleepSnapshot.block(1200, 30, b.length)));
        deliver(s, AT, 1200, b);
        assertNotNull(s.latest("MobileAlpha", new Names.Position(true, 59.95, 10.75, 1, Boolean.FALSE, false, "", 1)), "its FC's place: shown");
        assertNull(s.latest("MobileAlpha", new Names.Position(false, 59.95, 10.75, 1, Boolean.FALSE, false, "", 1)), "its phone 4 km off: not shown");
    }

    /** G9: while it is reported 50 m or more from where its picture's sleep was, that picture isn't shown. */
    @Test
    void aPictureFromAnotherPlaceIsNotShown() {
        SnapshotStore s = store(null);
        byte[] a = picture(2000, 10);
        s.onHello(AT, helloAt("MobileAlpha", 59.91, 10.75, SleepSnapshot.block(800, 60, a.length)));
        deliver(s, AT, 800, a);
        assertNotNull(s.latest("MobileAlpha", 59.9101, 10.7502), "11 m: GPS wanders - shown");
        assertNotNull(s.latest("MobileAlpha", Double.NaN, Double.NaN), "its place not known now: shown");
        assertNull(s.latest("MobileAlpha", 59.92, 10.75), "a kilometre away: not shown");
        assertNotNull(s.latest("MobileAlpha", 59.91, 10.75), "back there (or its GPS settled): shown again");
        // asleep somewhere else with a new picture said: the old one isn't shown there while the new one comes
        byte[] c = picture(2000, 11);
        assertNotNull(s.onHello(AT, helloAt("MobileAlpha", 60.10, 10.75, SleepSnapshot.block(900, 5, c.length))).get());
        assertNull(s.latest("MobileAlpha", 60.10, 10.75), "its check-in from 20 km away");
        deliver(s, AT, 900, c);
        assertEquals(900, s.latest("MobileAlpha", 60.10, 10.75).id(), "the new one, of there");
    }

    /**
     * G11 (review 2026-11-25): a JPEG of a few hundred bytes that says it is 20000 x 20000 was decoded on Swing's
     * thread - the PC ran out of memory (an OutOfMemoryError, not caught), and the hover's ticker tried again each second.
     */
    @Test
    void aPictureThatSaysItIsHugeIsNotDecoded() throws Exception {
        byte[] jpeg = withSize(jpegOf(16, 16), 20000, 20000);
        assertTrue(jpeg.length < 1000, "a small file: " + jpeg.length);
        SnapshotStore s = store(null);
        s.onHello(AT, hello("MobileAlpha", SleepSnapshot.block(31, 1, jpeg.length)));
        deliver(s, AT, 31, jpeg);
        SnapshotStore.Snapshot snap = s.latest("MobileAlpha");
        assertNotNull(snap);
        for (int i = 0; i < 2; i++) {
            java.awt.image.BufferedImage got;
            try {
                got = snap.image();
            } catch (Throwable t) { // an OutOfMemoryError caught here: JUnit would end the run on it
                fail("decoding threw " + t);
                return;
            }
            assertNull(got, "not a picture of ours");
        }
        byte[] big = jpegOf(1921, 1080);
        assertNull(new SnapshotStore.Snapshot("MobileAlpha", 32, big, 0).image(), "over 1920 x 1080: not shown");
        assertNotNull(new SnapshotStore.Snapshot("MobileAlpha", 33, jpegOf(1080, 1920), 0).image(), "upright 1080 x 1920: shown");
    }

    private static byte[] jpegOf(int w, int h) throws java.io.IOException {
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_RGB);
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(img, "jpg", out);
        return out.toByteArray();
    }

    /** The JPEG with its frame header (SOF0) saying another size. */
    private static byte[] withSize(byte[] jpeg, int w, int h) {
        byte[] b = jpeg.clone();
        int i = 2;
        while (i + 9 < b.length && (b[i] & 0xff) == 0xFF) {
            int marker = b[i + 1] & 0xff, len = (b[i + 2] & 0xff) << 8 | (b[i + 3] & 0xff);
            if (marker == 0xC0) {
                b[i + 5] = (byte) (h >> 8);
                b[i + 6] = (byte) h;
                b[i + 7] = (byte) (w >> 8);
                b[i + 8] = (byte) w;
                return b;
            }
            i += 2 + len;
        }
        throw new AssertionError("no SOF0");
    }

    @Test
    void theSnapshotDecodesARealJpeg() throws Exception {
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(320, 180, java.awt.image.BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = img.createGraphics();
        g.setColor(java.awt.Color.GREEN);
        g.fillRect(0, 0, 320, 180);
        g.dispose();
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(img, "jpg", out);
        byte[] jpeg = out.toByteArray();
        SnapshotStore s = store(null);
        s.onHello(AT, hello("MobileAlpha", SleepSnapshot.block(21, 1, jpeg.length)));
        deliver(s, AT, 21, jpeg);
        java.awt.image.BufferedImage back = s.latest("MobileAlpha").image();
        assertNotNull(back);
        assertEquals(320, back.getWidth());
        assertEquals(180, back.getHeight());
        assertTrue(((back.getRGB(160, 90) >> 8) & 0xff) > 200, "green");
    }
}
