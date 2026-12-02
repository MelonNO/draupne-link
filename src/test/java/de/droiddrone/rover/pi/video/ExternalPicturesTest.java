package de.droiddrone.rover.pi.video;

import de.droiddrone.common.UdpCommon;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static de.droiddrone.testing.Waits.waitFor;
import static org.junit.jupiter.api.Assertions.*;

/** PiVideo for pictures made elsewhere (the virtual rover's drawn camera): the same sender, flag and taps, no ffmpeg. */
class ExternalPicturesTest {
    @Test
    void offeredPicturesGoToThePcAndCountAsTheCamera() throws Exception {
        List<byte[]> out = new CopyOnWriteArrayList<>();
        try (PiVideo v = PiVideo.external(out::add, null)) {
            v.start(); // no ffmpeg to start
            List<AnnexB.AccessUnit> tapped = new CopyOnWriteArrayList<>();
            v.source().addPictureListener(tapped::add);
            assertFalse(v.cameraStreaming());
            v.handle(new byte[]{UdpCommon.StartVideo, 0, 1}, 3);
            AnnexB cut = new AnnexB(null, 1 << 20, v.source()::offer);
            for (int i = 0; i < 6; i++) {
                byte[] p = CameraFlagTest.picture(i == 0);
                cut.feed(p, 0, p.length);
            }
            cut.flush();
            waitFor(() -> out.stream().anyMatch(d -> d[0] == UdpCommon.KeyFrame), 2000, "the key frame sent");
            assertTrue(out.stream().anyMatch(d -> d[0] == UdpCommon.VideoInitialFrame), "its config first");
            assertTrue(v.cameraStreaming());
            assertEquals(6, tapped.size(), "the taps (observer tiles) see them");
            assertEquals(PiVideo.Path.CAMERA, v.path());
        }
    }
}
