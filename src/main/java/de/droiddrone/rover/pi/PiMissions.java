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
 * left alone. A route with any item not on {@link #ROUTE_ITEMS} (the allow list) is refused whole, its item's number
 * in the log and the status; a fence never, a rally list only rally points.
 * <p>
 * Threads: parts on the session thread, the Pixhawk's answers on its reader thread, {@link #tick} on the state thread.
 */
final class PiMissions {
    /** MAV_CMD_DO_CHANGE_SPEED. */
    static final int DO_CHANGE_SPEED = 178;
    /**
     * The ALLOW list: the only items a DRAUPNE rover route (mission list) carries - NAV_WAYPOINT 16, NAV_LOITER_TIME 19
     * (wait at a point), NAV_RETURN_TO_LAUNCH 20, NAV_DELAY 93 (wait), DO_JUMP 177, DO_CHANGE_SPEED 178 (capped),
     * DO_SET_REVERSE 194. Anything else never reaches the Pixhawk: DO_AUX_FUNCTION 218 can arm, disarm or run a
     * script's function from inside a route; relays, servos (the diffs and gear stay as the pilot left them), a gripper,
     * NAV_SET_YAW_SPEED 213 (its own speed), script items, items for other vehicles.
     */
    static final java.util.Set<Integer> ROUTE_ITEMS = java.util.Set.of(16, 19, 20, 93, 177, DO_CHANGE_SPEED, 194);
    /** The rally list carries NAV_RALLY_POINT only; the fence list nothing (no fence on a rover: the pilot's answer). */
    static final int NAV_RALLY_POINT = 5100;
    /** DO_JUMP: at most this many repeats (a lap route 100 times is hours); -1 ("forever") never (review 3, 10). */
    static final int DO_JUMP = 177, MAX_JUMP_REPEAT = 100;

    /**
     * Whether an item of this list may go to the Pixhawk: null, else why not. A DO_CHANGE_SPEED above capMs (or not a
     * number) is refused here - the MissionBlock path caps it before it asks.
     */
    static String itemRefused(int missionType, int command, float param2, double capMs) {
        switch (missionType) {
            case MissionUpload.TYPE_MISSION -> {
                if (!ROUTE_ITEMS.contains(command)) return "route item " + command + " is not one a rover route takes";
                if (command == DO_JUMP && (!Float.isFinite(param2) || param2 < 0 || param2 > MAX_JUMP_REPEAT)) {
                    return "a jump repeated " + param2 + " times (0.." + MAX_JUMP_REPEAT + "; never forever)";
                }
                if (command == DO_CHANGE_SPEED && (!Float.isFinite(param2) || param2 < 0)) {
                    // ArduRover drives a negative speed in REVERSE, its size uncapped (builder I): reverse only by DO_SET_REVERSE
                    return "a route speed of " + param2 + " m/s: not a speed (reverse only by DO_SET_REVERSE)";
                }
                if (command == DO_CHANGE_SPEED && param2 > capMs + 1e-3) {
                    return "a route speed of " + param2 + " m/s, above the self-driving speed " + Math.round(capMs * 36) / 10.0 + " km/h";
                }
                return null;
            }
            case MissionUpload.TYPE_RALLY -> {
                return command == NAV_RALLY_POINT ? null : "a rally list takes rally points only (item " + command + ")";
            }
            case MissionUpload.TYPE_FENCE -> {
                return "no fence on a rover (item " + command + ")";
            }
            default -> {
                return "mission list " + missionType;
            }
        }
    }

    private final FcLink fc;
    private final PiTelemetry telemetry;
    private final BooleanSupplier locked;
    private final DoubleSupplier cruiseMs;
    private final MissionBlock.Assembler parts = new MissionBlock.Assembler();
    private final MissionBlockQueue uploads = new MissionBlockQueue(this::make);
    private int saidBlock = -1, saidState = -1;
    /** The highest DO_CHANGE_SPEED of the route on the Pixhawk (or that may be, while an upload runs), m/s; 0 none. */
    private volatile double routeSpeedMs;
    private final java.util.Map<Integer, Double> blockSpeed = new java.util.concurrent.ConcurrentHashMap<>();
    /**
     * The route on the Pixhawk is the one THIS Pi run uploaded and read back item by item (MissionUpload DONE: the count
     * and every item equal to what passed the allow list and the cap) and nothing has written a route since: only then may
     * it start (review 3, 1a). Any other route - from before this run, another ground station, the tunnel, a failed
     * upload's tail - never starts: "send the route again".
     */
    private volatile boolean routeVerified;
    /** The Pixhawk's id of the route it took from this Pi (MISSION_ACK opaque_id), and of the route it holds now (MISSION_CURRENT); 0: not said. */
    private volatile long ackedId, verifiedId, currentId;
    /** The route on the Pixhawk has run to its end (MISSION_CURRENT state COMPLETE, or "Mission Complete" said). */
    private volatile boolean routeComplete;
    /** Told when a route is written (a block offered, the tunnel): "continue without link" ends with its route. */
    private volatile Runnable onNewRoute = () -> { };
    private long saidAt;

    PiMissions(FcLink fc, PiTelemetry telemetry, BooleanSupplier locked, DoubleSupplier cruiseMs) {
        this.fc = fc;
        this.telemetry = telemetry;
        this.locked = locked;
        this.cruiseMs = cruiseMs;
        for (int id : new int[]{msg_mission_request_int.MAVLINK_MSG_ID_MISSION_REQUEST_INT, msg_mission_request.MAVLINK_MSG_ID_MISSION_REQUEST,
                msg_mission_ack.MAVLINK_MSG_ID_MISSION_ACK, msg_mission_count.MAVLINK_MSG_ID_MISSION_COUNT,
                msg_mission_item_int.MAVLINK_MSG_ID_MISSION_ITEM_INT, com.MAVLink.common.msg_mission_current.MAVLINK_MSG_ID_MISSION_CURRENT,
                com.MAVLink.common.msg_statustext.MAVLINK_MSG_ID_STATUSTEXT}) {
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
                // a speed above the self-driving speed is capped below, never refused here; a negative or non-finite one is
                boolean plainSpeed = m.command == DO_CHANGE_SPEED && Float.isFinite(m.param2) && m.param2 >= 0
                        || m.command == DO_JUMP && Float.isFinite(m.param2) && m.param2 > MAX_JUMP_REPEAT; // capped below
                String why = itemRefused(b.missionType, m.command, plainSpeed ? 0f : m.param2, cruiseMs.getAsDouble());
                if (why != null) {
                    telemetry.queueRecord(MissionBlock.STATUS_RECORD, MissionBlock.status(b.blockId, MissionUpload.FAILED, 0, why));
                    RoverPi.logLine("route " + b.blockId + " refused: item " + m.seq + ": " + why);
                    return;
                }
            }
            MissionBlock c = capped(b);
            if (c == null) {
                telemetry.queueRecord(MissionBlock.STATUS_RECORD, MissionBlock.status(b.blockId, MissionUpload.FAILED, 0, "its speed could not be capped"));
                return;
            }
            if (c.missionType == MissionUpload.TYPE_MISSION) {
                routeVerified = false; // the Pixhawk's route is being replaced: none may start until this one is read back
                routeComplete = false;
                onNewRoute.run();
                double max = 0;
                for (MissionItem m : c.items) if (m.command == DO_CHANGE_SPEED) max = Math.max(max, m.param2);
                blockSpeed.put(c.blockId, max);
                routeSpeedMs = Math.max(routeSpeedMs, max); // until it is known which route the Pixhawk keeps
            }
            if (uploads.offer(c, FcLink.now())) say(b.blockId);
        } else {
            say(p.blockId);
        }
    }

    /** The block with every DO_CHANGE_SPEED at most the self-driving limit (null: it could not be made). */
    private MissionBlock capped(MissionBlock b) {
        double cap = cruiseMs.getAsDouble();
        boolean any = false;
        List<MissionItem> out = new ArrayList<>(b.items.size());
        for (MissionItem m : b.items) {
            if (m.command == DO_JUMP && m.param2 > MAX_JUMP_REPEAT) {
                out.add(new MissionItem(m.seq, m.frame, m.command, m.autocontinue, m.param1, MAX_JUMP_REPEAT, m.param3, m.param4, m.x, m.y, m.z));
                any = true;
            } else if (m.command == DO_CHANGE_SPEED && (m.param2 > cap || Float.isNaN(m.param2))) {
                out.add(new MissionItem(m.seq, m.frame, m.command, m.autocontinue, m.param1, (float) cap, m.param3, m.param4, m.x, m.y, m.z));
                any = true;
            } else {
                out.add(m);
            }
        }
        if (!any) return b;
        RoverPi.logLine("route " + b.blockId + ": a speed above the self-driving speed capped at " + Math.round(cap * 36) / 10.0 + " km/h");
        return rebuild(b, out);
    }

    /** A block with other items under the same id and list (MissionBlock has no public maker: through its own parts). */
    static MissionBlock rebuild(MissionBlock b, List<MissionItem> items) {
        MissionBlock.Assembler a = new MissionBlock.Assembler();
        MissionBlock whole = null;
        for (byte[] d : MissionBlock.packets(b.blockId, b.missionType, items)) whole = a.offer(MissionBlock.readPart(d, 1, d.length - 1));
        return whole; // null: never the uncapped one
    }

    /** The highest speed a route on the Pixhawk may ask (its DO_CHANGE_SPEED items), m/s, 0: none known. */
    double routeSpeedMs() {
        return routeSpeedMs;
    }

    /** A DO_CHANGE_SPEED route item that went to the Pixhawk through the tunnel. */
    void tunnelRouteSpeed(double ms) {
        if (ms > routeSpeedMs) routeSpeedMs = ms;
    }

    /** A route written through the tunnel (count, item, clear): not one this Pi read back - none may start. */
    void routeTouched() {
        routeVerified = false;
        routeComplete = false;
        onNewRoute.run();
    }

    void onNewRoute(Runnable r) {
        onNewRoute = r == null ? () -> { } : r;
    }

    /** The route has run to its end ("continue without link" ends with it). */
    boolean routeComplete() {
        return routeComplete;
    }

    /** A route started from its first item (the Pi's START): not at its end any more. */
    void routeStarted() {
        routeComplete = false;
    }

    /**
     * The route on the Pixhawk may start: this Pi run uploaded and read it back, nothing wrote one since, and the
     * Pixhawk's own route id (when it says one) is still the one it gave for that upload.
     */
    boolean routeVerified() {
        long v = verifiedId, c = currentId;
        return routeVerified && (v == 0 || c == 0 || v == c);
    }

    /** Five times a second: the upload's timeouts and its status to the PC. */
    void tick(long now) {
        uploads.tick(now);
        int ended = uploads.lastEnded();
        if (ended != MissionBlockQueue.OWN) {
            int[] st = uploads.status(ended);
            Double sp = blockSpeed.remove(ended);
            if (st != null && st[0] == MissionUpload.DONE && sp != null) { // this route is the Pixhawk's now, read back
                routeSpeedMs = sp;
                verifiedId = ackedId;
                routeVerified = true;
            } else if (st != null && st[0] == MissionUpload.FAILED && sp != null) { // a partial route may be left: cleared
                routeVerified = false;
                routeSpeedMs = 0;
                fc.send(new com.MAVLink.common.msg_mission_clear_all(fc.target(), (short) FcLink.TARGET_COMPONENT, (short) 0,
                        FcLink.GCS_SYSID, FcLink.GCS_COMPID, true).pack());
                RoverPi.logLine("route " + ended + " failed: the Pixhawk's route cleared");
            }
            say(ended);
        }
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
        // a route's DONE only once the tick has taken it as read back (routeVerified): the upload ends on the Pixhawk's
        // thread, and a repeated part said it in the gap before - the PC's START 0.1 s later was refused (round 4, DEMO)
        if (s[0] == MissionUpload.DONE && blockSpeed.containsKey(block)) return;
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
        if (p.compid != 1) return;
        if (p.msgid == com.MAVLink.common.msg_mission_current.MAVLINK_MSG_ID_MISSION_CURRENT) {
            com.MAVLink.common.msg_mission_current c = new com.MAVLink.common.msg_mission_current(p);
            currentId = c.mission_id;
            if (c.mission_state == 5) routeComplete = true; // MISSION_STATE_COMPLETE
            else if (c.mission_state == 3) routeComplete = false; // ACTIVE
            return;
        }
        if (p.msgid == com.MAVLink.common.msg_statustext.MAVLINK_MSG_ID_STATUSTEXT) {
            String t = new com.MAVLink.common.msg_statustext(p).getText();
            if (t != null && t.contains("Mission Complete")) routeComplete = true;
            return;
        }
        MissionUpload u = uploads.current();
        if (u == null) return;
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
                if (a.mission_type == t && a.target_system == FcLink.GCS_SYSID) {
                    if (t == MissionUpload.TYPE_MISSION && a.type == MissionUpload.ACK_ACCEPTED) {
                        ackedId = a.opaque_id;
                        // the Pixhawk holds this route now: MISSION_CURRENT (once a second) still named the old one, and a
                        // START within that second was refused (a second, other route; round 4, DEMO)
                        currentId = a.opaque_id;
                    }
                    u.onAck(a.type, now);
                }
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
