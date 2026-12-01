package de.droiddrone.common;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-12-01 F-247 (the SITL lab, lab-arming: a disarmed ArduPilot drone armed at PILOT UAV, the radio's ARM already on):
 * the phone sent the FC's mode and armed word (DD_MAVLINK_MODE) only once it had read the FC's whole config - RCMAP,
 * every RC option, every OSD parameter, about 4.6 s after "ArduPilot detected" - while the PC's stick frames reached the
 * FC as soon as RCMAP was in. The PC's ARM rules wait for that word. Now it goes with every heartbeat once the FC is
 * detected. Read from the phone's own source (Mavlink.java), as the other phone tests here.
 */
class MavlinkModeEveryHeartbeatTest {
    private static Path root() {
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.exists(root.resolve("settings.gradle"))) root = root.getParent();
        assertNotNull(root);
        return root;
    }

    /** The heartbeat's case in Mavlink.java's packet switch, its whitespace made single spaces. */
    private static String heartbeatCase() throws Exception {
        String src = Files.readString(root().resolve("flight-app/overlay/Flight/src/main/java/de/droiddrone/flight/Mavlink.java"),
                StandardCharsets.UTF_8).replaceAll("\\s+", " ");
        int at = src.indexOf("case msg_heartbeat.MAVLINK_MSG_ID_HEARTBEAT: {");
        assertTrue(at >= 0, "the heartbeat's case");
        int next = src.indexOf(" case ", at + 10);
        assertTrue(next > at);
        return src.substring(at, next);
    }

    @Test
    void theArmedWordGoesWithEveryHeartbeatOnceTheFcIsFound() throws Exception {
        String hb = heartbeatCase();
        int offer = hb.indexOf("telemetryOutputBuffer.offer(new TelemetryData(FcCommon.DD_MAVLINK_MODE");
        assertTrue(offer > 0, hb);
        int guardAt = hb.lastIndexOf("if (", offer);
        String guard = hb.substring(guardAt, hb.indexOf('{', guardAt)).trim();
        assertFalse(guard.contains("isFcConfigInitialized"), "not after the config read: " + guard);
        // once the FC is found (its FcInfo made): the queue goes to the PC only then - older words would come in as fresh
        assertEquals("if (fcParams != null && fcInfo != null)", guard);
        assertTrue(hb.indexOf("buffer.writeBoolean(isArmed);", guardAt) > guardAt, "this heartbeat's armed flag");
        int firstOnly = hb.indexOf("if (isHeartBeatReceived) break;");
        assertTrue(firstOnly > offer, "with every heartbeat, not the first one only");
        int flag = hb.indexOf("isArmed = (message.base_mode & MAV_MODE_FLAG.MAV_MODE_FLAG_SAFETY_ARMED) != 0;");
        assertTrue(flag >= 0 && flag < guardAt, "read from this heartbeat before it goes");
    }

    /** The phone app that does it: 2.3.0-pc.66-beta, a build number above pc.65's. */
    @Test
    void thePhoneAppIsPc66() throws Exception {
        String gradle = Files.readString(root().resolve("flight-app/overlay/Flight/build.gradle"), StandardCharsets.UTF_8);
        // 2026-12-01: pc.66 or any later build (pc.67-beta carries F-192 too)
        assertTrue(java.util.regex.Pattern.compile("versionCode (\\d+)").matcher(gradle).results().anyMatch(m -> Integer.parseInt(m.group(1)) >= 2030066), "versionCode pc.66 or later");
        assertTrue(java.util.regex.Pattern.compile("versionName \"2\\.3\\.0-pc\\.(\\d+)-").matcher(gradle).results().anyMatch(m -> Integer.parseInt(m.group(1)) >= 66), "versionName pc.66 or later");
    }
}
