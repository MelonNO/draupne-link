package de.droiddrone.pc.sitl;

import com.MAVLink.common.msg_terrain_data;
import com.MAVLink.common.msg_terrain_request;

import java.util.HashMap;
import java.util.Map;
import java.util.function.BiFunction;

/**
 * ArduPilot's terrain grid on the PC (2026-11-25, AG-TERRAIN), for checking the lab's TERRAIN_DATA without SITL: what
 * AP_Terrain (Copter 4.7) asks for round a place, where each height of an answer lands in its grid, and the height it
 * then reads anywhere - TerrainUtil.cpp's calculate_grid_info / height_amsl / grid_bitnum and TerrainGCS.cpp's
 * handle_terrain_data, as written there. Blocks of 28 x 32 points (x north, y east), their corners whole block steps
 * (24 and 28 points) north and east of the whole degree south-west of them; a mask bit a 4 x 4 patch, bit = y / 4 +
 * 8 * (x / 4).
 */
final class ArduTerrainGrid {
    static final int SIZE_X = 28, SIZE_Y = 32, MUL_Y = 8;
    /** All 56 patches of a block (bitmap_mask). */
    static final long ALL_BITS = (1L << 56) - 1;

    private final int spacing;
    private final Map<Long, Block> blocks = new HashMap<>();

    ArduTerrainGrid(int spacing) {
        this.spacing = spacing;
    }

    private static final class Block {
        final short[][] h = new short[SIZE_X][SIZE_Y];
        long bitmap;
    }

    /** Where a place is in the grid: its block's corner (1e-7 deg), the point south-west of it in the block, the fractions. */
    record Info(int gridLat, int gridLon, int ix, int iy, double fx, double fy) {}

    /** calculate_grid_info. */
    Info info(double lat, double lon) {
        int la = (int) Math.round(lat * 1e7), lo = (int) Math.round(lon * 1e7);
        int[] ref = TerrainServer.degreeCorner(la, lo);
        double[] o = TerrainServer.distanceNe(ref[0], ref[1], la, lo);
        long idxX = (long) (o[0] / spacing), idxY = (long) (o[1] / spacing);
        long gx = idxX / TerrainServer.BLOCK_STEP_N, gy = idxY / TerrainServer.BLOCK_STEP_E;
        int[] corner = TerrainServer.offset(ref[0], ref[1], gx * TerrainServer.BLOCK_STEP_N * (double) spacing, gy * TerrainServer.BLOCK_STEP_E * (double) spacing);
        return new Info(corner[0], corner[1], (int) (idxX % TerrainServer.BLOCK_STEP_N), (int) (idxY % TerrainServer.BLOCK_STEP_E),
                (o[0] - idxX * (double) spacing) / spacing, (o[1] - idxY * (double) spacing) / spacing);
    }

    private static long key(int lat, int lon) {
        return ((long) lat << 32) | (lon & 0xffffffffL);
    }

    /** ArduPilot's TERRAIN_REQUEST for the block round (lat, lon): every patch of it not in yet (the block taken into the cache). */
    msg_terrain_request request(double lat, double lon) {
        Info i = info(lat, lon);
        Block b = blocks.computeIfAbsent(key(i.gridLat(), i.gridLon()), k -> new Block());
        return new msg_terrain_request(ALL_BITS & ~b.bitmap, i.gridLat(), i.gridLon(), spacing, 1, 1, true);
    }

    /** handle_terrain_data: a block not asked for, another spacing or a bit past 55 is ignored. */
    void accept(msg_terrain_data d) {
        Block b = blocks.get(key(d.lat, d.lon));
        if (b == null || d.grid_spacing != spacing || d.gridbit >= 56) return;
        int x0 = (d.gridbit / MUL_Y) * 4, y0 = (d.gridbit % MUL_Y) * 4;
        for (int x = 0; x < 4; x++) for (int y = 0; y < 4; y++) b.h[x0 + x][y0 + y] = d.data[x * 4 + y];
        b.bitmap |= 1L << d.gridbit;
    }

    /** grid_bitnum. */
    static int bit(int ix, int iy) {
        return iy / 4 + MUL_Y * (ix / 4);
    }

    /** height_amsl (not corrected): the four points round it blended; NaN while one of them isn't in. */
    double heightAmsl(double lat, double lon) {
        Info i = info(lat, lon);
        Block b = blocks.get(key(i.gridLat(), i.gridLon()));
        if (b == null) return Double.NaN;
        for (int dx = 0; dx < 2; dx++) for (int dy = 0; dy < 2; dy++) if ((b.bitmap & (1L << bit(i.ix() + dx, i.iy() + dy))) == 0) return Double.NaN;
        double h00 = b.h[i.ix()][i.iy()], h01 = b.h[i.ix()][i.iy() + 1], h10 = b.h[i.ix() + 1][i.iy()], h11 = b.h[i.ix() + 1][i.iy() + 1];
        double avg1 = (1 - i.fx()) * h00 + i.fx() * h10, avg2 = (1 - i.fx()) * h01 + i.fx() * h11;
        return (1 - i.fy()) * avg1 + i.fy() * avg2;
    }

    /** The block round (lat, lon) asked for and answered as the lab's TerrainServer answers it. */
    void load(double lat, double lon, BiFunction<Double, Double, Double> ground) {
        msg_terrain_request r = request(lat, lon);
        for (int bit = 0; bit < 56; bit++) {
            if ((r.mask & (1L << bit)) != 0) accept(TerrainServer.data(r.lat, r.lon, r.grid_spacing, bit, ground));
        }
    }

    /** As SITL's ground there: ArduPilot's height, its block loaded first. */
    double groundAt(double lat, double lon, BiFunction<Double, Double, Double> ground) {
        double h = heightAmsl(lat, lon);
        if (!Double.isNaN(h)) return h;
        load(lat, lon, ground);
        return heightAmsl(lat, lon);
    }
}
