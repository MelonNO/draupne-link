package de.droiddrone.rover.pi.video;

import de.droiddrone.common.PacketIds;
import de.droiddrone.common.SettingsCommon;
import de.droiddrone.common.UdpCommon;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.Objects;

/**
 * What the pilot's PC asks of the video, read from the packets it sends a phone for its weak-reception tiers
 * (ControlLink: sendTier, sendProfile, sendBitrateStep) - the Pi plays the phone's part with no change on the PC:
 * <ul>
 * <li>Config (numbered, upstream's): the first camera's width, height and frame rate, and the bitrate limit in Mbit/s.
 * The PC asks the normal size there, 640x360 in bad coverage mode (ROBUST), 480x270 at 15 fps in the survival tier.</li>
 * <li>VIDEO_PROFILE [0x6B][flags]: bits 0 (key frames twice) and 1 (parity per group) are set ONLY in bad coverage mode
 * and the survival tier (ControlLink.profileFlags: isRobust) - the Pi's sign of a weak link; bit 2 = H.264 wanted.</li>
 * <li>SET_BITRATE [0x72][step u8] (an index into BitrateControl.STEPS_BPS) and the older relative ChangeBitRate.</li>
 * </ul>
 * The answer, {@link #small}: null = the camera's stream passed through unchanged (normal and sharp tiers: the camera
 * can do neither more nor less); else the small H.264 stream to re-encode - the asked size (never larger than the
 * camera's, even numbers), its frame rate, and the bitrate: the PC's last step, capped by its limit and the tier's top
 * (1 Mbit/s in bad coverage mode, 250 kbit/s in the survival tier, as the PC's own caps).
 *
 * <p>Not thread-safe: the link's session thread feeds it; {@link #small} is read under the caller's lock.
 */
public final class VideoAsk {
    /** The phone's encoder steps, bit/s (BitrateControl.STEPS_BPS on the PC, Observe.STEPS_BPS). */
    public static final int[] STEPS_BPS = {150_000, 250_000, 500_000, 1_000_000, 2_000_000, 4_000_000, 6_000_000, 8_000_000,
            10_000_000, 15_000_000, 20_000_000};
    /** The tiers' tops (ControlLink.ROBUST_MAX_STEP, SURVIVAL_MAX_STEP). */
    public static final int ROBUST_TOP_KBPS = 1000, SURVIVAL_TOP_KBPS = 250;
    static final int PROFILE_KEY_FRAMES_TWICE = 1, PROFILE_GROUP_PARITY = 2, PROFILE_AVC = 4;

    /** The small stream: size, frame rate, bitrate. */
    public record Small(int width, int height, int fps, int kbps) {
        @Override
        public String toString() {
            return width + "x" + height + " " + fps + " fps " + kbps + " kbit/s";
        }

        /** The same picture, only the bitrate differs. */
        public boolean sameBut(Small o) {
            return o != null && o.width == width && o.height == height && o.fps == fps;
        }
    }

    private int width, height, fps, limitMbps;
    private int profile;
    /** The PC's last bitrate step, -1: none yet (the tier's top). */
    private int step = -1;
    private boolean configSeen;
    /** The camera's own size (from its stream; 0 = not known yet). */
    private int cameraWidth, cameraHeight, cameraFps = 30;

    /** A whole packet from the PC (data[0] its id, numbered ones with their number): true if it changed the ask. */
    public boolean packet(byte[] d, int len) {
        if (d == null || len < 1) return false;
        Small before = small();
        switch (d[0]) {
            case UdpCommon.Config -> config(d, len);
            case PacketIds.VIDEO_PROFILE -> {
                int p = UdpCommon.isPacketNumbered(d[0]) ? 3 : 1;
                if (len > p) profile = d[p] & 0xFF;
            }
            case PacketIds.SET_BITRATE -> {
                if (len >= 2) step = Math.max(0, Math.min(STEPS_BPS.length - 1, d[1] & 0xFF));
            }
            case UdpCommon.ChangeBitRate -> {
                int p = UdpCommon.isPacketNumbered(d[0]) ? 3 : 1;
                if (len > p) {
                    int from = step >= 0 ? step : stepAtOrUnder(topKbps());
                    step = Math.max(0, Math.min(STEPS_BPS.length - 1, from + (d[p] != 0 ? 1 : -1)));
                }
            }
            default -> {
                return false;
            }
        }
        return !Objects.equals(before, small());
    }

