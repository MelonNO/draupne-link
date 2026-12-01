package de.droiddrone.pc.sitl;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.Parser;
import com.MAVLink.common.msg_mission_ack;
import com.MAVLink.common.msg_mission_count;
import com.MAVLink.common.msg_mission_current;
import com.MAVLink.common.msg_mission_item_int;
import com.MAVLink.common.msg_rc_channels;
import com.MAVLink.common.msg_servo_output_raw;
import de.droiddrone.common.MissionItem;
import de.droiddrone.common.MissionUpload;
import de.droiddrone.pc.setup.ardu.MavSession;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P3 (2026-11-25): what LabForBench's readers make of ArduPilot's frames - each frame through the bytes and the
 * parser, as it comes off the lab's link - and the route's read as ArduPilot's mission protocol answers it. Without
 * SITL: that ArduPilot answers REQUEST_MESSAGE and the read on the lab's console link, and in time, only a lab run says.
 */
class LabReadsTest {
    /** As the frame comes off the wire: its bytes through MAVLink's parser, padded as MavSession pads it. */
    private static MAVLinkPacket wire(MAVLinkPacket sent) {
        sent.seq = 7;
        byte[] bytes = sent.encodePacket();
        Parser parser = new Parser();
        MAVLinkPacket got = null;
        for (byte b : bytes) {
            MAVLinkPacket p = parser.mavlink_parse_char(b & 0xff);
            if (p != null) got = p;
        }
        assertNotNull(got, "the frame parses");
        return MavSession.pad(got);
    }

    @Test
    void missionCurrentIsTheItemFlownTo() {
        assertEquals(3, LabReads.missionCurrent(wire(new msg_mission_current(3, 6, (short) 2, (short) 0, 0L, 0L, 0L, 1, 1, true).pack())));
        assertNull(LabReads.missionCurrent(wire(new msg_mission_count(4, (short) 255, (short) 190, (short) 0, 0L, 1, 1, true).pack())));
        assertNull(LabReads.missionCurrent(null));
    }

    @Test
    void rcChannelsAsManyAsArduPilotHas() {
        int[] c = LabReads.rcChannels(wire(new msg_rc_channels(1000L, 1500, 1501, 1000, 1502, 2000, 1500, 1000, 1000, 1000, 1000,
                1000, 1000, 1000, 1000, 1000, 1000, 0, 0, (short) 16, (short) 255, 1, 1, true).pack()));
        assertEquals(16, c.length);
        assertArrayEquals(new int[]{1500, 1501, 1000, 1502, 2000, 1500}, java.util.Arrays.copyOf(c, 6));
        // MAVLink 2 leaves trailing zeros out: the frame without RC (no channels) still reads
        assertEquals(0, LabReads.rcChannels(wire(new msg_rc_channels(5L, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                (short) 0, (short) 0, 1, 1, true).pack())).length);
        assertNull(LabReads.rcChannels(wire(new msg_mission_current(3, 6, (short) 2, (short) 0, 0L, 0L, 0L, 1, 1, true).pack())));
    }

    @Test
    void servoOutputsOneToSixteenOfPortZero() {
        int[] s = LabReads.servoOutputs(wire(new msg_servo_output_raw(9L, 1100, 1200, 1300, 1400, 0, 0, 0, 0, (short) 0,
                0, 0, 0, 0, 0, 0, 0, 1999, 1, 1, true).pack()));
        assertEquals(16, s.length);
        assertArrayEquals(new int[]{1100, 1200, 1300, 1400}, java.util.Arrays.copyOf(s, 4));
        assertEquals(1999, s[15]);
        assertNull(LabReads.servoOutputs(wire(new msg_servo_output_raw(9L, 1, 2, 3, 4, 0, 0, 0, 0, (short) 1,
                0, 0, 0, 0, 0, 0, 0, 0, 1, 1, true).pack())), "outputs 17 - 32 are another port");
    }

    // ------------------------------------------------------------------ the route's read

    /** What the read sends to ArduPilot, in words. */
    private static final class Sent implements MissionUpload.Link {
        final List<String> said = new ArrayList<>();

        public void sendCount(int count) {
            said.add("count " + count);
        }

        public void sendItem(MissionItem item) {
            said.add("item " + item.seq);
        }

        public void sendRequestList() {
            said.add("list");
        }

        public void sendRequest(int seq) {
            said.add("request " + seq);
        }

        public void sendAck(int type) {
            said.add("ack " + type);
        }
    }

