package de.droiddrone.pc.fleet;

import de.droiddrone.common.FleetProtocol;
import de.droiddrone.pc.air.virt.VirtualFleetPhone;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static de.droiddrone.common.PacketIds.NAME_QUERY;
import static de.droiddrone.common.PacketIds.NAME_REPLY;

/**
 * 2026-11-26 (Q-99 flyable demo; the pilot: "The demo must make it possible to fly with all the drones and seem like it
 * is the correct stuff"): DEMO mode's ArduPilot drones for the wedge, in this program - each the phone's fleet role
 * over a real UDP socket with a kinematic copter ({@link VirtualFleetPhone}), made flyable: the pilot's stick frames fly
 * it, its telemetry is the OSD's, its camera ({@link DemoCamera}) streams while it is in session. Announced with DEMO's
 * virtual fleet as extras, they answer name queries as a phone does, so the name service finds them - the PHONE list,
 * FLEET, the map, all VIRTUAL - and the window's own CONNECT and fleet logic (FleetOps) fly them as real drones.
 * <p>
 * 2026-11-27 Q-99 demo, shared world (the pilot: "Remove the already spawned wedge, keep the moving envoirments and let
 * other drones be called to demonstrate the wedge", "keep all drones around the airport"): the start picture is all of
 * them ON THE GROUND, disarmed, in a row round the place given ({@link #rowPlace}: open ground by DEMO's launch point,
 * where its six and the scenario stand), on DEMO's one ground ({@link #GROUND}) - each to be marked SAFE TO AUTOLAUNCH
 * by the window. Nothing flies and nothing is in a group: the pilot flies one (PILOT UAV, ARM, up) and builds the wedge
 * round it with CALL RESERVE, as with real drones. Before, a lead and six followers stood in the air round the map's
 * centre, the window connected to the lead and formed the group by itself, and three reserves stood behind.
 * <p>
 * Loopback only: 127.0.0.61 up - clear of the virtual fleet's drones (127.0.0.11 up), the virtual pilot PC
 * (127.0.0.60, VirtualPilotPc) and the SITL lab (127.0.0.100 up). Names: free DRAUPNE phone names the fleet holds for
 * them ({@link Fleet#claimName}), never one of the pilot's phones', never one DEMO's own drones are owed.
 */
public final class WedgeDrones implements AutoCloseable {
    /** The first drone's loopback address 127.0.0.FIRST_HOST, the others the next ones up. */
    public static final int FIRST_HOST = 61;
    /** At most this many: one to fly and nine to call. */
    public static final int COUNT = 10;
    /**
     * 2026-11-27 Q-99 demo (the pilot's own PC, 07:50: "Wedge: not started - no free drone names left"): a drone's name is
     * Mobile + one of the 26 letters, never one of the pilot's phones'. The wedge takes what is left, up to
     * {@link #COUNT}: at least one to fly and three to call.
     */
    public static final int MIN_COUNT = 4;
    /**
     * 2026-12-01 (Q-103; the pilot: "five" - "5, and the scenario works (a lead + 4 called in)"): DEMO's show, one to fly
     * and four to call - what his PC has (26 names, his 10 phones', DEMO's own 11: 5 left). From here on nothing asks for
     * more names; under it the log says what PHONE would free.
     */
    public static final int SHOW_COUNT = 5;
    /**
     * Their ground, AMSL: level, their own (the window's fleet logic takes the same while DEMO runs). 2026-11-27 Q-99 demo
     * (the DEMO bench scene): 100 m, not 0 - a phone sends home 0 for "not known", and FleetOps read every wedge drone's
     * home so: FLEET's HEIGHT "-" for every drone not flown here, GUIDED POINT refused ("isn't reported flying"), a
     * flying one never an airborne reserve. 2026-11-27 Q-99 demo, shared world: DEMO's own drones stand on it too
     * (Fleet.setGroundAmsl).
     */
    public static final double GROUND = 100;
    /**
     * 2026-11-27 Q-99 demo, shared world: the row's spots this far apart, west to east - two launch columns never closer
     * than 20 m (AC-4: ReserveQueue.COLUMN_RADIUS_M twice), as the reserves stood before.
     */
    public static final double ROW_GAP_M = 25;
    /**
     * 2026-11-27 Q-99 demo, shared world ("keep all drones around the airport"): the row's middle this far south of DEMO's
     * launch point (FleetLayout.LAUNCH). Clear of the six (100 m off the layout's places west of it, two 15 m from it
     * looking north and east), of the scenario's four and their units, of the BTR's road (north-west, 50 - 95 m in front
     * of its watcher) and of the virtual pilot PC's drone (90 m north-east): south of it nobody looks and nothing moves.
     */
    public static final double ROW_SOUTH_M = 120;
    /** Each one's battery drains this fast in the air (%/s): 3 % a minute, as the OSD's figures move in a real flight. */
    static final double DRAIN_PER_S = 0.05;
    /** 2026-11-27 Q-99 demo, shared world: the first one's pack (%), each next one this much less - the wedge's battery order. */
    static final double FIRST_BATTERY = 96, BATTERY_STEP = 4;
    public static final String DEVICE = ArduShow.DEVICE;

