package de.droiddrone.pc.gui;

import de.droiddrone.common.FcCommand;
import de.droiddrone.pc.ArduVehicle;
import de.droiddrone.pc.GuidedHandBack;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The screen wired to the vehicle rules for a rover: the mode bar's MAN as GO, the ARM gate on the rover's channel, the
 * guided hand-back's mode, the OSD without the flying elements and with the rover's line, the map's wheels. Headless.
 */
class RoverScreenTest {
    @Test
    void theModeBarsManualIsGoOnlyForARover() {
        assertTrue(MainWindow.isRoverManual(FcCommand.mode(RoverRules.MODE_MANUAL), true));
        assertFalse(MainWindow.isRoverManual(FcCommand.mode(RoverRules.MODE_MANUAL), false), "a copter's mode 0 as before");
        assertFalse(MainWindow.isRoverManual(FcCommand.mode(RoverRules.MODE_HOLD), true), "STP goes straight");
        assertFalse(MainWindow.isRoverManual(null, true));
    }

    /** Review A1: the bar's STP goes as STOP (the pad's GO to come ends, HOLD sent until read) - for a rover only. */
    @Test
    void reviewA1_theBarsStopGoesThroughTheRoversStop() {
        assertTrue(MainWindow.isRoverHold(FcCommand.mode(RoverRules.MODE_HOLD), true));
        assertFalse(MainWindow.isRoverHold(FcCommand.mode(RoverRules.MODE_HOLD), false), "a copter's mode 4 as before");
        assertFalse(MainWindow.isRoverHold(FcCommand.mode(RoverRules.MODE_MANUAL), true));
    }

    /** Review A6: a Rover-named target gets the rover's ARM gate at connect, before its first frame. */
    @Test
    void reviewA6_theGateAtConnectForARoverName() {
        assertTrue(MainWindow.roverGateAtConnect("RoverAlpha", 2, false), "another ARM AUX saved: moved at connect");
        assertTrue(MainWindow.roverGateAtConnect("RoverAlpha", 0, false), "none saved: put at connect");
        assertFalse(MainWindow.roverGateAtConnect("RoverAlpha", 1, false), "AUX1 already: as it is");
        assertFalse(MainWindow.roverGateAtConnect("MobileAlpha", 2, false), "a drone: as before");
        assertFalse(MainWindow.roverGateAtConnect("RoverAlpha", 2, true), "a watcher sends nothing");
    }

    /** Review B1, B2, B3: a rover is never a drone in the air, and gets no fleet items. */
    @Test
    void reviewB_aRoverIsNoDroneInTheAir() {
        assertTrue(MainWindow.isRoverName("RoverAlpha"));
        assertFalse(MainWindow.isRoverName("MobileAlpha"));
        assertTrue(FleetOps.isRover("RoverBravo"));
        assertFalse(FleetOps.isRover("MobileBravo"));
        assertFalse(FleetOps.isRover(null));
    }

    /** 8: in a fresh settings folder no ARM AUX is saved - the default AUX1 is the rover's channel already. */
    @Test
    void theArmGateSitsOnTheRoversChannel() {
        int fresh = de.droiddrone.pc.setup.ModeSwitch.parseArmAux(null);
        assertEquals(MainWindow.ROVER_ARM_INDEX, 3 + fresh, "fresh settings: the gate is on AUX1 already");
        assertFalse(MainWindow.roverArmGateMissing(fresh));
        assertTrue(MainWindow.roverArmGateMissing(0), "ARM \"off\": no gate - one is put on AUX1 for a rover");
        assertTrue(MainWindow.roverArmGateMissing(2), "another ARM AUX: moved to AUX1 for a rover");
        assertEquals(4, MainWindow.ROVER_ARM_INDEX, "the rover's Pi reads ARM at frame index 4 by default");
    }

