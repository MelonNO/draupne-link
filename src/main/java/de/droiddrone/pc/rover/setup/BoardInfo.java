package de.droiddrone.pc.rover.setup;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_autopilot_version;
import com.MAVLink.minimal.msg_heartbeat;
import de.droiddrone.pc.setup.ardu.MavSession;

import java.io.IOException;
import java.util.function.Consumer;

/**
 * What a board on USB runs now, in words for the owner before its firmware is replaced: the firmware and its version
 * (HEARTBEAT's autopilot, AUTOPILOT_VERSION's flight_sw_version), the vehicle it is set up as (HEARTBEAT's type), and
 * ArduPilot's board id (AUTOPILOT_VERSION's board_version, upper 16 bits; -1 unknown or not ArduPilot's numbering).
 */
public record BoardInfo(String firmware, String vehicle, int boardId, int autopilot, long version) {
    public static final int AUTOPILOT_ARDUPILOT = 3, AUTOPILOT_PX4 = 12;

    public BoardInfo(String firmware, String vehicle, int boardId) {
        this(firmware, vehicle, boardId, -1, -1);
    }

    /** Round 8: its heartbeat says PX4 (a Pixhawk 6X may come with it). */
    public boolean px4() {
        return autopilot == AUTOPILOT_PX4;
    }

    /** Round 8: ArduPilot older than major.minor (its version known): a 4.7 plan's names are not all on it. */
    public boolean olderThan(int major, int minor) {
        if (version <= 0) return false;
        int ma = (int) (version >>> 24 & 0xff), mi = (int) (version >>> 16 & 0xff);
        return ma < major || ma == major && mi < minor;
    }

    /** "ArduPilot 4.7.3, quad". */
    public String describe() {
        return firmware + ", " + vehicle;
    }

    /** Asked of the board (a heartbeat and AUTOPILOT_VERSION, 2 s at most each). */
    public static BoardInfo read(MavSession fc) throws InterruptedException {
        int[] hb = {-1, -1};
        long[] version = {-1, -1};
        Object lock = new Object();
        Consumer<MAVLinkPacket> l = p -> {
            int id = fc.fcSysId();
            if (id > 0 && p.sysid != id) return;
            synchronized (lock) {
                if (p.msgid == msg_heartbeat.MAVLINK_MSG_ID_HEARTBEAT) {
                    msg_heartbeat h = new msg_heartbeat(p);
                    if (h.type == 6) return; // a ground station's, not the board's
                    hb[0] = h.autopilot;
                    hb[1] = h.type;
                } else if (p.msgid == msg_autopilot_version.MAVLINK_MSG_ID_AUTOPILOT_VERSION) {
                    msg_autopilot_version v = new msg_autopilot_version(p);
                    version[0] = v.flight_sw_version;
                    version[1] = v.board_version;
                } else {
                    return;
                }
                lock.notifyAll();
            }
        };
        fc.onPacket(l);
        try {
            try {
                fc.command(BoardId.MAV_CMD_REQUEST_MESSAGE, msg_autopilot_version.MAVLINK_MSG_ID_AUTOPILOT_VERSION, 0, 0, 0, 0, 0, 0, 2000);
            } catch (IOException ignored) {
                // its version unknown
            }
            long end = de.droiddrone.pc.MonoClock.ms() + 2000;
            synchronized (lock) {
                while (hb[0] < 0 || version[0] < 0) {
                    long left = end - de.droiddrone.pc.MonoClock.ms();
                    if (left <= 0) break;
                    lock.wait(left);
                }
            }
        } finally {
            fc.removePacketListener(l);
        }
        int autopilot = hb[0], type = hb[1] >= 0 ? hb[1] : fc.mavType();
        String name = autopilot == AUTOPILOT_ARDUPILOT ? "ArduPilot" : autopilot == AUTOPILOT_PX4 ? "PX4" : autopilot < 0 ? "firmware unknown" : "firmware " + autopilot;
        String fw = version[0] > 0 ? name + " " + (version[0] >>> 24 & 0xff) + "." + (version[0] >>> 16 & 0xff) + "." + (version[0] >>> 8 & 0xff) : name;
        int board = autopilot == AUTOPILOT_ARDUPILOT && version[1] > 0 ? (int) (version[1] >>> 16 & 0xffff) : -1;
        return new BoardInfo(fw, vehicle(type), board, autopilot, version[0]);
    }

    /** MAV_TYPE in words. */
    static String vehicle(int type) {
        return switch (type) {
            case 1 -> "plane";
            case 2 -> "quad";
            case 3 -> "coaxial copter";
            case 4 -> "helicopter";
            case 10 -> "rover";
            case 11 -> "boat";
            case 12 -> "submarine";
            case 13 -> "hexa";
            case 14 -> "octo";
            case 15 -> "tricopter";
            case 19, 20, 21, 22 -> "VTOL";
            case 0 -> "no vehicle set";
            default -> "vehicle type " + type;
        };
    }
}
