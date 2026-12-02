package de.droiddrone.pc.rover.cam;

import de.droiddrone.pc.rover.RoverLinkPort;
import de.droiddrone.pc.rover.RoverSets;
import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/** The rover camera's buttons on the PC (round 2): what goes to the rover, and the words from what it reports. */
class RoverCamControlTest {
    static final class Port implements RoverLinkPort {
        final List<RoverWire.Aim> aims = new ArrayList<>();
        final List<RoverWire.Set> sets = new ArrayList<>();
        boolean ground = true;

        @Override
        public boolean send(byte packetId, byte[] payload) {
            if (packetId == RoverWire.ROVER_AIM) aims.add(RoverWire.Aim.decode(payload, 0, payload.length));
            else if (packetId == RoverWire.ROVER_SET) sets.add(RoverWire.Set.decode(payload, 0, payload.length));
            return true;
        }

        @Override
        public boolean stop() {
            return true;
        }

        @Override
        public boolean go() {
            return true;
        }

        @Override
        public int mode() {
            return -1;
        }

        @Override
        public boolean isGroundVehicle() {
            return ground;
        }
    }

    private final Port port = new Port();
    private final AtomicLong now = new AtomicLong(1000);
    private final RoverSets sets = new RoverSets(p -> port.send(RoverWire.ROVER_SET, p), 100);
    private final RoverCamControl c = new RoverCamControl(port, sets, now::get);

    @Test
    void lookBackIsOneAimWithItsBit() {
        assertTrue(c.lookBack());
        assertEquals(1, port.aims.size());
        RoverWire.Aim a = port.aims.get(0);
        assertTrue(a.lookBack);
        assertFalse(a.lookForward);
        assertEquals(0, a.yawRate);
        assertEquals(0, a.pitchRate);
        assertEquals(0, a.zoomRate, "no zoom change with it");
        port.ground = false;
        assertFalse(c.lookBack(), "a drone: nothing");
        assertEquals(1, port.aims.size());
    }

    @Test
    void theSwitchIsASet() {
        c.backWhenReversing(false);
        RoverWire.Set b = port.sets.get(port.sets.size() - 1);
        assertEquals(RoverCamWire.SET_BACK_WHEN_REVERSING, b.item);
        assertEquals(0, b.value);
        assertTrue(c.pending(RoverCamWire.SET_BACK_WHEN_REVERSING));
    }

    /** Round 4: LOOK FORWARD for the pad's table (D-pad UP). Round 6: no REC by hand. */
    @Test
    void lookForwardForThePadsTable() {
        assertTrue(c.lookForward());
        RoverWire.Aim a = port.aims.get(port.aims.size() - 1);
        assertTrue(a.lookForward);
        assertFalse(a.lookBack);
        port.ground = false;
        assertFalse(c.lookForward(), "a drone: nothing");
    }
}
