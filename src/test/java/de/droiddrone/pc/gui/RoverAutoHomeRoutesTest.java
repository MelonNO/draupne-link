package de.droiddrone.pc.gui;

import de.droiddrone.common.FcCommand;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover round 5, HOME ROUTES: one box for the three ways home with the speed and the diffs for the drive; its GO sets
 * the diffs first and stays open saying what it waits for, then starts HOME at the speed asked and closes; the rover
 * made up; made, never shown. With DRAUPNE_ROUND5_SHOTS set its pictures go to round5\shots\i-home-routes-*.png.
 */
class RoverAutoHomeRoutesTest {
    @Test
    void theDiffsFirstTheBoxSaysWhatItWaitsForThenHome() throws Exception {
        RoverAutoGoHereTest.Port port = new RoverAutoGoHereTest.Port(); // both diffs OPEN, armed, 4.5 km/h limit
        RoverAutoUi[] u = {null};
        BufferedImage[] img = new BufferedImage[3];
        SwingUtilities.invokeAndWait(() -> {
            u[0] = new RoverAutoUi(null, port);
            u[0].showBoxes = false;
            u[0].openHome();
        });
        RoverAutoUi ui = u[0];
        SwingUtilities.invokeAndWait(() -> {
            RoverAutoBox box = ui.box();
            assertNotNull(box);
            assertTrue(box.getTitle().startsWith("HOME ROUTES"), box.getTitle());
            img[0] = paint(box);
            // the box's own controls: 3 km/h, front LOCKED, rear OPEN
            for (java.awt.Component c : RoverAutoGoHereTestAccess.all(box.getContentPane())) {
                if (c instanceof javax.swing.JSpinner sp && "homeSpeed".equals(sp.getName())) sp.setValue(3.0);
                if (c instanceof javax.swing.JRadioButton rb && "FRONT DIFF LOCKED".equals(rb.getName())) rb.doClick();
            }
            box.refresh();
            assertTrue(box.texts().contains("up to 3 km/h"), "slower than the limit, not called the limit: " + box.texts());
            box.clickGo();
            assertEquals(1, port.sets.size(), "the front diff asked first");
            assertArrayEquals(new int[]{RoverWire.FRONT_DIFF, 1}, port.sets.get(0));
            assertTrue(port.sent.isEmpty(), "no HOME yet");
            assertSame(box, ui.box(), "the box stays open");
            assertTrue(box.texts().contains("Waiting for: front diff LOCKED"), box.texts().toString());
            assertFalse(box.goEnabled());
            img[1] = paint(box);
            ui.tick();
            assertTrue(port.sent.isEmpty());
            port.state = RoverAutoGoHereTest.Port.ready();
            port.state.aux[RoverWire.FRONT_DIFF] = RoverWire.POS_ON; // the rover says: locked
            ui.tick();
            assertEquals(1, port.sent.size(), "then HOME");
            assertEquals(RoverRules.MODE_RTL, FcCommand.read(port.sent.get(0), port.sent.get(0).length).mode);
            box.refresh();
            assertNull(ui.box(), "started: the box closed");
        });
        // a refusal from the rover, said in the box, GO again
        RoverAutoGoHereTest.Port p2 = new RoverAutoGoHereTest.Port();
        p2.fix = new de.droiddrone.pc.rover.auto.AutoPort.Fix(59.9, 10.7, true, 6, 0, 0); // moving
        SwingUtilities.invokeAndWait(() -> {
            RoverAutoUi v = new RoverAutoUi(null, p2);
            v.showBoxes = false;
            v.openHome();
            for (java.awt.Component c : RoverAutoGoHereTestAccess.all(v.box().getContentPane())) {
                if (c instanceof javax.swing.JRadioButton rb && "REAR DIFF LOCKED".equals(rb.getName())) rb.doClick();
            }
            v.box().clickGo();
            assertTrue(v.box().texts().contains("The diffs change only while the rover stands: stop it first"), v.box().texts().toString());
            assertTrue(p2.sets.isEmpty() && p2.sent.isEmpty());
            img[2] = paint(v.box());
            v.box().close();
        });
        String shots = System.getenv("DRAUPNE_ROUND5_SHOTS");
        if (shots != null) {
            Path out = Path.of(System.getenv("LOCALAPPDATA"), "DraupneRover", "round5", "shots");
            Files.createDirectories(out);
            ImageIO.write(img[0], "png", out.resolve("i-home-routes.png").toFile());
            ImageIO.write(img[1], "png", out.resolve("i-home-routes-waiting.png").toFile());
            ImageIO.write(img[2], "png", out.resolve("i-home-routes-refused.png").toFile());
        }
    }

    private static BufferedImage paint(RoverAutoBox w) {
        w.pack();
        java.awt.Container c = w.getContentPane();
        c.doLayout();
        BufferedImage img = new BufferedImage(c.getWidth(), c.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        c.printAll(g);
        g.dispose();
        return img;
    }
}
