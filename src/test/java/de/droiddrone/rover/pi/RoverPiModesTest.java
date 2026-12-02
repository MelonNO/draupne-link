package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import com.MAVLink.common.msg_command_long;
import com.MAVLink.common.msg_mission_item_int;
import com.MAVLink.common.msg_mission_set_current;
import com.MAVLink.common.msg_set_position_target_global_int;
import de.droiddrone.common.FcCommand;
import de.droiddrone.common.MavTunnel;
import de.droiddrone.common.MissionBlock;
import de.droiddrone.common.MissionItem;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.outputs.OutputsConfig;
import de.droiddrone.testing.Waits;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The modes a PC may ask now (RoverRules.pilotMayAsk) and their rules on the Pi: SPEED (ACRO) as MANUAL plus the GPS;
 * GUIDED, AUTO, RTL, SMART_RTL only unlocked, from the rover-aware pilot with fresh frames, with a position and the
 * diffs and gear at an end; neutral sticks while the Pixhawk drives itself; no diff or gear change then; a route
 * uploaded and started; the tunnel's guided targets and speeds.
 */
class RoverPiModesTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    @TempDir
    Path state;
    private FakeArduRover rover;
    private MissionFakeWire wire;
    private RoverPi pi;
    private RawPc pc;

    private void up(boolean unlocked, OutputsConfig outputs) throws Exception {
        if (unlocked) Files.writeString(state.resolve(RoverLock.FILE), "unlocked");
        Files.writeString(state.resolve(RoverPi.LIMIT_FILE), "100");
        RoverPi.Options o = new RoverPi.Options();
        o.bind = LOOP;
        o.allowAnyNetwork = true;
        o.port = 0;
        o.key = "k";
        o.stateDir = state;
        o.outputs = outputs;
        wire = new MissionFakeWire(rover);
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
    }

    @AfterEach
    void down() {
        if (pc != null) pc.close();
        if (pi != null) pi.close();
        if (wire != null) wire.close();
        if (rover != null) {
            assertEquals(0, rover.badStickFields.get());
            rover.close();
        }
    }

    private void drive(int steer, int throttle, long ms) throws Exception {
        long end = FcLink.now() + ms;
        do {
            pc.sticks(steer, 1500, 1500, throttle, 1000, 1500, 1500, 1500);
            Thread.sleep(20);
        } while (FcLink.now() < end);
    }

    private void armedIn(int mode) throws Exception {
        rover.mode = mode;
        rover.armed = true;
        rover.heartbeat();
        Waits.waitFor(() -> pi.fcLink().armed() && pi.fcLink().mode() == mode, 3000, "armed in " + mode);
    }

    private long modeAsks(int mode) {
        return rover.commands(176).stream().filter(c -> Math.round(c.param2) == mode).count();
    }

    /** The mode asked by the mode bar, frames going on meanwhile. */
    private void ask(int mode) throws Exception {
        pc.raw(FcCommand.mode(mode));
        drive(1500, 1500, 300);
    }

    private void gps() throws Exception {
        wire.gps = true;
        Waits.waitFor(() -> pi.positionOk(), 3000, "a position");
    }

    @Test
    void speedAsManualPlusTheGps() throws Exception {
        rover = new FakeArduRover();
        up(true, null);
        armedIn(RoverRules.MODE_HOLD);
        drive(1500, 1500, 300);
        ask(RoverRules.MODE_ACRO);
        assertEquals(0, modeAsks(RoverRules.MODE_ACRO), "SPEED without the GPS");
        gps();
        drive(1500, 1600, 200);
        pc.raw(FcCommand.mode(RoverRules.MODE_ACRO));
        drive(1500, 1600, 300);
        assertEquals(0, modeAsks(RoverRules.MODE_ACRO), "SPEED with the throttle off centre");
        pc.raw(FcCommand.mode(RoverRules.MODE_HOLD));
        drive(1500, 1500, 200);
        pc.raw(FcCommand.mode(RoverRules.MODE_ACRO));
        drive(1500, 1500, 200);
        assertEquals(0, modeAsks(RoverRules.MODE_ACRO), "SPEED within 1 s of a STOP");
        drive(1500, 1500, 900);
        ask(RoverRules.MODE_ACRO);
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_ACRO, 2000, "SPEED with the GPS, centred, fresh");
        Waits.waitFor(() -> pi.fcLink().mode() == RoverRules.MODE_ACRO, 2000, "shown");
        drive(1600, 1700, 400);
        // the hand limit (10 km/h) as a share of SPEED's top speed (4 m/s): 1700 asks that share of 200 us
        int pct = pi.sticks().acroPct();
        assertEquals((int) Math.floor(100 * 100 / 36.0 * RoverDrive.CRUISE_SHARE / 4.0), pct);
        assertEquals(1500 + Math.round(200 * pct / 100f), rover.lastOverride().chan2_raw, "the sticks drive in SPEED");
        assertEquals(1600, rover.lastOverride().chan1_raw);
    }

    @Test
    void selfDrivingOnlyByItsRuleAndNeutralSticksInIt() throws Exception {
        rover = new FakeArduRover();
        up(true, null); // no outputs part: no diff rule
        armedIn(RoverRules.MODE_HOLD);
        drive(1500, 1500, 300);
        ask(RoverRules.MODE_GUIDED);
        assertEquals(0, modeAsks(RoverRules.MODE_GUIDED), "no position");
        gps();
        // no fresh frames: refused (the link-loss rule would HOLD it at once, and a later mode would be "ArduPilot's")
        Thread.sleep(RoverRules.LINK_LOST_MS + 300);
        pc.raw(FcCommand.mode(RoverRules.MODE_GUIDED));
        Thread.sleep(300);
        assertEquals(0, modeAsks(RoverRules.MODE_GUIDED), "no fresh frame");
        drive(1500, 1500, 300);
        pc.raw(FcCommand.mode(RoverRules.MODE_LOITER));
        drive(1500, 1500, 300);
        assertEquals(0, modeAsks(RoverRules.MODE_LOITER), "never a mode the rover doesn't take");
        drive(1500, 1500, 900); // past the HOLD guard of no HOLD (none asked) - and frames fresh
        ask(RoverRules.MODE_GUIDED);
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_GUIDED && pi.fcLink().mode() == RoverRules.MODE_GUIDED, 2000, "GUIDED");
        drive(1700, 1800, 400);
        assertEquals(1500, rover.lastOverride().chan1_raw, "neutral steering while it drives itself");
        assertEquals(1500, rover.lastOverride().chan2_raw, "neutral throttle while it drives itself");
        // locked: refused by the rule (the lock would refuse it anyway)
        pc.raw(FcCommand.mode(RoverRules.MODE_HOLD));
        drive(1500, 1500, 300);
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_HOLD, 2000, "HOLD");
        rover.armed = false;
        rover.heartbeat();
        Waits.waitFor(() -> pi.fcLink().disarmedKnown(), 2000, "disarmed");
        assertTrue(pi.lock().set(true));
        armedIn(RoverRules.MODE_HOLD);
        long before = modeAsks(RoverRules.MODE_RTL);
        drive(1500, 1500, 1000);
        assertNotNull(pi.modeRefused(RoverRules.MODE_RTL));
        assertTrue(pi.modeRefused(RoverRules.MODE_RTL).contains("LOCKED"));
        ask(RoverRules.MODE_RTL);
        assertEquals(before, modeAsks(RoverRules.MODE_RTL));
    }

    @Test
    void theDiffsAndGearAtAnEndOrNoSelfDrivingAndNoChangeWhileInIt() throws Exception {
        rover = new FakeArduRover();
        rover.groundspeed = 0;
        rover.servo = new int[]{1500, 1500, 1100, 1100, 1100, 1500, 0, 0}; // the gear between its ends
        up(true, OutputsConfig.defaults());
        armedIn(RoverRules.MODE_HOLD);
        gps();
        drive(1500, 1500, 1500);
        assertTrue(pi.modeRefused(RoverRules.MODE_AUTO).contains("not at an end"), pi.modeRefused(RoverRules.MODE_AUTO));
        ask(RoverRules.MODE_AUTO);
        assertEquals(0, modeAsks(RoverRules.MODE_AUTO));
        RoverDriveWire.State d = pi.driveState(FcLink.now());
        assertFalse(d.has(RoverDriveWire.FLAG_OUTPUTS_OK));
        assertTrue(d.has(RoverDriveWire.FLAG_POSITION_OK));
        // every output at an end, settled, and a route this Pi sent and read back (review 3, 1a): AUTO goes
        for (byte[] part : MissionBlock.packets(11, 0, List.of(MissionItem.at(0, MissionItem.NAV_WAYPOINT, 60.0, 10.0, 0),
                MissionItem.at(1, MissionItem.NAV_WAYPOINT, 60.0001, 10.0001, 0)))) pc.raw(part);
        Waits.waitFor(() -> wire.route.size() == 2, 5000, "the route on the Pixhawk");
        rover.servo = new int[]{1500, 1500, 1100, 1100, 1100, 1100, 0, 0};
        long until = FcLink.now() + 20_000;
        while (pi.modeRefused(RoverRules.MODE_AUTO) != null && FcLink.now() < until) drive(1500, 1500, 100);
        assertNull(pi.modeRefused(RoverRules.MODE_AUTO));
        ask(RoverRules.MODE_AUTO);
        Waits.waitFor(() -> pi.fcLink().mode() == RoverRules.MODE_AUTO, 2000, "AUTO");
        // a diff or the gear while it drives itself: REFUSED_MODE; the lights: taken
        pc.set(1, RoverWire.FRONT_DIFF, 1);
        Waits.waitFor(() -> pc.last() != null && pc.last().lastSetSeq == 1, 3000, "answered");
        assertEquals(RoverWire.RESULT_REFUSED_MODE, pc.last().lastSetResult);
        pc.set(2, RoverWire.GEAR, 1);
        Waits.waitFor(() -> pc.last().lastSetSeq == 2, 3000, "answered");
        assertEquals(RoverWire.RESULT_REFUSED_MODE, pc.last().lastSetResult);
        pc.set(3, RoverWire.LIGHTS, 1);
        Waits.waitFor(() -> pc.last().lastSetSeq == 3, 3000, "answered");
        assertNotEquals(RoverWire.RESULT_REFUSED_MODE, pc.last().lastSetResult, "the lights may");
    }

    @Test
    void aRouteUploadedCappedAndStarted() throws Exception {
        rover = new FakeArduRover();
        up(true, null);
        armedIn(RoverRules.MODE_HOLD);
        gps();
        List<MissionItem> items = List.of(
                MissionItem.at(0, MissionItem.NAV_WAYPOINT, 60.0, 10.0, 0),
                new MissionItem(1, 2, 178, true, 1, 10f, -1, 0, 0, 0, 0), // DO_CHANGE_SPEED 10 m/s: above 6 km/h
                MissionItem.at(2, MissionItem.NAV_WAYPOINT, 60.0001, 10.0001, 0));
        for (byte[] part : MissionBlock.packets(7, 0, items)) pc.raw(part);
        Waits.waitFor(() -> wire.route.size() == 3, 5000, "the route on the Pixhawk");
        msg_mission_item_int speed = wire.route.get(1);
        assertEquals(178, speed.command);
        assertEquals(6 / 3.6 * RoverDrive.CRUISE_SHARE, speed.param2, 1e-3, "capped at the self-driving speed (85 % of the limit)");
        // START: from the first item, AUTO
        drive(1500, 1500, 300);
        pc.raw(FcCommand.simple(FcCommand.MISSION_START));
        drive(1500, 1500, 300);
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_AUTO, 2000, "AUTO");
        assertFalse(rover.sent(msg_mission_set_current.MAVLINK_MSG_ID_MISSION_SET_CURRENT).isEmpty(), "from its first item");
        assertEquals(1, new msg_mission_set_current(rover.sent(msg_mission_set_current.MAVLINK_MSG_ID_MISSION_SET_CURRENT).get(0)).seq);
        // a route with a servo item: refused whole
        int before = wire.route.size();
        List<MissionItem> servo = List.of(MissionItem.at(0, MissionItem.NAV_WAYPOINT, 60.0, 10.0, 0),
                new MissionItem(1, 2, 183, true, 3, 1900, 0, 0, 0, 0, 0));
        for (byte[] part : MissionBlock.packets(8, 0, servo)) pc.raw(part);
        Thread.sleep(800);
        assertEquals(before, wire.route.size());
        assertEquals(178, wire.route.get(1).command, "the old route stays");
    }

    @Test
    void aRouteNeverWhileLockedAndStartRefusedWithoutItsRule() throws Exception {
        rover = new FakeArduRover();
        up(false, null);
        armedIn(RoverRules.MODE_HOLD);
        gps();
        List<MissionItem> items = List.of(MissionItem.at(0, MissionItem.NAV_WAYPOINT, 60.0, 10.0, 0),
                MissionItem.at(1, MissionItem.NAV_WAYPOINT, 60.0001, 10.0001, 0));
        for (byte[] part : MissionBlock.packets(3, 0, items)) pc.raw(part);
        drive(1500, 1500, 800);
        assertTrue(wire.route.isEmpty(), "locked: no route goes");
        assertTrue(rover.sent(44).isEmpty(), "not even its count");
        pc.raw(FcCommand.simple(FcCommand.MISSION_START));
        drive(1500, 1500, 300);
        assertEquals(0, modeAsks(RoverRules.MODE_AUTO));
    }

    @Test
    void theTunnelsGuidedTargetsAndSpeeds() throws Exception {
        rover = new FakeArduRover();
        up(true, null);
        armedIn(RoverRules.MODE_GUIDED);
        gps();
        drive(1500, 1500, 1200);
        // a position target: passes; a velocity target: never
        tunnel(new msg_set_position_target_global_int(0, 600_001_000, 100_001_000, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xFF8, (short) 1, (short) 1, (short) 6,
                255, 190, true).pack().encodePacket());
        tunnel(new msg_set_position_target_global_int(0, 0, 0, 0, 3f, 0, 0, 0, 0, 0, 0, 0, 0xFC7, (short) 1, (short) 1, (short) 6,
                255, 190, true).pack().encodePacket());
        drive(1500, 1500, 400);
        List<msg_set_position_target_global_int> t = rover.sent(86).stream().map(msg_set_position_target_global_int::new).toList();
        assertEquals(1, t.size(), "only the position target");
        assertEquals(600_001_000, t.get(0).lat_int);
        // DO_CHANGE_SPEED 10 m/s: capped (the Pi sends its own at the limit on every change into self-driving too)
        int speedsBefore = rover.commands(178).size();
        tunnel(new msg_command_long(0, 10f, -1, 0, 0, 0, 0, 178, (short) 1, (short) 1, (short) 0, 255, 190, true).pack().encodePacket());
        // DO_REPOSITION at 8 m/s: capped
        tunnel(new msg_command_long(8f, 1, 0, 0, 60.0002f, 10.0002f, 0, 192, (short) 1, (short) 1, (short) 0, 255, 190, true).pack().encodePacket());
        drive(1500, 1500, 400);
        List<msg_command_long> speeds = rover.commands(178);
        assertTrue(speeds.size() > speedsBefore, "the tunnel's went");
        for (msg_command_long c : speeds) assertEquals(6 / 3.6 * RoverDrive.CRUISE_SHARE, c.param2, 1e-3, "every speed at the self-driving speed");
        List<msg_command_long> repo = rover.commands(192);
        assertEquals(1, repo.size());
        assertEquals(6 / 3.6 * RoverDrive.CRUISE_SHARE, repo.get(0).param1, 1e-3);
        // a route item with a servo through the tunnel: never
        tunnel(new msg_mission_item_int(3, 1900, 0, 0, 0, 0, 0, 1, 183, (short) 1, (short) 1, (short) 2, (short) 0, (short) 1, (short) 0,
                255, 190, true).pack().encodePacket());
        drive(1500, 1500, 300);
        assertTrue(rover.sent(73).isEmpty());
        // MISSION_START through the tunnel: never (the mode bar's START)
        tunnel(new msg_command_long(0, 0, 0, 0, 0, 0, 0, 300, (short) 1, (short) 1, (short) 0, 255, 190, true).pack().encodePacket());
        drive(1500, 1500, 300);
        assertTrue(rover.commands(300).isEmpty());
    }

    private void tunnel(byte[] frame) throws Exception {
        byte[] d = new byte[frame.length + 1];
        d[0] = MavTunnel.PACKET;
        System.arraycopy(frame, 0, d, 1, frame.length);
        pc.raw(d);
    }
}
