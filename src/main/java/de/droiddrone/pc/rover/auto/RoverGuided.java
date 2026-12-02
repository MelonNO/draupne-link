package de.droiddrone.pc.rover.auto;

import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.setup.ardu.MavSession;
import de.droiddrone.pc.setup.ardu.TunnelWire;

import java.io.IOException;
import java.util.function.BooleanSupplier;

/**
 * Click-to-go's one command (rover round 2): DO_REPOSITION through the rover's tunnel - "change to GUIDED", the place,
 * the self-driving limit as its speed - which the rover's Pi lets through only by GUIDED's rule (unlocked, the pilot's
 * fresh frames, a position, both diffs and the gear at an end and settled, not within 1 s of a STOP) and caps at the
 * self-driving limit. The tunnel is opened first (its first frame, then the Pixhawk's heartbeat names its id); right
 * before the place goes the pilot's wish is asked again, so a STOP pressed meanwhile is never overtaken by it. Never on
 * Swing's thread.
 */
public final class RoverGuided {
    private RoverGuided() {
    }

    /** DO_REPOSITION; its "change to GUIDED" flag; MAV_FRAME_GLOBAL_RELATIVE_ALT_INT (a rover drives on the ground: 0). */
    static final int CMD_DO_REPOSITION = 192, CHANGE_TO_GUIDED = 1, FRAME_RELATIVE_ALT = 6;
    /** The tunnel opened within this, or the place is not sent at all. */
    static final long OPEN_MS = 2500, ANSWER_MS = 3000;
    public static final String STOPPED = "stopped before it went";

    /**
     * @param stillWanted asked right before the place goes: false (STOP, another start) - nothing sent
     * @return null: ArduRover took it (COMMAND_ACK accepted); else why not, in a few words
     */
    public static String send(MavSession.Wire wire, double lat, double lon, double speedMs, BooleanSupplier stillWanted) {
        if (!(Math.abs(lat) <= 90 && Math.abs(lon) <= 180)) return "no place";
        try (MavSession s = new MavSession(wire, false)) {
            if (!s.openTunnel(OPEN_MS)) return "no answer through the rover's tunnel";
            if (!stillWanted.getAsBoolean()) return STOPPED;
            int r = s.commandInt(CMD_DO_REPOSITION, (float) speedMs, CHANGE_TO_GUIDED, (int) Math.round(lat * 1e7),
                    (int) Math.round(lon * 1e7), 0f, FRAME_RELATIVE_ALT, ANSWER_MS);
            return r == 0 ? null : r < 0 ? "the rover said no, or did not answer" : refused(r);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "stopped";
        } catch (Exception e) {
            return e.getMessage() == null ? e.toString() : e.getMessage();
        }
    }

    /** ArduRover's MAV_RESULT for the place, in words. */
    static String refused(int result) {
        return switch (result) {
            case 1 -> "ArduRover is busy: try again";
            case 2 -> "ArduRover refused it (DENIED)";
            case 4 -> "ArduRover could not take GUIDED (no position estimate yet?)";
            default -> "ArduRover refused (" + result + ")";
        };
    }

    /**
     * The rover's tunnel for the self-driving controls: the link's tunnel answers (TunnelWire's reading), written by
     * ControlLink.sendRoverTunnel (the tunnel's own rules plus DO_REPOSITION).
     */
    public static MavSession.Wire wire(ControlLink link) {
        TunnelWire answers = new TunnelWire(link);
        return new MavSession.Wire() {
            @Override
            public void write(byte[] data) throws IOException {
                link.sendRoverTunnel(data); // not sent (no pilot session): the session asks again, as TunnelWire's
            }

            @Override
            public int read(byte[] buf, int timeoutMs) throws IOException {
                return answers.read(buf, timeoutMs);
            }

            @Override
            public void close() {
                answers.close();
            }
        };
    }
}
