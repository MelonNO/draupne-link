package de.droiddrone.pc.gui;

import de.droiddrone.pc.AppPaths;
import de.droiddrone.pc.video.EncoderProcess;
import de.droiddrone.pc.video.EncoderProcessTest;
import de.droiddrone.pc.video.OsdVideoWriterTest;
import de.droiddrone.pc.video.PictureEncoder;
import de.droiddrone.pc.video.TestStreams;
import de.droiddrone.pc.video.VideoPipeline;
import org.bytedeco.ffmpeg.avcodec.AVCodecContext;
import org.bytedeco.ffmpeg.avcodec.AVPacket;
import org.bytedeco.ffmpeg.avformat.AVFormatContext;
import org.bytedeco.ffmpeg.avutil.AVDictionary;
import org.bytedeco.ffmpeg.avutil.AVFrame;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.bytedeco.ffmpeg.global.avcodec.*;
import static org.bytedeco.ffmpeg.global.avformat.*;
import static org.bytedeco.ffmpeg.global.avutil.*;
import static org.junit.jupiter.api.Assertions.*;

class OsdRecorderTest {
    @Test
    void theCopyIsNamedAfterTheRawFileAndBigEnoughForTheText() {
        assertEquals(Path.of("v", "flight-2026-11-06_10-50-02-osd.mkv"), OsdRecorder.osdFile(Path.of("v", "flight-2026-11-06_10-50-02.mkv")));
        assertArrayEquals(new int[]{960, 720}, OsdRecorder.outputSize(640, 480));
        assertArrayEquals(new int[]{1280, 720}, OsdRecorder.outputSize(1280, 720));
        assertArrayEquals(new int[]{1920, 1080}, OsdRecorder.outputSize(1920, 1080));
        assertArrayEquals(new int[]{426, 720}, OsdRecorder.outputSize(240, 406)); // a phone held upright: even sides
    }

    private static final class NoScreen implements VideoPipeline.FrameSink {
        public void videoStarted(int width, int height, boolean mirror) {}
        public int[] targetSize() { return new int[]{0, 0}; }
        public int[] beginFrame(int width, int height) { return new int[width * height]; }
        public void presentFrame() {}
    }

    /** The screen as the copy sees it; recording[0] says whether it was told a copy is being written. */
    private static OsdRecorder.Source screen(boolean[] recording) {
        OsdPreview preview = new OsdPreview();
        return new OsdRecorder.Source() {
            public OsdRenderer.Data osdData() { return preview.data(); }
            public OsdLayout osdLayout() { return OsdLayout.defaults(); }
            public boolean mirror() { return false; }
            public boolean upsideDown() { return false; }
            public double displayMs() { return 5; }
            public void recording(boolean on) { recording[0] = on; }
        };
    }

    /**
     * 2026-12-01 (Q-109, F-248): the copy's encoder as the app has it - a process of its own (worker) - or in this
     * process. The app starts the process when it makes the recorder, at the connection, long before the first armed
     * picture: here it is waited for in the same way.
     */
    private static EncoderProcess process(boolean worker, List<String> said) throws IOException {
        return worker ? new EncoderProcess(AppPaths::appCommand, EncoderProcessTest.runIn(), said::add, "OSD recording", "", "osd-encoder.log") : null;
    }

    private static PictureEncoder.Factory encoders(EncoderProcess process) {
        return process != null ? process : PictureEncoder.IN_PROCESS;
    }

    private static void awaitUp(EncoderProcess process) throws InterruptedException {
        if (process == null) return;
        long end = System.currentTimeMillis() + 20_000;
        while (process.process() == null && System.currentTimeMillis() < end) Thread.sleep(20);
        assertNotNull(process.process(), "the encoder process started with the recorder");
    }

    private static void end(EncoderProcess process) throws InterruptedException {
        if (process != null) EncoderProcessTest.end(process);
    }

