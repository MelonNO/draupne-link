package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import com.MAVLink.common.msg_command_long;
import de.droiddrone.common.FcCommand;
import de.droiddrone.common.MissionBlock;
import de.droiddrone.common.MissionItem;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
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
 * The self-driving speed limit on the Pixhawk: WP_SPEED kept at it and RTL_SPEED never above it (written by the Pi,
 * unlocked only), no self-driving until they read back so, a DO_CHANGE_SPEED to the limit on every change into a
 * self-driving mode and every change of the limit, and a route asking more than a lowered limit not started.
 */
class RoverSelfDrivingSpeedTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    @TempDir
    Path state;
    private FakeArduRover rover;
    private MissionFakeWire wire;
    private RoverPi pi;
    private RawPc pc;

    private void up(boolean unlocked) throws Exception {
        if (unlocked) Files.writeString(state.resolve(RoverLock.FILE), "unlocked");
        RoverPi.Options o = new RoverPi.Options();
        o.bind = LOOP;
        o.allowAnyNetwork = true;
        o.port = 0;
        o.key = "k";
        o.stateDir = state;
        o.outputs = null;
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
    }

    private void drive(long ms) throws Exception {
        long end = FcLink.now() + ms;
        do {
            pc.sticks(1500, 1500, 1500, 1500, 1000, 1500, 1500, 1500);
            Thread.sleep(20);
        } while (FcLink.now() < end);
    }

    private void armedIn(int mode) throws Exception {
        rover.mode = mode;
        rover.armed = true;
        rover.heartbeat();
        Waits.waitFor(() -> pi.fcLink().armed() && pi.fcLink().mode() == mode, 3000, "armed in " + mode);
    }

    @Test
    void wpSpeedKeptAtTheLimitNoSelfDrivingUntilThen() throws Exception {
        rover = new FakeArduRover();
        rover.params.put("RTL_SPEED", 5f);
        up(true);
        wire.gps = true;
        Waits.waitFor(() -> pi.positionOk(), 3000, "a position");
        Waits.waitFor(() -> pi.speedOnPixhawk(), 5000, "WP_SPEED written and read back");
        assertEquals(6 / 3.6 * RoverDrive.CRUISE_SHARE, rover.params.get("WP_SPEED"), 1e-3, "WP_SPEED = 85 % of the self-driving limit (6 km/h)");
        assertEquals(0f, rover.params.get("RTL_SPEED"), "RTL_SPEED above it: 0 (= WP_SPEED)");
        // the limit changed: written again; a DO_CHANGE_SPEED while it drives itself
        armedIn(RoverRules.MODE_HOLD);
        drive(1200);
        pc.raw(FcCommand.mode(RoverRules.MODE_GUIDED));
        drive(300);
        Waits.waitFor(() -> pi.fcLink().mode() == RoverRules.MODE_GUIDED, 2000, "GUIDED");
        Waits.waitFor(() -> rover.commands(178).size() >= 1, 2000, "a DO_CHANGE_SPEED on the change into GUIDED");
        int before = rover.commands(178).size();
        pc.set(1, RoverDriveWire.SET_SPEED_LIMIT_AUTO, 40);
        Waits.waitFor(() -> Math.abs(rover.params.get("WP_SPEED") - 4 / 3.6 * RoverDrive.CRUISE_SHARE) < 1e-3, 5000, "WP_SPEED at 4 km/h");
        Waits.waitFor(() -> rover.commands(178).size() > before, 2000, "the new limit sent at once");
        msg_command_long c = rover.commands(178).get(rover.commands(178).size() - 1);
        assertEquals(4 / 3.6 * RoverDrive.CRUISE_SHARE, c.param2, 1e-3);
        assertEquals(-1f, c.param3, "throttle unchanged");
    }

    @Test
    void lockedNothingWrittenAndNoSelfDriving() throws Exception {
        rover = new FakeArduRover();
        up(false);
        wire.gps = true;
        Waits.waitFor(() -> pi.positionOk(), 3000, "a position");
        Thread.sleep(3000);
        assertTrue(wire.paramSets.isEmpty(), "locked: no PARAM_SET");
        assertEquals(2.0f, rover.params.get("WP_SPEED"));
        assertFalse(pi.speedOnPixhawk());
    }

    @Test
    void aRouteAboveALoweredLimitIsNotStarted() throws Exception {
        rover = new FakeArduRover();
        up(true);
        wire.gps = true;
        Waits.waitFor(() -> pi.positionOk() && pi.speedOnPixhawk(), 5000, "a position and the limit");
        armedIn(RoverRules.MODE_HOLD);
        List<MissionItem> items = List.of(MissionItem.at(0, MissionItem.NAV_WAYPOINT, 60.0, 10.0, 0),
                new MissionItem(1, 2, 178, true, 1, 1.5f, -1, 0, 0, 0, 0), // 5.4 km/h: capped at the self-driving speed (CRUISE_SHARE of 6)
                MissionItem.at(2, MissionItem.NAV_WAYPOINT, 60.0001, 10.0001, 0));
        for (byte[] part : MissionBlock.packets(4, 0, items)) pc.raw(part);
        Waits.waitFor(() -> wire.route.size() == 3, 5000, "the route");
        drive(1200);
        assertNull(pi.modeRefused(RoverRules.MODE_AUTO), "its speed capped at the self-driving speed");
        pc.set(1, RoverDriveWire.SET_SPEED_LIMIT_AUTO, 40);
        Waits.waitFor(() -> pi.speedOnPixhawk() && pi.drive().autoLimitX10() == 40, 5000, "4 km/h on the Pixhawk");
        drive(300);
        String why = pi.modeRefused(RoverRules.MODE_AUTO);
        assertNotNull(why);
        assertTrue(why.contains("send it again"), why);
        pc.raw(FcCommand.simple(FcCommand.MISSION_START));
        drive(400);
        assertTrue(rover.commands(176).stream().noneMatch(x -> Math.round(x.param2) == RoverRules.MODE_AUTO));
        assertNull(pi.modeRefused(RoverRules.MODE_GUIDED), "GUIDED has no route speed");
        // sent again: capped at the new limit, AUTO goes
        List<MissionItem> again = List.of(items.get(0), items.get(1), items.get(2));
        for (byte[] part : MissionBlock.packets(5, 0, again)) pc.raw(part);
        Waits.waitFor(() -> wire.route.size() == 3 && Math.abs(wire.route.get(1).param2 - 4 / 3.6 * RoverDrive.CRUISE_SHARE) < 1e-3, 5000, "capped at 4 km/h");
        long end = FcLink.now() + 3000;
        while (pi.modeRefused(RoverRules.MODE_AUTO) != null && FcLink.now() < end) drive(100);
        assertNull(pi.modeRefused(RoverRules.MODE_AUTO), "AUTO allowed again");
    }
}
