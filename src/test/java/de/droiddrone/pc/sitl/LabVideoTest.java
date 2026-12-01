package de.droiddrone.pc.sitl;

import de.droiddrone.common.PacketIds;
import de.droiddrone.common.UdpCommon;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The SITL lab's video made on the PC, swapped into a phone's link (2026-11-24, the pilot: the picture lagged the OSD):
 * the phone's config keeps its number and gets this stream's, the phone's frames are dropped, this stream's go out.
 */
class LabVideoTest {
    private static final SocketAddress PILOT = new InetSocketAddress("127.0.0.1", 40001);

    private record Sent(byte[] data, SocketAddress to) {}

    private static byte[] phoneConfig(int num, int w, int h) {
        byte[] c = {0, 0, 0, 1, 0x40, 1, 2, 3}; // an H.265 config of the phone's (its bytes don't matter here)
        byte[] d = new byte[9 + c.length];
        d[0] = UdpCommon.VideoInitialFrame;
        d[1] = (byte) (num >> 8);
        d[2] = (byte) num;
        d[3] = (byte) (w >> 8);
        d[4] = (byte) w;
        d[5] = (byte) (h >> 8);
        d[6] = (byte) h;
        d[7] = 1; // H.265
        System.arraycopy(c, 0, d, 9, c.length);
        return d;
    }

    @Test
    void thePhonesConfigKeepsItsNumberAndThePcsStreamGoesOutInsteadOfThePhones() throws Exception {
        List<Sent> sent = new CopyOnWriteArrayList<>();
        try (LabVideo v = new LabVideo("t", () -> new SitlCamera.Pose(0, 0, 20, 0, 0, 0), null, (d, to) -> sent.add(new Sent(d, to)))) {
            byte[] cfg = phoneConfig(4321, 640, 360);
            byte[] out = v.fromPhone(cfg, cfg.length, PILOT);
            assertNotNull(out, "the config goes on");
            assertEquals(UdpCommon.VideoInitialFrame, out[0]);
            assertEquals(4321, ((out[1] & 0xff) << 8) | (out[2] & 0xff), "its number kept: DRAUPNE Link's ack still matches");
            assertEquals(640, ((out[3] & 0xff) << 8) | (out[4] & 0xff));
            assertEquals(360, ((out[5] & 0xff) << 8) | (out[6] & 0xff));
            assertEquals(0, out[7], "H.264 now");
            assertTrue(out.length > 9 + 8 && out[9] == 0 && out[10] == 0 && out[11] == 0 && out[12] == 1, "the PC encoder's SPS/PPS, Annex B");

            // the phone's own frames and parity: dropped (they keep the socket live)
            for (byte t : new byte[]{UdpCommon.KeyFrame, UdpCommon.VideoFrame, PacketIds.VIDEO_PARITY_GROUP, PacketIds.VIDEO_PARITY_RS, PacketIds.FRAME_TIME}) {
                byte[] f = {t, 0, 7, 0, 0, 0, 0, 0, 0, 0, 3, 1, 2, 3};
                assertNull(v.fromPhone(f, f.length, PILOT), "the phone's packet " + t + " dropped");
            }
            byte[] telemetry = {UdpCommon.TelemetryData, 1, 2};
            assertArrayEquals(telemetry, v.fromPhone(telemetry, telemetry.length, PILOT), "anything else passes as it is");

            // this stream: a key frame numbered 1 first, to the pilot's socket only, no config of its own (the pilot's is numbered)
            long end = System.currentTimeMillis() + 3000;
            while (sent.stream().noneMatch(s -> s.data()[0] == UdpCommon.VideoFrame) && System.currentTimeMillis() < end) {
                byte[] keep = {UdpCommon.VideoFrame, 0, 9, 0, 0, 0, 0, 0, 0, 0, 1, 0};
                v.fromPhone(keep, keep.length, PILOT); // the phone still sending: the socket stays live
                Thread.sleep(20);
            }
            assertFalse(sent.isEmpty(), "frames made on the PC");
            Sent first = sent.get(0);
            assertEquals(PILOT, first.to());
            assertEquals(UdpCommon.KeyFrame, first.data()[0], "a key frame first");
            assertEquals(1, ((first.data()[1] & 0xff) << 8) | (first.data()[2] & 0xff), "numbered 1: a (re)started stream");
            assertTrue(sent.stream().noneMatch(s -> s.data()[0] == UdpCommon.VideoInitialFrame), "no extra config into a pilot's numbered session");
            assertTrue(sent.stream().allMatch(s -> s.data().length <= UdpCommon.packetLength), "every packet within the 1100 bytes");
        }
    }