    private static MAVLinkPacket count(int n, int missionType) {
        return wire(new msg_mission_count(n, (short) 255, (short) 190, (short) missionType, 0L, 1, 1, true).pack());
    }

    private static MAVLinkPacket item(int seq, int missionType, double lat, double lon, float z) {
        return wire(new msg_mission_item_int(0, 0, 0, 0, (int) Math.round(lat * 1e7), (int) Math.round(lon * 1e7), z, seq,
                MissionItem.NAV_WAYPOINT, (short) 255, (short) 190, (short) MissionItem.FRAME_GLOBAL, (short) 0, (short) 1,
                (short) missionType, 1, 1, true).pack());
    }

    @Test
    void theRouteIsReadItemByItemAndEndedWithAnAck() {
        Sent link = new Sent();
        LabReads.MissionRead r = new LabReads.MissionRead(link);
        r.start(0);
        r.on(count(3, LabReads.MISSION), 10);
        r.on(count(9, MissionUpload.TYPE_FENCE), 11); // the fence's: not this read's
        r.on(item(0, LabReads.MISSION, 60.86, 11.73, 251), 20);
        r.on(item(2, LabReads.MISSION, 60.88, 11.75, 300), 25); // not asked for yet
        r.on(item(1, LabReads.MISSION, 60.87, 11.74, 290), 30);
        r.on(wire(new msg_mission_current(1, 3, (short) 2, (short) 0, 0L, 0L, 0L, 1, 1, true).pack()), 31); // another frame
        r.on(item(2, LabReads.MISSION, 60.88, 11.75, 300), 40);
        assertTrue(r.done());
        assertNull(r.failed());
        assertEquals(List.of("list", "request 0", "request 1", "request 2", "ack 0"), link.said);
        List<MissionItem> items = r.items();
        assertEquals(3, items.size());
        assertEquals(2, items.get(2).seq);
        assertEquals(608_800_000, items.get(2).x);
        assertEquals(117_500_000, items.get(2).y);
        assertEquals(300f, items.get(2).z);
        assertEquals(MissionItem.NAV_WAYPOINT, items.get(1).command);
        assertTrue(items.get(1).autocontinue);
        r.on(item(0, LabReads.MISSION, 1, 1, 1), 50); // after the end: nothing
        assertEquals(3, r.items().size());
    }

    @Test
    void anEmptyRouteIsReadToo() {
        Sent link = new Sent();
        LabReads.MissionRead r = new LabReads.MissionRead(link);
        r.start(0);
        r.on(count(0, LabReads.MISSION), 5);
        assertTrue(r.done());
        assertEquals(List.of(), r.items());
        assertEquals(List.of("list", "ack 0"), link.said);
    }

    @Test
    void arduPilotsRefusalEndsTheRead() {
        Sent link = new Sent();
        LabReads.MissionRead r = new LabReads.MissionRead(link);
        r.start(0);
        r.on(wire(new msg_mission_ack((short) 255, (short) 190, (short) 1, (short) MissionUpload.TYPE_RALLY, 0L, 1, 1, true).pack()), 5);
        assertNull(r.failed(), "the rally points' answer is not this read's");
        r.on(wire(new msg_mission_ack((short) 255, (short) 190, (short) 15, (short) LabReads.MISSION, 0L, 1, 1, true).pack()), 6); // DENIED
        assertFalse(r.done());
        assertNotNull(r.failed());
        assertTrue(r.failed().contains("MISSION_ACK"), r.failed());
    }

    @Test
    void silenceAsksAgainThenGivesUp() {
        Sent link = new Sent();
        LabReads.MissionRead r = new LabReads.MissionRead(link);
        r.start(0);
        r.tick(LabReads.MissionRead.ASK_AGAIN_MS - 1);
        assertEquals(List.of("list"), link.said);
        long t = 0;
        for (int i = 0; i < LabReads.MissionRead.TRIES; i++) r.tick(t += LabReads.MissionRead.ASK_AGAIN_MS);
        assertEquals(List.of("list", "list", "list", "list"), link.said);
        r.on(count(2, LabReads.MISSION), t);
        r.tick(t + LabReads.MissionRead.ASK_AGAIN_MS);
        assertEquals("request 0", link.said.get(link.said.size() - 1), "an item's silence asks for it again");
        for (int i = 0; i <= LabReads.MissionRead.TRIES; i++) r.tick(t += 2 * LabReads.MissionRead.ASK_AGAIN_MS);
        assertNotNull(r.failed());
        assertFalse(r.done());
        assertTrue(r.failed().contains("item 0 of 2"), r.failed());
    }
}
