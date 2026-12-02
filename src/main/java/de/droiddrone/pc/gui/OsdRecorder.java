package de.droiddrone.pc.gui;

import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.video.EncoderProcess;
import de.droiddrone.pc.video.OsdVideoWriter;
import de.droiddrone.pc.video.PictureEncoder;
import de.droiddrone.pc.video.VideoDecoder;
import de.droiddrone.pc.video.VideoPipeline;

import java.nio.file.Path;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.Consumer;

/**
 * The second file of a recording (1.0.42): the video with the OSD drawn in, as the pilot saw it, next to the stream as
 * it came ("flight-...-osd.mkv" beside "flight-....mkv"). Its own thread at the lowest priority, its own decoder in
 * software on that thread, the OSD painted with the figures the screen painted last, OpenH264 on that thread too - so
 * nothing of it runs beside the live video's own threads, and the live picture never waits for it. Behind (a slow
 * PC): pictures are left out of this file (never out of the raw one); far behind: frames up to the next key frame.
 * 1.0.45: the raw file's sound goes in too, the same frames at the same timestamps, through a queue of its own (the
 * frame queue's length says how far behind the pictures are).
 * 2026-12-01 (Q-109, F-248): OpenH264 crashed the app on this thread. The encoder now runs where the factory says -
 * in the app, a process of its own: its crash ends that process, not the app. The file stays open with all it has,
 * the pictures meanwhile are left out (the sound goes on), and a new encoder with the same config goes on in it; one
 * with another config: the file is closed whole and the copy waits for the next part.
 */
final class OsdRecorder implements VideoPipeline.RecordingTap {
    /** About three seconds of frames waiting; more and frames are dropped up to the next key frame. */
    static final int QUEUE = 90;
    /** Frames waiting beyond this: pictures are decoded (they must be) but not drawn and encoded, to catch up. */
    static final int BEHIND = 6;
    /** The OSD's text needs some size: pictures smaller than this height are scaled up to it. */
    static final int MIN_HEIGHT = 720;

    private record Start(Path rawFile, boolean hevc, int width, int height, byte[] codecConfig) {}

    private record Frame(byte[] data, boolean keyFrame, long arrivedMs) {}

    private record Sound(byte[] data, long ptsMs) {}

    /** The file just started has a sound track of this stream: in the frame queue, so it comes after its Start. */
    private record Track(de.droiddrone.pc.audio.AudioConfig config) {}

    /** The sound waiting for the file: about 5 s; more and the oldest go. */
    static final int SOUND_QUEUE = 240;

    private static final Object END = new Object();
    /** The app closes: the file in hand is closed and the thread ends (see finish). */
    private static final Object FINISH = new Object();
    /** finish() was called: the frames still waiting are left out, so the file closes at once. */
    private volatile boolean finishing;

    /** What the screen shows, for this file: the OSD's figures as last painted, its layout, the picture's way round. */
    interface Source {
        OsdRenderer.Data osdData();

        OsdLayout osdLayout();

        boolean mirror();

        boolean upsideDown();

        double displayMs();

        /** A file with the OSD is being written: the screen takes the OSD's figures even with the HUD hidden. */
        void recording(boolean on);

        /** Round 6 (L): a rover's own OSD layers as the screen last kept them for the recording; null for a drone. */
        default java.awt.image.BufferedImage roverOverlay() {
            return null;
        }

        static Source of(VideoView v) {
            return new Source() {
                public OsdRenderer.Data osdData() { return v.lastOsdData(); }
                public OsdLayout osdLayout() { return v.shownLayout(); } // round 6: a rover's without the flying elements
                public java.awt.image.BufferedImage roverOverlay() { return v.roverOverlay(); }
                public boolean mirror() { return v.isMirror(); }
                public boolean upsideDown() { return v.isUpsideDown(); }
                public double displayMs() { return v.displayMs(); }
                public void recording(boolean on) { v.setOsdRecording(on); }
            };
        }
    }

    private final Source view;
    private final Consumer<String> log;
    private final LinkedBlockingQueue<Object> queue = new LinkedBlockingQueue<>(QUEUE);
    private final java.util.concurrent.ArrayBlockingQueue<Sound> sound = new java.util.concurrent.ArrayBlockingQueue<>(SOUND_QUEUE);
    private volatile boolean dropping; // the queue overflowed: frames left out up to the next key frame
    private Thread thread;
    /** 2026-12-01 (Q-109, F-248): where the copy's encoder runs (the app: an EncoderProcess of its own). */
    private final PictureEncoder.Factory encoders;
    /** 2026-12-01 (Q-109, F-248): no encoder (its process stopped or starts again): asked for again this often. */
    static final long RETRY_MS = 1000;

