package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import com.MAVLink.common.msg_rc_channels_override;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.outputs.OutputsConfig;
import de.droiddrone.testing.Waits;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The parts joined in the Pi program: the switched outputs and their interlock, the gimbal through the lock, SET_DISARM, the kept limit. */
class RoverPiPartsTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    @TempDir
    Path state;
    private FakeArduRover rover;
    private RoverPi pi;
    private RawPc pc;

    private void up(boolean unlocked, OutputsConfig outputs) throws Exception {
        if (unlocked) Files.writeString(state.resolve(RoverLock.FILE), "unlocked");
        Files.writeString(state.resolve(RoverPi.LIMIT_FILE), "100");
        RoverPi.Options o = new RoverPi.Options();
        o.bind = LOOP;
        o.allowAnyNetwork = true; // loopback: tests and the bench only
        o.port = 0;
        o.key = "k";
        o.stateDir = state;
        o.outputs = outputs;
        pi = new RoverPi(o, rover).start();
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
    }

    @AfterEach
    void down() {
        if (pc != null) pc.close();
        if (pi != null) pi.close();
        if (rover != null) {
            assertEquals(0, rover.badStickFields.get());
            rover.close();
        }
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
    void theOutputsTheirChannelsAndTheInterlock() throws Exception {
        rover = new FakeArduRover();
        rover.servo = new int[]{1500, 1500, 1100, 1100, 1100, 1100, 0, 0}; // diffs and lights at their off ends (output 6: no gear)
        up(true, OutputsConfig.defaults());
        armed();
        // the interlock's settle time counts from the first reading (and again after any gap past staleMs): on a loaded
        // PC, readings may come late - frames go on until it is free and its frame went out, however long that takes
        long until = FcLink.now() + 30_000;
        while (!(pi.throttleWhy().equals("throttle free") && rover.lastOverride() != null && rover.lastOverride().chan2_raw == 1600)
                && FcLink.now() < until) {
            drive(1500, 1600, 1000, 100);
        }
        assertEquals(1600, rover.lastOverride().chan2_raw, "throttle free, every output at an end: " + pi.throttleWhy());
        msg_rc_channels_override o = rover.lastOverride();
        int[] f = FakeArduRover.fields(o);
        // the rear diff is on RC4 = RCMAP_YAW: every output rests at 1500 (ArduRover arms only with yaw centred)
        assertEquals(1500, f[2], "RC3 front diff idle");
        assertEquals(1500, f[3], "RC4 rear diff idle: the yaw channel's centre");
        assertEquals(0xFFFF, f[5], "RC6: no gear since round 4 - never sent");
        assertEquals(1100, f[4], "RC5 lights: off from the first frame (the pass-through output reads 0 until driven)");
        assertEquals(0xFFFF, f[6]);
        assertEquals(0xFFFF, f[7], "RC8, the mode channel: never");
        RoverWire.State s = pi.state();
        assertArrayEquals(new int[]{RoverWire.POS_OFF, RoverWire.POS_OFF, RoverWire.POS_UNKNOWN, RoverWire.POS_OFF}, s.aux,
                "aux[2], the gear's: always unknown (round 4)");
        assertFalse(s.has(RoverWire.FLAG_THROTTLE_BLOCKED));
        // the rear diff between its ends: throttle neutral, the flag set (no gear since round 4)
        rover.servo = new int[]{1500, 1500, 1100, 1500, 1100, 1100, 0, 0};
        drive(1500, 1600, 1000, 800);
        Waits.waitFor(() -> rover.lastOverride().chan2_raw == 1500 && pi.state().has(RoverWire.FLAG_THROTTLE_BLOCKED), 3000, "blocked");
        assertEquals(RoverWire.POS_BETWEEN, pi.state().aux[RoverWire.REAR_DIFF]);
        assertEquals(RoverWire.POS_UNKNOWN, pi.state().aux[RoverWire.GEAR]);
        rover.servo = new int[]{1500, 1500, 1100, 1100, 1100, 1100, 0, 0};
        // the lights asked: their value in every frame from now on
        pc.set(1, RoverWire.LIGHTS, 1);
        drive(1500, 1600, 1000, 300);
        Waits.waitFor(() -> FakeArduRover.fields(rover.lastOverride())[4] == 1900, 2000, "RC5 1900");
        assertEquals(1, pi.state().lastSetSeq);
    }

    @Test
    void noOutputOnYawOrPitchTheConfiguredIdleStays() throws Exception {
        rover = new FakeArduRover();
        rover.servo = new int[]{1500, 1500, 1100, 1100, 1100, 1100, 0, 0};
        rover.params.put("RCMAP_YAW", 8f);
        up(true, OutputsConfig.defaults());
        armed();
        drive(1500, 1500, 1000, 600);
        Waits.waitFor(() -> FakeArduRover.fields(rover.lastOverride())[3] == 1000, 3000, "RC4 at the configured idle 1000");
    }

    @Test
    void anOutputOnTheThrottlesChannelStopsTheOutputsPartAndBlocksThrottle() throws Exception {
        rover = new FakeArduRover();
        rover.params.put("RCMAP_THROTTLE", 3f); // the front diff's channel
        rover.params.put("RC3_REVERSED", 0f);
        up(true, OutputsConfig.defaults());
        armed();
        drive(1500, 1600, 1000, 800);
        Waits.waitFor(() -> pi.state().has(RoverWire.FLAG_THROTTLE_BLOCKED), 3000, "blocked");
        int[] f = FakeArduRover.fields(rover.lastOverride());
        assertEquals(1500, f[2], "throttle on RC3: neutral");
        assertEquals(0xFFFF, f[3], "no output values at all");
        assertArrayEquals(new int[4], pi.state().aux, "aux unknown");
        pc.set(2, RoverWire.FRONT_DIFF, 1);
        Waits.waitFor(() -> pi.state().lastSetSeq == 2, 2000, "answered");
        assertEquals(RoverWire.RESULT_UNKNOWN_ITEM, pi.state().lastSetResult);
    }

    @Test
    void disarmFromAnyRoverAwareSessionLockedOrNot() throws Exception {
        rover = new FakeArduRover();
        up(false, null);
        armed();
        drive(1500, 1500, 1000, 200); // its ARM off: no edge to disarm with
        pc.set(3, RoverWire.SET_DISARM, 1);
        Waits.waitFor(() -> !rover.armed, 3000, "disarmed");
        Waits.waitFor(() -> pi.state().lastSetSeq == 3 && pi.state().lastSetResult == RoverWire.RESULT_DONE, 3000, "DONE");
        assertTrue(rover.commands(400).stream().allMatch(c -> c.param1 == 0f && c.param2 == 0f), "the plain disarm");
    }

    @Test
    void theGimbalOnlyWithAMountAndOnlyUnlocked() throws Exception {
        rover = new FakeArduRover();
        rover.params.put("MNT1_TYPE", 8f);
        rover.params.put("MNT1_YAW_MIN", -80f);
        rover.params.put("MNT1_YAW_MAX", 80f);
        rover.params.put("MNT1_PITCH_MIN", -90f);
        rover.params.put("MNT1_PITCH_MAX", 25f);
        up(false, null);
        Thread.sleep(500);
        assertTrue(rover.commands(1000).isEmpty(), "locked: no look-forward");
        assertTrue(pi.fcLink().refusedByLock(76) > 0, "the look-forward refused by the lock");
        RoverWire.Aim aim = new RoverWire.Aim();
        aim.yawRate = 50;
        sendAim(aim);
        Thread.sleep(300);
        assertTrue(rover.sent(287).isEmpty(), "locked: no aim");
        pc.set(4, RoverWire.SET_LOCK, 0);
        Waits.waitFor(() -> !pi.lock().locked(), 2000, "unlocked");
        Waits.waitFor(() -> !rover.commands(1000).isEmpty(), 3000, "the look-forward once unlocked");
        for (int i = 0; i < 5; i++) {
            sendAim(aim);
            Thread.sleep(60);
        }
        Waits.waitFor(() -> !rover.sent(287).isEmpty(), 2000, "the aim's rate (GIMBAL_MANAGER_SET_PITCHYAW)");
    }

    @Test
    void noMountNoGimbalCommands() throws Exception {
        rover = new FakeArduRover();
        rover.params.put("MNT1_TYPE", 0f);
        up(true, null);
        RoverWire.Aim aim = new RoverWire.Aim();
        aim.yawRate = 50;
        for (int i = 0; i < 5; i++) {
            sendAim(aim);
            Thread.sleep(60);
        }
        Thread.sleep(300);
        assertTrue(rover.commands(1000).isEmpty());
        assertTrue(rover.sent(287).isEmpty());
    }

    @Test
    void theThrottleLimitIsKept() throws Exception {
        Files.writeString(state.resolve(RoverPi.LIMIT_FILE), "70");
        assertEquals(70, RoverPi.readLimit(state));
        Files.delete(state.resolve(RoverPi.LIMIT_FILE));
        assertEquals(40, RoverPi.readLimit(state), "40 % with none kept");
    }

    private void sendAim(RoverWire.Aim a) throws Exception {
        byte[] p = a.encode();
        byte[] d = new byte[p.length + 1];
        d[0] = RoverWire.ROVER_AIM;
        System.arraycopy(p, 0, d, 1, p.length);
        pc.raw(d);
    }
}
