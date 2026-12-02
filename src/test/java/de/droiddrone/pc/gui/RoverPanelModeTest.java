package de.droiddrone.pc.gui;

import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.GamepadInput;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverLinkPort;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The rover panel's MANUAL / SPEED: lit by the mode the rover reports, never by the one asked; a refusal in red words. */
class RoverPanelModeTest {
    long now = 5_000;
    int mode = RoverRules.MODE_MANUAL;
    final List<Integer> asked = new ArrayList<>();
    RoverLinkPort.ModeAnswer answer;
    final RoverLinkPort port = new RoverLinkPort() {
        @Override
        public boolean send(byte packetId, byte[] payload) {
            return true;
        }

        @Override
        public boolean stop() {
            return true;
        }

        @Override
        public boolean go() {
            return true;
        }

        @Override
        public boolean stickMode(int m) {
            asked.add(m);
            return true;
        }

        @Override
        public ModeAnswer modeAnswer() {
            return answer;
        }

        @Override
        public int mode() {
            return mode;
        }

        @Override
        public boolean isGroundVehicle() {
            return true;
        }
    };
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

    static RoverWire.State armed() {
        RoverWire.State s = new RoverWire.State();
        s.flags = RoverWire.FLAG_ARMED | RoverWire.FLAG_FC_LINK;
        for (int i = 0; i < RoverWire.AUX_COUNT; i++) s.aux[i] = RoverWire.POS_OFF;
        de.droiddrone.rover.RoverDriveWire.State d = new de.droiddrone.rover.RoverDriveWire.State();
        d.flags = de.droiddrone.rover.RoverDriveWire.FLAG_POSITION_OK;
        s.extras.put(de.droiddrone.rover.RoverDriveWire.EXTRA_ID, d.encode());
        return s;
    }

    @Test
    void litByTheReportedModeAndAskedByAPress() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            RoverPanel p = new RoverPanel();
            short[] rest = new short[8];
            java.util.Arrays.fill(rest, (short) 1500);
            driving.drive().radioSticks(rest);
            driving.drive().onRoverState(armed());
            p.follow(driving);
            assertTrue(p.modeLit(0), "MANUAL reported");
            assertFalse(p.modeLit(1));
            assertFalse(p.modeEnabled(0), "the one it is in: nothing to ask");
            assertTrue(p.modeEnabled(1));
            p.pressMode(1);
            assertEquals(List.of(RoverRules.MODE_ACRO), asked);
            p.follow(driving);
            assertTrue(p.modeAsking(1), "asked: shown as asking ...");
            assertFalse(p.modeLit(1), "... never as the mode it is in");
            assertTrue(p.modeLit(0));
            assertTrue(render(p));
            mode = RoverRules.MODE_ACRO; // the rover reports SPEED
            now += 100;
            p.follow(driving);
            assertTrue(p.modeLit(1));
            assertFalse(p.modeLit(0));
            assertFalse(p.modeAsking(1));
            assertEquals("ARMED - SPEED", p.stateText());
        });
    }

    @Test
    void aRefusalIsShownInWords() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            RoverPanel p = new RoverPanel();
            short[] rest = new short[8];
            java.util.Arrays.fill(rest, (short) 1500);
            driving.drive().radioSticks(rest);
            driving.drive().onRoverState(armed());
            p.follow(driving);
            p.pressMode(1);
            now += 200;
            answer = new RoverLinkPort.ModeAnswer(4, now); // the Pixhawk: FAILED
            p.follow(driving);
            assertEquals("SPEED refused: needs GPS", p.statusText());
            assertTrue(p.modeLit(0), "still MANUAL, as reported");
            assertFalse(p.modeAsking(1));
        });
    }

    @Test
    void notOfferedStoppedOrDisarmed() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            RoverPanel p = new RoverPanel();
            mode = RoverRules.MODE_HOLD;
            driving.drive().onRoverState(armed());
            p.follow(driving);
            assertFalse(p.modeEnabled(0));
            assertFalse(p.modeEnabled(1));
            assertFalse(p.modeLit(0) || p.modeLit(1), "HOLD is neither");
            RoverWire.State off = armed();
            off.flags = RoverWire.FLAG_FC_LINK;
            mode = RoverRules.MODE_ACRO;
            driving.drive().onRoverState(off);
            p.follow(driving);
            assertFalse(p.modeEnabled(0));
            assertFalse(p.modeLit(1), "a disarmed rover's mode is not lit");
            assertTrue(render(p));
        });
    }

    private static boolean render(RoverPanel p) {
        p.setSize(1600, 60);
        p.doLayout();
        for (java.awt.Component c : p.getComponents()) c.doLayout();
        BufferedImage img = new BufferedImage(1600, 60, BufferedImage.TYPE_INT_RGB);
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
}
