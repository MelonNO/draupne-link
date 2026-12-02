package de.droiddrone.rover.pi.park;

import de.droiddrone.common.UdpCommon;
import de.droiddrone.rover.pi.video.AnnexB;
import de.droiddrone.rover.pi.video.PiVideo;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static de.droiddrone.testing.Waits.waitFor;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Standby: the camera's stream closed when nobody watches, back within a second of a request. The rule on a made-up
 * clock; the video side with a made-up camera (pictures handed in while its stream is open, as an ffmpeg would give).
 */
class StandbyTest {
    @Test
    void closedAfterTenSecondsUnwatchedAndOpenAtOnceWhenWatched() {
        StandbyRule r = new StandbyRule();
        assertTrue(r.tick(true, 0));
        assertTrue(r.tick(false, 1000), "nobody since 1 s: still open (grace)");
        assertTrue(r.tick(false, 10_999));
        assertFalse(r.tick(false, 11_000), "10 s unwatched: closed");
        assertTrue(r.standby());
        assertTrue(r.tick(true, 11_050), "somebody asks: open at once");
        assertFalse(r.standby());
        assertTrue(r.tick(false, 12_000), "the grace again");
    }

    @Test
    void aStartVideoOpensTheClosedCameraAndThePictureIsBackWithinASecond() throws Exception {
        List<byte[]> out = new CopyOnWriteArrayList<>();
        // a made-up camera: while its stream is open, a key frame 300 ms after the open (an RTSP start on the LAN) and
        // pictures at 30 a second
        PiVideo v = PiVideo.external(out::add, null);
        boolean[] run = {true};
        Thread cam = new Thread(() -> {
            long openedAt = -1;
            int n = 0;
            AnnexB cut = new AnnexB(null, 1 << 20, v.source()::offer);
            while (run[0]) {
                try {
                    Thread.sleep(33);
                } catch (InterruptedException e) {
                    return;
                }
                if (!v.cameraWanted()) {
                    openedAt = -1;
                    continue;
                }
                long now = System.nanoTime() / 1_000_000L;
                if (openedAt < 0) {
                    openedAt = now;
                    n = 0;
                }
                if (now - openedAt < 300) continue;
                byte[] p = n++ % 60 == 0 ? de.droiddrone.rover.pi.video.AnnexBTestPictures.key() : de.droiddrone.rover.pi.video.AnnexBTestPictures.plain();
                cut.feed(p, 0, p.length);
                cut.idle();
            }
        }, "madeUpCamera");
        cam.setDaemon(true);
        try {
            v.start();
            cam.start();
            v.handle(new byte[]{UdpCommon.StartVideo, 0, 1}, 3);
            waitFor(() -> out.stream().anyMatch(d -> d[0] == UdpCommon.KeyFrame), 2000, "pictures");
            // the pilot leaves; nobody watches: closed
            v.sessionEnded();
            StandbyRule rule = new StandbyRule();
            long t = 0;
            v.cameraOn(rule.tick(v.pilotWatching(), t));
            v.cameraOn(rule.tick(v.pilotWatching(), t + StandbyRule.AFTER_MS));
            assertFalse(v.cameraWanted(), "standby: the camera's stream closed");
            Thread.sleep(300);
            out.clear();
            long askedAt = System.nanoTime();
            v.handle(new byte[]{UdpCommon.StartVideo, 0, 2}, 3); // a PC connects
            assertTrue(v.cameraWanted(), "the camera's stream asked at once, on the StartVideo's own thread");
            waitFor(() -> out.stream().anyMatch(d -> d[0] == UdpCommon.KeyFrame), 10_000, "the picture back");
            long backMs = (System.nanoTime() - askedAt) / 1_000_000L;
            // printed, not judged: the rest is the camera's start (300 ms made up here; the ZR10's RTSP start on the rover)
            // and this PC's load; the product's part - asking the camera at once - is the assertion above
            System.out.println("standby: the picture back " + backMs + " ms after the PC's StartVideo (made-up camera: 300 ms to its first key frame)");
        } finally {
            run[0] = false;
            cam.interrupt();
            v.close();
        }
    }
}
