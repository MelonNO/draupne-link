package de.droiddrone.pc.rover.setup;

import com.fazecast.jSerialComm.SerialPort;
import de.droiddrone.pc.setup.BetaflightUsb;
import de.droiddrone.pc.setup.ardu.ArduUsb;
import de.droiddrone.pc.setup.ardu.MavSession;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * "Set up a new rover", step 5: the rover setup's own USB search (round 8: a factory-new Pixhawk 6X). As ArduUsb's -
 * a port is listened to, nothing is written until its board speaks - with three differences, for the rover only (the
 * drones' search is unchanged):
 * <ul>
 *   <li>a Pixhawk running PX4 is looked at too: PX4 and its bootloader show on USB as vendor 0x3185 ("PX4 FMU v6X.x",
 *       "PX4 BL FMU v6X.x"), which the drones' list of flight-controller vendors lacks - so the page can say "PX4"
 *       instead of "nothing heard";</li>
 *   <li>one board on two ports is one board: ArduPilot on a Pixhawk 6X has a second USB port (SERIAL8), MAVLink on the
 *       first rover - both send heartbeats. Ports whose boards give the same chip id ({@link BoardId}) and system id are
 *       taken as one (the first); boards that differ, or don't say, are still refused;</li>
 *   <li>what was seen but said nothing, and what was in use, is kept for the page's words.</li>
 * </ul>
 */
public final class RoverUsb {
    /** PX4's USB vendor id on the Pixhawk 6X, its firmware's and its bootloader's (PX4's boards/px4/fmu-v6x defconfigs). */
    public static final int VID_PX4 = 0x3185;

    private RoverUsb() {
    }

    /** What a search found: the board (or null), the ports that said nothing, the ports another program holds. */
    public record Search(ArduUsb.Found found, List<BetaflightUsb.Port> silent, List<BetaflightUsb.Port> busy) {
    }

    /** A port the drones' search leaves out that a Pixhawk with PX4, or in PX4's bootloader, shows. */
    public static boolean px4Port(int vendorId, String description) {
        if (vendorId == VID_PX4) return true;
        String d = description == null ? "" : description.toLowerCase(Locale.ROOT);
        return d.contains("px4");
    }

    /** The drones' flight-controller ports, and (on this PC's own USB) any PX4 port beside them. */
    public static List<BetaflightUsb.Port> ports() {
        List<BetaflightUsb.Port> l = new ArrayList<>(BetaflightUsb.findFlightControllers());
        if (BetaflightUsb.standingIn()) return l; // the test bench's USB: its own list only
        for (SerialPort p : SerialPort.getCommPorts()) {
            String name = p.getSystemPortName();
            if (l.stream().anyMatch(x -> x.systemName().equals(name))) continue;
            if (px4Port(p.getVendorID(), p.getPortDescription() + " " + p.getDescriptivePortName())) {
                l.add(new BetaflightUsb.Port(name, p.getDescriptivePortName()));
            }
        }
        return l;
    }

    /**
     * Every port listened to in turn; a board that speaks MAVLink is opened as a session. Several: taken as one when
     * they are one board on two ports, else all closed and refused (which one would be written is not the pilot's to
     * guess).
     */
    public static Search find() throws IOException, InterruptedException {
        List<ArduUsb.Found> found = new ArrayList<>();
        List<BetaflightUsb.Port> silent = new ArrayList<>(), busy = new ArrayList<>();
        for (BetaflightUsb.Port p : ports()) {
            MavSession.Wire wire;
            try {
                wire = ArduUsb.open(p);
            } catch (IOException e) {
                busy.add(p); // Mission Planner, QGroundControl, Betaflight Configurator
                continue;
            }
            if (!ArduUsb.heartbeatOn(wire)) {
                wire.close();
                silent.add(p);
                continue;
            }
            MavSession session = new MavSession(wire);
            if (!session.awaitHeartbeat(ArduUsb.LISTEN_MS)) {
                session.close();
                silent.add(p);
                continue;
            }
            found.add(new ArduUsb.Found(p, session));
        }
        if (found.size() > 1 && !oneBoard(found)) {
            StringBuilder names = new StringBuilder();
            for (ArduUsb.Found f : found) {
                names.append(names.length() == 0 ? "" : ", ").append(f.port().systemName());
                f.session().close();
            }
            throw new IOException("Several boards on USB (" + names + "): plug in one.");
        }
        for (int i = 1; i < found.size(); i++) found.get(i).session().close(); // the same board's other port
        return new Search(found.isEmpty() ? null : found.get(0), List.copyOf(silent), List.copyOf(busy));
    }

    /** All of them one board: the same system id and the same chip id, each said by the board itself. */
    static boolean oneBoard(List<ArduUsb.Found> found) throws InterruptedException {
        BoardId first = null;
        int sys = found.get(0).session().fcSysId();
        for (ArduUsb.Found f : found) {
            if (f.session().fcSysId() != sys) return false;
            BoardId id = BoardId.read(f.session());
            if (id == null) return false;
            if (first == null) first = id;
            else if (!first.same(id)) return false;
        }
        return true;
    }
}
