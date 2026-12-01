package de.droiddrone.pc.video;

import org.bytedeco.ffmpeg.avcodec.AVPacket;
import org.bytedeco.ffmpeg.avformat.AVFormatContext;
import org.bytedeco.ffmpeg.avutil.AVDictionary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.bytedeco.ffmpeg.global.avcodec.*;
import static org.bytedeco.ffmpeg.global.avformat.*;
import static org.junit.jupiter.api.Assertions.*;

class StreamRecorderTest {
    /** A sink that shows nothing: only the recording is looked at. */
    private static final class NoScreen implements VideoPipeline.FrameSink {
        public void videoStarted(int width, int height, boolean mirror) {}
        public int[] targetSize() { return new int[]{0, 0}; }
        public int[] beginFrame(int width, int height) { return new int[width * height]; }
        public void presentFrame() {}
    }

    /**
     * FFmpeg's words for an error, as the window's log says them. On the test bench's full disk (2026-11-24) it said
     * "OSD recording stopped: Recording with OSD: could not write a picture (No space left on device" and a line of
     * rubbish: the rest of the buffer the words were put in, memory nobody had cleared. Here the buffer is rubbish
     * before, as such memory may be.
     */
    @Test
    void ffmpegsWordsForAnErrorEndWhereTheyEnd() {
        try (org.bytedeco.javacpp.BytePointer buffer = new org.bytedeco.javacpp.BytePointer(256)) {
            byte[] rubbish = new byte[256];
            java.util.Arrays.fill(rubbish, (byte) 'x');
            buffer.put(rubbish);
            int noSpace = -28; // AVERROR(ENOSPC): a full disk
            assertEquals("No space left on device", StreamRecorder.errorText(noSpace, buffer));
        }
        assertEquals("No space left on device", StreamRecorder.errorText(-28));
    }

    @Test
    void thePipelineRecordsWhatArrivesOnItsOwnThread(@TempDir Path dir) throws Exception {
        TestStreams.Stream s = TestStreams.h264(320, 240, 20, 10);
        VideoPipeline pipeline = new VideoPipeline(new NoScreen(), () -> 40);
        pipeline.startRecording(dir);
        pipeline.onVideoConfig(320, 240, false, false, s.codecConfig());
        short n = 0;
        for (TestStreams.Packet p : s.packets()) {
            byte[] d = p.data();
            pipeline.onVideoFragment(p.keyFrame(), ++n, 0, d.length, d, 0, d.length); // each frame in one packet
        }
        Path file = fileOf(pipeline);
        assertNotNull(file, "a file was started at the first key frame");
        pipeline.stopRecording();
        pipeline.close();
        AVFormatContext in = new AVFormatContext(null);
        assertEquals(0, avformat_open_input(in, file.toString(), null, (AVDictionary) null));
        AVPacket pkt = av_packet_alloc();
        int frames = 0;
        while (av_read_frame(in, pkt) >= 0) {
            frames++;
            av_packet_unref(pkt);
        }
        av_packet_free(pkt);
        avformat_close_input(in);
        assertEquals(s.packets().size(), frames);
    }

    /**
     * A file whose start fails after it was opened (here the file listener throws; on a PC, a full disk at its first
     * frame) is closed, not left open: before 1.0.53 the recorder was lost with the exception and the MKV stayed open -
     * locked, not even deletable - until the app closed.
     */
    @Test
    void aFileThatFailsAtItsStartIsClosed(@TempDir Path dir) throws Exception {
        TestStreams.Stream s = TestStreams.h264(320, 240, 10, 10);
        VideoPipeline pipeline = new VideoPipeline(new NoScreen(), () -> 40);
        java.util.concurrent.atomic.AtomicReference<Path> started = new java.util.concurrent.atomic.AtomicReference<>();
        pipeline.setRecordingFileListener(f -> {
            started.set(f);
            throw new IllegalStateException("the listener fails");
        });
        pipeline.startRecording(dir);
        pipeline.onVideoConfig(320, 240, false, false, s.codecConfig());
        feed(pipeline, s, 0, 3, 1);
        long end = System.currentTimeMillis() + 3000;
        while (pipeline.isRecording() && System.currentTimeMillis() < end) Thread.sleep(10);
        assertFalse(pipeline.isRecording(), "the recording stopped on the error");
        assertNotNull(started.get(), "a file was opened");
        Files.delete(started.get()); // an open file can't be deleted on Windows
        pipeline.close();
    }

