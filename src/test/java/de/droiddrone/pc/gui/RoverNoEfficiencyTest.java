package de.droiddrone.pc.gui;

import de.droiddrone.pc.ArduVehicle;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverOsdElement;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 7, the pilot after driving the round 5+6 window on the real rover: "remove the mah/km on rover". Round 4 took
 * mAh/km off a ground vehicle's layout (OsdLayout.FLYING_ONLY), but the window only draws that layout while the LINK
 * says "ground vehicle" (ControlLink.isGroundVehicle: its FC's kind is ROVER). A rover's link has no FC kind before the
 * rover's first FcInfo (its Pixhawk not heard yet) and again after 60 s without link (ControlLink forgets the FC: the
 * pilot's log of 3 Dec, 02:14:14 "No link for 60 s: FC state is re-read on reconnect." to 02:20:32) - the window drew a
 * drone's OSD then, with the pilot's own line osd.efficiency=on: mAh/km on a rover. A drone keeps its mAh/km.
 */
class RoverNoEfficiencyTest {
    /** The pilot's saved line for mAh/km (his layout of 2 Dec 22:32): on, under the battery. */
    static OsdLayout pilots() {
        return OsdLayout.load(Map.of("osd.efficiency", "on,0.01406,0.18889")::get);
    }

    static RoverWire.State heard() {
        RoverWire.State s = new RoverWire.State();
        s.flags = RoverWire.FLAG_FC_LINK;
        return s;
    }

    /** The view painted once, offscreen, as the window paints it (the OSD editor's sample figures: a pack and a GPS). */
    static VideoView painted(boolean linkSaysGround, boolean roverKindUnknown, RoverWire.State state) {
        VideoView view = new VideoView();
        view.setSize(1280, 720);
        view.setOsdLayout(pilots());
        OsdPreview preview = new OsdPreview();
        view.setOsdSource(preview::data);
        view.setRover(() -> linkSaysGround, () -> state); // MainWindow: the link's isGroundVehicle and its ROVER_STATE
        view.setRoverKindUnknown(() -> roverKindUnknown); // MainWindow: the link's vehicle() is null
        BufferedImage screen = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = screen.createGraphics();
        view.paintComponent(g);
        g.dispose();
        return view;
    }

    @Test
    void theCauseARoversLinkWithoutItsFcKindIsNoGroundVehicleByTheLink() {
        // ControlLink.vehicle() = ArduVehicle.resolve(fcInfo, roverHint); isGroundVehicle() = vehicle() == ROVER
        assertNull(ArduVehicle.resolve(null, true), "a rover's link (its name or version), no FC kind: not known");
        assertEquals(ArduVehicle.COPTER, ArduVehicle.resolve(null, false), "a drone's link with nothing known: a copter, as before");
    }

    @Test
    void thePilotsCaseTheWindowDrawsNoEfficiencyWhileTheLinkHasForgottenTheRoversKind() {
        VideoView view = painted(false, true, heard());
        OsdLayout drawn = view.paintedLayout();
        assertNotNull(drawn, "the OSD was drawn");
        assertFalse(drawn.isOn(OsdElement.EFFICIENCY), "no mAh/km on a rover whose link forgot its FC");
        assertTrue(drawn.ground(), "a ground vehicle's layout: the rover's own elements, its warnings box");
        assertFalse(view.shownLayout().isOn(OsdElement.EFFICIENCY), "nor on the STILL's and the recording's copies");
        assertNotNull(view.roverOverlayNow(), "the rover's own layers for the copies too");
        assertTrue(pilots().isOn(OsdElement.EFFICIENCY), "his own layout keeps the line (a drone uses it)");
    }

    @Test
    void beforeTheRoversFirstFcInfoToo() {
        VideoView view = painted(false, true, null); // its name or version says rover, nothing more yet
        assertFalse(view.paintedLayout().isOn(OsdElement.EFFICIENCY));
        assertTrue(view.paintedLayout().ground());
    }

    @Test
    void aDroneKeepsItsEfficiencyExactlyAsBefore() {
        VideoView drone = painted(false, false, null);
        assertTrue(drone.paintedLayout().isOn(OsdElement.EFFICIENCY), "a drone: mAh/km as the pilot set it");
        assertFalse(drone.paintedLayout().ground());
        assertSame(drone.getOsdLayout(), drone.paintedLayout(), "the pilot's own layout, the same object as before");
        assertSame(drone.getOsdLayout(), drone.shownLayout());
        assertNull(drone.roverOverlayNow());
    }

    @Test
    void aRoverWhoseLinkSaysGroundAsBefore() {
        VideoView rover = painted(true, false, heard());
        assertFalse(rover.paintedLayout().isOn(OsdElement.EFFICIENCY));
        assertTrue(rover.paintedLayout().ground());
    }

    /**
     * The OSD's driving (RoverOsd.current: the warnings box's NOT ARMED, its link-loss countdown) stays with a rover whose
     * link forgot its kind: a rover's state came in on this link. A drone's driving (the window builds one for every
     * link it pilots) never.
     */
    @Test
    void theOsdKeepsTheRoversDrivingWhileItsKindIsForgotten() {
        RoverDriving rover = RoverLinkDownDisconnectTest.drivingAsTheWindowBuildsIt(false); // the link: no FC kind now
        assertNull(RoverPanel.osdDriving(rover), "nothing heard on this link yet");
        rover.drive().onRoverState(RoverLinkDownDisconnectTest.last(RoverDriveWire.WAIT_NEVER));
        assertSame(rover, RoverPanel.osdDriving(rover), "a rover's state came on this link: still the rover's OSD");
        RoverDriving ground = RoverLinkDownDisconnectTest.drivingAsTheWindowBuildsIt(true);
        assertSame(ground, RoverPanel.osdDriving(ground), "the link says ground: as before");
        assertNull(RoverPanel.osdDriving(RoverLinkDownDisconnectTest.drivingAsTheWindowBuildsIt(false)), "a drone's: none");
        assertNull(RoverPanel.osdDriving(null));
    }

    /** With no driving in the OSD's context (a watcher), the warnings box still says LINK LOST: the base OSD's own lines. */
    @Test
    void theWarningsBoxSaysLinkLostAlsoWithoutADriving() {
        Rectangle p = new Rectangle(0, 0, 1280, 720);
        RoverOsdElement box = RoverDriveElements.warnings();
        Rectangle2D at = RoverOsdItems.boxIn(p, OsdLayout.forGround(OsdLayout.defaults()), RoverDriveElements.WARNINGS);
        List<String[]> was = OsdRenderer.groundWarningsNow;
        try {
            OsdRenderer.groundWarningsNow = List.<String[]>of(new String[]{"LINK LOST", "red"});
            BufferedImage img = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = img.createGraphics();
            box.painter().paint(g, at, new RoverOsdElement.Context(null, heard(), null, false, false, 0, p));
            g.dispose();
            assertTrue(lit(img, at) > 200, "LINK LOST in the box: " + lit(img, at));
            OsdRenderer.groundWarningsNow = null; // none published (no ground frame yet): nothing, no error
            BufferedImage none = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_ARGB);
            Graphics2D n = none.createGraphics();
            box.painter().paint(n, at, new RoverOsdElement.Context(null, heard(), null, false, false, 0, p));
            n.dispose();
            assertEquals(0, lit(none, at));
        } finally {
            OsdRenderer.groundWarningsNow = was;
        }
    }

    static int lit(BufferedImage img, Rectangle2D r) {
        int n = 0;
        Rectangle b = r.getBounds().intersection(new Rectangle(0, 0, img.getWidth(), img.getHeight()));
        for (int y = b.y; y < b.y + b.height; y++)
            for (int x = b.x; x < b.x + b.width; x++) if ((img.getRGB(x, y) >>> 24) > 16) n++;
        return n;
    }
}
