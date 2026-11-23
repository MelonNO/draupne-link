package de.droiddrone.common;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The pilot, 2026-11-23: the phone's FC line showed Betaflight 26.6.2 in yellow ("minor version differs") though the
 * phone and the flight controller talked fine - Betaflight 2026.6 says MSP API 1.48, upstream's list ends at 1.47.
 */
class FcApiTest {
    private static FcInfo betaflight(int protocol, int major, int minor) {
        return new FcInfo(FcInfo.FC_VARIANT_BETAFLIGHT, 26, 6, 2, protocol, major, minor, 0);
    }

    @Test
    void betaflightsApi148IsKnownAndGreen() {
        assertEquals(FcCommon.FC_API_COMPATIBILITY_OK, FcApi.compatibility(betaflight(0, 1, 48)));
    }

    @Test
    void everyOtherVersionKeepsUpstreamsRule() {
        for (int minor : new int[]{45, 46, 47}) {
            assertEquals(FcCommon.FC_API_COMPATIBILITY_OK, FcApi.compatibility(betaflight(0, 1, minor)), "1." + minor);
        }
        assertEquals(FcCommon.FC_API_COMPATIBILITY_WARNING, FcApi.compatibility(betaflight(0, 1, 49)), "a newer one not met yet");
        assertEquals(FcCommon.FC_API_COMPATIBILITY_WARNING, FcApi.compatibility(betaflight(0, 1, 44)));
        assertEquals(FcCommon.FC_API_COMPATIBILITY_ERROR, FcApi.compatibility(betaflight(0, 2, 48)), "another major");
        assertEquals(FcCommon.FC_API_COMPATIBILITY_ERROR, FcApi.compatibility(betaflight(1, 1, 48)), "another protocol");
        FcInfo inav = new FcInfo(FcInfo.FC_VARIANT_INAV, 7, 1, 0, 0, 1, 48, 0);
        assertEquals(FcCommon.getFcApiCompatibilityLevel(inav), FcApi.compatibility(inav), "1.48 is Betaflight's only");
        assertEquals(FcCommon.FC_API_COMPATIBILITY_UNKNOWN, FcApi.compatibility(null));
    }

    @Test
    void thePhoneAsksThisRuleForItsLineAndItsSticks() throws Exception {
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.exists(root.resolve("settings.gradle"))) root = root.getParent();
        assertNotNull(root);
        Path flight = root.resolve("flight-app/overlay/Flight/src/main/java/de/droiddrone/flight");
        String service = Files.readString(flight.resolve("DDService.java"), StandardCharsets.UTF_8);
        String serial = Files.readString(flight.resolve("Serial.java"), StandardCharsets.UTF_8);
        assertTrue(service.contains("fcApiCompatibilityLevel = de.droiddrone.common.FcApi.compatibility(fcInfo);"), "the FC line's colour");
        assertTrue(serial.contains("int level = de.droiddrone.common.FcApi.compatibility(msp.getFcInfo());"), "the sticks' gate");
        assertFalse(service.contains("FcCommon.getFcApiCompatibilityLevel(") || serial.contains("FcCommon.getFcApiCompatibilityLevel("),
                "no call left to upstream's list alone");
    }
}
