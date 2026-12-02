package de.droiddrone.pc.rover.roads;

import java.util.List;

/**
 * Paths along roads and trails for a rover, from the ways kept on this PC: {@link #plan} reads the disk only and never
 * asks the network, so it works without internet and while armed; {@link #fetch} is the pilot's FETCH ROADS for the
 * area of a start and an end (held while a vehicle may be armed). The self-driving part takes {@link #plan}'s path,
 * shows it and asks for approval; nothing here drives.
 */
public final class Roads {
    public static final String FETCH_FIRST = "No roads kept here: FETCH ROADS first (needs internet, not while armed).";
    public static final String PART_MISSING = "Roads missing for part of the area: FETCH ROADS for a better path.";
    public static final String TOO_FAR = "Too far for one path: pick a nearer end point.";

    private final OsmRoads osm;
    private List<OsmRoads.Tile> graphTiles;
    private RoadGraph graph;
    private OsmRoads.Loaded loaded;

    public Roads(OsmRoads osm) {
        this.osm = osm;
    }

    /** This PC's roads (%APPDATA%\DraupneLink\roads). */
    public static Roads forThisPc() {
        return new Roads(OsmRoads.forThisPc());
    }

    /** A path from a clicked start to a clicked end ({lat, lon}), timed at the starting self-driving limit. */
    public RoadPath plan(double[] from, double[] to) {
        return plan(from, to, RoadPlanner.defaultLimitKmh());
    }

    /** As {@link #plan(double[], double[])}, timed at limitKmh. Reads the disk only. */
    public synchronized RoadPath plan(double[] from, double[] to, double limitKmh) {
        List<OsmRoads.Tile> tiles = OsmRoads.tiles(from, to);
        if (tiles == null) return RoadPath.failed(RoadPath.Status.TOO_FAR, TOO_FAR);
        if (!tiles.equals(graphTiles)) {
            RoadGraph g = new RoadGraph();
            loaded = osm.load(tiles, g);
            graph = g;
            graphTiles = tiles;
        }
        if (loaded.read() == 0 || graph.isEmpty()) {
            if (loaded.missing() > 0) return RoadPath.failed(RoadPath.Status.NO_ROADS, FETCH_FIRST);
        }
        RoadPath p = new RoadPlanner(graph).plan(from, to, limitKmh);
        if (loaded.missing() > 0 || loaded.broken() > 0) {
            return p.withMessage(p.found() ? PART_MISSING : p.message() + " " + PART_MISSING);
        }
        return p;
    }

    /** The pilot's FETCH ROADS for the area round a start and an end. Blocking: off the Swing thread. */
    public OsmRoads.Report fetch(double[] from, double[] to) {
        OsmRoads.Report r = osm.fetch(OsmRoads.tiles(from, to));
        synchronized (this) {
            graphTiles = null; // read again next time
        }
        return r;
    }

    /** Whether every tile a path between these points needs is kept on this PC. */
    public boolean kept(double[] from, double[] to) {
        List<OsmRoads.Tile> tiles = OsmRoads.tiles(from, to);
        if (tiles == null) return false;
        for (OsmRoads.Tile t : tiles) if (!osm.kept(t)) return false;
        return true;
    }
}
