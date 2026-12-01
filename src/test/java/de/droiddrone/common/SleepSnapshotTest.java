package de.droiddrone.common;

import de.droiddrone.pc.ControlLink;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25: a sleeping phone's camera picture on the wire (SleepSnapshot) - the check-in's block where an older PC
 * never reads, the PC's ask, the pieces and their assembly, and the 30 min rule.
 */
class SleepSnapshotTest {
    private static final String KEY = "DD";
    private static final FleetProtocol.Status STATUS = new FleetProtocol.Status(80, false, 3, 1, 9, 251, 2, 5, 7);
    private static final FleetProtocol.Where WHERE = new FleetProtocol.Where("MobileAlpha", 2, 59.91, 10.75, 12);

    private static byte[] head(int owFlags) {
        return new byte[]{PacketIds.SLEEP_HELLO, 80, 0, 5, 0x0F, (byte) 0xA0, (byte) owFlags, 0};
    }

    @Test
    void theCheckInSaysWhichPictureAfterItsWhereBlock() {
        long id = 1_764_000_000_000L;
        byte[] hello = FleetProtocol.hello(head(0), STATUS, WHERE, null, SleepSnapshot.block(id, 754, 12_345), KEY);
        SleepSnapshot.Said s = SleepSnapshot.read(hello, hello.length, KEY);
        assertNotNull(s);
        assertEquals("MobileAlpha", s.name);
        assertEquals(id, s.id);
        assertEquals(754, s.ageS);
        assertEquals(12_345, s.size);
        assertNull(SleepSnapshot.read(hello, hello.length, "another key"), "another key: nothing");
    }

    @Test
    void anOlderPhonesCheckInSaysNone() {
        byte[] hello = FleetProtocol.hello(head(0), STATUS, WHERE, KEY);
        assertNull(SleepSnapshot.read(hello, hello.length, KEY));
        byte[] pc22 = {PacketIds.SLEEP_HELLO, 80, 0, 5, 0x0F, (byte) 0xA0};
        assertNull(SleepSnapshot.read(pc22, pc22.length, KEY), "the six bytes of pc.22");
        assertNull(SleepSnapshot.read(null, 0, KEY));
        // cut short inside the block: none
        byte[] full = FleetProtocol.hello(head(0), STATUS, WHERE, null, SleepSnapshot.block(5, 1, 100), KEY);
        assertNull(SleepSnapshot.read(full, full.length - 1, KEY));
    }

    /** An older PC reads the check-in as before: status, where, notice - the block after them changes nothing. */
    @Test
    void anOlderPcReadsTheCheckInAsBefore() {
        byte[] block = SleepSnapshot.block(99, 10, 15_000);
        byte[] plain = FleetProtocol.hello(head(OverwatchProtocol.HELLO_OVERWATCH), STATUS, WHERE, KEY);
        byte[] withBlock = FleetProtocol.hello(head(OverwatchProtocol.HELLO_OVERWATCH), STATUS, WHERE, null, block, KEY);
        assertEquals(plain.length + block.length, withBlock.length);
        assertArrayEquals(plain, Arrays.copyOf(withBlock, plain.length), "the block only at the end");
        ControlLink.SleepHello a = ControlLink.SleepHello.read(plain, plain.length, 1), b = ControlLink.SleepHello.read(withBlock, withBlock.length, 1);
        assertEquals(a.batteryPercent(), b.batteryPercent());
        assertEquals(a.owFlags(), b.owFlags());
        assertEquals(a.status().token, b.status().token);
        assertEquals(a.status().mode, b.status().mode);
        FleetProtocol.Where w = FleetProtocol.Where.read(withBlock, 8 + FleetProtocol.STATUS_BYTES, withBlock.length, KEY);
        assertEquals("MobileAlpha", w.name);
        assertEquals(59.91, w.lat, 1e-6);
        assertNull(FleetProtocol.Notice.read(withBlock, withBlock.length, KEY), "no notice flag: none read");

        // a sleep notice with the block after it: the notice reads as ever, the block is found behind it
        FleetProtocol.Notice n = new FleetProtocol.Notice(123.4, FleetProtocol.Notice.HEADING_PHONE, 3, 5, 300);
        byte[] notice = FleetProtocol.hello(head(OverwatchProtocol.HELLO_NOTICE), STATUS, WHERE, n, block, KEY);
        FleetProtocol.Notice read = FleetProtocol.Notice.read(notice, notice.length, KEY);
        assertNotNull(read);
        assertEquals(123.4, read.headingDeg, 0.05);
        assertEquals(300, read.nextCheckInS);
        SleepSnapshot.Said s = SleepSnapshot.read(notice, notice.length, KEY);
        assertNotNull(s, "found after the notice's block");
        assertEquals(99, s.id);
        // no Where block: no tail either (the PC finds it only after one)
        byte[] noWhere = FleetProtocol.hello(head(0), STATUS, null, null, block, KEY);
        assertEquals(8 + FleetProtocol.STATUS_BYTES, noWhere.length);
    }

