package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.Parser;
import com.MAVLink.common.msg_command_ack;
import com.MAVLink.common.msg_command_int;
import com.MAVLink.common.msg_global_position_int;
import com.MAVLink.common.msg_gps_raw_int;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.rover.auto.LinkAutoPort;
import de.droiddrone.pc.rover.auto.RoverAuto;
import de.droiddrone.pc.setup.ardu.MavSession;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.pi.outputs.OutputsConfig;
import de.droiddrone.testing.Waits;

import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Rover round 2, self-driving end to end on loopback: the PC's own classes (ControlLink, LinkAutoPort, RoverAuto - what
 * the window's GO HERE, HOME and STOP call) against the real Pi program, the Pixhawk a made-up ArduRover that answers
 * DO_REPOSITION and has a GPS the test moves. Click-to-go goes through the Pi's GUIDED rule and its speed cap, arrives
 * and holds; a STOP pressed before the place went keeps it from going; the Pi's refusal comes back as REFUSED; HOME and
 * HOME (TRACK) are the Pi's RTL and SMART_RTL.
 */
class RoverAutoLoopbackTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    @TempDir
    Path state;
    private FakeArduRover rover;
    private PlaceWire wire;
    private RoverPi pi;
    private ControlLink pc;
    private volatile boolean sticksOn;
    private Thread sticks;
    private final List<String> log = new CopyOnWriteArrayList<>();
    private RoverAuto auto;

    /** The fake Pixhawk with a movable GPS and DO_REPOSITION (COMMAND_INT 192) answered: GUIDED, the place kept. */
    static final class PlaceWire implements MavSession.Wire {
        final FakeArduRover rover;
        final MissionFakeWire missions;
        private final Parser parser = new Parser();
        final List<msg_command_int> places = new CopyOnWriteArrayList<>();
        volatile double lat = 60.0, lon = 10.0;
        volatile int velCms;
        private final Thread gps;

        PlaceWire(FakeArduRover rover) {
            this.rover = rover;
            this.missions = new MissionFakeWire(rover);
            gps = new Thread(() -> {
                while (!Thread.currentThread().isInterrupted()) {
                    int la = (int) Math.round(lat * 1e7), lo = (int) Math.round(lon * 1e7);
                    rover.out(new msg_gps_raw_int(0L, la, lo, 10_000, 100, 100, velCms, 0, (short) 3, (short) 12, 0, 0L, 0L, 0L, 0L, 0,
                            FakeArduRover.SYSID, 1, true).pack());
                    rover.out(new msg_global_position_int(0, la, lo, 10_000, 0, (short) 0, (short) 0, (short) 0, 9000,
                            FakeArduRover.SYSID, 1, true).pack());
                    try {
                        Thread.sleep(150);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }, "fakeGpsMoving");
            gps.setDaemon(true);
            gps.start();
        }

        @Override
        public void write(byte[] data) throws java.io.IOException {
            missions.write(data);
            for (byte b : data) {
                MAVLinkPacket p = parser.mavlink_parse_char(b & 0xff);
                if (p == null || p.msgid != msg_command_int.MAVLINK_MSG_ID_COMMAND_INT) continue;
                msg_command_int c = new msg_command_int(MavSession.pad(p));
                if (c.command != 192) continue;
                places.add(c);
                rover.mode = RoverRules.MODE_GUIDED;
                rover.out(new msg_command_ack(192, (short) 0, (short) 0, 0, (short) 255, (short) 190, FakeArduRover.SYSID, 1, true).pack());
                rover.heartbeat();
            }
        }

        @Override
        public int read(byte[] buf, int timeoutMs) throws java.io.IOException {
            return rover.read(buf, timeoutMs);
        }

        @Override
        public void close() {
            gps.interrupt();
            missions.close();
        }
    }

    private void up() throws Exception {
        Files.writeString(state.resolve(RoverLock.FILE), "unlocked");
        Files.writeString(state.resolve(RoverPi.LIMIT_FILE), "100");
        PcConfig config = PcConfig.defaults();
        rover = new FakeArduRover();
        rover.groundspeed = 0;
        rover.servo = new int[]{1500, 1500, 1100, 1100, 1100, 1100, 0, 0}; // both diffs at their off end (round 4: no gear)
        wire = new PlaceWire(rover);
        RoverPi.Options o = new RoverPi.Options();
        o.bind = LOOP;
        o.allowAnyNetwork = true;
        o.port = 0;
        o.key = config.getKey();
        o.stateDir = state;
        o.outputs = OutputsConfig.defaults();
        o.name = "RoverAlpha";
        pi = new RoverPi(o, wire).start();
        pc = new ControlLink(config, LOOP, pi.link().localPort(), 0);
        pc.start();
        Waits.waitFor(() -> pc.getState() == ControlLink.State.READY, 10_000, "the link READY");
        PcHello.say(pc, pi);
        Waits.waitFor(() -> pc.isGroundVehicle() && pc.roverHelloAnswered(), 8000, "the PC knows a rover, the rover the PC");
        sticksOn = true;
        sticks = new Thread(() -> { // the pilot's frames, centred, as the app sends them while connected
            short[] f = {1500, 1500, 1500, 1500, 1000, 1500, 1500, 1500};
            while (sticksOn) {
                pc.sendRc(f);
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "testRoverRadio");
        sticks.setDaemon(true);
        sticks.start();
        rover.mode = RoverRules.MODE_HOLD;
        rover.armed = true;
        rover.heartbeat();
        Waits.waitFor(() -> pi.fcLink().armed() && pi.positionOk(), 5000, "armed, a position");
        auto = new RoverAuto(new LinkAutoPort(() -> pc, () -> "RoverAlpha", () -> null, log::add), MonoClock::ms);
    }

    @AfterEach
    void down() throws Exception {
        sticksOn = false;
        if (sticks != null) sticks.join(2000);
        if (pc != null) pc.close();
        if (pi != null) pi.close();
        if (wire != null) wire.close();
        if (rover != null) {
            assertEquals(0, rover.badStickFields.get());
            rover.close();
        }
    }

    /** The box's plan once the rover says it may (the outputs settle, the position comes to the PC). */
    private RoverAuto.Plan ready(java.util.function.Supplier<RoverAuto.Plan> plans) throws Exception {
        RoverAuto.Plan[] p = {null};
        Waits.waitFor(() -> (p[0] = plans.get()).mayStart(), 20_000, "the plan allowed: " + (p[0] == null ? "" : p[0].refusal()));
        return p[0];
    }

    private void ticking(java.util.function.BooleanSupplier until, long ms, String what) throws Exception {
        long end = MonoClock.ms() + ms;
        while (!until.getAsBoolean()) {
            if (MonoClock.ms() > end) fail(what + " (status: " + auto.status() + ", log " + log + ")");
            auto.tick();
            Thread.sleep(50);
        }
    }

    @Test
    void goHereDrivesInGuidedArrivesAndHolds() throws Exception {
        up();
        RoverAuto.Plan p = ready(() -> auto.planGoTo(60.0005, 10.0));
        assertEquals(56, Math.round(p.distanceM()), "about 56 m north, as the PC reads the rover's place");
        assertEquals("FRONT DIFF OPEN, REAR DIFF OPEN", p.outputs(), "as the Pi reads the Pixhawk's outputs");
        assertTrue(wire.places.isEmpty(), "nothing before GO");
        assertNull(auto.start(p));
        ticking(() -> !wire.places.isEmpty(), 8000, "the place at the Pixhawk");
        msg_command_int c = wire.places.get(0);
        assertEquals(600_005_000, c.x);
        assertEquals(100_000_000, c.y);
        assertEquals(1f, c.param2, "change to GUIDED");
        assertTrue(c.param1 <= 0, "no speed in the place: ArduRover 4.7.3 FAILS a DO_REPOSITION that carries one (SITL)");
        ticking(() -> !rover.commands(178).isEmpty(), 5000, "the self-driving limit after it (DO_CHANGE_SPEED)");
        float v = rover.commands(178).get(0).param2;
        assertTrue(v > 0 && v <= 6 / 3.6 + 1e-3, "at most the self-driving limit (the Pi caps it to its cruise share): " + v);
        ticking(() -> auto.status().endsWith("TO GO"), 5000, "driving");
        // there, standing: HOLD from the PC, through the Pi
        wire.lat = 60.0005;
        ticking(() -> "ARRIVED".equals(auto.status()), 5000, "arrived");
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_HOLD, 3000, "HOLD at the Pixhawk");
        assertEquals(1, wire.places.size(), "the place went once");
    }

    @Test
    void stopBeforeThePlaceWentKeepsItAway() throws Exception {
        up();
        RoverAuto.Plan p = ready(() -> auto.planGoTo(60.0005, 10.0));
        assertNull(auto.start(p));
        auto.stop("test"); // at once, while the tunnel opens
        for (int i = 0; i < 80; i++) {
            auto.tick();
            Thread.sleep(50);
        }
        assertTrue(wire.places.isEmpty(), "never sent");
        // round 4 (H): HOLD, then the Pi hands the rover back to the driver's stick mode (frames fresh and centred)
        assertTrue(rover.mode == RoverRules.MODE_HOLD || rover.mode == RoverRules.MODE_MANUAL, "HOLD or the driver's: " + rover.mode);
        assertEquals(1500, rover.lastOverride().chan2_raw, "the wheels still");
        assertEquals("CANCELLED", auto.status());
    }

    /**
     * Round 4 (the pilot: no STOP / GO for the driver; H: the Pi hands an armed rover in HOLD back to the driver): a
     * cancel while it drives itself - HOLD, then MANUAL with the wheels still; nothing self-driving resumes, and the 4 s
     * guard never fights the hand-back (it only ever holds a self-driving mode).
     */
    @Test
    void aCancelWhileDrivingIsHoldThenTheDriversWithNothingResuming() throws Exception {
        up();
        RoverAuto.Plan p = ready(() -> auto.planGoTo(60.0005, 10.0));
        assertNull(auto.start(p));
        ticking(() -> rover.mode == RoverRules.MODE_GUIDED, 8000, "GUIDED");
        int places = wire.places.size();
        auto.stop("View");
        ticking(() -> rover.mode == RoverRules.MODE_HOLD, 3000, "the cancel: HOLD");
        ticking(() -> rover.mode == RoverRules.MODE_MANUAL, 5000, "the Pi hands it back to the driver");
        long end = MonoClock.ms() + 5000; // past the guard's 4 s
        while (MonoClock.ms() < end) {
            auto.tick();
            assertFalse(RoverRules.isSelfDriving(rover.mode), "nothing self-driving resumes: " + rover.mode);
            Thread.sleep(50);
        }
        assertEquals(RoverRules.MODE_MANUAL, rover.mode, "the driver's, and stays so");
        assertEquals(1500, rover.lastOverride().chan2_raw, "the wheels still (the driver's triggers released)");
        assertEquals(places, wire.places.size(), "no place sent again");
        assertEquals("CANCELLED", auto.status());
    }

    @Test
    void thePisRefusalComesBackAsRefused() throws Exception {
        up();
        RoverAuto.Plan p = ready(() -> auto.planGoTo(60.0005, 10.0));
        // a STOP straight before: the Pi takes no self-driving within 1 s of the pilot's HOLD (a late copy) - the PC's
        // own reading says nothing against it
        assertTrue(pc.sendFcCommand(de.droiddrone.common.FcCommand.mode(RoverRules.MODE_HOLD)));
        Thread.sleep(150);
        assertNull(auto.start(p));
        ticking(() -> auto.status().startsWith("REFUSED"), 10_000, "refused");
        assertEquals("REFUSED: the rover said no, or did not answer", auto.status());
        assertTrue(wire.places.isEmpty());
        assertFalse(auto.busy());
    }

    @Test
    void aRouteGoesUpStartsAndGoesOnWithoutTheLinkOnlyOnceItRuns() throws Exception {
        up();
        de.droiddrone.pc.rover.auto.RoverRoute r = new de.droiddrone.pc.rover.auto.RoverRoute("Track", List.of(
                new de.droiddrone.pc.rover.auto.RoverRoute.Point(60.0003, 10.0),
                new de.droiddrone.pc.rover.auto.RoverRoute.Point(60.0003, 10.0005),
                new de.droiddrone.pc.rover.auto.RoverRoute.Point(60.0006, 10.0005)), 9, true);
        RoverAuto.Plan p = ready(() -> auto.planRoute(r));
        assertEquals(6.0, p.speedKmh(), 1e-9, "held to the self-driving limit");
        assertNull(auto.startRoute(p, r, true));
        ticking(() -> wire.missions.route.size() == 7, 10_000, "the route on the Pixhawk");
        List<com.MAVLink.common.msg_mission_item_int> m = wire.missions.route;
        assertEquals(178, m.get(1).command);
        assertTrue(m.get(1).param2 > 0 && m.get(1).param2 <= 6 / 3.6 + 1e-3, "at most the limit (the Pi's cruise share): " + m.get(1).param2);
        assertEquals(194, m.get(2).command, "in reverse (DO_SET_REVERSE) - the Pi lets it through");
        assertEquals(1f, m.get(2).param1);
        assertEquals(600_003_000, m.get(3).x);
        assertEquals(194, m.get(6).command);
        ticking(() -> rover.mode == RoverRules.MODE_AUTO, 10_000, "START: AUTO at the Pixhawk once the route was read back");
        ticking(() -> "ROUTE: DRIVING".equals(auto.status()), 3000, "driving");
        Waits.waitFor(() -> pi.drive().continueWithoutLink(), 3000, "the tick at the rover, after AUTO");
        // PAUSE: HOLD; CONTINUE pressed: AUTO again
        auto.pause("test");
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_HOLD, 3000, "PAUSE = HOLD");
        assertNotNull(auto.paused());
        Thread.sleep(1200); // past the Pi's guard after a STOP
        assertNull(auto.continueRoute(auto.paused()));
        ticking(() -> rover.mode == RoverRules.MODE_AUTO, 3000, "CONTINUE: AUTO");
    }

    @Test
    void homeIsTheRoversRtlAndTheTrackItsSmartRtl() throws Exception {
        up();
        RoverAuto.Plan p = ready(auto::planHome);
        assertNull(auto.start(p));
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_RTL, 3000, "RTL at the Pixhawk");
        ticking(() -> auto.running() == RoverAuto.Kind.HOME && auto.status().startsWith("HOME: "), 3000, "HOME driving");
        auto.stop("test");
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_HOLD, 3000, "STOP: HOLD");
        Thread.sleep(1200); // past the Pi's guard after a STOP
        assertNull(auto.start(ready(auto::planHomeTrack)));
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_SMART_RTL, 3000, "SMART_RTL at the Pixhawk");
    }
}
