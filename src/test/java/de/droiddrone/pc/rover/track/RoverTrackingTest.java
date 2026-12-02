package de.droiddrone.pc.rover.track;

import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.PadButtons;
import de.droiddrone.pc.rover.PadReading;
import de.droiddrone.pc.rover.RoverLinkPort;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 5 (T): lock, let go, LOST and its 3 s, the stick wins, LOOK lets go, the gimbal stands while lost or without
 * pictures, and never more than 20 ROVER_AIM a second while tracking - through the real DriveInput.
 */
class RoverTrackingTest {
    static final int W = 640, H = 360;
    long now = 50_000;
    final RoverTracking t = new RoverTracking(() -> now, false);
    final SyntheticScene scene = new SyntheticScene(W, H, 11);

    /** A link that keeps the ROVER_AIMs and when they went. */
    static final class Port implements RoverLinkPort {
        final List<RoverWire.Aim> aims = new ArrayList<>();
        final List<Long> at = new ArrayList<>();
        java.util.function.LongSupplier clock;

        @Override
        public boolean send(byte id, byte[] p) {
            if (id == RoverWire.ROVER_AIM) {
                aims.add(RoverWire.Aim.decode(p, 0, p.length));
                at.add(clock.getAsLong());
            }
            return true;
        }

        @Override
        public boolean stop() {
            return true;
        }

        @Override
        public boolean go() {
            return true;
        }

        @Override
        public int mode() {
            return RoverRules.MODE_HOLD;
        }

        @Override
        public boolean isGroundVehicle() {
            return true;
        }

        int lastAimYaw() {
            return aims.isEmpty() ? Integer.MIN_VALUE : aims.get(aims.size() - 1).yawRate;
        }
    }

    final Port port = new Port();
    final DriveInput drive;

