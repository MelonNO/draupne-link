package de.droiddrone.pc.rover.setup;

import de.droiddrone.pc.setup.ardu.ParamFile;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pixhawks for the rover setup's tests, as parameter lists:
 * <ul>
 *   <li>{@link #fresh()}: a factory-fresh ArduRover 4.7.3 - every parameter of ArduPilot's own SITL build, wiped, as
 *       read on 2026-12-02 (ardurover-473-fresh.param);</li>
 *   <li>{@link #enabled()}: the same started with the network, the Pi's line, the gimbal, the camera, scripting and a
 *       battery monitor on - the parameters those enables show (ardurover-473-enabled.param);</li>
 *   <li>{@link #NET_ADDRESS}: the network's address settings, which the simulator has none of (its network is the
 *       PC's) and the real Pixhawk 6X lists once NET_ENABLE is on (its own list, read 2026-12-01);</li>
 *   <li>{@link #realRoverNow()}: the real rover's Pixhawk as it was left on 2 Dec at about 00:40 (its backup and the
 *       night's changes) - with the gimbal's turn limits the pilot set later that day (+/-135 deg, for LOOK BACK) - the
 *       settings the plan is about, nothing else of it.</li>
 * </ul>
 */
public final class RoverBoards {
    private RoverBoards() {
    }

    public static final List<String> NET_ADDRESS = List.of("NET_DHCP", "NET_IPADDR0", "NET_IPADDR1", "NET_IPADDR2", "NET_IPADDR3",
            "NET_NETMASK", "NET_GWADDR0", "NET_GWADDR1", "NET_GWADDR2", "NET_GWADDR3");

    public static Map<String, Float> fresh() {
        return read("ardurover-473-fresh.param");
    }

    public static Map<String, Float> enabled() {
        return read("ardurover-473-enabled.param");
    }

    /** The parameters only an enable shows (in {@link #enabled()}, not in {@link #fresh()}), with their defaults. */
    public static Map<String, Float> hidden() {
        Map<String, Float> fresh = fresh(), h = new LinkedHashMap<>();
        for (Map.Entry<String, Float> e : enabled().entrySet()) if (!fresh.containsKey(e.getKey())) h.put(e.getKey(), e.getValue());
        return h;
    }

    /** The real Pixhawk 6X's defaults for the network's addresses (its DHCP on, nothing set). */
    public static Map<String, Float> netAddressDefaults() {
        Map<String, Float> m = new LinkedHashMap<>();
        for (String n : NET_ADDRESS) m.put(n, n.equals("NET_DHCP") ? 1f : 0f);
        return m;
    }

    public static Map<String, Float> realRoverNow() {
        Map<String, Float> m = new LinkedHashMap<>(enabled());
        m.putAll(netAddressDefaults());
        Object[] kv = {
                "MAV_SYSID", 1, "FRAME_CLASS", 1, "MAV_GCS_SYSID", 255, "MAV_GCS_SYSID_HI", 0, "RC_OVERRIDE_TIME", 1, "RC_OPTIONS", 32,
                "ARMING_RUDDER", 0, "ARMING_REQUIRE", 1, "ARMING_SKIPCHK", 0, "ARMING_NEED_LOC", 0, "BRD_SAFETY_DEFLT", 0,
                "FS_THR_ENABLE", 1, "FS_THR_VALUE", 910, "RC_FS_TIMEOUT", 0.5, "FS_TIMEOUT", 1, "FS_ACTION", 2, "FS_GCS_ENABLE", 1,
                "FS_GCS_TIMEOUT", 2, "FS_OPTIONS", 0,
                "RCMAP_PITCH", 12, "RCMAP_YAW", 11, "RCMAP_ROLL", 1, "RCMAP_THROTTLE", 2,
                "RC1_MIN", 1101, "RC1_MAX", 1901, "RC1_TRIM", 1500, "RC1_DZ", 30, "RC1_REVERSED", 0,
                "RC2_MIN", 1101, "RC2_MAX", 1901, "RC2_TRIM", 1500, "RC2_DZ", 30, "RC2_REVERSED", 0,
                "MODE_CH", 0, "MODE1", 0, "MODE2", 0, "MODE3", 0, "MODE4", 0, "MODE5", 0, "MODE6", 0,
                "RC3_OPTION", 0, "RC4_OPTION", 0, "RC5_OPTION", 0, "RC6_OPTION", 0,
                "SERVO1_FUNCTION", 26, "SERVO2_FUNCTION", 70, "SERVO3_FUNCTION", 94, "SERVO4_FUNCTION", 95, "SERVO5_FUNCTION", 55,
                "SERVO6_FUNCTION", 96, "SERVO7_FUNCTION", 56, "SERVO8_FUNCTION", 56, "SERVO9_FUNCTION", 56,
                "SERVO3_MIN", 1100, "SERVO3_MAX", 1900, "SERVO3_REVERSED", 0, "SERVO4_MIN", 1100, "SERVO4_MAX", 1900, "SERVO4_REVERSED", 0,
                "SERVO6_MIN", 1100, "SERVO6_MAX", 1900, "SERVO6_REVERSED", 0, "SERVO_RC_FS_MSK", 0, "SCR_ENABLE", 1,
                "SERIAL1_PROTOCOL", 8, "SERIAL1_BAUD", 115, "MNT1_TYPE", 8, "MNT1_DEFLT_MODE", 3, "MNT1_YAW_MIN", -135, "MNT1_YAW_MAX", 135,
                "MNT1_PITCH_MIN", -90, "MNT1_PITCH_MAX", 25, "MNT1_RC_RATE", 90, "CAM1_TYPE", 4,
                "RC7_OPTION", 214, "RC8_OPTION", 213, "RC9_OPTION", 167, "RC7_DZ", 30, "RC8_DZ", 30, "RC9_DZ", 30,
                "BATT_MONITOR", 21, "BATT_CAPACITY", 3300, "BATT_LOW_VOLT", 0, "BATT_CRT_VOLT", 0, "BATT_FS_LOW_ACT", 0, "BATT_FS_CRT_ACT", 0,
                "BATT_ARM_VOLT", 0, "BATT_ARM_MAH", 0, "WP_SPEED", 2, "RTL_SPEED", 0, "FENCE_ENABLE", 0,
                "NET_ENABLE", 1, "NET_DHCP", 0, "NET_IPADDR0", 192, "NET_IPADDR1", 168, "NET_IPADDR2", 144, "NET_IPADDR3", 14,
                "NET_NETMASK", 24, "NET_GWADDR0", 192, "NET_GWADDR1", 168, "NET_GWADDR2", 144, "NET_GWADDR3", 1,
                "NET_P2_TYPE", 1, "NET_P2_IP0", 192, "NET_P2_IP1", 168, "NET_P2_IP2", 144, "NET_P2_IP3", 26, "NET_P2_PORT", 14550,
                "NET_P2_PROTOCOL", 2, "COMPASS_USE", 0};
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], ((Number) kv[i + 1]).floatValue());
        return m;
    }

    private static Map<String, Float> read(String name) {
        try (InputStream in = RoverBoards.class.getResourceAsStream(name)) {
            if (in == null) throw new IOException("no test resource " + name);
            Path tmp = Files.createTempFile("rover-params", ".param");
            try {
                Files.write(tmp, in.readAllBytes());
                return ParamFile.read(tmp);
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
