package de.droiddrone.pc.rover.setup;

import java.util.List;
import java.util.function.Consumer;

/**
 * The steps of "Set up a new rover" that need the rover's router and its Pi (2 router, 3 Pi card, 4 Pi install,
 * 9 camera, 11 link and bench check), behind interfaces: the pages' flow and texts are built and walked now; the real
 * router (RUTX50 API) and Pi (SSH install) parts are filled in later. {@link #later()} answers each with "not in this
 * build yet" and lets the owner go on; the tests give made-up ones.
 */
public final class RoverSetupSteps {
    /** One step's answer: done or not, and one line for the page. */
    public record Outcome(boolean done, String line) {
        public static Outcome ok(String line) {
            return new Outcome(true, line);
        }

        public static Outcome no(String line) {
            return new Outcome(false, line);
        }
    }

    /** The line a step not built yet answers with. */
    public static final String LATER = "Not in this build yet: done by hand for now (docs/rover/PI-INSTALL.md).";

    /** Step 2: the router, through its API, from a PC on its network. */
    public interface Router {
        /** The PC reaches the router at its factory or set address. */
        Outcome reachable();

        /** What apply would change, one line each. */
        List<String> plan(String apn);

        /** Admin password (kept on this PC with Windows' own encryption), LAN, the Pi's fixed address, APN, the Pi's read-only user. */
        Outcome apply(char[] adminPassword, String apn, Consumer<String> log);

        /** Round 8: CHECK - a router that is set up, one line per check on log; done when the rover can be driven through it. */
        default Outcome check(Consumer<String> log) {
            return reachable();
        }

        /** Round 8: why this PC does not set the router up (its password and CONFIRM greyed with these words); null: it does. */
        default String setUpRefused() {
            return null;
        }
    }

    /** A device of this PC's tailnet (tailscale status --json) for the Pi install's PI list. */
    public record PiDevice(String name, String address, boolean online) {
        @Override
        public String toString() {
            return name + "  " + address + (online ? "" : "  (offline)");
        }
    }

    /**
     * Steps 3 and 4: the Pi's SD card, then the install over SSH from this PC. Round 8: CHECK and INSTALL with the Pi's
     * user and password ({@link PiInstaller}); the methods from before stay for the made-up ones.
     */
    public interface Pi {
        /** This PC's SSH public key for the card (null: none yet). */
        String publicKey();

        /** The Pi found on the router's network. */
        Outcome find();

        /** Tailscale (its login link shown), the rover software, the read-only system, the clock wake-up. */
        Outcome install(String roverName, Consumer<String> log);

        /** Round 8: this PC's tailnet's devices for the PI list (online first); none: the PI is typed. */
        default List<PiDevice> devices() {
            return List.of();
        }

        /** Round 8: the name the page offers - the next free RoverAlpha, RoverBravo ... */
        default String nextName() {
            return "RoverAlpha";
        }

        /** Round 8, CHECK: logs in with the password, says what it found, changes nothing. The login is wiped after. */
        default Outcome check(PiLogin login, Consumer<String> log) {
            login.wipe();
            return find();
        }

        /**
         * Round 8, INSTALL: the rover program onto the Pi with these settings, started, until it answers by its name. The
         * login is wiped after.
         */
        default Outcome install(PiLogin login, PiSettings settings, Consumer<String> log) {
            login.wipe();
            return install(settings.name(), log);
        }
    }

    /** These steps with another Pi part (round 8: the app's own, {@link SshPi}). */
    public RoverSetupSteps withPi(Pi other) {
        return new RoverSetupSteps(router, other, camera, link);
    }

    /** Step 9's checks. */
    public enum CameraCheck { PICTURE, AIM, ZOOM } // round 6: a rover records as a drone does, on this PC - no RECORD step

    public interface Camera {
        Outcome check(CameraCheck what, Consumer<String> log);
    }

    /**
     * Step 11's checks, in order; {@link #moves}: the wheels turn (wheels off the ground, asked first). Round 8: the cut
     * is this PC's stick frames stopping (the router is not set up from here: no Wi-Fi step); DISARM ends it, always.
     */
    public enum LinkStep {
        CONNECT("Connect", false), ARM("Arm", true), DRIVE("Steer and drive", true),
        CUT("Cut the link: the wheels stop", true),
        STOP_PI("Stop the Pi: the wheels stop", true), DISARM("Disarm", false);

        public final String words;
        public final boolean moves;

        LinkStep(String words, boolean moves) {
            this.words = words;
            this.moves = moves;
        }
    }

    /**
     * The link check's steps. Never a self-driving mode of a disarmed rover ({@link #mayAsk}): measured on ArduRover
     * 4.7.3, RTL asked while disarmed raises an internal error and the Pixhawk refuses to arm until it restarts.
     */
    public interface Link {
        Outcome run(LinkStep step, Consumer<String> log);

        /** Round 8: how a step asks the pilot a yes / no question (the page's dialog); the default never asks. */
        default void pilot(java.util.function.Predicate<String> ask) {
        }

        /** Round 8: the page is closed (any way): the wheels neutral, the rover disarmed, the link let go. */
        default void close() {
        }

        /** Round 8: DISARM pressed while a step runs: the sticks centred and DISARM now; the step ends as failed. */
        default void abort() {
        }
    }

    /**
     * May a setup step ask the rover for this mode now? Never GUIDED, AUTO, RTL or SMART_RTL while it is disarmed (or
     * not known to be armed): ArduRover 4.7.3 then raises an internal error and refuses to arm until restarted.
     */
    public static boolean mayAsk(int mode, boolean armed) {
        return armed || !de.droiddrone.rover.RoverRules.isSelfDriving(mode);
    }

    public final Router router;
    public final Pi pi;
    public final Camera camera;
    public final Link link;

    public RoverSetupSteps(Router router, Pi pi, Camera camera, Link link) {
        this.router = router;
        this.pi = pi;
        this.camera = camera;
        this.link = link;
    }

    /** Every step answers "not in this build yet"; the Pi card's key is read from this PC. */
    public static RoverSetupSteps later() {
        Router r = new Router() {
            public Outcome reachable() {
                return Outcome.no(LATER);
            }

            public List<String> plan(String apn) {
                return PiCard.routerPlan(apn);
            }

            public Outcome apply(char[] adminPassword, String apn, Consumer<String> log) {
                return Outcome.no(LATER);
            }
        };
        Pi p = new Pi() {
            public String publicKey() {
                return PiCard.publicKey(java.nio.file.Path.of(System.getProperty("user.home"), ".ssh"));
            }

            public Outcome find() {
                return Outcome.no(LATER);
            }

            public Outcome install(String roverName, Consumer<String> log) {
                return Outcome.no(LATER);
            }
        };
        return new RoverSetupSteps(r, p, (what, log) -> Outcome.no(LATER), (step, log) -> Outcome.no(LATER));
    }
}
