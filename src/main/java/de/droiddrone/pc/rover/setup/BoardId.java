package de.droiddrone.pc.rover.setup;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_autopilot_version;
import de.droiddrone.pc.setup.ardu.MavSession;

import java.io.IOException;
import java.util.Arrays;
import java.util.function.Consumer;

/**
 * Which board this is, as its AUTOPILOT_VERSION says: the chip's own id (uid, uid2) and the board id. The rover guide
 * remembers it before RESTART PIXHAWK and works on the board found after only if it is the same (review R4: a board
 * swapped on the cable in the restart window must get nothing written). Held in memory only: never logged, written or
 * shown - {@link #toString()} says nothing of it.
 */
public final class BoardId {
    static final int MAV_CMD_REQUEST_MESSAGE = 512;

    private final long uid, boardVersion;
    private final short[] uid2;

    private BoardId(long uid, short[] uid2, long boardVersion) {
        this.uid = uid;
        this.uid2 = uid2.clone();
        this.boardVersion = boardVersion;
    }

    /** The board's identity, asked for (2 s at most); null when it doesn't say, or says no chip id at all. */
    public static BoardId read(MavSession fc) throws InterruptedException {
        BoardId[] got = {null};
        Object lock = new Object();
        Consumer<MAVLinkPacket> l = p -> {
            if (p.msgid != msg_autopilot_version.MAVLINK_MSG_ID_AUTOPILOT_VERSION) return;
            int id = fc.fcSysId();
            if (id > 0 && p.sysid != id) return;
            msg_autopilot_version v = new msg_autopilot_version(p);
            synchronized (lock) {
                got[0] = new BoardId(v.uid, v.uid2, v.board_version);
                lock.notifyAll();
            }
        };
        fc.onPacket(l);
        try {
            try {
                fc.command(MAV_CMD_REQUEST_MESSAGE, msg_autopilot_version.MAVLINK_MSG_ID_AUTOPILOT_VERSION, 0, 0, 0, 0, 0, 0, 2000);
            } catch (IOException e) {
                return null;
            }
            long end = de.droiddrone.pc.MonoClock.ms() + 2000;
            synchronized (lock) {
                while (got[0] == null) {
                    long left = end - de.droiddrone.pc.MonoClock.ms();
                    if (left <= 0) break;
                    lock.wait(left);
                }
            }
        } finally {
            fc.removePacketListener(l);
        }
        BoardId b = got[0];
        return b == null || b.uid == 0 && Arrays.equals(b.uid2, new short[b.uid2.length]) ? null : b;
    }

    /** The same board (chip id and board id); false against null (a board that doesn't say). */
    public boolean same(BoardId o) {
        return o != null && uid == o.uid && boardVersion == o.boardVersion && Arrays.equals(uid2, o.uid2);
    }

    @Override
    public String toString() {
        return "a board"; // its id never in words: not in a log, not on the screen
    }
}
