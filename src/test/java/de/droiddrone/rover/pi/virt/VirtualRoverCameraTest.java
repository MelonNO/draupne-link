package de.droiddrone.rover.pi.virt;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.testing.Waits;

import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The made-up camera: its picture turns with the gimbal and moves with the rover, and reaches the PC's link as H.264. */
class VirtualRoverCameraTest {
    private VirtualRover rover;
    private ControlLink pc;

    @AfterEach
    void down() {
        if (pc != null) pc.close();
        if (rover != null) rover.close();
    }

    static int[] picture(double n, double e, double yaw, double pitch, double zoom) {
        int w = 160, h = 90;
        int[] px = new int[w * h];
        VirtualRoverCamera.render(px, w, h, n, e, VirtualRoverCamera.MAST_M, yaw, pitch, VirtualRoverCamera.hfov(zoom));
        return px;
    }

    static int differing(int[] a, int[] b) {
        int d = 0;
        for (int i = 0; i < a.length; i++) if (a[i] != b[i]) d++;
        return d;
    }

    @Test
    void theViewTurnsWithTheGimbalTiltsMovesAndZooms() {
        int[] ahead = picture(0, 0, 0, 0, 1);
        assertEquals(0, differing(ahead, picture(0, 0, 0, 0, 1)), "the same place, the same picture");
        assertTrue(differing(ahead, picture(0, 0, 60, 0, 1)) > ahead.length / 4, "turned 60 degrees");
        assertTrue(differing(ahead, picture(0, 0, 0, -30, 1)) > ahead.length / 4, "tilted down");
        assertTrue(differing(ahead, picture(4, 0, 0, 0, 1)) > ahead.length / 10, "4 m on");
        assertTrue(differing(ahead, picture(0, 0, 0, 0, 5)) > ahead.length / 10, "zoomed");
        // the top row is sky, the bottom row ground, looking level
        assertNotEquals(ahead[0], ahead[ahead.length - 1]);
    }

    @Test
    void thePicturesReachThePcsLinkThroughThePisVideoSender() throws Exception {
        PcConfig config = PcConfig.defaults();
        VirtualRover.Options o = new VirtualRover.Options();
        o.key = config.getKey();
        o.name = "RoverYankee";
        o.camera = true;
        o.cameraWidth = 320;
        o.cameraHeight = 180;
        rover = VirtualRover.start(o);
        pc = new ControlLink(config, rover.address(), rover.port(), 0);
        AtomicInteger configs = new AtomicInteger(), keyFragments = new AtomicInteger(), fragments = new AtomicInteger();
        int[] size = new int[2];
        pc.setVideoListener(new ControlLink.VideoListener() {
            @Override
            public void onVideoConfig(int width, int height, boolean hevc, boolean front, byte[] codecConfig) {
                size[0] = width;
                size[1] = height;
                configs.incrementAndGet();
            }

            @Override
            public void onVideoFragment(boolean keyFrame, short frameNum, int offset, int frameSize, byte[] buf, int off, int len) {
                fragments.incrementAndGet();
                if (keyFrame) keyFragments.incrementAndGet();
            }
        }, false);
        pc.start();
        Waits.waitFor(() -> configs.get() > 0 && keyFragments.get() > 0 && fragments.get() > 30, 20_000, "the config, a key frame, pictures");
        assertEquals(320, size[0]);
        assertEquals(180, size[1]);
        assertNull(rover.camera().failed());
        assertTrue(rover.camera().sender().framesSent() > 5);
        assertTrue(rover.state().has(RoverWire.FLAG_CAMERA), "pictures came lately");
        System.out.println("virtual camera 320x180: " + String.format("%.1f", rover.camera().workMsAvg()) + " ms a picture (draw + encode)");
    }
}
