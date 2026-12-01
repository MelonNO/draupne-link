/*
 *  This file is part of DRAUPNE Flight, based on DroidDrone.
 *
 *  DroidDrone is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  DroidDrone is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with DroidDrone.  If not, see <https://www.gnu.org/licenses/>.
 */

package de.droiddrone.common;

/**
 * DRAUPNE Flight (fleet PRD FD-1, FD-2): what a drone the PC doesn't pilot tells its commander, twice a second while it
 * is commanded (FleetCmd) - [0x38][version 1] then: lat, lon (1e7 i32), height above sea level (dm i32), velocity east,
 * north, up (cm/s i16 each), battery % (u8, 255 not known), flags (u8: armed, GNSS 3D, landed, pilot session up, PC
 * heard, held by ArduPilot's avoidance, on ArduPilot's own way home), ArduPilot mode (u8, 255 not known), the follower's phase (u8, 255 none), error radius (dm u16), home height
 * above sea level (dm i32), the route upload's block (u16), state (u8) and percent (u8). 34 bytes. Then (fleet RT-9)
 * RTL_ALT as ArduPilot last answered it (dm u16 above home, 65535 not known): 36 bytes. An older PC reads the first 34;
 * a report of 34 (an older phone) reads as not known. Then (fleet) the sender's sequence (u16, counting up from a random
 * start, {@link SeqGate}): 38 bytes - the PC drops a report older than its newest (a delayed datagram overwrote a newer
 * one); an older phone's report has none ({@link #seq} -1, always taken). Then (fleet I-015, 2026-11-25) what the
 * phone holds of its role, so that a PC started again learns it back: its SAFE TO AUTOLAUNCH mark's id (i32, 0 none)
 * and the role the PC last gave it ({@link FleetCmd#ROLE}: u8, {@link #ROLE_NONE} ...): 43 bytes - an older phone's
 * report reads as none. Java 11.
 */
public final class FleetStatus {
    public static final byte PACKET = 0x38;
    public static final int VERSION = 1, BYTES = 34, WITH_RTL_BYTES = 36, WITH_SEQ_BYTES = 38, WITH_ROLE_BYTES = 43;
    /** I-015: the roles a PC gives a drone that it holds and reports back (DISCARD LEAD's waiting ones, AUTOLAUNCH's hold). */
    public static final int ROLE_NONE = 0, ROLE_HOLD = 1, ROLE_WAITING = 2, ROLE_ON_GROUND = 3;
    /** I-015: its phone's SAFE TO AUTOLAUNCH mark (0: none), and the role its PC gave it. */
    public int markId, role = ROLE_NONE;
    /**
     * 2026-11-25 (test day, AG-REVIEW): the report carried markId and role (decode). An older phone's doesn't: it keeps
     * no role, so a PC that gives it one again until its reports say it gave it for ever.
     */
    public boolean roleSaid;
    /** The sender's sequence (0..65535); -1 none (an older phone; or encode: the next of this app's own). */
    public int seq = -1;
    private static final java.util.concurrent.atomic.AtomicInteger NEXT = new java.util.concurrent.atomic.AtomicInteger(SeqGate.randomStart());
    /** RTL_ALT on the FC as it answered (dm above home); -1 not known. */
    public int rtlAltDm = -1;
    public static final int ARMED = 1, GNSS = 2, LANDED = 4, PILOTED = 8, PC_HEARD = 16;
    /**
     * Q-28 (2026-11-25, the pilot: "Respect avoidance"): a follower held by ArduPilot's own collision avoidance - its phone
     * waits with the group's GUIDED target until ArduPilot resumes it (group.FcOwnStop). An older PC skips the bit.
     */
    public static final int AVOIDING = 32;
    /**
     * Q-62 (2026-11-25, the pilot: "Keep ArduPilot's RTL: it goes home; the group lets it go"): a follower ArduPilot takes
     * home by a way of its own - an RTL, Smart RTL or Auto RTL its phone didn't ask for (its fence, a failsafe), or the
     * LAND it went on to from there. Its phone keeps it: no GUIDED target, no mode (group.FcOwnStop). An older PC skips the bit.
     */
    public static final int OWN_WAY_HOME = 64;

