package de.droiddrone.pc.rover.auto;

import de.droiddrone.common.FcCommand;
import de.droiddrone.common.MissionItem;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.RcSession;
import de.droiddrone.pc.route.RouteSender;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The self-driving controls' port over the app's own link (ControlLink): the link this PC flies now, the rover's name,
 * and the pad's driving (its STOP and its ROVER_SET queue - one queue for the whole rover). Each call reads the link
 * anew, so a reconnect is followed.
 */
public final class LinkAutoPort implements AutoPort {
    /** Telemetry older than this is not known. */
    static final long FRESH_MS = 3000;

    private final Supplier<ControlLink> link;
    private final Supplier<String> name;
    private final Supplier<RoverDriving> driving;
    private final Consumer<String> log;

    public LinkAutoPort(Supplier<ControlLink> link, Supplier<String> name, Supplier<RoverDriving> driving, Consumer<String> log) {
        this.link = link;
        this.name = name;
        this.driving = driving;
        this.log = log;
    }

    @Override
    public boolean pilotOfRover() {
        ControlLink l = link.get();
        return l != null && l.isGroundVehicle() && !l.isSpectator() && !l.isWatchOnly() && l.getState() == ControlLink.State.READY;
    }

    @Override
    public String name() {
        return pilotOfRover() ? name.get() : null;
    }

    @Override
    public RoverWire.State state() {
        ControlLink l = link.get();
        return l == null ? null : l.getRoverState();
    }

    @Override
    public Fix fix() {
        ControlLink l = link.get();
        FcTelemetry.Gps g = l == null ? null : l.getTelemetry().getGps();
        if (g == null) return null;
        long now = MonoClock.ms();
        boolean ok = g.fix() >= 2 && g.positionOk() && !g.heldBack() && now - g.receivedAt() <= FRESH_MS
                && Math.abs(g.latDeg()) <= 90 && Math.abs(g.lonDeg()) <= 180 && !(g.latDeg() == 0 && g.lonDeg() == 0);
        return new Fix(g.latDeg(), g.lonDeg(), ok, g.speedKmh(), g.courseDeg(), g.receivedAt());
    }

    @Override
    public int mode() {
        ControlLink l = link.get();
        if (l == null) return -1;
        FcTelemetry t = l.getTelemetry();
        FcTelemetry.Status st = t.getStatus();
        if (st == null || MonoClock.ms() - st.receivedAt() > FRESH_MS) return -1;
        return t.getArduMode();
    }

    @Override
    public boolean armed() {
        ControlLink l = link.get();
        return l != null && l.getTelemetry().isArmedNow(MonoClock.ms(), RcSession.FC_ARMED_FRESH_MS);
    }

    @Override
    public double[] home() {
        ControlLink l = link.get();
        FcTelemetry.Home h = l == null ? null : l.getTelemetry().getHome();
        return h == null ? null : new double[]{h.latDeg(), h.lonDeg()};
    }

    @Override
    public boolean send(byte[] fcCommand) {
        ControlLink l = link.get();
        return l != null && l.sendRoverAuto(fcCommand);
    }

    @Override
    public void goTo(double lat, double lon, double speedMs, java.util.function.BooleanSupplier stillWanted, Consumer<String> done) {
        ControlLink l = link.get();
        if (l == null) {
            done.accept("No link to the rover");
            return;
        }
        Thread t = new Thread(() -> done.accept(RoverGuided.send(RoverGuided.wire(l), lat, lon, speedMs, stillWanted)), "roverGoTo");
        t.setDaemon(true);
        t.start();
    }

    @Override
    public void limitSpeed(double speedMs, Consumer<String> done) {
        ControlLink l = link.get();
        if (l == null) {
            done.accept("No link to the rover");
            return;
        }
        Thread t = new Thread(() -> done.accept(RoverGuided.limit(RoverGuided.wire(l), speedMs)), "roverSpeed");
        t.setDaemon(true);
        t.start();
    }

    /**
     * HOLD: the cancel of a self-driving action (round 4: the driver has no STOP any more; the Pi hands the rover back to
     * the driver's stick mode once his frames are fresh and centred). Sent through the self-driving path (twice); while a
     * self-driving mode still shows, RoverAuto's guard sends it again twice a second for 4 s.
     */
    @Override
    public boolean stop() {
        return send(FcCommand.mode(RoverRules.MODE_HOLD));
    }

    @Override
    public boolean set(int item, int value) {
        RoverDriving d = driving.get();
        if (d != null) { // the rover's one ROVER_SET queue: again until the rover answers
            d.drive().sets().request(item, value, MonoClock.ms());
            return true;
        }
        ControlLink l = link.get(); // no pad's driving on this link (a bench, a test): straight, three times
        if (l == null) return false;
        byte[] payload = new RoverWire.Set(l.nextRoverSeq(), item, value).encode();
        boolean any = false;
        for (int i = 0; i < 3; i++) any |= l.sendRover(RoverWire.ROVER_SET, payload);
        return any;
    }

