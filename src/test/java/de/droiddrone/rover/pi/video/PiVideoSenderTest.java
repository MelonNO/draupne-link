package de.droiddrone.rover.pi.video;

import de.droiddrone.common.Bytes;
import de.droiddrone.common.Fec;
import de.droiddrone.common.PacketIds;
import de.droiddrone.common.UdpCommon;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.video.H264Encoder;
import de.droiddrone.pc.video.VideoPipeline;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import static de.droiddrone.testing.Waits.waitFor;
import static org.junit.jupiter.api.Assertions.*;

/**
 * PiVideoSender's wire against the PC's own classes: the phone's packet layout, nothing before the first key frame,
 * the config on request, and the parity the PC's profile asks for mending lost packets in the PC's real assembler.
 * The pictures: H.264 from the PC's own encoder (libopenh264), through AnnexB.
 */
class PiVideoSenderTest {
    /**
     * H.264 pictures 640x480 of noise that moves (several packets even for a plain frame), a key frame every gop, as
     * AnnexB cuts them (idle() after each: closed at once).
     */
    static List<AnnexB.AccessUnit> pictures(int n, int gop) throws Exception {
        List<AnnexB.AccessUnit> aus = new ArrayList<>();
        AnnexB p = new AnnexB(aus::add);
        java.util.Random r = new java.util.Random(7);
        int[] noise = new int[700 * 560];
        for (int i = 0; i < noise.length; i++) noise[i] = r.nextInt(0x1000000);
        try (H264Encoder enc = new H264Encoder(640, 480, 30, 4_000_000, gop)) {
            byte[] c = enc.config();
            p.feed(c, 0, c.length);
            int[] px = new int[640 * 480];
            for (int f = 0; f < n; f++) {
                for (int y = 0; y < 480; y++) for (int x = 0; x < 640; x++) px[y * 640 + x] = noise[(y + f) * 700 + x + f];
                for (H264Encoder.Packet k : enc.encode(px, f == 0)) {
                    p.feed(k.data(), 0, k.data().length);
                    p.idle();
                }
            }
        }
        p.flush();
        assertEquals(n, aus.size(), "a picture each");
        return aus;
    }

    /** The PC's side: the config as ControlLink reads it, the rest through ControlLink.deliverVideo. */
    static final class Pc implements PiVideoSender.PacketOut {
        final AtomicInteger shown = new AtomicInteger();
        final VideoPipeline pipeline = new VideoPipeline(new VideoPipeline.FrameSink() {
            @Override
            public void videoStarted(int width, int height, boolean mirror) {
            }

            @Override
            public int[] targetSize() {
                return new int[]{160, 120};
            }

            @Override
            public int[] beginFrame(int width, int height) {
                return new int[width * height];
            }

            @Override
            public void presentFrame() {
                shown.incrementAndGet();
            }
        }, () -> 20);
        final List<byte[]> all = Collections.synchronizedList(new ArrayList<>());
        volatile Predicate<byte[]> drop = d -> false;
        final AtomicInteger dropped = new AtomicInteger();

        Pc() {
            pipeline.setDrawEveryFrame(true);
        }

        /**
         * Bad coverage mode as the PC's link sets it (VideoPipeline, once a second from link.isRobust(); there is no
         * link here): a frame with a gap waits for the parity behind it instead of going out damaged at its last packet.
         */
        void robust() throws Exception {
            java.lang.reflect.Field f = VideoPipeline.class.getDeclaredField("assembler");
            f.setAccessible(true);
            ((de.droiddrone.pc.video.FrameAssembler) f.get(pipeline)).setWaitForWholeKeyFrames(true);
        }

        @Override
        public void send(byte[] d) {
            all.add(d);
            if (d[0] == UdpCommon.VideoInitialFrame) {
                pipeline.onVideoConfig(((d[3] & 0xff) << 8) | (d[4] & 0xff), ((d[5] & 0xff) << 8) | (d[6] & 0xff), d[7] != 0,
                        d[8] != 0, java.util.Arrays.copyOfRange(d, 9, d.length));
                return;
            }
            if (drop.test(d)) {
                dropped.incrementAndGet();
                return;
            }
            ControlLink.deliverVideo(pipeline, d, d.length);
        }
    }

    static void feed(PiVideoSender s, List<AnnexB.AccessUnit> aus) {
        long t = System.nanoTime();
        for (AnnexB.AccessUnit a : aus) {
            t += 33_333_333L;
            long wait = t - System.nanoTime();
            if (wait > 0) java.util.concurrent.locks.LockSupport.parkNanos(wait);
            long now = System.nanoTime();
            s.accessUnit(new AnnexB.AccessUnit(a.codec, a.data, a.keyFrame, a.hasParameterSets, now, now, false));
        }
    }

