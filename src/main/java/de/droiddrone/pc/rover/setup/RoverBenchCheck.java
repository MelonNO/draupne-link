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
        stopNow = false;
        try {
            return switch (step) {
                case CONNECT -> connect();
                case ARM -> arm(say);
                case DRIVE -> drive(say);
                case CUT -> cut(say);
                case STOP_PI -> stopPi(say);
                case DISARM -> disarm();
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
        pad(PadState.rest().press(PadState.MENU, true));
        Thread.sleep(MENU_HOLD_MS);
        pad(PadState.rest());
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
    static final long NEUTRAL_WAIT_MS = 5000;
    /**
     * "Back" means read there without a break for this long - longer than the slowest output report (a Pixhawk that keeps
     * its own once a second). 3 Dec: one reading 16 - 25 us off counted as "moved" AND as "back", so the reading from before
     * the sticks were centred answered both, and the step said "back at neutral" with the throttle still in reverse.
     */
    static final long BACK_STEADY_MS = 1200;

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
        pad(p);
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
        // the outputs come back with the rover's state, as often as the Pixhawk sends them (the Pi asks 5 a second; a
        // Pixhawk that keeps its own once a second is read too): each move is held until it shows, at most MOVE_MAX_MS
        int[] steer = {Integer.MAX_VALUE, 0};
        int right = untilMoved(PadState.rest().with(PadState.LEFT_X, STEER), st, st0, 0, steer);
        int left = right == 0 ? 0 : untilMoved(PadState.rest().with(PadState.LEFT_X, -STEER), st, st0, -right, steer);
        pad(PadState.rest());
        if (left == 0) return safe("STEERING: output " + st + " did not move both ways (" + range(steer) + "): disarmed.");
        if (!steadyBack(st, st0, NEUTRAL_WAIT_MS)) return safe("STEERING did not come back to the centre: disarmed.");
        say.accept("Forward, reverse, a little ...");
        int[] drive = {Integer.MAX_VALUE, 0};
        int fwd = untilMoved(trigger(1, TRIGGER), th, th0, 0, drive);
        pad(PadState.rest());
        if (fwd == 0) return safe("THROTTLE: output " + th + " did not move forward (" + range(drive) + "): disarmed.");
        if (!steadyBack(th, th0, NEUTRAL_WAIT_MS)) return safe(notNeutral(th));
        int rev = untilMoved(trigger(-1, TRIGGER), th, th0, -fwd, drive);
        pad(PadState.rest());
        if (rev == 0) return safe("THROTTLE: output " + th + " did not move in reverse (" + range(drive) + "): disarmed.");
        if (!steadyBack(th, th0, NEUTRAL_WAIT_MS)) return safe(notNeutral(th));
        return RoverSetupSteps.Outcome.ok("Steered both ways (output " + st + " " + range(steer) + "), drove both ways (output " + th + " "
                + range(drive) + "), back at neutral.");
    }

    /** After the cut the rover's own rule stops it (RoverRules.LINK_LOST_MS); HOLD and neutral waited for this long. */
    static final long CUT_STOP_MS = RoverRules.LINK_LOST_MS + 2000;

    /**
     * CUT: a little throttle forward, then this PC sends no stick frames at all (as a link lost); the rover's own rule
     * must put it in HOLD with the throttle at neutral within CUT_STOP_MS. Then frames again, centred: the Pi gives it
     * back to the driver (MANUAL). Refused while DRIVE BACK is on: the rover would drive back by itself.
     */
    private RoverSetupSteps.Outcome cut(Consumer<String> say) throws InterruptedException {
        String no = mayDrive();
        if (no != null) return RoverSetupSteps.Outcome.no(no);
        de.droiddrone.rover.RoverDriveWire.State d = de.droiddrone.rover.RoverDriveWire.State.of(bench.state());
        if (d != null && d.waitS != de.droiddrone.rover.RoverDriveWire.WAIT_NEVER) {
            return RoverSetupSteps.Outcome.no("DRIVE BACK is on for this rover: after the cut it would drive back by itself. "
                    + "Switch it off (ROVER > DRIVING), then CUT.");
        }
        int th = outputs.throttle(), th0 = output(th);
        if (th0 == 0) return RoverSetupSteps.Outcome.no("The rover reports no outputs: nothing driven.");
        say.accept("A little throttle, then this PC's frames stop ...");
        int[] seen = {Integer.MAX_VALUE, 0};
        if (untilMoved(trigger(1, TRIGGER), th, th0, 0, seen) == 0) {
            return safe("THROTTLE: output " + th + " did not move (" + range(seen) + "): disarmed.");
        }
        bench.frames(false); // the cut first: no centred frame may slip out and stop it for the rule
        pad(PadState.rest());
        long cutAt = System.nanoTime();
        boolean stopped = until(() -> bench.mode() == RoverRules.MODE_HOLD && Math.abs(output(th) - th0) <= BACK_US, CUT_STOP_MS);
        long tookMs = (System.nanoTime() - cutAt) / 1_000_000L;
        if (!stopped) {
            return safe("STOP: the rover did not stop " + CUT_STOP_MS / 1000 + " s after this PC's frames stopped ("
                    + RoverRules.modeName(bench.mode()) + ", output " + th + " " + output(th) + " us). Pull its battery if the wheels turn. "
                    + "Its link-loss rule is not working: do not drive it.");
        }
        bench.frames(true); // centred: the Pi gives it back to the driver after 0.5 s of them
        boolean back = until(() -> RoverRules.isStickMode(bench.mode()), MODE_WAIT_MS);
        return RoverSetupSteps.Outcome.ok("Stopped by itself " + String.format(java.util.Locale.ROOT, "%.1f", tookMs / 1000.0)
                + " s after the cut: HOLD, throttle neutral." + (back ? " Frames back: " + RoverRules.modeName(bench.mode()) + "." : ""));
    }

    /** DISARM: always offered; the sticks centred, frames going, DISARM asked until the rover says so. */
    private RoverSetupSteps.Outcome disarm() throws InterruptedException {
        if (!bench.connected()) {
            return RoverSetupSteps.Outcome.no("No link: nothing sent. Left in HOLD without a driver, the rover disarms itself after 30 s.");
        }
        pad(PadState.rest());
        bench.frames(true);
        if (!armed()) return RoverSetupSteps.Outcome.ok("Disarmed.");
        bench.disarm();
        if (until(() -> !armed(), ARMED_WAIT_MS)) return RoverSetupSteps.Outcome.ok("Disarmed.");
        return RoverSetupSteps.Outcome.no("STILL ARMED after " + ARMED_WAIT_MS / 1000 + " s: pull the rover's battery.");
    }

    /** STOP THE PI: the wheels turn slowly this long at most for the pilot to stop the Pi (tests: shorter). */
    static final long STOP_PI_WAIT_MS = 20_000;
    static volatile long stopPiWaitMs = STOP_PI_WAIT_MS;

    /** The pilot's question after the Pi stopped (the PC cannot see the wheels any more). */
    static final String WHEELS_STOPPED = "Did the wheels stop within about a second of the Pi stopping?";

    /**
     * STOP THE PI: this PC cannot stop the Pi's program (that is SSH, the Pi install's) and cannot see the wheels once the
     * Pi is gone - so it is the pilot's: the wheels turn slowly (a little throttle, held), the pilot pulls the Pi's power
     * (or its USB cable to the Pixhawk); the link goes silent; this PC's frames stop, DISARM is asked for the link's
     * return; the pilot says whether the wheels stopped (the Pixhawk's own failsafe: RC_FS_TIMEOUT, FS_ACTION HOLD).
     */
    private RoverSetupSteps.Outcome stopPi(Consumer<String> say) throws InterruptedException {
        String no = mayDrive();
        if (no != null) return RoverSetupSteps.Outcome.no(no);
        int th = outputs.throttle(), th0 = output(th);
        if (th0 == 0) return RoverSetupSteps.Outcome.no("The rover reports no outputs: nothing driven.");
        if (!ask.test("STOP THE PI: the wheels will turn slowly. Then pull the Pi's power (or its USB cable to the Pixhawk) within "
                + stopPiWaitMs / 1000 + " s.\nStart?")) return RoverSetupSteps.Outcome.no("Not started.");
        int[] seen = {Integer.MAX_VALUE, 0};
        if (untilMoved(trigger(1, TRIGGER), th, th0, 0, seen) == 0) {
            return safe("THROTTLE: output " + th + " did not move (" + range(seen) + "): disarmed.");
        }
        say.accept("The wheels turn: pull the Pi's power now.");
        boolean silent = until(() -> !bench.connected(), stopPiWaitMs);
        if (!silent) return safe("Not done: the Pi was not stopped within " + stopPiWaitMs / 1000 + " s. Disarmed.");
        bench.frames(false); // nothing more for a Pi that comes back: its first word is DISARM
        pad(PadState.rest());
        bench.disarm(); // the ARM channel low and SET_DISARM, asked again once the rover answers again
        bench.frames(true);
        say.accept("The link went silent: this PC's sticks centred, DISARM waits for the rover's return.");
        if (!ask.test(WHEELS_STOPPED)) {
            return RoverSetupSteps.Outcome.no("STOP: the wheels did not stop without the Pi. Pull the rover's battery. The Pixhawk's own "
                    + "failsafe (RC_FS_TIMEOUT, FS_ACTION HOLD) is not working: do not drive it.");
        }
        return RoverSetupSteps.Outcome.ok("The wheels stopped with the Pi (your word). Power the Pi again: the rover disarms by itself "
                + "10 s after its start; then CONNECT and DISARM here.");
    }

    /** A move is held this long at most for its output to show it. */
    static final long MOVE_MAX_MS = 2500;

    private String notNeutral(int th) {
        return "STOP: the throttle did not come back to neutral (output " + th + " " + output(th) + " us): disarmed.";
    }

    /** Output n read within BACK_US of at without a break for BACK_STEADY_MS, inside ms: true; else false. */
    private boolean steadyBack(int n, int at, long ms) throws InterruptedException {
        long end = System.nanoTime() + ms * 1_000_000L, since = 0;
        while (System.nanoTime() < end) {
            int us = output(n);
            long now = System.nanoTime();
            if (us > 0 && Math.abs(us - at) <= BACK_US) {
                if (since == 0) since = now;
                if (now - since >= BACK_STEADY_MS * 1_000_000L) return true;
            } else since = 0;
            Thread.sleep(20);
        }
        return false;
    }

    /**
     * Holds the pad until output n reads more than MOVED_US from at - on this side (1 above, -1 below; 0 either) - at
     * most MOVE_MAX_MS; what it read goes into seen {lowest, highest}. @return the side it moved to, 0: it did not
     */
    private int untilMoved(PadState p, int n, int at, int side, int[] seen) throws InterruptedException {
        pad(p);
        long end = System.nanoTime() + MOVE_MAX_MS * 1_000_000L;
        while (System.nanoTime() < end) {
            int us = output(n);
            if (us > 0) {
                seen[0] = Math.min(seen[0], us);
                seen[1] = Math.max(seen[1], us);
                int moved = us - at > MOVED_US ? 1 : at - us > MOVED_US ? -1 : 0;
                if (moved != 0 && (side == 0 || moved == side)) return moved;
            }
            Thread.sleep(20);
        }
        return 0;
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

    /** DISARM pressed during a step, or the page closing: every pad from now on is at rest until the next step starts. */
    private volatile boolean stopNow;

    /** The pad the check holds; at rest whatever is asked once DISARM was pressed or the page is closing. */
    private void pad(PadState p) {
        bench.pad(stopNow || p == null ? PadState.rest() : p);
    }

    /** DISARM pressed while a step runs (the page's): the sticks centred and DISARM now; the step then ends as failed. */
    @Override
    public void abort() {
        stopNow = true;
        pad(PadState.rest());
        bench.frames(true);
        bench.disarm();
    }

    /** The rover says ARMED (a fresh state). */
    private boolean armed() {
        RoverWire.State s = bench.state();
        return s != null && s.has(RoverWire.FLAG_ARMED);
    }

    /** A failed step: the sticks centred, frames going, DISARM asked (and waited for a little); its words. */
    private RoverSetupSteps.Outcome safe(String why) {
        pad(PadState.rest());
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

    /** The page goes (any way, mid-way too): the sticks centred and the rover disarmed before the link is let go. */
    @Override
    public void close() {
        stopNow = true; // a step still running holds nothing but rest from here on
        try {
            if (bench.connected()) {
                pad(PadState.rest());
                bench.frames(true);
                if (armed()) {
                    bench.disarm();
                    until(() -> !armed(), ARMED_WAIT_MS);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException ignored) {
            // let go of the link all the same
        } finally {
            bench.close();
        }
    }
}
