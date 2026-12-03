package de.droiddrone.pc.rover.setup;

import java.util.List;
import java.util.function.Consumer;

/** Round 8: the router CHECK through the rover's Pi. Work in progress. */
public final class RoverRouterCheck implements RoverSetupSteps.Router {
    private final RoverBench bench;

    public RoverRouterCheck(RoverBench bench) {
        this.bench = bench;
    }

    @Override
    public RoverSetupSteps.Outcome reachable() {
        return RoverSetupSteps.Outcome.no(RoverSetupSteps.LATER);
    }

    @Override
    public List<String> plan(String apn) {
        return List.of();
    }

    @Override
    public RoverSetupSteps.Outcome apply(char[] adminPassword, String apn, Consumer<String> log) {
        return RoverSetupSteps.Outcome.no(RoverSetupSteps.LATER);
    }
}
