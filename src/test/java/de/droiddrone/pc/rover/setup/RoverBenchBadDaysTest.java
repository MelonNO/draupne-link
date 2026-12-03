package de.droiddrone.pc.rover.setup;

import de.droiddrone.pc.rover.PadState;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 8: the link check on the bad days, against a made-up rover link: a rover that will not arm, one whose
 * steering does not move, one that keeps driving after the cut, one with DRIVE BACK on, the Pi stopped (or not) by the
 * pilot. Every failure ends with the sticks centred, the frames going and DISARM asked; the words say what to do.
 */
class RoverBenchBadDaysTest {
    /** A made-up rover link: the test says what the rover reports; the check's pad, frames and disarms are written down. */
    static final class MadeUp implements RoverBench {
        volatile boolean linked = true, armed, armRefused, steeringDead, keepsDriving, ignoresDisarm;
        volatile int mode = RoverRules.MODE_MANUAL, waitS = RoverDriveWire.WAIT_NEVER;
        volatile PadState pad = PadState.rest();
        volatile boolean frames = true;
        volatile int disarms, closes;
        /** Something other than rest was held (the wheels could turn). */
        volatile boolean moved;
        /** The Pi's power pulled (no state any more) this long after the throttle was first held, ms; 0: never. */
        volatile long piPulledAfterMs;
        private volatile long throttleSince;

        @Override
        public String connect(long timeoutMs) {
            return linked ? null : "no answer";
        }

        @Override
        public String name() {
            return "RoverBravo";
        }

        @Override
        public boolean connected() {
            return linked && !piPulled();
        }

        private boolean piPulled() {
            return piPulledAfterMs > 0 && throttleSince > 0 && System.nanoTime() / 1_000_000L - throttleSince > piPulledAfterMs;
        }

        @Override
        public RoverWire.State state() {
            if (!connected()) return null;
            RoverWire.State s = new RoverWire.State();
            if (armed) s.flags |= RoverWire.FLAG_ARMED;
            float steer = pad.axis(PadState.LEFT_X);
            float thr = (pad.axis(PadState.RIGHT_TRIGGER) + 1) / 2 - (pad.axis(PadState.LEFT_TRIGGER) + 1) / 2;
            boolean live = frames || keepsDriving;
            s.servoUs[0] = armed && live && !steeringDead ? 1500 + Math.round(400 * steer) : 1500;
            s.servoUs[1] = armed && live ? 1500 + Math.round(200 * thr) : 1500;
            if (armed && !frames && keepsDriving && s.servoUs[1] == 1500) s.servoUs[1] = 1560; // its last throttle, held
            if (thr != 0 && throttleSince == 0) throttleSince = System.nanoTime() / 1_000_000L;
            RoverDriveWire.State d = new RoverDriveWire.State();
            d.waitS = waitS;
            s.extras.put(RoverDriveWire.EXTRA_ID, d.encode());
            return s;
        }

        @Override
        public int mode() {
            if (!connected()) return -1;
            return !frames && armed && !keepsDriving ? RoverRules.MODE_HOLD : mode;
        }

        @Override
        public void pad(PadState p) {
            pad = p;
            if (p.button(PadState.MENU) && !armRefused && frames && connected()) armed = true; // Menu held: the rover arms
            if (p.axis(PadState.LEFT_X) != 0 || p.axis(PadState.RIGHT_TRIGGER) > -1 || p.axis(PadState.LEFT_TRIGGER) > -1) moved = true;
        }

        @Override
        public void frames(boolean on) {
            frames = on;
        }

        @Override
        public void disarm() {
            disarms++;
            if (!ignoresDisarm && connected()) armed = false;
        }

        @Override
        public void close() {
            closes++;
        }
    }

    private final MadeUp rover = new MadeUp();
    private final RoverBenchCheck check = new RoverBenchCheck(rover, RoverOutputs.REAL);
    private final List<String> asked = new CopyOnWriteArrayList<>();

    private RoverSetupSteps.Outcome run(RoverSetupSteps.LinkStep s) {
        return check.run(s, l -> { });
    }

    private void endsSafe() {
        assertFalse(rover.pad.button(PadState.MENU), "Menu let go");
        assertEquals(PadState.rest().axis(PadState.RIGHT_TRIGGER), rover.pad.axis(PadState.RIGHT_TRIGGER), "trigger out");
        assertEquals(0f, rover.pad.axis(PadState.LEFT_X), "steering centred");
        assertTrue(rover.frames, "centred frames going");
        assertTrue(rover.disarms > 0, "DISARM asked");
    }

