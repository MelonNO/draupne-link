package de.droiddrone.pc.rover.setup;

import de.droiddrone.pc.setup.ardu.MavSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Review R4 (2 Dec): the switch script is written only to an ArduRover - a board whose heartbeat says it flies (a
 * drone's, plugged in after a restart) gets nothing written and nothing taken off its card. And a board's identity
 * (AUTOPILOT_VERSION's chip id, held in memory only) tells two boards apart, and says nothing of itself in words.
 */
class SwitchScriptRefusalTest {
    @TempDir
    Path saved;

    @Test
    void notWrittenToADronesBoard() throws Exception {
        FakeRoverBoard drone = new FakeRoverBoard();
        drone.mavType = 2;
        drone.folders.add(SwitchScript.CARD_DIR);
        drone.files.put(SwitchScript.CARD_DIR + "/toggle_old.lua", "SRV_Channels:set_output_pwm(94, 1500)".getBytes());
        MavSession fc = new MavSession(drone);
        try {
            assertTrue(fc.awaitHeartbeat(3000));
            SwitchScript.Plan p = new SwitchScript.Plan(SwitchScript.CARD_DIR, true, java.util.List.of("toggle_old.lua"), false, java.util.List.of());
            SwitchScript.Result r = SwitchScript.install(fc, new MavFtp(fc), p, saved, s -> { }, 300);
            assertEquals(RoverSetupWriter.NOT_A_ROVER, r.failure());
            assertTrue(drone.ftpOps.isEmpty(), "its card not touched");
            assertTrue(drone.files.containsKey(SwitchScript.CARD_DIR + "/toggle_old.lua"));
        } finally {
            fc.close();
            drone.close();
        }
    }

    @Test
    void twoBoardsToldApartByTheirChipIds() throws Exception {
        FakeRoverBoard a = new FakeRoverBoard(), b = new FakeRoverBoard();
        b.uid = 0x0FEDCBA987654321L;
        MavSession fa = new MavSession(a), fb = new MavSession(b);
        try {
            assertTrue(fa.awaitHeartbeat(3000) && fb.awaitHeartbeat(3000));
            BoardId ia = BoardId.read(fa), ia2 = BoardId.read(fa), ib = BoardId.read(fb);
            assertNotNull(ia);
            assertTrue(ia.same(ia2), "the same board twice");
            assertFalse(ia.same(ib), "another board");
            assertFalse(ia.same(null), "a board that doesn't say");
            assertFalse(ia.toString().contains("0123456789") || ia.toString().toLowerCase().contains("abcdef"), "never the id in words: " + ia);
        } finally {
            fa.close();
            fb.close();
            a.close();
            b.close();
        }
    }
}
