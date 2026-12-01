package de.droiddrone.pc.sitl;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.Parser;
import com.MAVLink.common.msg_terrain_data;
import com.MAVLink.common.msg_terrain_report;
import com.MAVLink.common.msg_terrain_request;
import de.droiddrone.common.group.GeoLocal;
import de.droiddrone.pc.fleet.LabGround;
import de.droiddrone.pc.setup.ardu.MavSession;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The SITL lab's terrain for ArduPilot (2026-11-24; 2026-11-25, AG-TERRAIN): the TERRAIN_DATA the lab sends for each
 * TERRAIN_REQUEST, read as ArduPilot reads it (ArduTerrainGrid: AP_Terrain's own grid) - each bit's 16 heights where
 * ArduPilot puts them, only the bits asked for, the request's corner and spacing kept, and the height ArduPilot then has
 * anywhere the ground's.
 */
class TerrainServerTest {
    /** ArduPilot's lab spacing (SitlLab.TERRAIN_PARAMS). */
    static int labSpacing() {
        for (String[] p : SitlLab.TERRAIN_PARAMS) if (p[0].equals("TERRAIN_SPACING")) return Integer.parseInt(p[1]);
        throw new AssertionError("no TERRAIN_SPACING in the lab's terrain");
    }

    @Test
    void theLabsGridIsTheCamerasGrid() {
        assertEquals((int) LabGround.GRID_M, labSpacing());
        List<String> names = SitlLab.TERRAIN_PARAMS.stream().map(p -> p[0]).toList();
        assertEquals(List.of("TERRAIN_ENABLE", "SIM_TERRAIN", "TERRAIN_SPACING", "TERRAIN_CACHE_SZ"), names);
    }

    /**
     * Each bit b of a block: the 4 x 4 points (b / 8) x 4 north and (b % 8) x 4 east of the block's corner, point i i / 4
     * further north and i % 4 further east - checked with a ground whose height says which point of the block it is
     * (100 x north index + east index), at the lab's spacing and ArduPilot's own.
     */
    @Test
    void eachBitIsItsPatchNorthAndEastOfTheBlocksCorner() {
        for (int spacing : new int[]{labSpacing(), 30, 100}) {
            for (double[] place : new double[][]{{61.1906, 11.3577}, {-33.45, -70.66}}) { // Rena; south and west of the degree lines
                msg_terrain_request r = new ArduTerrainGrid(spacing).request(place[0], place[1]);
                assertEquals(ArduTerrainGrid.ALL_BITS, r.mask, "a fresh block: every patch asked for");
                int[] ref = TerrainServer.degreeCorner(r.lat, r.lon);
                double[] corner = TerrainServer.distanceNe(ref[0], ref[1], r.lat, r.lon);
                BiFunction<Double, Double, Double> which = (la, lo) -> {
                    double[] d = TerrainServer.distanceNe(ref[0], ref[1], (int) Math.round(la * 1e7), (int) Math.round(lo * 1e7));
                    return 100 * (d[0] - corner[0]) / spacing + (d[1] - corner[1]) / spacing;
                };
                for (int bit = 0; bit < 56; bit++) {
                    msg_terrain_data d = TerrainServer.data(r.lat, r.lon, spacing, bit, which);
                    assertEquals(bit, d.gridbit);
                    assertEquals(r.lat, d.lat);
                    assertEquals(r.lon, d.lon);
                    assertEquals(spacing, d.grid_spacing);
                    for (int i = 0; i < 16; i++) {
                        int north = (bit / 8) * 4 + i / 4, east = (bit % 8) * 4 + i % 4;
                        assertEquals(100 * north + east, d.data[i], "spacing " + spacing + " at " + place[0] + ", bit " + bit + ", point " + i);
                    }
                }
            }
        }
    }

    /** Only the request's bits are answered (bit 55 too: the mask is 56 bits of a uint64), each as its own TERRAIN_DATA. */
    @Test
    void onlyTheMasksBitsAreAnsweredEachOnce() throws Exception {
        List<MAVLinkPacket> sent = new ArrayList<>();
        try (MavSession fc = new MavSession(capture(sent), false)) {
            TerrainServer t = new TerrainServer(fc, (la, lo) -> 250.0);
            long mask = 1L | (1L << 9) | (1L << 55);
            msg_terrain_request r = new msg_terrain_request(mask, 611808960, 113539560, 25, 62, 1, true);
            t.accept(MavSession.pad(reparse(r.pack())));
            assertEquals(3, t.answered());
            List<Integer> bits = new ArrayList<>();
            for (MAVLinkPacket p : sent) {
                assertEquals(msg_terrain_data.MAVLINK_MSG_ID_TERRAIN_DATA, p.msgid);
                msg_terrain_data d = new msg_terrain_data(p);
                bits.add((int) d.gridbit);
                assertEquals(611808960, d.lat);
                assertEquals(113539560, d.lon);
                assertEquals(25, d.grid_spacing);
                for (short h : d.data) assertEquals(250, h);
            }
            assertEquals(List.of(0, 9, 55), bits);
        }
    }

    /** ArduPilot's own word on its terrain (TERRAIN_REPORT) is kept for the lab and its tests. */
    @Test
    void arduPilotsTerrainReportIsKept() throws Exception {
        try (MavSession fc = new MavSession(capture(new ArrayList<>()), false)) {
            TerrainServer t = new TerrainServer(fc, (la, lo) -> 250.0);
            assertNull(t.report());
            t.accept(MavSession.pad(reparse(new msg_terrain_report(611905640, 113577440, 229.5f, 0.3f, 25, 0, 504, 61, 1, true).pack())));
            assertEquals(229.5f, t.report().terrain_height);
            assertEquals(504, t.report().loaded);
            assertTrue(t.reportAt() > 0);
        }
    }

    /**
     * The heights ArduPilot then has anywhere are the ground's: a steep ground (0.5 m a metre east, 0.2 north) laid out
     * in plain metres, read at random places through ArduPilot's grid, within its whole metres. At Rena (19 km east of
     * 11 deg E), its 100 m grid a point stepped off the request's corner (MAVProxy's way) was ~10 m east of ArduPilot's.
     */
    @Test
    void theHeightsArduPilotReadsAreTheGroundsAtThatPlace() {
        Random rnd = new Random(7);
        for (int spacing : new int[]{labSpacing(), 100}) {
            for (double[] place : new double[][]{{61.18589, 11.37377}, {61.97, 11.95}, {-33.45, -70.66}}) {
                double lat0 = place[0], lon0 = place[1];
                BiFunction<Double, Double, Double> ground = (la, lo) -> 500 + 0.5 * GeoLocal.east(lat0, lon0, la, lo) + 0.2 * GeoLocal.north(lat0, lon0, la, lo);
                ArduTerrainGrid g = new ArduTerrainGrid(spacing);
                double worst = 0;
                for (int k = 0; k < 300; k++) {
                    double[] at = GeoLocal.offset(lat0, lon0, (rnd.nextDouble() - 0.5) * 2000, (rnd.nextDouble() - 0.5) * 1600);
                    double h = g.groundAt(at[0], at[1], ground);
                    assertFalse(Double.isNaN(h), "loaded");
                    worst = Math.max(worst, Math.abs(h - ground.apply(at[0], at[1])));
                }
                assertTrue(worst < 0.75, "spacing " + spacing + " at " + lat0 + ", " + lon0 + ": ArduPilot's height off the ground's by " + worst + " m");
            }
        }
    }

    /**
     * A dip narrower than ArduPilot's own 100 m grid - the BTR's road in front of Rena's post 1, 14 m under it, 60 m off
     * (the pilot: a drone flown down to it "lands" in mid-air) - is blended away at 100 m, and kept at the lab's spacing
     * (SitlTerrainTest's valley, its middle halfway between two 100 m points).
     */
    @Test
    void aDipNarrowerThanArduPilotsOwnGridIsKeptAtTheLabsSpacing() {
        double ce = SitlTerrainTest.valleyEast();
        BiFunction<Double, Double, Double> ground = SitlTerrainTest.valley(ce);
        double[] home = {SitlTerrainTest.LAT, SitlTerrainTest.LON};
        for (double north : new double[]{-200, 0, 40, 333}) {
            double[] floor = GeoLocal.offset(home[0], home[1], ce, north);
            double want = ground.apply(floor[0], floor[1]);
            assertEquals(SitlTerrainTest.PLATEAU - SitlTerrainTest.DEPTH, want, 1e-6);
            assertEquals(want, sitlGround(new ArduTerrainGrid(labSpacing()), home, floor, ground), 0.75, "the lab's grid: the valley's floor");
            assertTrue(sitlGround(new ArduTerrainGrid(100), home, floor, ground) - want > 10, "ArduPilot's own 100 m: the floor blended away");
        }
    }

    /** SITL's ground at a place: its home's height plus the terrain's rise from home (SIM_Aircraft ground_height_difference). */
    static double sitlGround(ArduTerrainGrid g, double[] home, double[] at, BiFunction<Double, Double, Double> ground) {
        return ground.apply(home[0], home[1]) + g.groundAt(at[0], at[1], ground) - g.groundAt(home[0], home[1], ground);
    }

    /** A packet through bytes and the parser, as it comes from ArduPilot. */
    static MAVLinkPacket reparse(MAVLinkPacket p) {
        Parser parser = new Parser();
        MAVLinkPacket out = null;
        for (byte b : p.encodePacket()) {
            MAVLinkPacket q = parser.mavlink_parse_char(b & 0xff);
            if (q != null) out = q;
        }
        return out;
    }

    /** A wire that keeps every packet written to it and reads nothing. */
    static MavSession.Wire capture(List<MAVLinkPacket> sent) {
        Parser parser = new Parser();
        return new MavSession.Wire() {
            @Override
            public void write(byte[] data) {
                for (byte b : data) {
                    MAVLinkPacket q = parser.mavlink_parse_char(b & 0xff);
                    if (q != null) sent.add(MavSession.pad(q));
                }
            }

            @Override
            public int read(byte[] buf, int timeoutMs) throws java.io.IOException {
                try {
                    Thread.sleep(Math.min(timeoutMs, 50));
                } catch (InterruptedException e) {
                    throw new java.io.IOException(e);
                }
                return 0;
            }

            @Override
            public void close() {
            }
        };
    }
}
