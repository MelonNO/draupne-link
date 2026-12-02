package de.droiddrone.pc.rover.auto;

import de.droiddrone.common.FcCommand;
import de.droiddrone.common.MissionItem;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** A rover as the self-driving controls see it, made up: what it says is set by the test, what is sent is kept. */
class FakeAutoPort implements AutoPort {
    boolean pilot = true;
    String name = "RoverAlpha";
    RoverWire.State state = ready();
    Fix fix = new Fix(59.9, 10.7, true, 0, 0, 0);
    int mode = RoverRules.MODE_HOLD;
    boolean armed = true;
    double[] home = {59.9, 10.7};
    Ack ack;
    boolean linkUp = true;
    final List<byte[]> sent = new ArrayList<>();
    int stops;
    final List<int[]> sets = new ArrayList<>();
    final List<List<MissionItem>> uploads = new ArrayList<>();
    String uploadAnswer;
    final List<String> log = new ArrayList<>();

    /** Armed, unlocked, its Pixhawk there, both diffs at an end (no gear: round 4), a position, the self-driving limit 6 km/h. */
    static RoverWire.State ready() {
        RoverWire.State s = new RoverWire.State();
        s.flags = RoverWire.FLAG_FC_LINK | RoverWire.FLAG_ARMED;
        s.aux[RoverWire.FRONT_DIFF] = RoverWire.POS_ON;
        s.aux[RoverWire.REAR_DIFF] = RoverWire.POS_OFF;
        s.aux[RoverWire.GEAR] = RoverWire.POS_UNKNOWN; // round 4: no gear servo, the Pi always says "unknown" here
        RoverDriveWire.State d = new RoverDriveWire.State();
        d.flags = RoverDriveWire.FLAG_OUTPUTS_OK | RoverDriveWire.FLAG_POSITION_OK;
        d.autoLimitX10 = 60;
        s.extras.put(RoverDriveWire.EXTRA_ID, d.encode());
        return s;
    }

    /** A new ROVER_STATE came (the same content, a new object: fresh again). */
    void again() {
        RoverWire.State s = RoverWire.State.decode(state.encode(), 0, state.encode().length);
        state = s;
    }

    List<FcCommand> commands() {
        List<FcCommand> out = new ArrayList<>();
        for (byte[] b : sent) out.add(FcCommand.read(b, b.length));
        return out;
    }

    @Override
    public boolean pilotOfRover() {
        return pilot;
    }

    @Override
    public String name() {
        return pilot ? name : null;
    }

    @Override
    public RoverWire.State state() {
        return state;
    }

    @Override
    public Fix fix() {
        return fix;
    }

    @Override
    public int mode() {
        return mode;
    }

    @Override
    public boolean armed() {
        return armed;
    }

    @Override
    public double[] home() {
        return home;
    }

    @Override
    public boolean send(byte[] fcCommand) {
        if (!linkUp) return false;
        sent.add(fcCommand);
        return true;
    }

    /** Click-to-go's places asked {lat, lon, speedMs}; the one waiting for its answer, and those that really went. */
    final List<double[]> places = new ArrayList<>();
    final List<double[]> placesSent = new ArrayList<>();
    java.util.function.BooleanSupplier wanted;
    Consumer<String> answer;

    @Override
    public void goTo(double lat, double lon, double speedMs, java.util.function.BooleanSupplier stillWanted, Consumer<String> done) {
        places.add(new double[]{lat, lon, speedMs});
        wanted = stillWanted;
        answer = done;
    }

    /** The tunnel opened: as RoverGuided, the pilot's wish asked right before the place goes, then ArduRover's answer. */
    void tunnelAnswers(String why) {
        Consumer<String> d = answer;
        answer = null;
        if (!wanted.getAsBoolean()) {
            d.accept(RoverGuided.STOPPED);
            return;
        }
        double[] p = places.get(places.size() - 1);
        placesSent.add(p);
        d.accept(why);
    }

    /** HOME's speed limits asked (m/s), and the answer each gets (null: taken). */
    final List<Double> limits = new ArrayList<>();
    String limitAnswer;

    @Override
    public void limitSpeed(double speedMs, Consumer<String> done) {
        limits.add(speedMs);
        done.accept(limitAnswer);
    }

    @Override
    public boolean stop() {
        stops++;
        return linkUp;
    }

    @Override
    public boolean set(int item, int value) {
        sets.add(new int[]{item, value});
        return linkUp;
    }

    /** A ROVER_SET refused by the rover, by item: its words (null: none). */
    final java.util.Map<Integer, String> refusedSets = new java.util.HashMap<>();

    @Override
    public String setRefused(int item) {
        return refusedSets.get(item);
    }

    @Override
    public Ack lastAck() {
        return ack;
    }

    /** True: the upload's answer waits for {@link #uploadEnds}. */
    boolean slowUpload;
    Consumer<String> uploadDone;

    @Override
    public void upload(List<MissionItem> items, Consumer<String> done) {
        uploads.add(items);
        if (slowUpload) uploadDone = done;
        else done.accept(uploadAnswer);
    }

    void uploadEnds(String why) {
        Consumer<String> d = uploadDone;
        uploadDone = null;
        d.accept(why);
    }

    @Override
    public void log(String line) {
        log.add(line);
    }
}
