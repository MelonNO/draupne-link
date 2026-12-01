package de.droiddrone.pc.sitl;

import de.droiddrone.pc.fleet.LabCameraView;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.InetAddress;
import java.net.Socket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The SITL lab's camera: the camera's angles on a tilted drone, and the picture as the phone's BenchCam asks for it. */
class SitlCameraTest {

    private static void near(double want, double got, String what) {
        assertEquals(want, got, 0.01, what);
    }

    @Test
    void aLevelDroneLooksAsItsCameraIsTiltedUp() {
        double[] c = LabCameraView.tilted(0, 0, 0, 15);
        near(0, c[0], "roll");
        near(15, c[1], "pitch");
        near(0, c[2], "heading");
    }

    @Test
    void headingAndRollPassThroughWithoutTilt() {
        double[] c = LabCameraView.tilted(30, 0, 90, 0);
        near(30, c[0], "roll");
        near(0, c[1], "pitch");
        near(90, c[2], "heading");
        c = LabCameraView.tilted(0, -20, 270, 0);
        near(-20, c[1], "nose down");
        near(270, c[2], "heading west");
    }

    @Test
    void forwardFlightNoseDownIsTakenOffTheUptilt() {
        double[] c = LabCameraView.tilted(0, -25, 45, 15);
        near(-10, c[1], "25 deg nose down with a 15 deg uptilt looks 10 deg down");
        near(45, c[2], "heading kept");
        near(0, c[0], "no roll");
    }

    @Test
    void aBankedTurnRollsTheCameraAndTurnsItsLookALittle() {
        double[] c = LabCameraView.tilted(30, 0, 0, 15);
        assertTrue(c[0] > 25 && c[0] < 31, "rolled with the drone: " + c[0]);
        // tilted up and rolled right: the camera looks a little right of the drone's nose
        assertTrue(c[2] > 0 && c[2] < 10, "a little right: " + c[2]);
    }

    @Test
    void sitlsShakeIsSmoothedAndARealMoveComesThrough() {
        // SITL's hover: +-1.7 deg every sample at 30 a second (as in the lab's log)
        SitlCamera.AttitudeSmoother s = new SitlCamera.AttitudeSmoother(SitlCamera.SMOOTH_S);
        double worst = 0;
        for (int i = 0; i < 90; i++) {
            s.add(i / 30.0, i % 2 == 0 ? 1.7 : -1.7, 0, 0);
            if (i > 30) worst = Math.max(worst, Math.abs(s.now()[0]));
        }
        assertTrue(worst < 0.5, "the shake damped to under 0.5 deg: " + worst);
        // a real roll to 30 deg: most of it within 0.3 s
        for (int i = 90; i < 99; i++) s.add(i / 30.0, 30, 0, 0);
        assertTrue(s.now()[0] > 25, "30 deg roll after 0.3 s: " + s.now()[0]);
    }

    @Test
    void headingIsSmoothedAcrossNorthTheShortWay() {
        SitlCamera.AttitudeSmoother s = new SitlCamera.AttitudeSmoother(SitlCamera.SMOOTH_S);
        s.add(0, 0, 0, 350);
        for (int i = 1; i <= 30; i++) s.add(i / 30.0, 0, 0, 10);
        double h = s.now()[2];
        assertTrue(h > 5 && h < 11, "350 -> 10 through north, not round by south: " + h);
    }

    @Test
    void thePhoneGetsTheWorldAtItsShapeAndRate() throws Exception {
        try (SitlCamera cam = new SitlCamera("t", 0, () -> new SitlCamera.Pose(0, 0, 5, 0, 0, 0))) {
            try (Socket s = new Socket(InetAddress.getLoopbackAddress(), cam.port())) {
                DataOutputStream out = new DataOutputStream(s.getOutputStream());
                out.writeInt(SitlCamera.MAGIC);
                out.writeShort(1920);
                out.writeShort(1080);
                out.writeByte(10);
                out.flush();
                DataInputStream in = new DataInputStream(s.getInputStream());
                long t0 = System.nanoTime();
                BufferedImage first = null;
                for (int i = 0; i < 6; i++) {
                    int len = in.readInt();
                    byte[] b = new byte[len];
                    in.readFully(b);
                    BufferedImage img = ImageIO.read(new ByteArrayInputStream(b));
                    assertNotNull(img, "a JPEG");
                    if (first == null) first = img;
                }
                double s6 = (System.nanoTime() - t0) / 1e9;
                assertEquals(SitlCamera.MAX_W, first.getWidth(), "at most MAX_W wide");
                assertEquals(540, first.getHeight(), "the phone's 16:9 kept");
                assertTrue(s6 > 0.4, "10 a second asked: six pictures took " + s6 + " s");
                // not one colour: the world is drawn (sky and ground differ)
                assertNotEquals(first.getRGB(first.getWidth() / 2, 5), first.getRGB(first.getWidth() / 2, first.getHeight() - 5), "sky and ground");
            }
        }
    }

    /**
     * 2026-11-24, the pilot: "Why are the drones blind when put into overwatch?" - with the pilot's video made on the PC
     * the phone's camera got a grey still; overwatching (its hello's WATCH_FLAG) it gets the drone's view of the world.
     */
    @Test
    void anOverwatchingPhoneGetsTheWorldNotTheGreyStill() throws Exception {
        try (SitlCamera cam = SitlCamera.still("t", 0, () -> new SitlCamera.Pose(0, 0, 5, 0, 0, 0), null)) {
            BufferedImage plain = firstPicture(cam, 10);
            assertEquals(160, plain.getWidth(), "not overwatching: the small grey still");
            assertEquals(plain.getRGB(plain.getWidth() / 2, 5), plain.getRGB(plain.getWidth() / 2, plain.getHeight() - 5), "one colour");
            BufferedImage watching = firstPicture(cam, 10 | SitlCamera.WATCH_FLAG);
            assertEquals(SitlCamera.WATCH_W, watching.getWidth(), "overwatching: the world, small");
            assertEquals(360, watching.getHeight(), "the phone's 16:9 kept");
            assertNotEquals(watching.getRGB(watching.getWidth() / 2, 5), watching.getRGB(watching.getWidth() / 2, watching.getHeight() - 5),
                    "sky and ground drawn");
        }
        try (SitlCamera cam = SitlCamera.still("t", 0)) {
            assertEquals(160, firstPicture(cam, 10 | SitlCamera.WATCH_FLAG).getWidth(), "no pose to draw from: the still, as before");
        }
    }

    private static BufferedImage firstPicture(SitlCamera cam, int fpsByte) throws Exception {
        try (Socket s = new Socket(InetAddress.getLoopbackAddress(), cam.port())) {
            DataOutputStream out = new DataOutputStream(s.getOutputStream());
            out.writeInt(SitlCamera.MAGIC);
            out.writeShort(1920);
            out.writeShort(1080);
            out.writeByte(fpsByte);
            out.flush();
            DataInputStream in = new DataInputStream(s.getInputStream());
            int len = in.readInt();
            byte[] b = new byte[len];
            in.readFully(b);
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(b));
            assertNotNull(img, "a JPEG");
            return img;
        }
    }
}
