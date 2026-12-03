package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import de.droiddrone.rover.RoverWire;

import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JLabel;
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
 * Rover round 9, section A: the ROVER tab as the pilot sees it, drawn offscreen (never shown), each page beside TOOLS's
 * menu (its rows as MainWindow.toolsMenu makes them without Advanced, in MainWindow.styledMenu), to
 * %LOCALAPPDATA%\DraupneRover\round9\r1-rover-*.png. A disarmed rover reporting its driving, camera and parked part (two
 * views), RoverAlpha chosen. (Round 6's pictures of the old submenus went with them.)
 */
@EnabledIfEnvironmentVariable(named = "DRAUPNE_ROUND9_SHOTS", matches = ".+")
class RoverMenuShotsTest extends RoverMenuTest {

    private static void size(JComponent c) {
        c.setSize(c.getPreferredSize());
        lay(c);
    }

    private static void lay(Container c) {
        c.doLayout();
        for (Component k : c.getComponents()) if (k instanceof Container kc) lay(kc);
    }

    /** TOOLS's menu as MainWindow.toolsMenu builds it with Advanced off (its rows copied: the window is not made here). */
    static JPopupMenu tools() throws ReflectiveOperationException {
        java.lang.reflect.Method styled = MainWindow.class.getDeclaredMethod("styledMenu");
        styled.setAccessible(true);
        JPopupMenu menu = (JPopupMenu) styled.invoke(null);
        menu.add(new MenuRows.ChoiceRow("Position from", "The drone's GPS or its device's", new String[]{"DRONE", "DEVICE"}, 0, i -> { }));
        menu.addSeparator();
        menu.add(new MenuRows.SwitchRow("Latency test", "Measures the real video delay", false, on -> { }));
        menu.addSeparator();
        menu.add(new MenuRows.SwitchRow("Advanced", "Shows the settings few pilots need", false, on -> { }));
        menu.addSeparator();
        JLabel about = Theme.label("PC 1.0.0   /   DRONE APP 2.3.0", Theme.headingFont(11f), Theme.MUTED);
        about.setBorder(BorderFactory.createEmptyBorder(6, 14, 8, 14));
        menu.add(about);
        return menu;
    }

    /** The menus side by side, a caption over each. */
    private static BufferedImage draw(List<JPopupMenu> menus, List<String> captions) {
        int gap = 24, top = 26, w = gap, h = 0;
        for (JPopupMenu m : menus) {
            size(m);
            w += m.getWidth() + gap;
            h = Math.max(h, m.getHeight());
        }
        BufferedImage img = new BufferedImage(w, h + top + gap, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new Color(0x101010));
        g.fillRect(0, 0, img.getWidth(), img.getHeight());
        int x = gap;
        for (int i = 0; i < menus.size(); i++) {
            JPopupMenu m = menus.get(i);
            g.setColor(Theme.MUTED);
            g.setFont(Theme.headingFont(11f));
            g.drawString(captions.get(i), x, 18);
            Graphics2D gi = (Graphics2D) g.create(x, top, m.getWidth(), m.getHeight());
            m.printAll(gi);
            gi.dispose();
            x += m.getWidth() + gap;
        }
        g.dispose();
        return img;
    }

    @Test
    void theRoverTabBesideTools() throws Exception {
        SwingUtilities.invokeAndWait(Theme::install); // the app's look before anything is made
        d = rover();
        RoverWire.State s = parked(false, 2);
        s.extras.put(de.droiddrone.rover.RoverBootWire.EXTRA_ID, RoverTabTest.NEVER.encode()); // BOOT: never levelled, the compass off
        d.drive().onRoverState(s);
        chosen = "RoverAlpha";
        menu(null);
        Path out = Path.of(System.getenv("LOCALAPPDATA"), "DraupneRover", "round9");
        Files.createDirectories(out);
        String[] pages = {null, RoverMenu.DRIVING, RoverMenu.KEYS_PAGE, RoverMenu.CAMERA, RoverMenu.HOME, RoverMenu.PARKED, RoverMenu.WARNINGS,
                RoverMenu.BOOT};
        List<BufferedImage> all = new ArrayList<>();
        for (String p : pages) {
            BufferedImage[] img = {null};
            SwingUtilities.invokeAndWait(() -> {
                try {
                    JPopupMenu rover = menu.menu();
                    menu.open(p);
                    assertEquals(p, menu.page());
                    img[0] = draw(List.of(tools(), rover), List.of("TOOLS", "ROVER" + (p == null ? "" : " > " + p)));
                } catch (ReflectiveOperationException e) {
                    throw new AssertionError(e);
                }
            });
            all.add(img[0]);
            ImageIO.write(img[0], "png", out.resolve("r1-rover-" + (p == null ? "sections" : p.toLowerCase()) + ".png").toFile());
        }
        int w = 0, h = 0;
        for (BufferedImage i : all) {
            w = Math.max(w, i.getWidth());
            h += i.getHeight();
        }
        BufferedImage sheet = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = sheet.createGraphics();
        g.setColor(new Color(0x101010));
        g.fillRect(0, 0, w, h);
        int y = 0;
        for (BufferedImage i : all) {
            g.drawImage(i, 0, y, null);
            y += i.getHeight();
        }
        g.dispose();
        ImageIO.write(sheet, "png", out.resolve("r1-rover-all.png").toFile());
    }
}
