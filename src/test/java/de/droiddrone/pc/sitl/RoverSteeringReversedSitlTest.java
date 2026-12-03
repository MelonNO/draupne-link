package de.droiddrone.pc.sitl;

import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.rover.RoverBootWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.testing.Waits;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 11, ROVER > BOOT > STEERING REVERSED on ArduRover 4.7 (the simulator) through the whole chain - the pad through
 * the PC (DriveInput, ControlLink), the real Pi program on SITL's SERIAL1 with the real rover's values
 * ({@link RoverChainRig#REAL_DRIVING}):
 * <ul>
 *   <li>stick right driving forwards: output 1 above 1500, the rover turns right (SERVO1_REVERSED 0, as the Pi says);</li>
 *   <li>asked while armed: refused (REFUSED_ARMED), nothing written;</li>
 *   <li>disarmed (Menu held), STEERING REVERSED asked as the ROVER tab asks it (ROVER_SET 178, 1): the Pi writes
 *       SERVO1_REVERSED 1 (the output whose function is ground steering) and reads it back - DONE, REVERSED, and the
 *       simulator says 1;</li>
 *   <li>armed again, the same stick: RC1 unchanged, output 1 mirrored about 1500 - SITL's servo is mounted the normal way,
 *       so here it now turns LEFT (on the pilot's rover, whose servo sits the other way round, it turns right);</li>
 *   <li>disarmed, switched back (178, 0): SERVO1_REVERSED 0, and armed again it turns right.</li>
 * </ul>
 * What happened goes to %LOCALAPPDATA%\DraupneRover\round11\sr-sitl-steering.log. gradlew roverSitl --tests
 * "*RoverSteeringReversedSitlTest*" (instance: DRAUPNE_SITL_INSTANCE, 36 by default). Nothing here touches a real device.
 */
@Tag("roversitl")
class RoverSteeringReversedSitlTest {
    static final float RIGHT = 0.5f, TRIGGER = 0.6f;
    @TempDir
    Path state;
    final List<String> log = new CopyOnWriteArrayList<>();
    private final long t0 = System.currentTimeMillis();

    void say(String line) {
        String l = String.format("%6.1f s  %s", (System.currentTimeMillis() - t0) / 1000.0, line);
        log.add(l);
        System.out.println(l);
    }

    static int instance() {
        String n = System.getenv("DRAUPNE_SITL_INSTANCE");
        return n == null || n.isBlank() ? 36 : Integer.parseInt(n.trim());
    }

    /** What one turn showed. */
    record Turn(double yawDeg, double speedMs, int rc1, int out1) {}

    /** Forwards with the stick right for ms, then stopped. */
    Turn turn(RoverChainRig r, long ms) throws InterruptedException {
        r.pad(RoverChainRig.trigger(+1, TRIGGER, RIGHT));
        Thread.sleep(1000); // moving, the wheels turned
        double y0 = r.yawSum;
        Thread.sleep(ms);
        Turn t = new Turn(r.yawSum - y0, r.fwdMs, r.rc1, r.out1);
        r.stop();
        say("forwards, stick right " + RIGHT + " in " + RoverRules.modeName(r.mode) + ": " + t);
        return t;
    }

    static RoverBootWire.Boot boot(RoverChainRig r) {
        RoverWire.State s = r.drive.freshState();
        return s == null ? null : RoverBootWire.Boot.decode(s.extra(RoverBootWire.EXTRA_ID));
    }

    /** STEERING REVERSED as the ROVER tab asks it; its end as the Pi's boot state says it. */
    RoverBootWire.Boot ask(RoverChainRig r, int value, long ms) throws Exception {
        RoverBootWire.Boot before = boot(r);
        int count = before == null ? 0 : before.count();
        r.drive.sets().request(RoverBootWire.SET_STEERING_REVERSED, value, MonoClock.ms());
        Waits.waitFor(() -> {
            RoverBootWire.Boot b = boot(r);
            return b != null && b.count() > count && b.running() == RoverBootWire.JOB_NONE;
        }, ms, "the Pi's answer to ROVER_SET 178", r.texts);
        RoverBootWire.Boot b = boot(r);
        say("ROVER_SET 178 value " + value + " -> result " + b.steeringResult() + ", steering " + b.steering() + " on output "
                + b.steeringOutput() + ", said '" + b.said() + "'; SITL SERVO1_REVERSED " + r.sitl.fc.readParam("SERVO1_REVERSED", 3000));
        return b;
    }

    /** DISARM as the pilot does it: stopped, Menu held. */
    void disarm(RoverChainRig r) throws Exception {
        r.stop();
        r.hold(PadState.rest().press(PadState.MENU, true), 1300);
        r.hold(PadState.rest(), 300);
        Waits.waitFor(() -> !r.armed, 8000, "disarmed by the pad", r.texts);
        Thread.sleep(2500); // the DISARM's ROVER_SET answered (RoverSets: one in flight at a time)
        say("disarmed");
    }

    @Test
    void stickRightTurnsRight_reversedItTurnsLeft_switchedBackRight_refusedWhileArmed() throws Exception {
        Assumptions.assumeTrue(RoverSitl.installed(), "ArduRover SITL not installed");
        int instance = instance();
        Assumptions.assumeFalse(RoverSitl.portTaken(RoverSitl.consolePort(instance)), "SITL instance " + instance + " is in use");
        try (RoverChainRig r = new RoverChainRig(instance, RoverChainRig.REAL_DRIVING, state)) {
            Waits.waitFor(() -> boot(r) != null && boot(r).steering() == RoverBootWire.STEERING_NORMAL, 15_000,
                    "the Pixhawk's word on the PC: NORMAL", r.texts);
            assertEquals(1, boot(r).steeringOutput(), "SITL steers on output 1 (SERVO1_FUNCTION 26)");
            say("start: steering NORMAL on output " + boot(r).steeringOutput());
            r.armInManual();
            r.limit(40);

            Turn before = turn(r, 2000);
            assertTrue(before.out1() > 1550, "output 1 above 1500 " + before);
            assertTrue(before.yawDeg() > 20, "stick right: turns right " + before);

            Thread.sleep(2500); // RoverSets: the limit's answer first
            RoverBootWire.Boot armed = ask(r, 1, 10_000);
            assertEquals(RoverBootWire.RESULT_REFUSED_ARMED, armed.steeringResult(), "refused while armed");
            assertEquals(0f, r.sitl.fc.readParam("SERVO1_REVERSED", 3000), "nothing written while armed");
            assertTrue(r.armed, "still armed");

            disarm(r);
            RoverBootWire.Boot rev = ask(r, 1, 15_000);
            assertEquals(RoverBootWire.RESULT_DONE, rev.steeringResult(), "taken: " + rev);
            assertEquals(RoverBootWire.STEERING_REVERSED, rev.steering(), "read back: REVERSED");
            assertEquals(1f, r.sitl.fc.readParam("SERVO1_REVERSED", 3000), "the simulator says 1");
            assertFalse(r.armed, "nothing armed it");

            r.armInManual();
            Turn mirrored = turn(r, 2000);
            assertEquals(before.rc1(), mirrored.rc1(), 2, "RC1 (the input) unchanged " + mirrored);
            assertEquals(3000 - before.out1(), mirrored.out1(), 3, "output 1 mirrored about 1500 " + mirrored + " (before " + before + ")");
            assertTrue(mirrored.yawDeg() < -20, "the same stick on SITL's normally mounted servo: it now turns left " + mirrored);

            disarm(r);
            RoverBootWire.Boot normal = ask(r, 0, 15_000);
            assertEquals(RoverBootWire.RESULT_DONE, normal.steeringResult());
            assertEquals(RoverBootWire.STEERING_NORMAL, normal.steering());
            assertEquals(0f, r.sitl.fc.readParam("SERVO1_REVERSED", 3000), "back to 0");

            r.armInManual();
            Turn after = turn(r, 2000);
            assertTrue(after.out1() > 1550 && after.yawDeg() > 20, "switched back: right again " + after);
            say("proven: before " + before + ", reversed " + mirrored + ", back " + after);
        } finally {
            Path out = Path.of(System.getenv("LOCALAPPDATA"), "DraupneRover", "round11");
            Files.createDirectories(out);
            Files.write(out.resolve("sr-sitl-steering.log"), log);
        }
    }
}