    @Test
    void anObserverGetsTheConfigAheadOfEveryKeyFrame() throws Exception {
        List<Sent> sent = new CopyOnWriteArrayList<>();
        SocketAddress observer = new InetSocketAddress("127.0.0.1", 40002);
        try (LabVideo v = new LabVideo("t", () -> new SitlCamera.Pose(0, 0, 20, 0, 0, 0), null, (d, to) -> sent.add(new Sent(d, to)))) {
            byte[] cfg = phoneConfig(0, 640, 360); // unnumbered: an observer's
            v.fromPhone(cfg, cfg.length, observer);
            long end = System.currentTimeMillis() + 3000;
            while (sent.size() < 2 && System.currentTimeMillis() < end) {
                byte[] keep = {UdpCommon.VideoFrame, 0, 9, 0, 0, 0, 0, 0, 0, 0, 1, 0};
                v.fromPhone(keep, keep.length, observer);
                Thread.sleep(20);
            }
            assertEquals(UdpCommon.VideoInitialFrame, sent.get(0).data()[0], "the config first");
            assertEquals(UdpCommon.KeyFrame, sent.get(1).data()[0], "then the key frame");
        }
    }

    /**
     * 2026-11-24: the phone sends a few grey pictures a second in PC-video mode, in bursts - with them as the stream's
     * sign it stopped and started, DRAUPNE Link asked for the stream again and again. Its telemetry keeps it going now.
     */
    @Test
    void thePhonesTelemetryAloneKeepsThePcStreamGoing() throws Exception {
        List<Sent> sent = new CopyOnWriteArrayList<>();
        try (LabVideo v = new LabVideo("t", () -> new SitlCamera.Pose(0, 0, 20, 0, 0, 0), null, (d, to) -> sent.add(new Sent(d, to)))) {
            byte[] cfg = phoneConfig(10, 640, 360);
            v.fromPhone(cfg, cfg.length, PILOT);
            byte[] telemetry = {UdpCommon.TelemetryData, 1, 2};
            long end = System.currentTimeMillis() + 3000; // 3 s, twice the live window: telemetry only, no phone video
            while (System.currentTimeMillis() < end) {
                v.fromPhone(telemetry, telemetry.length, PILOT);
                Thread.sleep(50);
            }
            long frames = v.frames();
            assertTrue(frames > 60, "about 30 a second all along: " + frames);
            // a smaller observer config: the session's size, the encoder not made again
            byte[] small = phoneConfig(0, 320, 180);
            byte[] out = v.fromPhone(small, small.length, new InetSocketAddress("127.0.0.1", 40003));
            assertEquals(640, ((out[3] & 0xff) << 8) | (out[4] & 0xff), "the session's width");
            assertEquals(360, ((out[5] & 0xff) << 8) | (out[6] & 0xff));
        }
    }

    @Test
    void framesAreCutAsThePhoneCutsThem() {
        byte[] data = new byte[2500];
        for (int i = 0; i < data.length; i++) data[i] = (byte) i;
        List<byte[]> f = LabVideo.fragments(UdpCommon.KeyFrame, data, 77);
        assertEquals(3, f.size());
        int got = 0;
        for (int i = 0; i < f.size(); i++) {
            byte[] p = f.get(i);
            assertEquals(UdpCommon.KeyFrame, p[0]);
            assertEquals(77, ((p[1] & 0xff) << 8) | (p[2] & 0xff));
            int offset = ((p[3] & 0xff) << 24) | ((p[4] & 0xff) << 16) | ((p[5] & 0xff) << 8) | (p[6] & 0xff);
            assertEquals(got, offset);
            int header = i == 0 ? 11 : 7;
            if (i == 0) assertEquals(2500, ((p[7] & 0xff) << 24) | ((p[8] & 0xff) << 16) | ((p[9] & 0xff) << 8) | (p[10] & 0xff), "the size on the first");
            got += p.length - header;
            assertTrue(p.length <= UdpCommon.packetLength);
        }
        assertEquals(2500, got);
    }
}