    static boolean fragment(byte[] d, int offset) {
        return (d[0] == UdpCommon.VideoFrame || d[0] == UdpCommon.KeyFrame) && d.length > 7 && Bytes.readInt(d, 3) == offset;
    }

    @Test
    void thePhonesLayoutAndNothingBeforeTheFirstKeyFrame() throws Exception {
        List<AnnexB.AccessUnit> aus = pictures(20, 10);
        Pc pc = new Pc();
        try (PiVideoSender s = new PiVideoSender(pc)) {
            // the camera runs before the PC asks: its pictures are taken in (the parameter sets kept), none sent
            feed(s, aus.subList(0, 5));
            waitFor(() -> s.framesIn() == 5, 2000, "taken in");
            assertEquals(0, pc.all.size(), "nothing before StartVideo");
            // StartVideo in the middle of a GOP: the plain pictures before the next key frame go nowhere
            List<AnnexB.AccessUnit> joined = new ArrayList<>(aus.subList(5, 20));
            assertTrue(s.handle(new byte[]{UdpCommon.StartVideo, 0, 0, 1}, 4));
            feed(s, joined);
            waitFor(() -> s.framesSent() + s.framesDropped() >= 15, 5000, "all pictures handled");
            assertEquals(5, s.framesDropped(), "pictures 5-9: before the first key frame (10)");
            assertEquals(10, s.framesSent());
            byte[] first = pc.all.get(0);
            assertEquals(UdpCommon.VideoInitialFrame, first[0], "the config first");
            assertEquals(640, ((first[3] & 0xff) << 8) | (first[4] & 0xff));
            assertEquals(480, ((first[5] & 0xff) << 8) | (first[6] & 0xff));
            assertEquals(0, first[7], "H.264");
            int at = 0;
            while (pc.all.get(at)[0] != UdpCommon.KeyFrame) {
                assertEquals(UdpCommon.VideoInitialFrame, pc.all.get(at)[0], "only the config ahead of frame 1");
                at++;
            }
            byte[] key = pc.all.get(at);
            assertEquals(1, ((key[1] & 0xff) << 8) | (key[2] & 0xff), "frame 1: the stream's start");
            assertEquals(0, Bytes.readInt(key, 3));
            // the key frame's bytes: its own AU (parameter sets in-band), whole across its fragments
            AnnexB.AccessUnit k = joined.get(5);
            assertTrue(k.keyFrame);
            ByteArrayOutputStream want = new ByteArrayOutputStream();
            if (!k.hasParameterSets) want.write(first, 9, first.length - 9); // the sender puts them in front
            want.writeBytes(k.data);
            int size = Bytes.readInt(key, 7);
            assertEquals(want.size(), size);
            ByteArrayOutputStream got = new ByteArrayOutputStream();
            for (byte[] d : pc.all) {
                if (d[0] == UdpCommon.KeyFrame && ((d[1] & 0xff) << 8 | (d[2] & 0xff)) == 1) {
                    int off = Bytes.readInt(d, 3), h = off == 0 ? 11 : 7;
                    assertEquals(got.size(), off);
                    assertTrue(d.length <= UdpCommon.packetLength);
                    got.write(d, h, d.length - h);
                }
            }
            assertArrayEquals(want.toByteArray(), got.toByteArray());
            waitFor(() -> pc.shown.get() >= 10, 5000, "the PC shows them");
        } finally {
            pc.pipeline.close();
        }
    }

    @Test
    void requestsAndWhatIsIgnored() throws Exception {
        List<AnnexB.AccessUnit> aus = pictures(4, 30);
        Pc pc = new Pc();
        try (PiVideoSender s = new PiVideoSender(pc)) {
            assertFalse(s.handle(new byte[]{UdpCommon.Ping, 0}, 2), "not a video packet");
            s.start();
            feed(s, aus);
            waitFor(() -> s.framesSent() == 4, 5000, "sent");
            long configs = s.configsSent();
            assertTrue(s.handle(new byte[]{PacketIds.KEY_FRAME_REQUEST}, 1));
            waitFor(() -> s.configsSent() == configs + 1, 2000, "the config again at once");
            assertTrue(s.keyFrameAwaited(), "the camera's next key frame is awaited (it can't be forced)");
            assertTrue(s.handle(new byte[]{UdpCommon.GetVideoConfig, 0, 7}, 3));
            waitFor(() -> s.configsSent() == configs + 2, 2000, "GetVideoConfig answered");
            assertTrue(s.handle(new byte[]{PacketIds.SET_BITRATE, 9}, 2));
            assertTrue(s.handle(new byte[]{UdpCommon.ChangeBitRate, 0, 1, 1}, 4));
            assertEquals(2, s.bitrateRequestsIgnored());
            assertTrue(s.handle(new byte[]{PacketIds.VIDEO_PROFILE, 4}, 2), "H.264 asked: the camera's codec stays");
            assertTrue(s.handle(new byte[]{UdpCommon.StartVideo, 0, 0, 1}, 4), "StartVideo again: the config again");
            waitFor(() -> s.configsSent() == configs + 3, 2000, "StartVideo while streaming");
            // the camera's next key frame ends the wait
            List<AnnexB.AccessUnit> next = pictures(1, 30);
            feed(s, next);
            waitFor(() -> !s.keyFrameAwaited(), 2000, "key frame came");
            assertTrue(s.lastKeyFrameWaitMs() >= 0);
            assertTrue(s.handle(new byte[]{UdpCommon.Disconnect, 0, 0}, 3));
            assertFalse(s.streaming());
        } finally {
            pc.pipeline.close();
        }
    }

