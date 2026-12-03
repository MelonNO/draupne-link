package de.droiddrone.pc.rover.setup;

import de.droiddrone.pc.PcConfig;

import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Round 8: the setup's real router check, camera checks and link check, all over ONE link to the new rover
 * ({@link AppBench}: the app's ControlLink, RcSession, DriveInput). The Pi's steps stay the caller's (builder P1's).
 * The wizard's state takes them in one line:
 * <pre>
 * state.steps = RoverSetupLive.with(state.steps, config, target, log);
 * </pre>
 */
public final class RoverSetupLive {
    private RoverSetupLive() {
    }

    /**
     * @param base   the steps so far (the Pi's are kept)
     * @param target where the new rover is (its name, address and link port; null result: none known yet)
     * @param log    the app log's lines
     */
    public static RoverSetupSteps with(RoverSetupSteps base, PcConfig config, Supplier<AppBench.Target> target, Consumer<String> log) {
        AppBench bench = new AppBench(config, target, log);
        return new RoverSetupSteps(new RoverRouterCheck(bench), base.pi, new RoverCameraCheck(bench), new RoverBenchCheck(bench, RoverOutputs.REAL));
    }
}
