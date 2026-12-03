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
 * true diffs, or why not), then - only on the box's GO - one command the rover's Pi judges by its own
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
     * limit, the rover's true diffs, more lines, and why it may not start (null: it may).
     */
    public record Plan(Kind kind, String rover, double lat, double lon, double distanceM, double speedKmh, String outputs,
                       List<String> lines, String refusal, boolean arms) {
        public boolean mayStart() {
            return refusal == null;
        }

        /** The same at this speed (round 5: HOME's own speed, never above the self-driving limit). */
        public Plan withSpeed(double kmh) {
            return new Plan(kind, rover, lat, lon, distanceM, kmh, outputs, lines, refusal, arms);
        }
    }

    /**
     * Round 4 (the pilot: no STOP / GO for the driver): a self-driving action cancelled - by a tap of View, Space, the map's
     * STOP - is HOLD, and the Pi then hands the rover back to the driver's stick mode by itself. The word for it.
     */
    public static final String CANCELLED = "CANCELLED";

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
        long sentAt;
        boolean taken;
        long takenAt;
        /** Click-to-go's place goes through the rover's tunnel and has its own answer (RoverGuided). */
        boolean viaTunnel, answered;
        /** Round 11 (G1): the rover asked to arm first (no place yet), since when; it armed for this job. */
        boolean arming, armedHere;
        long armAskedAt;
        long answeredAt;
        /** A route: uploaded first (then START), the pilot's "continue without link" tick, and when it went to the rover. */
        boolean viaUpload, uploaded, keepGoing, keepSent;
        /** Where it ends: the place, or a route's last point (NaN: not known). */
        double endLat, endLon;
        /** A route: seen away from its last point since it ran (a loop ends where it starts). */
        boolean leftEnd;
        /** A route's points (the map draws them); null: not a route started here. */
        List<RoverRoute.Point> points;

        Job(Plan plan, long sentAt) {
            this.plan = plan;
            this.sentAt = sentAt;
            endLat = plan.lat();
            endLon = plan.lon();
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
        // round 11 (G1, "GO arms and drives"): GO HERE on a rover both words say is disarmed arms it first
        boolean arms = kind == Kind.GO_TO && AutoCheck.disarmedByBoth(f);
        String why = arms ? armWhy(f) : AutoCheck.refusal(f, true);
        if (why == null && (kind == Kind.GO_TO || kind == Kind.HOME_POINT) && d < AutoCheck.ALREADY_THERE_M) why = "Already there";
        List<String> lines = new ArrayList<>();
        if (arms) lines.add("Not armed: " + AutoCheck.ARMS_AND_DRIVES + " (sticks at rest).");
        lines.addAll(more);
        return new Plan(kind, port.name(), lat, lon, d, AutoCheck.autoLimitKmh(f.state()), AutoCheck.outputs(f.state()), lines, why, arms);
    }

    /** Round 11 (G1): why a GO HERE that arms the rover may not start now, in the pilot's words; null: it may. */
    private String armWhy(AutoCheck.Facts f) {
        String why = AutoCheck.armRefusal(f);
        if (why != null) return why;
        if (port.armOnItsWay()) return "ARM on its way: wait";
        String sticks = port.sticksWhy();
        return sticks == null ? null : "Sticks not at rest: " + sticks;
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
        if (now.arms() && !p.arms()) return "Not armed now: look again"; // round 11: the box said it only drives
        if (p.speedKmh() > 0 && p.speedKmh() < now.speedKmh()) now = now.withSpeed(p.speedKmh()); // round 5: a slower one asked
        if (now.arms()) return armThenPlace(now);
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

    /**
     * Round 11 (G1): GO HERE on a disarmed rover - the job stands from now, ARMING: the rover's Pi asked to arm it (once, the
     * approval's own request); the place goes only once the rover says ARMED (tick), as {@link #sendPlace} sends it.
     */
    private String armThenPlace(Plan p) {
        Job j;
        synchronized (this) {
            j = new Job(p, clock.getAsLong());
            j.viaTunnel = true;
            j.arming = true;
            j.armAskedAt = j.sentAt;
            job = j;
            say(p.kind().word + ": ARMING");
        }
        port.log(p.kind().word + " asked of " + p.rover() + (Double.isNaN(p.distanceM()) ? "" : ", " + AutoCheck.distance(p.distanceM()))
                + ": not armed - it arms first.");
        if (!port.armToDrive()) {
            synchronized (this) {
                if (job == j) job = null;
                say("NOT SENT: no link");
            }
            return "Not sent: no link to the rover";
        }
        return null;
    }

    /** Round 11 (G1): the Pi armed it, or why not in words (null: still arming). Under this. */
    private String armingOver(Job j, AutoCheck.Facts f, long now) {
        AutoPort.SetAnswer a = port.setAnswer(RoverWire.SET_ARM_TO_DRIVE);
        if (a != null && a.at() >= j.armAskedAt && a.result() != RoverWire.RESULT_DONE) return armWords(a.result(), f, j.armAskedAt);
        return now - j.armAskedAt > ARM_WAIT_MS ? "no answer" : null;
    }

    /** The Pi's answer to the arming in the pilot's words. */
    private String armWords(int result, AutoCheck.Facts f, long since) {
        return switch (result) {
            case RoverWire.RESULT_BAD_VALUE -> "too old - GO again";
            case RoverWire.RESULT_DID_NOT_MOVE -> {
                String r = port.armReason(since);
                yield "The Pixhawk said no" + (r == null || r.isBlank() ? "" : ": " + r);
            }
            case RoverWire.RESULT_REFUSED_MODE -> {
                String own = armWhy(f);
                yield own != null ? own : "the rover's rules (see its log)";
            }
            case RoverWire.RESULT_NO_FC -> "no Pixhawk";
            case RoverWire.RESULT_UNKNOWN_ITEM -> "not on this rover - update its Pi";
            case de.droiddrone.pc.rover.RoverSets.RESULT_NO_ANSWER -> "no answer";
            default -> de.droiddrone.pc.rover.RoverSets.text(result);
        };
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
            stoppedAt = clock.getAsLong(); // SITL: a FAILED place may leave it in GUIDED all the same - held (the guard)
            String own = AutoCheck.refusal(facts(), true);
            said = own != null ? own : why;
            say("REFUSED: " + said);
        }
        port.log(j.plan.kind().word + " refused by " + j.plan.rover() + ": " + said + ".");
    }

    /**
     * A route's plan for its box: its first point, its length along the points (from the rover when its place is
     * known), its speed capped at the rover's self-driving limit, forwards or backwards, the diffs, or why not.
     */
    public Plan planRoute(RoverRoute r) {
        AutoCheck.Facts f = facts();
        double limit = AutoCheck.autoLimitKmh(f.state());
        AutoPort.Fix x = f.fix();
        boolean placed = x != null && x.ok();
        RoverRoute.Point first = r == null || r.size() == 0 ? null : r.points().get(0);
        double len = r == null ? Double.NaN : r.lengthM(placed ? x.lat() : Double.NaN, placed ? x.lon() : Double.NaN);
        String why = r == null ? "No route" : r.problem();
        if (why == null) why = AutoCheck.refusal(f, true);
        List<String> lines = new ArrayList<>();
        if (r != null) {
            lines.add(r.size() + (r.size() == 1 ? " point, " : " points, ") + (r.backwards() ? "BACKWARDS (in reverse)" : "FORWARDS") + ".");
            if (r.speedKmh() > limit + 1e-9) lines.add("Speed held to the self-driving limit.");
            lines.add("Holds at the last point.");
        }
        double speed = r == null ? limit : RoverRoute.capped(r.speedKmh(), limit);
        return new Plan(Kind.ROUTE, port.name(), first == null ? Double.NaN : first.lat(), first == null ? Double.NaN : first.lon(),
                len, speed, AutoCheck.outputs(f.state()), lines, why, false);
    }

    /**
     * The route box's START: judged again now, the route sent to the rover (its Pi uploads and reads it back - nothing
     * moves), then - if nothing stopped it meanwhile - START (AUTO from its first point). The "continue without link"
     * tick goes to the rover only once it shows AUTO. Null: on its way; else why not.
     */
    public String startRoute(Plan p, RoverRoute r, boolean continueWithoutLink) {
        if (p == null || p.kind() != Kind.ROUTE || r == null) return "Nothing to start";
        String name = port.name();
        if (name == null || !name.equalsIgnoreCase(p.rover())) return "Not the rover this was planned for";
        Plan now = planRoute(r);
        if (now.refusal() != null) return now.refusal();
        AutoCheck.Facts f = facts();
        AutoPort.Fix x = f.fix();
        List<de.droiddrone.common.MissionItem> items = r.withSpeed(now.speedKmh()).mission(x == null ? Double.NaN : x.lat(),
                x == null ? Double.NaN : x.lon(), AutoCheck.autoLimitKmh(f.state()));
        Job j;
        synchronized (this) {
            j = new Job(now, clock.getAsLong());
            j.viaUpload = true;
            j.keepGoing = continueWithoutLink;
            j.points = r.points();
            RoverRoute.Point last = r.points().get(r.size() - 1);
            j.endLat = last.lat();
            j.endLon = last.lon();
            job = j;
            paused = null;
            say("ROUTE: SENDING");
        }
        port.log("ROUTE to " + now.rover() + ": " + r.size() + " points, " + AutoCheck.kmh(now.speedKmh())
                + (r.backwards() ? ", backwards" : "") + (continueWithoutLink ? ", goes on without the link" : "") + " - sending.");
        port.upload(items, why -> uploaded(j, why));
        return null;
    }

    /** HOME's speed limit answered (its own thread): not taken - HOLD, never driven at ArduRover's own speed. */
    private void speedAnswered(Job j, String why) {
        if (why == null) return;
        synchronized (this) {
            if (job != j) return; // over meanwhile (STOP, arrived, ended)
            job = null;
            stoppedAt = clock.getAsLong();
            say("HELD: " + why);
        }
        port.stop();
        port.log(j.plan.kind().word + " held: " + why + ".");
    }

    /** The route's upload ended (its own thread): on the rover - START, unless stopped meanwhile; else why not. */
    private void uploaded(Job j, String why) {
        boolean sent;
        synchronized (this) {
            if (job != j) return; // STOP (or another start) while it went up: nothing starts
            if (why != null) {
                job = null;
                say("NOT ON THE ROVER: " + why);
                port.log("ROUTE not on " + j.plan.rover() + ": " + why + ".");
                return;
            }
            j.uploaded = true;
            j.sentAt = clock.getAsLong();
            sent = port.send(FcCommand.simple(FcCommand.MISSION_START)); // under the lock: a STOP comes before or after it
            if (!sent) {
                job = null;
                say("NOT SENT: no link");
            } else {
                say("ROUTE: ASKED");
            }
        }
        port.log(sent ? "ROUTE on " + j.plan.rover() + ", read back: START." : "ROUTE on the rover, START not sent: no link.");
    }

    /** CONTINUE a paused route (AUTO on from where it was): the pilot's click only. Null: sent; else why not. */
    public String continueRoute(Plan p) {
        if (p == null || p.kind() != Kind.ROUTE) return "No route to go on with";
        String why = AutoCheck.refusal(facts(), true);
        if (why != null) return why;
        synchronized (this) {
            if (paused != p) return "No route to go on with";
            if (!port.send(FcCommand.simple(FcCommand.CONTINUE))) {
                say("NOT SENT: no link");
                return "Not sent: no link to the rover";
            }
            Job j = new Job(p, clock.getAsLong());
            j.keepGoing = pausedKeep;
            j.endLat = pausedEnd[0];
            j.endLon = pausedEnd[1];
            job = j;
            paused = null;
            say("ROUTE: ASKED");
        }
        port.log("CONTINUE asked of " + p.rover() + ".");
        return null;
    }

    private synchronized String send(Plan p, byte[] command) {
        if (!port.send(command)) {
            say("NOT SENT: no link");
            return "Not sent: no link to the rover";
        }
        job = new Job(p, clock.getAsLong());
        say(p.kind().word + ": ASKED");
        port.log(p.kind().word + " asked of " + p.rover() + (Double.isNaN(p.distanceM()) ? "" : ", " + AutoCheck.distance(p.distanceM())) + ".");
        return null;
    }

    /** A route ended by STOP, PAUSE or the pilot: kept for CONTINUE (pressed, never by itself). */
    private void keepPaused(Job j) {
        if (j == null || j.plan.kind() != Kind.ROUTE) return;
        if (j.viaUpload && !j.uploaded) return; // never started: nothing to go on with
        paused = j.plan;
        pausedKeep = j.keepGoing;
        pausedEnd = new double[]{j.endLat, j.endLon};
    }

    private boolean pausedKeep;
    private double[] pausedEnd = {Double.NaN, Double.NaN};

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
            keepPaused(was); // CONTINUE offered - pressed, never by itself
            say(sent ? CANCELLED : "CANCEL NOT SENT");
        }
        port.log("STOP (" + who + ")" + (was == null ? "" : ": " + was.plan.kind().word + " ended") + (sent ? "." : " - not sent: no link."));
    }

    /** PAUSE a route: HOLD where it is; CONTINUE goes on with it, only when pressed. */
    public void pause(String who) {
        synchronized (this) {
            Job j = job;
            job = null;
            stoppedAt = clock.getAsLong();
            keepPaused(j);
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
            keepPaused(j);
            say("STOP".equals(what) ? CANCELLED : "ENDED: " + what);
        }
        port.log(what + " by the pilot: self-driving ended.");
    }

    /** The route paused (CONTINUE takes it on); null: none. */
    private Plan paused;

    public synchronized Plan paused() {
        return paused;
    }

    /** The points of the route under way (started here); null: none. */
    public synchronized List<RoverRoute.Point> runningRoute() {
        return job == null ? null : job.points;
    }

    // ------------------------------------------------------------------ watching

    /**
     * After STOP, or a start refused or not taken, this long: a self-driving mode the rover shows is held (a start that
     * arrived late, or one ArduRover refused but entered GUIDED for all the same - seen in SITL).
     */
    public static final long STOP_GUARD_MS = 4000;
    /** Click-to-go: the tunnel's answer waited for this long at most. */
    static final long ANSWER_WAIT_MS = 8000;
    /** Round 11 (G1): GO HERE's arming waited for this long at most (the Pi answers within 2 s of the Pixhawk's word). */
    public static final long ARM_WAIT_MS = 5000;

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
            port.log("HOLD: the rover showed " + AutoCheck.modeWord(f.mode()) + " after a STOP or a start not taken.");
            return;
        }
        Job placeFor = null;
        synchronized (this) { // round 11 (G1): arming first - the place only once the rover says ARMED
            Job j = job;
            if (j != null && j.arming) {
                String name = port.name();
                RoverWire.State s = f.state();
                if (!f.pilotOfRover() || name == null || !name.equalsIgnoreCase(j.plan.rover())) {
                    job = null;
                    say("ENDED: link changed");
                    return;
                }
                String sticks = f.stateFresh() && f.armed() && s != null && s.has(RoverWire.FLAG_ARMED) ? port.sticksWhy() : null;
                if (sticks != null) { // any trigger press ends it - also while it arms: the place never goes
                    job = null;
                    stoppedAt = now;
                    say("CANCELLED: " + sticks);
                    port.log(j.plan.kind().word + " cancelled: " + sticks + " while " + j.plan.rover() + " armed.");
                    return;
                }
                if (f.stateFresh() && f.armed() && s != null && s.has(RoverWire.FLAG_ARMED)) {
                    j.arming = false;
                    j.armedHere = true;
                    j.sentAt = now; // the place's own clock from here
                    say(j.plan.kind().word + ": ASKED");
                    placeFor = j;
                } else {
                    String no = armingOver(j, f, now);
                    if (no == null) return;
                    job = null;
                    stoppedAt = now;
                    say("NOT ARMED: " + no);
                    port.log(j.plan.kind().word + ": " + j.plan.rover() + " not armed - " + no + ".");
                    return;
                }
            }
        }
        if (placeFor != null) {
            Job j = placeFor;
            port.log(j.plan.kind().word + ": " + j.plan.rover() + " armed - the place goes.");
            port.goTo(j.plan.lat(), j.plan.lon(), j.plan.speedKmh() / 3.6, () -> current(j), why -> answered(j, why));
            return;
        }
        Job limitFor = null;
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
            RoverWire.State st = f.state();
            if (j.armedHere && f.stateFresh() && st != null && !st.has(RoverWire.FLAG_ARMED)) { // round 11: a DISARM wins
                job = null;
                stoppedAt = now;
                say("ENDED: DISARMED");
                port.log(k.word + " ended: " + j.plan.rover() + " disarmed.");
                return;
            }
            if (j.viaUpload && !j.uploaded) return; // the route still going up (its sender gives up by itself)
            if (!j.taken && j.viaTunnel && mode != k.mode) {
                boolean late = j.answered ? now - j.answeredAt > TAKE_MS : now - j.sentAt > ANSWER_WAIT_MS;
                if (!late) return;
                job = null;
                stoppedAt = now; // not taken: if it arrives late after all, it is held (the guard)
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
                    if (k == Kind.HOME || k == Kind.HOME_TRACK) limitFor = j; // RTL drives at ArduRover's WP_SPEED: the limit now
                    if (j.keepGoing && !j.keepSent) { // only now, the route running: never kept for another
                        j.keepSent = true;
                        port.set(de.droiddrone.rover.RoverDriveWire.SET_CONTINUE_WITHOUT_LINK, 1);
                        port.log("ROUTE goes on without the link (" + j.plan.rover() + ").");
                    }
                } else if (ack != null && ack.at() >= j.sentAt && ack.result() != RESULT_ACCEPTED && answers(k, ack.command())) {
                    job = null;
                    stoppedAt = now; // refused: a self-driving mode showing after it is held (the guard)
                    String why = AutoCheck.refusal(f, true);
                    say("REFUSED: " + (why != null ? why : "the rover's rules"));
                    port.log(k.word + " refused by " + j.plan.rover() + ": " + (why != null ? why : "its rules (see the rover's log)") + ".");
                    return;
                } else if (now - j.sentAt > TAKE_MS) {
                    job = null;
                    stoppedAt = now; // not taken: if it arrives late after all, it is held (the guard)
                    say("NOT TAKEN: still " + AutoCheck.modeWord(mode));
                    port.log(k.word + " not taken by " + j.plan.rover() + " in " + TAKE_MS / 1000 + " s (mode " + AutoCheck.modeWord(mode) + ").");
                    return;
                } else {
                    return;
                }
            }
            if (mode < 0) { // no fresh word of its mode: nothing judged, nothing sent
                say(k.word + ": NO WORD");
                return;
            }
            if (mode != k.mode) { // the pilot's STOP or MANUAL, the link-loss HOLD, a failsafe: over, nothing resumes
                job = null;
                boolean there = near(f, j.endLat, j.endLon);
                if (!there) keepPaused(j);
                say(there ? "ARRIVED" : "ENDED: now " + AutoCheck.modeWord(mode));
                return;
            }
            if (k == Kind.ROUTE && !j.leftEnd) j.leftEnd = away(f, j.endLat, j.endLon);
            if (near(f, j.endLat, j.endLon) && (k != Kind.ROUTE || j.leftEnd)) {
                job = null;
                hold = true;
                say("ARRIVED");
            } else {
                double left = k == Kind.ROUTE ? Double.NaN : left(f, j.plan);
                say(k.word + (Double.isNaN(left) ? ": DRIVING" : ": " + AutoCheck.distance(left) + " TO GO"));
            }
        }
        if (limitFor != null) {
            Job jj = limitFor;
            port.limitSpeed(jj.plan.speedKmh() / 3.6, why -> speedAnswered(jj, why)); // outside the lock: it may answer at once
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

    private static boolean near(AutoCheck.Facts f, double lat, double lon) {
        AutoPort.Fix x = f.fix();
        if (x == null || Double.isNaN(lat)) return false;
        double left = Mercator.distanceM(x.lat(), x.lon(), lat, lon);
        return left <= ARRIVE_M && x.speedKmh() <= ARRIVE_KMH;
    }

    /** A route's end counts once the rover was this far from it since the route ran (a loop starts at its end). */
    static final double LEFT_END_M = 10;

    private static boolean away(AutoCheck.Facts f, double lat, double lon) {
        AutoPort.Fix x = f.fix();
        return x != null && x.ok() && !Double.isNaN(lat) && Mercator.distanceM(x.lat(), x.lon(), lat, lon) > LEFT_END_M;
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
