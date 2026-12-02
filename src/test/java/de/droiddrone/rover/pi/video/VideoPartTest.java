package de.droiddrone.rover.pi.video;

import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static de.droiddrone.testing.Waits.waitFor;
import static org.junit.jupiter.api.Assertions.*;

/** The video extra in ROVER_STATE and the camera flag from the video part, with a made-up ffmpeg. */
class VideoPartTest {
    @Test
    void theExtraSaysThePathAndTheCamerasAgeAndTheFlagFollowsThePictures() throws Exception {
        List<CameraFlagTest.FakeFfmpeg> runs = new CopyOnWriteArrayList<>();
        RtspSource.Options o = CameraFlagTest.options();
        o.stallMs = 6000;
        try (PiVideo v = new PiVideo(o, p -> {}, cmd -> {
            CameraFlagTest.FakeFfmpeg f = new CameraFlagTest.FakeFfmpeg();
            runs.add(f);
            return f;
        })) {
            VideoPart part = new VideoPart(v, null);
            RoverWire.State s = new RoverWire.State();
            s.flags = RoverWire.FLAG_CAMERA; // the gimbal's part said so
            part.fill(s, 0);
            assertFalse(s.has(RoverWire.FLAG_CAMERA), "no picture: no camera");
            RoverParkWire.Video x = RoverParkWire.Video.decode(s.extra(RoverParkWire.EXTRA_VIDEO));
            assertNotNull(x);
            assertEquals(RoverParkWire.Video.PATH_CAMERA, x.path());
            assertEquals(RoverParkWire.Video.AGE_NONE, x.cameraAgeMs());
            v.start();
            waitFor(() -> runs.size() == 1, 3000, "ffmpeg started");
            for (int i = 0; i < 5; i++) {
                runs.get(0).write(CameraFlagTest.picture(i == 0));
                Thread.sleep(33);
            }
            waitFor(() -> v.cameraStreaming(), 2000, "pictures");
            RoverWire.State t = new RoverWire.State();
            part.fill(t, 0);
            assertTrue(t.has(RoverWire.FLAG_CAMERA));
            RoverParkWire.Video y = RoverParkWire.Video.decode(t.extra(RoverParkWire.EXTRA_VIDEO));
            assertTrue(y.cameraAgeMs() < 1000, "fresh: " + y.cameraAgeMs());
            assertEquals(0, y.smallWidth(), "no small stream asked");
        }
    }
}