    public double lat, lon, altAmsl, velE, velN, velU, errM, homeAmsl;
    public int battery = 255, flags, mode = 255, phase = 255, routeBlock, routeState, routePercent;

    public boolean has(int flag) {
        return (flags & flag) != 0;
    }

    public byte[] encode() {
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(WITH_ROLE_BYTES);
        b.put(PACKET).put((byte) VERSION)
                .putInt(i(lat * 1e7)).putInt(i(lon * 1e7)).putInt(i(altAmsl * 10))
                .putShort(s(velE * 100)).putShort(s(velN * 100)).putShort(s(velU * 100))
                .put((byte) battery).put((byte) flags).put((byte) mode).put((byte) phase)
                .putShort((short) Math.max(0, Math.min(65535, Math.round(errM * 10))))
                .putInt(i(homeAmsl * 10))
                .putShort((short) routeBlock).put((byte) routeState).put((byte) routePercent);

        b.putShort((short) (rtlAltDm < 0 ? 65535 : Math.min(65534, rtlAltDm)));
        b.putShort((short) (seq >= 0 ? seq : NEXT.getAndIncrement()));
        b.putInt(markId).put((byte) role);
        return b.array();
    }

    /** A report, or null: not one, cut short, another version. */
    public static FleetStatus decode(byte[] d, int len) {
        if (d == null || len < BYTES || d.length < BYTES || d[0] != PACKET || d[1] != VERSION) return null;
        java.nio.ByteBuffer b = java.nio.ByteBuffer.wrap(d, 2, BYTES - 2);
        FleetStatus s = new FleetStatus();
        s.lat = b.getInt() / 1e7;
        s.lon = b.getInt() / 1e7;
        s.altAmsl = b.getInt() / 10.0;
        s.velE = b.getShort() / 100.0;
        s.velN = b.getShort() / 100.0;
        s.velU = b.getShort() / 100.0;
        s.battery = b.get() & 0xff;
        s.flags = b.get() & 0xff;
        s.mode = b.get() & 0xff;
        s.phase = b.get() & 0xff;
        s.errM = (b.getShort() & 0xffff) / 10.0;
        s.homeAmsl = b.getInt() / 10.0;
        s.routeBlock = b.getShort() & 0xffff;
        s.routeState = b.get() & 0xff;
        s.routePercent = b.get() & 0xff;
        if (Math.abs(s.lat) > 90 || Math.abs(s.lon) > 180) return null;
        if (len >= WITH_RTL_BYTES && d.length >= WITH_RTL_BYTES) { // RT-9: RTL_ALT read back (an older phone: not known)
            int r = (d[BYTES] & 0xff) << 8 | (d[BYTES + 1] & 0xff);
            s.rtlAltDm = r == 65535 ? -1 : r;
        }
        if (len >= WITH_SEQ_BYTES && d.length >= WITH_SEQ_BYTES) s.seq = (d[WITH_RTL_BYTES] & 0xff) << 8 | (d[WITH_RTL_BYTES + 1] & 0xff);
        if (len >= WITH_ROLE_BYTES && d.length >= WITH_ROLE_BYTES) { // I-015 (an older phone: none)
            s.markId = (d[WITH_SEQ_BYTES] & 0xff) << 24 | (d[WITH_SEQ_BYTES + 1] & 0xff) << 16 | (d[WITH_SEQ_BYTES + 2] & 0xff) << 8
                    | (d[WITH_SEQ_BYTES + 3] & 0xff);
            s.role = d[WITH_SEQ_BYTES + 4] & 0xff;
            s.roleSaid = true;
        }
        return s;
    }

    /** Saturated, NaN 0: a cast of a larger number wrapped it round to the other sign (or another real place). */
    private static int i(double v) {
        return (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, Math.round(v)));
    }

    private static short s(double v) {
        return (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(v)));
    }
}
