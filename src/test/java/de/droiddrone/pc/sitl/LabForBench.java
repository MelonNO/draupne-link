package de.droiddrone.pc.sitl;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_command_long;
import com.MAVLink.common.msg_mission_current;
import com.MAVLink.common.msg_rc_channels;
import com.MAVLink.common.msg_servo_output_raw;
import de.droiddrone.common.MissionItem;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.fleet.LabBtrLink;
import de.droiddrone.pc.fleet.VirtualFleet;
import de.droiddrone.pc.setup.ardu.MavSession;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The SITL lab inside a bench run (2026-11-25, the test night): started behind the sealed app, announced in the
 * sandbox's own virtual-fleet file, so the app's FLEET finds its drones (VIRTUAL) by itself and its buttons fly real
 * ArduPilot drones run by the real phone app. The scenario reads what ArduPilot itself says (armed, mode, height) to
 * check that a button really did what it says. Start it inside the rig's {@code before} (the sandbox is set, the fence
 * up: the plan must let ArduCopter.elf start).
 */
public final class LabForBench implements AutoCloseable {
    /** ArduPilot Copter's modes the scenarios check. */
    public static final int STABILIZE = 0, ACRO = 1, ALT_HOLD = 2, AUTO = 3, GUIDED = 4, LOITER = 5, RTL = 6, LAND = 9, POSHOLD = 16;

    private final SitlLab lab;

    private LabForBench(SitlLab lab) {
        this.lab = lab;
    }

    /**
     * Phones (emulators with the bench build of the phone app) and fleet-only drones at this PC's lab place (its
     * settings file's place and posts, read only), the ground under the cameras from the pilot's own map cache.
     * @param dir the lab's files (inside the run's folder)
     */
    public static LabForBench start(int phones, int fleetOnly, Path dir) throws Exception {
        String local = System.getProperty("bench.realLocalAppData", "");
        if (local.isBlank()) local = System.getenv("LOCALAPPDATA");
        Path file = Path.of(local, "DraupneBench", "sitl-lab.settings");
        Map<String, String> o = new LinkedHashMap<>();
        o.put("phones", Integer.toString(phones));
        o.put("fleetonly", Integer.toString(fleetOnly));
        o.put("emulatormemorymb", "1536");
        o.put("emulatorcores", "2");
        o.put("emulatorwindows", "false");
        SitlLabSettings s = SitlLabSettings.read(Files.isRegularFile(file) ? file : null, o);
        if (Double.isNaN(s.alt()) && s.placeGiven()) { // the ground's height without the internet (the fence): the map's heights
            o.put("alt", Double.toString(groundOffline(s.lat(), s.lon())));
            s = SitlLabSettings.read(Files.isRegularFile(file) ? file : null, o);
        }
        Files.createDirectories(dir);
        SitlLab lab = new SitlLab(s, dir, VirtualFleet.file());
        String real = System.getProperty("bench.realAppData", "");
        if (!real.isBlank()) lab.groundTiles = Path.of(real, "DraupneLink", "tiles");
        LabForBench b = new LabForBench(lab);
        try {
            lab.run();
        } catch (Exception | Error e) {
            b.close();
            throw e;
        }
        // P1 (2026-11-25): the rig's census marks each press in the air (a drone armed: ArduPilot's own word) or on the ground
        b.armedSense = () -> !b.closed && b.armedCount() > 0;
        de.droiddrone.bench.Census.lab(b.armedSense);
        // 2026-12-01 (lab): the lab's own faults first among the scene's problems (fin-lab: two phones on one FC port
        // failed 12 scenes as "FC LOST" / "not armed", the cause said nowhere)
        b.faultSense = b::faults;
        de.droiddrone.bench.AppRig.labFaults(b.faultSense);
        return b;
    }

    /** P1: what the census asks while this lab is up (a closed lab's last armed flags are no flight). */
    private java.util.function.BooleanSupplier armedSense;
    /** 2026-12-01 (lab): what the rig asks for its verdict while this lab is up (AppRig.labFaults). */
    private java.util.function.Supplier<List<String>> faultSense;
    private volatile boolean closed;

    /**
     * 2026-12-01 (lab): what is wrong with the lab itself now - two phones on one drone's FC port (an emulator left by a
     * crashed lab) - each kept once seen; empty: nothing known.
     */
    public List<String> faults() {
        return lab.faults();
    }

