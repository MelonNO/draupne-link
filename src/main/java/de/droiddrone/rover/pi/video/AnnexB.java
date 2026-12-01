package de.droiddrone.rover.pi.video;

import java.util.Arrays;

/**
 * A raw Annex-B H.264 / H.265 byte stream (what {@code ffmpeg -c:v copy -f h264|hevc|rawvideo pipe:1} writes) cut
 * into NAL units and grouped into access units (one picture each), as the bytes come. Streaming: feed it whatever a
 * read returned; it survives garbage and a start in the middle of the stream (nothing comes out before a NAL header of
 * a codec it recognises, and a picture is only handed out whole).
 *
 * <p><b>When a picture is complete.</b> Annex-B has no length fields: a NAL unit ends where the next start code begins,
 * so the LAST NAL of a picture is only known to be complete when the next picture's first bytes arrive. This parser
 * closes a picture as soon as the next one's first NAL header is in (2 / 3 bytes after its start code: an AUD, a
 * parameter set, a prefix SEI, or a slice with first_mb_in_slice == 0 / first_slice_segment_in_pic_flag == 1) - not
 * when that NAL or that picture is complete. That rule alone costs ONE FRAME INTERVAL per picture (33 ms at 30 fps):
 * ffmpeg writes a picture in one go, and the next one's start code only comes with the next picture.
 * <p>{@link #idle()} removes that wait: the reader calls it when the pipe has been quiet for a moment (RtspSource: a
 * few ms after the last byte), and a picture whose last NAL is a slice is closed then. That is a guess - right
 * whenever ffmpeg writes whole pictures, which it does with {@code -flush_packets 1} - and it is checked: the next
 * bytes must begin with a start code and a new picture. When they don't (a picture was cut, or a later slice of it
 * came), the cut is counted ({@link #wrongCuts()}), the stray bytes are dropped, and after {@link #MAX_WRONG_CUTS}
 * the guess is switched off for good: back to the exact rule.
 *
 * <p>Bounded: a picture larger than {@code maxAuBytes} is dropped (counted) and the parser goes on with the next one.
 * Not thread-safe: one reader thread. Plain Java, no AWT (the Pi is headless).
 */
public final class AnnexB {
    public enum Codec { H264, H265 }

    /** One picture: its NAL units in Annex-B form, each behind a 4-byte start code. */
    public static final class AccessUnit {
        public final Codec codec;
        public final byte[] data;
        /** H.264 IDR / H.265 IRAP picture: decodable on its own (with the parameter sets). */
        public final boolean keyFrame;
        /** It carries parameter sets in-band. */
        public final boolean hasParameterSets;
        /** System.nanoTime when its first byte was fed, and when it was closed (handed out). */
        public final long firstByteNs, closedNs;
        /** Closed by {@link #idle()} (the quiet pipe), not by the next picture's start. */
        public final boolean closedByIdle;

        AccessUnit(Codec codec, byte[] data, boolean keyFrame, boolean hasParameterSets, long firstByteNs, long closedNs,
                   boolean closedByIdle) {
            this.codec = codec;
            this.data = data;
            this.keyFrame = keyFrame;
            this.hasParameterSets = hasParameterSets;
            this.firstByteNs = firstByteNs;
            this.closedNs = closedNs;
            this.closedByIdle = closedByIdle;
        }
    }

    public interface Sink {
        void accessUnit(AccessUnit au);
    }

    /** After this many wrong idle cuts, {@link #idle()} does nothing any more. */
    public static final int MAX_WRONG_CUTS = 3;
    /** A parameter set kept for {@link #parameterSets()} is at most this long. */
    static final int MAX_PARAM_BYTES = 4096;

    private final Sink sink;
    private final int maxAuBytes;
    private Codec codec;

    // the picture being built: whole NAL units behind 4-byte start codes
    private byte[] au = new byte[64 * 1024];
    private int auLen;
    private boolean auHasVcl, auKey, auParams, auOverflow;
    private long auFirstNs;

