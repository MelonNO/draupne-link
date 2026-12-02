package de.droiddrone.pc.gui;

import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 6, the pilot: "Make the recording button and photo button the same for rover as it is on drones." A rover uses
 * the app's own STILL and "Record video"; their copies with the OSD show a rover's OSD as the screen shows it (its own
 * elements over the base OSD, the base OSD without the flying elements) - before, they drew a drone's OSD over a rover's
 * picture. A drone's copies are as before.
 */
class RoverStillAndRecordingTest {
    private static RoverWire.State rover() {
        RoverWire.State s = new RoverWire.State();
        s.flags = RoverWire.FLAG_FC_LINK | RoverWire.FLAG_GIMBAL;
        s.gimbalYawCd = 3000;
        s.gimbalPitchCd = -1000;
        return s;
    }

    private static VideoView painted(boolean ground) {
        VideoView view = new VideoView();
        view.setSize(1280, 720);
        OsdPreview preview = new OsdPreview();
        view.setOsdSource(preview::data);
        view.setRover(() -> ground, RoverStillAndRecordingTest::rover);
        BufferedImage screen = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = screen.createGraphics();
        view.paintComponent(g);
        g.dispose();
        return view;
    }

    private static int lit(BufferedImage img) {
        int n = 0;
        for (int y = 0; y < img.getHeight(); y++)
            for (int x = 0; x < img.getWidth(); x++) if ((img.getRGB(x, y) >>> 24) != 0) n++;
        return n;
    }

    @Test
    void aRoversViewHandsItsOwnOsdLayersAndItsGroundLayoutToTheCopies() {
        VideoView rover = painted(true);
        BufferedImage layers = rover.roverOverlayNow();
        assertNotNull(layers, "a rover: its layers for the copy with the OSD");
        assertEquals(1280, layers.getWidth());
        assertTrue(lit(layers) > 2000, "the rover's elements are in it: " + lit(layers));
        assertTrue(rover.shownLayout().ground(), "the base OSD as the screen draws it for a rover");
        assertTrue(StillSaver.Source.of(rover, () -> null, () -> null).osdLayout().ground(), "the still's");
        assertTrue(OsdRecorder.Source.of(rover).osdLayout().ground(), "the recording's");

        VideoView drone = painted(false);
        assertNull(drone.roverOverlayNow(), "a drone: nothing more");
        assertNull(drone.roverOverlay());
        assertSame(drone.getOsdLayout(), StillSaver.Source.of(drone, () -> null, () -> null).osdLayout(), "a drone's copies as before");
        assertSame(drone.getOsdLayout(), OsdRecorder.Source.of(drone).osdLayout());
    }

    @Test
    void theRecordingKeepsARecentCopyOfTheLayersWhileItRecords() {
        VideoView view = painted(true);
        assertNull(view.roverOverlay(), "nothing kept while nothing records");
        view.setOsdRecording(true);
        BufferedImage screen = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = screen.createGraphics();
        view.paintComponent(g);
        g.dispose();
        BufferedImage kept = view.roverOverlay();
        assertNotNull(kept);
        assertTrue(lit(kept) > 2000);
        assertSame(kept, OsdRecorder.Source.of(view).roverOverlay(), "the recording's frames take it");
    }

    /** The copy's canvas: the layers scaled onto the picture's place, as the screen has them. */
    @Test
    void theCopyDrawsTheLayersOverThePicturesPlace() {
        BufferedImage canvas = new BufferedImage(640, 360, BufferedImage.TYPE_INT_RGB);
        BufferedImage layers = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_ARGB);
        Graphics2D l = layers.createGraphics();
        l.setColor(Color.GREEN);
        l.fillRect(0, 0, 128, 72); // the upper-left tenth
        l.dispose();
        Graphics2D g = canvas.createGraphics();
        OsdFrame.drawRoverLayers(g, layers, 0, 0, 640, 360);
        g.dispose();
        assertEquals(0x00ff00, canvas.getRGB(10, 10) & 0xffffff);
        assertEquals(0, canvas.getRGB(100, 100) & 0xffffff, "scaled: the tenth of 640 x 360");
        OsdFrame.drawRoverLayers(canvas.createGraphics(), null, 0, 0, 640, 360); // a drone: nothing, no error
    }

    @Test
    void theStillsOsdFileHasTheRoversLayers(@TempDir Path dir) throws Exception {
        BufferedImage layers = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_ARGB);
        Graphics2D l = layers.createGraphics();
        l.setColor(Color.GREEN);
        l.fillRect(1152, 648, 128, 72); // the lower-right tenth
        l.dispose();
        Semaphore said = new Semaphore(0);
        StillSaver.Source source = new StillSaver.Source() {
            public boolean ask(Consumer<StillSaver.Shot> to) {
                to.accept(new StillSaver.Shot() {
                    public int width() { return 320; }
                    public int height() { return 180; }
                    public void pixels(int[] dst) { java.util.Arrays.fill(dst, 0x404040); }
                    public void close() {}
                });
                return true;
            }
            public OsdRenderer.Data osdData() { return new OsdPreview().data(); }
            public OsdLayout osdLayout() { return OsdLayout.forGround(OsdLayout.defaults()); }
            public boolean flipX() { return false; }
            public boolean flipY() { return false; }
            public double displayMs() { return 5; }
            public BufferedImage roverOverlay() { return layers; }
        };
        StillSaver.Lines lines = (text, bad, ms) -> said.release();
        new StillSaver(source, () -> dir, lines, line -> {}, Runnable::run).save();
        assertTrue(said.tryAcquire(120, TimeUnit.SECONDS));
        List<Path> files;
        try (Stream<Path> s = Files.list(dir)) {
            files = s.sorted().toList();
        }
        assertEquals(2, files.size(), files.toString());
        Path osd = files.stream().filter(p -> p.toString().endsWith("-osd.png")).findFirst().orElseThrow();
        BufferedImage img = ImageIO.read(osd.toFile());
        assertEquals(0x00ff00, img.getRGB(315, 175) & 0xffffff, "the rover's layers in the copy with the OSD");
        BufferedImage raw = ImageIO.read(files.stream().filter(p -> !p.toString().endsWith("-osd.png")).findFirst().orElseThrow().toFile());
        assertEquals(0x404040, raw.getRGB(315, 175) & 0xffffff, "the picture alone stays the picture alone");
    }
}
