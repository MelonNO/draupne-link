package de.droiddrone.pc.rover.setup;

import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;

import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Round 8: the setup's link and bench check (step 11), wheels off the ground - CONNECT, ARM, STEER AND DRIVE, CUT,
 * STOP THE PI, DISARM - through the app's own rover link and rules ({@link RoverBench}). A step that fails or times out
 * centres the sticks and disarms; {@link #close} does the same whenever the page goes.
 */
public final class RoverBenchCheck implements RoverSetupSteps.Link {
    private final RoverBench bench;
    private final RoverOutputs outputs;
    private volatile Predicate<String> ask = q -> false;

    public RoverBenchCheck(RoverBench bench, RoverOutputs outputs) {
        this.bench = bench;
        this.outputs = outputs == null ? RoverOutputs.REAL : outputs;
    }

    @Override
    public void pilot(Predicate<String> ask) {
        if (ask != null) this.ask = ask;
    }

    /** CONNECT waits this long for the rover's answer. */
    static final long CONNECT_MS = 15_000;
    /** Menu held this long arms (DriveInput.ARM_HOLD_MS and some), then the rover's ARMED waited for this long. */
    static final long MENU_HOLD_MS = DriveInput.ARM_HOLD_MS + 300, ARMED_WAIT_MS = 4000;
    /** After ARMED, its stick mode (MANUAL, asked by DriveInput after an ARM) waited for this long. */
    static final long MODE_WAIT_MS = 3000;

    @Override
    public RoverSetupSteps.Outcome run(RoverSetupSteps.LinkStep step, Consumer<String> log) {
        Consumer<String> say = log == null ? l -> { } : log;
        try {
            return switch (step) {
                case CONNECT -> connect();
                case ARM -> arm(say);
                case DRIVE -> drive(say);
                default -> RoverSetupSteps.Outcome.no(RoverSetupSteps.LATER);
            };
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return safe("Stopped.");
        } catch (RuntimeException e) {
            return safe("Stopped: " + e.getMessage());
        }
    }

    private RoverSetupSteps.Outcome connect() throws InterruptedException {
        String why = bench.connect(CONNECT_MS);
        if (why != null) return RoverSetupSteps.Outcome.no(why);
        RoverWire.State s = bench.state();
        boolean armed = s != null && s.has(RoverWire.FLAG_ARMED);
        return RoverSetupSteps.Outcome.ok("Connected to " + bench.name() + (armed ? " (ARMED)." : ", disarmed."));
    }

    private RoverSetupSteps.Outcome arm(Consumer<String> say) throws InterruptedException {
        if (!bench.connected()) return RoverSetupSteps.Outcome.no("Not connected: CONNECT first.");
        if (armed()) return RoverSetupSteps.Outcome.ok("Armed already.");
        if (!until(() -> stickModeOrHold(bench.mode()), MODE_WAIT_MS)) {
            return RoverSetupSteps.Outcome.no("Not armed: the rover is in " + RoverRules.modeName(bench.mode()) + ", it arms in MANUAL or HOLD only.");
        }
        say.accept("Menu held " + MENU_HOLD_MS / 100 / 10.0 + " s, sticks centred ...");
        bench.pad(PadState.rest().press(PadState.MENU, true));
        Thread.sleep(MENU_HOLD_MS);
        bench.pad(PadState.rest());
        if (!until(this::armed, ARMED_WAIT_MS)) return safe("ARM refused: the rover did not arm in " + ARMED_WAIT_MS / 1000 + " s.");
        if (!until(() -> RoverRules.isStickMode(bench.mode()), MODE_WAIT_MS)) {
            return safe("Armed, but not in MANUAL (" + RoverRules.modeName(bench.mode()) + "): disarmed.");
        }
        return RoverSetupSteps.Outcome.ok("Armed, " + RoverRules.modeName(bench.mode()) + ".");
    }

    /** DRIVE: the steering stick's deflection (0..1), the trigger's press (0..1, small), each this long. */
    static final float STEER = 0.6f, TRIGGER = 0.4f;
    static final long PHASE_MS = 800, SETTLE_MS = 400;
    /** An output this far from where it stood moved; this near it, it is back (us). */
    static final int MOVED_US = 15, BACK_US = 25;
    /** The throttle back within BACK_US of where it stood, waited for this long after the sticks are centred. */
    static final long NEUTRAL_WAIT_MS = 1500;

    /** A pad with the right trigger (forward, sign 1) or the left (reverse, -1) pressed by press (0..1). */
    static PadState trigger(int sign, float press) {
        return PadState.rest().with(sign > 0 ? PadState.RIGHT_TRIGGER : PadState.LEFT_TRIGGER, -1f + 2f * press);
    }

    /** A Pixhawk output as the rover reports it (1-based), 0: not known. */
    private int output(int n) {
        RoverWire.State s = bench.state();
        return s == null || n < 1 || n > s.servoUs.length ? 0 : s.servoUs[n - 1];
    }

    /** Holds the pad for ms while the rover's output n is read: {lowest, highest} seen (0, 0: none read). */
    private int[] hold(PadState p, long ms, int n) throws InterruptedException {
        bench.pad(p);
        int lo = Integer.MAX_VALUE, hi = 0;
        long end = System.nanoTime() + ms * 1_000_000L;
        while (System.nanoTime() < end) {
            int us = output(n);
            if (us > 0) {
                lo = Math.min(lo, us);
                hi = Math.max(hi, us);
            }
            Thread.sleep(20);
        }
        return hi == 0 ? new int[]{0, 0} : new int[]{lo, hi};
    }

    /** The rover is armed, in a stick mode, its state fresh: null, else why it may not drive. */
    private String mayDrive() {
        if (!bench.connected()) return "Not connected: CONNECT first.";
        if (!armed()) return "Not armed: ARM first.";
        if (!RoverRules.isStickMode(bench.mode())) return "Not in MANUAL (" + RoverRules.modeName(bench.mode()) + "): ARM again.";
        return null;
    }

    private RoverSetupSteps.Outcome drive(Consumer<String> say) throws InterruptedException {
        String no = mayDrive();
        if (no != null) return RoverSetupSteps.Outcome.no(no);
        int st = outputs.steering(), th = outputs.throttle();
        int st0 = output(st), th0 = output(th);
        if (st0 == 0 || th0 == 0) return RoverSetupSteps.Outcome.no("The rover reports no outputs: nothing driven.");
        say.accept("Steer right, left ...");
        // the outputs come back with the rover's state (5 a second) a few tenths late: each move is judged over its whole
        // sequence, the settle after it included
        int[] steer = span(hold(PadState.rest().with(PadState.LEFT_X, STEER), PHASE_MS, st),
                hold(PadState.rest().with(PadState.LEFT_X, -STEER), PHASE_MS, st), hold(PadState.rest(), SETTLE_MS, st));
        if (!bothWays(steer, st0)) return safe("STEERING: output " + st + " did not move both ways (" + range(steer) + "): disarmed.");
        say.accept("Forward, reverse, a little ...");
        int[] drive = span(hold(trigger(1, TRIGGER), PHASE_MS, th), hold(PadState.rest(), SETTLE_MS, th),
                hold(trigger(-1, TRIGGER), PHASE_MS, th), hold(PadState.rest(), SETTLE_MS, th));
        if (!bothWays(drive, th0)) return safe("THROTTLE: output " + th + " did not move both ways (" + range(drive) + "): disarmed.");
        if (!until(() -> Math.abs(output(th) - th0) <= BACK_US, NEUTRAL_WAIT_MS)) {
            return safe("STOP: the throttle did not come back to neutral (output " + th + " " + output(th) + " us): disarmed.");
        }
        return RoverSetupSteps.Outcome.ok("Steered both ways (output " + st + " " + range(steer) + "), drove both ways (output " + th + " "
                + range(drive) + "), back at neutral.");
    }

    /** The lowest and highest of several readings ({0, 0}: none read). */
    private static int[] span(int[]... rs) {
        int lo = Integer.MAX_VALUE, hi = 0;
        for (int[] r : rs) {
            if (r[1] == 0) continue;
            lo = Math.min(lo, r[0]);
            hi = Math.max(hi, r[1]);
        }
        return hi == 0 ? new int[]{0, 0} : new int[]{lo, hi};
    }

    /** The output went above where it stood and below it. */
    private static boolean bothWays(int[] r, int at) {
        return r[1] != 0 && r[1] - at > MOVED_US && at - r[0] > MOVED_US;
    }

    private static String range(int[] r) {
        return r[1] == 0 ? "not read" : r[0] + "-" + r[1] + " us";
    }

    private static boolean stickModeOrHold(int mode) {
        return RoverRules.isStickMode(mode) || mode == RoverRules.MODE_HOLD;
    }

    /** The rover says ARMED (a fresh state). */
    private boolean armed() {
        RoverWire.State s = bench.state();
        return s != null && s.has(RoverWire.FLAG_ARMED);
    }

    /** A failed step: the sticks centred, frames going, DISARM asked (and waited for a little); its words. */
    private RoverSetupSteps.Outcome safe(String why) {
        bench.pad(PadState.rest());
        bench.frames(true);
        bench.disarm();
        try {
            until(() -> !armed(), ARMED_WAIT_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return RoverSetupSteps.Outcome.no(why + (armed() ? " STILL ARMED: pull the rover's battery." : ""));
    }

    /** Waits up to ms for the condition (50 ms steps); true when it held. */
    static boolean until(java.util.function.BooleanSupplier c, long ms) throws InterruptedException {
        long end = System.nanoTime() + ms * 1_000_000L;
        while (true) {
            if (c.getAsBoolean()) return true;
            if (System.nanoTime() >= end) return false;
            Thread.sleep(50);
        }
    }

    @Override
    public void close() {
        bench.close();
    }
}