    @Test
    void thePcsAskCarriesTheKeyAndTheId() {
        byte[] get = SleepSnapshot.get(KEY, 1234567890123L);
        assertEquals(PacketIds.SNAPSHOT_GET, get[0]);
        assertEquals(1234567890123L, SleepSnapshot.readGet(get, get.length, KEY));
        assertEquals(0, SleepSnapshot.readGet(get, get.length, "XX"), "another key");
        assertEquals(0, SleepSnapshot.readGet(get, get.length - 1, KEY), "cut short");
        assertEquals(0, SleepSnapshot.readGet(new byte[]{PacketIds.SLEEP_HELLO}, 1, KEY));
        // a sleeping phone stays awake for it (its pieces leave) - with its key only
        SessionGate gate = new SessionGate(KEY);
        assertTrue(SleepWake.kind(get[0]));
        assertTrue(SleepWake.holdsAwake(get, get.length, gate, false));
        byte[] other = SleepSnapshot.get("XX", 5);
        assertFalse(SleepWake.holdsAwake(other, other.length, gate, false));
    }

    @Test
    void thePiecesMakeThePictureInAnyOrder() {
        byte[] jpeg = fakeJpeg(15_000);
        long id = 42;
        List<byte[]> pieces = SleepSnapshot.pieces(id, jpeg);
        assertEquals(15, pieces.size());
        for (byte[] p : pieces) assertTrue(p.length < 1100, "a datagram under the link's 1100: " + p.length);
        List<byte[]> shuffled = new ArrayList<>(pieces);
        Collections.shuffle(shuffled, new Random(7));
        SleepSnapshot.Assembly a = new SleepSnapshot.Assembly(id, jpeg.length);
        byte[] lost = shuffled.remove(3);
        for (byte[] p : shuffled) assertFalse(a.add(SleepSnapshot.readPiece(p, p.length)));
        assertFalse(a.whole(), "one lost");
        assertFalse(a.add(SleepSnapshot.readPiece(shuffled.get(0), shuffled.get(0).length)), "a piece twice: no harm");
        assertTrue(a.add(SleepSnapshot.readPiece(lost, lost.length)), "the lost one again: whole");
        assertArrayEquals(jpeg, a.bytes());
        assertTrue(SleepSnapshot.looksLikeJpeg(a.bytes()));
        // another picture's piece is not taken
        byte[] other = SleepSnapshot.pieces(43, jpeg).get(0);
        assertFalse(new SleepSnapshot.Assembly(id, jpeg.length).add(SleepSnapshot.readPiece(other, other.length)));
        // a small one is one piece
        assertEquals(1, SleepSnapshot.pieces(1, fakeJpeg(900)).size());
    }

    @Test
    void aPieceThatCantBeInAPictureIsNotRead() {
        byte[] p = SleepSnapshot.pieces(7, fakeJpeg(3000)).get(1);
        assertNotNull(SleepSnapshot.readPiece(p, p.length));
        assertNull(SleepSnapshot.readPiece(p, p.length - 1), "cut short");
        byte[] moved = p.clone();
        Bytes.putInt(moved, 13, 1000); // not on a piece's place
        assertNull(SleepSnapshot.readPiece(moved, moved.length));
        byte[] huge = p.clone();
        Bytes.putInt(huge, 9, SleepSnapshot.MAX_TOTAL + 1);
        assertNull(SleepSnapshot.readPiece(huge, huge.length));
        assertNull(SleepSnapshot.readPiece(new byte[]{PacketIds.SNAPSHOT_PIECE}, 1));
        assertFalse(SleepSnapshot.isPiece(new byte[]{PacketIds.SLEEP_HELLO, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0}, 18));
        assertFalse(SleepSnapshot.looksLikeJpeg(new byte[]{1, 2, 3, 4}));
    }

