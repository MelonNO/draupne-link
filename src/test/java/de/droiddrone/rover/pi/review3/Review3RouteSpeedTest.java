package de.droiddrone.rover.pi.review3;

import static org.junit.jupiter.api.Assertions.*;

import com.MAVLink.common.msg_mission_count;
import com.MAVLink.common.msg_mission_item_int;
import de.droiddrone.common.FcCommand;
import de.droiddrone.common.MissionBlock;
import de.droiddrone.common.MissionItem;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.pi.RoverLock;
import de.droiddrone.rover.pi.RoverPi;
import de.droiddrone.rover.pi.virt.VirtualArduRover;
import de.droiddrone.testing.Waits;

import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Review 3: the self-driving speed limit and the routes. The Pi caps a route's DO_CHANGE_SPEED items when it uploads
 * them and refuses START when a route it uploaded IN THIS RUN asks more than today's limit - but it never reads what
 * the Pixhawk really holds, and never looks at the route again once it runs. On the made-up Pixhawk (VirtualArduRover:
 * a route's DO_CHANGE_SPEED sets the speed, as ArduRover 4.7.3 does - SITL-FINDINGS "Self-driving speed") the rover
 * drives at the route's own 5 m/s under a 6 km/h (1.67 m/s) limit. FAIL on rover-int 132c2488: they prove findings.
 */
class Review3RouteSpeedTest {
    static final double LAT = 59.9, LON = 10.7, M_PER_DEG_LAT = 111_320;
    /** 6 km/h, the default self-driving limit, with the overshoot SITL measured (+12 %) and a little more. */
    static final double LIMIT_MS = 6 / 3.6, ALLOWED_PEAK_MS = LIMIT_MS * 1.15;

    @TempDir
    Path state;
    private VirtualArduRover fc;
    private RoverPi pi;
    private ReviewPc pc;
    private Thread radio;
    private volatile int arm = 1000;
    private volatile boolean sending = true;
    private long leftDisarmMs = 30_000;

    @AfterEach
    void down() {
        if (radio != null) radio.interrupt();
        if (pc != null) pc.close();
        if (pi != null) pi.close();
        if (fc != null) fc.close();
    }

    private static double north(double m) {
        return LAT + m / M_PER_DEG_LAT;
    }

    /** The real Pi program on the made-up Pixhawk, unlocked, with this self-driving limit kept; the pilot armed in HOLD. */
    private void upAndArmed(int autoLimitX10) throws Exception {
        Files.writeString(state.resolve(RoverLock.FILE), "unlocked");
        Files.writeString(state.resolve("rover-auto-limit"), String.valueOf(autoLimitX10)); // RoverDrive.AUTO_FILE
        RoverPi.Options o = new RoverPi.Options();
        o.bind = InetAddress.getLoopbackAddress();
        o.allowAnyNetwork = true;
        o.port = 0;
        o.key = "k";
        o.stateDir = state;
        o.outputs = null;
        o.leftDisarmMs = leftDisarmMs;
        pi = new RoverPi(o, fc).start();
        Waits.waitFor(() -> pi.fcLink().alive() && pi.sticks().mapKnown() && pi.positionOk() && pi.speedOnPixhawk(), 15_000,
                "the Pixhawk, its map, a position, the self-driving speed on it");
        pc = ReviewPc.pilotOf(pi);
        radio = new Thread(() -> {
            while (true) {
                try {
                    if (sending) pc.sticks(1500, 1500, 1500, 1500, arm, 1500, 1500, 1500);
                    Thread.sleep(20);
                } catch (Exception e) {
                    return;
                }
            }
        }, "review3Radio");
        radio.setDaemon(true);
        radio.start();
        Thread.sleep(1500);
        arm = 2000; // the ARM switch's edge, sticks centred
        Waits.waitFor(() -> fc.snapshot().armed(), 8000, "armed (texts: " + fc.texts() + ")");
    }

    private void start() throws Exception {
        Waits.waitFor(() -> pi.modeRefused(RoverRules.MODE_AUTO) == null, 15_000, "START allowed by the Pi's own rule");
        pc.raw(FcCommand.simple(FcCommand.MISSION_START));
        pc.raw(FcCommand.simple(FcCommand.MISSION_START));
        Waits.waitFor(() -> fc.snapshot().mode() == RoverRules.MODE_AUTO, 5000, "AUTO (texts: " + fc.texts() + ")");
    }

    /** The highest speed over this long. */
    private double peakOver(long ms) throws Exception {
        double peak = 0;
        long end = PiRig.now() + ms;
        while (PiRig.now() < end) {
            peak = Math.max(peak, fc.snapshot().speedMs());
            Thread.sleep(50);
        }
        return peak;
    }

    /**
     * A route already on the Pixhawk when this Pi program starts (put there by an earlier run under a higher limit, by
     * an older build, by Mission Planner on a radio, or left half-overwritten by a failed upload): the Pi's
     * routeSpeedMs starts at 0, so START passes, and the route's own DO_CHANGE_SPEED 5 m/s drives the rover at three
     * times the 6 km/h limit.
     */
    @Test
    void aRouteAlreadyOnThePixhawkDrivesAtItsOwnSpeedAboveTheLimit() throws Exception {
        fc = new VirtualArduRover();
        int[][] pts = {{0, 0}, {16, 12}, {178, 0}, {16, 300}};
        put(pts);
        assertEquals(4, fc.mission().size(), "the route on the Pixhawk");
        upAndArmed(60); // 6 km/h, the default
        // (coordinator, after the fix: such a route is refused for good - "send the route again" - so START is pressed
        // without waiting for the Pi to allow it; the finding's point stands: it must never drive above the limit)
        Thread.sleep(3000); // everything else START needs has settled
        pc.raw(FcCommand.simple(FcCommand.MISSION_START));
        pc.raw(FcCommand.simple(FcCommand.MISSION_START));
        double peak = peakOver(25_000);
        assertTrue(peak <= ALLOWED_PEAK_MS, "a route the Pi never checked drove at " + peak + " m/s under a "
                + LIMIT_MS + " m/s limit");
        assertTrue(pi.modeRefused(RoverRules.MODE_AUTO) != null, "a route this Pi run did not upload and read back is refused");
        assertTrue(fc.snapshot().mode() != RoverRules.MODE_AUTO, "it never started");
    }

    /**
     * The pilot lowers the self-driving limit while the route runs (25 -> 6 km/h). The Pi writes WP_SPEED and sends
     * DO_CHANGE_SPEED at the new limit - and the route's next DO_CHANGE_SPEED item, capped at the OLD limit when it was
     * uploaded, takes the rover back to 5 m/s.
     */
    @Test
    void theLimitLoweredMidRouteTheNextSpeedItemTakesItAboveTheNewLimit() throws Exception {
        fc = new VirtualArduRover();
        upAndArmed(250); // 25 km/h: cap 5.9 m/s
        List<MissionItem> items = List.of(
                MissionItem.at(0, MissionItem.NAV_WAYPOINT, LAT, LON, 0),
                MissionItem.at(1, MissionItem.NAV_WAYPOINT, north(12), LON, 0),
                new MissionItem(2, MissionItem.FRAME_MISSION, 178, true, 1, 5f, -1, 0, 0, 0, 0), // under the 5.9 cap: taken
                MissionItem.at(3, MissionItem.NAV_WAYPOINT, north(300), LON, 0));
        for (byte[] part : MissionBlock.packets(41, 0, items)) pc.raw(part);
        Waits.waitFor(() -> fc.mission().size() == 4, 8000, "the route on the Pixhawk");
        start();
        int seq = pc.set(RoverDriveWire.SET_SPEED_LIMIT_AUTO, 60); // 6 km/h now
        Waits.waitFor(() -> pi.drive().autoLimitX10() == 60, 3000, "the lowered limit taken");
        Thread.sleep(3000); // its own DO_CHANGE_SPEED and WP_SPEED have gone
        double peak = peakOver(25_000);
        assertTrue(peak <= ALLOWED_PEAK_MS, "after the limit was lowered to " + LIMIT_MS + " m/s the route drove at " + peak
                + " m/s (set " + seq + ", START refused now: " + pi.modeRefused(RoverRules.MODE_AUTO) + ")");
    }

    /**
     * "Continue without link" ticked for the route running now (RoverDriveWire: "ends with that route"). The route
     * ends - ArduRover stays in AUTO, stopped ("Mission Complete", MIS_DONE_BEHAVE 0) - so RoverDrive.watch never sees
     * a change of mode and keeps the flag; the link is then lost: RoverLinkLoss stays CONTINUING for good - no HOLD, no
     * drive back, and (driveBackPending) never the Pi's own disarm: the rover sits ARMED in AUTO with no pilot,
     * indefinitely (here 2 s left-disarm, waited 8 s).
     */
    @Test
    void continueWithoutLinkOutlivesItsRouteNoHoldNoOwnDisarmEver() throws Exception {
        fc = new VirtualArduRover();
        leftDisarmMs = 2000;
        upAndArmed(60);
        List<MissionItem> items = List.of(
                MissionItem.at(0, MissionItem.NAV_WAYPOINT, LAT, LON, 0),
                MissionItem.at(1, MissionItem.NAV_WAYPOINT, north(8), LON, 0));
        for (byte[] part : MissionBlock.packets(42, 0, items)) pc.raw(part);
        Waits.waitFor(() -> fc.mission().size() == 2, 8000, "the route on the Pixhawk");
        start();
        pc.set(RoverDriveWire.SET_CONTINUE_WITHOUT_LINK, 1);
        Waits.waitFor(() -> pi.drive().continueWithoutLink(), 3000, "continue without link, ticked in AUTO");
        Waits.waitFor(() -> fc.texts().contains("Mission Complete"), 40_000, "the route's end");
        Waits.waitFor(() -> fc.snapshot().speedMs() < 0.1, 10_000, "stopped at its end");
        assertEquals(RoverRules.MODE_AUTO, fc.snapshot().mode(), "ArduRover stays in AUTO at a route's end");
        sending = false; // the link lost after the route is over
        Thread.sleep(8000);
        assertTrue(fc.snapshot().mode() == RoverRules.MODE_HOLD || !fc.snapshot().armed(),
                "the route ended and the link has been lost 8 s (left-disarm 2 s): still ARMED in "
                        + RoverRules.modeName(fc.snapshot().mode()) + ", the Pi's phase " + pi.driveState(PiRig.now()).phase
                        + " (4 = continuing), continue flag " + pi.drive().continueWithoutLink());
    }

    /** {command, metres north} items written to the Pixhawk as another ground station writes them (before the Pi runs). */
    private void put(int[][] items) {
        msg_mission_count c = new msg_mission_count();
        c.count = items.length;
        c.target_system = 1;
        c.target_component = 1;
        c.mission_type = 0;
        send(c);
        for (int i = 0; i < items.length; i++) {
            msg_mission_item_int m = new msg_mission_item_int();
            m.seq = i;
            m.command = items[i][0];
            m.target_system = 1;
            m.target_component = 1;
            m.autocontinue = 1;
            m.mission_type = 0;
            if (m.command == 178) {
                m.frame = 2;
                m.param1 = 1;
                m.param2 = 5f; // 5 m/s: three times 6 km/h
                m.param3 = -1;
            } else {
                m.frame = 6;
                m.x = (int) Math.round(north(items[i][1]) * 1e7);
                m.y = (int) Math.round(LON * 1e7);
            }
            send(m);
        }
    }

    private void send(com.MAVLink.Messages.MAVLinkMessage m) {
        m.sysid = 255;
        m.compid = 190;
        m.isMavlink2 = true;
        fc.write(m.pack().encodePacket());
    }
}
