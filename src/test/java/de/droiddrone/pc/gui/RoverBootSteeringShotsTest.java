package de.droiddrone.pc.gui;

import de.droiddrone.rover.RoverBootWire;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import javax.imageio.ImageIO;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 11: ROVER > BOOT with its new row STEERING REVERSED as the pilot sees it, drawn offscreen (never shown), in the
 * app's look - the rover's Pixhawk saying normal, the row asking, the Pixhawk saying reversed after the switch, the rover
 * armed (greyed), and the sections page - to %LOCALAPPDATA%\DraupneRover\round11\shots\sr-boot-*.png.
 */
@EnabledIfEnvironmentVariable(named = "DRAUPNE_ROUND11_SHOTS", matches = ".+")
class RoverBootSteeringShotsTest {
    final RoverTabTest t = new RoverTabTest();

    @AfterEach
    void stop() {
        t.stop();
    }

    /** The menu at its own size with a caption over it. */
    static BufferedImage draw(JPopupMenu m, String caption) {
        RoverTabTest.laidOut(m);
        int gap = 24, top = 26;
        BufferedImage img = new BufferedImage(m.getWidth() + 2 * gap, m.getHeight() + top + gap, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(0x101010));
        g.fillRect(0, 0, img.getWidth(), img.getHeight());
        g.setColor(Theme.MUTED);
        g.setFont(Theme.headingFont(11f));
        g.drawString(caption, gap, 18);
        Graphics2D gi = (Graphics2D) g.create(gap, top, m.getWidth(), m.getHeight());
        m.printAll(gi);
        gi.dispose();
        g.dispose();
        return img;
    }

    static RoverBootWire.Boot boot(int count, int result, int steering) {
        return new RoverBootWire.Boot(count, 0, 0, 0, RoverBootWire.GPS_FIX, 0, "", result, steering, 1);
    }

    @Test
    void theBootPageWithSteeringReversed() throws Exception {
        SwingUtilities.invokeAndWait(Theme::install); // the app's look before anything is made
        t.d = t.rover();
        t.d.drive().onRoverState(RoverTabTest.withBoot(false, boot(0, 0, RoverBootWire.STEERING_NORMAL)));
        t.menu(null);
        Path out = Path.of(System.getenv("LOCALAPPDATA"), "DraupneRover", "round11", "shots");
        Files.createDirectories(out);
        List<BufferedImage> all = new ArrayList<>();
        String[][] shots = {{"sections", "ROVER"}, {"normal", "ROVER > BOOT: the Pixhawk says normal"},
                {"asking", "switched: asking the rover"}, {"reversed", "the Pixhawk says reversed"}, {"armed", "armed: greyed"}};
        for (String[] shot : shots) {
            switch (shot[0]) {
                case "reversed" -> t.d.drive().onRoverState(RoverTabTest.withBoot(false, boot(1, RoverBootWire.RESULT_DONE, RoverBootWire.STEERING_REVERSED)));
                case "armed" -> t.d.drive().onRoverState(RoverTabTest.withBoot(true, boot(1, RoverBootWire.RESULT_DONE, RoverBootWire.STEERING_REVERSED)));
                default -> { }
            }
            BufferedImage[] img = {null};
            SwingUtilities.invokeAndWait(() -> {
                JPopupMenu m = t.menu.menu();
                if (!shot[0].equals("sections")) t.menu.open(RoverMenu.BOOT);
                if (shot[0].equals("asking")) RoverTabTest.click(m, "STEERING REVERSED");
                t.menu.followNow();
                img[0] = draw(m, shot[1]);
            });
            if (shot[0].equals("asking")) t.poll(4); // the request in flight gives up (no rover here): the next shot is the rover's word
            all.add(img[0]);
            ImageIO.write(img[0], "png", out.resolve("sr-boot-" + shot[0] + ".png").toFile());
        }
        int w = 0, h = 0;
        for (BufferedImage i : all) {
            w += i.getWidth();
            h = Math.max(h, i.getHeight());
        }
        BufferedImage sheet = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = sheet.createGraphics();
        g.setColor(new Color(0x101010));
        g.fillRect(0, 0, w, h);
        int x = 0;
        for (BufferedImage i : all) {
            g.drawImage(i, x, 0, null);
            x += i.getWidth();
        }
        g.dispose();
        ImageIO.write(sheet, "png", out.resolve("sr-boot-all.png").toFile());
        assertTrue(Files.size(out.resolve("sr-boot-all.png")) > 1000);
    }
}