    /** @param encoders 2026-12-01 (Q-109, F-248): where the encoder runs - in the app its own EncoderProcess */
    OsdRecorder(Source view, Consumer<String> log, PictureEncoder.Factory encoders) {
        this.view = view;
        this.log = log;
        this.encoders = encoders;
        // 2026-12-01 (Q-109, F-248): the encoder's process started now (made at the connection), not at the first
        // armed picture - the pictures would be left out while a JVM starts
        Thread warm = new Thread(encoders::warmUp, "osd-encoder-start");
        warm.setDaemon(true);
        warm.start();
    }

    /** The file next to the raw one: "flight-x.mkv" -> "flight-x-osd.mkv". */
    static Path osdFile(Path rawFile) {
        String name = rawFile.getFileName().toString().replaceFirst("\\.mkv$", "");
        return rawFile.resolveSibling(name + "-osd.mkv");
    }

    /** The size of the file with the OSD for a w x h stream: at least MIN_HEIGHT high, even sides, the same shape. */
    static int[] outputSize(int w, int h) {
        if (w <= 0 || h <= 0) return new int[]{0, 0};
        int oh = Math.max(h, MIN_HEIGHT);
        int ow = (int) Math.round(w * (double) oh / h);
        return new int[]{ow & ~1, oh & ~1};
    }

    // ------------------------------------------------------------------ the record thread (must not wait)

    @Override
    public synchronized void fileStarted(Path rawFile, boolean hevc, int width, int height, byte[] codecConfig) {
        if (thread == null || !thread.isAlive()) {
            thread = new Thread(this::run, "videoRecordOsd");
            thread.setDaemon(true);
            thread.setPriority(Thread.MIN_PRIORITY);
            thread.start();
        }
        view.recording(true);
        dropping = false;
        sound.clear();
        Start s = new Start(rawFile, hevc, width, height, codecConfig == null ? null : codecConfig.clone());
        if (!queue.offer(s)) { // far behind with the last file: that one ends here
            queue.clear();
            queue.offer(END);
            queue.offer(s);
        }
    }

    @Override
    public void frame(byte[] data, boolean keyFrame, long arrivedMs) {
        if (dropping) {
            if (!keyFrame) return;
            dropping = false;
        }
        if (!queue.offer(new Frame(data, keyFrame, arrivedMs))) dropping = true;
    }

    @Override
    public void audioTrack(de.droiddrone.pc.audio.AudioConfig config) {
        queue.offer(new Track(config)); // full: this file goes without sound, the next one has it
    }

    @Override
    public void audio(byte[] data, long ptsMs) {
        if (!sound.offer(new Sound(data, ptsMs))) {
            sound.poll();
            sound.offer(new Sound(data, ptsMs));
        }
    }

    @Override
    public void fileEnded() {
        view.recording(false);
        if (!queue.offer(END)) {
            queue.clear();
            queue.offer(END);
        }
    }

