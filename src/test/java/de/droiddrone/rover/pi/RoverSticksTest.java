package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import com.MAVLink.common.msg_command_long;
import com.MAVLink.common.msg_rc_channels_override;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.testing.Waits;

import java.nio.file.Path;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The pilot's frames to RC_CHANNELS_OVERRIDE on the rover's real map (RCMAP_ROLL 1 steering, RCMAP_THROTTLE 2
 * throttle, RCMAP_YAW 4, RCMAP_PITCH 7): only steering and throttle of a frame ever reach the Pixhawk.
 */
class RoverSticksTest {
    @TempDir
    Path state;
    private FakeArduRover rover;
    private FcLink fc;
    private RoverLinkLoss loss;
    private RoverSticks sticks;

    private void up(boolean unlocked) throws Exception {
        rover = new FakeArduRover();
        RoverLock lock = new RoverLock(state);
        if (unlocked) lock.set(false);
        fc = new FcLink(rover, lock).start();
        loss = new RoverLinkLoss();
        sticks = new RoverSticks(fc, loss, 4);
        Waits.waitFor(() -> fc.alive() && sticks.mapKnown(), 5000, "the Pixhawk and its stick map");
    }

    @AfterEach
    void down() {
        if (fc != null) fc.close();
        if (rover != null) rover.close();
    }

    private static short[] frame(int steer, int pitch, int yaw, int throttle, int... aux) {
        short[] f = new short[4 + aux.length];
        f[0] = (short) steer;
        f[1] = (short) pitch;
        f[2] = (short) yaw;
        f[3] = (short) throttle;
        for (int i = 0; i < aux.length; i++) f[4 + i] = (short) aux[i];
        return f;
    }

    private void armed() throws Exception {
        rover.armed = true;
        rover.heartbeat();
        Waits.waitFor(() -> fc.armed(), 3000, "ARMED heard");
    }

    @Test
    void noFrameContentButSteeringAndThrottleReachesAnyOtherChannel() throws Exception {
        up(true);
        armed();
        sticks = new RoverSticks(fc, loss, -1); // no ARM switch: the random frames' AUX1 would arm and disarm
        sticks.aux(c -> 1000 + c); // a value of its own on every other channel
        Random r = new Random(7);
        for (int round = 0; round < 400; round++) {
            int count = 4 + r.nextInt(15);
            short[] f = new short[count];
            for (int i = 0; i < count; i++) f[i] = (short) (r.nextBoolean() ? 1000 + r.nextInt(1001) : 1801 + r.nextInt(400));
            if (r.nextInt(10) == 0) f[r.nextInt(count)] = (short) 0xFFFF;
            int pct = 5 + r.nextInt(96);
            sticks.limitPct(pct);
            long now = FcLink.now();
            sticks.frame(f, count, now);
            int[] out;
            synchronized (sticks) {
                out = sticks.fields(now);
            }
            assertNotNull(out);
            for (int c = 1; c <= 18; c++) {
                int want = c == 1 ? RoverSticks.stick(f[0] & 0xFFFF)
                        : c == 2 ? RoverRules.limitThrottle(RoverSticks.stick(f[3] & 0xFFFF), pct) : 1000 + c;
                assertEquals(want, out[c - 1], "round " + round + ", channel " + c);
            }
        }
        // and on the wire: the last override sent is the same kind of frame
        Waits.waitFor(() -> rover.lastOverride() != null, 3000, "an override");
        int[] wire = FakeArduRover.fields(rover.lastOverride());
        for (int c = 3; c <= 18; c++) assertEquals(1000 + c, wire[c - 1], "channel " + c + " on the wire");
    }