    private final Fleet fleet;
    private final String key;
    private final double lat, lon;
    private final Consumer<String> log;
    private final Map<String, VirtualFleetPhone> phones = new LinkedHashMap<>();
    private final Map<String, VirtualFleet.Drone> announced = new LinkedHashMap<>();
    private final Map<String, double[]> spots = new LinkedHashMap<>();
    private final List<String> claimed = new ArrayList<>();
    private volatile boolean closed;

    /**
     * 2026-11-27 Q-99 demo, shared world: where the row stands round DEMO's launch point {lat, lon} - {@link #ROW_SOUTH_M}
     * south of it.
     */
    public static double[] rowPlace(double[] launch) {
        return new double[]{launch[0] - ROW_SOUTH_M / 111_320.0, launch[1]};
    }

    /**
     * All of them up on the ground and announced.
     * @param fleet     DEMO's virtual fleet: their key, their names, the announcement
     * @param lat       the row's middle ({@link #rowPlace})
     * @param armIndex  the radio's ARM channel as the PC sends it (frame index, 4 = AUX1; -1 none)
     * @param modeIndex its mode switch channel (frame index; -1 none)
     */
    public WedgeDrones(Fleet fleet, double lat, double lon, int armIndex, int modeIndex, Consumer<String> log) throws IOException {
        this.fleet = fleet;
        this.key = fleet.key();
        this.lat = lat;
        this.lon = lon;
        this.log = log == null ? s -> { } : log;
        try {
            List<String> names = new ArrayList<>();
            for (int i = 0; i < COUNT; i++) {
                String n = fleet.claimName();
                if (n == null) break; // 2026-11-27: the names left (MIN_COUNT)
                claimed.add(n);
                names.add(n);
            }
            if (names.size() < MIN_COUNT)
                throw new IOException("only " + names.size() + " free drone names (" + MIN_COUNT + " needed) - NAME MAP: forget drones no longer used");
            int host = FIRST_HOST;
            for (int i = 0; i < names.size(); i++) {
                // 2026-11-27 Q-99 demo, shared world: west to east along the row, its middle on the place given
                double e = (i - (names.size() - 1) / 2.0) * ROW_GAP_M;
                phone(names.get(i), host++, i, e, 0, FIRST_BATTERY - BATTERY_STEP * i).landed();
            }
            // landed() above: each disarmed on the ground before anything reads it; flyable after (its sticks, its reports)
            for (VirtualFleetPhone p : phones.values()) p.flyable(armIndex, modeIndex);
        } catch (IOException | RuntimeException e) {
            close();
            throw e;
        }
        // 2026-12-01 (Q-103, the pilot: "five", not "forget"): five or more - one to fly, four to call - say no more;
        // before, every row short of ten asked to forget phones
        this.log.accept("Wedge: " + phones.size() + " ArduPilot drones on the ground, to be marked SAFE TO AUTOLAUNCH."
                + (phones.size() < SHOW_COUNT ? " (" + SHOW_COUNT + " if more drone names were free: NAME MAP, forget drones no longer used)" : ""));
    }

    private VirtualFleetPhone phone(String name, int host, int slot, double e, double n, double battery) throws IOException {
        InetAddress bind = InetAddress.getByName("127.0.0." + host);
        VirtualFleetPhone p = new VirtualFleetPhone(name, bind, lat, lon, GROUND, e, n, GROUND, key);
        phones.put(name, p);
        spots.put(name, new double[]{e, n});
        synchronized (p.copter) {
            p.copter.battery = battery;
            p.copter.drainPerS = DRAIN_PER_S;
            p.copter.headingDeg = 0; // north, away from the row
        }
        p.setCamera(new DemoCamera(p, name, slot, log));
        p.onOther(d -> answerName(name, p, d));
        VirtualFleet.Drone node = new VirtualFleet.Drone(bind.getHostAddress(), p.address().getPort());
        announced.put(name, node);
        fleet.announceExtra(node);
        return p;
    }

