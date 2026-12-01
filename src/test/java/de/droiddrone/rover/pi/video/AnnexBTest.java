package de.droiddrone.rover.pi.video;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** AnnexB on hand-made streams: both codecs, picture boundaries, garbage, a start mid-stream, idle cuts. */
class AnnexBTest {
    // H.264 NAL units: SPS (0x67), PPS (0x68), AUD (0x09), SEI (0x06), IDR slice (0x65), non-IDR slice (0x41).
    // Slice byte 2: 0x88 = first_mb_in_slice 0 (a new picture), 0x48 = first_mb_in_slice != 0 (a later slice).
    static final byte[] SPS = {0x67, 0x42, (byte) 0xC0, 0x1E, (byte) 0x95, (byte) 0xA0, 0x50, 0x17, (byte) 0xFC, (byte) 0xB8, 0x08};
    static final byte[] PPS = {0x68, (byte) 0xCE, 0x3C, (byte) 0x80};
    static final byte[] AUD = {0x09, (byte) 0xF0};
    static final byte[] IDR = {0x65, (byte) 0x88, (byte) 0x84, 0x00, 0x33, (byte) 0xFF, 0x00, 0x00, 0x03, 0x01, 0x7E};
    static final byte[] IDR_SLICE2 = {0x65, (byte) 0x48, (byte) 0x84, 0x12, 0x34};
    static final byte[] P1 = {0x41, (byte) 0x9A, 0x21, 0x6C, 0x45, 0x7F};
    static final byte[] P2 = {0x41, (byte) 0x9A, 0x42, 0x3C, 0x22};

    // H.265: VPS 0x40 0x01, SPS 0x42 0x01, PPS 0x44 0x01, IDR_W_RADL 0x26 0x01, TRAIL_R 0x02 0x01, suffix SEI 0x50 0x01,
    // AUD 0x46 0x01. Slice byte 3 bit 7 = first_slice_segment_in_pic_flag.
    static final byte[] VPS = {0x40, 0x01, 0x0C, 0x01, (byte) 0xFF, (byte) 0xFF};
    static final byte[] HSPS = {0x42, 0x01, 0x01, 0x01, 0x60};
    static final byte[] HPPS = {0x44, 0x01, (byte) 0xC1, 0x72};
    static final byte[] HIDR = {0x26, 0x01, (byte) 0xAF, 0x19, (byte) 0x80, 0x74};
    static final byte[] HTRAIL = {0x02, 0x01, (byte) 0xD0, 0x2A, 0x11};
    static final byte[] HTRAIL_SEG2 = {0x02, 0x01, (byte) 0x40, 0x2A, 0x11};
    static final byte[] HSUFFIX_SEI = {0x50, 0x01, 0x05, 0x02};