    // the NAL being read (after its start code); inNal false = between NALs (looking for a start code)
    private byte[] nal = new byte[64 * 1024];
    private int nalLen;
    private boolean inNal, nalJudged, nalDrop, nalIsParam;
    private int nalType = -1;
    private long nalFirstNs;
    /** Zero bytes seen in a row (start code search, across feeds). */
    private int zeros;

    /** The last picture was closed by idle(): the next bytes must start a new one. */
    private boolean afterIdleCut;
    private boolean idleOff;
    private long wrongCuts, oversize, pictures, garbageBytes;

    // parameter sets: the newest of each kind (H.264: SPS, PPS; H.265: VPS, SPS, PPS)
    private final byte[][] params = new byte[3][];
    private int paramsVersion;

    /**
     * @param codec      null: found from the stream (the first parameter set decides)
     * @param maxAuBytes the largest picture accepted
     */
    public AnnexB(Codec codec, int maxAuBytes, Sink sink) {
        this.codec = codec;
        this.maxAuBytes = Math.max(1024, maxAuBytes);
        this.sink = sink;
    }

    public AnnexB(Sink sink) {
        this(null, 4 << 20, sink);
    }

    /** The codec, once known (given, or seen); null before. */
    public Codec codec() {
        return codec;
    }

    /** Pictures handed out. */
    public long pictures() {
        return pictures;
    }

    /** Pictures larger than the limit, dropped. */
    public long oversize() {
        return oversize;
    }

    /** Idle cuts that turned out wrong (see the class comment). */
    public long wrongCuts() {
        return wrongCuts;
    }

    /** Bytes thrown away: outside any NAL unit, of an unknown codec, or stray after a wrong cut. */
    public long garbageBytes() {
        return garbageBytes;
    }

    /** Idle cuts are still tried. */
    public boolean idleCutsOn() {
        return !idleOff;
    }

    /** Bytes of the picture in hand so far (its NAL units and the one being read). */
    public int pendingBytes() {
        return auLen + (inNal ? nalLen : 0);
    }

    /** Changes each time a parameter set changes. */
    public int parameterSetsVersion() {
        return paramsVersion;
    }

    /**
     * The newest parameter sets as Annex-B (4-byte start codes): H.264 SPS PPS, H.265 VPS SPS PPS - what a phone's
     * encoder gives as its codec config. Null until each of them has been seen.
     */
    public byte[] parameterSets() {
        if (codec == null) return null;
        int n = codec == Codec.H265 ? 3 : 2;
        int len = 0;
        for (int i = 0; i < n; i++) {
            if (params[i] == null) return null;
            len += 4 + params[i].length;
        }
        byte[] out = new byte[len];
        int p = 0;
        for (int i = 0; i < n; i++) {
            out[p + 3] = 1;
            System.arraycopy(params[i], 0, out, p + 4, params[i].length);
            p += 4 + params[i].length;
        }
        return out;
    }

    /** The newest SPS (its NAL, no start code), or null. */
    public byte[] sps() {
        if (codec == null) return null;
        return codec == Codec.H265 ? params[1] : params[0];
    }

    public void feed(byte[] b, int off, int len) {
        long now = System.nanoTime();
        int end = off + len;
        for (int i = off; i < end; i++) {
            int v = b[i] & 0xFF;
            if (v == 0) {
                zeros++;
                if (inNal) put((byte) 0);
                continue;
            }
            if (v == 1 && zeros >= 2) {
                // a start code: the NAL before it ends at its trailing zeros (start code or trailing_zero_8bits)
                if (inNal) {
                    nalLen = Math.max(0, nalLen - zeros);
                    endNal(now);
                }
                afterIdleCutStartCode();
                inNal = true;
                nalLen = 0;
                nalJudged = nalDrop = nalIsParam = false;
                nalType = -1;
                nalFirstNs = now;
                zeros = 0;
                continue;
            }
            zeros = 0;
            if (!inNal) {
                garbageBytes++;
                if (afterIdleCut) wrongCut(); // the picture closed by idle() went on: no start code came
                continue;
            }
            put((byte) v);
            if (!nalJudged && nalLen >= (codec == Codec.H265 ? 3 : 2)) judge(now);
        }
    }

