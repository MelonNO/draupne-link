package de.droiddrone.rover.pi;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_mission_ack;
import com.MAVLink.common.msg_mission_count;
import com.MAVLink.common.msg_mission_item_int;
import com.MAVLink.common.msg_mission_request;
import com.MAVLink.common.msg_mission_request_int;
import com.MAVLink.common.msg_mission_request_list;
import de.droiddrone.common.MissionBlock;
import de.droiddrone.common.MissionBlockQueue;
import de.droiddrone.common.MissionItem;
import de.droiddrone.common.MissionUpload;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleSupplier;

/**
 * The pilot's routes (MissionBlock, packet 0x33) into the Pixhawk, as the phone uploads a drone's: the parts gathered
 * (MissionBlock.Assembler), one upload at a time (MissionBlockQueue), MAVLink's mission protocol to the Pixhawk and a
 * read-back item by item (MissionUpload), the status to the PC as MissionBlock.STATUS_RECORD.
 * <p>
 * Only from the rover-aware pilot's session (the caller), never while the Pi's lock is on (answered FAILED "locked" -
 * the lock would refuse every MISSION_COUNT and MISSION_ITEM_INT anyway). A DO_CHANGE_SPEED item's speed is capped at
 * the self-driving limit before it goes (the read-back compares with the capped item); a speed of -1 (no change) is
 * left alone. A route with an item that sets a servo (DO_SET_SERVO, DO_REPEAT_SERVO) is refused whole: the diffs and the
 * gear stay as the pilot left them while the rover drives itself.
 * <p>
 * Threads: parts on the session thread, the Pixhawk's answers on its reader thread, {@link #tick} on the state thread.
 */
final class PiMissions {
    /** MAV_CMD_DO_CHANGE_SPEED. */
    static final int DO_CHANGE_SPEED = 178;
    /** MAV_CMD_DO_SET_SERVO, DO_REPEAT_SERVO: never in a route. */
    static final int DO_SET_SERVO = 183, DO_REPEAT_SERVO = 184;

    private final FcLink fc;
    private final PiTelemetry telemetry;
    private final BooleanSupplier locked;
    private final DoubleSupplier autoLimitMs;
    private final MissionBlock.Assembler parts = new MissionBlock.Assembler();
    private final MissionBlockQueue uploads = new MissionBlockQueue(this::make);
    private int saidBlock = -1, saidState = -1;
    private long saidAt;

    PiMissions(FcLink fc, PiTelemetry telemetry, BooleanSupplier locked, DoubleSupplier autoLimitMs) {
        this.fc = fc;
        this.telemetry = telemetry;
        this.locked = locked;
        this.autoLimitMs = autoLimitMs;
        for (int id : new int[]{msg_mission_request_int.MAVLINK_MSG_ID_MISSION_REQUEST_INT, msg_mission_request.MAVLINK_MSG_ID_MISSION_REQUEST,
                msg_mission_ack.MAVLINK_MSG_ID_MISSION_ACK, msg_mission_count.MAVLINK_MSG_ID_MISSION_COUNT,
                msg_mission_item_int.MAVLINK_MSG_ID_MISSION_ITEM_INT}) {
            fc.onMessage(id, this::fromFc);
        }
    }

    /** One part of a block, the payload after the packet byte (the pilot's session thread). */
    void part(byte[] d, int off, int len) {
        MissionBlock.Part p = MissionBlock.readPart(d, off, len);
        if (p == null) return;
        if (locked.getAsBoolean()) {
            telemetry.queueRecord(MissionBlock.STATUS_RECORD, MissionBlock.status(p.blockId, MissionUpload.FAILED, 0, "the rover is LOCKED"));
            RoverPi.logLine("route " + p.blockId + " refused: the rover is LOCKED");
            return;
        }
        MissionBlock b = parts.offer(p);
        if (b != null) {
            for (MissionItem m : b.items) {
                if (m.command == DO_SET_SERVO || m.command == DO_REPEAT_SERVO) { // the diffs and gear stay as the pilot left them
                    telemetry.queueRecord(MissionBlock.STATUS_RECORD, MissionBlock.status(b.blockId, MissionUpload.FAILED, 0, "a route item sets a servo"));
                    RoverPi.logLine("route " + b.blockId + " refused: item " + m.seq + " sets a servo (" + m.command + ")");
                    return;
                }
            }
            MissionBlock c = capped(b);
            if (c == null) {
                telemetry.queueRecord(MissionBlock.STATUS_RECORD, MissionBlock.status(b.blockId, MissionUpload.FAILED, 0, "its speed could not be capped"));
                return;
            }
            if (uploads.offer(c, FcLink.now())) say(b.blockId);
        } else {
            say(p.blockId);
        }
    }

    /** The block with every DO_CHANGE_SPEED at most the self-driving limit (null: it could not be made). */
    private MissionBlock capped(MissionBlock b) {
        double cap = autoLimitMs.getAsDouble();
        boolean any = false;
        List<MissionItem> out = new ArrayList<>(b.items.size());
        for (MissionItem m : b.items) {
            if (m.command == DO_CHANGE_SPEED && (m.param2 > cap || Float.isNaN(m.param2))) {
                out.add(new MissionItem(m.seq, m.frame, m.command, m.autocontinue, m.param1, (float) cap, m.param3, m.param4, m.x, m.y, m.z));
                any = true;
            } else {
                out.add(m);
            }
        }
        if (!any) return b;
        RoverPi.logLine("route " + b.blockId + ": a speed above the self-driving limit capped at " + Math.round(cap * 36) / 10.0 + " km/h");
        return rebuild(b, out);
    }

