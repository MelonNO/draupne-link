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
