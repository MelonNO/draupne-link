package de.droiddrone.common;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-25 (test day, AG-PHONE): overwatch dropped to deep sleep at the floor (battery, heat) says why in every
 * check-in after - until the PC chooses a mode again. FLEET's requests come as "PC fleet", which didn't count: after one
 * floor drop, a deep sleep the pilot chose later from FLEET was still told to the PC as "OVERWATCH ended: battery under
 * 20 %" (the FLEET card: DROPPED).
 */
class PowerFloorChoiceTest {
    @Test
    void everyPcRequestIsANewChoiceTheFloorsOwnDropIsNot() {
        assertTrue(PowerFloor.newChoice("PC"), "the pilot's link");
        assertTrue(PowerFloor.newChoice("PC fleet"), "FLEET");
        assertTrue(PowerFloor.newChoice("PC CONNECT on alert"));
        for (int reason : new int[]{PowerFloor.REASON_BATTERY, PowerFloor.REASON_HEAT}) {
            assertFalse(PowerFloor.newChoice(PowerFloor.describe(reason)), "the floor's own drop keeps its reason");
        }
        assertFalse(PowerFloor.newChoice("FC armed"));
        assertFalse(PowerFloor.newChoice(null));
    }

    @Test
    void thePhoneClearsTheReasonByThatRule() throws Exception {
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.exists(root.resolve("settings.gradle"))) root = root.getParent();
        String power = Files.readString(root.resolve("flight-app/overlay/Flight/src/main/java/de/droiddrone/flight/PowerMode.java"),
                StandardCharsets.UTF_8);
        assertTrue(power.contains("if (de.droiddrone.common.PowerFloor.newChoice(from)) floorReason = 0;"), "PowerMode.apply asks it");
        assertFalse(power.contains("if (from.equals(\"PC\")) floorReason = 0;"), "not the link's request alone");
    }
}
