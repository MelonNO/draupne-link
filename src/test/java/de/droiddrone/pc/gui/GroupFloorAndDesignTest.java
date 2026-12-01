package de.droiddrone.pc.gui;

import de.droiddrone.pc.air.AirParams;
import de.droiddrone.pc.air.GroupDesign;
import de.droiddrone.pc.air.GroupLink;
import de.droiddrone.pc.map.TileCache;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.SwingUtilities;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Fleet PRD FL-14 (the floor's - / + and a typed value on the group's map label) and FL-9 (the group designer). */
class GroupFloorAndDesignTest {
    static final double LAT = 59.91, LON = 10.73;

    private static GroupLink.Picture picture() {
        // 2026-11-25 WEDGE: a made-up wedge's hull pointing north (the point, the two arms' ends)
        return new GroupLink.Picture(LAT, LON, 0, List.of(new double[]{LAT + 0.0002, LON}, new double[]{LAT - 0.0004, LON - 0.0008},
                new double[]{LAT - 0.0004, LON + 0.0008}), 20, 70, 40, 6, "Lead");
    }

    @Test
    void theFloorFromTheGroupsLabel(@TempDir Path dir) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            Theme.install();
            MapView map = new MapView(new TileCache(dir, "test", false));
            map.setSize(800, 600);
            map.setFollow(false);
            map.centreOn(LAT, LON, 16);
            map.setGroup(picture());
            List<String> did = new ArrayList<>();
            boolean[] mine = {true};
            map.setGroupFloor(new MapView.GroupFloor() {
                public boolean shown() {
                    return mine[0];
                }

                public void step(double deltaM) {
                    did.add("step " + Math.round(deltaM));
                }

                public void typed() {
                    did.add("typed");
                }
            });
            BufferedImage img = new BufferedImage(800, 600, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = img.createGraphics();
            map.paint(g);
            assertNull(map.groupFloorButtons(), "the label (and its buttons) only while the mouse is over the group");
            map.groupHoverForTests(true);
            map.paint(g);
            MapGroupLayer.FloorButtons b = map.groupFloorButtons();
            assertNotNull(b, "the label has its floor buttons");
            assertEquals(0, map.groupFloorAt(center(b.minus())));
            assertEquals(1, map.groupFloorAt(center(b.plus())));
            assertEquals(2, map.groupFloorAt(center(b.value())));
            map.groupFloorClicked(map.groupFloorAt(center(b.minus())));
            map.groupFloorClicked(map.groupFloorAt(center(b.plus())));
            map.groupFloorClicked(map.groupFloorAt(center(b.value())));
            assertEquals(List.of("step -5", "step 5", "typed"), did);

            // a watching PC (or a group not flown from here): no buttons, nothing pressed
            mine[0] = false;
            map.paint(g);
            g.dispose();
            assertNull(map.groupFloorButtons());
            assertEquals(-1, map.groupFloorAt(center(b.minus())));
            map.groupFloorClicked(0);
            assertEquals(3, did.size());
        });
    }

    private static Point center(java.awt.Rectangle r) {
        return new Point(r.x + r.width / 2, r.y + r.height / 2);
    }

    /**
     * AC-2 / E2: the group's layers stand on the highest ground under its area, not on the lead's home ground (which
     * may be a valley far off): a hill under the group lifts the floor; unknown terrain keeps the lead's home.
     */
    @Test
    void theGroundUnderTheGroupIsItsHighest() {
        AirParams p = AirParams.defaults();
        de.droiddrone.pc.route.TerrainSource hill = (lat, lon) -> {
            double e = de.droiddrone.common.group.GeoLocal.east(LAT, LON, lat, lon);
            return e > 40 ? 230 : 180; // a ridge 40 m east of the group's centre, inside its keep-out
        };
        assertEquals(230, FleetOps.groupGround(hill, p, LAT, LON, 120), 1e-9);
        assertEquals(120, FleetOps.groupGround((lat, lon) -> Double.NaN, p, LAT, LON, 120), 1e-9, "unknown: the lead's home");
        de.droiddrone.pc.route.TerrainSource far = (lat, lon) ->
                de.droiddrone.common.group.GeoLocal.east(LAT, LON, lat, lon) > 400 ? 500 : 180; // far outside: not counted
        assertEquals(180, FleetOps.groupGround(far, p, LAT, LON, 120), 1e-9);
    }

    /**
     * 2026-11-26 (lab-0045, lab-wedge-turns): the ground under a group that flew on over ground no plan had looked up.
     * The store knew a few heights where the reserves took off (their ways); 640 m on, over rising ground, it knew none,
     * and the base stood still at 252.7 m with 259 m under the wedge. The look fills its gaps from the height tiles
     * first: the base is the ground there, and the store keeps it.
     */
    @Test
    void theGroundUnderTheGroupIsLookedUpWhereNoPlanWas() {
        de.droiddrone.pc.route.TerrainStore store = new de.droiddrone.pc.route.TerrainStore(null);
        store.put(LAT, LON, 252.7); // where the reserves took off
        double[] there = de.droiddrone.common.group.GeoLocal.offset(LAT, LON, 640, 0);
        de.droiddrone.pc.route.TerrainFill.Lookup tiles = (lat, lon) ->
                de.droiddrone.common.group.GeoLocal.east(LAT, LON, lat, lon) > 620 ? 259.3 : 252.7; // the tiles: rising ground
        FleetOps ops = new FleetOps(new FleetOps.Host() {
            public String flownPhone() {
                return null;
            }

            public java.net.InetSocketAddress addressOf(String phone) {
                return null;
            }

            public String key() {
                return "DD";
            }

            public void log(String line) {
            }

            public void alert(String text) {
            }

            public void flyNow(String phone) {
            }

            public de.droiddrone.pc.route.TerrainSource terrain() {
                return store;
            }

            public de.droiddrone.pc.route.TerrainFill.Lookup terrainTiles() {
                return tiles;
            }
        });
        try {
            AirParams p = AirParams.defaults();
            assertTrue(Double.isNaN(FleetOps.groupGround(store, p, 4, there[0], there[1], Double.NaN)), "nothing known there yet");
            assertEquals(259.3, ops.groupGroundFilled(store, p, 4, there[0], there[1], Double.NaN), 1e-3, "the ground under it, from the tiles");
            for (double[] q : FleetOps.groupArea(p, 4, there[0], there[1])) assertFalse(Double.isNaN(store.heightM(q[0], q[1])), "kept in the store");
            assertEquals(252.7, ops.groupGroundFilled(store, p, 4, LAT, LON, Double.NaN), 1e-3, "where it was known: as before");
        } finally {
            ops.close();
        }
    }

    @Test
    void theDesignersChecks() {
        AirParams d = AirParams.defaults();
        assertNull(GroupDesign.problems(d, 8, 0), "the PRD's numbers fit");
        // 2026-11-25 WEDGE: the under-layer at the 40 m floor, the point a step over it, a step a rank (Q-54), the
        // over-layer a step over the top rank
        assertEquals(5, GroupDesign.ranks(8));
        assertEquals(5, GroupDesign.ranks(9), "the 9th beside the 8th");
        assertEquals(6, GroupDesign.ranks(10));
        assertEquals(90, GroupDesign.topRankM(d, 8), 1e-9, "8 followers: the point at 50, rank 4 at 90");
        assertEquals(100, GroupDesign.topM(d, 8, 0), 1e-9, "the over-layer at 100");
        assertEquals(160, GroupDesign.topM(d, 20, 0), 1e-9, "20 followers: at the default ceiling (Q-60)");
        assertNull(GroupDesign.problems(d, 20, 0), "20 fit");

        // AC-13: over the ceiling
        AirParams high = GroupDesign.with(d, 10, 10, 20, 120, 100, 100, 120);
        String why = GroupDesign.problems(high, 2, 0);
        assertNotNull(why);
        assertTrue(why.contains("Top 130 m") && why.contains("ceiling of 120 m"), why);
        assertNull(GroupDesign.problems(high, 1, 0), "the point alone: its over-layer at 120 m, the ceiling");
        assertNotNull(GroupDesign.problems(high, 1, 1), "and a reserve's approach layer over it: refused");

        // AC-35: the sizes; height steps under 10 m. 2026-11-24: leash and keep from the group's edge - the stop at
        // least 5 m past the 20 m keep-out zone, the leash 10 m past the stop
        AirParams tight = GroupDesign.with(d, 8, 8, 20, 30, 22, 40, 120);
        String size = GroupDesign.problems(tight, 8, 0);
        assertTrue(size.contains("Cell size at least 10 m"), size); // 2026-11-25 WEDGE: the radius + 2, hypot(cell, back) the radius + 5
        assertTrue(size.contains("Distance from the lead at least 25 m"), size);
        assertTrue(size.contains("Leash at least 35 m"), size);
        assertTrue(size.contains("Height steps at least 10 m"), size);
    }

    @Test
    void theDesignerPanelChecksAsTheNumbersChange() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            Theme.install();
            GroupDesignPanel p = new GroupDesignPanel(AirParams.defaults());
            assertEquals("Fits.", p.check.getText());
            assertNull(p.problems());
            p.floor.setValue(140); // 2026-11-25 WEDGE (Q-60): the default ceiling 160 m, not 120
            p.followers.setValue(24);
            assertNotNull(p.problems());
            assertTrue(p.check.getText().contains("ceiling"), p.check.getText());
            p.floor.setValue(40);
            // 2026-11-25 WEDGE (Q-54, Q-60): 24 followers are 13 ranks - the top rank at 40 + 13 x 10 = 170 m, its
            // over-layer at 180: over the 160 m ceiling at the default floor too. 21 are 11 ranks (the 21st beside the
            // 20th): the top rank at 150, the over-layer at 160 - they fit
            assertTrue(p.problems().contains("Top 180 m"), p.problems());
            assertTrue(p.check.getText().contains("ceiling"), p.check.getText());
            p.followers.setValue(21);
            assertNull(p.problems());
            p.followers.setValue(22);
            assertTrue(p.problems().contains("Top 170 m"), "a 22nd starts rank 11: " + p.problems());
            p.followers.setValue(21);
            p.leash.setValue(50); // the stop 50 m from the edge: the leash 10 m past it at least
            assertTrue(p.problems().contains("Leash at least 60 m"), p.problems());
            p.leash.setValue(150);
            p.cell.setValue(25);
            AirParams out = p.params();
            assertEquals(25, out.cellM());
            assertEquals(150, out.leashM());
            assertEquals(8, out.radiusM(), "the protection radius is not the designer's (Q-57: 8 m)");
        });
    }

    @Test
    void groupDesignIsOfferedBeforeTheGroupAndTakenForIt() throws Exception {
        AirParams[] asked = {null};
        FleetOps ops = new FleetOps(new FleetOps.Host() {
            public String flownPhone() {
                return "Lead";
            }

            public java.net.InetSocketAddress addressOf(String phone) {
                return null;
            }

            public String key() {
                return "DD";
            }

            public void log(String line) {
            }

            public void alert(String text) {
            }

            public void flyNow(String phone) {
            }

            public AirParams design(AirParams now) {
                asked[0] = now;
                return GroupDesign.with(now, 25, 12, 25, 160, 110, 50, 150);
            }
        });
        try {
            SwingUtilities.invokeAndWait(() -> {
                ops.allItems("F1").stream().filter(i -> i.getText().equals("GROUP DESIGN...")).findFirst().orElseThrow().doClick();
                assertEquals(40, asked[0].floorM(), "opened on the floor now");
                assertEquals(25, ops.design().cellM());
                assertEquals(50, ops.floorM(), "the designer's floor is the group's");
                assertFalse(ops.floorControls(), "no group yet: no floor buttons");
            });
        } finally {
            ops.close();
        }
    }
}
