package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import java.awt.Graphics2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.*;

/** 2026-11-24, the pilot's SIGNAL icons (docs/icons/signal): every sign and badge, the arrows' turn, the badge data. */
class DroneIconsTest {
    private static BufferedImage paint(java.util.function.Consumer<Graphics2D> p) {
        BufferedImage img = new BufferedImage(80, 80, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        p.accept(g);
        g.dispose();
        return img;
    }

    private static int ink(BufferedImage img) {
        int n = 0;
        for (int y = 0; y < img.getHeight(); y++) for (int x = 0; x < img.getWidth(); x++) if ((img.getRGB(x, y) >>> 24) > 100) n++;
        return n;
    }

    @Test
    void everySignAndBadgePaintsAtMapAndRowSize() {
        for (DroneIcons.Sign s : DroneIcons.Sign.values()) {
            for (double scale : new double[]{1, 0.8, MapView.FLOWN_SCALE}) {
                int n = ink(paint(g -> DroneIcons.paintSign(g, s, 40, 40, scale, Double.NaN)));
                assertTrue(n > 90 * scale * scale, s + " at " + scale + ": " + n + " px");
            }
            assertFalse(DroneIcons.word(s).isBlank());
        }
        for (DroneIcons.Badge b : DroneIcons.Badge.values()) {
            int n = ink(paint(g -> DroneIcons.paintBadge(g, b, 40, 40, 1)));
            assertTrue(n > 40, b + ": " + n + " px");
        }
        assertTrue(ink(paint(g -> DroneIcons.paintQueued(g, DroneIcons.Sign.SLEEP, 20, 40, 1))) > 120, "the queued arrow and its sign");
        assertTrue(ink(paint(g -> DroneIcons.paintFlown(g, 40, 40, 1, Double.NaN, DroneIcons.Sign.FLOWN.color()))) > 150,
                "FLOWN BY YOU with no heading: the round mark (no frame since 2026-11-24)");
    }

    @Test
    void theArrowSignsTurnWithTheHeadingAndTheRestingOnesStayUpright() {
        for (DroneIcons.Sign s : DroneIcons.Sign.values()) {
            BufferedImage up = paint(g -> DroneIcons.paintSign(g, s, 40, 40, 1, 0));
            BufferedImage east = paint(g -> DroneIcons.paintSign(g, s, 40, 40, 1, 90));
            int differ = 0;
            for (int y = 0; y < 80; y++) for (int x = 0; x < 80; x++) if (up.getRGB(x, y) != east.getRGB(x, y)) differ++;
            if (s.turns()) assertTrue(differ > 60, s + " turns: " + differ + " px");
            else assertEquals(0, differ, s + " stays upright");
        }
        // the tip of ACTIVE's arrow is up at 0 deg and right at 90 deg
        BufferedImage east = paint(g -> DroneIcons.paintSign(g, DroneIcons.Sign.ACTIVE, 40, 40, 1, 90));
        assertTrue((east.getRGB(48, 40) >>> 24) > 100, "the tip east");
        assertEquals(0, east.getRGB(40, 30) >>> 24, "nothing straight up");
    }

    /** 2026-11-24, the pilot: "The yellow arrow should be blue, there is never a reason to use the yellow arrow". */
    @Test
    void noArrowIsYellow() {
        for (DroneIcons.Sign s : DroneIcons.Sign.values()) {
            if (s.turns()) assertNotEquals(DroneIcons.WARN, s.color(), s + " is no yellow arrow");
        }
        assertEquals(DroneIcons.Sign.ACTIVE.color(), DroneIcons.Sign.FLOWN.color(), "flown: the active blue, told by its frame");
        assertNotEquals(DroneIcons.WARN, DroneIcons.followerColor(DroneIcons.FOLLOWER_AWAY));
    }

    @Test
    void eachStateHasItsSign() {
        assertEquals(DroneIcons.Sign.ACTIVE, DroneIcons.of(MapView.Kind.ACTIVE, false, false, false));
        assertEquals(DroneIcons.Sign.FLOWN, DroneIcons.of(MapView.Kind.ACTIVE, true, false, false));
        assertEquals(DroneIcons.Sign.ARMED, DroneIcons.of(MapView.Kind.ACTIVE, false, true, false));
        assertEquals(DroneIcons.Sign.FOLLOWER, DroneIcons.of(MapView.Kind.ACTIVE, false, true, true), "a follower is armed with no pilot too");
        assertEquals(DroneIcons.Sign.STANDBY, DroneIcons.of(MapView.Kind.STANDBY, false, false, false));
        assertEquals(DroneIcons.Sign.SLEEP, DroneIcons.of(MapView.Kind.ASLEEP, false, false, false));
        assertEquals(DroneIcons.Sign.OVERWATCH, DroneIcons.of(MapView.Kind.OVERWATCH, false, false, false));
        assertEquals(DroneIcons.Sign.UNKNOWN, DroneIcons.of(MapView.Kind.UNKNOWN, false, false, false));
        assertEquals(DroneIcons.Sign.LOST, DroneIcons.of(MapView.Kind.LOST, false, false, false));
        assertEquals(DroneIcons.Sign.OOA, DroneIcons.of(MapView.Kind.OUT_OF_ACTION, false, false, false));
    }

    @Test
    void theBadgesSitInTheirCorners() {
        for (DroneIcons.Badge b : DroneIcons.Badge.values()) {
            BufferedImage img = paint(g -> DroneIcons.paintBadge(g, b, 40, 40, 1));
            double[] slot = b.slot();
            Rectangle2D box = new Rectangle2D.Double(40 + slot[0] - 6, 40 + slot[1] - 6, 12, 12);
            for (int y = 0; y < 80; y++) {
                for (int x = 0; x < 80; x++) {
                    if ((img.getRGB(x, y) >>> 24) > 100) assertTrue(box.contains(x + 0.5, y + 0.5), b + " drawn at " + x + "," + y);
                }
            }
        }
        // CHECK-IN OVERDUE and LISTENING share a corner: overdue wins
        int both = DroneIcons.Badge.OVERDUE.bit() | DroneIcons.Badge.LISTENING.bit();
        BufferedImage two = paint(g -> DroneIcons.paintBadges(g, both, 40, 40, 1));
        BufferedImage overdue = paint(g -> DroneIcons.paintBadge(g, DroneIcons.Badge.OVERDUE, 40, 40, 1));
        for (int y = 0; y < 80; y++) for (int x = 0; x < 80; x++) assertEquals(overdue.getRGB(x, y), two.getRGB(x, y));
    }

    @Test
    void theBadgeDataFromAFleetCard() {
        FleetCards.Card c = new FleetCards.Card("MobileAlpha", false, MapView.Kind.ASLEEP, "ASLEEP", 3.9, 1000, 80, false, 60_000, 2, 5000,
                3, 3, 10, 0, 0, 250, 20, null, null, -1, false);
        assertEquals(0, FleetCards.badges(c));
        assertTrue(FleetCards.lowBattery(new FleetCards.Card("MobileAlpha", false, MapView.Kind.ASLEEP, "ASLEEP", 3.15, 1000, 80, false,
                60_000, 2, 5000, 3, 3, 10, 0, 0, 250, 20, null, null, -1, false)), "the pack at 3.15 V a cell");
        assertTrue(FleetCards.lowBattery(new FleetCards.Card("MobileAlpha", false, MapView.Kind.ASLEEP, "ASLEEP", 3.9, 1000, 12, false,
                60_000, 2, 5000, 3, 3, 10, 0, 0, 250, 20, null, null, -1, false)), "the phone at 12 %");
        assertFalse(FleetCards.lowBattery(new FleetCards.Card("MobileAlpha", false, MapView.Kind.ASLEEP, "ASLEEP", 3.9, 1000, 12, true,
                60_000, 2, 5000, 3, 3, 10, 0, 0, 250, 20, null, null, -1, false)), "charging: not low");
        assertEquals(DroneIcons.Badge.OVERDUE.bit(), FleetCards.badges(c.withOverdue(true)));
        assertTrue(c.withOverdue(true).withReserve(true).withFlight(10, "X").withFc("ARDU").overdue(), "kept through the other with-steps");
        FleetCards.Card listening = new FleetCards.Card("MobileAlpha", true, MapView.Kind.OVERWATCH, "OVERWATCH", 3.9, 1000, 80, false,
                FleetCards.LISTENING, 2, 5000, 3, 3, 10, 0, 0, 250, 20, null, null, -1, false).withReserve(true);
        assertEquals(DroneIcons.Badge.LISTENING.bit() | DroneIcons.Badge.VIRTUAL.bit() | DroneIcons.Badge.LAUNCH.bit(), FleetCards.badges(listening));
        assertEquals(DroneIcons.Sign.ARMED, FleetCards.sign(new FleetCards.Card("MobileAlpha", false, MapView.Kind.ACTIVE, FleetCards.ARMED_NO_PILOT,
                3.9, 1000, 80, false, -1, 0, 5000, 3, 3, 10, 0, 0, 250, 20, null, null, -1, false)));
    }

    /** 2026-11-24, the pilot: "change the colour of followers when outside of the formation". */
    @Test
    void aFollowerOutOfItsPlaceChangesColour() {
        assertEquals(0, DroneIcons.followerFlags("IN GROUP"));
        assertEquals(0, DroneIcons.followerFlags("HOLDING"));
        assertEquals(0, DroneIcons.followerFlags(null));
        for (String w : new String[]{"CATCHING UP", "ON THE WAY", "LEAVING", "LANDING"}) {
            assertEquals(DroneIcons.FOLLOWER_AWAY, DroneIcons.followerFlags(w), w);
            assertEquals(DroneIcons.AMBER, DroneIcons.followerColor(DroneIcons.followerFlags(w)), w + ": amber, never yellow");
        }
        for (String w : new String[]{"LOST", "GNSS LOST", "GONE"}) {
            assertEquals(DroneIcons.Sign.LOST.color(), DroneIcons.followerColor(DroneIcons.followerFlags(w)), w + ": the LOST red");
        }
        assertNull(DroneIcons.followerColor(0), "in its place: its own light blue");
        // the flags never read as a badge
        for (DroneIcons.Badge b : DroneIcons.Badge.values()) assertEquals(0, b.bit() & (DroneIcons.FOLLOWER_AWAY | DroneIcons.FOLLOWER_LOST));
        // FLEET's row: the follower sign in the state's colour
        FleetCards.Card f = new FleetCards.Card("MobileAlpha", false, MapView.Kind.ACTIVE, "ACTIVE", 3.9, 1000, 80, false, -1, 0, 5000,
                3, 3, 10, 0, 0, 250, 20, null, null, -1, false).withFollower(true);
        assertEquals(DroneIcons.Sign.FOLLOWER, FleetCards.sign(f));
        assertNull(FleetCards.signColor(f.withFlight(60, "IN GROUP")));
        assertEquals(DroneIcons.AMBER, FleetCards.signColor(f.withFlight(60, "CATCHING UP")));
        assertTrue(f.withReserve(true).withOverdue(true).withFlight(1, "X").follower(), "kept through the other with-steps");
        // and drawn so: a follower in yellow is not one in blue
        BufferedImage blue = paint(g -> DroneIcons.paintSign(g, DroneIcons.Sign.FOLLOWER, 40, 40, 1, Double.NaN));
        BufferedImage yellow = paint(g -> DroneIcons.paintSign(g, DroneIcons.Sign.FOLLOWER, 40, 40, 1, Double.NaN, DroneIcons.AMBER));
        int differ = 0;
        for (int y = 0; y < 80; y++) for (int x = 0; x < 80; x++) if (blue.getRGB(x, y) != yellow.getRGB(x, y)) differ++;
        assertTrue(differ > 60, differ + " px");
    }

    @Test
    void theRowsHeightAndStateColumns() {
        assertEquals("62 M", FleetManagementPanel.heightText(61.6));
        assertEquals("-", FleetManagementPanel.heightText(Double.NaN));
        FleetCards.Card c = new FleetCards.Card("MobileAlpha", false, MapView.Kind.ACTIVE, "ACTIVE", 3.9, 1000, 80, false, -1, 0, 5000,
                3, 3, 10, 0, 0, 250, 20, null, null, -1, false);
        assertNull(FleetManagementPanel.flightTip(c), "neither: no tooltip");
        assertEquals("Alpha  40 M  HOLDING AT 40 M", FleetManagementPanel.flightTip(c.withFlight(40, "HOLDING AT 40 M")));
        assertTrue(FleetManagementPanel.STATE_ROOM >= 70, "room for CATCHING UP and the like: " + FleetManagementPanel.STATE_ROOM);
        assertTrue(FleetManagementPanel.nameRoom(false, false) >= 60, "a short name's room");
    }

    /** 2026-11-24, the pilot: "Remove the frame around the blue arrow icon". */
    @Test
    void theFlownArrowHasNoFrame() {
        // the frame's corners sat at +-11.5 units: nothing drawn there now
        BufferedImage flown = paint(g -> DroneIcons.paintSign(g, DroneIcons.Sign.FLOWN, 40, 40, 1, 0));
        assertEquals(0, flown.getRGB(40 - 11, 40 - 11) >>> 24, "no frame corner top left");
        assertEquals(0, flown.getRGB(40 + 11, 40 + 11) >>> 24, "no frame corner bottom right");
    }

    /** The second SIGNAL zip: AUTOPILOT signs (magenta arrow, the mode's chip in the tail) by the ArduPilot mode. */
    @Test
    void theAutopilotSignsByMode() {
        assertEquals(DroneIcons.AP_GUIDED, DroneIcons.apCodeOf(4));
        assertEquals(DroneIcons.AP_GUIDED, DroneIcons.apCodeOf(20));
        assertEquals(DroneIcons.AP_RTL, DroneIcons.apCodeOf(6));
        assertEquals(DroneIcons.AP_RTL, DroneIcons.apCodeOf(21));
        assertEquals(DroneIcons.AP_RTL, DroneIcons.apCodeOf(27));
        assertEquals(DroneIcons.AP_LAND, DroneIcons.apCodeOf(9));
        assertEquals(DroneIcons.AP_LOITER, DroneIcons.apCodeOf(5));
        assertEquals(DroneIcons.AP_LOITER, DroneIcons.apCodeOf(17));
        assertEquals(DroneIcons.AP_TAKEOFF, DroneIcons.apCodeOf(18));
        assertEquals(DroneIcons.AP_OTHER, DroneIcons.apCodeOf(3), "AUTO: a mission");
        assertEquals(DroneIcons.AP_NONE, DroneIcons.apCodeOf(-1), "not known: none (ARMED - NO PILOT)");
        for (int code = 1; code <= DroneIcons.AP_LAND; code++) {
            DroneIcons.Sign s = DroneIcons.autopilotSign(DroneIcons.apBits(code));
            assertNotNull(s);
            assertTrue(s.autopilot() && s.turns());
            assertEquals(DroneIcons.MAGENTA, s.color());
            assertTrue(ink(paint(g -> DroneIcons.paintSign(g, s, 40, 40, 1, 45))) > 150, s + " paints");
        }
        assertNull(DroneIcons.autopilotSign(0));
        // the badge bits stay apart from the AUTOPILOT code
        assertEquals(0, DroneIcons.apBits(DroneIcons.AP_RTL) & 0xff);
    }

    @Test
    void theMapPicksTheAutopilotSign() {
        int rtl = DroneIcons.apBits(DroneIcons.AP_RTL), takeoff = DroneIcons.apBits(DroneIcons.AP_TAKEOFF);
        // armed, nobody flies it, in RTL: the RTL sign
        assertEquals(DroneIcons.Sign.AP_RTL, new MapView.NetDrone("D", 0, 0, "", MapView.Kind.ACTIVE, false, null, null, 0, false, false, false, true, rtl).sign());
        // mode not known: ARMED - NO PILOT
        assertEquals(DroneIcons.Sign.ARMED, new MapView.NetDrone("D", 0, 0, "", MapView.Kind.ACTIVE, false, null, null, 0, false, false, false, true, 0).sign());
        // a follower stays a follower, the drone flown here stays flown
        assertEquals(DroneIcons.Sign.FOLLOWER, new MapView.NetDrone("D", 0, 0, "", MapView.Kind.ACTIVE, false, null, null, 0, false, false, true, true, rtl).sign());
        assertEquals(DroneIcons.Sign.FLOWN, new MapView.NetDrone("D", 0, 0, "", MapView.Kind.ACTIVE, true, null, null, 0, false, false, false, false, rtl).sign());
        // called / autolaunched: TAKEOFF at once - also on the ground, also asleep (woken for it)
        assertEquals(DroneIcons.Sign.AP_TAKEOFF, new MapView.NetDrone("D", 0, 0, "", MapView.Kind.ACTIVE, false, null, null, 0, false, true, false, false, takeoff).sign());
        assertEquals(DroneIcons.Sign.AP_TAKEOFF, new MapView.NetDrone("D", 0, 0, "", MapView.Kind.OVERWATCH, false, null, null, 0, false, true, false, false, takeoff).sign());
        assertEquals(DroneIcons.Sign.LOST, new MapView.NetDrone("D", 0, 0, "", MapView.Kind.LOST, false, null, null, 0, false, true, false, false, takeoff).sign());
    }

    /** The phone's flight block (heading, mode) after the name reply's status: written and read back; an older phone's none. */
    @Test
    void theFlightBlockRoundTrips() throws Exception {
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        new de.droiddrone.common.FleetProtocol.Flight(273.4, 6).writeTo(new java.io.DataOutputStream(b));
        de.droiddrone.common.FleetProtocol.Flight f = de.droiddrone.common.FleetProtocol.Flight.readFrom(
                new java.io.DataInputStream(new java.io.ByteArrayInputStream(b.toByteArray())));
        assertEquals(273.4, f.headingDeg(), 0.05);
        assertEquals(6, f.mode());
        assertSame(de.droiddrone.common.FleetProtocol.Flight.NONE, de.droiddrone.common.FleetProtocol.Flight.readFrom(
                new java.io.DataInputStream(new java.io.ByteArrayInputStream(new byte[0]))), "an older phone: none");
        b.reset();
        de.droiddrone.common.FleetProtocol.Flight.NONE.writeTo(new java.io.DataOutputStream(b));
        f = de.droiddrone.common.FleetProtocol.Flight.readFrom(new java.io.DataInputStream(new java.io.ByteArrayInputStream(b.toByteArray())));
        assertTrue(Double.isNaN(f.headingDeg()));
        assertEquals(-1, f.mode());
    }
}
