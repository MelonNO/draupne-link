package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import com.MAVLink.common.msg_command_long;
import com.MAVLink.common.msg_rc_channels_override;
import de.droiddrone.common.FcCommand;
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
 * What the simulator and the real rover showed the frames must respect: the channels' own senses (RCn_REVERSED), never
 * 0 on steering or throttle, a mode the sticks drive only with them centred, a last neutral frame at the end, no late
 * frames.
 */
class RoverSafetyTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    @TempDir
    Path state;
    private FakeArduRover rover;
    private RoverPi pi;
    private RawPc pc;

    private void up(boolean unlocked) throws Exception {
        if (unlocked) Files.writeString(state.resolve(RoverLock.FILE), "unlocked");
        RoverPi.Options o = new RoverPi.Options();
        o.bind = LOOP;
        o.allowAnyNetwork = true; // loopback: tests and the bench only
        o.port = 0;
        o.key = "k";
        o.stateDir = state;
        o.outputs = null; // the switched outputs: RoverPiPartsTest
        java.nio.file.Files.writeString(state.resolve(RoverPi.LIMIT_FILE), "100"); // full travel: the tests' figures
        pi = new RoverPi(o, rover).start();
    }

    @AfterEach
    void down() {
        if (pc != null) pc.close();
        if (pi != null) pi.close();
        if (rover != null) {
            assertEquals(0, rover.badStickFields.get(), "an override frame with steering or throttle outside 1000..2000 (0 above all)");
            rover.close();
        }
    }

    private void pilot() throws Exception {
        pc = new RawPc(new InetSocketAddress(LOOP, pi.link().localPort()), LOOP, "k");
        long end = FcLink.now() + 5000;
        while (!pi.link().roverAware() && FcLink.now() < end) {
            if (!pi.link().inSession()) pc.connect();
            Thread.sleep(60);
            pc.hello(RoverWire.VERSION);
            Thread.sleep(60);
        }
        assertTrue(pi.link().roverAware());
    }

    private void drive(int steer, int throttle, int arm, long ms) throws Exception {
        long end = FcLink.now() + ms;
        do {
            pc.sticks(steer, 1500, 1500, throttle, arm, 1500, 1500, 1500);
            Thread.sleep(20);
        } while (FcLink.now() < end);
    }

    private void armed() throws Exception {
        rover.armed = true;
        rover.heartbeat();
        Waits.waitFor(() -> pi.fcLink().armed(), 3000, "armed");
    }

    @Test
    void reversedChannelsAreMirroredAfterTheLimitBothSenses() throws Exception {
        rover = new FakeArduRover();
        rover.params.put("RC1_REVERSED", 1f); // steering reversed, throttle not
        up(true);
        Waits.waitFor(() -> pi.sticks().mapKnown(), 5000, "the map and the senses");
        armed();
        pilot();
        drive(1700, 1600, 1000, 300);
        Waits.waitFor(() -> rover.lastOverride().chan1_raw == 1300 && rover.lastOverride().chan2_raw == 1600, 2000,
                "steering right = 1300 on a reversed channel, throttle as it is");
        rover.params.put("RC2_REVERSED", 1f);
        rover.params.put("RC1_REVERSED", 0f);
        // read anew when the Pixhawk comes back (it rebooted): silent past FcLink.FRESH_MS, then the other senses
        rover.silent = true;
        Waits.waitFor(() -> !pi.fcLink().alive(), FcLink.FRESH_MS + 2000, "the Pixhawk gone");
        rover.silent = false;
        pi.sticks().limitPct(40);
        Waits.waitFor(() -> pi.fcLink().armed() && pi.sticks().mapKnown(), 5000, "back, its senses read anew");
        drive(1700, 2000, 1000, 300);
        Waits.waitFor(() -> rover.lastOverride().chan1_raw == 1700 && rover.lastOverride().chan2_raw == 1300, 2000,
                "throttle limited to 1700 first, then mirrored to 1300");
        drive(1500, 1500, 1000, 200);
        Waits.waitFor(() -> rover.lastOverride().chan1_raw == 1500 && rover.lastOverride().chan2_raw == 1500, 2000, "neutral is neutral both ways");
    }

    @Test
    void noSticksUntilBothSensesAreKnown() throws Exception {
        rover = new FakeArduRover();
        rover.params.remove("RC2_REVERSED");
        up(true);
        Waits.waitFor(() -> pi.fcLink().alive() && pi.fcLink().param("RC1_REVERSED") != null, 5000, "the Pixhawk, RC1 read");
        Thread.sleep(500);
        assertTrue(rover.overrides().isEmpty(), "RC2_REVERSED not known: nothing");
        rover.params.put("RC2_REVERSED", 0f);
        Waits.waitFor(() -> !rover.overrides().isEmpty(), 3000, "frames once it is known");
    }

    @Test
    void neverZeroOnSteeringOrThrottleOnAnyPath() throws Exception {
        rover = new FakeArduRover();
        up(false); // locked at the start: nothing
        Thread.sleep(400);
        assertTrue(rover.overrides().isEmpty());
        pi.lock().set(false); // the lock going off: neutral at once, before any arm
        Waits.waitFor(() -> rover.overrides().size() >= 3, 3000, "neutral frames once unlocked");
        msg_rc_channels_override first = rover.overrides().get(0);
        assertEquals(1500, first.chan1_raw);
        assertEquals(1500, first.chan2_raw);
        armed();
        pilot();
        pc.sticks(0, 0, 0, 0, 0); // a frame of nothing
        pc.sticks(0xFFFF, 1500, 1500, 0xFFFF, 1000); // "ignore" on the sticks
        pc.sticks(1500, 1500, 1500, 1500, 1000, 1500, 1500, 1500);
        drive(0, 0, 1000, 200);
        Waits.waitFor(() -> pi.sticks().frames() > 5, 2000, "the frames taken");
        assertEquals(1500, rover.lastOverride().chan1_raw, "an unknown stick value is the centre");
        assertEquals(1500, rover.lastOverride().chan2_raw);
        pi.throttleGate(t -> false);
        drive(1600, 1700, 1000, 200);
        assertEquals(1500, rover.lastOverride().chan2_raw, "blocked throttle: 1500, not 0");
        pi.throttleGate(null);
        drive(1600, 1700, 1000, 200);
        Waits.waitFor(() -> rover.lastOverride().chan2_raw == 1700, 2000, "driving");
        // link lost: neutral and HOLD, frames go on
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_HOLD, 3000, "HOLD");
        Waits.waitFor(() -> rover.lastOverride().chan2_raw == 1500, 200, "neutral with the HOLD");
        pi.lock().set(true);
        pi.lock().set(false);
        drive(1600, 1650, 1000, 300);
        // the end: one last neutral frame
        pi.close();
        assertEquals(1500, rover.lastOverride().chan1_raw, "the last frame: neutral");
        assertEquals(1500, rover.lastOverride().chan2_raw);
        for (msg_rc_channels_override o : rover.overrides()) {
            int[] f = FakeArduRover.fields(o);
            for (int c = 3; c <= 18; c++) assertEquals(0xFFFF, f[c - 1], "channel " + c + " left alone");
        }
        pi = null;
    }

    @Test
    void aStickModeOnlyWithTheSticksCentred() throws Exception {
        rover = new FakeArduRover();
        rover.mode = RoverRules.MODE_HOLD;
        up(true);
        Waits.waitFor(() -> pi.sticks().mapKnown(), 5000, "the map");
        armed();
        pilot();
        drive(1500, 1600, 1000, 200);
        pc.raw(FcCommand.mode(RoverRules.MODE_MANUAL));
        drive(1500, 1600, 1000, 300);
        assertTrue(rover.commands(176).stream().noneMatch(c -> Math.round(c.param2) == RoverRules.MODE_MANUAL), "MANUAL refused, throttle off centre");
        assertEquals(RoverRules.MODE_HOLD, rover.mode);
        for (int m : new int[]{RoverRules.MODE_AUTO, RoverRules.MODE_GUIDED, RoverRules.MODE_RTL, RoverRules.MODE_SMART_RTL,
                RoverRules.MODE_LOITER, RoverRules.MODE_FOLLOW, RoverRules.MODE_ACRO, RoverRules.MODE_STEERING}) {
            pc.raw(FcCommand.mode(m)); // no self-driving, no other stick mode in this build
        }
        pc.raw(FcCommand.simple(FcCommand.MISSION_START));
        drive(1500, 1500, 1000, 400);
        assertEquals(RoverRules.MODE_HOLD, rover.mode);
        assertTrue(rover.commands(176).isEmpty(), "none of them reached the Pixhawk");
        // no fresh frames: MANUAL refused even with the last frame centred (a pad back with a trigger pressed)
        Thread.sleep(RoverRules.LINK_LOST_MS + 200);
        pc.raw(FcCommand.mode(RoverRules.MODE_MANUAL));
        Thread.sleep(300);
        assertEquals(RoverRules.MODE_HOLD, rover.mode);
        assertTrue(rover.commands(176).stream().noneMatch(c -> Math.round(c.param2) == RoverRules.MODE_MANUAL));
        pc.raw(FcCommand.mode(RoverRules.MODE_HOLD));
        drive(1500, 1500, 1000, 300);
        Waits.waitFor(() -> rover.commands(176).stream().anyMatch(c -> Math.round(c.param2) == RoverRules.MODE_HOLD), 2000, "HOLD always");
        drive(1500, 1500, 1000, 900); // MANUAL within 1 s of the session's HOLD would be refused (a late GO copy)
        drive(1520, 1480, 1000, 200);
        pc.raw(FcCommand.mode(RoverRules.MODE_MANUAL));
        drive(1520, 1480, 1000, 200);
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_MANUAL, 2000, "MANUAL with the sticks centred");
        // ARM never changes the mode: armed in HOLD, it stays there (the PC sends the mode)
        assertTrue(rover.commands(176).stream().map(c -> Math.round(c.param2)).allMatch(m -> m == RoverRules.MODE_HOLD
                || m == RoverRules.MODE_MANUAL));
    }

    @Test
    void armedInHoldItStaysInHold() throws Exception {
        rover = new FakeArduRover();
        rover.mode = RoverRules.MODE_HOLD;
        up(true);
        Waits.waitFor(() -> pi.sticks().mapKnown() && !rover.overrides().isEmpty(), 5000, "neutral frames before any arm");
        pilot();
        drive(1500, 1500, 1000, 200);
        drive(1500, 1500, 2000, 300);
        Waits.waitFor(() -> rover.armed, 2000, "armed");
        msg_command_long arm = rover.commands(400).get(0);
        assertEquals(0f, arm.param2, "no force");
        // since round 4 the Pi gives an armed rover in HOLD to the driver once his frames have been fresh and centred
        // 0.5 s (the pilot's "Dont use stop"; here they were centred before the ARM already): MANUAL and nothing else,
        // the wheels still
        long end = FcLink.now() + 3000;
        while (rover.mode != RoverRules.MODE_MANUAL && FcLink.now() < end) drive(1500, 1500, 2000, 100);
        assertEquals(RoverRules.MODE_MANUAL, rover.mode, "MANUAL, the driver's");
        assertTrue(rover.commands(176).stream().allMatch(c -> Math.round(c.param2) == RoverRules.MODE_MANUAL));
        drive(1500, 1500, 2000, 300);
        assertEquals(1500, rover.lastOverride().chan2_raw, "the wheels still");
    }

    @Test
    void theFramesComeSteadilyNoneLate() throws Exception {
        rover = new FakeArduRover();
        up(true);
        Waits.waitFor(() -> pi.sticks().mapKnown() && rover.overrides().size() > 2, 5000, "frames");
        pi.sticks().takeWorstGapMs();
        Thread.sleep(2000);
        long worst = pi.sticks().takeWorstGapMs();
        assertTrue(worst > 0 && worst < RoverSticks.LATE_MS, "worst gap " + worst + " ms");
        assertEquals(0, pi.sticks().lateFrames());
    }
}
