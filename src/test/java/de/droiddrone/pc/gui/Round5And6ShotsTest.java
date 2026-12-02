package de.droiddrone.pc.gui;

import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Builder L's pictures for the eye, rounds 5 and 6 (build/test-work/round5-shots and round6-shots, copied to
 * round5\shots and round6\shots): the heading strip's number under the strip for a drone too, the camera lights with
 * FOCUS and the zoom, a refused focus, and a rover's STILL copy with its OSD.
 */
class Round5And6ShotsTest {
    private static Path dir(String round) throws Exception {
        Path dir = Path.of(round + "-shots").toAbsolutePath();
        Files.createDirectories(dir);
        return dir;
    }

    private static BufferedImage grey(int w, int h) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(128, 128, 128));
        g.fillRect(0, 0, w, h);
        g.dispose();
        return img;
    }

    /** Round 5 (the pilot): "the compass bearing ... at the bottom of the compass in the same way it is in the rover for the drones". */
    @Test
    void theHeadingStripForADroneAndARover() throws Exception {
        Path dir = dir("round5");
        for (boolean ground : new boolean[]{false, true}) {
            BufferedImage img = grey(1280, 720);
            Graphics2D g = img.createGraphics();
            OsdLayout l = ground ? OsdLayout.forGround(OsdLayout.defaults()) : OsdLayout.defaults();
            new OsdRenderer().paint(g, 0, 0, 1280, 720, new OsdPreview().data(), l, new EnumMap<>(OsdElement.class));
            g.dispose();
            ImageIO.write(img.getSubimage(340, 0, 600, 130), "png", dir.resolve("L-heading-" + (ground ? "rover" : "drone-after") + ".png").toFile());
            if (!ground) ImageIO.write(img, "png", dir.resolve("L-drone-osd-1280.png").toFile());
        }
    }

    /** Round 5: FOCUS and the zoom as "n.n x" (the optical end of the ZR10, then the hybrid end), and a refusal. */
    @Test
    void theCameraLights() throws Exception {
        Path dir = dir("round5");
        Rectangle picture = new Rectangle(0, 0, 1280, 720);
        BufferedImage img = grey(1280, 720);
        Graphics2D g = img.createGraphics();
        assertEquals(java.util.List.of("FOCUS", "10.0 x"), RoverCamUi.paintLights(g, picture, true, null, 100));
        g.dispose();
        ImageIO.write(img.getSubimage(0, 80, 520, 120), "png", dir.resolve("L-lights-focus-10x.png").toFile());
        img = grey(1280, 720);
        g = img.createGraphics();
        RoverCamUi.paintLights(g, picture, false, "FOCUS: NOT SUPPORTED", 300);
        g.dispose();
        ImageIO.write(img.getSubimage(0, 80, 520, 160), "png", dir.resolve("L-lights-30x-focus-refused.png").toFile());
    }

    /** Round 6: a rover's STILL copy with the OSD as its screen shows it (the base OSD for the ground and its own layers). */
    @Test
    void aRoversStillCopyWithItsOsd() throws Exception {
        Path dir = dir("round6");
        VideoView view = new VideoView();
        view.setSize(1280, 720);
        OsdPreview preview = new OsdPreview();
        view.setOsdSource(preview::data);
        RoverWire.State s = new RoverWire.State();
        s.flags = RoverWire.FLAG_FC_LINK | RoverWire.FLAG_GIMBAL;
        s.gimbalYawCd = 3500;
        s.gimbalPitchCd = -800;
        s.zoomX10 = 100;
        view.setRover(() -> true, () -> s);
        BufferedImage screen = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_ARGB);
        Graphics2D sg = screen.createGraphics();
        view.paintComponent(sg);
        sg.dispose();
        BufferedImage layers = view.roverOverlayNow();
        assertNotNull(layers);
        // the still: the stream's own size (1280 x 720 here), the base OSD as the copy draws it, the rover's layers over it
        BufferedImage still = grey(1280, 720);
        Graphics2D g = still.createGraphics();
        new OsdRenderer().paint(g, 0, 0, 1280, 720, preview.data(), view.shownLayout(), new EnumMap<>(OsdElement.class));
        OsdFrame.drawRoverLayers(g, layers, 0, 0, 1280, 720);
        g.dispose();
        ImageIO.write(still, "png", dir.resolve("L-still-rover-osd.png").toFile());
        ImageIO.write(screen, "png", dir.resolve("L-still-rover-screen.png").toFile());
    }
}
