package de.droiddrone.rover.pi.video;

import de.droiddrone.common.UdpCommon;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.video.VideoPipeline;
import de.droiddrone.testing.Ports;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static de.droiddrone.testing.Waits.waitFor;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The whole Pi video path on loopback: a stream served over RTSP (the camera's own HEVC sample where it is, else an
 * H.264 test picture), RtspSource's ffmpeg reading it, AnnexB, PiVideoSender, and the PC's real receive and decode
 * classes. The PC's key frame requests go back to the sender as KEY_FRAME_REQUEST would. Each stage's delay printed.
 */
class RoverVideoChainTest {
    @Test
    void rtspToThePcsPicture(@TempDir Path dir) throws Exception {
        String ffmpeg;
        try {
            ffmpeg = org.bytedeco.javacpp.Loader.load(org.bytedeco.ffmpeg.ffmpeg.class);
        } catch (Throwable e) {
            ffmpeg = null;
        }
        assumeTrue(ffmpeg != null, "no bundled ffmpeg");
        RtspSourceTest.ffmpeg = ffmpeg;
        Path sample = RealCameraStreamTest.sample();
        boolean hevc = sample != null;
        Path input = hevc ? sample : RtspSourceTest.h264File(dir);

        AtomicInteger presented = new AtomicInteger();
        AtomicReference<int[]> started = new AtomicReference<>();
        VideoPipeline pipeline = new VideoPipeline(new VideoPipeline.FrameSink() {
            @Override
            public void videoStarted(int width, int height, boolean mirror) {
                started.set(new int[]{width, height});
            }

            @Override
            public int[] targetSize() {
                return new int[]{640, 360};
            }

            @Override
            public int[] beginFrame(int width, int height) {
                return new int[width * height];
            }

            @Override
            public void presentFrame() {
                presented.incrementAndGet();
            }
        }, () -> 20);
        pipeline.setDrawEveryFrame(true);
        AtomicLong lastFragmentNs = new AtomicLong();
        PiVideoSender[] senderRef = new PiVideoSender[1];
        PiVideoSender sender = new PiVideoSender(d -> {
            if (d[0] == UdpCommon.VideoInitialFrame) {
                int w = ((d[3] & 0xff) << 8) | (d[4] & 0xff), h = ((d[5] & 0xff) << 8) | (d[6] & 0xff);
                pipeline.onVideoConfig(w, h, d[7] != 0, d[8] != 0, java.util.Arrays.copyOfRange(d, 9, d.length));
            } else {
                lastFragmentNs.set(System.nanoTime());
                ControlLink.deliverVideo(pipeline, d, d.length);
            }
        });
        senderRef[0] = sender;
        // the PC's requests as the link would carry them: KEY_FRAME_REQUEST and GetVideoConfig
        pipeline.observe(() -> sender.handle(new byte[]{de.droiddrone.common.PacketIds.KEY_FRAME_REQUEST}, 1),
                () -> sender.handle(new byte[]{UdpCommon.GetVideoConfig, 0, 0}, 3));

        int port = Ports.freeTcp();
        String url = "rtsp://" + java.net.InetAddress.getLoopbackAddress().getHostAddress() + ":" + port + "/live";
        RtspSource.Options o = new RtspSource.Options();
        o.ffmpeg = ffmpeg;
        o.url = url;
        o.extraInput = List.of("-rtsp_flags", "listen", "-timeout", "20");
        List<String> said = Collections.synchronizedList(new ArrayList<>());
        o.log = said::add;
        List<Double> closeMs = Collections.synchronizedList(new ArrayList<>());
        Process pub = null;
        sender.start();
        try (RtspSource src = new RtspSource(o, au -> {
            closeMs.add((au.closedNs - au.firstByteNs) / 1e6);
            sender.accessUnit(au);
        }, sender::sourceRestarted)) {
            src.start();
            long until = System.currentTimeMillis() + 20000;
            while (src.pictures() == 0 && System.currentTimeMillis() < until) {
                if (pub == null || !pub.isAlive()) {
                    List<String> cmd = new ArrayList<>(List.of(ffmpeg, "-hide_banner", "-loglevel", "error", "-re", "-stream_loop", "-1"));
                    if (hevc) cmd.addAll(List.of("-f", "hevc", "-framerate", "30"));
                    cmd.addAll(List.of("-i", input.toString(), "-c:v", "copy", "-f", "rtsp", "-rtsp_transport", "tcp", url));
                    pub = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
                }
                de.droiddrone.testing.Waits.until(() -> src.pictures() > 0, 500);
            }
            waitFor(() -> presented.get() >= 90, 20000, "pictures on the PC (" + presented.get() + " so far, " + src.describe()
                    + ", " + sender.state() + ")", said);
            VideoPipeline.Stats st = pipeline.stats();
            double close = closeMs.stream().skip(20).mapToDouble(Double::doubleValue).average().orElse(-1);
            System.out.printf("chain (%s over RTSP): source %s; %d pictures in, %d sent, %d dropped (before the first key frame), "
                            + "PC shown %d, %dx%d %s; delays: picture first byte -> closed avg %.2f ms (the idle wait; this PC's "
                            + "timer), closed -> first packet avg %.2f max %.2f ms, first -> last packet avg %.2f max %.2f ms; "
                            + "key frame every %d ms (%d pictures); key requests %d, damaged %d, lost %d%n",
                    hevc ? "the camera's HEVC" : "H.264 test picture", src.describe(), sender.framesIn(), sender.framesSent(),
                    sender.framesDropped(), presented.get(), started.get()[0], started.get()[1], st.hevc() ? "H.265" : "H.264",
                    close, sender.waitMsAvg(), sender.waitMsMax(), sender.sendMsAvg(), sender.sendMsMax(),
                    sender.keyFrameIntervalMs(), sender.keyFrameIntervalFrames(), sender.keyFrameRequests(), st.damaged(), st.lost());
            assertEquals(hevc, st.hevc());
            assertArrayEquals(hevc ? new int[]{1280, 720} : new int[]{640, 360}, started.get());
            assertEquals(0, src.wrongCuts());
            assertEquals(0, st.damaged());
        } finally {
            if (pub != null) {
                pub.descendants().forEach(ProcessHandle::destroyForcibly);
                pub.destroyForcibly();
            }
            sender.close();
            pipeline.close();
        }
    }
}