    @Test
    void theDefaultLeavesEveryOtherChannelAloneAndAYawAboveTheTriggerNeverReachesChannel4() throws Exception {
        up(true);
        armed();
        long now = FcLink.now();
        sticks.frame(frame(1700, 1950, 1990, 1600, 2000, 2000, 2000, 2000), 8, now);
        Waits.waitFor(() -> rover.lastOverride() != null && rover.lastOverride().chan1_raw == 1700, 3000, "the frame on the wire");
        int[] f = FakeArduRover.fields(rover.lastOverride());
        assertEquals(1700, f[0], "steering on RCMAP_ROLL's channel 1");
        assertEquals(1600, f[1], "throttle on RCMAP_THROTTLE's channel 2");
        for (int c = 3; c <= 18; c++) assertEquals(0xFFFF, f[c - 1], "channel " + c + " left alone (UINT16_MAX), never 0");
        for (msg_rc_channels_override o : rover.overrides()) {
            int[] all = FakeArduRover.fields(o);
            for (int c = 3; c <= 18; c++) assertEquals(0xFFFF, all[c - 1], "never a pilot value on " + c);
        }
        assertEquals(0, rover.badStickFields.get());
    }

    @Test
    void nothingIsSentUntilBothStickChannelsAreKnown() throws Exception {
        rover = new FakeArduRover();
        rover.answerParams = false;
        RoverLock lock = new RoverLock(state);
        lock.set(false);
        fc = new FcLink(rover, lock).start();
        sticks = new RoverSticks(fc, new RoverLinkLoss(), 4);
        Waits.waitFor(fc::alive, 3000, "the Pixhawk");
        for (int i = 0; i < 10; i++) {
            sticks.frame(frame(1500, 1500, 1500, 1500), 4, FcLink.now());
            sticks.tick(FcLink.now() + 1000L * i);
        }
        assertTrue(rover.overrides().isEmpty());
        rover.answerParams = true;
        Waits.waitFor(sticks::mapKnown, 4000, "the map read");
        sticks.tick(FcLink.now() + 100_000);
        Waits.waitFor(() -> !rover.overrides().isEmpty(), 3000, "overrides once the map is known");
    }

    @Test
    void neutralWhileDisarmedOrWithoutAFreshFrame() throws Exception {
        up(true);
        long now = FcLink.now();
        sticks.frame(frame(2000, 1500, 1500, 2000), 4, now);
        int[] f;
        synchronized (sticks) {
            f = sticks.fields(now);
        }
        assertEquals(1500, f[0], "disarmed: steering straight (no rudder-arming gesture)");
        assertEquals(1500, f[1], "disarmed: throttle stopped");
        armed();
        now = FcLink.now();
        sticks.frame(frame(2000, 1500, 1500, 2000), 4, now);
        synchronized (sticks) {
            f = sticks.fields(now);
            assertEquals(2000, f[0]);
            assertEquals(2000, f[1]);
            f = sticks.fields(now + RoverRules.LINK_LOST_MS);
        }
        assertEquals(1500, f[0], "a frame LINK_LOST_MS old: neutral");
        assertEquals(1500, f[1]);
    }

    @Test
    void throttleLimitAndInterlock() throws Exception {
        up(true);
        armed();
        sticks.limitPct(40);
        long now = FcLink.now();
        sticks.frame(frame(1500, 1500, 1500, 2000), 4, now);
        synchronized (sticks) {
            assertEquals(1700, sticks.fields(now)[1]);
        }
        sticks.frame(frame(1500, 1500, 1500, 1000), 4, now);
        synchronized (sticks) {
            assertEquals(1300, sticks.fields(now)[1], "reverse limited alike");
        }
        sticks.gate(t -> false);
        sticks.frame(frame(1600, 1500, 1500, 2000), 4, now);
        synchronized (sticks) {
            int[] f = sticks.fields(now);
            assertEquals(1500, f[1], "interlock: throttle neutral");
            assertEquals(1600, f[0], "steering never held");
        }
        assertTrue(sticks.throttleBlocked());
        sticks.gate(null);
        synchronized (sticks) {
            sticks.fields(now);
        }
        assertFalse(sticks.throttleBlocked());
    }

    private List<msg_command_long> arms(float p1) {
        return rover.commands(400).stream().filter(c -> c.param1 == p1).toList();
    }

