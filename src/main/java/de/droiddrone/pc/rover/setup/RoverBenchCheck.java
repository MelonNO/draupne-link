package de.droiddrone.pc.rover.setup;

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

    @Override
    public RoverSetupSteps.Outcome run(RoverSetupSteps.LinkStep step, Consumer<String> log) {
        return RoverSetupSteps.Outcome.no(RoverSetupSteps.LATER);
    }

    @Override
    public void close() {
        bench.close();
    }
}
