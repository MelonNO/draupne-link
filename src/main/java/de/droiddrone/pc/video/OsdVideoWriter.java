package de.droiddrone.pc.video;

import org.bytedeco.ffmpeg.avcodec.AVCodecParameters;
import org.bytedeco.ffmpeg.avcodec.AVPacket;
import org.bytedeco.ffmpeg.avformat.AVFormatContext;
import org.bytedeco.ffmpeg.avformat.AVIOContext;
import org.bytedeco.ffmpeg.avformat.AVStream;
import org.bytedeco.ffmpeg.avutil.AVDictionary;
import org.bytedeco.javacpp.BytePointer;
import de.droiddrone.pc.audio.AudioConfig;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.bytedeco.ffmpeg.global.avcodec.*;
import static org.bytedeco.ffmpeg.global.avformat.*;
import static org.bytedeco.ffmpeg.global.avutil.*;

/**
 * Encodes pictures (0xRRGGBB pixels, the OSD already drawn in) into an H.264 MKV - the second file of a recording
 * (1.0.42), next to the stream as it came. Timestamps in ms, the same clock as the raw file's. Not thread-safe.
 * 1.0.45: the live audio as the raw file has it (the same AAC frames and timestamps), when that one has a sound track.
 * <p>
 * 2026-12-01 (Q-109, F-248): the app died of a crash inside OpenH264 under this class's avcodec_send_frame. The
 * encoder is now a {@link PictureEncoder} from a factory - in the app, the copy's own {@link EncoderProcess}, so such a
 * crash ends that process alone. The file (the muxer, the sound) stays here: the encoder's packets go in as they come
 * (Annex B, its config as the track's header, as StreamRecorder does with the phone's). Its process stopped: write()
 * throws {@link EncoderProcess.Down}, the file stays open with all it has, and {@link #resume} takes a new encoder when
 * it has the same config. No MPEG-4 any more: H.264 or no copy.
 */
public final class OsdVideoWriter implements AutoCloseable {
    private final AVFormatContext oc;
    private final AVStream stream;
    /** The sound's track, or null. */
    private AVStream audioStream;
    private AVPacket audioPkt;
    private long lastAudioPts = -1;
    private final AVPacket pkt;
    /** 2026-12-01 (Q-109, F-248): where encoders come from; the one in use (null: its process stopped). */
    private final PictureEncoder.Factory encoders;
    private PictureEncoder enc;
    /** The codec config in the file's header: a new encoder must have the same. */
    private final byte[] config;
    /** A new encoder's first picture is asked as a key frame (it is one anyway). */
    private boolean keyNext = true;
    private final int width, height, fps;
    private long lastPts = -1;
    private long frames;
    private boolean closed;

    /** Bits per second for this picture size: plenty for the OSD's thin lines and text. */
    static int bitrate(int width, int height) {
        return (int) Math.min(8_000_000, Math.max(1_500_000, (long) width * height * 5));
    }

    /**
     * @param audio the raw file's sound track (1.0.45), or null for a file without sound
     * @param encoders 2026-12-01 (Q-109, F-248): where the encoder runs; the encoder opens first - its process not
     *        there ({@link EncoderProcess.Down}): no file is made
     */
    public OsdVideoWriter(Path file, int width, int height, int fps, AudioConfig audio, PictureEncoder.Factory encoders) throws IOException {
        if (width <= 0 || height <= 0 || (width & 1) != 0 || (height & 1) != 0) throw new IOException("Recording with OSD: bad size " + width + "x" + height);
        this.width = width;
        this.height = height;
        this.fps = Math.max(1, fps);
        this.encoders = encoders;
        enc = encoders.open(width, height, this.fps, bitrate(width, height), this.fps * 2); // a key frame every 2 s, as before
        config = enc.config();
        AVFormatContext ctx = new AVFormatContext(null);
        int r = avformat_alloc_output_context2(ctx, null, "matroska", file.toString());
        if (r < 0) {
            enc.close();
            check(r, "create " + file);
        }
        oc = ctx;
        pkt = av_packet_alloc();
        stream = avformat_new_stream(oc, null);
        try {
            if (stream == null) throw new IOException("Recording with OSD: could not set up the file");
            AVCodecParameters par = stream.codecpar();
            par.codec_type(AVMEDIA_TYPE_VIDEO);
            par.codec_id(AV_CODEC_ID_H264);
            par.width(width);
            par.height(height);
            par.bit_rate(bitrate(width, height));
            if (config != null && config.length > 0) { // as StreamRecorder: the muxer makes its header of it
                BytePointer extra = new BytePointer(av_mallocz(config.length + AV_INPUT_BUFFER_PADDING_SIZE));
                extra.put(config);
                par.extradata(extra); // freed with the context
                par.extradata_size(config.length);
            }
            stream.time_base(av_make_q(1, 1000));
            if (audio != null) {
                audioStream = StreamRecorder.addAacStream(oc, audio);
                if (audioStream == null) throw new IOException("Recording with OSD: no audio track");
                audioPkt = av_packet_alloc();
            }
            AVIOContext pb = new AVIOContext(null);
            check(avio_open(pb, file.toString(), AVIO_FLAG_WRITE), "open " + file);
            oc.pb(pb);
            check(avformat_write_header(oc, (AVDictionary) null), "write the header");
        } catch (IOException | RuntimeException e) {
            free();
            throw e;
        }
    }

