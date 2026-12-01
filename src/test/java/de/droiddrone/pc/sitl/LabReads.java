package de.droiddrone.pc.sitl;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_mission_ack;
import com.MAVLink.common.msg_mission_count;
import com.MAVLink.common.msg_mission_current;
import com.MAVLink.common.msg_mission_item_int;
import com.MAVLink.common.msg_rc_channels;
import com.MAVLink.common.msg_servo_output_raw;
import de.droiddrone.common.MissionItem;
import de.droiddrone.common.MissionUpload;

import java.util.ArrayList;
import java.util.List;

/**
 * P3 (2026-11-25, SITL flights pressing the buttons): what a lab scene reads back from ArduPilot itself, through the
 * lab's own MAVLink connection (LabForBench.missionItems, wpCurrent, rcIn, servoOut) - here without the connection:
 * the frames read, and the mission's download as ArduPilot's mission protocol has it. Pure, so the tests run it
 * without SITL (LabReadsTest).
 */
final class LabReads {
    /** MAV_MISSION_TYPE_MISSION: the route (not the fence, not the rally points). */
    static final int MISSION = MissionUpload.TYPE_MISSION;

    private LabReads() {
    }

    /** MISSION_CURRENT's item (the one flown to, 0 home); null: another frame. */
    static Integer missionCurrent(MAVLinkPacket p) {
        if (p == null || p.msgid != msg_mission_current.MAVLINK_MSG_ID_MISSION_CURRENT) return null;
        return new msg_mission_current(p).seq;
    }

    /** RC_CHANNELS: the channels ArduPilot reads, in µs, as many as it says it has (chancount; 0: none); null: another frame. */
    static int[] rcChannels(MAVLinkPacket p) {
        if (p == null || p.msgid != msg_rc_channels.MAVLINK_MSG_ID_RC_CHANNELS) return null;
        msg_rc_channels m = new msg_rc_channels(p);
        int[] all = {m.chan1_raw, m.chan2_raw, m.chan3_raw, m.chan4_raw, m.chan5_raw, m.chan6_raw, m.chan7_raw, m.chan8_raw,
                m.chan9_raw, m.chan10_raw, m.chan11_raw, m.chan12_raw, m.chan13_raw, m.chan14_raw, m.chan15_raw, m.chan16_raw,
                m.chan17_raw, m.chan18_raw};
        int n = Math.max(0, Math.min(all.length, m.chancount));
        return java.util.Arrays.copyOf(all, n);
    }

    /** SERVO_OUTPUT_RAW of outputs 1 - 16 (its port 0), in µs; null: another frame or another port. */
    static int[] servoOutputs(MAVLinkPacket p) {
        if (p == null || p.msgid != msg_servo_output_raw.MAVLINK_MSG_ID_SERVO_OUTPUT_RAW) return null;
        msg_servo_output_raw m = new msg_servo_output_raw(p);
        if (m.port != 0) return null;
        return new int[]{m.servo1_raw, m.servo2_raw, m.servo3_raw, m.servo4_raw, m.servo5_raw, m.servo6_raw, m.servo7_raw, m.servo8_raw,
                m.servo9_raw, m.servo10_raw, m.servo11_raw, m.servo12_raw, m.servo13_raw, m.servo14_raw, m.servo15_raw, m.servo16_raw};
    }

    /**
     * The route as ArduPilot holds it, read as a ground station reads it: MISSION_REQUEST_LIST, its MISSION_COUNT, each
     * item asked for (MISSION_REQUEST_INT) and answered (MISSION_ITEM_INT), a MISSION_ACK to end it. Item 0 is home, as
     * ArduPilot keeps it. Silence of {@link #ASK_AGAIN_MS} asks again, {@link #TRIES} times; ArduPilot's own MISSION_ACK
     * in the middle ends it (DENIED: an upload is under way on another link - the phone's). Thread-safe: the answers
     * come on the session's reader thread, the asking again on the caller's.
     */
    static final class MissionRead {
        static final long ASK_AGAIN_MS = 500;
        static final int TRIES = 3;

        private final MissionUpload.Link link;
        private final List<MissionItem> items = new ArrayList<>();
        private int count = -1;
        private long heard;
        private int tries;
        private boolean done;
        private String failed;

        MissionRead(MissionUpload.Link link) {
            this.link = link;
        }

        synchronized void start(long now) {
            heard = now;
            link.sendRequestList();
        }

        /** A frame from ArduPilot: the route's answers are taken, every other frame left. */
        void on(MAVLinkPacket p, long now) {
            switch (p.msgid) {
                case msg_mission_count.MAVLINK_MSG_ID_MISSION_COUNT -> {
                    msg_mission_count c = new msg_mission_count(p);
                    if (c.mission_type == MISSION) onCount(c.count, now);
                }
                case msg_mission_item_int.MAVLINK_MSG_ID_MISSION_ITEM_INT -> {
                    msg_mission_item_int m = new msg_mission_item_int(p);
                    if (m.mission_type == MISSION) onItem(new MissionItem(m.seq, m.frame, m.command, m.autocontinue != 0, m.param1, m.param2,
                            m.param3, m.param4, m.x, m.y, m.z), now);
                }
                case msg_mission_ack.MAVLINK_MSG_ID_MISSION_ACK -> {
                    msg_mission_ack a = new msg_mission_ack(p);
                    if (a.mission_type == MISSION) onAck(a.type, now);
                }
                default -> {
                }
            }
        }

        synchronized void onCount(int n, long now) {
            if (done || failed != null || count >= 0) return;
            heard(now);
            count = n;
            if (n == 0) {
                end();
                return;
            }
            link.sendRequest(0);
        }

        synchronized void onItem(MissionItem m, long now) {
            if (done || failed != null || count < 0 || m.seq != items.size()) return; // not the one asked for: asked again on silence
            heard(now);
            items.add(m);
            if (items.size() < count) link.sendRequest(items.size());
            else end();
        }

        /** ArduPilot ends a read only to refuse it. */
        synchronized void onAck(int type, long now) {
            if (done || failed != null) return;
            failed = "ArduPilot's MISSION_ACK " + MissionUpload.ackName(type) + " after " + items.size() + " of " + Math.max(count, 0) + " items";
            notifyAll();
        }

        /** Now and then: a silence asks again, until {@link #TRIES} are used. */
        synchronized void tick(long now) {
            if (done || failed != null || now - heard < ASK_AGAIN_MS) return;
            if (++tries > TRIES) {
                failed = "no answer from ArduPilot (" + (count < 0 ? "the count" : "item " + items.size() + " of " + count) + ")";
                notifyAll();
                return;
            }
            heard = now;
            if (count < 0) link.sendRequestList();
            else link.sendRequest(items.size());
        }

        private void heard(long now) {
            heard = now;
            tries = 0;
            notifyAll();
        }

        private void end() {
            link.sendAck(MissionUpload.ACK_ACCEPTED);
            done = true;
            notifyAll();
        }

        synchronized boolean done() {
            return done;
        }

        /** Why it failed; null while it hasn't. */
        synchronized String failed() {
            return failed;
        }

        /** The items read (whole once {@link #done}). */
        synchronized List<MissionItem> items() {
            return List.copyOf(items);
        }
    }
}
