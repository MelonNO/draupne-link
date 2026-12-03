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
    /** The made-up Pixhawk's steering (output 1) and throttle (output 2) outputs, lowest and highest seen. */
    private volatile int lastSteer = -1;
    private final List<String> steerLine = new CopyOnWriteArrayList<>();
    private volatile int steerMin = 9999, steerMax, throttleMin = 9999, throttleMax;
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
                int[] sv = s.servo();
                if (sv[0] != lastSteer) {
                    lastSteer = sv[0];
                    steerLine.add((System.nanoTime() / 1_000_000 % 100_000) + ":" + sv[0] + "/" + s.rcIn()[1]);
                }
                steerMin = Math.min(steerMin, sv[0]);
                steerMax = Math.max(steerMax, sv[0]);
                if (sv[1] > 0) {
                    throttleMin = Math.min(throttleMin, sv[1]);
                    throttleMax = Math.max(throttleMax, sv[1]);
                }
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

    @Test
    void driveSteersBothWaysAndDrivesBothWaysThenStandsInNeutral() {
        assertTrue(run(RoverSetupSteps.LinkStep.CONNECT).done(), lines.toString());
        assertTrue(run(RoverSetupSteps.LinkStep.ARM).done(), lines.toString());
        steerMin = throttleMin = 9999;
        steerMax = throttleMax = 0;
        RoverSetupSteps.Outcome d = run(RoverSetupSteps.LinkStep.DRIVE);
        assertTrue(d.done(), "driven: " + lines + " steering " + steerLine);
        assertTrue(steerMax > 1540 && steerMin < 1460, "steered right and left: " + steerMin + ".." + steerMax);
        assertTrue(throttleMax > 1515 && throttleMin < 1485, "drove forward and back: " + throttleMin + ".." + throttleMax);
        assertTrue(throttleMax < 1700 && throttleMin > 1300, "small throttle only: " + throttleMin + ".." + throttleMax);
        VirtualArduRover.Snapshot s = rover.fc().snapshot();
        assertEquals(1500, s.servo()[1], 25, "the throttle back at neutral");
        assertTrue(s.armed() && s.mode() == RoverRules.MODE_MANUAL, "still armed in MANUAL for the next step");
        neverSelfDriving();
    }

    @Test
    void theCutStopsTheWheelsByTheRoversOwnRuleThenDisarm() {
        assertTrue(run(RoverSetupSteps.LinkStep.CONNECT).done(), lines.toString());
        assertTrue(run(RoverSetupSteps.LinkStep.ARM).done(), lines.toString());
        throttleMax = 0;
        RoverSetupSteps.Outcome c = run(RoverSetupSteps.LinkStep.CUT);
        assertTrue(c.done(), "the wheels stopped: " + lines);
        assertTrue(throttleMax > 1515, "it drove before the cut: " + throttleMax);
        assertTrue(modes.contains("HOLD armed"), "the rover's own link-loss HOLD: " + modes);
        assertTrue(c.line().contains("HOLD"), c.line());
        assertEquals(1500, rover.fc().snapshot().servo()[1], 25, "the throttle at neutral");
        RoverSetupSteps.Outcome d = run(RoverSetupSteps.LinkStep.DISARM);
        assertTrue(d.done(), "disarmed: " + lines);
        assertFalse(rover.fc().snapshot().armed(), "the Pixhawk disarmed");
        neverSelfDriving();
    }

    @Test
    void stopThePiTheWheelsStopByThePixhawksOwnFailsafe() {
        assertTrue(run(RoverSetupSteps.LinkStep.CONNECT).done(), lines.toString());
        assertTrue(run(RoverSetupSteps.LinkStep.ARM).done(), lines.toString());
        List<String> asked = new CopyOnWriteArrayList<>();
        long[] pulledAt = {0}, askedAt = {0};
        // the virtual rover's Pixhawk stops with its Pi (the Pi's wire is the made-up Pixhawk): the wheels' stop by the
        // Pixhawk's own failsafe is not seen here - the pilot's word is made up; what is proven is the check's side
        check.pilot(q -> {
            asked.add(q);
            if (q.equals(RoverBenchCheck.WHEELS_STOPPED)) askedAt[0] = System.nanoTime();
            return true;
        });
        throttleMax = 0;
        RoverSetupSteps.Outcome s = check.run(RoverSetupSteps.LinkStep.STOP_PI, line -> {
            lines.add(line);
            if (line.contains("pull the Pi's power now")) {
                pulledAt[0] = System.nanoTime();
                new Thread(() -> rover.pi().close(), "testPiPulled").start();
            }
        });
        assertTrue(s.done(), s + " " + lines + " asked " + asked);
        assertTrue(throttleMax > 1515, "the wheels turned when the Pi was stopped: " + throttleMax);
        assertTrue(askedAt[0] > pulledAt[0] && askedAt[0] - pulledAt[0] < 4_000_000_000L,
                "the silence seen and the pilot asked within 4 s: " + (askedAt[0] - pulledAt[0]) / 1_000_000 + " ms");
        assertTrue(lines.stream().anyMatch(l -> l.contains("DISARM")), "DISARM asked for the link's return: " + lines);
        neverSelfDriving();
    }

    @Test
    void closingThePageMidWayDisarms() throws Exception {
        assertTrue(run(RoverSetupSteps.LinkStep.CONNECT).done(), lines.toString());
        assertTrue(run(RoverSetupSteps.LinkStep.ARM).done(), lines.toString());
        check.close();
        assertFalse(rover.fc().snapshot().armed(), "closed: disarmed before the link is let go");
    }
}