    @ParameterizedTest(name = "encoder process {0}")
    @ValueSource(booleans = {false, true})
    void aRecordingAlsoWritesACopyWithTheOsdDrawnIn(boolean worker, @TempDir Path dir) throws Exception {
        TestStreams.Stream s = TestStreams.h264(320, 240, 30, 10);
        CountDownLatch closed = new CountDownLatch(1);
        boolean[] recording = {false};
        List<String> processSaid = new CopyOnWriteArrayList<>();
        EncoderProcess process = process(worker, processSaid);
        try {
            OsdRecorder osd = new OsdRecorder(screen(recording), line -> {
                if (line.contains("closed")) closed.countDown();
            }, encoders(process));
            awaitUp(process);
            VideoPipeline pipeline = new VideoPipeline(new NoScreen(), () -> 40);
            pipeline.setRecordingTap(osd);
            pipeline.startRecording(dir);
            pipeline.onVideoConfig(320, 240, false, false, s.codecConfig());
            short n = 0;
            for (TestStreams.Packet p : s.packets()) {
                byte[] d = p.data();
                pipeline.onVideoFragment(p.keyFrame(), ++n, 0, d.length, d, 0, d.length);
                Thread.sleep(25); // the phone's pace, about
            }
            long end = System.currentTimeMillis() + 3000; // the record thread opens the file, the copy's thread starts on it
            while ((pipeline.recordingFile() == null || !recording[0]) && System.currentTimeMillis() < end) Thread.sleep(5);
            Path raw = pipeline.recordingFile();
            assertNotNull(raw);
            assertTrue(recording[0], "the screen is told to keep the OSD's figures");
            pipeline.stopRecording();
            pipeline.close();
            assertTrue(closed.await(20, TimeUnit.SECONDS), "the copy was closed");
            assertFalse(recording[0]);
            osd.finish(5000);
            Path copy = OsdRecorder.osdFile(raw);
            assertTrue(Files.size(copy) > 0);

            AVFormatContext in = new AVFormatContext(null);
            assertEquals(0, avformat_open_input(in, copy.toString(), null, (AVDictionary) null));
            assertTrue(avformat_find_stream_info(in, (AVDictionary) null) >= 0);
            assertEquals(960, in.streams(0).codecpar().width());
            assertEquals(720, in.streams(0).codecpar().height());
            AVCodecContext dec = avcodec_alloc_context3(avcodec_find_decoder(in.streams(0).codecpar().codec_id()));
            avcodec_parameters_to_context(dec, in.streams(0).codecpar());
            assertEquals(0, avcodec_open2(dec, (org.bytedeco.ffmpeg.avcodec.AVCodec) null, (AVDictionary) null));
            AVPacket pkt = av_packet_alloc();
            AVFrame frame = av_frame_alloc();
            int frames = 0, pictures = 0, bright = 0;
            while (av_read_frame(in, pkt) >= 0) {
                frames++;
                avcodec_send_packet(dec, pkt);
                av_packet_unref(pkt);
                while (avcodec_receive_frame(dec, frame) == 0) {
                    if (++pictures != 10) continue;
                    // the stream is solid red (luma about 81); the OSD's white and green text is far brighter
                    int stride = frame.linesize(0);
                    for (int y = 0; y < 720; y += 2) {
                        for (int x = 0; x < 960; x += 2) {
                            if ((frame.data(0).get((long) y * stride + x) & 0xff) > 150) bright++;
                        }
                    }
                }
            }
            av_frame_free(frame);
            av_packet_free(pkt);
            avcodec_free_context(dec);
            avformat_close_input(in);
            assertTrue(frames >= 25, "pictures in the copy: " + frames); // a few may be left out to keep up
            assertTrue(bright > 500, "the OSD is in the picture: " + bright);
            if (worker) assertEquals(1, process.starts(), "one process for the copy");
        } finally {
            end(process);
        }
        assertTrue(processSaid.isEmpty(), "nothing said while it simply runs: " + processSaid);
    }

    /**
     * F-106 (the test bench's full disk, 2026-11-24): the copy with the OSD of each try on a full disk stayed in
     * Videos with not one byte in it. A copy that got nothing on the disk is deleted, and the log says so instead of
     * "closed, 38 frames"; the raw file beside it, which has its bytes, stays. The full disk is played by Windows' lock
     * on the copy's file, made and locked before the copy begins.
     */
    @ParameterizedTest(name = "encoder process {0}")
    @ValueSource(booleans = {false, true})
    void aCopyThatGotNothingOnTheDiskIsDeleted(boolean worker, @TempDir Path dir) throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name", "").toLowerCase().contains("win"), "a lock that stops a write is Windows' way");
        TestStreams.Stream s = TestStreams.h264(320, 240, 30, 10);
        List<String> said = new CopyOnWriteArrayList<>();
        EncoderProcess process = process(worker, new CopyOnWriteArrayList<>());
        try {
            OsdRecorder osd = new OsdRecorder(screen(new boolean[1]), said::add, encoders(process));
            awaitUp(process);
            List<java.nio.channels.FileChannel> locks = new CopyOnWriteArrayList<>();
            List<Path> raws = new CopyOnWriteArrayList<>();
            VideoPipeline pipeline = new VideoPipeline(new NoScreen(), () -> 40);
            pipeline.setRecordingTap(osd);
            pipeline.setRecordingFileListener(raw -> { // before the copy begins: its file is there, and refuses every byte
                raws.add(raw);
                try {
                    java.nio.channels.FileChannel c = java.nio.channels.FileChannel.open(OsdRecorder.osdFile(raw),
                            java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE);
                    locks.add(c);
                    c.lock(0, Long.MAX_VALUE, false);
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            });
            Path copy;
            try {
                pipeline.startRecording(dir);
                pipeline.onVideoConfig(320, 240, false, false, s.codecConfig());
                short n = 0;
                for (TestStreams.Packet p : s.packets()) {
                    byte[] d = p.data();
                    pipeline.onVideoFragment(p.keyFrame(), ++n, 0, d.length, d, 0, d.length);
                    Thread.sleep(25);
                }
                pipeline.stopRecording();
                pipeline.close();
                assertEquals(1, raws.size(), raws.toString());
                copy = OsdRecorder.osdFile(raws.get(0));
                long end = System.currentTimeMillis() + 20_000; // the copy's own thread ends its file
                while (Files.exists(copy) && said.stream().noneMatch(l -> l.contains("empty, deleted")) && System.currentTimeMillis() < end) Thread.sleep(20);
            } finally {
                for (java.nio.channels.FileChannel c : locks) c.close();
            }
            osd.finish(5000);
            assertFalse(Files.exists(copy), "the copy that got nothing is deleted: " + said);
            assertTrue(said.stream().noneMatch(l -> l.contains("closed")), "not said closed with frames in it: " + said);
            assertTrue(Files.size(raws.get(0)) > 0, "the raw file, which has its bytes, stays");
        } finally {
            end(process);
        }
    }

