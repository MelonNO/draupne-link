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

    @Test
    void noStateYetShowsUnknownEverywhere() throws Exception {
        onEdt(() -> {
            RoverPanel p = new RoverPanel();
            p.follow(driving);
            for (int i = 0; i < RoverWire.AUX_COUNT; i++) assertEquals("?", p.auxWord(i));
            assertFalse(p.lockOffered(), "nothing to lock or unlock without the rover's word");
            assertEquals("NO STATE", p.stateText());
            assertTrue(p.noPadShown());
            assertFalse(p.goEnabled());
            assertEquals(40, p.limitShown(), "starts at 40 %");
            assertTrue(render(p));
        });
    }

    @Test
    void theButtonsShowWhatTheRoverSays() throws Exception {
        onEdt(() -> {
            RoverPanel p = new RoverPanel();
            driving.drive().onRoverState(state(RoverWire.FLAG_GIMBAL, RoverWire.POS_ON, RoverWire.POS_OFF,
                    RoverWire.POS_BETWEEN, RoverWire.POS_UNKNOWN));
            p.follow(driving);
            assertEquals("LOCKED", p.auxWord(RoverWire.FRONT_DIFF));
            assertEquals("OPEN", p.auxWord(RoverWire.REAR_DIFF));
            assertEquals("BETWEEN", p.auxWord(RoverWire.GEAR));
            assertEquals("?", p.auxWord(RoverWire.LIGHTS));
            assertTrue(p.auxEnabled(RoverWire.LIGHTS), "unknown lights still pressable: a press asks for ON");
            assertTrue(render(p));
            RoverWire.State high = state(0, RoverWire.POS_OFF, RoverWire.POS_ON, RoverWire.POS_ON, RoverWire.POS_ON);
            driving.drive().onRoverState(high);
            p.follow(driving);
            assertEquals("OPEN", p.auxWord(RoverWire.FRONT_DIFF));
            assertEquals("HIGH", p.auxWord(RoverWire.GEAR));
            assertEquals("ON", p.auxWord(RoverWire.LIGHTS));
            assertTrue(render(p));
        });
    }

    @Test
    void aPressShowsAskingButNeverTheAskedPosition() throws Exception {
        onEdt(() -> {
            RoverPanel p = new RoverPanel();
            driving.drive().onRoverState(state(0, RoverWire.POS_OFF, RoverWire.POS_OFF, RoverWire.POS_OFF, RoverWire.POS_OFF));
            p.follow(driving);
            assertTrue(driving.drive().toggle(RoverWire.FRONT_DIFF));
            p.follow(driving);
            assertEquals("OPEN", p.auxWord(RoverWire.FRONT_DIFF), "still what the rover says");
            assertTrue(p.auxAsking(RoverWire.FRONT_DIFF));
            assertTrue(render(p));
            RoverWire.State refused = state(0, RoverWire.POS_OFF, RoverWire.POS_OFF, RoverWire.POS_OFF, RoverWire.POS_OFF);
            refused.lastSetSeq = sets.get(sets.size() - 1).seq;
            refused.lastSetResult = RoverWire.RESULT_REFUSED_SPEED;
            driving.drive().onRoverState(refused);
            p.follow(driving);
            assertFalse(p.auxAsking(RoverWire.FRONT_DIFF));
            assertEquals("Front diff: Too fast", p.statusText());
            assertTrue(render(p));
        });
    }

    @Test
    void lockedAndArmedStates() throws Exception {
        onEdt(() -> {
            RoverPanel p = new RoverPanel();
            driving.drive().onRoverState(state(RoverWire.FLAG_LOCKED, RoverWire.POS_OFF, RoverWire.POS_OFF,
                    RoverWire.POS_OFF, RoverWire.POS_OFF));
            p.follow(driving);
            assertTrue(p.lockedShown());
            assertTrue(p.lockOffered());
            assertEquals("UNLOCK", p.lockText());
            assertTrue(render(p));
            driving.drive().onRoverState(state(RoverWire.FLAG_ARMED | RoverWire.FLAG_THROTTLE_BLOCKED,
                    RoverWire.POS_BETWEEN, RoverWire.POS_OFF, RoverWire.POS_OFF, RoverWire.POS_ON));
            p.follow(driving);
            assertFalse(p.lockedShown());
            assertFalse(p.lockOffered(), "LOCK / UNLOCK only while disarmed");
            assertTrue(render(p));
            driving.drive().onRoverState(state(0, RoverWire.POS_OFF, RoverWire.POS_OFF, RoverWire.POS_OFF, RoverWire.POS_OFF));
            p.follow(driving);
            assertTrue(p.lockOffered());
            assertEquals("LOCK", p.lockText());
        });
    }

    @Test
    void theRoversOwnLimitIsShown() throws Exception {
        onEdt(() -> {
            RoverPanel p = new RoverPanel();
            RoverWire.State s = state(RoverWire.FLAG_ARMED, RoverWire.POS_OFF, RoverWire.POS_OFF, RoverWire.POS_OFF,
                    RoverWire.POS_OFF);
            s.throttleLimitPct = 65;
            driving.drive().onRoverState(s);
            p.follow(driving);
            assertEquals(65, p.limitShown());
        });
    }

    @Test
    void theRoversStateInAFewWords() throws Exception {
        onEdt(() -> {
            RoverPanel p = new RoverPanel();
            int off = RoverWire.POS_OFF;
            driving.drive().onRoverState(state(RoverWire.FLAG_LOCKED, off, off, off, off));
            p.follow(driving);
            assertEquals("LOCKED", p.stateText());
            assertTrue(render(p));
            driving.drive().onRoverState(state(0, off, off, off, off));
            p.follow(driving);
            assertEquals("DISARMED", p.stateText());
            assertTrue(render(p));
            driving.drive().onRoverState(state(RoverWire.FLAG_ARMED, off, off, off, off));
            p.follow(driving);
            assertEquals("ARMED - HOLD", p.stateText());
            assertTrue(render(p));
            mode = de.droiddrone.rover.RoverRules.MODE_MANUAL;
            p.follow(driving);
            assertEquals("ARMED - MANUAL", p.stateText());
            assertTrue(render(p));
            mode = -1;
            p.follow(driving);
            assertEquals("ARMED", p.stateText(), "mode not known");
        });
    }

    @Test
    void goIsOfferedOnlyArmedStoppedAndAtRest() throws Exception {
        onEdt(() -> {
            RoverPanel p = new RoverPanel();
            int off = RoverWire.POS_OFF;
            short[] rest = new short[8];
            java.util.Arrays.fill(rest, (short) 1500);
            driving.drive().radioSticks(rest);
            driving.drive().onRoverState(state(0, off, off, off, off));
            p.follow(driving);
            assertFalse(p.goEnabled(), "disarmed");
            driving.drive().onRoverState(state(RoverWire.FLAG_ARMED, off, off, off, off));
            p.follow(driving);
            assertTrue(p.goEnabled(), "armed in HOLD, sticks at rest");
            short[] forward = rest.clone();
            forward[3] = 1800;
            driving.drive().radioSticks(forward);
            p.follow(driving);
            assertFalse(p.goEnabled(), "a stick not at rest");
            driving.drive().radioSticks(rest);
            mode = de.droiddrone.rover.RoverRules.MODE_MANUAL;
            p.follow(driving);
            assertFalse(p.goEnabled(), "already driving");
            mode = de.droiddrone.rover.RoverRules.MODE_HOLD;
            p.follow(driving);
            p.pressGo();
            assertEquals(1, gos);
            assertTrue(render(p));
        });
    }

    @Test
    void stopAndDisarmNeedNoPad() throws Exception {
        onEdt(() -> {
            RoverPanel p = new RoverPanel();
            int off = RoverWire.POS_OFF;
            driving.drive().onRoverState(state(RoverWire.FLAG_ARMED, off, off, off, off));
            p.follow(driving);
            p.pressStop();
            assertEquals(1, stops);
            sets.clear();
            p.pressDisarm();
            assertEquals(1, sets.size());
            assertEquals(RoverWire.SET_DISARM, sets.get(0).item, "DISARM asks no confirmation");
            assertEquals("DISARM", p.statusText());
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
            assertTrue(w > 0);
            for (int pos = 0; pos < 4; pos++) {
                RoverWire.State s = state(RoverWire.FLAG_GIMBAL | RoverWire.FLAG_THROTTLE_BLOCKED | RoverWire.FLAG_LOCKED,
                        pos, pos, pos, pos);
                s.zoomX10 = pos * 10;
                s.gimbalYawCd = -9000 + pos * 6000;
                int wide = RoverOsd.paint(g, s, 0, 0, 26);
                assertTrue(wide > w, "THROTTLE BLOCKED and LOCKED add to the line");
            }
        } finally {
            g.dispose();
        }
    }
}
