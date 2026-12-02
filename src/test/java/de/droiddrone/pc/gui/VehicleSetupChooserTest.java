package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover round 4, SETUP > Set up a new vehicle: the first page asks ROVER or DRONE; DRONE then ARDUPILOT or BETAFLIGHT;
 * each opens its own guide (made-up ones here) and the choice closes; BACK and CANCEL open nothing. Made, never shown;
 * with DRAUPNE_ROUND4_SHOTS set its two pages go to round4\shots\i-setup-*.png.
 */
class VehicleSetupChooserTest {
    private final List<String> opened = new ArrayList<>();

    private VehicleSetupChooser chooser() throws Exception {
        VehicleSetupChooser[] c = {null};
        SwingUtilities.invokeAndWait(() -> c[0] = new VehicleSetupChooser(null, () -> opened.add("rover"), () -> opened.add("ardupilot"),
                () -> opened.add("betaflight")));
        return c[0];
    }

    @Test
    void roverOrDroneThenArduPilotOrBetaflight() throws Exception {
        VehicleSetupChooser c = chooser();
        SwingUtilities.invokeAndWait(() -> {
            assertEquals(VehicleSetupChooser.FIRST, c.page());
            assertFalse(c.press("ARDUPILOT"), "not on the first page");
            assertTrue(c.press("DRONE"));
            assertEquals(VehicleSetupChooser.DRONE, c.page());
            assertTrue(opened.isEmpty());
            assertTrue(c.press("BACK"));
            assertEquals(VehicleSetupChooser.FIRST, c.page());
            assertTrue(c.press("DRONE"));
            assertTrue(c.press("ARDUPILOT"));
            assertFalse(c.isDisplayable(), "closed when the guide opens");
        });
        assertEquals(List.of("ardupilot"), opened);
        VehicleSetupChooser b = chooser();
        SwingUtilities.invokeAndWait(() -> {
            b.press("DRONE");
            b.press("BETAFLIGHT");
        });
        VehicleSetupChooser r = chooser();
        SwingUtilities.invokeAndWait(() -> r.press("ROVER"));
        VehicleSetupChooser x = chooser();
        SwingUtilities.invokeAndWait(() -> x.press("CANCEL"));
        assertEquals(List.of("ardupilot", "betaflight", "rover"), opened);
    }

    @Test
    void pictures() throws Exception {
        VehicleSetupChooser c = chooser();
        BufferedImage[] img = new BufferedImage[2];
        SwingUtilities.invokeAndWait(() -> {
            img[0] = paint(c);
            c.press("DRONE");
            img[1] = paint(c);
            c.dispose();
        });
        assertTrue(img[0].getWidth() > 200);
        String shots = System.getenv("DRAUPNE_ROUND4_SHOTS");
        if (shots != null) {
            Path out = Path.of(System.getenv("LOCALAPPDATA"), "DraupneRover", "round4", "shots");
            Files.createDirectories(out);
            ImageIO.write(img[0], "png", out.resolve("i-setup-vehicle.png").toFile());
            ImageIO.write(img[1], "png", out.resolve("i-setup-drone.png").toFile());
        }
    }

    private static BufferedImage paint(VehicleSetupChooser w) {
        java.awt.Container c = w.getContentPane();
        c.doLayout();
        c.validate();
        BufferedImage img = new BufferedImage(c.getWidth(), c.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        c.printAll(g);
        g.dispose();
        return img;
    }
}
