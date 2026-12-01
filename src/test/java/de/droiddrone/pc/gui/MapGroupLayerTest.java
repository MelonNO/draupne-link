package de.droiddrone.pc.gui;

import de.droiddrone.common.group.GeoLocal;
import de.droiddrone.pc.air.AirParams;
import de.droiddrone.pc.air.GroupLink;
import de.droiddrone.pc.air.V2;
import de.droiddrone.pc.air.Wedge;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.Shape;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Fleet PRD GU-3 / G4, 2026-11-25 WEDGE (Q-43, Q-45): the group on the map is the wedge's hull, turned with the group,
 * and the keep-out zone and the leash are that outline pushed outward - no longer squares fixed to the compass.
 */
class MapGroupLayerTest {
    static final double LAT = MirrorCodecTest.LAT, LON = MirrorCodecTest.LON;

    private static MapProjection proj(double zoom) {
        return MapProjection.of(LAT, LON, zoom, 19, 800, 600);
    }

    /** Where a point of the wedge's own frame is drawn, the wedge pointing this way. */
    private static Point2D screen(MapProjection proj, V2 local, double headingDeg) {
        V2 at = Wedge.toWorld(local, headingDeg);
        double[] ll = GeoLocal.offset(LAT, LON, at.e(), at.n());
        return proj.toScreen(ll[0], ll[1]);
    }

    /** A point this many metres past the wedge's point, straight ahead. */
    private static Point2D ahead(MapProjection proj, Wedge w, double headingDeg, double m) {
        return screen(proj, w.at(1).plus(new V2(0, m)), headingDeg);
    }

    @Test
    void theOutlineTurnsWithTheGroupAndTheKeepOutFollowsIt() {
        AirParams d = AirParams.defaults();
        Wedge w = new Wedge(d);
        MapProjection proj = proj(18);
        double mpp = MapGroupLayer.metresPerPixel(proj, LAT);
        Point2D c = proj.toScreen(LAT, LON);
        for (double heading : new double[]{0, 90, 200}) {
            GroupLink.Picture p = MirrorCodecTest.wedge(6, heading);
            Shape hull = MapGroupLayer.hull(p, proj);
            Shape keepOut = MapGroupLayer.around(hull, c, p.keepOutM() / mpp), leash = MapGroupLayer.around(hull, c, p.leashM() / mpp);
            Point2D tip = screen(proj, w.at(1), heading);
            assertTrue(keepOut.contains(tip), heading + ": the point inside the keep-out");
            assertTrue(keepOut.contains(ahead(proj, w, heading, p.keepOutM() - 3)), heading + ": 17 m ahead of the point: kept out");
            assertFalse(keepOut.contains(ahead(proj, w, heading, p.keepOutM() + 3)), heading + ": 23 m ahead: free");
            assertTrue(leash.contains(ahead(proj, w, heading, p.leashM() - 3)), heading + ": inside the leash");
            assertFalse(leash.contains(ahead(proj, w, heading, p.leashM() + 3)), heading + ": past the leash");
            // every place inside the outline it is drawn with
            for (int n = 1; n <= 6; n++) assertTrue(hull.contains(screen(proj, w.at(n), heading)) || hull.intersects(
                    screen(proj, w.at(n), heading).getX() - 1, screen(proj, w.at(n), heading).getY() - 1, 2, 2), "place " + n);
        }
        // pointing east, the point is drawn east of the centre; north, above it
        assertTrue(screen(proj, w.at(1), 90).getX() > c.getX() + 1);
        assertTrue(screen(proj, w.at(1), 0).getY() < c.getY() - 1);
    }

    @Test
    void anOutlineWithoutCornersIsACircleRoundTheCentre() {
        Point2D c = new Point2D.Double(400, 300);
        Shape s = MapGroupLayer.around(null, c, 50);
        assertTrue(s.contains(440, 300));
        assertFalse(s.contains(440, 340));
    }

    @Test
    void theLabelSitsOverTheKeepOutAndTheMouseReachesIt() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            Theme.install();
            MapProjection proj = proj(17);
            GroupLink.Picture p = MirrorCodecTest.wedge(8, 135);
            BufferedImage img = new BufferedImage(800, 600, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = img.createGraphics();
            assertNull(MapGroupLayer.paint(g, p, proj, true, false), "no label while the mouse is elsewhere");
            MapGroupLayer.FloorButtons b = MapGroupLayer.paint(g, p, proj, true, true);
            g.dispose();
            assertNotNull(b);
            double mpp = MapGroupLayer.metresPerPixel(proj, LAT);
            Point2D c = proj.toScreen(LAT, LON);
            Shape keepOut = MapGroupLayer.around(MapGroupLayer.hull(p, proj), c, p.keepOutM() / mpp);
            assertEquals((int) (keepOut.getBounds2D().getMinY() - 20), b.minus().y, "over the keep-out zone, whichever way it points");
            Shape hover = MapGroupLayer.hoverArea(p, proj);
            for (Rectangle r : new Rectangle[]{b.minus(), b.plus(), b.value()}) {
                assertTrue(hover.contains(r.getCenterX(), r.getCenterY()), "the label's buttons inside the hover area");
            }
            assertTrue(hover.contains(c), "the group itself");
        });
    }
}
