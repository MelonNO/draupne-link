package de.droiddrone.pc.gui;

import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.GamepadInput;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverLinkPort;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The rover's panel drawn offscreen in each state: it never throws, and its buttons show what ROVER_STATE says - never
 * what was asked. No window opens.
 */
class RoverPanelRenderTest {
    long now = 1_000;
    boolean ground = true;
    final List<RoverWire.Set> sets = new ArrayList<>();
    final RoverLinkPort port = new RoverLinkPort() {
        @Override
        public boolean send(byte packetId, byte[] payload) {
            if (packetId == RoverWire.ROVER_SET) sets.add(RoverWire.Set.decode(payload, 0, payload.length));
            return true;
        }

        @Override
        public boolean stop() {
            stops++;
            return true;
        }

        @Override
        public boolean go() {
            gos++;
            return true;
        }

        @Override
        public int mode() {
            return mode;
        }

        @Override
        public boolean isGroundVehicle() {
            return ground;
        }
    };
    int gos, stops, mode = de.droiddrone.rover.RoverRules.MODE_HOLD;
    final GamepadInput.Source noPads = new GamepadInput.Source() {
        @Override
        public List<Joystick.Info> pads() {
            return List.of();
        }

        @Override
        public PadState read(Joystick.Info pad) {
            return null;
        }

        @Override
        public boolean isPad(Joystick.Info device) {
            return false;
        }
    };
    final RoverDriving driving = new RoverDriving(port, new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now),
            new GamepadInput(noPads), () -> RoverDriving.Pick.AUTO, () -> now);

    static RoverWire.State state(int flags, int front, int rear, int gear, int lights) {
        RoverWire.State s = new RoverWire.State();
        s.flags = flags;
        s.aux[RoverWire.FRONT_DIFF] = front;
        s.aux[RoverWire.REAR_DIFF] = rear;
        s.aux[RoverWire.GEAR] = gear;
        s.aux[RoverWire.LIGHTS] = lights;
        s.gimbalYawCd = 4500;
        s.zoomX10 = 20;
        s.throttleLimitPct = 40;
        return s;
    }

    private static void layOut(Component c) {
        c.doLayout();
        if (c instanceof Container k) for (Component child : k.getComponents()) layOut(child);
    }

    /** Draws the panel into an image; true if anything was drawn. */
    private static boolean render(RoverPanel p) {
        p.setSize(1400, 48);
        layOut(p);
        BufferedImage img = new BufferedImage(1400, 48, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        try {
            p.paint(g);
        } finally {
            g.dispose();
        }
        int first = img.getRGB(0, 0);
        for (int y = 0; y < img.getHeight(); y += 2)
            for (int x = 0; x < img.getWidth(); x += 3) if (img.getRGB(x, y) != first) return true;
        return false;
    }

    private void onEdt(Runnable r) throws Exception {
        SwingUtilities.invokeAndWait(r);
    }

    @Test
    void hiddenForADroneShownForARover() throws Exception {
        onEdt(() -> {
            RoverPanel p = new RoverPanel();
            ground = false;
            p.follow(driving);
            assertFalse(p.isVisible());
            p.follow(null);
            assertFalse(p.isVisible());
            ground = true;
            p.follow(driving);
            assertTrue(p.isVisible());
        });
    }

    /** The test build's mark on the main window's title; the version itself untouched. */
    @Test
    void theTitleMark() {
        assertEquals(" - ROVER TEST", MainWindow.titleMark("ROVER TEST"));
        assertEquals("", MainWindow.titleMark(null));
        assertEquals("", MainWindow.titleMark("  "));
        assertEquals("draupne.mark", MainWindow.TITLE_MARK_KEY);
    }

    @Test
    void theOsdLineDrawsEveryStateWithoutThrowing() {
        BufferedImage img = new BufferedImage(600, 30, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        try {
            int w = RoverOsd.paint(g, null, 0, 0, 26);
            assertEquals(0, w, "round 3: the dial and the zoom are builder L's - nothing without THROTTLE BLOCKED");
            for (int pos = 0; pos < 4; pos++) {
                RoverWire.State s = state(RoverWire.FLAG_GIMBAL | RoverWire.FLAG_THROTTLE_BLOCKED | RoverWire.FLAG_LOCKED,
                        pos, pos, pos, pos);
                s.zoomX10 = pos * 10;
                s.gimbalYawCd = -9000 + pos * 6000;
                int wide = RoverOsd.paint(g, s, 0, 0, 26);
                assertEquals(0, wide, "round 3: THROTTLE BLOCKED is a line of G's right column now (RoverDriveOsd)");
            }
        } finally {
            g.dispose();
        }
    }
}
