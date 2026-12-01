package de.droiddrone.pc.setup.ardu;

import com.MAVLink.minimal.msg_heartbeat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Rover work (2026-12-01): ArduPilot drone setup is a copter's - nothing of it is written to a rover. */
class ArduSetupRoverTest {
    /** A made-up ArduRover: a disarmed heartbeat (MAV_TYPE 10) every 100 ms, nothing else; what was written is kept. */
    static final class Rover implements MavSession.Wire {
        volatile int written;
        private long next;

        @Override
        public void write(byte[] data) {
            written++;
        }

        @Override
        public int read(byte[] buf, int timeoutMs) throws java.io.IOException {
            long now = System.currentTimeMillis();
            if (now < next) {
                try {
                    Thread.sleep(Math.min(timeoutMs, next - now));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return -1;
                }
                return 0;
            }
            next = now + 100;
            byte[] hb = new msg_heartbeat(0, (short) 10, (short) 3, (short) 1, (short) 3, (short) 3, 1, 1, true).pack().encodePacket();
            System.arraycopy(hb, 0, buf, 0, hb.length);
            return hb.length;
        }

        @Override
        public void close() {
        }
    }

    @Test
    void aRoverIsRefusedBeforeAnythingIsRead(@TempDir Path dir) throws Exception {
        Rover wire = new Rover();
        try (MavSession fc = new MavSession(wire, false)) {
            assertTrue(fc.awaitHeartbeat(3000));
            assertEquals(10, fc.mavType());
            int before = wire.written;
            ArduSetupWriter.Result r = new ArduSetupWriter(fc, null).write(List.of(), dir, java.time.LocalDateTime.now());
            assertFalse(r.ok());
            assertEquals(ArduSetupWriter.GROUND_REFUSED, r.failure());
            assertNull(r.backup(), "nothing read, nothing backed up");
            assertEquals(before, wire.written, "nothing sent to it");
        }
    }
}
