package de.droiddrone.rover.pi.video;

/**
 * The picture size from an H.264 or H.265 sequence parameter set (its NAL, header included, no start code) - the
 * size the phone's VideoInitialFrame names. Cropping applied. Null when the SPS can't be read.
 */
public final class SpsInfo {
    public final int width, height;

    private SpsInfo(int width, int height) {
        this.width = width;
        this.height = height;
    }

    public static SpsInfo parse(AnnexB.Codec codec, byte[] nal) {
        if (nal == null || nal.length < 4) return null;
        try {
            return codec == AnnexB.Codec.H265 ? h265(nal) : h264(nal);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static SpsInfo h264(byte[] nal) {
        Bits b = new Bits(nal, 1);
        int profile = b.u(8);
        b.u(8); // constraint flags
        b.u(8); // level
        b.ue(); // sps id
        int chroma = 1;
        if (profile == 100 || profile == 110 || profile == 122 || profile == 244 || profile == 44 || profile == 83
                || profile == 86 || profile == 118 || profile == 128 || profile == 138 || profile == 139 || profile == 134
                || profile == 135) {
            chroma = b.ue();
            if (chroma == 3) b.u(1); // separate_colour_plane_flag
            b.ue(); // bit_depth_luma
            b.ue(); // bit_depth_chroma
            b.u(1); // qpprime_y_zero_transform_bypass
            if (b.u(1) == 1) { // seq_scaling_matrix_present
                for (int i = 0; i < (chroma != 3 ? 8 : 12); i++) {
                    if (b.u(1) == 1) skipScalingList(b, i < 6 ? 16 : 64);
                }
            }
        }
        b.ue(); // log2_max_frame_num
        int pocType = b.ue();
        if (pocType == 0) {
            b.ue();
        } else if (pocType == 1) {
            b.u(1);
            b.se();
            b.se();
            int n = b.ue();
            for (int i = 0; i < n; i++) b.se();
        }
        b.ue(); // max_num_ref_frames
        b.u(1); // gaps
        int wMbs = b.ue() + 1;
        int hMapUnits = b.ue() + 1;
        int frameMbsOnly = b.u(1);
        if (frameMbsOnly == 0) b.u(1); // mb_adaptive_frame_field
        b.u(1); // direct_8x8_inference
        int w = wMbs * 16, h = (2 - frameMbsOnly) * hMapUnits * 16;
        if (b.u(1) == 1) { // frame_cropping
            int l = b.ue(), r = b.ue(), t = b.ue(), bo = b.ue();
            int cropX = chroma == 0 || chroma == 3 ? 1 : 2;
            int cropY = (chroma == 1 ? 2 : 1) * (2 - frameMbsOnly);
            w -= (l + r) * cropX;
            h -= (t + bo) * cropY;
        }
        return w > 0 && h > 0 ? new SpsInfo(w, h) : null;
    }

    private static void skipScalingList(Bits b, int size) {
        int last = 8, next = 8;
        for (int j = 0; j < size; j++) {
            if (next != 0) next = (last + b.se() + 256) % 256;
            last = next == 0 ? last : next;
        }
    }

    private static SpsInfo h265(byte[] nal) {
        Bits b = new Bits(nal, 2);
        b.u(4); // vps id
        int maxSubLayersMinus1 = b.u(3);
        b.u(1); // temporal_id_nesting
        // profile_tier_level(1, maxSubLayersMinus1)
        b.skip(2 + 1 + 5 + 32 + 4 + 43 + 1); // general profile space .. inbld/reserved
        b.u(8); // general_level_idc
        boolean[] profilePresent = new boolean[8], levelPresent = new boolean[8];
        for (int i = 0; i < maxSubLayersMinus1; i++) {
            profilePresent[i] = b.u(1) == 1;
            levelPresent[i] = b.u(1) == 1;
        }
        if (maxSubLayersMinus1 > 0) for (int i = maxSubLayersMinus1; i < 8; i++) b.u(2);
        for (int i = 0; i < maxSubLayersMinus1; i++) {
            if (profilePresent[i]) b.skip(88);
            if (levelPresent[i]) b.u(8);
        }
        b.ue(); // sps id
        int chroma = b.ue();
        if (chroma == 3) b.u(1);
        int w = b.ue(), h = b.ue();
        if (b.u(1) == 1) { // conformance_window
            int l = b.ue(), r = b.ue(), t = b.ue(), bo = b.ue();
            int subW = chroma == 1 || chroma == 2 ? 2 : 1, subH = chroma == 1 ? 2 : 1;
            w -= (l + r) * subW;
            h -= (t + bo) * subH;
        }
        return w > 0 && h > 0 ? new SpsInfo(w, h) : null;
    }

    /** A bit reader over an RBSP that strips emulation prevention bytes (00 00 03) as it goes. */
    private static final class Bits {
        private final byte[] d;
        private int pos, bit, zeros;
        private int cur;

        Bits(byte[] d, int start) {
            this.d = d;
            this.pos = start;
            this.bit = 8;
        }

        private int nextByte() {
            if (pos >= d.length) throw new IllegalArgumentException("short SPS");
            int v = d[pos++] & 0xFF;
            if (zeros >= 2 && v == 3) {
                zeros = 0;
                if (pos >= d.length) throw new IllegalArgumentException("short SPS");
                v = d[pos++] & 0xFF;
            }
            zeros = v == 0 ? zeros + 1 : 0;
            return v;
        }

        int u(int n) {
            int v = 0;
            for (int i = 0; i < n; i++) {
                if (bit == 8) {
                    cur = nextByte();
                    bit = 0;
                }
                v = (v << 1) | ((cur >> (7 - bit)) & 1);
                bit++;
            }
            return v;
        }

        void skip(int n) {
            while (n > 24) {
                u(24);
                n -= 24;
            }
            u(n);
        }

        int ue() {
            int lz = 0;
            while (u(1) == 0) {
                if (++lz > 31) throw new IllegalArgumentException("bad ue(v)");
            }
            return lz == 0 ? 0 : (int) ((1L << lz) - 1 + u(lz));
        }

        int se() {
            int k = ue();
            return (k & 1) == 1 ? (k + 1) / 2 : -(k / 2);
        }
    }
}