    /**
     * The app closes (1.0.49): what is waiting is left out, the file is closed - its end written, so it is whole - and
     * the thread ends; waits up to ms for that. Before, the app exited with the file still open: a daemon thread at
     * the lowest priority, often seconds behind.
     */
    void finish(long ms) {
        Thread t;
        synchronized (this) {
            t = thread;
            thread = null;
            if (t == null || !t.isAlive()) return;
            finishing = true;
            if (!queue.offer(FINISH)) {
                queue.clear();
                queue.offer(FINISH);
            }
        }
        try {
            t.join(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ------------------------------------------------------------------ its own thread

    private VideoDecoder decoder;
    private OsdVideoWriter writer;
    private Path file;
    /** This file's sound track (Track, right after its Start); null = none. */
    private de.droiddrone.pc.audio.AudioConfig audioTrack;
    private boolean failed;
    private long firstMs = -1;
    private long left, written;
    /** 2026-12-01 (Q-109, F-248): no encoder: the next try for one at this time (MonoClock); -1 = one is in use. */
    private long retryAtMs = -1;
    /** The picture with the OSD over it (1.0.65: shared with the STANAG streams). */
    private final OsdFrame frame = new OsdFrame();

    private void run() {
        while (true) {
            Object item;
            try {
                item = queue.take();
            } catch (InterruptedException e) {
                close();
                return;
            }
            if (item == FINISH) {
                close();
                finishing = false;
                return;
            }
            if (finishing && item instanceof Frame) continue;
            try {
                if (item instanceof Start s) {
                    close();
                    file = osdFile(s.rawFile());
                    failed = false;
                    firstMs = -1;
                    left = written = 0;
                    retryAtMs = -1; // 2026-12-01 (Q-109, F-248): a new part asks for an encoder at once
                    audioTrack = null;
                    decoder = VideoDecoder.oneThread(s.hevc(), s.codecConfig());
                } else if (item instanceof Track t) {
                    if (writer == null) audioTrack = t.config();
                } else if (item == END) {
                    close();
                } else if (item instanceof Frame f && decoder != null && !failed) {
                    if (firstMs < 0) firstMs = f.arrivedMs(); // the raw file's first key frame: the same clock
                    writeSound(); // with every frame, the pictures left out too
                    if (!decoder.decode(f.data(), f.data().length)) continue;
                    if (queue.size() > BEHIND) { // behind: this picture is left out, the next ones keep up
                        left++;
                        continue;
                    }
                    draw(f.arrivedMs() - firstMs);
                }
            } catch (Throwable e) { // this file only: the raw recording goes on regardless
                failed = true;
                log.accept("OSD recording stopped: " + (e.getMessage() == null ? e.toString() : e.getMessage()));
                closeWriter();
            }
        }
    }

    private void draw(long ptsMs) throws java.io.IOException {
        int[] size = outputSize(decoder.width(), decoder.height());
        int w = size[0], h = size[1];
        if (w <= 0 || h <= 0) return;
        // 2026-12-01 (Q-109, F-248): no encoder (its process stopped, or starts again): pictures left out until the
        // next try; the file stays open, the sound goes on in it
        if (retryAtMs >= 0 && MonoClock.ms() < retryAtMs) {
            left++;
            return;
        }
        try {
            if (writer == null) {
                writer = new OsdVideoWriter(file, w, h, 30, audioTrack, encoders); // its encoder first: none, no file
                frame.size(w, h);
                log.accept("OSD recording to " + file + " (" + w + "x" + h + ").");
            } else if (!writer.hasEncoder()) {
                // another config can't go on in this file: it is closed whole (run), the next part has a copy again
                if (!writer.resume()) throw new java.io.IOException("the new encoder differs");
                log.accept("OSD recording goes on.");
            }
            retryAtMs = -1;
        } catch (EncoderProcess.Down e) { // said once by the process itself
            retryAtMs = MonoClock.ms() + RETRY_MS;
            left++;
            return;
        }
        if (frame.width() != w || frame.height() != h) return; // the stream changed size: a new file comes with it
        boolean flipX = view.mirror() != view.upsideDown(), flipY = view.upsideDown(); // as the screen shows it
        OsdRenderer.Data osd = view.osdData();
        // fleet AL-21: the lead's recording leaves the launch views out (each reserve's phone records its own launch)
        if (osd != null && osd.fleet() != null) osd = osd.withFleet(osd.fleet().withoutMinis());
        frame.draw(decoder, flipX, flipY, osd, view.osdLayout(), view.displayMs(), view.roverOverlay());
        try {
            writer.write(frame.pixels(), ptsMs);
        } catch (EncoderProcess.Down e) {
            // 2026-12-01 (Q-109, F-248): the encoder's process stopped (said once by it): all written so far stays in
            // the open file, and the next picture asks for a new encoder
            retryAtMs = MonoClock.ms();
            left++;
            return;
        }
        written++;
    }

    /** The sound that came meanwhile; before the first picture there is no file yet, and it goes. */
    private void writeSound() throws java.io.IOException {
        Sound s;
        while ((s = sound.poll()) != null) {
            if (writer != null) writer.writeAudio(s.data(), s.ptsMs());
        }
    }

    /** Closes the copy; one that got nothing on the disk (a full disk) is deleted, and said so. A file with any byte stays. */
    private void closeWriter() {
        if (writer != null) {
            writer.close();
            if (de.droiddrone.pc.DiskSpace.deleteIfEmpty(file)) {
                log.accept("OSD recording: " + file.getFileName() + " empty, deleted.");
            } else {
                log.accept("OSD recording: " + file.getFileName() + " closed, " + written + " frames" // I-006: a video's word
                        + (left > 0 ? " (" + left + " dropped)" : "") + ".");
            }
            writer = null;
        } else if (file != null) {
            de.droiddrone.pc.DiskSpace.deleteIfEmpty(file); // its start failed after the file was made
        }
    }

    private void close() {
        closeWriter();
        if (decoder != null) {
            decoder.close();
            decoder = null;
        }
        frame.clear();
    }
}
