package de.droiddrone.pc.gui;

import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.GamepadInput;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverLinkPort;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Round 3 (C): the diff warning light, the small lights, LOCKED, the right column's words - and their pictures. */
class RoverDriveOsdTest {
    long now = 50_000;
    final RoverLinkPort port = new RoverLinkPort() {
        public boolean send(byte packetId, byte[] payload) {
            return true;
        }

        public boolean stop() {
            return true;
        }

        public boolean go() {
            return true;
        }

        public int mode() {
            return RoverRules.MODE_MANUAL;
        }

        public boolean isGroundVehicle() {
            return true;
        }
    };
    final GamepadInput.Source pads = new GamepadInput.Source() {
        public List<Joystick.Info> pads() {
            return List.of(new Joystick.Info(0, "Xbox Controller", "g"));
        }

        public PadState read(Joystick.Info pad) {
            return PadState.rest();
        }

        public boolean isPad(Joystick.Info device) {
            return true;
        }
    };
    final RoverDriving driving = new RoverDriving(port, new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now),
            new GamepadInput(pads), () -> RoverDriving.Pick.AUTO, () -> now);

    static RoverWire.State state(int front, int rear, int gear, int lights, boolean locked) {
        RoverWire.State s = new RoverWire.State();
        s.flags = RoverWire.FLAG_FC_LINK | RoverWire.FLAG_ARMED | (locked ? RoverWire.FLAG_LOCKED : 0);
        s.aux[RoverWire.FRONT_DIFF] = front;
        s.aux[RoverWire.REAR_DIFF] = rear;
        s.aux[RoverWire.GEAR] = gear;
        s.aux[RoverWire.LIGHTS] = lights;
        s.throttleLimitPct = 40;
        RoverDriveWire.State d = new RoverDriveWire.State();
        d.waitS = 30;
        s.extras.put(RoverDriveWire.EXTRA_ID, d.encode());
        return s;
    }

    static final int OFF = RoverWire.POS_OFF, ON = RoverWire.POS_ON, BETWEEN = RoverWire.POS_BETWEEN, UNKNOWN = RoverWire.POS_UNKNOWN;

    @Test
    void theDiffLightInItsForms() {
        assertEquals(RoverDriveOsd.Diff.NONE, RoverDriveOsd.diff(state(OFF, OFF, OFF, OFF, false), false), "both open: no light");
        assertEquals(RoverDriveOsd.Diff.FRONT, RoverDriveOsd.diff(state(ON, OFF, OFF, OFF, false), false));
        assertEquals(RoverDriveOsd.Diff.REAR, RoverDriveOsd.diff(state(OFF, ON, OFF, OFF, false), false));
        assertEquals(RoverDriveOsd.Diff.BOTH, RoverDriveOsd.diff(state(ON, ON, OFF, OFF, false), false));
        assertEquals(RoverDriveOsd.Diff.MOVING, RoverDriveOsd.diff(state(BETWEEN, OFF, OFF, OFF, false), false));
        assertEquals(RoverDriveOsd.Diff.MOVING, RoverDriveOsd.diff(state(OFF, OFF, OFF, OFF, false), true), "asked: moving");
        assertEquals(RoverDriveOsd.Diff.UNKNOWN, RoverDriveOsd.diff(state(UNKNOWN, OFF, OFF, OFF, false), false));
        assertEquals(RoverDriveOsd.Diff.UNKNOWN, RoverDriveOsd.diff(null, false));
    }

    @Test
    void theLightsDrawnAndBlinking() {
        BufferedImage img = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        Rectangle p = new Rectangle(0, 0, 1280, 720);
        assertEquals(List.of("diff both", "lights"),
                RoverDriveOsd.paintLights(g, p, state(ON, ON, ON, ON, true), false, 0), "LOCKED is its own element (round 3)");
        assertEquals(List.of(), RoverDriveOsd.paintLights(g, p, state(OFF, OFF, OFF, OFF, false), false, 0), "nothing locked, lights off: nothing (round 4: no gear)");
        assertEquals("diff moving", RoverDriveOsd.paintLights(g, p, state(BETWEEN, OFF, OFF, OFF, false), false, 0).get(0));
        assertEquals("diff moving (off)", RoverDriveOsd.paintLights(g, p, state(BETWEEN, OFF, OFF, OFF, false), false,
                RoverDriveOsd.BLINK_MS).get(0), "blinks");
        assertEquals("diff ?", RoverDriveOsd.paintLights(g, p, state(UNKNOWN, OFF, OFF, OFF, false), false, 0).get(0));
        g.dispose();
    }

    @Test
    void theRightColumnsWords() {
        driving.poll(null, null);
        RoverWire.State s = state(OFF, OFF, OFF, OFF, false);
        driving.drive().onRoverState(s);
        RoverDriveOsd osd = new RoverDriveOsd();
        List<String> words = osd.lines(driving, s, now).stream().map(RoverDriveOsd.Line::text).toList();
        // round 4: no PAD line (who drives only when it is not the pad), the throttle limit only after a change
        assertFalse(words.contains("PAD"), words.toString());
        assertFalse(words.stream().anyMatch(w -> w.startsWith("THROTTLE ")), "unchanged: not shown");
        assertTrue(words.contains("DRIVE BACK 30 s"));
        RoverWire.State t = state(OFF, OFF, OFF, OFF, false);
        t.throttleLimitPct = 55;
        driving.drive().onRoverState(t);
        assertTrue(osd.lines(driving, t, now).stream().anyMatch(l -> l.text().equals("THROTTLE 55 %")), "changed: shown");
        now += de.droiddrone.pc.rover.DriveInput.LIMIT_SHOWN_MS + 1;
        assertFalse(osd.lines(driving, t, now).stream().anyMatch(l -> l.text().startsWith("THROTTLE ")), "for 3 s");
        assertFalse(osd.lines(driving, t, now).stream().anyMatch(l -> l.text().startsWith("HAND") || l.text().startsWith("SELF")),
                "no hand or self limit on the OSD");
        driving.drive().onRoverState(t);
        assertTrue(driving.drive().stepThrottleLimit(1, "Pad"));
        assertTrue(osd.lines(driving, t, now).stream().anyMatch(l -> l.text().equals("THROTTLE 60 %")), "a step: shown at once");
        driving.drive().noteNow("ARM refused: centre steering");
        assertFalse(osd.lines(driving, t, now).stream().anyMatch(l -> l.text().startsWith("ARM refused")), "round 6: not in the words");
        assertTrue(osd.warnings(driving, t, now, List.of()).stream().anyMatch(l -> l.text().startsWith("ARM refused")),
                "refusals in the warnings box");
    }

    @Test
    void picturesOutOfTheCentre() throws Exception {
        File dir = new File(System.getenv().getOrDefault("LOCALAPPDATA", ""), "DraupneRover/round3/shots");
        for (int[] size : new int[][]{{1280, 720}, {1920, 1080}}) {
            for (boolean busy : new boolean[]{false, true}) {
                BufferedImage img = RoverMenuShots.picture(size[0], size[1], busy), before = RoverMenuShots.picture(size[0], size[1], busy);
                Graphics2D g = img.createGraphics();
                Rectangle p = new Rectangle(0, 0, size[0], size[1]);
                RoverDriveOsd.paintLights(g, p, state(ON, ON, ON, ON, true), false, 0);
                RoverDriveOsd.paintText(g, p, List.of(new RoverDriveOsd.Line("PAD", Theme.TEXT),
                        new RoverDriveOsd.Line("THROTTLE 40 %", Theme.TEXT), new RoverDriveOsd.Line("HAND 12 km/h", RoverDriveOsd.AMBER),
                        new RoverDriveOsd.Line("DRIVE BACK 30 s", RoverDriveOsd.AMBER), new RoverDriveOsd.Line("BATTERY LOW", Theme.WARN),
                        new RoverDriveOsd.Line("ARM refused: centre steering", Theme.BAD)));
                RoverDriveOsd.paintHold(g, p, new DriveInput.Hold("GO", 0.4f));
                g.dispose();
                int cx = size[0] / 2, cy = size[1] / 2;
                for (int x = cx - 80; x < cx + 80; x += 3)
                    for (int y = cy - 80; y < cy + 80; y += 3) assertEquals(before.getRGB(x, y), img.getRGB(x, y), "the centre left alone");
                if (dir.isDirectory()) javax.imageio.ImageIO.write(img, "png", new File(dir, "g-osd-" + size[0] + (busy ? "-busy" : "-grey") + ".png"));
            }
        }
        // the diff light alone, large, in its forms (to compare with diff-lock-icons.png)
        BufferedImage icons = new BufferedImage(480, 140, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = icons.createGraphics();
        g.setColor(new java.awt.Color(128, 128, 128));
        g.fillRect(0, 0, 480, 140);
        Theme.smooth(g);
        RoverDriveOsd.drawDriveLine(g, 20, 20, 100, true, false, RoverDriveOsd.AMBER);
        RoverDriveOsd.drawDriveLine(g, 180, 20, 100, false, true, RoverDriveOsd.AMBER);
        RoverDriveOsd.drawDriveLine(g, 340, 20, 100, true, true, RoverDriveOsd.AMBER);
        g.dispose();
        if (dir.isDirectory()) javax.imageio.ImageIO.write(icons, "png", new File(dir, "g-diff-light-front-rear-both.png"));
    }
}
