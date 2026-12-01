package de.droiddrone.pc.video;

import de.droiddrone.pc.AppPaths;
import org.bytedeco.ffmpeg.avcodec.AVCodecContext;
import org.bytedeco.ffmpeg.avcodec.AVPacket;
import org.bytedeco.ffmpeg.avformat.AVFormatContext;
import org.bytedeco.ffmpeg.avutil.AVDictionary;
import org.bytedeco.ffmpeg.avutil.AVFrame;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

import static org.bytedeco.ffmpeg.global.avcodec.*;
import static org.bytedeco.ffmpeg.global.avformat.*;
import static org.bytedeco.ffmpeg.global.avutil.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-12-01 (Q-109, F-248): the copy with the OSD takes its encoder from a factory - in the app a process of its own
 * (OpenH264 crashed the app under this writer). The file, its muxer and sound stay in the app: the encoder's packets
 * go in with the picture's ms; its process stopped, the file stays open and goes on with a new encoder of the same
 * config, and is closed whole with another.
 */
public class OsdVideoWriterTest {
    /** A file's video track read back: each packet's ms and key flag, how many decode, its length as the file says. */
    public record ReadBack(List<Long> ms, List<Boolean> keys, int decoded, int refused, long durationMs, int width, int height) {}

    public static ReadBack readBack(Path file) {
        AVFormatContext in = new AVFormatContext(null);
        assertEquals(0, avformat_open_input(in, file.toString(), null, (AVDictionary) null), "opens: " + file);
        assertTrue(avformat_find_stream_info(in, (AVDictionary) null) >= 0);
        int width = in.streams(0).codecpar().width(), height = in.streams(0).codecpar().height();
        AVCodecContext dec = avcodec_alloc_context3(avcodec_find_decoder(in.streams(0).codecpar().codec_id()));
        avcodec_parameters_to_context(dec, in.streams(0).codecpar());
        assertEquals(0, avcodec_open2(dec, (org.bytedeco.ffmpeg.avcodec.AVCodec) null, (AVDictionary) null));
        AVPacket pkt = av_packet_alloc();
        AVFrame frame = av_frame_alloc();
        List<Long> ms = new ArrayList<>();
        List<Boolean> keys = new ArrayList<>();
        int decoded = 0, refused = 0;
        while (av_read_frame(in, pkt) >= 0) {
            if (pkt.stream_index() == 0) {
                ms.add(av_rescale_q(pkt.pts(), in.streams(0).time_base(), av_make_q(1, 1000)));
                keys.add((pkt.flags() & AV_PKT_FLAG_KEY) != 0);
                if (avcodec_send_packet(dec, pkt) < 0) refused++;
                while (avcodec_receive_frame(dec, frame) == 0) decoded++;
            }
            av_packet_unref(pkt);
        }
        avcodec_send_packet(dec, null); // the decoder's last pictures out
        while (avcodec_receive_frame(dec, frame) == 0) decoded++;
        long durationMs = in.duration() == AV_NOPTS_VALUE ? -1 : in.duration() / 1000;
        av_frame_free(frame);
        av_packet_free(pkt);
        avcodec_free_context(dec);
        avformat_close_input(in);
        return new ReadBack(ms, keys, decoded, refused, durationMs, width, height);
    }

    /** A picture like the copy's: a camera's grain, a bar that moves, white lines of "text". */
    static int[] picture(int w, int h, int i, Random random) {
        int[] p = new int[w * h];
        for (int y = 0; y < h; y++) {
            int row = y * w, base = 0x203040 + ((y * 64 / h) << 8);
            for (int x = 0; x < w; x++) p[row + x] = base + (random.nextInt(16) * 0x010101);
        }
        int bar = (i * 8) % w;
        for (int y = 0; y < h; y++) for (int x = bar; x < Math.min(w, bar + 24); x++) p[y * w + x] = 0xc0c0c0;
        for (int line = 0; line < 12; line++) {
            int y0 = 40 + line * 40;
            if (y0 + 2 >= h) break;
            for (int x = 40; x < Math.min(w, 40 + 300 + (i % 7) * 10); x += 3) {
                p[y0 * w + x] = 0xffffff;
                p[(y0 + 1) * w + x] = 0xffffff;
            }
        }
        return p;
    }

    /** ms a picture (write()), the first ten left out (the encoder's start), and the file read back. */
    private static double write(Path file, int w, int h, int count, PictureEncoder.Factory encoders) throws IOException {
        Random random = new Random(7);
        List<int[]> pictures = new ArrayList<>();
        for (int i = 0; i < 8; i++) pictures.add(picture(w, h, i, random));
        long ns = 0;
        try (OsdVideoWriter out = new OsdVideoWriter(file, w, h, 30, null, encoders)) {
            for (int i = 0; i < count; i++) {
                long t = System.nanoTime();
                out.write(pictures.get(i % pictures.size()), i * 33L);
                if (i >= 10) ns += System.nanoTime() - t;
            }
            assertEquals(count, out.frames());
        }
        ReadBack r = readBack(file);
        assertEquals(count, r.ms().size(), "every picture in the file");
        assertEquals(count, r.decoded(), "every picture decodes");
        assertEquals(0, r.refused());
        assertEquals(w, r.width());
        assertEquals(h, r.height());
        assertTrue(r.keys().get(0), "a key frame first");
        for (int i = 0; i < count; i++) assertEquals(i * 33L, r.ms().get(i), "the picture's ms");
        assertTrue(Math.abs(r.durationMs() - (count - 1) * 33L) < 200, "its end written: " + r.durationMs());
        return ns / 1e6 / (count - 10);
    }

