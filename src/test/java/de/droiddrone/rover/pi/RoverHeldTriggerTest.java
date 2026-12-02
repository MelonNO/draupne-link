package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.testing.Waits;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Round 4, builder G's stand pass: a 10 % trigger (1550) is inside the old 50 us "centred" band, but the Pi's own
 * dead-zone stretch makes it a real throttle (1577 with RC2_DZ 30). "At rest" for anything that puts the rover into a
 * stick mode or arms it: the throttle the Pi would send is exactly neutral AND the raw throttle is inside the Pixhawk's
 * own dead zone (RC2_DZ of this boot; unknown: 5 us). A held trigger keeps it in HOLD.
 */
class RoverHeldTriggerTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    @TempDir
    Path state;
    private FakeArduRover rover;
    private MissionFakeWire wire;
    private RoverPi pi;
    private RawPc pc;
    private volatile int steer = 1500, throttle = 1500, arm = 1000;
    private volatile boolean sending;
    private Thread radio;

    /** dz: the Pixhawk's RC2_DZ (null: it never says). */
    private void up(int limit, Float dz, boolean armed, int mode) throws Exception {
        Files.writeString(state.resolve(RoverLock.FILE), "unlocked");
        Files.writeString(state.resolve(RoverPi.LIMIT_FILE), String.valueOf(limit));
        rover = new FakeArduRover();
        rover.groundspeed = 0;
        rover.mode = mode;
        rover.armed = armed;
        wire = new MissionFakeWire(rover);
        if (dz == null) rover.params.remove("RC2_DZ");
        else rover.params.put("RC2_DZ", dz);
        wire.gps = true;
        RoverPi.Options o = new RoverPi.Options();
        o.bind = LOOP;
        o.allowAnyNetwork = true;
        o.port = 0;
        o.key = "k";
        o.stateDir = state;
        o.outputs = null;
        pi = new RoverPi(o, wire).start();
        Waits.waitFor(() -> pi.fcLink().alive() && pi.sticks().mapKnown(), 5000, "the Pixhawk and its map");
        pc = new RawPc(new InetSocketAddress(LOOP, pi.link().localPort()), LOOP, "k");
        long end = FcLink.now() + 5000;
        while (!pi.link().roverAware() && FcLink.now() < end) {
            if (!pi.link().inSession()) pc.connect();
            Thread.sleep(60);
            pc.hello(RoverWire.VERSION);
            Thread.sleep(60);
        }
        assertTrue(pi.link().roverAware());
        sending = true;
        radio = new Thread(() -> {
            while (true) {
                try {
                    if (sending) pc.sticks(steer, 1500, 1500, throttle, arm, 1500, 1500, 1500);
                    Thread.sleep(20);
                } catch (Exception e) {
                    return;
                }
            }
        });
        radio.setDaemon(true);
        radio.start();
    }

    @AfterEach
    void down() {
        if (radio != null) radio.interrupt();
        if (pc != null) pc.close();
        if (pi != null) pi.close();
        if (wire != null) wire.close();
    }

    private long asks(int m) {
        return rover.commands(176).stream().filter(c -> Math.round(c.param2) == m).count();
    }

    private void armedInHold() throws Exception {
        rover.heartbeat();
        Waits.waitFor(() -> pi.fcLink().armed() && pi.fcLink().mode() == RoverRules.MODE_HOLD, 3000, "armed in HOLD");
    }

    @Test
    void theStandPassLinkBackWithATenPercentTriggerStaysInHold() throws Exception {
        up(100, 30f, true, RoverRules.MODE_HOLD);
        armedInHold();
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_MANUAL, 2000, "MANUAL, centred");
        throttle = 1550; // a 10 % trigger
        Waits.waitFor(() -> rover.lastOverride().chan2_raw > 1530, 2000, "driving at 10 %");
        sending = false; // the link cut 2.5 s, the trigger held
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_HOLD, 3000, "the link-loss HOLD");
        Thread.sleep(1500);
        long manualAsks = asks(RoverRules.MODE_MANUAL);
        sending = true; // back, the trigger STILL at 10 %
        Thread.sleep(2500);
        assertEquals(RoverRules.MODE_HOLD, rover.mode, "a held 10 % trigger keeps it in HOLD");
        assertEquals(manualAsks, asks(RoverRules.MODE_MANUAL), "MANUAL never asked");
        assertEquals(1500, rover.lastOverride().chan2_raw, "throttle at rest");
        throttle = 1500;
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_MANUAL, 2000, "MANUAL once released");
        Thread.sleep(300);
        assertEquals(1500, rover.lastOverride().chan2_raw, "still");
    }

    @Test
    void aTriggerInsideTheDeadZoneTheStretchWouldMoveKeepsHold() throws Exception {
        up(100, 30f, true, RoverRules.MODE_HOLD);
        throttle = 1529; // inside RC2_DZ 30, but the Pi would send 1559
        armedInHold();
        Thread.sleep(2000);
        assertEquals(RoverRules.MODE_HOLD, rover.mode);
        assertEquals(0, asks(RoverRules.MODE_MANUAL));
    }

    @Test
    void deadZoneUnknownFiveMicroseconds() throws Exception {
        up(5, null, true, RoverRules.MODE_HOLD);
        throttle = 1509; // at 5 % the Pi would send 1500, but the Pixhawk's dead zone is not known: 5 us
        armedInHold();
        Thread.sleep(2000);
        assertEquals(RoverRules.MODE_HOLD, rover.mode);
        assertEquals(0, asks(RoverRules.MODE_MANUAL));
    }

    @Test
    void noArmOnARisingEdgeWithATenPercentTrigger() throws Exception {
        up(100, 30f, false, RoverRules.MODE_MANUAL);
        Waits.waitFor(() -> pi.fcLink().disarmedKnown(), 3000, "disarmed");
        throttle = 1550;
        Thread.sleep(300);
        arm = 2000;
        Thread.sleep(1500);
        assertFalse(rover.armed, "ARM refused: it would drive at 10 % in MANUAL at once");
        assertTrue(pi.sticks().armRefusedOffCentre() >= 1);
    }

    @Test
    void noStickModeAskedWithATenPercentTrigger() throws Exception {
        up(100, 30f, true, RoverRules.MODE_HOLD);
        throttle = 1550;
        armedInHold();
        Thread.sleep(300);
        assertFalse(pi.sticks().modeAllowed(RoverRules.MODE_MANUAL, FcLink.now()));
        assertFalse(pi.sticks().modeAllowed(RoverRules.MODE_ACRO, FcLink.now()));
        throttle = 1500;
        Thread.sleep(200);
        assertTrue(pi.sticks().modeAllowed(RoverRules.MODE_MANUAL, FcLink.now()));
    }

    @Test
    void aCentreOwedIsNotPaidByATenPercentTrigger() throws Exception {
        up(100, 30f, true, RoverRules.MODE_HOLD);
        throttle = 1550;
        armedInHold();
        rover.mode = RoverRules.MODE_MANUAL; // changed on the rover's own radio, not asked by the Pi
        rover.heartbeat();
        Waits.waitFor(() -> pi.fcLink().mode() == RoverRules.MODE_MANUAL, 3000, "MANUAL seen");
        Thread.sleep(1000);
        assertEquals(1500, rover.lastOverride().chan2_raw, "neutral until the trigger is at rest");
        throttle = 1500;
        Thread.sleep(300);
        throttle = 1550;
        Waits.waitFor(() -> rover.lastOverride().chan2_raw > 1530, 2000, "a fresh press drives");
    }
}