    /**
     * The pipe has been quiet: a picture whose last NAL is a slice is closed now (see the class comment).
     * @return true if one was handed out
     */
    public boolean idle() {
        if (idleOff || !inNal || !nalJudged || nalDrop || !isVcl(nalType)) return false;
        // zeros at the end are the next start code's (the slice's own end is never a zero byte)
        int trailing = Math.min(zeros, nalLen);
        nalLen -= trailing;
        long now = System.nanoTime();
        endNal(now);
        if (!auHasVcl) return false;
        emit(now, true);
        inNal = false;
        afterIdleCut = true;
        return true;
    }

    /** End of the stream: what is complete goes out. */
    public void flush() {
        long now = System.nanoTime();
        if (inNal) {
            nalLen = Math.max(0, nalLen - zeros);
            endNal(now);
        }
        if (auHasVcl) emit(now, false);
        reset();
    }

    /** Forget the picture in hand (a new stream follows: ffmpeg restarted). Parameter sets and codec stay. */
    public void reset() {
        auLen = 0;
        auHasVcl = auKey = auParams = auOverflow = false;
        inNal = nalJudged = nalDrop = false;
        nalLen = 0;
        zeros = 0;
        afterIdleCut = false;
    }

    // ------------------------------------------------------------------ internals

    private void put(byte v) {
        if (nalDrop) return;
        if (nalLen >= maxAuBytes) {
            nalDrop = true; // a NAL larger than a whole picture may be: the picture is lost (counted when it ends)
            auOverflow = true;
            if (isVcl(nalType)) auHasVcl = true;
            return;
        }
        if (nalLen >= nal.length) nal = Arrays.copyOf(nal, Math.min(nal.length * 2, maxAuBytes));
        nal[nalLen++] = v;
    }

    /** A start code came right after an idle cut: fine so far (the NAL's header decides, see judge). */
    private void afterIdleCutStartCode() {
        // nothing: judge() checks the NAL that follows
    }

    /** The new NAL's first bytes are in: its kind, and whether it begins a new picture. */
    private void judge(long now) {
        nalJudged = true;
        int b0 = nal[0] & 0xFF, b1 = nalLen > 1 ? nal[1] & 0xFF : 0, b2 = nalLen > 2 ? nal[2] & 0xFF : 0;
        if (codec == null) codec = detect(b0, b1);
        if (codec == null || (b0 & 0x80) != 0) {
            nalDrop = true; // codec not known yet, or a forbidden bit: not a NAL this parser can use
            return;
        }
        boolean startsAu;
        if (codec == Codec.H264) {
            int type = b0 & 0x1F;
            nalType = type;
            nalIsParam = type == 7 || type == 8;
            boolean first = (type == 1 || type == 5) && (b1 & 0x80) != 0; // first_mb_in_slice ue(v) == 0
            startsAu = type == 9 || type == 7 || type == 8 || type == 6 || (type >= 14 && type <= 18) || first;
        } else {
            if ((b0 & 1) != 0 || (b1 & 0xF8) != 0) {
                nalDrop = true; // a layer other than the base one: not decoded here
                return;
            }
            int type = (b0 >> 1) & 0x3F;
            nalType = type;
            nalIsParam = type == 32 || type == 33 || type == 34;
            boolean first = type <= 31 && (b2 & 0x80) != 0; // first_slice_segment_in_pic_flag
            startsAu = type == 35 || type == 32 || type == 33 || type == 34 || type == 39 || (type >= 41 && type <= 44)
                    || (type >= 48 && type <= 55) || first;
        }
        if (afterIdleCut) {
            afterIdleCut = false;
            if (!startsAu) {
                // a later slice of the picture closed by idle(), or a NAL of it (suffix SEI, filler): cut too early
                wrongCut();
                nalDrop = true;
                return;
            }
        }
        if (auHasVcl && startsAu) emit(now, false); // the picture in hand ends where this NAL's start code began
        if (auLen == 0 && !auHasVcl) auFirstNs = nalFirstNs;
    }