    @Test
    void armIsRefusedOffCentreAndTakenCentredByCommandNeverByAChannel() throws Exception {
        up(true);
        long now = FcLink.now();
        sticks.frame(frame(1500, 1500, 1500, 1500, 1000), 5, now); // ARM off
        sticks.frame(frame(1700, 1500, 1500, 1500, 1900), 5, now); // ARM on, steering off-centre
        sticks.frame(frame(1500, 1500, 1500, 1500, 1900), 5, now); // centred now, but no new edge
        Thread.sleep(300);
        assertEquals(0, arms(1).size(), "off-centre: no ARM");
        assertEquals(1, sticks.armRefusedOffCentre());
        assertTrue(sticks.armHeld());
        sticks.frame(frame(1500, 1500, 1500, 1620, 1000), 5, now); // off again
        sticks.frame(frame(1500, 1500, 1500, 1620, 1900), 5, now); // on with throttle off-centre
        Thread.sleep(200);
        assertEquals(0, arms(1).size(), "throttle off-centre: no ARM");
        sticks.frame(frame(1500, 1500, 1500, 1500, 1000), 5, now);
        sticks.frame(frame(1530, 1500, 1500, 1500, 1900), 5, now); // steering within the centre band, the throttle at rest (round 4)
        Waits.waitFor(() -> arms(1).size() == 1, 3000, "ARM asked once");
        Waits.waitFor(() -> fc.armed(), 3000, "armed");
        assertEquals(1, sticks.armAsked());
        for (msg_rc_channels_override o : rover.overrides()) assertEquals(0xFFFF, o.chan5_raw, "the ARM switch never goes out as a channel");
        sticks.frame(frame(1500, 1500, 1500, 1500, 1000), 5, now); // off: DISARM, always
        Waits.waitFor(() -> arms(0).size() == 1, 3000, "DISARM");
        Waits.waitFor(() -> !fc.armed(), 3000, "disarmed");
    }

    @Test
    void aSessionsFirstFrameWithArmOnArmsNothing() throws Exception {
        up(true);
        long now = FcLink.now();
        sticks.newSession();
        sticks.frame(frame(1500, 1500, 1500, 1500, 2000), 5, now);
        sticks.frame(frame(1500, 1500, 1500, 1500, 2000), 5, now);
        Thread.sleep(300);
        assertEquals(0, arms(1).size());
        assertTrue(sticks.armHeld());
        sticks.frame(frame(1500, 1500, 1500, 1500, 1000), 5, now);
        sticks.frame(frame(1500, 1500, 1500, 1500, 2000), 5, now);
        Waits.waitFor(() -> arms(1).size() == 1, 3000, "ARM after the switch was seen off");
    }

    @Test
    void lockedNoArmAndNoOverrideGoesOut() throws Exception {
        up(false);
        long now = FcLink.now();
        sticks.frame(frame(1500, 1500, 1500, 1500, 1000), 5, now);
        sticks.frame(frame(1500, 1500, 1500, 1500, 1900), 5, now);
        for (int i = 0; i < 5; i++) sticks.tick(FcLink.now() + 200L * (i + 1));
        Thread.sleep(300);
        assertEquals(0, arms(1).size());
        assertTrue(rover.overrides().isEmpty());
        assertTrue(fc.refusedByLock() >= 1, "the ARM refused (no frame is even built while locked)");
    }

    @Test
    void aSteadyStreamWithoutPilotFrames() throws Exception {
        up(true);
        int before = rover.overrides().size();
        long end = FcLink.now() + 1000;
        while (FcLink.now() < end) {
            sticks.tick(FcLink.now());
            Thread.sleep(20);
        }
        int n = rover.overrides().size() - before;
        assertTrue(n >= 10 && n <= 14, "10 a second or more: " + n);
        msg_rc_channels_override o = rover.lastOverride();
        assertEquals(1500, o.chan1_raw);
        assertEquals(1500, o.chan2_raw);
    }
}
