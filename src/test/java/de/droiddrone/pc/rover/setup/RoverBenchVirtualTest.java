package de.droiddrone.pc.rover.setup;

import de.droiddrone.pc.PcConfig;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.pi.virt.VirtualArduRover;
import de.droiddrone.rover.pi.virt.VirtualRover;
import de.droiddrone.testing.Waits;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 8: the setup's link and bench check on a virtual rover (the real Pi program, a made-up ArduRover), through the
 * app's own link (AppBench: ControlLink, RcSession, DriveInput, the pad's mapping) - as the pilot's PC does it.
 */
class RoverBenchVirtualTest {
    private VirtualRover rover;
    private RoverBenchCheck check;
    private final List<String> lines = new CopyOnWriteArrayList<>();
    /** Every mode the made-up Pixhawk was in (a self-driving one while disarmed breaks ArduRover 4.7.3). */
    private final List<String> modes = new CopyOnWriteArrayList<>();
    private volatile boolean watching = true;
    private Thread watcher;

    @BeforeEach
    void up() throws Exception {
        PcConfig config = PcConfig.defaults();
        VirtualRover.Options o = new VirtualRover.Options();
        o.key = config.getKey();
        o.name = "RoverBravo";
        rover = VirtualRover.start(o);
        check = new RoverBenchCheck(new AppBench(config, () -> new AppBench.Target("RoverBravo", rover.address(), rover.port()), lines::add),
                RoverOutputs.REAL);
        watcher = new Thread(() -> {
            while (watching) {
                VirtualArduRover.Snapshot s = rover.fc().snapshot();
                String m = RoverRules.modeName(s.mode()) + (s.armed() ? " armed" : "");
                if (modes.isEmpty() || !modes.get(modes.size() - 1).equals(m)) modes.add(m);
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "testModes");
        watcher.setDaemon(true);
        watcher.start();
        Waits.waitFor(() -> rover.fc().snapshot().mode() == RoverRules.MODE_MANUAL || rover.fc().snapshot().mode() == RoverRules.MODE_HOLD,
                8000, "the made-up Pixhawk booted");
    }

    @AfterEach
    void down() throws Exception {
        watching = false;
        watcher.join(1000);
        if (check != null) check.close();
        if (rover != null) rover.close();
    }

    private RoverSetupSteps.Outcome run(RoverSetupSteps.LinkStep s) {
        RoverSetupSteps.Outcome o = check.run(s, lines::add);
        lines.add(s + ": " + o);
        return o;
    }

    private void neverSelfDriving() {
        for (String m : modes) {
            for (String bad : new String[]{"GUIDED", "AUTO", "RTL", "SMART_RTL"}) assertFalse(m.startsWith(bad), "never " + bad + ": " + modes);
        }
    }

    @Test
    void connectThenArmTheRoverInManual() {
        RoverSetupSteps.Outcome c = run(RoverSetupSteps.LinkStep.CONNECT);
        assertTrue(c.done(), "connected: " + lines);
        assertTrue(c.line().contains("RoverBravo"), c.line());
        assertFalse(rover.fc().snapshot().armed(), "CONNECT arms nothing");
        RoverSetupSteps.Outcome a = run(RoverSetupSteps.LinkStep.ARM);
        assertTrue(a.done(), "armed: " + lines);
        VirtualArduRover.Snapshot s = rover.fc().snapshot();
        assertTrue(s.armed(), "the Pixhawk armed");
        assertEquals(RoverRules.MODE_MANUAL, s.mode(), "in MANUAL, the driver's");
        neverSelfDriving();
    }
}