    /** Upstream's Config: [id][num i16][version i16] then per camera [(i > 0: bool)][id UTF][w][h][fpsMin][fpsMax][usb bool][fmt u8][reset bool], then [bitrate limit u8]. */
    private void config(byte[] d, int len) {
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(d, 3, len - 3));
            in.readShort();
            int w = 0, h = 0, f = 0;
            for (int i = 0; i < SettingsCommon.maxCamerasCount; i++) {
                if (i > 0) in.readBoolean();
                in.readUTF();
                int cw = in.readShort(), ch = in.readShort();
                in.readShort();
                int cf = in.readShort();
                in.readBoolean();
                in.readByte();
                in.readBoolean();
                if (i == 0) {
                    w = cw;
                    h = ch;
                    f = cf;
                }
            }
            int limit = in.readUnsignedByte();
            if (w > 0 && h > 0) {
                width = w;
                height = h;
                fps = f;
                limitMbps = limit;
                configSeen = true;
            }
        } catch (IOException | RuntimeException e) {
            // not a Config this code reads: the ask stays
        }
    }

    /** The camera's stream as it comes (its size from the SPS, its measured frame rate). */
    public void camera(int w, int h, int fps) {
        if (w > 0 && h > 0) {
            cameraWidth = w;
            cameraHeight = h;
        }
        if (fps > 0) cameraFps = fps;
    }

    /** A new session: its PC sends its Config and profile again (a phone forgets bits 3-4 too). */
    public void reset() {
        configSeen = false;
        profile = 0;
        step = -1;
        width = height = fps = limitMbps = 0;
    }

    /** The PC's profile says weak link (bad coverage mode or the survival tier). */
    public boolean weak() {
        return (profile & (PROFILE_KEY_FRAMES_TWICE | PROFILE_GROUP_PARITY)) != 0;
    }

    /** Null: pass the camera's stream through. Else the small H.264 stream wanted. */
    public Small small() {
        if (!weak() || !configSeen) return null;
        int cw = cameraWidth > 0 ? cameraWidth : 1280, ch = cameraHeight > 0 ? cameraHeight : 720;
        int w = Math.min(width, cw), h = Math.min(height, ch);
        // keep the camera's shape when the PC's numbers don't fit it (a 4:3 setting on a 16:9 camera)
        if (Math.abs((double) w / h - (double) cw / ch) > 0.02) h = (int) Math.round(w * (double) ch / cw);
        w = Math.max(16, w / 2 * 2);
        h = Math.max(16, h / 2 * 2);
        int f = Math.max(1, Math.min(fps > 0 ? fps : cameraFps, cameraFps));
        int top = topKbps();
        int kbps = step >= 0 ? Math.min(top, STEPS_BPS[step] / 1000) : top;
        if (limitMbps > 0) kbps = Math.min(kbps, limitMbps * 1000);
        return new Small(w, h, f, Math.max(STEPS_BPS[0] / 1000, kbps));
    }

    /** The tier's top bitrate: the survival tier asks 15 fps or fewer, bad coverage mode more. */
    private int topKbps() {
        return fps > 0 && fps <= 15 ? SURVIVAL_TOP_KBPS : ROBUST_TOP_KBPS;
    }

    static int stepAtOrUnder(int kbps) {
        int s = 0;
        for (int i = 0; i < STEPS_BPS.length; i++) if (STEPS_BPS[i] <= kbps * 1000L) s = i;
        return s;
    }

    public String describe() {
        Small s = small();
        return s == null ? "pass-through" + (weak() && !configSeen ? " (weak profile, no config yet)" : "") : "small " + s;
    }
}