    /** A block with other items under the same id and list (MissionBlock has no public maker: through its own parts). */
    static MissionBlock rebuild(MissionBlock b, List<MissionItem> items) {
        MissionBlock.Assembler a = new MissionBlock.Assembler();
        MissionBlock whole = null;
        for (byte[] d : MissionBlock.packets(b.blockId, b.missionType, items)) whole = a.offer(MissionBlock.readPart(d, 1, d.length - 1));
        return whole; // null: never the uncapped one
    }

    /** Five times a second: the upload's timeouts and its status to the PC. */
    void tick(long now) {
        uploads.tick(now);
        int ended = uploads.lastEnded();
        if (ended != MissionBlockQueue.OWN) say(ended);
        int cur = uploads.currentBlock();
        if (cur == MissionBlockQueue.OWN) return;
        int[] s = uploads.status(cur);
        if (s != null && (cur != saidBlock || s[0] != saidState || now - saidAt >= 1000)) say(cur);
    }

    private void say(int block) {
        int[] s = uploads.status(block);
        if (s == null) {
            int got = parts.percent(block);
            if (got < 0) return;
            s = new int[]{MissionBlock.RECEIVING, got};
        }
        String reason = uploads.reason(block);
        if ((block != saidBlock || s[0] != saidState) && (s[0] == MissionUpload.DONE || s[0] == MissionUpload.FAILED)) {
            RoverPi.logLine("route " + block + ": " + (s[0] == MissionUpload.DONE ? "on the Pixhawk, read back" : "FAILED - " + reason));
        }
        saidBlock = block;
        saidState = s[0];
        saidAt = FcLink.now();
        telemetry.queueRecord(MissionBlock.STATUS_RECORD, MissionBlock.status(block, s[0], s[1], s[0] == MissionUpload.FAILED ? reason : null));
    }

    private MissionUpload make(int type, List<MissionItem> items) {
        final short mt = (short) type;
        return new MissionUpload(items, new MissionUpload.Link() {
            @Override
            public void sendCount(int count) {
                fc.send(new msg_mission_count(count, fc.target(), (short) FcLink.TARGET_COMPONENT, mt, 0L, FcLink.GCS_SYSID, FcLink.GCS_COMPID, true).pack());
            }

            @Override
            public void sendItem(MissionItem m) {
                fc.send(new msg_mission_item_int(m.param1, m.param2, m.param3, m.param4, m.x, m.y, m.z, m.seq, m.command, fc.target(),
                        (short) FcLink.TARGET_COMPONENT, (short) m.frame, (short) 0, (short) (m.autocontinue ? 1 : 0), mt,
                        FcLink.GCS_SYSID, FcLink.GCS_COMPID, true).pack());
            }

            @Override
            public void sendRequestList() {
                fc.send(new msg_mission_request_list(fc.target(), (short) FcLink.TARGET_COMPONENT, mt, FcLink.GCS_SYSID, FcLink.GCS_COMPID, true).pack());
            }

            @Override
            public void sendRequest(int seq) {
                fc.send(new msg_mission_request_int(seq, fc.target(), (short) FcLink.TARGET_COMPONENT, mt, FcLink.GCS_SYSID, FcLink.GCS_COMPID, true).pack());
            }

            @Override
            public void sendAck(int ackType) {
                fc.send(new msg_mission_ack(fc.target(), (short) FcLink.TARGET_COMPONENT, (short) ackType, mt, 0L, FcLink.GCS_SYSID, FcLink.GCS_COMPID, true).pack());
            }
        }, type);
    }

    /** The Pixhawk's mission talk, to the upload under way (its reader thread). */
    private void fromFc(MAVLinkPacket p) {
        MissionUpload u = uploads.current();
        if (u == null || p.compid != 1) return;
        long now = FcLink.now();
        int t = u.missionType();
        switch (p.msgid) {
            case msg_mission_request_int.MAVLINK_MSG_ID_MISSION_REQUEST_INT -> {
                msg_mission_request_int q = new msg_mission_request_int(p);
                if (q.mission_type == t && q.target_system == FcLink.GCS_SYSID) u.onRequest(q.seq, now);
            }
            case msg_mission_request.MAVLINK_MSG_ID_MISSION_REQUEST -> {
                msg_mission_request q = new msg_mission_request(p);
                if (q.mission_type == t && q.target_system == FcLink.GCS_SYSID) u.onRequest(q.seq, now);
            }
            case msg_mission_ack.MAVLINK_MSG_ID_MISSION_ACK -> {
                msg_mission_ack a = new msg_mission_ack(p);
                if (a.mission_type == t && a.target_system == FcLink.GCS_SYSID) u.onAck(a.type, now);
            }
            case msg_mission_count.MAVLINK_MSG_ID_MISSION_COUNT -> {
                msg_mission_count c = new msg_mission_count(p);
                if (c.mission_type == t && c.target_system == FcLink.GCS_SYSID) u.onCount(c.count, now);
            }
            case msg_mission_item_int.MAVLINK_MSG_ID_MISSION_ITEM_INT -> {
                msg_mission_item_int m = new msg_mission_item_int(p);
                if (m.mission_type == t && m.target_system == FcLink.GCS_SYSID) {
                    u.onItem(new MissionItem(m.seq, m.frame, m.command, m.autocontinue != 0, m.param1, m.param2, m.param3, m.param4,
                            m.x, m.y, m.z), now);
                }
            }
            default -> {
            }
        }
    }
}
