package de.droiddrone.pc.rover.auto;

import de.droiddrone.common.FcCommand;
import de.droiddrone.pc.map.Mercator;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;

import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;

/**
 * The rover driving itself, as the pilot starts it: a plan for the approval box first (where, how far, how fast, the
 * true diff and gear state, or why not), then - only on the box's GO - one command the rover's Pi judges by its own
 * rules, then watched: taken or refused, driving, arrived (then HOLD), or ended by anything else (STOP, the pilot's
 * MANUAL, the link-loss HOLD). STOP always wins and nothing is ever sent again by itself: a command not taken is said,
 * never repeated; after STOP or an end the next start is the pilot's.
 * <p>
 * Thread-safe (the window's thread and its timer call in); never blocks.
 */
public final class RoverAuto {
    /** What a start does. */
    public enum Kind {
        /** Click-to-go: GUIDED to a point. */
        GO_TO("GO HERE", RoverRules.MODE_GUIDED),
        /** HOME: back to where it was armed (ArduRover's RTL). */
        HOME("HOME", RoverRules.MODE_RTL),
        /** HOME to the home point the pilot set on the map (GUIDED there). */
        HOME_POINT("HOME", RoverRules.MODE_GUIDED),
        /** HOME (TRACK): the way it came (ArduRover's SMART_RTL). */
        HOME_TRACK("HOME (TRACK)", RoverRules.MODE_SMART_RTL),
        /** A route on the rover (AUTO from its start). */
        ROUTE("ROUTE", RoverRules.MODE_AUTO);

        public final String word;
        public final int mode;

        Kind(String word, int mode) {
            this.word = word;
            this.mode = mode;
        }
    }

    /**
     * What the approval box shows: the start, its target (NaN when not known), the straight distance (NaN), the speed
     * limit, the rover's true diff and gear state, more lines, and why it may not start (null: it may).
     */
    public record Plan(Kind kind, String rover, double lat, double lon, double distanceM, double speedKmh, String outputs,
                       List<String> lines, String refusal) {
        public boolean mayStart() {
            return refusal == null;
        }
    }

    /** Taken: the rover's mode must say so this long after the command, else NOT TAKEN (never sent again). */
    public static final long TAKE_MS = 4000;
    /** Arrived: this close to the target and this slow - then HOLD. */
    public static final double ARRIVE_M = 2.5, ARRIVE_KMH = 1.0;
    /** A mode other than the job's within this long after it was taken is the job's end (STOP, MANUAL, link loss). */
    static final int RESULT_ACCEPTED = 0;

    private final AutoPort port;
    private final LongSupplier clock;

    /** The start under way; null: none. */
    private Job job;
    /** The last word for the strip, and since when. */
    private String said = "";
    private long saidAt;
    /** The newest ROVER_STATE seen, and when it came (its freshness). */
    private RoverWire.State seen;
    private long seenAt = Long.MIN_VALUE / 2;
    /** The home point the pilot set on the map, {lat, lon}; null: none. */
    private double[] homePoint;
    /** The pilot's last STOP (clock ms), and when the guard last held a late start after it. */
    private long stoppedAt = Long.MIN_VALUE / 2, guardAt = Long.MIN_VALUE / 2;

    private static final class Job {
        final Plan plan;
        final long sentAt;
        boolean taken;
        long takenAt;
        /** Click-to-go's place goes through the rover's tunnel and has its own answer (RoverGuided). */
        boolean viaTunnel, answered;
        long answeredAt;

        Job(Plan plan, long sentAt) {
            this.plan = plan;
            this.sentAt = sentAt;
        }
    }