    @Test
    void aRoverTakenOverInGuidedIsHandedBackToHold() {
        assertEquals(RoverRules.MODE_HOLD, new GuidedHandBack(ArduVehicle.ROVER).sendMode());
        assertEquals(de.droiddrone.pc.ArduModes.POSHOLD, new GuidedHandBack(ArduVehicle.COPTER).sendMode());
    }

    @Test
    void aRoversOsdLeavesOutTheFlyingElements() {
        OsdLayout all = OsdLayout.defaults();
        OsdLayout ground = OsdLayout.forGround(all);
        for (OsdElement e : OsdLayout.FLYING_ONLY) assertFalse(ground.isOn(e), e + " off for a rover");
        for (OsdElement e : new OsdElement[]{OsdElement.SPEED, OsdElement.HEADING, OsdElement.BATTERY, OsdElement.FLIGHT_MODE,
                OsdElement.ARMED, OsdElement.HOME}) { // round 6: WARNINGS is the rover's own box now
            assertEquals(all.isOn(e), ground.isOn(e), e + " as the pilot set it");
        }
        assertTrue(all.isOn(OsdElement.HORIZON), "the pilot's own layout untouched");
    }

    /** Round 5: a rover's OSD timer says DRIVE, a drone's FLY; the LINK card's rows and button words for a rover. */
    @Test
    void aRoverDrivesAndHasNoPhoneRows() {
        assertEquals("DRIVE", OsdRenderer.timerWord(OsdLayout.forGround(OsdLayout.defaults())));
        assertEquals("FLY", OsdRenderer.timerWord(OsdLayout.defaults()));
        assertEquals("FLY", OsdRenderer.timerWord(null));
        assertEquals(java.util.List.of("PI", "ROVER ON TAILSCALE", "ROVER PROGRAM"), java.util.List.of(MainWindow.ROVER_ROWS));
        assertEquals("DISCONNECT", MainWindow.ROVER_DISCONNECT_TEXT);
    }

    @Test
    void theRoverLineIsDrawnOnThePicture() {
        BufferedImage img = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = img.createGraphics();
        try {
            VideoView.paintRoverLine(g, new Rectangle(0, 0, 1280, 720), null);
            RoverWire.State s = new RoverWire.State();
            s.flags = RoverWire.FLAG_THROTTLE_BLOCKED | RoverWire.FLAG_GIMBAL;
            s.aux[RoverWire.GEAR] = RoverWire.POS_BETWEEN;
            s.zoomX10 = 30;
            VideoView.paintRoverLine(g, new Rectangle(0, 0, 1280, 720), s);
            VideoView.paintRoverLine(g, new Rectangle(0, 0, 200, 120), s); // a small view: no exception
        } finally {
            g.dispose();
        }
        int lit = 0;
        for (int y = 560; y < 620; y++) for (int x = 0; x < 1280; x += 2) if (img.getRGB(x, y) != 0xFF000000) lit++;
        // round 3: the line's camera dial and zoom are builder L's instruments and zoom light, its marks G's lights, its
        // THROTTLE BLOCKED a line of G's right column (RoverOsdAllTest): nothing is drawn here any more
        assertEquals(0, lit, "the old rover line is empty");
    }

