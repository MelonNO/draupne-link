package de.droiddrone.pc.gui;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/** Rover work (K): DEMO's gate holds for its virtual rovers exactly as for its wedge. */
class DemoGateRoverTest {
    @Test
    void roversUpRefuseALinkToARealVehicleAndAllowTheVirtualOnes() {
        boolean up = DemoGate.vehiclesUp(false, true);
        assertTrue(up);
        assertEquals(DemoGate.NO_REAL_FLIGHT, DemoGate.connectRefusal(up, "192.0.2.26", false), "a real rover or drone: refused");
        assertEquals(DemoGate.NO_REAL_WATCH, DemoGate.connectRefusal(up, "192.0.2.30", true), "a real pilot PC: refused");
        assertNull(DemoGate.connectRefusal(up, "127.0.0.81", false), "DEMO's own rover");
        assertFalse(DemoGate.vehiclesUp(false, false));
        assertNull(DemoGate.connectRefusal(DemoGate.vehiclesUp(false, false), "192.0.2.26", false), "no DEMO: no gate");
        assertTrue(DemoGate.vehiclesUp(true, false), "the wedge alone, as before");
    }
}