    RoverTrackingTest() {
        port.clock = () -> now;
        drive = new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now);
        RoverTracking.bind(drive, t);
        RoverWire.State s = new RoverWire.State();
        s.flags = RoverWire.FLAG_FC_LINK | RoverWire.FLAG_GIMBAL;
        s.zoomX10 = 10;
        drive.onRoverState(s);
    }

    @AfterEach
    void unbind() {
        RoverTracking.bind(drive, null);
    }

    /** A picture with the target at (dx, dy) picture pixels from the centre; covered: a grey bar over it. */
    GreyPicture picture(double dx, double dy, boolean covered, int seed) {
        return scene.picture(1000 - dx, 500 - dy, 1, 1000, 500, 27, covered, seed, now);
    }

    /** A pad reading with only the camera stick (and buttons) set. */
    static PadReading pad(int yaw, int pitch, PadButtons.Act... acts) {
        return new PadReading(1500, 1500, true, yaw, pitch, 0, Set.of(acts), false, false, 0, false, false, 0, true);
    }

    private void lockOnCentre() {
        t.toggle();
        assertTrue(t.locking());
        t.process(picture(0, 0, false, 0));
        assertEquals(RoverTracking.Mode.LOCKED, t.mode());
    }

    @Test
    void aLocksAtTheCentreAndAAgainLetsGo() {
        assertEquals(RoverTracking.Mode.OFF, t.mode());
        lockOnCentre();
        RoverTracking.View v = t.view();
        assertEquals(0.5, v.cx(), 0.01);
        assertEquals(0.5, v.cy(), 0.01);
        assertEquals(RoverTracking.LOCK_BOX_SHARE, v.h(), 0.01);
        for (int i = 1; i <= 10; i++) { // the target walks right: the square follows it, the gimbal is asked right
            now += 33;
            t.process(picture(4 * i, 0, false, i));
        }
        assertEquals(0.5 + 40.0 / W, t.view().cx(), 0.02, "the square on the target");
        assertTrue(t.rates()[0] > 0, "the gimbal asked to the right: " + t.rates()[0]);
        t.toggle();
        assertEquals(RoverTracking.Mode.OFF, t.mode());
        assertEquals(RoverTracking.View.NONE, t.view());
    }

    @Test
    void lostWhileCoveredStandsStillThenFoundAgainOrLetGoAfterThreeSeconds() {
        lockOnCentre();
        for (int i = 1; i <= 5; i++) {
            now += 33;
            t.process(picture(30, 0, false, i)); // off the centre: rates
        }
        assertNotEquals(0, t.rates()[0], "off the centre: the gimbal is asked to turn");
        for (int i = 6; i <= 9; i++) {
            now += 33;
            t.process(picture(30, 0, true, i));
        }
        assertEquals(RoverTracking.Mode.LOST, t.mode());
        assertArrayEquals(new int[]{0, 0}, RoverTracking.merge(drive, 0, 0, false, now), "the gimbal stands while LOST");
        now += 33;
        t.process(picture(30, 0, false, 10));
        assertEquals(RoverTracking.Mode.LOCKED, t.mode(), "found again when it shows again");
        // covered for good: LOST, then let go 3 s later
        long coveredFrom = now;
        int i = 11;
        while (now - coveredFrom < RoverTracking.LOOK_AGAIN_MS + 200) {
            now += 33;
            t.process(picture(30, 0, true, i++));
            if (now - coveredFrom < RoverTracking.LOOK_AGAIN_MS) assertNotEquals(RoverTracking.Mode.OFF, t.mode(), "let go before 3 s");
        }
        assertEquals(RoverTracking.Mode.OFF, t.mode(), "let go after 3 s LOST");
    }

    @Test
    void noPicturesForASecondIsLostAndTheRatesStopAtOnce() {
        lockOnCentre();
        for (int i = 1; i <= 5; i++) {
            now += 33;
            t.process(picture(30, 0, false, i));
        }
        assertTrue(RoverTracking.merge(drive, 0, 0, false, now)[0] > 0);
        now += RoverTracking.STALE_MS + 1;
        assertArrayEquals(new int[]{0, 0}, RoverTracking.merge(drive, 0, 0, false, now), "no fresh picture: the gimbal stands");
        now += RoverTracking.NO_PICTURE_MS;
        t.tick(now);
        assertEquals(RoverTracking.Mode.LOST, t.mode());
        now += RoverTracking.LOOK_AGAIN_MS;
        t.tick(now);
        assertEquals(RoverTracking.Mode.OFF, t.mode());
    }

    @Test
    void theStickWinsAndLetsGo() {
        lockOnCentre();
        for (int i = 1; i <= 5; i++) {
            now += 33;
            t.process(picture(30, 0, false, i));
        }
        drive.tick(pad(5, 0)); // a small touch under the release: the tracker's rate goes, not the stick's
        assertEquals(t.rates()[0], port.lastAimYaw(), "the tracker's rate went, not the stick's 5");
        assertTrue(port.lastAimYaw() > 0);
        now += 60;
        drive.tick(pad(-60, 0)); // a clear move left
        assertEquals(-60, port.lastAimYaw(), "the stick's rate goes at once");
        assertEquals(RoverTracking.Mode.OFF, t.mode(), "and the lock is let go");
        now += 33;
        t.process(picture(30, 0, false, 6));
        assertEquals(RoverTracking.Mode.OFF, t.mode());
        assertEquals(RoverTracking.View.NONE, t.view());
    }

    @Test
    void lookForwardLetsGo() {
        lockOnCentre();
        now += 60;
        drive.tick(pad(0, 0, PadButtons.Act.CAM_FORWARD));
        assertEquals(RoverTracking.Mode.OFF, t.mode());
        assertTrue(port.aims.get(port.aims.size() - 1).lookForward, "LOOK FORWARD went");
    }

    @Test
    void anotherConnectionLetsGo() {
        lockOnCentre();
        Port p2 = new Port();
        p2.clock = () -> now;
        DriveInput other = new DriveInput(p2, DriveInput.Layout.DEFAULT, () -> now);
        RoverTracking.bind(other, t);
        try {
            RoverTracking.merge(drive, 0, 0, false, now);
            RoverTracking.merge(other, 0, 0, false, now);
            assertEquals(RoverTracking.Mode.OFF, t.mode());
        } finally {
            RoverTracking.bind(other, null);
        }
    }

    @Test
    void neverMoreThanTwentyAimsASecondWhileTracking() {
        lockOnCentre();
        int dx = 0;
        long end = now + 3000, nextPicture = now;
        while (now < end) {
            if (now >= nextPicture) { // a picture every 33 ms, the target walking right
                dx += 2;
                t.process(picture(30 + dx, 10, false, dx));
                nextPicture += 33;
            }
            drive.service(); // the pad not driving: the camera's aim still goes (the joystick thread's 4 ms)
            now += 4;
        }
        assertTrue(port.aims.size() > 30, "aims sent: " + port.aims.size());
        assertTrue(port.aims.stream().anyMatch(a -> a.yawRate > 0), "the tracker's rates went");
        for (int i = 0; i < port.at.size(); i++) {
            int n = 0;
            for (int j = i; j < port.at.size() && port.at.get(j) < port.at.get(i) + 1000; j++) n++;
            assertTrue(n <= 20, n + " ROVER_AIM within one second from " + port.at.get(i));
        }
    }
}
