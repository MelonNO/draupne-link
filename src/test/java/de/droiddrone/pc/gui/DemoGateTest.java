package de.droiddrone.pc.gui;

import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-26 (Q-99 flyable demo, safety): the rules that keep DEMO's wedge (its made-up ground) and real drones apart -
 * CONNECT refused to a real drone or PC while it is up, no real phone's address for the fleet logic meanwhile; nothing
 * changes with it down, or for a virtual (loopback) one. Stand-in addresses only: nothing is sent.
 */
class DemoGateTest {
    static final String REAL = "100.64.0.7", VIRTUAL = "127.0.0.61";

    @Test
    void connectToARealDroneOrPcIsRefusedWhileTheWedgeIsUp() {
        assertEquals(DemoGate.NO_REAL_FLIGHT, DemoGate.connectRefusal(true, REAL, false));
        assertEquals(DemoGate.NO_REAL_WATCH, DemoGate.connectRefusal(true, REAL, true));
        assertNull(DemoGate.connectRefusal(true, VIRTUAL, false), "a demo drone: connected");
        assertNull(DemoGate.connectRefusal(false, REAL, false), "no wedge: as before");
    }

    @Test
    void theFleetLogicGetsNoRealPhonesAddressWhileTheWedgeIsUp() {
        InetSocketAddress real = new InetSocketAddress(REAL, 47000), virt = new InetSocketAddress(VIRTUAL, 51000);
        assertNull(DemoGate.reach(true, real), "no real phone in reach");
        assertSame(virt, DemoGate.reach(true, virt));
        assertSame(real, DemoGate.reach(false, real), "no wedge: as before");
        assertNull(DemoGate.reach(true, null));
        assertTrue(DemoGate.real(REAL));
        assertFalse(DemoGate.real(VIRTUAL));
        assertFalse(DemoGate.real(""), "no address is no real one");
    }
}
