package de.droiddrone.pc.sitl;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_terrain_data;
import com.MAVLink.common.msg_terrain_report;
import com.MAVLink.common.msg_terrain_request;
import de.droiddrone.pc.setup.ardu.MavSession;

import java.util.function.BiFunction;
import java.util.function.Consumer;

/**
 * The SITL lab's terrain for ArduPilot (2026-11-24, the pilot: "The ground in the [SITL lab] does not follow the
 * terrain. now i am floating above the ground"): with TERRAIN_ENABLE on, ArduPilot asks its ground station for the
 * ground's heights (TERRAIN_REQUEST, as Mission Planner and MAVProxy answer them) - and SITL's own ground then follows
 * them (SIM_TERRAIN: its ground is home's height plus the terrain's rise from home), so the drone lands on the hills the
 * camera shows, not on the flat ground of its take-off height. The lab answers on its own connection to the drone's
 * first port, with the heights the camera draws (LabGround): each bit b of the request's mask a 4 x 4 patch of points
 * at the request's spacing, (b / 8) x 4 points north and (b % 8) x 4 east of the request's corner, point i of the
 * patch i / 4 further north and i % 4 further east.
 * <p>
 * 2026-11-25 (AG-TERRAIN): each point where ArduPilot itself puts it (AP_Terrain counts its points from the whole
 * degree south-west of them, with its own Location maths), not stepped off the request's corner as MAVProxy does - that
 * put a point up to ~10 m east of ArduPilot's at Rena (19 km east of 11 deg E) with its 100 m spacing. And ArduPilot's
 * own word on its terrain kept (TERRAIN_REPORT): the lab and its tests read what ground ArduPilot has under the drone.
 */
final class TerrainServer implements Consumer<MAVLinkPacket> {
    /** ArduPilot's metres per 1e-7 degree of latitude (LOCATION_SCALING_FACTOR, its Earth's radius 6378100 m) and back. */
    static final double SCALE = 0.011131884502145034, SCALE_INV = 89.83204953368922;
    /** ArduPilot's blocks: points between block corners north and east (one point's overlap with the next block). */
    static final int BLOCK_STEP_N = 24, BLOCK_STEP_E = 28;

    private final MavSession fc;
    /** The ground's height above sea level (m) at (lat, lon). */
    private final BiFunction<Double, Double, Double> heightAmsl;
    private volatile long answered;
    private volatile msg_terrain_report report;
    private volatile long reportAt;

    TerrainServer(MavSession fc, BiFunction<Double, Double, Double> heightAmsl) {
        this.fc = fc;
        this.heightAmsl = heightAmsl;
    }

    /**
     * Listening on fc from now on - and ArduPilot told to send its terrain requests on this connection: they are in a
     * stream of their own (MSG_TERRAIN), off on its first port (the first lab: 224 blocks pending, none loaded).
     */
    static TerrainServer attach(MavSession fc, BiFunction<Double, Double, Double> heightAmsl) throws java.io.IOException, InterruptedException {
        TerrainServer t = new TerrainServer(fc, heightAmsl);
        fc.onPacket(t);
        fc.stream(msg_terrain_request.MAVLINK_MSG_ID_TERRAIN_REQUEST, 10);
        // its report too (Copter 4.7.3 sends none with the requests: SitlTerrainTest, 2026-11-25)
        fc.stream(msg_terrain_report.MAVLINK_MSG_ID_TERRAIN_REPORT, 2);
        return t;
    }

    long answered() {
        return answered;
    }

    /** ArduPilot's last TERRAIN_REPORT here (its terrain under the drone, what it still waits for), or null. */
    msg_terrain_report report() {
        return report;
    }

    /** When the last report came (ms, System.currentTimeMillis), 0: none yet. */
    long reportAt() {
        return reportAt;
    }

    @Override
    public void accept(MAVLinkPacket p) {
        if (p.msgid == msg_terrain_report.MAVLINK_MSG_ID_TERRAIN_REPORT) {
            report = new msg_terrain_report(p);
            reportAt = System.currentTimeMillis();
            return;
        }
        if (p.msgid != msg_terrain_request.MAVLINK_MSG_ID_TERRAIN_REQUEST) return;
        msg_terrain_request r = new msg_terrain_request(p);
        for (int bit = 0; bit < 56; bit++) {
            if ((r.mask & (1L << bit)) == 0) continue;
            try {
                fc.send(data(r.lat, r.lon, r.grid_spacing, bit, heightAmsl).pack());
                answered++;
            } catch (java.io.IOException | RuntimeException e) {
                return; // the connection is gone: ArduPilot asks again
            }
        }
    }

    /** One TERRAIN_DATA: the 4 x 4 heights of bit's patch of the block whose corner is (lat, lon) (1e-7 degrees). */
    static msg_terrain_data data(int lat, int lon, int spacing, int bit, BiFunction<Double, Double, Double> heightAmsl) {
        int[] ref = degreeCorner(lat, lon);
        double[] o = distanceNe(ref[0], ref[1], lat, lon);
        // the block's place in its degree: its corner is ArduPilot's offset of a whole number of block steps
        long n0 = Math.round(o[0] / (BLOCK_STEP_N * (double) spacing)) * BLOCK_STEP_N + (bit / 8) * 4L;
        long e0 = Math.round(o[1] / (BLOCK_STEP_E * (double) spacing)) * BLOCK_STEP_E + (bit % 8) * 4L;
        short[] h = new short[16];
        for (int i = 0; i < 16; i++) {
            int x = i / 4, y = i % 4; // x north, y east (AP_Terrain's height[x][y])
            int[] at = offset(ref[0], ref[1], (n0 + x) * (double) spacing, (e0 + y) * (double) spacing);
            double m = heightAmsl.apply(at[0] * 1e-7, at[1] * 1e-7);
            h[i] = (short) Math.round(Double.isNaN(m) ? 0 : Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, m)));
        }
        return new msg_terrain_data(lat, lon, spacing, h, (short) bit, MavSession.GCS_SYSID, MavSession.GCS_COMPID, true);
    }

    /** The whole degree south-west of (lat, lon) (1e-7 degrees), as AP_Terrain finds it. */
    static int[] degreeCorner(int lat, int lon) {
        return new int[]{((lat < 0 ? lat - 9999999 : lat) / 10_000_000) * 10_000_000, ((lon < 0 ? lon - 9999999 : lon) / 10_000_000) * 10_000_000};
    }

    /** ArduPilot's longitude_scale: cos(lat), at least 0.01. */
    static double lonScale(long latE7) {
        return Math.max(0.01, Math.cos(Math.toRadians(latE7 * 1e-7)));
    }

    /** ArduPilot's Location::get_distance_NE from (lat, lon) to (lat2, lon2): {north, east} metres. */
    static double[] distanceNe(int lat, int lon, int lat2, int lon2) {
        long dLon = (long) lon2 - lon;
        if (dLon > 1_800_000_000L) dLon -= 3_600_000_000L;
        if (dLon < -1_800_000_000L) dLon += 3_600_000_000L;
        return new double[]{((long) lat2 - lat) * SCALE, dLon * SCALE * lonScale(((long) lat + lat2) / 2)};
    }

    /** ArduPilot's Location::offset of (lat, lon) by metres north and east: {lat, lon} (1e-7 degrees). */
    static int[] offset(int lat, int lon, double northM, double eastM) {
        int dLat = (int) (northM * SCALE_INV);
        long dLon = (long) ((eastM * SCALE_INV) / lonScale(lat + dLat / 2));
        return new int[]{lat + dLat, (int) (lon + dLon)};
    }
}