    @Test
    void groupParityMendsALostPacketInThePcsAssembler() throws Exception {
        List<AnnexB.AccessUnit> aus = pictures(45, 15);
        Pc pc = new Pc();
        // the third fragment of every frame lost (of a key frame's first copy): one per group, the XOR parity mends it
        java.util.Set<Integer> seen = java.util.concurrent.ConcurrentHashMap.newKeySet();
        pc.drop = d -> fragment(d, Fec.FIRST_SEGMENT + Fec.SEGMENT) && seen.add(((d[1] & 0xff) << 8) | (d[2] & 0xff));
        try (PiVideoSender s = new PiVideoSender(pc)) {
            s.setProfile(1 | 2); // bad coverage mode: key frames twice, parity per group of 8
            pc.robust();
            // paced as the phone (the default): behind a key frame's two copies a few pictures wait, none is dropped
            s.start();
            feed(s, aus);
            de.droiddrone.testing.Waits.until(() -> pc.shown.get() >= aus.size(), 8000);
            VideoPipeline.Stats st = pc.pipeline.stats();
            System.out.printf("shown %d of %d: sent %d, dropped %d, PC damaged %d lost %d mended %d, skipped %d, error %s, "
                            + "sender wait avg %.1f max %.1f ms, send avg %.1f max %.1f ms, %d kbit/s%n",
                    pc.shown.get(), aus.size(), s.framesSent(), s.framesDropped(), st.damaged(), st.lost(), st.recovered(),
                    st.drawSkipped(), st.error(), s.waitMsAvg(), s.waitMsMax(), s.sendMsAvg(), s.sendMsMax(), s.kbpsIn());
            System.out.printf("group parity: %d fragments lost, %d frames mended, %d damaged, %d shown%n", pc.dropped.get(),
                    st.recovered(), st.damaged(), pc.shown.get());
            assertTrue(pc.dropped.get() > 3);
            assertEquals(0, st.damaged());
            assertTrue(pc.all.stream().anyMatch(d -> d[0] == PacketIds.VIDEO_PARITY_GROUP));
            assertEquals(0, s.framesDropped());
            assertEquals(aus.size(), pc.shown.get());
        } finally {
            pc.pipeline.close();
        }
    }

    @Test
    void reedSolomonParityMendsTwoLostPacketsInABlock() throws Exception {
        List<AnnexB.AccessUnit> aus = pictures(45, 15);
        Pc pc = new Pc();
        pc.drop = d -> fragment(d, Fec.FIRST_SEGMENT + Fec.SEGMENT) || fragment(d, Fec.FIRST_SEGMENT + 2 * Fec.SEGMENT);
        try (PiVideoSender s = new PiVideoSender(pc)) {
            s.setProfile(1 | 2 | 16); // bad coverage mode, and this PC mends with RS parity
            pc.robust();
            s.setPacing(false, false); // unpaced: the parity alone under test
            assertTrue(s.handle(new byte[]{PacketIds.VIDEO_FEC, 2, 3}, 3));
            s.start();
            feed(s, aus);
            de.droiddrone.testing.Waits.until(() -> pc.shown.get() >= aus.size(), 8000);
            VideoPipeline.Stats st = pc.pipeline.stats();
            System.out.printf("shown %d of %d: sent %d, dropped %d, PC damaged %d lost %d mended %d, skipped %d, error %s, "
                            + "sender wait avg %.1f max %.1f ms, send avg %.1f max %.1f ms, %d kbit/s%n",
                    pc.shown.get(), aus.size(), s.framesSent(), s.framesDropped(), st.damaged(), st.lost(), st.recovered(),
                    st.drawSkipped(), st.error(), s.waitMsAvg(), s.waitMsMax(), s.sendMsAvg(), s.sendMsMax(), s.kbpsIn());
            long rs = pc.all.stream().filter(d -> d[0] == PacketIds.VIDEO_PARITY_RS).count();
            long keyCopies = pc.all.stream().filter(d -> d[0] == UdpCommon.KeyFrame && Bytes.readInt(d, 3) == 0).count();
            System.out.printf("RS parity: %d fragments lost, %d parity packets, %d frames mended, %d damaged, %d shown%n",
                    pc.dropped.get(), rs, st.recovered(), st.damaged(), pc.shown.get());
            assertEquals(3, keyCopies, "key frames once with RS parity (3 key frames)");
            assertTrue(rs > 0);
            assertTrue(pc.dropped.get() > 3);
            assertEquals(0, st.damaged());
        } finally {
            pc.pipeline.close();
        }
    }