    @Test
    void armRefusedSaysSoAndDisarms() {
        rover.armRefused = true;
        assertTrue(run(RoverSetupSteps.LinkStep.CONNECT).done());
        RoverSetupSteps.Outcome a = run(RoverSetupSteps.LinkStep.ARM);
        assertFalse(a.done());
        assertTrue(a.line().startsWith("ARM refused"), a.line());
        endsSafe();
    }

    @Test
    void steeringThatDoesNotMoveStopsTheDriveAndDisarms() {
        rover.steeringDead = true;
        run(RoverSetupSteps.LinkStep.CONNECT);
        assertTrue(run(RoverSetupSteps.LinkStep.ARM).done());
        RoverSetupSteps.Outcome d = run(RoverSetupSteps.LinkStep.DRIVE);
        assertFalse(d.done());
        assertTrue(d.line().startsWith("STEERING"), d.line());
        assertFalse(rover.armed, "disarmed");
        endsSafe();
    }

    @Test
    void aRoverThatKeepsDrivingAfterTheCutIsAStop() {
        rover.keepsDriving = true;
        run(RoverSetupSteps.LinkStep.CONNECT);
        assertTrue(run(RoverSetupSteps.LinkStep.ARM).done());
        RoverSetupSteps.Outcome c = run(RoverSetupSteps.LinkStep.CUT);
        assertFalse(c.done());
        assertTrue(c.line().startsWith("STOP"), c.line());
        assertTrue(c.line().contains("battery"), "what to do: " + c.line());
        endsSafe();
    }

    @Test
    void driveBackOnRefusesTheCutBeforeAnythingMoves() {
        rover.waitS = 30;
        run(RoverSetupSteps.LinkStep.CONNECT);
        assertTrue(run(RoverSetupSteps.LinkStep.ARM).done());
        RoverSetupSteps.Outcome c = run(RoverSetupSteps.LinkStep.CUT);
        assertFalse(c.done());
        assertTrue(c.line().contains("DRIVE BACK"), c.line());
        assertFalse(rover.moved, "nothing moved");
    }

    @Test
    void stopThePiIsThePilotsWordAfterTheLinkWentSilent() {
        check.pilot(q -> {
            asked.add(q);
            return true;
        });
        run(RoverSetupSteps.LinkStep.CONNECT);
        assertTrue(run(RoverSetupSteps.LinkStep.ARM).done());
        rover.piPulledAfterMs = 1500;
        RoverSetupSteps.Outcome s = run(RoverSetupSteps.LinkStep.STOP_PI);
        assertTrue(s.done(), s.line());
        assertTrue(rover.moved, "the wheels turned while the Pi was stopped");
        assertTrue(asked.stream().anyMatch(q -> q.contains("wheels stop")), "the pilot asked whether the wheels stopped: " + asked);
        assertFalse(rover.frames && !rover.pad.equals(PadState.rest()) && rover.pad.axis(PadState.RIGHT_TRIGGER) > -1, "no throttle left asked");
        assertTrue(rover.disarms > 0, "DISARM asked for when the link returns");
    }

    @Test
    void stopThePiAnsweredNoIsAStop() {
        check.pilot(q -> !q.contains("wheels stop"));
        run(RoverSetupSteps.LinkStep.CONNECT);
        assertTrue(run(RoverSetupSteps.LinkStep.ARM).done());
        rover.piPulledAfterMs = 1500;
        RoverSetupSteps.Outcome s = run(RoverSetupSteps.LinkStep.STOP_PI);
        assertFalse(s.done());
        assertTrue(s.line().startsWith("STOP"), s.line());
    }

    @Test
    void aPiNotStoppedInTimeEndsWithNeutralAndDisarm() {
        check.pilot(q -> true);
        RoverBenchCheck.stopPiWaitMs = 1500;
        try {
            run(RoverSetupSteps.LinkStep.CONNECT);
            assertTrue(run(RoverSetupSteps.LinkStep.ARM).done());
            RoverSetupSteps.Outcome s = run(RoverSetupSteps.LinkStep.STOP_PI);
            assertFalse(s.done());
            endsSafe();
        } finally {
            RoverBenchCheck.stopPiWaitMs = RoverBenchCheck.STOP_PI_WAIT_MS;
        }
    }

    @Test
    void closingDisarmsAndLetsGo() {
        run(RoverSetupSteps.LinkStep.CONNECT);
        assertTrue(run(RoverSetupSteps.LinkStep.ARM).done());
        check.close();
        assertFalse(rover.armed);
        assertEquals(1, rover.closes);
    }
}