    static byte[] stream(byte[]... nals) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        boolean four = true;
        for (byte[] n : nals) {
            if (four) o.write(0);
            o.writeBytes(new byte[]{0, 0, 1});
            o.writeBytes(n);
            four = !four; // 3- and 4-byte start codes mixed
        }
        return o.toByteArray();
    }

    static byte[] au(byte[]... nals) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] n : nals) {
            o.writeBytes(new byte[]{0, 0, 0, 1});
            o.writeBytes(n);
        }
        return o.toByteArray();
    }

    static List<AnnexB.AccessUnit> parse(byte[] s, int chunk) {
        List<AnnexB.AccessUnit> out = new ArrayList<>();
        AnnexB p = new AnnexB(out::add);
        for (int i = 0; i < s.length; i += chunk) p.feed(s, i, Math.min(chunk, s.length - i));
        p.flush();
        return out;
    }

    @Test
    void h264PicturesAreCutAtTheNextPicturesFirstNal() {
        byte[] s = stream(SPS, PPS, IDR, IDR_SLICE2, AUD, P1, P2, SPS, PPS, IDR);
        for (int chunk : new int[]{1, 2, 3, 7, 1000}) {
            List<AnnexB.AccessUnit> aus = parse(s, chunk);
            assertEquals(4, aus.size(), "chunk " + chunk);
            assertArrayEquals(au(SPS, PPS, IDR, IDR_SLICE2), aus.get(0).data);
            assertTrue(aus.get(0).keyFrame);
            assertTrue(aus.get(0).hasParameterSets);
            assertArrayEquals(au(AUD, P1), aus.get(1).data);
            assertFalse(aus.get(1).keyFrame);
            assertArrayEquals(au(P2), aus.get(2).data);
            assertArrayEquals(au(SPS, PPS, IDR), aus.get(3).data);
            assertEquals(AnnexB.Codec.H264, aus.get(0).codec);
        }
    }

    @Test
    void aPictureIsHandedOutAsSoonAsTheNextOnesHeaderIsIn() {
        List<AnnexB.AccessUnit> out = new ArrayList<>();
        AnnexB p = new AnnexB(out::add);
        byte[] s = stream(SPS, PPS, IDR, P1);
        int p1 = s.length - P1.length; // where P1's header begins
        p.feed(s, 0, p1 + 1);
        assertEquals(0, out.size(), "one byte of P1's header: not yet");
        p.feed(s, p1 + 1, 1);
        assertEquals(1, out.size(), "its first_mb_in_slice bit is in: the IDR picture goes");
        assertArrayEquals(au(SPS, PPS, IDR), out.get(0).data);
    }

    @Test
    void h265PicturesSuffixSeiStaysWithItsPicture() {
        byte[] s = stream(VPS, HSPS, HPPS, HIDR, HSUFFIX_SEI, HTRAIL, HTRAIL_SEG2, HTRAIL);
        List<AnnexB.AccessUnit> aus = parse(s, 3);
        assertEquals(3, aus.size());
        assertEquals(AnnexB.Codec.H265, aus.get(0).codec);
        assertArrayEquals(au(VPS, HSPS, HPPS, HIDR, HSUFFIX_SEI), aus.get(0).data);
        assertTrue(aus.get(0).keyFrame);
        assertArrayEquals(au(HTRAIL, HTRAIL_SEG2), aus.get(1).data);
        assertFalse(aus.get(1).keyFrame);
    }

    @Test
    void theParameterSetsAreKeptAsTheCodecConfig() {
        List<AnnexB.AccessUnit> out = new ArrayList<>();
        AnnexB p = new AnnexB(out::add);
        byte[] s = stream(VPS, HSPS, HPPS, HIDR, HTRAIL);
        p.feed(s, 0, s.length);
        assertArrayEquals(au(VPS, HSPS, HPPS), p.parameterSets());
        assertArrayEquals(HSPS, p.sps());
        int v = p.parameterSetsVersion();
        byte[] again = stream(VPS, HSPS, HPPS, HIDR);
        p.feed(again, 0, again.length);
        assertEquals(v, p.parameterSetsVersion(), "the same sets again: no change");
    }

    @Test
    void garbageAndAStartMidStreamAreSkippedUpToTheFirstParameterSet() {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.writeBytes(new byte[]{0x12, 0x00, 0x7F, 0x00, 0x00, (byte) 0x99, 0x55}); // no start code
        o.writeBytes(stream(P1, P2)); // slices of a picture joined in the middle: codec not known yet
        o.writeBytes(stream(SPS, PPS, IDR, P1));
        List<AnnexB.AccessUnit> aus = parse(o.toByteArray(), 5);
        assertEquals(2, aus.size());
        assertTrue(aus.get(0).keyFrame);
        assertArrayEquals(au(SPS, PPS, IDR), aus.get(0).data);
        assertArrayEquals(au(P1), aus.get(1).data);
    }

    @Test
    void aPictureOverTheLimitIsDroppedAndTheNextOnesCome() {
        byte[] big = new byte[3000];
        big[0] = 0x41;
        big[1] = (byte) 0x9A;
        java.util.Arrays.fill(big, 2, big.length, (byte) 0x55);
        List<AnnexB.AccessUnit> out = new ArrayList<>();
        AnnexB p = new AnnexB(null, 1024, out::add);
        byte[] s = stream(SPS, PPS, IDR, big, P1, P2);
        p.feed(s, 0, s.length);
        p.flush();
        assertEquals(3, out.size());
        assertEquals(1, p.oversize());
        assertArrayEquals(au(P1), out.get(1).data);
    }

    @Test
    void codecDetection() {
        assertEquals(AnnexB.Codec.H264, AnnexB.detect(0x67, 0x42));
        assertEquals(AnnexB.Codec.H264, AnnexB.detect(0x27, 0x00));
        assertEquals(AnnexB.Codec.H265, AnnexB.detect(0x40, 0x01));
        assertEquals(AnnexB.Codec.H265, AnnexB.detect(0x42, 0x01));
        assertNull(AnnexB.detect(0x44, 0x01), "a PPS doesn't decide");
        assertNull(AnnexB.detect(0x65, 0x88), "a slice doesn't decide");
        assertNull(AnnexB.detect(0xE7, 0x00), "forbidden bit");
    }

    @Test
    void idleClosesAPictureAtOnceAndAStartCodeAfterItIsFine() {
        List<AnnexB.AccessUnit> out = new ArrayList<>();
        AnnexB p = new AnnexB(out::add);
        byte[] first = stream(SPS, PPS, IDR);
        p.feed(first, 0, first.length);
        assertEquals(0, out.size(), "without idle: the IDR waits for the next picture");
        assertTrue(p.idle());
        assertEquals(1, out.size());
        assertTrue(out.get(0).closedByIdle);
        assertArrayEquals(au(SPS, PPS, IDR), out.get(0).data);
        byte[] next = stream(P1);
        p.feed(next, 0, next.length);
        assertTrue(p.idle());
        assertEquals(2, out.size());
        assertArrayEquals(au(P1), out.get(1).data);
        assertEquals(0, p.wrongCuts());
        assertFalse(p.idle(), "nothing in hand");
    }

    @Test
    void anIdleCutTooEarlyIsCountedAndTheGuessStopsAfterThree() {
        List<AnnexB.AccessUnit> out = new ArrayList<>();
        AnnexB p = new AnnexB(out::add);
        byte[] s = stream(SPS, PPS, IDR);
        p.feed(s, 0, s.length);
        for (int i = 0; i < AnnexB.MAX_WRONG_CUTS; i++) {
            assertTrue(p.idleCutsOn());
            byte[] slice1 = stream(P1);
            p.feed(slice1, 0, slice1.length);
            assertTrue(p.idle());
            // the picture went on: its second slice (first_mb_in_slice != 0)
            byte[] slice2 = stream(new byte[]{0x41, 0x48, 0x11, 0x22});
            p.feed(slice2, 0, slice2.length);
            assertEquals(i + 1, p.wrongCuts());
        }
        assertFalse(p.idleCutsOn());
        byte[] more = stream(P1);
        p.feed(more, 0, more.length);
        assertFalse(p.idle(), "switched off: the exact rule only");
        // a cut in the middle of a NAL: bytes with no start code
        AnnexB q = new AnnexB(out::add);
        q.feed(s, 0, s.length);
        assertTrue(q.idle());
        q.feed(new byte[]{0x55, 0x66}, 0, 2);
        assertEquals(1, q.wrongCuts());
    }
}
