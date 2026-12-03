package de.droiddrone.pc.rover.setup;

import de.droiddrone.rover.RoverLanWire;
import de.droiddrone.rover.RoverWire;

import java.util.List;
import java.util.function.Consumer;

/**
 * Round 8: the router CHECK for a router that is already set up, done through the rover's Pi (it sits on the router's
 * network; this PC may not): ROVER_SET {@link RoverLanWire#SET_LAN_CHECK} over the setup's link, the Pi's answer in the
 * rover's state. One plain line per check - "OK: ..." or "TO DO: ..." with what the pilot does. Done when the rover can
 * be driven through it: the gateway, the internet, the camera and the Pi's own address. The Pixhawk's network address
 * and a fixed Pi address are said, not required (the Pi talks to the Pixhawk by USB by default). This PC sets nothing up
 * on the router in this round: its own page does (said; the password and CONFIRM greyed).
 */
public final class RoverRouterCheck implements RoverSetupSteps.Router {
    /** The Pi's answer waited for this long (its pings and connections take a few seconds). */
    static final long ANSWER_MS = 20_000;
    static final String OWN_PAGE = "Set up in the router's own page for now (its address range 192.168.144.0/24, mobile data, Wi-Fi): "
            + "this PC only checks it, through the rover's Pi.";

    private final RoverBench bench;

    public RoverRouterCheck(RoverBench bench) {
        this.bench = bench;
    }

    @Override
    public String setUpRefused() {
        return OWN_PAGE;
    }

    @Override
    public List<String> plan(String apn) {
        return List.of(OWN_PAGE, "Wanted: router " + PiCard.ROUTER + ", camera " + PiCard.CAMERA + " (its factory address), Pixhawk "
                + PiCard.PIXHAWK + ", the Pi fixed at " + PiCard.PI + ".", "CHECK asks the rover's Pi (installed, its program running).");
    }

    @Override
    public RoverSetupSteps.Outcome apply(char[] adminPassword, String apn, Consumer<String> log) {
        if (adminPassword != null) java.util.Arrays.fill(adminPassword, '\0');
        return RoverSetupSteps.Outcome.no(OWN_PAGE);
    }

    @Override
    public RoverSetupSteps.Outcome reachable() {
        return check(l -> { });
    }

    @Override
    public RoverSetupSteps.Outcome check(Consumer<String> log) {
        Consumer<String> say = log == null ? l -> { } : log;
        try {
            if (!bench.connected()) {
                String why = bench.connect(RoverBenchCheck.CONNECT_MS);
                if (why != null) return RoverSetupSteps.Outcome.no(why);
            }
            RoverLanWire.Lan before = RoverLanWire.Lan.of(bench.state());
            int count0 = before == null ? -1 : before.count();
            if (!bench.ask(RoverLanWire.SET_LAN_CHECK, 1)) return RoverSetupSteps.Outcome.no("No link to the rover: CHECK again.");
            say.accept("The rover's Pi checks its network ...");
            RoverLanWire.Lan[] got = {null};
            boolean answered = RoverBenchCheck.until(() -> {
                RoverLanWire.Lan l = RoverLanWire.Lan.of(bench.state());
                if (l != null && l.phase() == RoverLanWire.PHASE_DONE && l.count() != count0) got[0] = l;
                return got[0] != null || bench.answer(RoverLanWire.SET_LAN_CHECK) == RoverWire.RESULT_UNKNOWN_ITEM;
            }, ANSWER_MS);
            RoverLanWire.Lan l = got[0];
            if (l == null) {
                return RoverSetupSteps.Outcome.no(answered ? "The rover's program has no router check: install the new one (PI INSTALL)."
                        : "No answer from the rover's Pi in " + ANSWER_MS / 1000 + " s: CHECK again.");
            }
            if (l.has(RoverLanWire.VIRTUAL)) return RoverSetupSteps.Outcome.no("A virtual rover: it has no router to check.");
            return judge(l, say);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return RoverSetupSteps.Outcome.no("Stopped.");
        }
    }

    /** The Pi's answer, one line a check; done when the gateway, the internet, the camera and the Pi's address are there. */
    static RoverSetupSteps.Outcome judge(RoverLanWire.Lan l, Consumer<String> say) {
        String gw = RoverLanWire.ip(l.gateway());
        boolean gateway = l.has(RoverLanWire.GATEWAY);
        say.accept(gateway ? "OK: gateway " + gw + " answers."
                : l.gateway() == 0 ? "TO DO: the Pi has no gateway: its network cable to the router, the router on."
                : "TO DO: gateway " + gw + " does not answer: the router on, the Pi's cable in.");
        boolean internet = l.has(RoverLanWire.INTERNET);
        say.accept(internet ? "OK: internet." : "TO DO: no internet from the rover: the router's mobile data (SIM, APN) in its own page.");
        String cam = RoverLanWire.ip(l.cameraIp()) + ":" + l.cameraPort();
        boolean camera = l.has(RoverLanWire.CAMERA);
        say.accept(camera ? "OK: camera " + cam + " answers."
                : l.has(RoverLanWire.NO_CAMERA_URL) ? "TO DO: the Pi's settings name no camera (CAMERA_URL): PI INSTALL writes it."
                : "TO DO: the camera does not answer at " + cam + ": its cable and power; its factory address is " + PiCard.CAMERA + ".");
        String px = RoverLanWire.ip(l.pixhawkIp());
        say.accept(l.has(RoverLanWire.PIXHAWK) ? "OK: Pixhawk " + px + " answers on the network."
                : "Pixhawk " + px + " not on the network: fine with its USB cable to the Pi (SETTINGS gives it its address).");
        String pi = RoverLanWire.ip(l.piIp()) + (l.iface().isEmpty() ? "" : " on " + l.iface());
        boolean piThere = l.piIp() != 0;
        say.accept(!piThere ? "TO DO: the Pi has no address on the router's network: its cable."
                : l.has(RoverLanWire.FIXED) ? "OK: the Pi is " + pi + ", a fixed address."
                : "The Pi is " + pi + " by DHCP: it may change - give it a fixed one (" + PiCard.PI + ") in the router's page.");
        boolean done = gateway && internet && camera && piThere;
        return done ? RoverSetupSteps.Outcome.ok("The router is ready for the rover.")
                : RoverSetupSteps.Outcome.no("Not ready: the TO DO lines above, then CHECK again.");
    }
}
