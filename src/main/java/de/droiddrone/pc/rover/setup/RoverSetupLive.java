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
     * Where the new rover is, for the app: the rover the Pi install named (installedName; null: none yet), else the
     * device chosen in the main window when it is a rover; its address from the app's name map, else the chosen device's;
     * its port the link port (a virtual one's own, as Connection does). Null: no rover known.
     */
    public static Supplier<AppBench.Target> appTarget(PcConfig config, de.droiddrone.pc.Names names, Supplier<String> installedName) {
        return () -> {
            String installed = installedName == null ? null : installedName.get();
            String chosen = config.getString(de.droiddrone.pc.Names.PHONE_NAME_KEY);
            String name = installed != null && !installed.isBlank() ? installed.trim()
                    : chosen != null && de.droiddrone.pc.Names.kindOf(chosen) == de.droiddrone.pc.Names.Kind.ROVER ? chosen : null;
            if (name == null) return null;
            String ip = names == null ? null : names.ipOf(name);
            if (ip == null && name.equalsIgnoreCase(chosen)) ip = config.getIp();
            if (ip == null || ip.isBlank()) return null;
            try {
                return new AppBench.Target(name, java.net.InetAddress.getByName(ip),
                        de.droiddrone.pc.fleet.VirtualFleet.portOf(ip, config.getPort()));
            } catch (java.net.UnknownHostException e) {
                return null;
            }
        };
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
