package de.droiddrone.pc.gui;

import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.GamepadInput;
import de.droiddrone.pc.rover.PadMenu;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverLinkPort;
import de.droiddrone.pc.rover.RoverUiPart;
import de.droiddrone.pc.rover.cam.RoverCamControl;
import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 3: the camera row's things in the pad menu (REC, REC WHEN ARMED, BACK WHEN REVERSING under CAMERA) and on the
 * OSD (REC with its time, NO CARD, the PHOTO flash), all from what the rover says.
 */
class RoverCamUiTest {
    long now = 1_000;
    final List<RoverWire.Set> sets = new ArrayList<>();
    final List<RoverWire.Aim> aims = new ArrayList<>();
    final RoverLinkPort port = new RoverLinkPort() {
        @Override
        public boolean send(byte packetId, byte[] payload) {
            if (packetId == RoverWire.ROVER_SET) sets.add(RoverWire.Set.decode(payload, 0, payload.length));
            if (packetId == RoverWire.ROVER_AIM) aims.add(RoverWire.Aim.decode(payload, 0, payload.length));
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
        public int mode() {
            return de.droiddrone.rover.RoverRules.MODE_HOLD;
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
    final RoverDriving d = new RoverDriving(port, new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now),
            new GamepadInput(noPads), () -> RoverDriving.Pick.AUTO, () -> now);

    private void rover(int flags, RoverCamWire.State cam) {
        RoverWire.State s = new RoverWire.State();
        s.flags = flags;
        s.throttleLimitPct = DriveInput.START_LIMIT_PCT; // the pad's own first ask (the start limit) not in the way
        if (cam != null) s.extras.put(RoverCamWire.EXTRA_ID, cam.encode());
        d.drive().onRoverState(s);
    }

    private static RoverCamWire.State cam(int flags, int recordS) {
        RoverCamWire.State c = new RoverCamWire.State();
        c.flags = flags;
        c.recordS = recordS;
        return c;
    }

    private List<PadMenu.Item> camera() {
        List<PadMenu.Item> l = new ArrayList<>();
        for (PadMenu.Item i : d.menu().items()) if (i.section().equals(RoverCamUi.SECTION)) l.add(i);
        return l;
    }

    @Test
    void joinedThroughTheHookWithItsThreeItems() {
        assertTrue(RoverUiPart.all().stream().anyMatch(p -> p instanceof RoverCamUi), "META-INF/services names it");
        List<PadMenu.Item> items = camera();
        assertEquals(List.of("LOOK FORWARD", "LOOK BACK", "REC", "REC WHEN ARMED", "BACK WHEN REVERSING"),
                items.stream().map(PadMenu.Item::label).toList());
        rover(RoverWire.FLAG_FC_LINK, null);
        assertFalse(items.get(2).enabled(), "no camera entry: nothing to ask");
        assertEquals("?", items.get(3).value());
    }

    @Test
    void theValuesAreWhatTheRoverSaysAndThePressesAskTheRover() {
        List<PadMenu.Item> items = camera().subList(2, 5); // REC and the two switches
        rover(RoverWire.FLAG_FC_LINK, cam(RoverCamWire.FLAG_REPORTED | RoverCamWire.FLAG_RECORD_WHEN_ARMED, RoverCamWire.UNKNOWN));
        assertEquals("OFF", items.get(0).value());
        assertEquals("ON", items.get(1).value());
        assertEquals("OFF", items.get(2).value());
        assertTrue(items.get(0).enabled());
        items.get(0).act(); // REC: start
        RoverWire.Set rec = sets.get(sets.size() - 1);
        assertEquals(RoverCamWire.SET_RECORD, rec.item);
        assertEquals(1, rec.value);
        assertEquals("...", items.get(0).value(), "on its way");
        RoverWire.State answer = new RoverWire.State();
        answer.flags = RoverWire.FLAG_FC_LINK;
        answer.throttleLimitPct = DriveInput.START_LIMIT_PCT;
        answer.lastSetSeq = rec.seq;
        answer.lastSetResult = RoverWire.RESULT_DONE;
        RoverCamWire.State recording = cam(RoverCamWire.FLAG_REPORTED | RoverCamWire.FLAG_RECORDING | RoverCamWire.FLAG_RECORD_WHEN_ARMED, 83);
        answer.extras.put(RoverCamWire.EXTRA_ID, recording.encode());
        d.drive().onRoverState(answer);
        assertEquals("01:23", items.get(0).value(), "the camera's own time");
        assertTrue(items.get(2).right(), "BACK WHEN REVERSING: right turns it on");
        RoverWire.Set back = sets.get(sets.size() - 1);
        assertEquals(RoverCamWire.SET_BACK_WHEN_REVERSING, back.item);
        assertEquals(1, back.value);
        rover(RoverWire.FLAG_FC_LINK | RoverWire.FLAG_LOCKED, recording);
        assertFalse(items.get(0).enabled(), "locked: REC is refused by the rover's lock");
        assertEquals("NO CARD", RoverCamUi.recValue(withNoCard()));
        assertEquals("?", RoverCamUi.recValue(null));
    }

    /** LOOK FORWARD and LOOK BACK from the menu: the same ROVER_AIM the pad's buttons send; LOOK BACK only where the mount reaches. */
    @Test
    void lookForwardAndBackFromTheMenu() {
        List<PadMenu.Item> items = camera();
        PadMenu.Item forward = items.get(0), back = items.get(1);
        rover(RoverWire.FLAG_FC_LINK, null);
        assertFalse(forward.enabled(), "no gimbal: nothing to turn");
        RoverCamWire.State c = cam(RoverCamWire.FLAG_REPORTED, RoverCamWire.UNKNOWN);
        c.yawReachDeg = 80;
        rover(RoverWire.FLAG_FC_LINK | RoverWire.FLAG_GIMBAL, c);
        assertTrue(forward.enabled());
        assertFalse(back.enabled(), "a mount of 80: no look back");
        assertEquals("MOUNT 80°", back.value());
        c.flags |= RoverCamWire.FLAG_LOOK_BACK_OK;
        c.yawReachDeg = 135;
        rover(RoverWire.FLAG_FC_LINK | RoverWire.FLAG_GIMBAL, c);
        assertTrue(back.enabled());
        aims.clear();
        back.act();
        assertEquals(1, aims.size());
        assertTrue(aims.get(0).lookBack);
        forward.act();
        assertTrue(aims.stream().anyMatch(a -> a.lookForward), "LOOK FORWARD goes as the pad's stick click");
    }

    private static RoverCamWire.State withNoCard() {
        RoverCamWire.State c = cam(RoverCamWire.FLAG_REPORTED, RoverCamWire.UNKNOWN);
        c.flags2 = RoverCamWire.FLAG2_NO_CARD;
        return c;
    }

    private static int lit(BufferedImage img, Rectangle r) {
        int n = 0;
        for (int y = Math.max(0, r.y); y < Math.min(img.getHeight(), r.y + r.height); y++)
            for (int x = Math.max(0, r.x); x < Math.min(img.getWidth(), r.x + r.width); x++) if ((img.getRGB(x, y) >>> 24) != 0) n++;
        return n;
    }

    @Test
    void theLightsAtTheUpperLeftAndNothingInTheMiddle() throws Exception {
        Rectangle picture = new Rectangle(0, 0, 1280, 720);
        BufferedImage img = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        List<String> drawn = RoverCamUi.paintLights(g, picture, cam(RoverCamWire.FLAG_REPORTED | RoverCamWire.FLAG_RECORDING, 83),
                new RoverCamControl.Flash(true, 12), null);
        g.dispose();
        assertEquals(List.of("REC 01:23", "PHOTO 12"), drawn);
        assertTrue(lit(img, new Rectangle(0, 0, 400, 140)) > 1000, "upper left");
        assertEquals(0, lit(img, new Rectangle(320, 180, 640, 360)), "nothing in the middle");
        assertEquals(List.of("NO CARD"), RoverCamUi.paintLights(img.createGraphics(), picture, withNoCard(), null, null));
        RoverCamWire.State dead = cam(RoverCamWire.FLAG_REPORTED | RoverCamWire.FLAG_RECORDING | RoverCamWire.FLAG_GIMBAL_FROZEN, 83);
        assertEquals(List.of(), RoverCamUi.paintLights(img.createGraphics(), picture, dead, null, null), "a dead camera's REC is no word");
        assertEquals(List.of("PHOTO !", "PHOTO FAILED"), RoverCamUi.paintLights(img.createGraphics(), picture, null,
                new RoverCamControl.Flash(false, 3), "PHOTO FAILED"));
        assertEquals(List.of("2.5x"), RoverCamUi.paintLights(img.createGraphics(), picture, null, null, null, 25), "zoomed in");
        assertEquals(List.of(), RoverCamUi.paintLights(img.createGraphics(), picture, null, null, null, 10), "1.0x: nothing");
    }

    @Test
    void thePhotoFlashFollowsThisPcsPhotoAnswer() {
        RoverCamControl c = d.cam();
        rover(RoverWire.FLAG_FC_LINK, cam(RoverCamWire.FLAG_REPORTED, RoverCamWire.UNKNOWN));
        BufferedImage img = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_ARGB);
        RoverCamUi.paintLightsElement(img.createGraphics(), RoverCamUi.lightsStandardBox(new Rectangle(0, 0, 1280, 720)), new de.droiddrone.pc.rover.RoverOsdElement.Context(d, null, null, false, false, now, new Rectangle(0, 0, 1280, 720))); // the lights' element
        c.photo();
        RoverCamWire.State took = cam(RoverCamWire.FLAG_REPORTED, RoverCamWire.UNKNOWN);
        took.photoAnswers = 1;
        took.photoResult = 0;
        took.images = 5;
        rover(RoverWire.FLAG_FC_LINK, took);
        RoverCamUi.paintLightsElement(img.createGraphics(), RoverCamUi.lightsStandardBox(new Rectangle(0, 0, 1280, 720)), new de.droiddrone.pc.rover.RoverOsdElement.Context(d, null, null, false, false, now, new Rectangle(0, 0, 1280, 720))); // the lights' element
        assertEquals(new RoverCamControl.Flash(true, 5), c.photoFlash(now));
        now += RoverCamControl.PHOTO_FLASH_MS + 1;
        assertNull(c.photoFlash(now), "a short flash");
    }

    /** Pictures for the eye: build/test-work/round3-shots/L-osd-*.png (copied to round3\shots). */
    @Test
    void offscreenPictures() throws Exception {
        Path dir = Path.of("round3-shots").toAbsolutePath();
        Files.createDirectories(dir);
        Object[][] cases = {
                {"rec-photo", cam(RoverCamWire.FLAG_REPORTED | RoverCamWire.FLAG_RECORDING, 83), new RoverCamControl.Flash(true, 12), null},
                {"nocard-photofailed", withNoCard(), new RoverCamControl.Flash(false, 3), "PHOTO FAILED"}};
        for (int[] size : new int[][]{{1280, 720}, {1920, 1080}}) {
            for (String bg : new String[]{"grey", "busy"}) {
                for (Object[] c : cases) {
                    BufferedImage img = new BufferedImage(size[0], size[1], BufferedImage.TYPE_INT_ARGB);
                    Graphics2D g = img.createGraphics();
                    if (bg.equals("grey")) {
                        g.setColor(new Color(128, 128, 128));
                        g.fillRect(0, 0, size[0], size[1]);
                    } else {
                        g.drawImage(RoverInstrumentsTest.busy(size[0], size[1]), 0, 0, null);
                    }
                    Rectangle picture = new Rectangle(0, 0, size[0], size[1]);
                    RoverCamUi.paintLights(g, picture, (RoverCamWire.State) c[1], (RoverCamControl.Flash) c[2], (String) c[3], 35);
                    RoverInstruments.paint(g, picture, new RoverInstruments.Values(-30, 20, 8, -4), de.droiddrone.pc.rover.cam.RoverCamView.Tilt.DEFAULT);
                    g.dispose();
                    String name = "L-osd-" + size[0] + "x" + size[1] + "-" + bg + "-" + c[0];
                    ImageIO.write(img, "png", dir.resolve(name + ".png").toFile());
                    ImageIO.write(img.getSubimage(0, 0, size[0] / 3, size[1] / 4), "png", dir.resolve(name + "-corner.png").toFile());
                }
            }
        }
    }
}
