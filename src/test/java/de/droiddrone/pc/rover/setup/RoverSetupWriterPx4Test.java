package de.droiddrone.pc.rover.setup;

import de.droiddrone.pc.setup.ardu.ArduPlan;
import de.droiddrone.pc.setup.ardu.MavSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 8 (a factory-new Pixhawk 6X may come with PX4): a PX4 board set up as a rover says "ground rover" in its
 * heartbeat too (MAV_TYPE 10), but it is no ArduRover - the setup's writer and the switch script refuse it and send it
 * nothing, as they refuse a drone's board.
 */
class RoverSetupWriterPx4Test {
    @TempDir
    Path dir;

    @Test
    void aPx4RoverAirframeGetsNoArduRoverSettingsAndNoScript() throws Exception {
        MadeUpPx4Board b = new MadeUpPx4Board();
        b.mavType = 10; // PX4's rover airframe
        try (MavSession s = new MavSession(b)) {
            assertTrue(s.awaitHeartbeat(3000), "PX4's heartbeat");
            assertEquals(MadeUpPx4Board.AUTOPILOT_PX4, s.autopilot(), "PX4 said so");
            assertEquals(RoverSetupWriter.NOT_A_ROVER, RoverSetupWriter.refusal(s));
            List<ArduPlan.Change> plan = RoverPlan.plan(RoverPlan.Choices.defaults(1), Map.of("RC_FS_TIMEOUT", 1f));
            RoverSetupWriter.Result r = new RoverSetupWriter(s, null).write(plan, dir, java.time.LocalDateTime.now());
            assertEquals(RoverSetupWriter.NOT_A_ROVER, r.failure());
            SwitchScript.Result sr = SwitchScript.install(s, null, new SwitchScript.Plan("/APM/scripts", true, List.of(), false, List.of()), dir, x -> { }, 100);
            assertEquals(RoverSetupWriter.NOT_A_ROVER, sr.failure());
            Thread.sleep(200);
            assertEquals(List.of(), b.paramSets, "nothing written to it");
        } finally {
            b.close();
        }
    }
}
