package de.droiddrone.common;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.Parser;
import com.MAVLink.common.msg_rc_channels_override;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-26 (AG-FCGAP, the SITL lab's TAKE CONTROL and reconnect scenes): while a mode taken over in the air is kept
 * (Q-4) the PC sends the mode channel as RC override's "ignore" (0xFFFF). The phone's RC_CHANNELS_OVERRIDE threw on it at
 * every frame - 18 504 "Receiver error: ... unsigned short: -1" in 79 s on one phone - ArduPilot's RCIN stood still, and
 * the pilot's sticks went nowhere until the mode switch moved.
 */
class RcOverrideTest {
    /** RcSession.MODE_CHANNEL_KEPT, as it comes in the PC's stick frame. */
    private static final short KEPT = (short) 0xFFFF;

    @Test
    void theKeptModeChannelGoesAsIgnoreAndTheSticksGoWithIt() {
        short[] ch = {1510, 1520, 1300, 1540, 2000, KEPT, 1000, 1800, 1000, 1200};
        // the message as the phone built it before: the shorts widened with their sign - the whole frame lost
        assertThrows(IllegalArgumentException.class, () -> new msg_rc_channels_override(ch[0], ch[1], ch[2], ch[3], ch[4], ch[5],
                ch[6], ch[7], (short) 1, (short) 1, ch[8], ch[9], 0, 0, 0, 0, 0, 0, 0, 0, 255, 190, true).pack());
        for (boolean v2 : new boolean[]{true, false}) {
            msg_rc_channels_override m = read(RcOverride.fields(ch), v2);
            assertEquals(1510, m.chan1_raw);
            assertEquals(1520, m.chan2_raw);
            assertEquals(1300, m.chan3_raw, "the throttle: the pilot's, not the last override ArduPilot held");
            assertEquals(1540, m.chan4_raw);
            assertEquals(2000, m.chan5_raw, "ARM as the pilot has it");
            assertEquals(RcOverride.IGNORE, m.chan6_raw, "the mode channel: ignored - ArduPilot keeps its mode");
            assertEquals(1000, m.chan7_raw);
            assertEquals(1800, m.chan8_raw);
            if (v2) {
                assertEquals(1000, m.chan9_raw);
                assertEquals(1200, m.chan10_raw);
                assertEquals(0, m.chan11_raw, "not in the frame: ignored, as upstream sent it");
            }
            assertEquals(255, m.sysid, "from the phone's ground station id");
        }
        // the frame once the mode switch has moved (no "ignore" in it): as before
        short[] moved = ch.clone();
        moved[5] = 1300;
        assertArrayEquals(new int[]{1510, 1520, 1300, 1540, 2000, 1300, 1000, 1800, 1000, 1200, 0, 0, 0, 0, 0, 0, 0, 0},
                RcOverride.fields(moved), "channels 11 to 18 not sent: 0, as upstream");
        assertArrayEquals(new int[]{1510, 1520, 1300, 1540, 2000, RcOverride.IGNORE, RcOverride.IGNORE, RcOverride.IGNORE, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0},
                RcOverride.fields(java.util.Arrays.copyOf(ch, 6)), "channels 7 and 8 not sent: UINT16_MAX, as upstream");
        short[] full = new short[18];
        for (int i = 0; i < full.length; i++) full[i] = (short) (1000 + 50 * i);
        full[17] = KEPT;
        msg_rc_channels_override m = read(RcOverride.fields(full), true);
        assertEquals(1000, m.chan1_raw);
        assertEquals(1800, m.chan17_raw);
        assertEquals(RcOverride.IGNORE, m.chan18_raw, "ignore in channels 9 to 18 too");
    }

    /** The phone app cannot be run here: its sources are read, as FcPortLatchTest and MavlinkRawTest do. */
    @Test
    void thePhoneBuildsEveryOverrideFromTheseFields() throws Exception {
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.exists(root.resolve("settings.gradle"))) root = root.getParent();
        String mavlink = new String(Files.readAllBytes(root.resolve("flight-app/overlay/Flight/src/main/java/de/droiddrone/flight/Mavlink.java")),
                StandardCharsets.UTF_8);
        assertEquals(1, mavlink.split("new msg_rc_channels_override\\(", -1).length - 1, "one place builds the override");
        String method = mavlink.substring(mavlink.indexOf("public void setRcChannelsOverride(short[] channels){"));
        method = method.substring(0, method.indexOf("\n    }"));
        assertTrue(method.contains("RcOverride.fields(channels)"), "the fields come from RcOverride");
        String message = method.substring(method.indexOf("new msg_rc_channels_override("));
        message = message.substring(0, message.indexOf(".pack()"));
        assertFalse(message.contains("channels["), "no channel goes to the message as a signed short: " + message);
        // the link-loss rules' centred sticks (ArduLinkLoss, FleetRole) go the same way
        for (String f : new String[]{"ArduLinkLoss.java", "FleetRole.java", "Udp.java"}) {
            String s = new String(Files.readAllBytes(root.resolve("flight-app/overlay/Flight/src/main/java/de/droiddrone/flight/" + f)), StandardCharsets.UTF_8);
            assertFalse(s.contains("msg_rc_channels_override"), f + " builds an override of its own");
        }
    }

    /** The fields packed as the phone packs them, and read back by MAVLink's own parser. */
    private static msg_rc_channels_override read(int[] v, boolean v2) {
        MAVLinkPacket p = new msg_rc_channels_override(v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7], (short) 1, (short) 1,
                v[8], v[9], v[10], v[11], v[12], v[13], v[14], v[15], v[16], v[17], 255, 190, v2).pack();
        byte[] bytes = p.encodePacket();
        Parser parser = new Parser();
        MAVLinkPacket got = null;
        for (byte b : bytes) {
            MAVLinkPacket one = parser.mavlink_parse_char(b & 0xff);
            if (one != null) got = one;
        }
        assertNotNull(got, "the frame reads back");
        // MAVLink 2 cuts the payload's trailing zeros and a receiver (ArduPilot) puts them back; this library's reader doesn't
        int n = msg_rc_channels_override.MAVLINK_MSG_LENGTH;
        MAVLinkPacket full = new MAVLinkPacket(n, v2);
        full.sysid = got.sysid;
        full.compid = got.compid;
        full.msgid = got.msgid;
        for (int i = 0; i < n; i++) full.payload.add(i < got.payload.size() ? got.payload.getData().get(i) : 0);
        return new msg_rc_channels_override(full);
    }
}
