package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.common.msg_command_long;
import com.MAVLink.common.msg_gimbal_manager_set_pitchyaw;
import com.MAVLink.common.msg_param_set;
import com.MAVLink.common.msg_param_value;
import com.MAVLink.common.msg_rc_channels_override;
import com.MAVLink.minimal.msg_heartbeat;
import de.droiddrone.common.FcCommand;
import de.droiddrone.common.MavTunnel;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.testing.Waits;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The independent review's holes (round 5), one test each - each failed before its fix. */
class RoverReviewTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    @TempDir
    Path state;
    private FakeArduRover rover;
    private RoverPi pi;
    private RawPc pc, other;

    @AfterEach
    void down() {
        if (pc != null) pc.close();
        if (other != null) other.close();
        if (pi != null) pi.close();
        if (rover != null) rover.close();
    }

    private RoverPi.Options options() throws Exception {
        Files.writeString(state.resolve(RoverLock.FILE), "unlocked");
        Files.writeString(state.resolve(RoverPi.LIMIT_FILE), "100");
        RoverPi.Options o = new RoverPi.Options();
        o.bind = LOOP;
        o.allowAnyNetwork = true;
        o.port = 0;
        o.key = "k";
        o.stateDir = state;
        o.outputs = null;
        return o;
    }

    private void up(RoverPi.Options o) throws Exception {
        pi = new RoverPi(o, rover).start();
        Waits.waitFor(() -> pi.fcLink().alive() && pi.sticks().mapKnown(), 5000, "the map");
    }

    private RawPc pilot(InetAddress from) throws Exception {
        RawPc p = new RawPc(new InetSocketAddress(LOOP, pi.link().localPort()), from, "k");
        long end = FcLink.now() + 5000;
        while (!(pi.link().roverAware() && pi.link().pilot() != null && pi.link().pilot().getPort() == p.port()) && FcLink.now() < end) {
            if (!(pi.link().inSession() && pi.link().pilot().getPort() == p.port())) p.connect();
            Thread.sleep(60);
            p.hello(RoverWire.VERSION);
            Thread.sleep(60);
        }
        assertTrue(pi.link().roverAware());
        return p;
    }

    private void drive(RawPc p, int steer, int throttle, int arm, long ms) throws Exception {
        long end = FcLink.now() + ms;
        do {
            p.sticks(steer, 1500, 1500, throttle, arm, 1500, 1500, 1500);
            Thread.sleep(20);
        } while (FcLink.now() < end);
    }

    private void armed() throws Exception {
        rover.armed = true;
        rover.heartbeat();
        Waits.waitFor(() -> pi.fcLink().armed(), 3000, "armed");
    }

    private static byte[] paramSet(String name, float v) {
        msg_param_set m = new msg_param_set();
        byte[] id = new byte[16];
        byte[] b = name.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(b, 0, id, 0, b.length);
        m.param_id = id;
        m.param_value = v;
        m.target_system = 1;
        m.target_component = 1;
        m.isMavlink2 = true;
        m.sysid = 255;
        m.compid = 190;
        return m.pack().encodePacket();
    }

    private static byte[] tunnel(byte[] frame) {
        return frame;
    }

    private long paramSets() {
        return rover.sent(23).size();
    }

    // ------------------------------------------------------------------ 1. parameter writes

    @Test
    void item1_tunnelParamWritesAreRefusedArmedAndTheDenyListAlways() throws Exception {
        rover = new FakeArduRover();
        up(options());
        pc = pilot(LOOP);
        armed();
        pc.raw(withId(MavTunnel.PACKET, paramSet("CRUISE_SPEED", 3)));
        Thread.sleep(400);
        assertEquals(0, paramSets(), "armed: no parameter write");
        rover.armed = false;
        rover.heartbeat();
        Waits.waitFor(() -> pi.fcLink().disarmedKnown(), 3000, "disarmed");
        for (String deny : new String[]{"RCMAP_THROTTLE", "RC2_REVERSED", "MODE_CH", "MODE3", "FS_ACTION", "RC_FS_TIMEOUT",
                "ARMING_RUDDER", "MAV_GCS_SYSID", "SERVO2_FUNCTION", "SERVO3_MIN", "BATT_FS_LOW_ACT", "BRD_SAFETY_DEFLT", "SCR_ENABLE"}) {
            pc.raw(withId(MavTunnel.PACKET, paramSet(deny, 3)));
        }
        Thread.sleep(400);
        assertEquals(0, paramSets(), "the deny-list: never, armed or not");
        pc.raw(withId(MavTunnel.PACKET, paramSet("CRUISE_SPEED", 3)));
        Waits.waitFor(() -> paramSets() == 1, 2000, "disarmed: an ordinary parameter passes");
        pc.raw(withId(MavTunnel.PACKET, new msg_command_long(1, 3, 0, 0, 0, 0, 0, 180, (short) 1, (short) 1, (short) 0, 255, 190, true).pack().encodePacket()));
        Thread.sleep(300);
        assertTrue(rover.commands(180).isEmpty(), "DO_SET_PARAMETER (by index): never");
    }

    @Test
    void item1_theStickMapIsFrozenAChangedMapStopsTheRover() throws Exception {
        rover = new FakeArduRover();
        up(options());
        pc = pilot(LOOP);
        armed();
        drive(pc, 1500, 1500, 1000, 300);
        drive(pc, 1500, 1700, 1000, 300);
        Waits.waitFor(() -> rover.lastOverride().chan2_raw == 1700, 2000, "driving on ch2");
        // the Pixhawk says RCMAP_THROTTLE is 3 now (a PARAM_SET from elsewhere; ArduPilot keeps RC2 until it reboots)
        byte[] id = new byte[16];
        System.arraycopy("RCMAP_THROTTLE".getBytes(StandardCharsets.US_ASCII), 0, id, 0, 14);
        rover.params.put("RCMAP_THROTTLE", 3f);
        rover.out(new msg_param_value(3f, 10, 0, id, (short) 9, FakeArduRover.SYSID, 1, true).pack());
        drive(pc, 1500, 1700, 1000, 600);
        msg_rc_channels_override o = rover.lastOverride();
        assertEquals(1500, o.chan2_raw, "the old throttle channel neutral, never left at 1700");
        assertEquals(0xFFFF, o.chan3_raw, "nothing on the front diff's toggle channel");
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_HOLD, 3000, "HOLD");
        assertTrue(pi.sticks().mapChanged());
    }

    // ------------------------------------------------------------------ 2. late frames

    @Test
    void item2_aStreamOfLateFramesEndsInHold() throws Exception {
        rover = new FakeArduRover();
        up(options());
        pc = pilot(LOOP);
        armed();
        int seq = 1;
        long end = FcLink.now() + 600;
        while (FcLink.now() < end) { // on time: the best transit
            pc.sticksTimed(seq++, (int) FcLink.now(), 1500, 1500);
            Thread.sleep(20);
        }
        end = FcLink.now() + 2500;
        while (FcLink.now() < end) { // a queue: every frame 2 s old, still coming steadily, throttle up
            pc.sticksTimed(seq++, (int) (FcLink.now() - 2000), 1500, 1700);
            Thread.sleep(20);
        }
        assertTrue(pi.link().lateFrames() > 50, "dropped: " + pi.link().lateFrames());
        assertEquals(RoverRules.MODE_HOLD, rover.mode, "the late stream ended in the link-loss HOLD");
        assertTrue(rover.overrides().stream().noneMatch(x -> x.chan2_raw == 1700), "never drove on a 2 s old frame");
    }

    // ------------------------------------------------------------------ 4. modes

    @Test
    void item4_aFractionalModeThroughTheTunnelIsRefused() throws Exception {
        rover = new FakeArduRover();
        rover.mode = RoverRules.MODE_MANUAL;
        up(options());
        pc = pilot(LOOP);
        pc.raw(withId(MavTunnel.PACKET, new msg_command_long(1, 3.7f, 0, 0, 0, 0, 0, 176, (short) 1, (short) 1, (short) 0, 255, 190, true).pack().encodePacket()));
        pc.raw(withId(MavTunnel.PACKET, new msg_command_long(0, 4, 0, 0, 0, 0, 0, 176, (short) 1, (short) 1, (short) 0, 255, 190, true).pack().encodePacket()));
        Thread.sleep(400);
        assertTrue(rover.commands(176).isEmpty(), "3.7, and a mode without the custom-mode bit: refused");
    }

    @Test
    void item4_sticksOnlyInManualAndCentredOnceAfterAChangeIntoIt() throws Exception {
        rover = new FakeArduRover();
        rover.mode = RoverRules.MODE_HOLD;
        up(options());
        pc = pilot(LOOP);
        armed();
        drive(pc, 1600, 1700, 1000, 400);
        assertEquals(1500, rover.lastOverride().chan2_raw, "HOLD: neutral");
        rover.mode = RoverRules.MODE_MANUAL; // changed into MANUAL by something else, the sticks off centre
        rover.heartbeat();
        drive(pc, 1600, 1700, 1000, 500);
        assertEquals(1500, rover.lastOverride().chan2_raw, "after a change into MANUAL: neutral until one centred frame");
        drive(pc, 1500, 1500, 1000, 100);
        drive(pc, 1600, 1700, 1000, 300);
        assertEquals(1700, rover.lastOverride().chan2_raw);
    }

    // ------------------------------------------------------------------ 5. take-over through a watcher

    @Test
    void item5_aWatcherOnThePilotsComputerOpensNoDoor() throws Exception {
        rover = new FakeArduRover();
        up(options());
        pc = pilot(LOOP);
        armed();
        drive(pc, 1500, 1500, 1000, 300);
        int pilotPort = pc.port();
        pc.close(); // A goes silent
        pc = null;
        Thread.sleep(2300);
        RawPc released = new RawPc(new InetSocketAddress(LOOP, pi.link().localPort()), LOOP, "k"); // A's computer, another port
        long end = FcLink.now() + 2000;
        while (!(pi.link().inSession() && pi.link().pilot().getPort() == released.port()) && FcLink.now() < end) {
            released.connect();
            Thread.sleep(100);
        }
        other = new RawPc(new InetSocketAddress(LOOP, pi.link().localPort()), InetAddress.getByAddress(new byte[]{127, 0, 0, 2}), "k");
        assertTrue(pi.link().inSession() && pi.link().pilot().getPort() == released.port(), "the released app watches");
        end = FcLink.now() + 3000;
        while (FcLink.now() < end) {
            other.connect();
            other.hello(RoverWire.VERSION);
            Thread.sleep(100);
        }
        assertFalse(pi.link().inSession() && pi.link().pilot().getAddress().equals(other.socket.getLocalAddress()),
                "another PC never takes an ARMED rover through a watcher's session");
        released.close();
        assertNotEquals(pilotPort, -1);
    }

    // ------------------------------------------------------------------ 6. ordering

    @Test
    void item6_aLateOlderSetNeverRunsAndAHelloRepeatNeverRepeatsASet() throws Exception {
        rover = new FakeArduRover();
        up(options());
        AtomicInteger presses = new AtomicInteger();
        pi.auxPort((item, value, now) -> {
            presses.incrementAndGet();
            return RoverWire.RESULT_DONE;
        });
        pc = pilot(LOOP);
        pc.set(10, RoverWire.SET_THROTTLE_LIMIT, 30);
        Waits.waitFor(() -> pi.sticks().limitPct() == 30, 2000, "SET 10");
        pc.set(9, RoverWire.SET_THROTTLE_LIMIT, 100); // a late copy of an older SET
        Thread.sleep(300);
        assertEquals(30, pi.sticks().limitPct(), "the older SET never runs");
        pc.set(11, RoverWire.LIGHTS, 1);
        pc.hello(RoverWire.VERSION);
        pc.set(11, RoverWire.LIGHTS, 1);
        Thread.sleep(300);
        assertEquals(1, presses.get(), "a hello between a SET's copies: once");
    }

    @Test
    void item6_aLateManualAfterHoldIsRefused() throws Exception {
        rover = new FakeArduRover();
        rover.mode = RoverRules.MODE_HOLD;
        up(options());
        pc = pilot(LOOP);
        armed();
        drive(pc, 1500, 1500, 1000, 300);
        pc.raw(FcCommand.mode(RoverRules.MODE_HOLD));
        pc.raw(FcCommand.mode(RoverRules.MODE_MANUAL)); // the second copy of an earlier GO, late
        drive(pc, 1500, 1500, 1000, 300);
        assertEquals(RoverRules.MODE_HOLD, rover.mode);
    }

    // ------------------------------------------------------------------ 7. ARM only in MANUAL or HOLD

    @Test
    void item7_armOnlyInManualOrHold() throws Exception {
        rover = new FakeArduRover();
        rover.mode = RoverRules.MODE_AUTO;
        up(options());
        pc = pilot(LOOP);
        drive(pc, 1500, 1500, 1000, 200);
        drive(pc, 1500, 1500, 2000, 400);
        assertTrue(rover.commands(400).stream().noneMatch(c -> c.param1 == 1f), "no ARM in AUTO");
        assertTrue(pi.sticks().armRefusedMode() >= 1);
    }

    // ------------------------------------------------------------------ 8. only our ground vehicle

    @Test
    void item8_anotherVehicleAfterAGapIsNotTaken() throws Exception {
        rover = new FakeArduRover();
        up(options());
        int sys = pi.fcLink().fcSysId();
        rover.silent = true;
        Waits.waitFor(() -> !pi.fcLink().alive(), 5000, "gone");
        rover.silent = false;
        rover.heartbeatMs = 100_000; // only what the test sends
        for (int i = 0; i < 5; i++) {
            rover.out(new msg_heartbeat(0, (short) 2, (short) 3, (short) 129, (short) 4, (short) 3, 7, 1, true).pack()); // a copter, sysid 7
            Thread.sleep(100);
        }
        assertEquals(sys, pi.fcLink().fcSysId());
        assertEquals(RoverRules.MAV_TYPE_GROUND_ROVER, pi.fcLink().mavType(), "a copter's heartbeat is not our rover");
        assertFalse(pi.fcLink().armed(), "its ARMED word is not ours");
    }

    // ------------------------------------------------------------------ 9. unlock only known disarmed; disarm always tried

    @Test
    void item9_unlockOnlyKnownDisarmed() throws Exception {
        rover = new FakeArduRover();
        RoverPi.Options o = options();
        Files.writeString(state.resolve(RoverLock.FILE), "locked");
        up(o);
        pc = pilot(LOOP);
        rover.armed = true;
        rover.silent = true; // armed, then nothing heard: not known disarmed
        Waits.waitFor(() -> !pi.fcLink().alive(), 5000, "stale");
        pc.set(20, RoverWire.SET_LOCK, 0);
        Thread.sleep(400);
        assertTrue(pi.lock().locked(), "never unlocked unless known disarmed");
        pc.set(21, RoverWire.SET_DISARM, 1);
        Thread.sleep(300);
        rover.silent = false;
        assertFalse(rover.sent(76).stream().map(msg_command_long::new).noneMatch(c -> c.command == 400 && c.param1 == 0f),
                "the disarm was sent even with the link stale");
    }

    // ------------------------------------------------------------------ 11. the gimbal's stop passes the lock

    @Test
    void item11_aGimbalStopPassesTheLockAMoveDoesNot() {
        msg_gimbal_manager_set_pitchyaw stop = new msg_gimbal_manager_set_pitchyaw(0, Float.NaN, Float.NaN, 0f, 0f, (short) 1, (short) 1, (short) 0);
        stop.isMavlink2 = true;
        msg_gimbal_manager_set_pitchyaw move = new msg_gimbal_manager_set_pitchyaw(0, Float.NaN, Float.NaN, 0f, 0.3f, (short) 1, (short) 1, (short) 0);
        move.isMavlink2 = true;
        assertTrue(LockRule.allowedWhileLocked(stop.pack()));
        assertFalse(LockRule.allowedWhileLocked(move.pack()));
        assertTrue(LockRule.allowedWhileLocked(new msg_command_long(1, 0, 0, 0, 0, 0, 0, 531, (short) 1, (short) 1, (short) 0, 255, 1, true).pack()));
        assertFalse(LockRule.allowedWhileLocked(new msg_command_long(1, 1, 0, 0, 0, 0, 0, 531, (short) 1, (short) 1, (short) 0, 255, 1, true).pack()));
    }

    // ------------------------------------------------------------------ 12. outputs, the network, a new session

    @Test
    void item12_aNonTailnetBindNeedsTheTestFlag() throws Exception {
        rover = new FakeArduRover();
        RoverPi.Options o = options();
        o.allowAnyNetwork = false;
        assertThrows(IllegalArgumentException.class, () -> new RoverPi(o, rover));
    }

    @Test
    void item12_outputsOnlyWithTheirChannelsOptionsClear() throws Exception {
        rover = new FakeArduRover();
        rover.params.put("RC4_OPTION", 41f); // something on the rear diff's channel
        RoverPi.Options o = options();
        o.outputs = de.droiddrone.rover.pi.outputs.OutputsConfig.defaults();
        up(o);
        Waits.waitFor(() -> pi.throttleWhy().contains("refused"), 3000, "the outputs part refused: " + pi.throttleWhy());
    }

    @Test
    void item12_aNewSessionForgetsTheOldSticks() throws Exception {
        rover = new FakeArduRover();
        up(options());
        pc = pilot(LOOP);
        drive(pc, 1600, 1700, 1000, 300);
        pi.sticks().newSession();
        assertEquals(0, pi.sticks().lastFrameAt());
        assertArrayEquals(new int[]{1500, 1500}, pi.sticks().pilotSticks());
    }

    // ------------------------------------------------------------------ the default name

    @Test
    void aRoverWithNoNameAnswersRoverNew() throws Exception {
        rover = new FakeArduRover();
        RoverPi.Options o = options();
        o.name = "";
        up(o);
        assertEquals("RoverNew", pi.name());
    }

    static byte[] withId(byte id, byte[] payload) {
        byte[] d = new byte[payload.length + 1];
        d[0] = id;
        System.arraycopy(payload, 0, d, 1, payload.length);
        return d;
    }
}
