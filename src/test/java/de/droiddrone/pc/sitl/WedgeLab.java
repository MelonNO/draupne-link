package de.droiddrone.pc.sitl;

import de.droiddrone.pc.fleet.VirtualFleet;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The SITL lab for the WEDGE scenes (2026-11-25, the pilot's Q-43 - Q-60), as {@link LabForBench} starts it with one
 * change: no drone on the settings' posts. The posts are the BTR scenario's, up to 1.6 km apart round Rena - a group of
 * fleet-only followers would spend its minutes flying to its lead. Here every drone stands in the lab's rows at its
 * place, the phones first, 25 m apart (the settings' spacing): the lead and its reserves start next to each other.
 * Also the lead flown at a speed of its own (DO_CHANGE_SPEED), so a leg out past the leash pulls the group long enough
 * to see it turn. Start it inside the rig's {@code before}, as LabForBench.
 */
public final class WedgeLab implements AutoCloseable {
    /** ArduPilot Copter's modes the scenes look at. */
    public static final int GUIDED = 4, LOITER = 5, RTL = 6, LAND = 9, POSHOLD = 16;

    private final SitlLab lab;

    private WedgeLab(SitlLab lab) {
        this.lab = lab;
    }

    /**
     * Phones (the real phone app in emulators) and fleet-only drones at this PC's lab place, all in its rows. The
     * settings file is read as LabForBench reads it (read only) and copied into the lab's folder without its posts: an
     * empty value given over it is ignored (SitlLabSettings.read), so the line itself goes.
     * @param dir the lab's files (inside the run's folder)
     */
    public static WedgeLab start(int phones, int fleetOnly, Path dir) throws Exception {
        String local = System.getProperty("bench.realLocalAppData", "");
        if (local.isBlank()) local = System.getenv("LOCALAPPDATA");
        Path file = Path.of(local, "DraupneBench", "sitl-lab.settings");
        Files.createDirectories(dir);
        Path noPosts = null;
        if (Files.isRegularFile(file)) {
            List<String> kept = new ArrayList<>();
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String l = line.trim().toLowerCase(Locale.ROOT);
                if (l.startsWith("posts") && l.substring(5).trim().startsWith("=")) continue;
                kept.add(line);
            }
            noPosts = dir.resolve("sitl-lab-no-posts.settings");
            Files.write(noPosts, kept, StandardCharsets.UTF_8);
        }
        Map<String, String> o = new LinkedHashMap<>();
        o.put("phones", Integer.toString(phones));
        o.put("fleetonly", Integer.toString(fleetOnly));
        o.put("emulatormemorymb", "1536");
        o.put("emulatorcores", "2");
        o.put("emulatorwindows", "false");
        SitlLabSettings s = SitlLabSettings.read(noPosts, o);
        if (Double.isNaN(s.alt()) && s.placeGiven()) { // the ground's height without the internet (the fence): the map's heights
            o.put("alt", Double.toString(groundOffline(s.lat(), s.lon())));
            s = SitlLabSettings.read(noPosts, o);
        }
        SitlLab lab = new SitlLab(s, dir, VirtualFleet.file());
        String real = System.getProperty("bench.realAppData", "");
        if (!real.isBlank()) lab.groundTiles = Path.of(real, "DraupneLink", "tiles");
        WedgeLab b = new WedgeLab(lab);
        try {
            lab.run();
        } catch (Exception | Error e) {
            b.close();
            throw e;
        }
        // P1 (2026-11-25): the rig's census marks each press in the air (a drone armed: ArduPilot's own word) or on the ground
        b.armedSense = () -> !b.closed && b.armedCount() > 0;
        de.droiddrone.bench.Census.lab(b.armedSense);
        // 2026-12-01 (lab): the lab's own faults first among the scene's problems (as LabForBench)
        b.faultSense = b::faults;
        de.droiddrone.bench.AppRig.labFaults(b.faultSense);
        return b;
    }

    /** P1: what the census asks while this lab is up (a closed lab's last armed flags are no flight). */
    private java.util.function.BooleanSupplier armedSense;
    /** 2026-12-01 (lab): what the rig asks for its verdict while this lab is up (AppRig.labFaults). */
    private java.util.function.Supplier<List<String>> faultSense;
    private volatile boolean closed;

    /** 2026-12-01 (lab): what is wrong with the lab itself now (two phones on one FC port ...); empty: nothing known. */
    public List<String> faults() {
        return lab.faults();
    }

    /** The ground's height at a place from the pilot's own height tiles (read only), else Rena's airfield (as LabForBench). */
    static double groundOffline(double lat, double lon) {
        try {
            String real = System.getProperty("bench.realAppData", "");
            if (!real.isBlank()) {
                de.droiddrone.pc.map.TileCache c = de.droiddrone.pc.map.TileCache.neverLoading(Path.of(real, "DraupneLink", "tiles"));
                Double h = new de.droiddrone.pc.route.TerrariumLookup(c).heightM(lat, lon);
                if (h != null && !h.isNaN()) return h;
            }
        } catch (Exception | LinkageError ignored) {
            // below
        }
        return 251;
    }

    /** The folders a lab writes outside the run: SITL's own (each drone's eeprom) and the lab's Android device. */
    public static Path[] writes() {
        return new Path[]{ArduSitl.home(), SitlLab.avdHome()};
    }

    public int size() {
        return lab.drones().size();
    }

    /** ArduPilot's own armed flag of drone i (phones first). */
    public boolean armed(int i) {
        return lab.drones().get(i).fc.armedFlag();
    }

    /** P1 (2026-11-25): how many are armed, as LabForBench's. */
    public int armedCount() {
        int n = 0;
        for (int i = 0; i < size(); i++) if (armed(i)) n++;
        return n;
    }

    /** ArduPilot's flight mode (custom mode), -1 before its first heartbeat. */
    public int mode(int i) {
        return lab.drones().get(i).fc.customMode();
    }

    /** {lat, lon, height above sea level, height above home, climb, east m/s, north m/s}, or null. */
    public double[] position(int i) {
        return lab.drones().get(i).fc.position();
    }

    /** Height above its home (m), NaN before the first position. */
    public double heightAboveHome(int i) {
        double[] p = position(i);
        return p == null ? Double.NaN : p[3];
    }

    /** Drone i's home as SITL started it: {lat, lon, height above sea level}. */
    public double[] home(int i) {
        ArduSitl s = lab.drones().get(i);
        return new double[]{s.homeLat, s.homeLon, s.homeAlt};
    }

    /** How many fleet-only drones (they follow the phone drones in the lab's order). */
    public int fleetOnlyCount() {
        return lab.fleetOnlyNames().size();
    }

    /** Fleet-only drone j's name (0: the first), as it answers DRAUPNE Link; null: no such one. */
    public String fleetOnlyName(int j) {
        List<String> n = lab.fleetOnlyNames();
        return j >= 0 && j < n.size() ? n.get(j) : null;
    }

    /** Fleet-only drone j's index here. */
    public int fleetOnlyIndex(int j) {
        return size() - fleetOnlyCount() + j;
    }

    /** The ground's height above sea level at a place, as the lab's ArduPilot (its terrain) has it. */
    public double groundAmsl(double lat, double lon) {
        return lab.groundAmsl(lat, lon);
    }

    /** A parameter of drone i's ArduPilot set through the lab's own MAVLink port: what it holds now. */
    public float setParam(int i, String name, float value) throws Exception {
        return lab.drones().get(i).fc.setParam(name, value, 2000);
    }

    /**
     * Flies drone i somewhere as a pilot's hands would (the lab's own MAVLink port, not DRAUPNE Link): GUIDED, then
     * DO_REPOSITION to (lat, lon) at this height above its home; then, if metres a second is given (> 0), that ground
     * speed (DO_CHANGE_SPEED - after the reposition: GUIDED keeps it for the target it flies to). Returns the
     * reposition's result (0: taken) - the speed's is {@link #lastSpeedResult}.
     */
    public int flyTo(int i, double lat, double lon, double heightAboveHome, double mps) throws Exception {
        de.droiddrone.pc.setup.ardu.MavSession fc = lab.drones().get(i).fc;
        fc.command(176, 1, GUIDED, 0, 0, 0, 0, 0, 3000); // DO_SET_MODE
        // DO_REPOSITION (192): ground speed default, change mode; frame 6: height above home
        int r = fc.commandInt(192, -1, 1, (int) Math.round(lat * 1e7), (int) Math.round(lon * 1e7), (float) heightAboveHome, 6, 3000);
        if (mps > 0) lastSpeedResult = fc.command(178, 1, (float) mps, -1, 0, 0, 0, 0, 3000); // DO_CHANGE_SPEED: ground speed
        return r;
    }

    /** DO_CHANGE_SPEED's last answer (0: taken; -1: none asked yet). */
    public volatile int lastSpeedResult = -1;

    @Override
    public void close() {
        closed = true;
        if (armedSense != null) de.droiddrone.bench.Census.lab(null); // P1
        if (faultSense != null) de.droiddrone.bench.AppRig.labFaults(null); // 2026-12-01 (lab): a closed lab's faults are no scene's
        lab.close();
    }
}