    @Test
    void picturesGoInTheFileInTheAppAndThroughItsOwnProcessAndWhatThatCosts(@TempDir Path dir) throws Exception {
        EncoderProcess process = new EncoderProcess(AppPaths::appCommand, EncoderProcessTest.runIn(), line -> {}, "OSD recording", "", "osd-encoder.log");
        try {
            process.warmUp(); // as the app: started when the recorder is made, long before the first picture
            assertNotNull(process.process());
            StringBuilder cost = new StringBuilder();
            for (int[] size : new int[][]{{1280, 720}, {1920, 1080}}) {
                int w = size[0], h = size[1];
                write(dir.resolve("warm.mkv"), w, h, 12, PictureEncoder.IN_PROCESS); // this JVM's code warm
                double here = write(dir.resolve("here-" + w + ".mkv"), w, h, 90, PictureEncoder.IN_PROCESS);
                double there = write(dir.resolve("there-" + w + ".mkv"), w, h, 90, process);
                cost.append(String.format(Locale.ROOT, "%dx%d: %.2f ms a picture in the app, %.2f ms through its process; ", w, h, here, there));
                assertTrue(there < 250, "through its process: " + there + " ms a picture");
            }
            System.out.println("OSD copy cost (Q-109): " + cost);
            assertEquals(1, process.starts());
        } finally {
            EncoderProcessTest.end(process);
        }
    }

    /** Encoders in this process that can stop as the process's do: the one in use and every new one throw Down. */
    private static final class Stopping implements PictureEncoder.Factory {
        volatile boolean down;
        /** A new encoder's config differs (another FFmpeg after an update, say). */
        volatile boolean otherConfig;
        int opened;

        @Override
        public PictureEncoder open(int width, int height, int fps, int bitRate, int gop) throws IOException {
            if (down) throw new EncoderProcess.Down("the encoder process starts again in 2 s");
            opened++;
            H264Encoder e = new H264Encoder(width, height, fps, bitRate, gop);
            boolean other = otherConfig;
            return new PictureEncoder() {
                public byte[] config() {
                    byte[] c = e.config().clone();
                    if (other) c[c.length - 1] ^= 1;
                    return c;
                }

                public List<H264Encoder.Packet> encode(int[] pixels, boolean keyFrame) throws IOException {
                    if (down) throw new EncoderProcess.Down("the encoder process stopped");
                    return e.encode(pixels, keyFrame);
                }

                public List<H264Encoder.Packet> encodeAgain(boolean keyFrame) throws IOException {
                    return e.encodeAgain(keyFrame);
                }

                public void close() {
                    e.close();
                }
            };
        }
    }

    @Test
    void itsProcessStoppedTheFileGoesOnWithANewEncoderOfTheSameConfig(@TempDir Path dir) throws Exception {
        int w = 640, h = 480;
        Random random = new Random(3);
        Stopping encoders = new Stopping();
        Path file = dir.resolve("copy-osd.mkv");
        try (OsdVideoWriter out = new OsdVideoWriter(file, w, h, 30, null, encoders)) {
            for (int i = 0; i < 20; i++) out.write(picture(w, h, i, random), i * 33L);
            encoders.down = true; // the crash
            assertThrows(EncoderProcess.Down.class, () -> out.write(picture(w, h, 20, random), 20 * 33L));
            assertFalse(out.hasEncoder());
            assertThrows(EncoderProcess.Down.class, out::resume, "not back yet: try later");
            encoders.down = false;
            assertTrue(out.resume(), "the same config: the file goes on");
            for (int i = 60; i < 80; i++) out.write(picture(w, h, i, random), i * 33L); // 1.3 s later
        }
        assertEquals(2, encoders.opened);
        ReadBack r = readBack(file);
        assertEquals(40, r.ms().size());
        assertEquals(40, r.decoded(), "every picture decodes, before and after");
        assertEquals(0, r.refused());
        assertEquals(19 * 33L, r.ms().get(19));
        assertEquals(60 * 33L, r.ms().get(20), "the gap as it was");
        assertTrue(r.keys().get(20), "a key frame after it");
        assertTrue(Math.abs(r.durationMs() - 79 * 33L) < 200, "its end written: " + r.durationMs());
    }

    @Test
    void aNewEncoderOfAnotherConfigIsRefusedAndTheFileClosesWhole(@TempDir Path dir) throws Exception {
        int w = 640, h = 480;
        Random random = new Random(5);
        Stopping encoders = new Stopping();
        Path file = dir.resolve("copy-osd.mkv");
        try (OsdVideoWriter out = new OsdVideoWriter(file, w, h, 30, null, encoders)) {
            for (int i = 0; i < 10; i++) out.write(picture(w, h, i, random), i * 33L);
            encoders.down = true;
            assertThrows(EncoderProcess.Down.class, () -> out.write(picture(w, h, 10, random), 10 * 33L));
            encoders.down = false;
            encoders.otherConfig = true;
            assertFalse(out.resume(), "another config can't go on in this file");
            assertFalse(out.hasEncoder());
        }
        ReadBack r = readBack(file);
        assertEquals(10, r.ms().size());
        assertEquals(10, r.decoded());
        assertTrue(Math.abs(r.durationMs() - 9 * 33L) < 200, "its end written: " + r.durationMs());
    }

    @Test
    void noEncoderNoFile(@TempDir Path dir) {
        Stopping encoders = new Stopping();
        encoders.down = true;
        Path file = dir.resolve("copy-osd.mkv");
        assertThrows(EncoderProcess.Down.class, () -> new OsdVideoWriter(file, 640, 480, 30, null, encoders));
        assertFalse(java.nio.file.Files.exists(file), "its process not there yet: no file made");
    }
}