    /**
     * 2026-12-01 (Q-109, F-248): the app died of a crash inside OpenH264 under the copy's encoder. Now that encoder
     * runs in a process of its own; here it is killed in the middle of a recording, as such a crash ends it. The app
     * goes on: the raw recording has every frame; the copy reads back whole - its end written, every picture decodes -
     * with the pictures before the crash, a gap while the process starts again, and the pictures after it, from a key
     * frame on, in the same file.
     */
    @Test
    void aCrashOfTheCopysEncoderProcessEndsNeitherTheAppNorTheCopy(@TempDir Path dir) throws Exception {
        TestStreams.Stream s = TestStreams.h264(320, 240, 360, 30); // 9 s at the phone's pace
        List<String> said = new CopyOnWriteArrayList<>(), processSaid = new CopyOnWriteArrayList<>();
        CountDownLatch closed = new CountDownLatch(1);
        EncoderProcess process = process(true, processSaid);
        Path raw;
        Process killed = null;
        try {
            OsdRecorder osd = new OsdRecorder(screen(new boolean[1]), line -> {
                said.add(line);
                if (line.contains("closed")) closed.countDown();
            }, process);
            awaitUp(process);
            VideoPipeline pipeline = new VideoPipeline(new NoScreen(), () -> 40);
            pipeline.setRecordingTap(osd);
            pipeline.startRecording(dir);
            pipeline.onVideoConfig(320, 240, false, false, s.codecConfig());
            short n = 0;
            int i = 0, writingAt = -1;
            for (TestStreams.Packet p : s.packets()) {
                byte[] d = p.data();
                pipeline.onVideoFragment(p.keyFrame(), ++n, 0, d.length, d, 0, d.length);
                if (writingAt < 0 && said.stream().anyMatch(l -> l.startsWith("OSD recording to"))) writingAt = i;
                if (killed == null && writingAt >= 0 && i - writingAt >= 40) { // a second and more of pictures in
                    killed = process.process();
                    killed.destroyForcibly(); // as the native encoder's crash: the process is gone at once
                }
                i++;
                Thread.sleep(25);
            }
            raw = pipeline.recordingFile();
            assertNotNull(raw);
            assertNotNull(killed, "the process was killed while recording: " + said);
            assertTrue(killed.waitFor(5, TimeUnit.SECONDS));
            pipeline.stopRecording();
            pipeline.close();
            assertTrue(closed.await(20, TimeUnit.SECONDS), "the copy was closed: " + said);
            osd.finish(5000);
            assertEquals(2, process.starts(), "the copy's process started again");
        } finally {
            end(process);
        }
        assertEquals(1, processSaid.stream().filter(l -> l.startsWith("OSD recording: the encoder process stopped")).count(), "said once, as the copy's: " + processSaid);
        assertTrue(said.contains("OSD recording goes on."), "said: " + said);
        assertTrue(said.stream().noneMatch(l -> l.startsWith("OSD recording stopped")), "the copy didn't stop: " + said);

        OsdVideoWriterTest.ReadBack r = OsdVideoWriterTest.readBack(raw); // the raw recording: every frame, as if nothing happened
        assertEquals(s.packets().size(), r.ms().size(), "every frame in the raw recording");
        assertEquals(0, r.refused());

        Path copy = OsdRecorder.osdFile(raw);
        OsdVideoWriterTest.ReadBack c = OsdVideoWriterTest.readBack(copy);
        assertEquals(0, c.refused(), "every picture of the copy decodes");
        assertEquals(c.ms().size(), c.decoded(), "every picture of the copy decodes");
        long last = c.ms().get(c.ms().size() - 1);
        assertTrue(c.durationMs() > 0 && Math.abs(c.durationMs() - last) < 500, "its end written: " + c.durationMs() + " ms, last picture at " + last);
        int gapAt = 1; // the picture after the longest gap
        for (int k = 2; k < c.ms().size(); k++) {
            if (c.ms().get(k) - c.ms().get(k - 1) > c.ms().get(gapAt) - c.ms().get(gapAt - 1)) gapAt = k;
        }
        long gap = c.ms().get(gapAt) - c.ms().get(gapAt - 1);
        assertTrue(gap >= 1000, "a gap while the process started again: " + gap + " ms");
        assertTrue(gapAt >= 30, "the pictures before the crash: " + gapAt);
        assertTrue(c.ms().size() - gapAt >= 10, "the pictures after it, in the same file: " + (c.ms().size() - gapAt));
        assertTrue(c.keys().get(gapAt), "after the gap from a key frame on");
    }
}
