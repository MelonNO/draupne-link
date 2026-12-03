package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import javax.imageio.ImageIO;
import javax.swing.JComponent;
import javax.swing.JMenu;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover round 6, section 5: the ROVER menu as the pilot sees it, drawn offscreen (never shown) with each section's
 * submenu open, to round6\shots\i-rover-menu-*.png. A disarmed rover reporting its parked part, RoverAlpha chosen.
 */
@EnabledIfEnvironmentVariable(named = "DRAUPNE_ROUND6_SHOTS", matches = ".+")
class RoverMenuShotsTest extends RoverMenuTest {

    private static void size(JComponent c) {
        c.setSize(c.getPreferredSize());
        lay(c);
    }

    private static void lay(Container c) {
        c.doLayout();
        for (Component k : c.getComponents()) if (k instanceof Container kc) lay(kc);
    }

    /** The menu, the open section beside its row, and one more level beside that one's row. */
    private static BufferedImage draw(JPopupMenu main, JMenu section, JMenu nested) {
        List<JComponent> parts = new ArrayList<>();
        List<int[]> at = new ArrayList<>();
        size(main);
        parts.add(main);
        at.add(new int[]{0, 0});
        int x = main.getWidth(), y = section.getY();
        section.getModel().setArmed(true);
        JPopupMenu sp = section.getPopupMenu();
        size(sp);
        parts.add(sp);
        at.add(new int[]{x, y});
        if (nested != null) {
            nested.getModel().setArmed(true);
            JPopupMenu np = nested.getPopupMenu();
            size(np);
            parts.add(np);
            at.add(new int[]{x + sp.getWidth(), y + nested.getY()});
        }
        int w = 0, h = 0;
        for (int i = 0; i < parts.size(); i++) {
            w = Math.max(w, at.get(i)[0] + parts.get(i).getWidth());
            h = Math.max(h, at.get(i)[1] + parts.get(i).getHeight());
        }
        BufferedImage img = new BufferedImage(w + 8, h + 8, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(0x101010));
        g.fillRect(0, 0, img.getWidth(), img.getHeight());
        for (int i = 0; i < parts.size(); i++) {
            Graphics2D gi = (Graphics2D) g.create(at.get(i)[0], at.get(i)[1], parts.get(i).getWidth(), parts.get(i).getHeight());
            parts.get(i).printAll(gi);
            gi.dispose();
        }
        g.dispose();
        return img;
    }

    private static JMenu sub(JMenu m, String start) {
        for (Component c : m.getMenuComponents()) if (c instanceof JMenu j && j.getText().startsWith(start)) return j;
        return null;
    }

    @Test
    void theRoverMenuWithEachSubmenu() throws Exception {
        SwingUtilities.invokeAndWait(Theme::install); // the app's look before anything is made
        d = rover();
        d.drive().onRoverState(parked(false, 2));
        chosen = "RoverAlpha";
        menu(null);
        Path out = Path.of(System.getenv("LOCALAPPDATA"), "DraupneRover", "round6", "shots");
        Files.createDirectories(out);
        String[][] shots = {{"DRIVING", "Keyboard control: the keys"}, {"DRIVING", "Self-driving speed limit"}, {"CAMERA", "Mast height"},
                {"HOME", null}, {"PARKED", null}, {"WARNINGS", "Yaw red zone from +"}};
        for (String[] s : shots) {
            BufferedImage[] img = {null};
            SwingUtilities.invokeAndWait(() -> {
                JPopupMenu m = menu.menu();
                JMenu section = null;
                for (Component c : m.getComponents()) if (c instanceof JMenu j && j.getText().startsWith(s[0])) section = j;
                assertNotNull(section, s[0]);
                JMenu nested = s[1] == null ? null : sub(section, s[1]);
                if (s[1] != null) assertNotNull(nested, s[1]);
                img[0] = draw(m, section, nested);
            });
            String name = "i-rover-menu-" + s[0].toLowerCase() + (s[1] == null ? "" : "-" + s[1].toLowerCase().replaceAll("[^a-z]+", "-").replaceAll("-$", "")) + ".png";
            ImageIO.write(img[0], "png", out.resolve(name).toFile());
        }
    }
}