    /** The ground's height at a place from the pilot's own height tiles (read only), else Rena's airfield. */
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
        return 251; // Rena's airfield (the lab's usual place), as the lab found it on 2026-11-25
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

    /** The first drone ArduPilot says is armed, or -1. */
    public int firstArmed() {
        for (int i = 0; i < size(); i++) if (armed(i)) return i;
        return -1;
    }

    /** How many are armed. */
    public int armedCount() {
        int n = 0;
        for (int i = 0; i < size(); i++) if (armed(i)) n++;
        return n;
    }

    /**
     * Flies drone i somewhere as a pilot's hands would (the lab's own MAVLink port, not DRAUPNE Link): GUIDED, then the
     * position at this height above its home. For the scenario steps that are the pilot's to fly.
     */
    public void flyTo(int i, double lat, double lon, double heightAboveHome) throws Exception {
        flyTo(lab.drones().get(i).fc, lat, lon, heightAboveHome);
    }

    /**
     * GUIDED, then DO_REPOSITION to (lat, lon) at this height above home - below it (negative) too: ArduPilot takes it,
     * and with the lab's terrain SITL's ground is there to come down to (SitlTerrainTest). Returns DO_REPOSITION's result.
     */
    static int flyTo(de.droiddrone.pc.setup.ardu.MavSession fc, double lat, double lon, double heightAboveHome) throws Exception {
        fc.command(176, 1, GUIDED, 0, 0, 0, 0, 0, 3000); // DO_SET_MODE
        // DO_REPOSITION (192): ground speed default, change mode; frame 6: height above home
        return fc.commandInt(192, -1, 1, (int) Math.round(lat * 1e7), (int) Math.round(lon * 1e7), (float) heightAboveHome, 6, 3000);
    }

    /** How high over the BTR's ground a drone is flown into it (m). */
    static final double INTO_BTR_OVER_M = 1.0;

    /**
     * Flies drone i into the BTR as a pilot would aim it: GUIDED to its place, 1 m over the BTR's own ground (a drone
     * whose post is on other ground than the BTR's road, flown "1 m over its home", touched down short of it - the test
     * night's second crash). 2026-11-25 (AG-TERRAIN): down to the road also where it is lower than the drone's home -
     * SITL's ground is the lab's (its terrain); before, SITL stopped it at the flat ground of its home's height and it
     * was flown no lower than 0.5 m over its home, metres over the BTR.
     */
    public void flyIntoBtr(int i) throws Exception {
        LabBtrLink.State s = btr();
        double[] p = position(i);
        if (s == null || p == null) throw new IllegalStateException("no BTR or no position of drone " + i);
        flyTo(i, s.lat(), s.lon(), intoBtrOverHome(lab.groundAmsl(s.lat(), s.lon()), p[2] - p[3]));
    }

    /** The height over its home (homeAmsl) a drone is flown into the BTR at, the BTR's ground btrGroundAmsl: negative where that is lower. */
    static double intoBtrOverHome(double btrGroundAmsl, double homeAmsl) {
        return btrGroundAmsl + INTO_BTR_OVER_M - homeAmsl;
    }