    @Test
    void frameTimesAsThePhonesWhenAskedFor() throws Exception {
        List<AnnexB.AccessUnit> aus = pictures(3, 30);
        List<byte[]> out = Collections.synchronizedList(new ArrayList<>());
        try (PiVideoSender s = new PiVideoSender(out::add)) {
            s.start();
            assertTrue(s.handle(new byte[]{PacketIds.VIDEO_PROFILE, 8}, 2));
            // a Ping [10][toEndPoint][time i64]: noted, and left to the link
            byte[] ping = new byte[10];
            ping[0] = UdpCommon.Ping;
            Bytes.putInt(ping, 2, 0x0102);
            Bytes.putInt(ping, 6, 0x0A0B0C0D);
            assertFalse(s.handle(ping, ping.length));
            feed(s, aus.subList(0, 1));
            waitFor(() -> s.framesSent() == 1, 2000, "sent");
            s.setCameraDelayMs(120);
            feed(s, aus.subList(1, 2));
            waitFor(() -> s.framesSent() == 2, 2000, "sent");
            List<byte[]> times = new ArrayList<>();
            int firstFrameTimeAt = -1, firstFragmentAt = -1;
            for (int i = 0; i < out.size(); i++) {
                byte[] d = out.get(i);
                if (d[0] == PacketIds.FRAME_TIME) {
                    times.add(d);
                    if (firstFrameTimeAt < 0) firstFrameTimeAt = i;
                }
                if (d[0] == UdpCommon.KeyFrame && firstFragmentAt < 0) firstFragmentAt = i;
            }
            assertEquals(2, times.size());
            assertTrue(firstFrameTimeAt < firstFragmentAt, "ahead of the frame's first packet");
            for (byte[] d : times) assertEquals(11, d.length, "ControlLink.FRAME_TIME_BYTES");
            // as ControlLink reads it
            byte[] a = times.get(0), b = times.get(1);
            assertEquals(1, ((a[1] & 0xff) << 8) | (a[2] & 0xff));
            assertEquals(0xFFFF, ((a[3] & 0xff) << 8) | (a[4] & 0xff), "no camera delay known: no age");
            assertEquals(0x0A0B0C0DL, Bytes.readInt(a, 5) & 0xFFFFFFFFL, "the Ping's stamp, low half");
            int hold = ((a[9] & 0xff) << 8) | (a[10] & 0xff);
            assertTrue(hold < 5000, "held " + hold + " ms");
            int age = ((b[3] & 0xff) << 8) | (b[4] & 0xff);
            assertTrue(age >= 120 && age < 1000, "the camera's 120 ms and the Pi's hold: " + age);
        }
    }

    @Test
    void aFullMailboxSkipsToTheNextKeyFrame() throws Exception {
        List<AnnexB.AccessUnit> aus = pictures(30, 10);
        CountingOut out = new CountingOut();
        try (PiVideoSender s = new PiVideoSender(out)) {
            s.start();
            out.block = true; // the link stalls: the sender thread hangs in a send
            long now = System.nanoTime();
            for (AnnexB.AccessUnit a : aus.subList(0, 15)) s.accessUnit(new AnnexB.AccessUnit(a.codec, a.data, a.keyFrame, a.hasParameterSets, now, now, false));
            out.block = false;
            synchronized (out) {
                out.notifyAll();
            }
            for (AnnexB.AccessUnit a : aus.subList(15, 30)) s.accessUnit(new AnnexB.AccessUnit(a.codec, a.data, a.keyFrame, a.hasParameterSets, now, now, false));
            waitFor(() -> s.framesSent() + s.framesDropped() >= 28, 5000, "handled");
            assertTrue(s.framesDropped() > 0, "dropped, not queued without end: " + s.framesDropped());
        }
    }

    static final class CountingOut implements PiVideoSender.PacketOut {
        volatile boolean block;

        @Override
        public synchronized void send(byte[] packet) {
            while (block) {
                try {
                    wait(50);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }
    }
}