    public RoverAuto(AutoPort port, LongSupplier clock) {
        this.port = port;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ facts

    /** What the rover says now (its ROVER_STATE's freshness kept here). */
    public synchronized AutoCheck.Facts facts() {
        long now = clock.getAsLong();
        RoverWire.State s = port.state();
        if (s != null && s != seen) {
            seen = s;
            seenAt = now;
        }
        boolean fresh = s != null && now - seenAt <= AutoCheck.STATE_FRESH_MS;
        return new AutoCheck.Facts(port.pilotOfRover(), s, fresh, port.fix(), port.armed(), port.mode());
    }

    // ------------------------------------------------------------------ plans for the approval box

    /** Click-to-go: GUIDED straight to (lat, lon) at the self-driving limit, HOLD on arrival. */
    public Plan planGoTo(double lat, double lon) {
        return plan(Kind.GO_TO, lat, lon, List.of("Straight there in GUIDED, then HOLD."));
    }

    /** HOME to where it was armed (RTL). */
    public Plan planHome() {
        double[] h = port.home();
        return plan(Kind.HOME, h == null ? Double.NaN : h[0], h == null ? Double.NaN : h[1],
                List.of(h == null ? "Back to where it was armed (not known here)." : "Back to where it was armed."));
    }

    /** HOME to the home point set on the map; null: none set. */
    public Plan planHomePoint() {
        double[] p = homePoint();
        if (p == null) return null;
        return plan(Kind.HOME_POINT, p[0], p[1], List.of("Straight to your home point, then HOLD."));
    }

    /** HOME (TRACK): back the way it came (SMART_RTL). */
    public Plan planHomeTrack() {
        double[] h = port.home();
        return plan(Kind.HOME_TRACK, h == null ? Double.NaN : h[0], h == null ? Double.NaN : h[1],
                List.of("Back along its own track to where it was armed."));
    }

    Plan plan(Kind kind, double lat, double lon, List<String> more) {
        AutoCheck.Facts f = facts();
        AutoPort.Fix x = f.fix();
        double d = x == null || !x.ok() || Double.isNaN(lat) ? Double.NaN : Mercator.distanceM(x.lat(), x.lon(), lat, lon);
        String why = AutoCheck.refusal(f, true);
        if (why == null && (kind == Kind.GO_TO || kind == Kind.HOME_POINT) && d < AutoCheck.ALREADY_THERE_M) why = "Already there";
        List<String> lines = new ArrayList<>(more);
        return new Plan(kind, port.name(), lat, lon, d, AutoCheck.autoLimitKmh(f.state()), AutoCheck.outputs(f.state()), lines, why);
    }

    // ------------------------------------------------------------------ the pilot's acts

    /**
     * The approval box's GO: judged again now (the box may have stood open), then the one command. Null: sent (watch
     * {@link #status}); else why not, in plain words. The only way anything here starts the rover.
     */
    public String start(Plan p) {
        if (p == null) return "Nothing to start";
        if (p.kind() == Kind.ROUTE) return "A route starts from its own box";
        String name = port.name();
        if (name == null || !name.equalsIgnoreCase(p.rover())) return "Not the rover this was planned for";
        Plan now = p.kind() == Kind.HOME ? planHome() : p.kind() == Kind.HOME_TRACK ? planHomeTrack()
                : plan(p.kind(), p.lat(), p.lon(), p.lines());
        if (now.refusal() != null) return now.refusal();
        if (p.kind() == Kind.GO_TO || p.kind() == Kind.HOME_POINT) return sendPlace(now);
        return send(now, FcCommand.mode(p.kind().mode));
    }

    /** Click-to-go's place through the rover's tunnel: the job stands from now; the tunnel's answer comes later. */
    private String sendPlace(Plan p) {
        Job j;
        synchronized (this) {
            j = new Job(p, clock.getAsLong());
            j.viaTunnel = true;
            job = j;
            say(p.kind().word + ": ASKED");
        }
        port.log(p.kind().word + " asked of " + p.rover() + (Double.isNaN(p.distanceM()) ? "" : ", " + AutoCheck.distance(p.distanceM())) + ".");
        port.goTo(p.lat(), p.lon(), p.speedKmh() / 3.6, () -> current(j), why -> answered(j, why));
        return null;
    }

    /** The job is still the one under way (no STOP, no other start since): its place may still go. */
    private synchronized boolean current(Job j) {
        return job == j;
    }

    /** The tunnel's answer to click-to-go's place (any thread). */
    private void answered(Job j, String why) {
        String said;
        synchronized (this) {
            if (job != j) return; // stopped or replaced meanwhile: nothing to say
            j.answered = true;
            j.answeredAt = clock.getAsLong();
            if (why == null) return; // ArduRover took it: GUIDED shows soon
            job = null;
            String own = AutoCheck.refusal(facts(), true);
            said = own != null ? own : why;
            say("REFUSED: " + said);
        }
        port.log(j.plan.kind().word + " refused by " + j.plan.rover() + ": " + said + ".");
    }

    /** A route on the rover, started (AUTO): from its box only. Null: sent; else why not. */
    public String startRoute(Plan p) {
        if (p == null || p.kind() != Kind.ROUTE) return "Nothing to start";
        String name = port.name();
        if (name == null || !name.equalsIgnoreCase(p.rover())) return "Not the rover this was planned for";
        String why = AutoCheck.refusal(facts(), true);
        if (why != null) return why;
        return send(p, FcCommand.simple(FcCommand.MISSION_START));
    }

    /** CONTINUE a paused route (AUTO on from where it was): the pilot's click only. Null: sent; else why not. */
    public String continueRoute(Plan p) {
        if (p == null || p.kind() != Kind.ROUTE) return "No route to go on with";
        String why = AutoCheck.refusal(facts(), true);
        if (why != null) return why;
        return send(p, FcCommand.simple(FcCommand.CONTINUE));
    }

    private synchronized String send(Plan p, byte[] command) {
        if (!port.send(command)) {
            say("NOT SENT: no link");
            return "Not sent: no link to the rover";
        }
        job = new Job(p, clock.getAsLong());
        if (p.kind() == Kind.ROUTE) paused = null;
        say(p.kind().word + ": ASKED");
        port.log(p.kind().word + " asked of " + p.rover() + (Double.isNaN(p.distanceM()) ? "" : ", " + AutoCheck.distance(p.distanceM())) + ".");
        return null;
    }

    /** STOP: HOLD now, the job forgotten, nothing goes on by itself. Always does something. */
    public void stop(String who) {
        Job was;
        synchronized (this) {
            was = job;
            job = null; // first: a place still on its way through the tunnel is not sent (RoverGuided asks)
            stoppedAt = clock.getAsLong();
        }
        boolean sent = port.stop();
        synchronized (this) {
            if (was != null && was.plan.kind() == Kind.ROUTE) paused = was.plan; // CONTINUE offered - pressed, never by itself
            say(sent ? "STOPPED" : "STOP NOT SENT");
        }
        port.log("STOP (" + who + ")" + (was == null ? "" : ": " + was.plan.kind().word + " ended") + (sent ? "." : " - not sent: no link."));
    }

    /** PAUSE a route: HOLD where it is; CONTINUE goes on with it, only when pressed. */
    public void pause(String who) {
        synchronized (this) {
            Job j = job;
            job = null;
            stoppedAt = clock.getAsLong();
            if (j != null && j.plan.kind() == Kind.ROUTE) paused = j.plan;
        }
        boolean sent = port.stop(); // PAUSE is HOLD: AUTO again goes on from the point it was driving to
        synchronized (this) {
            say(sent ? "PAUSED" : "PAUSE NOT SENT");
        }
        port.log("PAUSE (" + who + ").");
    }

    /**
     * The pilot's STOP or GO from anywhere else (the rover's STOP button, the pad, the mode bar): the start under way is
     * over, a place still on its way through the tunnel is not sent, and for STOP_GUARD_MS a self-driving mode the rover
     * shows is held again. Any thread; quick.
     */
    public void pilotActed(String what) {
        synchronized (this) {
            Job j = job;
            job = null;
            stoppedAt = clock.getAsLong();
            if (j == null) return;
            if (j.plan.kind() == Kind.ROUTE) paused = j.plan;
            say("STOP".equals(what) ? "STOPPED" : "ENDED: " + what);
        }
        port.log(what + " by the pilot: self-driving ended.");
    }

    /** The route paused (CONTINUE takes it on); null: none. */
    private Plan paused;

    public synchronized Plan paused() {
        return paused;
    }

    // ------------------------------------------------------------------ watching

    /** After STOP this long, a self-driving mode the rover shows is held again (a start that arrived late). */
    public static final long STOP_GUARD_MS = 4000;
    /** Click-to-go: the tunnel's answer waited for this long at most. */
    static final long ANSWER_WAIT_MS = 8000;

    /** Called a few times a second: taken, refused, arrived (then HOLD), or ended; after STOP, the guard. */
    public void tick() {
        long now = clock.getAsLong();
        AutoCheck.Facts f = facts();
        boolean hold = false;
        synchronized (this) {
            Job j = job;
            if (j == null) {
                if (now - stoppedAt < STOP_GUARD_MS && RoverRules.isSelfDriving(f.mode()) && now - guardAt >= 500) {
                    guardAt = now;
                    hold = true; // STOP always wins: a start that overtook it is held again
                }
            }
        }
        if (hold) {
            port.stop();
            port.log("STOP held again: the rover showed " + AutoCheck.modeWord(f.mode()) + " after it.");
            return;
        }
        synchronized (this) {
            Job j = job;
            if (j == null) return;
            int mode = f.mode();
            Kind k = j.plan.kind();
            String name = port.name();
            if (!f.pilotOfRover() || name == null || !name.equalsIgnoreCase(j.plan.rover())) {
                job = null;
                say("ENDED: link changed");
                return;
            }
            if (!j.taken && j.viaTunnel && mode != k.mode) {
                boolean late = j.answered ? now - j.answeredAt > TAKE_MS : now - j.sentAt > ANSWER_WAIT_MS;
                if (!late) return;
                job = null;
                say("NOT TAKEN: still " + AutoCheck.modeWord(mode));
                port.log(k.word + " not taken by " + j.plan.rover() + (j.answered ? " (mode " + AutoCheck.modeWord(mode) + ")" : ": no answer") + ".");
                return;
            }
            if (!j.taken) {
                AutoPort.Ack ack = port.lastAck();
                if (mode == k.mode) {
                    j.taken = true;
                    j.takenAt = now;
                    say(k.word + ": DRIVING");
                } else if (ack != null && ack.at() >= j.sentAt && ack.result() != RESULT_ACCEPTED && answers(k, ack.command())) {
                    job = null;
                    String why = AutoCheck.refusal(f, true);
                    say("REFUSED: " + (why != null ? why : "the rover's rules"));
                    port.log(k.word + " refused by " + j.plan.rover() + ": " + (why != null ? why : "its rules (see the rover's log)") + ".");
                    return;
                } else if (now - j.sentAt > TAKE_MS) {
                    job = null;
                    say("NOT TAKEN: still " + AutoCheck.modeWord(mode));
                    port.log(k.word + " not taken by " + j.plan.rover() + " in " + TAKE_MS / 1000 + " s (mode " + AutoCheck.modeWord(mode) + ").");
                    return;
                } else {
                    return;
                }
            }
            if (mode != k.mode) { // the pilot's STOP or MANUAL, the link-loss HOLD, a failsafe: over, nothing resumes
                job = null;
                say(near(f, j.plan) ? "ARRIVED" : "ENDED: now " + AutoCheck.modeWord(mode));
                return;
            }
            if (k != Kind.ROUTE && near(f, j.plan)) {
                job = null;
                hold = true;
                say("ARRIVED");
            } else {
                double left = left(f, j.plan);
                say(k.word + (Double.isNaN(left) ? ": DRIVING" : ": " + AutoCheck.distance(left) + " TO GO"));
            }
        }
        if (hold) {
            port.send(FcCommand.mode(RoverRules.MODE_HOLD));
            port.log("Arrived: HOLD.");
        }
    }

    /** The ack is for this start's command: a guided place (DO_REPOSITION) or a mode / mission start. */
    private static boolean answers(Kind k, int mavCommand) {
        return switch (k) {
            case GO_TO, HOME_POINT -> mavCommand == 192 || mavCommand == 176;
            case ROUTE -> mavCommand == 300 || mavCommand == 176;
            default -> mavCommand == 176;
        };
    }

    private static double left(AutoCheck.Facts f, Plan p) {
        AutoPort.Fix x = f.fix();
        if (x == null || Double.isNaN(p.lat())) return Double.NaN;
        return Mercator.distanceM(x.lat(), x.lon(), p.lat(), p.lon());
    }

    private static boolean near(AutoCheck.Facts f, Plan p) {
        AutoPort.Fix x = f.fix();
        double left = left(f, p);
        return !Double.isNaN(left) && left <= ARRIVE_M && x != null && x.speedKmh() <= ARRIVE_KMH;
    }

    // ------------------------------------------------------------------ for the strip and the map

    private void say(String s) {
        said = s;
        saidAt = clock.getAsLong();
    }

    /** The strip's word now ("" nothing). */
    public synchronized String status() {
        return said;
    }

    /** When the word was said (clock ms). */
    public synchronized long statusAt() {
        return saidAt;
    }

    /** A start is under way (asked or driving). */
    public synchronized boolean busy() {
        return job != null;
    }

    /** Where the start under way goes {lat, lon}; null: none, or not known. */
    public synchronized double[] target() {
        Job j = job;
        if (j == null || Double.isNaN(j.plan.lat())) return null;
        return new double[]{j.plan.lat(), j.plan.lon()};
    }

    /** The start under way; null: none. */
    public synchronized Kind running() {
        return job == null ? null : job.plan.kind();
    }

    /** The home point the pilot set on the map, for HOME. */
    public synchronized void setHomePoint(double lat, double lon) {
        homePoint = Math.abs(lat) <= 90 && Math.abs(lon) <= 180 ? new double[]{lat, lon} : null;
    }

    public synchronized void clearHomePoint() {
        homePoint = null;
    }

    public synchronized double[] homePoint() {
        return homePoint == null ? null : homePoint.clone();
    }
}