    /**
     * The ground's height above sea level at a place, as the lab's ArduPilot (its terrain) and cameras have it (2026-11-25,
     * AG-LAB: a DISPATCH scene looks for ground its route must climb over, and checks the drone's clearance over it).
     */
    public double groundAmsl(double lat, double lon) {
        return lab.groundAmsl(lat, lon);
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

    /** Fleet-only drone j's name (0: the first), as it answers DRAUPNE Link (its FLEET row); null: no such one. */
    public String fleetOnlyName(int j) {
        java.util.List<String> n = lab.fleetOnlyNames();
        return j >= 0 && j < n.size() ? n.get(j) : null;
    }

    /** Fleet-only drone j's index here (armed, mode, position ...). */
    public int fleetOnlyIndex(int j) {
        return size() - fleetOnlyCount() + j;
    }

    /** ArduPilot's own pre-arm word for drone i (SYS_STATUS): true when it would arm now. */
    public boolean preArmOk(int i) {
        return lab.drones().get(i).fc.preArmOk();
    }

    /** A parameter of drone i's ArduPilot set through the lab's own MAVLink port (as Mission Planner would): what it holds now. */
    public float setParam(int i, String name, float value) throws Exception {
        return lab.drones().get(i).fc.setParam(name, value, 2000);
    }

    /** Above SITL's 3S pack (12.6 V, it stays there): an arming voltage it never reaches. */
    static final float NEVER_ARM_VOLTS = 20;

    /**
     * Drone i's ArduPilot made to refuse to arm, as a pack too low would (2026-11-25, AG-LAB: a reserve whose launch is
     * refused): its battery's arming voltage (BATT_ARM_VOLT, which Drone setup sets to 0) put above SITL's 12.6 V - its
     * pre-arm checks fail and it says so. on false: 0 again, it arms. Returns what ArduPilot holds now.
     */
    public float refuseArming(int i, boolean on) throws Exception {
        float want = on ? NEVER_ARM_VOLTS : 0;
        float got = setParam(i, "BATT_ARM_VOLT", want);
        if (Math.abs(got - want) > 0.01) throw new IllegalStateException("BATT_ARM_VOLT " + want + " not taken: " + got);
        return got;
    }

    /**
     * Drone i's link to DRAUPNE Link cut until {@link #restore} (2026-11-25, T3 in the test plan: link loss with the real
     * phone app) - as its phone's 4G gone: both ways silent, nothing closed, so DRAUPNE Link loses it and the drone flies
     * by its phone's own link-loss rule (a follower holds 2 min, then RTL; the lead AP-5, a phone drone's app only).
     * ArduPilot, its camera and its flight controller's cable run on: armed, mode and position stay readable here. A
     * phone drone or a fleet-only one (fleetOnlyIndex) alike. Throws for an i the lab has no drone for.
     */
    public void cut(int i) {
        if (!lab.cutLink(i, true)) throw new IllegalArgumentException("no drone " + i + " with a link here (" + size() + " drones)");
    }

    /** Drone i's link to DRAUPNE Link back after {@link #cut} (T3). A drone broken by the BTR stays gone. */
    public void restore(int i) {
        if (!lab.cutLink(i, false)) throw new IllegalArgumentException("no drone " + i + " with a link here (" + size() + " drones)");
    }

    /** T3: whether drone i's link to DRAUPNE Link is down by the lab's hand now (cut, the PC gone, or broken by the BTR). */
    public boolean linkCut(int i) {
        return lab.linkCut(i);
    }

    /**
     * T3: DRAUPNE Link gone for every phone at once (the PC lost: each phone drone's and fleet-only drone's link cut, as
     * {@link #cut}) until {@link #pcBack}. Returns how many drones lost it.
     */
    public int pcGone() {
        return lab.cutAll(true);
    }

    /** T3: DRAUPNE Link back for every drone after {@link #pcGone} (or single cuts). Returns how many. */
    public int pcBack() {
        return lab.cutAll(false);
    }

    /** The BTR's state as the lab writes it for DRAUPNE Link, or null without a scenario. */
    public LabBtrLink.State btr() {
        return LabBtrLink.read();
    }

    /** Where the BTR is now {lat, lon}, or null. */
    public double[] btrAt() {
        LabBtrLink.State s = btr();
        return s == null ? null : new double[]{s.lat(), s.lon()};
    }

    // ------------------------------------------------------------------ P3 (2026-11-25): what ArduPilot holds and reads

    /** P3: how long a one-frame read waits for ArduPilot's answer (ms). */
    public static final long READ_MS = 1500;
    /** P3: how long the route's read may take, every item (ms). */
    public static final long MISSION_READ_MS = 5000;
    /** MAV_CMD_REQUEST_MESSAGE: ArduPilot sends the message asked for once, on the link that asked. */
    static final int REQUEST_MESSAGE = 512;

    /**
     * P3: drone i's route as its ArduPilot holds it (the uploaded mission; item 0 its home), read through the lab's own
     * MAVLink connection as a ground station reads it (LabReads.MissionRead, SitlMission's link) - so a scene checks
     * what an UPLOAD or a GO really left there. Null when it can't be read within {@link #MISSION_READ_MS}: no drone i,
     * no answer, or ArduPilot refused (an upload under way on the phone's link).
     */
    public List<MissionItem> missionItems(int i) {
        return missionItems(i, MISSION_READ_MS);
    }

    public List<MissionItem> missionItems(int i, long timeoutMs) {
        MavSession fc = fc(i);
        if (fc == null) return null;
        LabReads.MissionRead read = new LabReads.MissionRead(SitlMission.link(fc, LabReads.MISSION));
        Consumer<MAVLinkPacket> l = p -> read.on(p, MonoClock.ms());
        fc.onPacket(l);
        try {
            long end = MonoClock.ms() + timeoutMs;
            read.start(MonoClock.ms());
            synchronized (read) {
                while (!read.done() && read.failed() == null) {
                    long left = end - MonoClock.ms();
                    if (left <= 0) return null;
                    read.wait(Math.min(left, 100));
                    read.tick(MonoClock.ms());
                }
            }
            return read.done() ? read.items() : null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (RuntimeException e) {
            return null;
        } finally {
            fc.removePacketListener(l);
        }
    }

    /** P3: the route's item drone i's ArduPilot flies to now (MISSION_CURRENT; 0: home), or null within {@link #READ_MS}. */
    public Integer wpCurrent(int i) {
        return readOnce(i, msg_mission_current.MAVLINK_MSG_ID_MISSION_CURRENT, LabReads::missionCurrent, READ_MS);
    }

    /**
     * P3: the radio channels drone i's ArduPilot reads (RC_CHANNELS, µs; the phone's sticks as they arrived), as many as
     * it says it has; null within {@link #READ_MS}.
     */
    public int[] rcIn(int i) {
        return readOnce(i, msg_rc_channels.MAVLINK_MSG_ID_RC_CHANNELS, LabReads::rcChannels, READ_MS);
    }

    /**
     * 2026-11-26 (L13): drone i's GPS fix as its ArduPilot reports it now (GPS_RAW_INT's fix type: 3 a 3D fix, 0 or 1
     * none), -1: nothing within {@link #READ_MS}.
     */
    public int gpsFix(int i) {
        Integer fix = readOnce(i, com.MAVLink.common.msg_gps_raw_int.MAVLINK_MSG_ID_GPS_RAW_INT,
                p -> (int) new com.MAVLink.common.msg_gps_raw_int(MavSession.pad(p)).fix_type, READ_MS);
        return fix == null ? -1 : fix;
    }

    /** P3: drone i's outputs 1 - 16 as its ArduPilot drives them (SERVO_OUTPUT_RAW, µs; the motors), or null within {@link #READ_MS}. */
    public int[] servoOut(int i) {
        return readOnce(i, msg_servo_output_raw.MAVLINK_MSG_ID_SERVO_OUTPUT_RAW, LabReads::servoOutputs, READ_MS);
    }

    /** Drone i's MAVLink session to its ArduPilot (the lab's own); null: no such drone. */
    private MavSession fc(int i) {
        try {
            return lab.drones().get(i).fc;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * One frame of drone i's ArduPilot, fresh: asked for once (REQUEST_MESSAGE, its acknowledgement not waited for) -
     * or the next one of a stream already flowing on the lab's link. Null when none came within timeoutMs.
     */
    private <T> T readOnce(int i, int msgId, Function<MAVLinkPacket, T> parse, long timeoutMs) {
        MavSession fc = fc(i);
        if (fc == null) return null;
        Object got = new Object();
        List<T> value = new ArrayList<>(1);
        Consumer<MAVLinkPacket> l = p -> {
            if (p.msgid != msgId) return;
            T v = parse.apply(p);
            if (v == null) return;
            synchronized (got) {
                if (value.isEmpty()) value.add(v);
                got.notifyAll();
            }
        };
        fc.onPacket(l);
        try {
            long end = MonoClock.ms() + timeoutMs;
            fc.send(new msg_command_long(msgId, 0, 0, 0, 0, 0, 0, REQUEST_MESSAGE, (short) Math.max(1, fc.fcSysId()), (short) 1, (short) 0,
                    MavSession.GCS_SYSID, MavSession.GCS_COMPID, true).pack());
            synchronized (got) {
                while (value.isEmpty()) {
                    long left = end - MonoClock.ms();
                    if (left <= 0) return null;
                    got.wait(left);
                }
                return value.get(0);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (java.io.IOException | RuntimeException e) {
            return null;
        } finally {
            fc.removePacketListener(l);
        }
    }

    @Override
    public void close() {
        // P1: the census asks this lab no more (a press after it: as without a lab)
        closed = true;
        if (armedSense != null) de.droiddrone.bench.Census.lab(null);
        if (faultSense != null) de.droiddrone.bench.AppRig.labFaults(null); // 2026-12-01 (lab): a closed lab's faults are no scene's
        lab.close();
    }
}