    @Override
    public String setRefused(int item) {
        RoverDriving d = driving.get();
        if (d == null) return null;
        de.droiddrone.pc.rover.RoverSets.Outcome o = d.drive().sets().outcome();
        if (o == null || o.item() != item || o.ok() || o.result() == de.droiddrone.rover.RoverWire.RESULT_WORKING) return null;
        return de.droiddrone.pc.rover.RoverSets.text(o.result());
    }

    @Override
    public Ack lastAck() {
        ControlLink l = link.get();
        FcTelemetry.CommandAck a = l == null ? null : l.getTelemetry().getLastCommandAck();
        return a == null ? null : new Ack(a.command(), a.result(), a.receivedAt());
    }

    @Override
    public void upload(List<MissionItem> items, Consumer<String> done) {
        ControlLink l = link.get();
        if (l == null) {
            done.accept("No link to the rover");
            return;
        }
        FcTelemetry t = l.getTelemetry();
        RouteSender.send(items, l::sendRoverMissionBlock, t::getRouteUpload, null,
                r -> done.accept(r.done() ? null : r.text().replace("The drone", "The rover").replace("the drone", "the rover")));
    }

    @Override
    public void log(String line) {
        if (log != null) log.accept(line);
    }

    // ------------------------------------------------------------------ round 11 (G1): GO HERE arms and drives

    /** No pad's driving on the link (a bench, a test): the arming's sequence number sent straight, and when (-1: none). */
    private volatile int armSeq = -1;

    /**
     * ROVER_SET SET_ARM_TO_DRIVE, value = the approval's stamp (the link's next stick-frame number: the Pi counts its age in
     * the pilot's frames), ahead of everything on the rover's one queue (RoverSets: 2 s at most, never sent again later).
     */
    @Override
    public boolean armToDrive() {
        ControlLink l = link.get();
        if (l == null || !pilotOfRover()) return false;
        int stamp = l.rcSeqNext() & 0xFFFF;
        RoverDriving d = driving.get();
        if (d != null) {
            d.drive().sets().requestFirst(RoverWire.SET_ARM_TO_DRIVE, stamp, MonoClock.ms());
            return true;
        }
        int seq = l.nextRoverSeq();
        armSeq = seq & 0xFFFF;
        byte[] payload = new RoverWire.Set(seq, RoverWire.SET_ARM_TO_DRIVE, stamp).encode();
        boolean any = false;
        for (int i = 0; i < 3; i++) any |= l.sendRover(RoverWire.ROVER_SET, payload); // one number: the Pi runs it once
        return any;
    }

    @Override
    public SetAnswer setAnswer(int item) {
        RoverDriving d = driving.get();
        if (d != null) {
            de.droiddrone.pc.rover.RoverSets.Outcome o = d.drive().sets().outcome();
            if (o == null || o.item() != item || o.result() == RoverWire.RESULT_WORKING) return null;
            return new SetAnswer(o.result(), o.at());
        }
        ControlLink l = link.get();
        RoverWire.State s = l == null ? null : l.getRoverState();
        int seq = armSeq;
        if (item != RoverWire.SET_ARM_TO_DRIVE || s == null || seq < 0 || (s.lastSetSeq & 0xFFFF) != seq
                || s.lastSetResult == RoverWire.RESULT_WORKING || s.lastSetResult == RoverWire.RESULT_NONE) return null;
        return new SetAnswer(s.lastSetResult, MonoClock.ms());
    }

    /** The pad's (or the radio's) sticks as DriveInput reads them; no pad's driving on the link: the Pi judges alone. */
    @Override
    public String sticksWhy() {
        RoverDriving d = driving.get();
        return d == null ? null : d.drive().restWhy();
    }

    @Override
    public boolean armOnItsWay() {
        RoverDriving d = driving.get();
        if (d == null || !d.drive().armOn()) return false;
        RoverWire.State s = state();
        return s == null || !s.has(RoverWire.FLAG_ARMED);
    }

    /** The newest "PreArm: ..." / "Arm: ..." text of the Pixhawk's since then, its prefix taken off; null: none. */
    @Override
    public String armReason(long since) {
        ControlLink l = link.get();
        if (l == null) return null;
        List<FcTelemetry.StatusText> texts = l.getTelemetry().recentStatusTexts();
        for (int i = texts.size() - 1; i >= 0; i--) {
            FcTelemetry.StatusText t = texts.get(i);
            if (t.receivedAt() < since) break;
            String x = t.text();
            if (x.regionMatches(true, 0, "PreArm:", 0, 7)) return x.substring(7).trim();
            if (x.regionMatches(true, 0, "Arm:", 0, 4)) return x.substring(4).trim();
        }
        return null;
    }
}
