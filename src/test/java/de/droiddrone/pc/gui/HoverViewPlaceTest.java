package de.droiddrone.pc.gui;

import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.map.TileCache;
import de.droiddrone.testing.Waits;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.JPopupMenu;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-26 (Q-90), the pilot: "When hovering over a drone in the map have the minivideoplayer pop out and have the
 * bottom left corner of the video be closest to the drone, the reason for this is so that the window is not above the
 * menu that appears when right clicking". The hover view stood with its top left 18 px down and right of the cursor -
 * where the right-click menu opens. Now it stands up and to the right of the drone's sign, over its detailed tag; at
 * the right edge it slides left, at the top edge it goes to the drone's left - never under the sign's right, where the
 * menu opens. A menu that comes over it all the same (lifted onto the screen at its bottom) moves it off.
 */
class HoverViewPlaceTest {
    /** About the hover view's size: its 320 x 180 picture under its strip, in a line border. */
    private static final Dimension VIEW = new Dimension(322, 206);
    /** A screen's room, the task bar left out. */
    private static final Rectangle SCREEN = new Rectangle(0, 0, 1920, 1040);
    private static final int REACH = MapView.HOVER_PX, GAP = DroneViewWindow.HOVER_GAP;

    @TempDir
    Path dir;

    private static FontMetrics metrics() {
        return new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB).createGraphics().getFontMetrics(Theme.headingFont(11f));
    }

    private static List<Point> corners(Rectangle r) {
        return List.of(new Point(r.x, r.y), new Point(r.x + r.width, r.y), new Point(r.x + r.width, r.y + r.height),
                new Point(r.x, r.y + r.height));
    }

    private static void move(MapView map, int x, int y) {
        map.dispatchEvent(new MouseEvent(map, MouseEvent.MOUSE_MOVED, 0, 0, x, y, 0, false, MouseEvent.NOBUTTON));
    }

    private static MapView.NetDrone drone(MapView map, int x, int y, String state, MapView.Kind kind) {
        double[] at = map.toLatLon(x, y);
        return new MapView.NetDrone("MobileAlpha", at[0], at[1], state, kind, false, null);
    }

    @Test
    void theVideosBottomLeftCornerIsNextToTheDroneUpAndRight() {
        Point sign = new Point(800, 500);
        Rectangle r = DroneViewWindow.hoverBounds(sign, null, VIEW, SCREEN);
        assertEquals(new Rectangle(sign.x + REACH + GAP, sign.y - REACH - GAP - VIEW.height, VIEW.width, VIEW.height), r,
                "its bottom left a gap up and right of the sign's reach");
        Point bottomLeft = new Point(r.x, r.y + r.height);
        for (Point c : corners(r)) assertTrue(bottomLeft.distance(sign) <= c.distance(sign), "the bottom left is nearest: " + c);
        assertTrue(bottomLeft.distance(sign) < 40, "a small gap: " + bottomLeft.distance(sign));
        assertTrue(r.x > sign.x && r.y + r.height < sign.y, "up and to the right, not down and right of the cursor as before");
    }

    @Test
    void theVideoStandsOverTheDetailedTag() {
        FontMetrics fm = metrics();
        Point sign = new Point(800, 500);
        Rectangle tag = MapView.detailTag(fm, sign.x, sign.y, "Drone Alpha", "OVERWATCH - SEES 2 PEOPLE", SCREEN.width);
        assertTrue(tag.x > sign.x, "the tag right of its sign");
        Rectangle r = DroneViewWindow.hoverBounds(sign, tag, VIEW, SCREEN);
        assertFalse(r.intersects(tag), "the tag stays in sight: " + r + " / " + tag);
        assertEquals(Math.min(sign.y - REACH, tag.y) - GAP, r.y + r.height, "just over the tag");
        assertEquals(sign.x + REACH + GAP, r.x, "its left edge as without a tag: above it, not beside");
        // near the right edge the tag stands left of its sign; the view slides left over both
        Point edge = new Point(SCREEN.width - 10, 500);
        Rectangle left = MapView.detailTag(fm, edge.x, edge.y, "Drone Alpha", "STANDBY", SCREEN.width);
        assertTrue(left.x + left.width < edge.x, "the tag on the left there");
        Rectangle e = DroneViewWindow.hoverBounds(edge, left, VIEW, SCREEN);
        assertFalse(e.intersects(left));
        assertEquals(SCREEN.width, e.x + e.width);
        assertTrue(e.y + e.height <= left.y - GAP);
    }

    @Test
    void atTheRightEdgeItSlidesLeftStillOverTheDrone() {
        Rectangle map = new Rectangle(100, 80, 1200, 700);
        Point sign = new Point(map.x + map.width - 30, 400);
        Rectangle r = DroneViewWindow.hoverBounds(sign, null, VIEW, map);
        assertEquals(map.x + map.width, r.x + r.width, "slid left as far as needed, no further");
        assertEquals(sign.y - REACH - GAP, r.y + r.height, "still over the drone: not flipped under it");
        assertTrue(map.contains(r));
    }

    @Test
    void atTheTopEdgeItGoesLeftOfTheDroneNeverUnderItsRight() {
        Rectangle map = new Rectangle(100, 80, 1200, 700);
        Point sign = new Point(700, map.y + 60);
        Rectangle r = DroneViewWindow.hoverBounds(sign, null, VIEW, map);
        assertEquals(map.y, r.y, "slid down only as far as needed");
        assertEquals(sign.x - REACH - GAP, r.x + r.width, "beside the drone, on its left");
        assertTrue(map.contains(r));
        // the top right corner: left of the tag, which stands left of its sign there
        Point corner = new Point(map.x + map.width - 20, map.y + 40);
        Rectangle tag = MapView.detailTag(metrics(), corner.x - map.x, corner.y - map.y, "Drone Alpha", "DEEP SLEEP", map.width);
        tag.translate(map.x, map.y);
        Rectangle c = DroneViewWindow.hoverBounds(corner, tag, VIEW, map);
        assertEquals(tag.x - GAP, c.x + c.width);
        assertEquals(map.y, c.y);
        assertFalse(c.intersects(tag));
        assertTrue(map.contains(c));
    }

    @Test
    void inTheBottomLeftOfTheScreenItStaysOnTheScreenAndOffTheMenu() {
        Point sign = new Point(30, SCREEN.height - 20);
        Rectangle r = DroneViewWindow.hoverBounds(sign, null, VIEW, SCREEN);
        assertEquals(new Point(sign.x + REACH + GAP, sign.y - REACH - GAP), new Point(r.x, r.y + r.height), "room up and right: as anywhere");
        assertTrue(SCREEN.contains(r));
        // a menu can't go down from the cursor there: JPopupMenu lifts it onto the screen - over the view's place
        Rectangle menu = MapView.menuArea(new Point(sign.x + 5, sign.y + 3), new Dimension(260, 220), SCREEN);
        assertEquals(SCREEN.height, menu.y + menu.height, "lifted onto the screen");
        assertEquals(sign.x + 5, menu.x);
        assertTrue(menu.intersects(r), "it would cover the view");
        Rectangle moved = DroneViewWindow.clearOf(r, menu, SCREEN);
        assertNotNull(moved);
        assertFalse(moved.intersects(menu), "the view moves off it");
        assertEquals(menu.y - GAP, moved.y + moved.height, "up, just over it");
        assertEquals(r.x, moved.x, "that one way only");
        assertTrue(SCREEN.contains(moved));
    }

    @Test
    void aMenuMovesTheViewOnlyWhenItWouldCoverItAndClosesItWhereThereIsNoRoom() {
        Rectangle view = new Rectangle(500, 300, VIEW.width, VIEW.height);
        Rectangle far = new Rectangle(1200, 700, 200, 200);
        assertEquals(view, DroneViewWindow.clearOf(view, far, SCREEN), "clear already: stays");
        // no room over the menu: left of it
        Rectangle high = new Rectangle(600, 40, 200, 300);
        Rectangle left = DroneViewWindow.clearOf(new Rectangle(500, 0, VIEW.width, VIEW.height), high, SCREEN);
        assertEquals(new Rectangle(600 - GAP - VIEW.width, 0, VIEW.width, VIEW.height), left);
        assertNull(DroneViewWindow.clearOf(view, new Rectangle(0, 0, SCREEN.width, SCREEN.height), SCREEN), "nowhere: it goes");
        // JPopupMenu's own moves: left at the right edge, up at the bottom, never past the top or left
        assertEquals(new Rectangle(100, 200, 260, 220), MapView.menuArea(new Point(100, 200), new Dimension(260, 220), SCREEN));
        assertEquals(new Rectangle(SCREEN.width - 260, 200, 260, 220), MapView.menuArea(new Point(1900, 200), new Dimension(260, 220), SCREEN));
        assertEquals(new Rectangle(5, 0, 260, 2000), MapView.menuArea(new Point(5, 5), new Dimension(260, 2000), SCREEN));
        assertEquals(new Rectangle(1900, 1030, 260, 220), MapView.menuArea(new Point(1900, 1030), new Dimension(260, 220), null));
    }

    /**
     * The map's own right-click menu (its preferred size, and a long one besides), opened at any point of the drone's
     * sign the cursor may be on, down and to the right: never under the view - in the middle, at the right and top edges,
     * in a top right corner and the bottom left. Nor is the detailed tag.
     */
    @Test
    void theRightClickMenuAtTheCursorIsNeverUnderTheVideo() {
        MapView map = new MapView(new TileCache(dir, "test", false));
        map.setSize(1280, 720);
        int[][] places = {{640, 360}, {1265, 360}, {640, 30}, {1265, 30}, {20, 700}};
        for (int[] p : places) {
            map.setNetDrones(List.of(drone(map, p[0], p[1], "STANDBY", MapView.Kind.STANDBY)), (n, b) -> { });
            MapView.Hover h = map.hoverOf("MobileAlpha");
            assertNotNull(h, "on the map at " + p[0] + ", " + p[1]);
            assertEquals(new Point(p[0], p[1]), h.sign());
            assertEquals(new Rectangle(0, 0, 1280, 720), h.room(), "no window here: the map's own place");
            Rectangle view = DroneViewWindow.hoverBounds(h.sign(), h.tag(), VIEW, h.room());
            String where = " (drone at " + p[0] + ", " + p[1] + ": view " + view + ")";
            assertTrue(h.room().contains(view), "inside the map" + where);
            assertFalse(view.intersects(h.tag()), "the detailed tag in sight" + where);
            JPopupMenu menu = map.menu(p[0], p[1]);
            Dimension size = menu.getPreferredSize();
            assertTrue(menu.getComponentCount() > 0 && size.width > 0 && size.height > 0, "a menu: " + size);
            for (Dimension s : List.of(size, new Dimension(380, 480))) {
                for (int dx = -REACH; dx <= REACH; dx++) {
                    for (int dy = -REACH; dy <= REACH; dy++) {
                        if (dx * dx + dy * dy > REACH * REACH) continue; // off the sign: no longer hovered
                        Rectangle m = new Rectangle(p[0] + dx, p[1] + dy, s.width, s.height);
                        assertFalse(view.intersects(m), "the menu at " + (p[0] + dx) + ", " + (p[1] + dy) + " under the view" + where);
                    }
                }
            }
        }
    }

    /**
     * The hover tells where the sign's middle and its tag are, not the point the cursor came onto the sign at (the view
     * went 18 px down and right of that); the view placed by it clears the tag as painted.
     */
    @Test
    void theHoverTellsWhereTheSignAndItsTagStand() throws Exception {
        MapView map = new MapView(new TileCache(dir, "test", false));
        map.setSize(800, 500);
        map.setNetDrones(List.of(drone(map, 300, 250, "OVERWATCH", MapView.Kind.OVERWATCH)), (n, b) -> { });
        List<MapView.Hover> told = new CopyOnWriteArrayList<>();
        map.setOnHoverDrone(h -> {
            if (h != null) told.add(h);
        });
        move(map, 309, 257); // on its sign, 11 px off its middle
        assertTrue(Waits.until(() -> !told.isEmpty(), 5000), "told of the hover after HOVER_MS");
        MapView.Hover h = told.get(0);
        assertEquals("MobileAlpha", h.name());
        assertEquals(new Point(300, 250), h.sign(), "the sign's middle, not the cursor");
        map.snapshot(800, 500); // painted: its tag
        Rectangle painted = map.tagArea();
        assertNotNull(painted);
        assertEquals(painted.y, h.tag().y, 2, "the tag where it is painted: " + painted + " / " + h.tag());
        Rectangle view = DroneViewWindow.hoverBounds(h.sign(), h.tag(), VIEW, h.room());
        assertFalse(view.intersects(painted), "clear of the painted tag: " + view + " / " + painted);
        assertTrue(view.y + view.height < 250 && view.x > 300, "up and to the right of the drone: " + view);
    }

    @Test
    void itGrowsOutOfItsCornerNearestTheDrone() {
        Point sign = new Point(800, 500);
        Rectangle full = DroneViewWindow.hoverBounds(sign, null, VIEW, SCREEN);
        Rectangle first = DroneViewWindow.growing(full, sign, 0, 64, 41);
        assertEquals(new Rectangle(full.x, full.y + full.height - 41, 64, 41), first, "from its bottom left");
        Rectangle mid = DroneViewWindow.growing(full, sign, DroneViewWindow.easeOut(0.5), 64, 41);
        assertEquals(full.x, mid.x);
        assertEquals(full.y + full.height, mid.y + mid.height, "its bottom left stays where it is");
        assertTrue(mid.width > 64 && mid.width < full.width, "on its way: " + mid);
        assertEquals(full, DroneViewWindow.growing(full, sign, 1, 64, 41), "in full");
        // on the drone's left (the top edge): out of its top right, next to the drone
        Point top = new Point(800, 40);
        Rectangle left = DroneViewWindow.hoverBounds(top, null, VIEW, SCREEN);
        Rectangle l0 = DroneViewWindow.growing(left, top, 0, 64, 41);
        assertEquals(new Rectangle(left.x + left.width - 64, left.y, 64, 41), l0);
    }

    /**
     * Q-1 / Q-14 / Q-15 (the pilot's answers) hold with the view popping out by itself: a resting drone's hover asks
     * it for no video - its stored picture only, VIEW for live - so a hover wakes no phone. A live drone's streams as
     * before.
     */
    @Test
    void aRestingDronesHoverAsksNoWake() {
        InetSocketAddress phone = new InetSocketAddress(InetAddress.getLoopbackAddress(), 8443);
        for (int mode : new int[]{ControlLink.POWER_STANDBY, ControlLink.POWER_DEEP_SLEEP, ControlLink.POWER_OVERWATCH}) {
            assertTrue(DroneViewWindow.restingMode(mode));
            assertFalse(DroneViewWindow.streamsAtOnce(phone, DroneViewWindow.restingMode(mode)), "Q-1: mode " + mode + " not woken by a hover");
        }
        assertTrue(DroneViewWindow.streamsAtOnce(phone, DroneViewWindow.restingMode(ControlLink.POWER_NORMAL)), "a live drone: its video");
        assertFalse(DroneViewWindow.streamsAtOnce(null, false), "no address: its picture alone");
    }
}