    /** The NAL in hand is complete: into the picture. */
    private void endNal(long now) {
        if (!nalJudged && nalLen > 0) judge(now); // shorter than a header's 3 bytes (an AUD is 2)
        inNal = false;
        if (nalDrop || nalLen == 0 || !nalJudged) {
            if (nalLen > 0 && nalDrop && !auOverflow) garbageBytes += nalLen;
            nalLen = 0;
            return;
        }
        if (nalIsParam) keepParam();
        if (auLen + 4 + nalLen > maxAuBytes) {
            auOverflow = true;
        } else {
            if (auLen + 4 + nalLen > au.length) au = Arrays.copyOf(au, Math.min(Math.max(au.length * 2, auLen + 4 + nalLen), maxAuBytes));
            au[auLen] = 0;
            au[auLen + 1] = 0;
            au[auLen + 2] = 0;
            au[auLen + 3] = 1;
            System.arraycopy(nal, 0, au, auLen + 4, nalLen);
            auLen += 4 + nalLen;
        }
        if (isVcl(nalType)) {
            auHasVcl = true;
            if (isKey(nalType)) auKey = true;
        }
        if (nalIsParam) auParams = true;
        nalLen = 0;
    }

    private boolean isVcl(int type) {
        if (type < 0) return false;
        if (codec == Codec.H264) return type >= 1 && type <= 5;
        return type <= 31;
    }

    private boolean isKey(int type) {
        if (codec == Codec.H264) return type == 5;
        return type >= 16 && type <= 23;
    }

    private void keepParam() {
        if (nalLen > MAX_PARAM_BYTES) return;
        int slot = codec == Codec.H264 ? (nalType == 7 ? 0 : 1) : nalType - 32;
        byte[] p = Arrays.copyOf(nal, nalLen);
        if (!Arrays.equals(params[slot], p)) {
            params[slot] = p;
            paramsVersion++;
        }
    }

    private void emit(long now, boolean byIdle) {
        if (auHasVcl && !auOverflow && auLen > 0) {
            pictures++;
            sink.accessUnit(new AccessUnit(codec, Arrays.copyOf(au, auLen), auKey, auParams, auFirstNs, now, byIdle));
        } else if (auOverflow && auHasVcl) {
            oversize++;
        }
        auLen = 0;
        auHasVcl = auKey = auParams = auOverflow = false;
    }

    private void wrongCut() {
        afterIdleCut = false;
        wrongCuts++;
        if (wrongCuts >= MAX_WRONG_CUTS) idleOff = true;
    }

    /**
     * The codec from a parameter set's NAL header, or null. H.264 SPS: 0x27/0x47/0x67 (nal_ref_idc != 0, type 7) -
     * never a valid H.265 header (its layer id's top bit would be set). H.265 VPS/SPS: 0x40 0x01 / 0x42 0x01 (layer 0,
     * temporal id 0) - in H.264 those would be types 0 and 2, which no camera sends.
     */
    static Codec detect(int b0, int b1) {
        if ((b0 & 0x80) != 0) return null;
        if ((b0 & 0x1F) == 7 && (b0 & 0x60) != 0) return Codec.H264;
        int type = (b0 >> 1) & 0x3F;
        if ((b0 & 1) == 0 && (b1 & 0xF8) == 0 && (b1 & 7) != 0 && (type == 32 || type == 33)) return Codec.H265;
        return null;
    }
}