    /**
     * A write that fails in the middle of a flight (a disk full for a moment, a file held by a virus scanner - here the
     * file listener says so at the first file): the recording goes on in a new file from the next key frame. Until
     * 2026-11-20 it ended for the rest of the connection.
     */
    @Test
    void aFailedWriteBeginsANewFileAtTheNextKeyFrame(@TempDir Path dir) throws Exception {
        TestStreams.Stream s = TestStreams.h264(320, 240, 30, 10); // key frames at 0, 10, 20
        VideoPipeline pipeline = new VideoPipeline(new NoScreen(), () -> 40);
        java.util.List<Path> files = new java.util.concurrent.CopyOnWriteArrayList<>();
        pipeline.setRecordingFileListener(f -> {
            files.add(f);
            if (files.size() == 1) throw new java.io.UncheckedIOException(new java.io.IOException("the disk refused"));
        });
        pipeline.startRecording(dir);
        pipeline.onVideoConfig(320, 240, false, false, s.codecConfig());
        feed(pipeline, s, 0, 30, 1);
        long end = System.currentTimeMillis() + 3000;
        while (files.size() < 2 && System.currentTimeMillis() < end) Thread.sleep(10);
        assertTrue(pipeline.isRecording(), "still recording after the failed write");
        assertEquals(2, files.size(), "a second file, begun at the next key frame: " + files);
        pipeline.stopRecording();
        pipeline.close();
        assertEquals(20, framesAndWidth(files.get(1))[0], "the second file has the frames from the next key frame on");
        Files.delete(files.get(0)); // the first was closed (an open file can't be deleted on Windows)
    }

    /**
     * A disk that keeps refusing (F-105, the test bench's full disk, 2026-11-24): the recording stops after five failed
     * writes and the window is told once, in the pilot's words. Before, only the app's log file said it; the pilot saw
     * the REC mark go without a word. Since I-017 it says it starts again by itself, and waits for room: no file is
     * written, no sixth try within the first wait, and RECORD VIDEO off ends the waiting (RecordingAgainTest).
     */
    @Test
    void aRecordingThatStopsByItselfIsSaidOnceInThePilotsWords(@TempDir Path dir) throws Exception {
        TestStreams.Stream s = TestStreams.h264(320, 240, 16, 2); // a key frame every other frame: a new try each time
        VideoPipeline pipeline = new VideoPipeline(new NoScreen(), () -> 40);
        java.util.List<Path> files = new java.util.concurrent.CopyOnWriteArrayList<>();
        java.util.List<String> said = new java.util.concurrent.CopyOnWriteArrayList<>();
        pipeline.setRecordingFileListener(f -> {
            files.add(f);
            throw new java.io.UncheckedIOException(new java.io.IOException("There is not enough space on the disk"));
        });
        pipeline.setRecordingProblemListener(said::add);
        pipeline.startRecording(dir);
        pipeline.onVideoConfig(320, 240, false, false, s.codecConfig());
        feed(pipeline, s, 0, 16, 1);
        long end = System.currentTimeMillis() + 3000;
        while (said.isEmpty() && System.currentTimeMillis() < end) Thread.sleep(10);
        Thread.sleep(300); // the frames after the stop: within the first wait for room
        assertTrue(pipeline.isRecording(), "waiting for room, not given up");
        assertNull(pipeline.recordingFile(), "no file is being written (no REC mark)");
        assertEquals(VideoRecording.MAX_WRITE_FAILURES, files.size(), "tried five times, then waits: " + files);
        assertEquals(java.util.List.of("RECORDING STOPPED: There is not enough space on the disk - starts again when there is room."), said);
        pipeline.stopRecording();
        assertFalse(pipeline.isRecording(), "RECORD VIDEO off");
        pipeline.close();
        assertEquals("RECORDING STOPPED: could not write a frame (No space left on device) - starts again when there is room.",
                VideoRecording.stoppedLine(new java.io.IOException("Recording: could not write a frame (No space left on device)")), "FFmpeg's words");
        assertEquals("RECORDING STOPPED: IllegalStateException: a fault - VIDEO > RECORD VIDEO off and on to record again.",
                VideoRecording.endedLine(new IllegalStateException("a fault")), "a fault that ends it says how to start it again");
    }

