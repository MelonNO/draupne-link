package de.droiddrone.pc.rover.setup;

import de.droiddrone.pc.rover.PadState;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 3 Dec, the coordinator's run on a loaded PC: STEER AND DRIVE said "back at neutral" while the virtual rover's throttle
 * output was at 1432 (reverse). A first reading 16 - 25 us off neutral counted as "moved" (over 15) AND as "back" (within
 * 25), so the reading from before the sticks were centred answered both. A rover whose outputs are reported late and
 * seldom, and whose commands take a moment: "back at neutral" must be true of the wheels when the step says it.
 */
class RoverBenchNeutralTest {
    /** A rover link whose throttle follows the pad late and slowly, and reports an output only once it has moved 18 us. */
    static final class Slow implements RoverBench {
        static final long LAG_MS = 300;
        static final int REPORT_US = 18;
        static final double US_PER_S = 150;
        volatile boolean armed;
        private PadState pad = PadState.rest(), pending = PadState.rest();
        private long pendingAt, steppedAt = ms();
        private double throttle = 1500, steering = 1500;
        private int reportThrottle = 1500, reportSteering = 1500;

        static long ms() {
            return System.nanoTime() / 1_000_000L;
        }

        /** The wheels' real throttle output now. */
        synchronized double throttleNow() {
            step();
            return throttle;
        }

        private void step() {
            long now = ms();
            if (pendingAt != 0 && now - pendingAt >= LAG_MS) {
                pad = pending;
                pendingAt = 0;
            }
            double dt = (now - steppedAt) / 1000.0;
            steppedAt = now;
            float thr = (pad.axis(PadState.RIGHT_TRIGGER) + 1) / 2 - (pad.axis(PadState.LEFT_TRIGGER) + 1) / 2;
            double wantT = armed ? 1500 + 200 * thr : 1500, wantS = armed ? 1500 + 400 * pad.axis(PadState.LEFT_X) : 1500;
            throttle += Math.max(-US_PER_S * dt, Math.min(US_PER_S * dt, wantT - throttle));
            steering += Math.max(-4 * US_PER_S * dt, Math.min(4 * US_PER_S * dt, wantS - steering));
            if (Math.abs(throttle - reportThrottle) >= REPORT_US || throttle == wantT) reportThrottle = (int) Math.round(throttle);
            if (Math.abs(steering - reportSteering) >= REPORT_US || steering == wantS) reportSteering = (int) Math.round(steering);
        }

        @Override
        public String connect(long timeoutMs) {
            return null;
        }

        @Override
        public String name() {
            return "RoverBravo";
        }

        @Override
        public boolean connected() {
            return true;
        }

        @Override
        public synchronized RoverWire.State state() {
            step();
            RoverWire.State s = new RoverWire.State();
            if (armed) s.flags |= RoverWire.FLAG_ARMED;
            s.servoUs[0] = reportSteering;
            s.servoUs[1] = reportThrottle;
            RoverDriveWire.State d = new RoverDriveWire.State();
            d.waitS = RoverDriveWire.WAIT_NEVER;
            s.extras.put(RoverDriveWire.EXTRA_ID, d.encode());
            return s;
        }

        @Override
        public int mode() {
            return RoverRules.MODE_MANUAL;
        }

        @Override
        public synchronized void pad(PadState p) {
            step();
            if (p.button(PadState.MENU)) armed = true;
            pending = p;
            pendingAt = ms();
        }

        @Override
        public void frames(boolean on) {
        }

        @Override
        public synchronized void disarm() {
            armed = false;
        }

        @Override
        public void close() {
        }
    }

    @Test
    void backAtNeutralIsSaidOnlyWhenTheWheelsAreThereAndStay() throws Exception {
        Slow rover = new Slow();
        RoverBenchCheck check = new RoverBenchCheck(rover, RoverOutputs.REAL);
        assertTrue(check.run(RoverSetupSteps.LinkStep.CONNECT, l -> { }).done());
        assertTrue(check.run(RoverSetupSteps.LinkStep.ARM, l -> { }).done());
        RoverSetupSteps.Outcome d = check.run(RoverSetupSteps.LinkStep.DRIVE, l -> { });
        assertTrue(d.done(), d.line());
        double worst = 0;
        long end = Slow.ms() + 900; // the wheels at the moment the step says so, and what they do next
        while (Slow.ms() < end) {
            worst = Math.max(worst, Math.abs(rover.throttleNow() - 1500));
            Thread.sleep(10);
        }
        assertTrue(worst <= RoverBenchCheck.BACK_US, "'back at neutral' said with the throttle " + Math.round(worst) + " us off neutral");
    }
}