    /** 4: a rover is in the pilot's list beside the phones, connectable with one click; never a spectator's target. */
    @Test
    void roversAreOfferedAndConnectableLikeAPhone() throws Exception {
        de.droiddrone.pc.Names names = new de.droiddrone.pc.Names(de.droiddrone.pc.PcConfig.defaults(), m -> { });
        names.seen(new de.droiddrone.pc.Names.Reply(de.droiddrone.pc.Names.Kind.PHONE, "MobileAlpha", "Phone", "2.3.0-pc.67"), "127.0.0.71", "");
        names.seen(new de.droiddrone.pc.Names.Reply(de.droiddrone.pc.Names.Kind.ROVER, "RoverAlpha", "Pi", "2.3.0-rover.1"), "127.0.0.72", "");
        names.seen(new de.droiddrone.pc.Names.Reply(de.droiddrone.pc.Names.Kind.PC, "PCBravo", "Desktop", "1.0.74"), "127.0.0.73", "");
        java.util.List<String> pilot = MainWindow.pilotTargets(names, de.droiddrone.pc.Names.Kind.PHONE).stream()
                .map(de.droiddrone.pc.Names.Entry::name).toList();
        assertEquals(java.util.List.of("MobileAlpha", "RoverAlpha"), pilot);
        java.util.List<String> watch = MainWindow.pilotTargets(names, de.droiddrone.pc.Names.Kind.PC).stream()
                .map(de.droiddrone.pc.Names.Entry::name).toList();
        assertEquals(java.util.List.of("PCBravo"), watch);
        assertTrue(MainWindow.connectable(de.droiddrone.pc.Names.Kind.ROVER, false));
        assertTrue(MainWindow.connectable(de.droiddrone.pc.Names.Kind.PHONE, false));
        assertFalse(MainWindow.connectable(de.droiddrone.pc.Names.Kind.ROVER, true), "WATCH is for pilot PCs");
        assertEquals("rover", NameMapDialog.kindWord(de.droiddrone.pc.Names.Kind.ROVER));
        assertEquals("drone", NameMapDialog.kindWord(de.droiddrone.pc.Names.Kind.PHONE));
        assertEquals("PC", NameMapDialog.kindWord(de.droiddrone.pc.Names.Kind.PC));
    }

    /**
     * Found by the bench's rover walk (2026-12-02): a rover's FLEET row threw on every paint - its sign's colour is
     * "the sign's own" (null) and the wheels were drawn in that null.
     */
    @Test
    void aRoversFleetRowPaints() {
        for (MapView.Kind kind : new MapView.Kind[]{MapView.Kind.STANDBY, MapView.Kind.ACTIVE, MapView.Kind.UNKNOWN}) {
            FleetCards.Card rover = new FleetCards.Card("RoverAlpha", true, kind, kind.name(), Double.NaN, 0, -1, false, -1, 0, 2000,
                    3, 1, 9, 0, 0, FleetCards.NO_TEMP, FleetCards.NO_TEMP, null, null, -1, false);
            assertTrue(rover.ground());
            BufferedImage img = new BufferedImage(420, 40, BufferedImage.TYPE_INT_ARGB);
            java.awt.Graphics2D g = img.createGraphics();
            try {
                FleetManagementPanel.paintRow(g, rover, 420, 40, false);
                FleetManagementPanel.paintRow(g, rover, 420, 40, true);
            } finally {
                g.dispose();
            }
        }
    }

    @Test
    void roversGetWheelsOnTheMapAndTheirOwnModeChips() {
        MapView.NetDrone rover = new MapView.NetDrone("RoverAlpha", 60, 10, "", MapView.Kind.values()[0], false, null, null,
                Double.NaN, false, false, false);
        MapView.NetDrone drone = new MapView.NetDrone("MobileAlpha", 60, 10, "", MapView.Kind.values()[0], false, null, null,
                Double.NaN, false, false, false);
        assertTrue(rover.ground());
        assertFalse(drone.ground());
        assertEquals(DroneIcons.AP_HOLD, DroneIcons.apCodeOf(RoverRules.MODE_HOLD, true), "a rover's HOLD holds (round 4: its own form)");
        assertEquals(DroneIcons.AP_NONE, DroneIcons.apCodeOf(RoverRules.MODE_MANUAL, true), "driven: no chip");
        BufferedImage img = new BufferedImage(60, 60, BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = img.createGraphics();
        try {
            DroneIcons.paintGroundMark(g, 30, 20, 1, Theme.OK);
        } finally {
            g.dispose();
        }
        int drawn = 0;
        for (int y = 0; y < 60; y++) for (int x = 0; x < 60; x++) if ((img.getRGB(x, y) >>> 24) != 0) drawn++;
        assertTrue(drawn > 20);
    }
}
