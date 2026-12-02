package de.droiddrone.rover.pi.review3;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.common.FcCommand;
import de.droiddrone.common.MissionBlock;
import de.droiddrone.common.MissionItem;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.RoverLock;
import de.droiddrone.rover.pi.RoverPi;
import de.droiddrone.rover.pi.outputs.OutputsConfig;
import de.droiddrone.rover.pi.virt.VirtualArduRover;
import de.droiddrone.testing.Waits;

import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Review 3: the pilot's rule - no diff or gear change while the Pixhawk drives itself - is judged by the mode the
 * Pixhawk's heartbeat shows. START (AUTO) is sent; a diff request arriving before the heartbeat shows AUTO is taken as
 * "in HOLD" and pressed; the state round cancels it only up to 200 ms after AUTO shows. On the made-up Pixhawk (the real
 * outputs part and the switch script's model).
 */
class Review3DiffRaceTest {
    static final double LAT = 59.9, LON = 10.7;

    @TempDir
    Path state;
    private VirtualArduRover fc;
    private RoverPi pi;
    private ReviewPc pc;
    private Thread radio;
    private volatile int arm = 1000;

    @AfterEach
    void down() {
        if (radio != null) radio.interrupt();
        if (pc != null) pc.close();
        if (pi != null) pi.close();
        if (fc != null) fc.close();
    }

    @Test
    void aDiffAskedJustAfterStartIsSwitchedWhileTheRouteDrives() throws Exception {
        fc = new VirtualArduRover();
        Files.writeString(state.resolve(RoverLock.FILE), "unlocked");
        RoverPi.Options o = new RoverPi.Options();
        o.bind = InetAddress.getLoopbackAddress();
        o.allowAnyNetwork = true;
        o.port = 0;
        o.key = "k";
        o.stateDir = state;
        o.outputs = OutputsConfig.defaults();
        pi = new RoverPi(o, fc).start();
        Waits.waitFor(() -> pi.fcLink().alive() && pi.sticks().mapKnown() && pi.positionOk() && pi.speedOnPixhawk(), 15_000,
                "the Pixhawk, its map, a position, the self-driving speed on it");
        pc = ReviewPc.pilotOf(pi);
        radio = new Thread(() -> {
            while (true) {
                try {
                    pc.sticks(1500, 1500, 1500, 1500, arm, 1500, 1500, 1500);
                    Thread.sleep(20);
                } catch (Exception e) {
                    return;
                }
            }
        }, "review3Radio");
        radio.setDaemon(true);
        radio.start();
        Waits.waitFor(() -> pi.driveState(PiRig.now()).has(RoverDriveWire.FLAG_OUTPUTS_OK), 10_000, "diffs and gear at an end: " + pi.throttleWhy());
        Thread.sleep(1500);
        arm = 2000;
        Waits.waitFor(() -> fc.snapshot().armed(), 8000, "armed (texts: " + fc.texts() + ")");
        List<MissionItem> items = List.of(MissionItem.at(0, MissionItem.NAV_WAYPOINT, LAT, LON, 0),
                MissionItem.at(1, MissionItem.NAV_WAYPOINT, LAT + 60 / 111_320.0, LON, 0));
        for (byte[] part : MissionBlock.packets(43, 0, items)) pc.raw(part);
        Waits.waitFor(() -> fc.mission().size() == 2, 8000, "the route on the Pixhawk");
        Waits.waitFor(() -> pi.modeRefused(RoverRules.MODE_AUTO) == null, 15_000, "START allowed");
        int frontBefore = fc.snapshot().servo()[2];
        // START, and right behind it the front diff
        pc.raw(FcCommand.simple(FcCommand.MISSION_START));
        pc.set(RoverWire.FRONT_DIFF, 1);
        pc.raw(FcCommand.simple(FcCommand.MISSION_START));
        Waits.waitFor(() -> fc.snapshot().mode() == RoverRules.MODE_AUTO, 5000, "AUTO");
        Thread.sleep(3000);
        VirtualArduRover.Snapshot s = fc.snapshot();
        assertEquals(frontBefore, s.servo()[2], "the front diff switched (output 3 " + frontBefore + " -> " + s.servo()[2]
                + ") while the rover drives itself in " + RoverRules.modeName(s.mode()) + " at " + s.speedMs() + " m/s");
    }
}