    /** All of them, west to east along the row. */
    public List<String> names() {
        return new ArrayList<>(phones.keySet());
    }

    /** 2026-11-27 Q-99 demo, shared world: the reserves at the start - every one of them (all on the ground, to be marked). */
    public List<String> reserves() {
        return names();
    }

    /** 2026-11-27 Q-99 demo, shared world: its spot in the row {east, north} (m from {@link #place}); null: none of them. */
    public double[] spot(String name) {
        for (Map.Entry<String, double[]> e : spots.entrySet()) if (e.getKey().equalsIgnoreCase(name)) return e.getValue().clone();
        return null;
    }

    public VirtualFleetPhone phone(String name) {
        for (Map.Entry<String, VirtualFleetPhone> e : phones.entrySet()) if (e.getKey().equalsIgnoreCase(name)) return e.getValue();
        return null;
    }

    public InetSocketAddress addressOf(String name) {
        VirtualFleetPhone p = phone(name);
        return p == null ? null : p.address();
    }

    /** The place the row is round {lat, lon}. */
    public double[] place() {
        return new double[]{lat, lon};
    }

    /**
     * A name query answered as the phone does (VirtualDrone's reply): its name, ArduPilot, where it is, armed or not,
     * whether a PC flies it and which, NORMAL, its status; then the flight block - its heading and ArduPilot mode, for the
     * map's arrow and its AUTOPILOT chip.
     */
    private void answerName(String name, VirtualFleetPhone p, DatagramPacket d) {
        if (closed) return;
        byte[] b = java.util.Arrays.copyOf(d.getData(), d.getLength());
        if (b.length < 1 || b[0] != NAME_QUERY) return;
        if (!key.equals(de.droiddrone.pc.Names.keyOf(b, b.length))) return;
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bytes);
            double[] ll = p.latLon();
            out.writeByte(NAME_REPLY);
            out.writeUTF(key);
            out.writeByte(0);
            out.writeUTF(name);
            out.writeUTF(DEVICE);
            out.writeUTF(VirtualFleetPhone.APP_VERSION);
            out.writeByte(1); // where the drone is
            out.writeByte(1); // from its flight controller
            out.writeInt((int) Math.round(ll[0] * 1e7));
            out.writeInt((int) Math.round(ll[1] * 1e7));
            out.writeShort(0);
            out.writeByte(p.armed() ? 1 : 0);
            InetAddress pilot = p.pilotAddress();
            out.writeByte(pilot != null ? 1 : 0); // flown: a pilot session is up
            byte[] a = pilot == null ? new byte[0] : pilot.getAddress();
            out.writeByte(a.length);
            out.write(a);
            out.writeByte(0); // NORMAL
            boolean fix; // Q-99 (2026-11-26, DEMO CONTROLS' GNSS lost): its check-in says no fix then
            int battery;
            synchronized (p.copter) {
                fix = p.copter.gnssOk;
                battery = (int) Math.round(Math.max(0, Math.min(100, p.copter.battery)));
            }
            // 2026-11-27 B13b (Q-99 demo; the DEMO bench scene: FLEET's BATT said 80 % for every wedge drone): its own
            // battery, as it drains in the air and as DEMO CONTROLS' LOW BATTERY sets it - not a fixed 80
            new FleetProtocol.Status(battery, false, 4, fix ? 1 : 0, fix ? 16 : 2, Short.MIN_VALUE /* temperature not known */, 0, 0, 0).writeTo(out);
            new FleetProtocol.Flight(p.headingDeg(), p.fcMode()).writeTo(out);
            p.sendRaw(bytes.toByteArray(), new InetSocketAddress(d.getAddress(), d.getPort()));
        } catch (IOException ignored) {
            // the next query
        }
    }

    /** All of them gone: their announcement withdrawn, their sockets and threads closed, their names free again. */
    @Override
    public void close() {
        if (closed) return;
        closed = true;
        for (VirtualFleet.Drone node : announced.values()) fleet.withdrawExtra(node);
        announced.clear();
        for (VirtualFleetPhone p : phones.values()) p.close();
        for (String n : claimed) fleet.releaseName(n);
        log.accept("Wedge: its drones are gone.");
    }
}