    /** The pilot's 30 min, as one constant; a check-in a little early still counts (not 35 min at 5 min checks). */
    @Test
    void aPictureIsDueAtTheFirstCheckAndThenEvery30Min() {
        assertEquals(30 * 60_000L, SleepSnapshot.MAX_AGE_MS);
        long t = 1_000_000;
        assertTrue(SleepSnapshot.due(SleepSnapshot.NEVER, t), "none tried since the sleep began");
        assertFalse(SleepSnapshot.due(t, t));
        assertFalse(SleepSnapshot.due(t, t + 25 * 60_000L), "the check 25 min on");
        assertTrue(SleepSnapshot.due(t, t + 30 * 60_000L - 2000), "the check 30 min on, 2 s early");
        assertFalse(SleepSnapshot.due(t, t + 30 * 60_000L - SleepSnapshot.EARLY_MS - 1));
        assertTrue(SleepSnapshot.keeps(SleepSnapshot.MAX_BYTES));
        assertFalse(SleepSnapshot.keeps(SleepSnapshot.MAX_TOTAL + 1));
        assertFalse(SleepSnapshot.keeps(0));
    }

    @Test
    void theCodesAreTheTablesAndFree() {
        assertEquals(0x57, SleepSnapshot.GET);
        assertEquals(0x59, SleepSnapshot.PIECE);
    }

    /**
     * G8 (review 2026-11-25): deep sleep's camera picture looked only at the reason overwatch last dropped to deep
     * sleep - a phone put straight into DEEP SLEEP at 5 % or hot opened its camera all the same, and one floored once
     * took no picture again until a restart. Now the battery and heat are read at each check, one reading enough.
     */
    @Test
    void deepSleepsCameraWaitsForBatteryAndCoolness() {
        int u = PowerFloor.UNKNOWN;
        assertEquals(PowerFloor.REASON_BATTERY, PowerFloor.oneReading(5, false, 0, 300), "5 %");
        assertEquals(PowerFloor.REASON_NONE, PowerFloor.oneReading(5, true, 0, 300), "5 % on its charger");
        assertEquals(PowerFloor.REASON_HEAT, PowerFloor.oneReading(80, false, PowerFloor.THERMAL_SEVERE, 300), "Android says too hot");
        assertEquals(PowerFloor.REASON_HEAT, PowerFloor.oneReading(80, false, u, PowerFloor.HOT_DECI_C), "the battery at 45 C");
        assertEquals(PowerFloor.REASON_NONE, PowerFloor.oneReading(80, false, 2, 480), "Android's word goes first");
        assertEquals(PowerFloor.REASON_NONE, PowerFloor.oneReading(PowerFloor.BATTERY_MIN, false, 0, 300));
        assertEquals(PowerFloor.REASON_NONE, PowerFloor.oneReading(u, false, u, u), "nothing known: a picture");
        assertEquals(PowerFloor.REASON_NONE, PowerFloor.oneReading(60, false, 1, 300), "charged again, cool: pictures again");
        // overwatch's floor still waits for two readings in a row
        PowerFloor f = new PowerFloor();
        assertEquals(PowerFloor.REASON_NONE, f.check(5, false, 0, 300));
        assertEquals(PowerFloor.REASON_BATTERY, f.check(5, false, 0, 300));
    }

    static byte[] fakeJpeg(int size) {
        byte[] b = new byte[size];
        new Random(size).nextBytes(b);
        b[0] = (byte) 0xFF;
        b[1] = (byte) 0xD8;
        b[size - 2] = (byte) 0xFF;
        b[size - 1] = (byte) 0xD9;
        return b;
    }
}