    /**
     * One picture, width x height 0xRRGGBB pixels, at ptsMs (made strictly rising). 2026-12-01 (Q-109, F-248):
     * {@link EncoderProcess.Down}: the encoder's process stopped - this picture is not in the file, all before it is,
     * and the file stays open for {@link #resume}.
     */
    public void write(int[] pixels, long ptsMs) throws IOException {
        if (closed) throw new IOException("Recording with OSD: closed");
        if (pixels.length < width * height) throw new IllegalArgumentException("Too few pixels");
        if (enc == null) throw new EncoderProcess.Down("no encoder");
        List<H264Encoder.Packet> out;
        try {
            out = enc.encode(pixels, keyNext);
        } catch (EncoderProcess.Down e) {
            enc.close();
            enc = null;
            throw e;
        }
        keyNext = false;
        for (H264Encoder.Packet p : out) { // one a picture (no B-frames, nothing held back)
            long pts = Math.max(ptsMs, lastPts + 1);
            lastPts = pts;
            check(av_new_packet(pkt, p.data().length), "make a packet");
            pkt.data().put(p.data());
            pkt.pts(pts);
            pkt.dts(pts);
            pkt.flags(p.keyFrame() ? AV_PKT_FLAG_KEY : 0);
            pkt.stream_index(stream.index());
            av_packet_rescale_ts(pkt, av_make_q(1, 1000), stream.time_base());
            int r = av_interleaved_write_frame(oc, pkt); // takes the packet's data
            av_packet_unref(pkt);
            check(r, "write a picture");
        }
        frames++;
    }

    /** 2026-12-01 (Q-109, F-248): an encoder in use (false: its process stopped, see {@link #resume}). */
    public boolean hasEncoder() {
        return enc != null;
    }

    /**
     * 2026-12-01 (Q-109, F-248): a new encoder after its process stopped. True: it makes what the file's header
     * describes (the same config) and the next picture is a key frame - the file goes on. False: another config, which
     * this file can't take; the caller closes it. {@link EncoderProcess.Down}: no process yet, try again later.
     */
    public boolean resume() throws IOException {
        if (closed) throw new IOException("Recording with OSD: closed");
        if (enc != null) return true;
        PictureEncoder e = encoders.open(width, height, fps, bitrate(width, height), fps * 2);
        if (!Arrays.equals(e.config(), config)) {
            e.close();
            return false;
        }
        enc = e;
        keyNext = true;
        return true;
    }

    public long frames() {
        return frames;
    }

    /** One AAC frame of the sound at the raw file's timestamp (1.0.45); nothing without a sound track. */
    public void writeAudio(byte[] data, long ptsMs) throws IOException {
        if (closed || audioStream == null || ptsMs <= lastAudioPts) return;
        lastAudioPts = ptsMs;
        check(StreamRecorder.writeAac(oc, audioPkt, audioStream, data, ptsMs), "write the sound");
    }

    /**
     * The file's end written: it reads whole. 2026-12-01 (Q-109, F-248): nothing to drain first - the encoder gives
     * each picture's packet at once - so it needs no encoder: a file whose encoder's process stopped closes as whole.
     */
    @Override
    public void close() {
        if (closed) return;
        closed = true;
        av_write_trailer(oc);
        free();
    }

    private void free() {
        if (oc.pb() != null && !oc.pb().isNull()) avio_closep(oc.pb());
        avformat_free_context(oc);
        av_packet_free(pkt);
        if (audioPkt != null) av_packet_free(audioPkt);
        if (enc != null) {
            enc.close();
            enc = null;
        }
    }

    private static void check(int result, String what) throws IOException {
        if (result < 0) throw new IOException("Recording with OSD: could not " + what + " (" + StreamRecorder.errorText(result) + ")");
    }
}