    /**
     * A flush whose bytes the disk refused says so at once (2026-11-24): before, only the next frame's write did - and
     * the first picture of a new part, flushed at once, is the test of room (I-017). Windows' lock refuses every byte,
     * as a full disk does.
     */
    @Test
    void aFlushTheDiskRefusesIsSaidAtOnce(@TempDir Path dir) throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name", "").toLowerCase().contains("win"), "a lock that stops a write is Windows' way");
        TestStreams.Stream s = TestStreams.h264(320, 240, 2, 10);
        Path file = dir.resolve("flight.mkv");
        StreamRecorder r = new StreamRecorder(file, false, 320, 240, s.codecConfig());
        try (java.nio.channels.FileChannel c = java.nio.channels.FileChannel.open(file, java.nio.file.StandardOpenOption.WRITE)) {
            c.lock(0, Long.MAX_VALUE, false);
            r.write(s.packets().get(0).data(), true, 1000);
            java.io.IOException e = assertThrows(java.io.IOException.class, r::flush);
            assertTrue(e.getMessage().startsWith("Recording: could not write to the disk ("), e.getMessage());
        } finally {
            r.close();
        }
        assertEquals(0, Files.size(file), "nothing of it on the disk");
    }

    /**
     * F-106 (the test bench's full disk, 2026-11-24): each try of the recording on a full disk left an empty MKV in
     * Videos, named in the flight's record - 15 files of no byte for one full disk. A part that got nothing on the disk
     * is deleted when it ends and the listener told (the record leaves it out); the part after it stays. The full disk
     * is played by Windows' lock on the first part's file: every write into it fails, as on a disk with no room. Since
     * a part's first picture is flushed at once (I-017) the first part fails at once, and the next part may be begun in
     * the same second - under the same name, free again.
     */
    @Test
    void aPartThatGotNothingOnTheDiskIsDeletedAndThePartAfterItStays(@TempDir Path dir) throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name", "").toLowerCase().contains("win"), "a lock that stops a write is Windows' way");
        TestStreams.Stream s = TestStreams.h264(320, 240, 150, 10);
        VideoPipeline pipeline = new VideoPipeline(new NoScreen(), () -> 40);
        java.util.List<Path> files = new java.util.concurrent.CopyOnWriteArrayList<>(), empty = new java.util.concurrent.CopyOnWriteArrayList<>();
        java.util.List<java.nio.channels.FileChannel> locks = new java.util.concurrent.CopyOnWriteArrayList<>();
        pipeline.setRecordingFileListener(f -> {
            files.add(f);
            if (files.size() > 1) return;
            try { // the first part: not one byte of it reaches the disk
                java.nio.channels.FileChannel c = java.nio.channels.FileChannel.open(f, java.nio.file.StandardOpenOption.WRITE);
                locks.add(c);
                c.lock(0, Long.MAX_VALUE, false);
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        pipeline.setRecordingEmptyListener(empty::add);
        try {
            pipeline.startRecording(dir);
            pipeline.onVideoConfig(320, 240, false, false, s.codecConfig());
            // at the phone's pace: the first part's bytes go to the disk with its first picture, which fails
            int i = 0, more = -1;
            for (; i < s.packets().size() && (more < 0 || i < more); i++) {
                feed(pipeline, s, i, i + 1, i + 1);
                Thread.sleep(20);
                if (more < 0 && files.size() >= 2) more = i + 20; // and a little of the second part
            }
            pipeline.stopRecording();
            pipeline.close();
        } finally {
            for (java.nio.channels.FileChannel c : locks) c.close();
        }
        assertTrue(files.size() >= 2, "a second part after the failed one: " + files);
        assertEquals(java.util.List.of(files.get(0)), empty, "the empty part is told, the other is not");
        java.util.List<Path> left = mkvFiles(dir);
        assertEquals(java.util.List.of(files.get(1)), left, "the part that got nothing is deleted, the one after it stays");
        assertTrue(Files.size(files.get(1)) > 0 && framesAndWidth(files.get(1))[0] > 0, "the part after it stays and plays");
    }

    /** A screen the pictures go to, so frames are presented (each one writes a row of the OSD sidecar). */
    private static final class SmallScreen implements VideoPipeline.FrameSink {
        final java.util.concurrent.atomic.AtomicInteger presented = new java.util.concurrent.atomic.AtomicInteger();
        private final int[] buffer = new int[320 * 240];
        public void videoStarted(int width, int height, boolean mirror) {}
        public int[] targetSize() { return new int[]{320, 240}; }
        public int[] beginFrame(int width, int height) { return buffer; }
        public void presentFrame() { presented.incrementAndGet(); }
    }

    @Test
    void theOsdSidecarHasARowPerPresentedFrameOnTheMkvsClock(@TempDir Path dir) throws Exception {
        TestStreams.Stream s = TestStreams.h264(320, 240, 20, 10);
        SmallScreen screen = new SmallScreen();
        VideoPipeline pipeline = new VideoPipeline(screen, () -> 40);
        pipeline.startRecording(dir);
        pipeline.onVideoConfig(320, 240, false, false, s.codecConfig());
        short n = 0;
        long end = System.currentTimeMillis() + 5000;
        for (TestStreams.Packet p : s.packets()) {
            byte[] d = p.data();
            pipeline.onVideoFragment(p.keyFrame(), ++n, 0, d.length, d, 0, d.length);
            while (pipeline.framesDone() < n && System.currentTimeMillis() < end) Thread.sleep(2); // one at a time: every frame drawn
        }
        Path file = fileOf(pipeline);
        assertNotNull(file);
        pipeline.stopRecording();
        pipeline.close();
        Path csv = file.resolveSibling(file.getFileName().toString().replace(".mkv", ".csv"));
        assertTrue(Files.exists(csv), "next to the MKV: " + csv);
        java.util.List<String> lines = Files.readAllLines(csv);
        assertEquals(StreamRecorder.OSD_HEADER, lines.get(0));
        assertEquals(screen.presented.get(), lines.size() - 1, "a row per presented frame");
        assertTrue(lines.size() >= 10, "most frames were drawn: " + lines.size());
        long last = -1;
        for (String line : lines.subList(1, lines.size())) {
            String[] cols = line.split(",", -1);
            assertEquals(19, cols.length, line);
            long pts = Long.parseLong(cols[0]);
            assertTrue(pts >= last, "pts never go back: " + line);
            last = pts;
            assertEquals("40", cols[1], "the ping");
            assertEquals("", cols[2], "no telemetry: empty, not NaN");
        }
        assertTrue(last < 2000, "the MKV's clock: ms from the first key frame, " + last);
    }

    /** The file being written, once the record thread has opened it (up to 3 s). */
    private static Path fileOf(VideoPipeline pipeline) throws InterruptedException {
        long end = System.currentTimeMillis() + 3000;
        while (pipeline.recordingFile() == null && System.currentTimeMillis() < end) Thread.sleep(5);
        return pipeline.recordingFile();
    }

    /** The frames in an MKV file and its picture width. */
    private static int[] framesAndWidth(Path file) {
        AVFormatContext in = new AVFormatContext(null);
        assertEquals(0, avformat_open_input(in, file.toString(), null, (AVDictionary) null), "opens: " + file);
        assertTrue(avformat_find_stream_info(in, (AVDictionary) null) >= 0);
        int width = in.streams(0).codecpar().width();
        AVPacket pkt = av_packet_alloc();
        int n = 0;
        while (av_read_frame(in, pkt) >= 0) {
            n++;
            av_packet_unref(pkt);
        }
        av_packet_free(pkt);
        avformat_close_input(in);
        return new int[]{n, width};
    }

    private static java.util.List<Path> mkvFiles(Path dir) throws java.io.IOException {
        try (java.util.stream.Stream<Path> files = Files.list(dir)) {
            // in the order they were started: a second file in the same second is named "-2", which sorts first
            return files.filter(f -> f.toString().endsWith(".mkv"))
                    .sorted(java.util.Comparator.comparing((Path f) -> f.getFileName().toString().substring(0, "flight-yyyy-MM-dd_HH-mm-ss".length()))
                            .thenComparing(f -> f.getFileName().toString().length())
                            .thenComparing(f -> f.getFileName().toString()))
                    .toList();
        }
    }

    private static void feed(VideoPipeline p, TestStreams.Stream s, int from, int to, int firstNumber) throws InterruptedException {
        for (int i = from; i < to; i++) {
            byte[] d = s.packets().get(i).data();
            p.onVideoFragment(s.packets().get(i).keyFrame(), (short) (firstNumber + i - from), 0, d.length, d, 0, d.length);
            Thread.sleep(5);
        }
    }

    /**
     * M6: the phone restarts its stream at another size, its key frame 1 before its config (the usual order). The new
     * stream gets a file of its own from that key frame on; before 1.0.49 the key frame and the frames up to the config
     * went into the old file (of the old size), and the new file waited for the next key frame (here none comes).
     */
    @Test
    void aRestartedStreamGetsItsOwnFileFromItsFirstKeyFrame(@TempDir Path dir) throws Exception {
        TestStreams.Stream a = TestStreams.h264(320, 240, 20, 10);
        TestStreams.Stream b = TestStreams.h264(160, 120, 15, 30); // one key frame, its first
        VideoPipeline pipeline = new VideoPipeline(new NoScreen(), () -> 40);
        pipeline.setKeyFrameSender(() -> { });
        pipeline.setConfigRequester(() -> { });
        pipeline.startRecording(dir);
        pipeline.onVideoConfig(320, 240, false, false, a.codecConfig());
        feed(pipeline, a, 0, 20, 1);
        feed(pipeline, b, 0, 5, 1); // the restart: key frame 1 and four more before the config
        pipeline.onVideoConfig(160, 120, false, false, b.codecConfig());
        feed(pipeline, b, 5, 15, 6);
        Thread.sleep(300);
        pipeline.stopRecording();
        pipeline.close();
        java.util.List<Path> files = mkvFiles(dir);
        assertEquals(2, files.size(), "a file per stream: " + files);
        assertArrayEquals(new int[]{20, 320}, framesAndWidth(files.get(0)), "the first stream, nothing of the second");
        assertArrayEquals(new int[]{15, 160}, framesAndWidth(files.get(1)), "the second, from its key frame 1");
    }

    /** How the phone's restarted stream (key frame 1 again, the same size) and its config come to the PC. */
    private enum SameConfigRestart { KEY_FRAME_FIRST, CONFIG_FIRST, NO_CONFIG }

    /**
     * F-107 (2026-11-25, test day, AG-REC; the lab's logs): one flight's recording came as three files within 22 s - a new
     * one at every restart of the phone's stream (a tier's step, a resent config), the picture's size the same. A restart
     * under the same config goes on in the file in hand; only another config begins a new one.
     */
    private void aRestartAtTheSameSizeStaysInOneFile(Path dir, SameConfigRestart how) throws Exception {
        TestStreams.Stream s = TestStreams.h264(320, 240, 30, 10, true); // key frames at 0, 10, 20; each one its own picture
        VideoPipeline pipeline = new VideoPipeline(new NoScreen(), () -> 40);
        pipeline.setKeyFrameSender(() -> { });
        pipeline.setConfigRequester(() -> { });
        java.util.List<Path> files = new java.util.concurrent.CopyOnWriteArrayList<>();
        pipeline.setRecordingFileListener(files::add);
        java.util.concurrent.atomic.AtomicInteger copies = new java.util.concurrent.atomic.AtomicInteger(), copied = new java.util.concurrent.atomic.AtomicInteger();
        pipeline.setRecordingTap(new VideoPipeline.RecordingTap() { // the OSD copy's side: a file of its own per raw file
            public void fileStarted(Path rawFile, boolean hevc, int width, int height, byte[] codecConfig) { copies.incrementAndGet(); }
            public void frame(byte[] data, boolean keyFrame, long arrivedMs) { copied.incrementAndGet(); }
            public void fileEnded() {}
        });
        pipeline.startRecording(dir);
        pipeline.onVideoConfig(320, 240, false, false, s.codecConfig());
        feed(pipeline, s, 0, 10, 1);
        if (how == SameConfigRestart.CONFIG_FIRST) pipeline.onVideoConfig(320, 240, false, false, s.codecConfig());
        feed(pipeline, s, 10, 15, 1); // the restart: numbered from key frame 1 again
        if (how == SameConfigRestart.KEY_FRAME_FIRST) pipeline.onVideoConfig(320, 240, false, false, s.codecConfig());
        if (how == SameConfigRestart.NO_CONFIG) Thread.sleep(VideoPipeline.CONFIG_WAIT_MS + 200); // none comes: on under the one in hand
        feed(pipeline, s, 15, 20, 6);
        Thread.sleep(300);
        pipeline.stopRecording();
        pipeline.close();
        if (how == SameConfigRestart.NO_CONFIG) {
            // no config came: it may be another size whose config was lost - its frames in a file of their own, the
            // file in hand left whole (as before F-107's fix)
            assertEquals(2, files.size(), how + ": " + files);
            assertEquals(10, framesAndWidth(files.get(0))[0], how + ": the first stream's frames only");
            assertEquals(10, framesAndWidth(files.get(1))[0], how + ": the restart's, from its key frame 1");
            assertEquals(2, copies.get(), how + ": the OSD copy follows");
            return;
        }
        assertEquals(1, files.size(), how + ": one file for the stream at one size: " + files);
        assertEquals(1, mkvFiles(dir).size(), how + ": " + mkvFiles(dir));
        assertEquals(1, copies.get(), how + ": one OSD copy too");
        assertEquals(20, copied.get(), how + ": every frame in it");
        assertArrayEquals(new int[]{20, 320}, framesAndWidth(files.get(0)), how + ": every frame, before the restart and after it");
    }

    @Test
    void aRestartAtTheSameSizeStaysInOneFileItsKeyFrameFirst(@TempDir Path dir) throws Exception {
        aRestartAtTheSameSizeStaysInOneFile(dir, SameConfigRestart.KEY_FRAME_FIRST);
    }

    @Test
    void aRestartAtTheSameSizeStaysInOneFileItsConfigFirst(@TempDir Path dir) throws Exception {
        aRestartAtTheSameSizeStaysInOneFile(dir, SameConfigRestart.CONFIG_FIRST);
    }

    @Test
    void aRestartWhoseConfigNeverCameGetsAFileOfItsOwn(@TempDir Path dir) throws Exception {
        aRestartAtTheSameSizeStaysInOneFile(dir, SameConfigRestart.NO_CONFIG);
    }

    /** A recording tap whose first frame() holds the record thread up to 3 s: a slow disk. */
    private static final class SlowTap implements VideoPipeline.RecordingTap {
        final java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch inside = new java.util.concurrent.CountDownLatch(1);
        private final java.util.concurrent.atomic.AtomicBoolean first = new java.util.concurrent.atomic.AtomicBoolean(true);

        public void fileStarted(Path rawFile, boolean hevc, int width, int height, byte[] codecConfig) {}

        public void frame(byte[] data, boolean keyFrame, long arrivedMs) {
            if (!first.getAndSet(false)) return;
            inside.countDown();
            try {
                release.await(3, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            }
        }

        public void fileEnded() {}
    }

    /**
     * M7: the recording stopped and started again while the old one still writes (its thread held past the stop's
     * 2 s wait). Before 1.0.49 the new one cleared the shared queue (the old one's stop with it) and the old thread
     * wrote the new recording's frames into its file: both broke. Now each has its own; the new one waits.
     */
    @Test
    void aRecordingRestartedWhileTheLastStillWritesBreaksNeither(@TempDir Path dir) throws Exception {
        TestStreams.Stream s = TestStreams.h264(320, 240, 20, 10); // key frames 1 and 11
        VideoPipeline pipeline = new VideoPipeline(new NoScreen(), () -> 40);
        pipeline.setKeyFrameSender(() -> { });
        SlowTap tap = new SlowTap();
        pipeline.setRecordingTap(tap);
        pipeline.startRecording(dir);
        pipeline.onVideoConfig(320, 240, false, false, s.codecConfig());
        feed(pipeline, s, 0, 10, 1);
        assertTrue(tap.inside.await(2, java.util.concurrent.TimeUnit.SECONDS));
        pipeline.stopRecording(); // waits 2 s: the thread is still held
        pipeline.startRecording(dir);
        feed(pipeline, s, 10, 20, 11);
        tap.release.countDown();
        Thread.sleep(500);
        pipeline.stopRecording();
        pipeline.close();
        java.util.List<Path> files = mkvFiles(dir);
        assertEquals(2, files.size(), "two files, not one over the other: " + files);
        assertEquals(10, framesAndWidth(files.get(0))[0], "the first recording's frames, all of them, only them");
        assertEquals(10, framesAndWidth(files.get(1))[0], "the second's from its key frame");
    }

    /** The frames in a file as it stands now, not closed (as an app that was killed leaves it): -1 when it does not open. */
    private static int framesAsKilled(Path file, Path copy) throws java.io.IOException {
        Files.copy(file, copy, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        AVFormatContext in = new AVFormatContext(null);
        if (avformat_open_input(in, copy.toString(), null, (AVDictionary) null) != 0) return -1;
        AVPacket pkt = av_packet_alloc();
        int n = 0;
        while (av_read_frame(in, pkt) >= 0) {
            n++;
            av_packet_unref(pkt);
        }
        av_packet_free(pkt);
        avformat_close_input(in);
        return n;
    }

    /**
     * The app killed, or the laptop's battery gone, in flight: what the file holds then. Three seconds of picture
     * after one key frame - the usual stretch between key frames is 2 to 10 s - written, then the file copied as it
     * stands. Until 2026-11-20 the once-a-second flush left the cluster in hand in memory: none of it was in the file.
     */
    @Test
    void whatIsRecordedIsInTheFileAtTheNextFlushNotWhenItsClusterEnds(@TempDir Path dir) throws Exception {
        TestStreams.Stream s = TestStreams.h264(320, 240, 90, 300);
        Path file = dir.resolve("flight.mkv");
        try (StreamRecorder r = new StreamRecorder(file, false, 320, 240, s.codecConfig())) {
            long t = 1000;
            for (TestStreams.Packet p : s.packets()) r.write(p.data(), p.keyFrame(), t += 33);
            int before = framesAsKilled(file, dir.resolve("killed-before.mkv"));
            r.flush();
            int after = framesAsKilled(file, dir.resolve("killed-after.mkv"));
            assertEquals(s.packets().size(), after, "every frame written is in the file after the flush (before it: " + before + ")");
            assertTrue(before < after, "(without the flush the file had " + before + " of " + after + ": the cluster in hand was in memory)");
            // and the recording goes on into the same file, whole when closed
            for (TestStreams.Packet p : s.packets().subList(1, 31)) r.write(p.data(), false, t += 33);
        }
        assertEquals(s.packets().size() + 30, framesAndWidth(file)[0], "the file closed after a flush plays to its end");
    }

    /** The link lost: no frame comes any more, the recording stays open. What came before is in the file a second later. */
    @Test
    void whenThePictureStopsComingWhatWasRecordedGoesToTheDisk(@TempDir Path dir) throws Exception {
        TestStreams.Stream s = TestStreams.h264(320, 240, 45, 300);
        VideoPipeline pipeline = new VideoPipeline(new NoScreen(), () -> 40);
        pipeline.startRecording(dir);
        pipeline.onVideoConfig(320, 240, false, false, s.codecConfig());
        feed(pipeline, s, 0, s.packets().size(), 1);
        Path file = fileOf(pipeline);
        assertNotNull(file);
        try {
            long end = System.currentTimeMillis() + 4000;
            int inFile = -1;
            while (System.currentTimeMillis() < end && inFile < s.packets().size()) {
                Thread.sleep(200);
                inFile = framesAsKilled(file, dir.resolve("killed.mkv"));
            }
            assertEquals(s.packets().size(), inFile, "all " + s.packets().size() + " frames are in the file within a few seconds of the last one, the recording still open");
        } finally {
            pipeline.stopRecording();
            pipeline.close();
        }
    }

    @Test
    void theStreamIsWrittenAsItCameAndPlaysBack(@TempDir Path dir) throws Exception {
        TestStreams.Stream s = TestStreams.h264(320, 240, 30, 10);
        Path file = dir.resolve("flight.mkv");
        try (StreamRecorder r = new StreamRecorder(file, false, 320, 240, s.codecConfig())) {
            r.write(s.packets().get(1).data(), false, 0); // before the first key frame: skipped
            long t = 1000;
            for (TestStreams.Packet p : s.packets()) r.write(p.data(), p.keyFrame(), t += 33);
            assertEquals(s.packets().size(), r.frames());
        }
        assertTrue(Files.size(file) > 1000);
        // read back: every frame there, H.264, the right size
        AVFormatContext in = new AVFormatContext(null);
        assertEquals(0, avformat_open_input(in, file.toString(), null, (AVDictionary) null));
        assertTrue(avformat_find_stream_info(in, (AVDictionary) null) >= 0);
        assertEquals(AV_CODEC_ID_H264, in.streams(0).codecpar().codec_id());
        assertEquals(320, in.streams(0).codecpar().width());
        AVPacket pkt = av_packet_alloc();
        int n = 0;
        while (av_read_frame(in, pkt) >= 0) {
            n++;
            av_packet_unref(pkt);
        }
        av_packet_free(pkt);
        avformat_close_input(in);
        assertEquals(s.packets().size(), n);
    }
}
