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
            int lit = 0; // round 3: low in the middle, between the middle third and the instruments
            for (int x = 0; x < 640; x += 2) if ((img.getRGB(x, (int) (360 * 0.68f) + 8) & 0xFFFFFF) != 0) lit++;
            assertTrue(lit > 20, "drawn low in the middle: " + lit);
        } finally {
            g.dispose();
        }
    }
}
