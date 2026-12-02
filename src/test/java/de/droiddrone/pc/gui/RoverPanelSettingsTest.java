package de.droiddrone.pc.gui;

import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.DriveSettings;
import de.droiddrone.pc.rover.GamepadInput;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverLinkPort;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The panel's speed limits, DRIVE BACK and the link-loss banner: what the rover reports, never what was asked. */
class RoverPanelSettingsTest {
    long now = 5_000;
    final List<RoverWire.Set> sets = new ArrayList<>();
    final RoverLinkPort port = new RoverLinkPort() {
        @Override
        public boolean send(byte packetId, byte[] payload) {
            if (packetId == RoverWire.ROVER_SET) sets.add(RoverWire.Set.decode(payload, 0, payload.length));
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
            return RoverRules.MODE_MANUAL;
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

    static RoverWire.State state(RoverDriveWire.State d) {
        RoverWire.State s = new RoverWire.State();
        s.flags = RoverWire.FLAG_ARMED | RoverWire.FLAG_FC_LINK;
        s.throttleLimitPct = 40;
        for (int i = 0; i < RoverWire.AUX_COUNT; i++) s.aux[i] = RoverWire.POS_OFF;
        if (d != null) s.extras.put(RoverDriveWire.EXTRA_ID, d.encode());
        return s;
    }

    @Test
    void theLimitsAndDriveBackAsReported() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            RoverPanel p = new RoverPanel();
            p.follow(driving);
            assertEquals("HAND -", p.handShown(), "no state: nothing known");
            assertEquals("DRIVE BACK: -", p.driveBackText());
            RoverDriveWire.State d = new RoverDriveWire.State();
            d.handLimitX10 = 80;
            d.autoLimitX10 = 50;
            driving.drive().onRoverState(state(d));
            p.follow(driving);
            assertEquals("HAND 8 km/h", p.handShown());
            assertEquals("SELF 5 km/h", p.autoShown());
            assertEquals("DRIVE BACK: OFF", p.driveBackText());
            assertFalse(p.waitStepsShown());
            p.moveHand(12);
            assertEquals(RoverDriveWire.SET_SPEED_LIMIT_HAND, sets.get(sets.size() - 1).item);
            assertEquals(120, sets.get(sets.size() - 1).value);
            p.follow(driving);
            assertEquals("HAND 8 km/h", p.handShown(), "still what the rover reports until it answers");
            d.handLimitX10 = 120;
            RoverWire.State taken = state(d);
            taken.lastSetSeq = sets.get(sets.size() - 1).seq;
            taken.lastSetResult = RoverWire.RESULT_DONE;
            driving.drive().onRoverState(taken);
            p.follow(driving);
            assertEquals("HAND 12 km/h", p.handShown(), "and then what it reports");
            // DRIVE BACK: a second press switches it on
            int before = sets.size();
            p.pressDriveBack();
            assertEquals(before, sets.size(), "the first press asks nothing");
            assertEquals("PRESS AGAIN: ON", p.driveBackText());
            p.pressDriveBack();
            RoverWire.Set last = sets.get(sets.size() - 1);
            assertEquals(RoverDriveWire.SET_LINKLOSS_WAIT, last.item);
            assertEquals(RoverDriveWire.OFFERED_WAIT_S, last.value);
            p.follow(driving);
            assertEquals("DRIVE BACK: OFF ...", p.driveBackText().toUpperCase(java.util.Locale.ROOT), "the rover has not said so yet");
            d.waitS = 30;
            RoverWire.State on = state(d);
            on.lastSetSeq = last.seq;
            on.lastSetResult = RoverWire.RESULT_DONE;
            driving.drive().onRoverState(on);
            p.follow(driving);
            assertEquals("DRIVE BACK: 30 S", p.driveBackText().toUpperCase(java.util.Locale.ROOT));
            assertTrue(p.waitStepsShown());
        });
    }

    @Test
    void theLinkLossBannerLarge() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            RoverPanel p = new RoverPanel();
            RoverDriveWire.State d = new RoverDriveWire.State();
            driving.drive().onRoverState(state(d));
            p.follow(driving);
            assertNull(p.bannerText());
            d.phase = RoverDriveWire.PHASE_WAITING;
            d.waitS = 30;
            d.leftS = 21;
            driving.drive().onRoverState(state(d));
            p.follow(driving);
            assertEquals("LINK LOST - DRIVING BACK IN 21 s", p.bannerText());
            // no word from the rover any more: what it was set to do
            now += DriveInput.STATE_FRESH_MS + 1000;
            p.follow(driving);
            assertTrue(p.bannerText().startsWith("NO LINK - DRIVES BACK IN ~"), p.bannerText());
            d.phase = RoverDriveWire.PHASE_NONE;
            driving.drive().onRoverState(state(d));
            p.follow(driving);
            assertNull(p.bannerText(), "back, nothing going on");
        });
    }

    @Test
    void theBannerOnThePicture() {
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(640, 360, java.awt.image.BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = img.createGraphics();
        try {
            java.awt.Rectangle picture = new java.awt.Rectangle(0, 0, 640, 360);
            RoverDriveWire.State d = new RoverDriveWire.State();
            assertFalse(RoverOsd.paintBanner(g, picture, state(d)), "nothing going on: nothing drawn");
            assertFalse(RoverOsd.paintBanner(g, picture, null));
            d.phase = RoverDriveWire.PHASE_WAITING;
            d.waitS = 30;
            d.leftS = 9;
            assertTrue(RoverOsd.paintBanner(g, picture, state(d)));
            assertNotEquals(0, img.getRGB(320, 90 + 20) & 0xFFFFFF, "drawn in the upper third");
        } finally {
            g.dispose();
        }
    }
}
