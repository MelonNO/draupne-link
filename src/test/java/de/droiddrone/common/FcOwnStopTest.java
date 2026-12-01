package de.droiddrone.common;

import de.droiddrone.common.group.ExitPlan;
import de.droiddrone.common.group.FcOwnStop;
import de.droiddrone.common.group.FollowerBrain;
import de.droiddrone.common.group.GroupOrder;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Q-28 (2026-11-25, the pilot: "Respect avoidance; keep overriding LAND for drones not in the bottom row (nothing lands on
 * drones below)"): how a follower's phone tells ArduPilot's own stops - from the FC's COLLISION words and its mode - and
 * when the group's GUIDED target may take GUIDED back. The phone's FleetRole and the PC's VirtualFleetPhone both ask
 * FcOwnStop; PhoneFleetRoleSourceTest drives the phone's files with it.
 */
class FcOwnStopTest {
    static final int GUIDED = FcOwnStop.MODE_GUIDED, LOITER = FcOwnStop.MODE_LOITER, LAND = FcOwnStop.MODE_LAND,
            RTL = FcOwnStop.MODE_RTL, AVOID_ADSB = FcOwnStop.MODE_AVOID_ADSB;
    static final int HOVER = FcOwnStop.ACTION_HOVER, NONE = FcOwnStop.ACTION_NONE, HIGH = FcOwnStop.THREAT_HIGH, LOW = FcOwnStop.THREAT_LOW;

    /** ArduPilot names its hover (AVD_F_ACTION 6): avoiding while its words come and the FC stays in LOITER. */
    @Test
    void theHoverArduPilotNamesHoldsWhileItsWordsComeAndTheFcStaysInLoiter() {
        FcOwnStop s = new FcOwnStop();
        s.fcMode(GUIDED, 0);
        s.collision(HOVER, HIGH, 1000);
        assertFalse(s.avoiding(1000), "the FC in GUIDED: nothing stopped");
        s.fcMode(LOITER, 1100);
        assertTrue(s.avoiding(1100), "LOITER, the hover's mode");
        assertTrue(s.avoiding(1000 + FcOwnStop.COLLISION_FRESH_MS), "a word a second: fresh for 3 s");
        assertFalse(s.avoiding(1001 + FcOwnStop.COLLISION_FRESH_MS), "no word for 3 s: over");
        s.collision(HOVER, HIGH, 4500);
        assertTrue(s.avoiding(4500), "a word again: the threat is still there");
        s.fcMode(GUIDED, 4600);
        assertFalse(s.avoiding(4600), "ArduPilot resumed GUIDED itself (AVD_F_RCVRY 1)");
        s.fcMode(LAND, 4700);
        assertFalse(s.avoiding(4700), "a LAND is not the hover's mode");
    }

    /**
     * ArduPilot tells a threat, then acts on it: the word naming the hover comes up to a second after the stop. A stop
     * just after a word without an action is the avoidance's until that word is due; a word without an action after the
     * stop is its recovery.
     */
    @Test
    void aStopJustAfterAWordWithoutAnActionCountsUntilTheNamingWordIsDue() {
        FcOwnStop s = new FcOwnStop();
        s.fcMode(GUIDED, 0);
        s.collision(NONE, LOW, 1000); // a drone near: told, no action
        assertFalse(s.avoiding(1200));
        s.fcMode(LOITER, 1500); // the threat turned high: its heartbeat shows the hover
        assertTrue(s.avoiding(1500));
        assertTrue(s.avoiding(1500 + FcOwnStop.FIRST_WORD_MS), "the naming word is due (one lost allowed)");
        assertFalse(s.avoiding(1501 + FcOwnStop.FIRST_WORD_MS), "no word naming an action: not the avoidance's");

        FcOwnStop r = new FcOwnStop();
        r.fcMode(GUIDED, 0);
        r.collision(NONE, LOW, 1000);
        r.fcMode(LOITER, 1500);
        r.collision(HOVER, HIGH, 2000);
        assertTrue(r.avoiding(2100), "the naming word came");
        r.collision(NONE, LOW, 3000);
        assertFalse(r.avoiding(3000), "a word without the action after the stop: its recovery, it stays in LOITER (AVD_F_RCVRY 0)");

        FcOwnStop h = new FcOwnStop();
        h.fcMode(GUIDED, 0);
        h.collision(NONE, HIGH, 1000); // told as it turned high, before it acted
        h.fcMode(LOITER, 1100);
        assertTrue(h.avoiding(1000 + FcOwnStop.COLLISION_FRESH_MS), "a high threat: one it acts on");

        FcOwnStop n = new FcOwnStop();
        n.fcMode(GUIDED, 0);
        n.fcMode(LOITER, 100);
        assertFalse(n.avoiding(200), "no threat told at all: a LOITER is no avoidance");
    }

    /** The other actions: each stops in its own mode (RTL; the moves in AVOID_ADSB). */
    @Test
    void eachActionStopsInItsOwnMode() {
        assertEquals(LOITER, FcOwnStop.modeOf(HOVER));
        assertEquals(RTL, FcOwnStop.modeOf(FcOwnStop.ACTION_RTL));
        assertEquals(AVOID_ADSB, FcOwnStop.modeOf(FcOwnStop.ACTION_ASCEND_OR_DESCEND));
        assertEquals(AVOID_ADSB, FcOwnStop.modeOf(FcOwnStop.ACTION_MOVE_HORIZONTALLY));
        assertEquals(AVOID_ADSB, FcOwnStop.modeOf(FcOwnStop.ACTION_MOVE_PERPENDICULAR));
        assertEquals(-1, FcOwnStop.modeOf(NONE));
        assertEquals(-1, FcOwnStop.modeOf(FcOwnStop.ACTION_REPORT));
        FcOwnStop s = new FcOwnStop();
        s.fcMode(GUIDED, 0);
        s.collision(FcOwnStop.ACTION_MOVE_HORIZONTALLY, HIGH, 100);
        s.fcMode(AVOID_ADSB, 200);
        assertTrue(s.avoiding(300));
        s.fcMode(LOITER, 400);
        assertFalse(s.avoiding(500), "named a move: LOITER is not its mode");
        FcOwnStop r = new FcOwnStop();
        r.fcMode(GUIDED, 0);
        r.collision(FcOwnStop.ACTION_REPORT, HIGH, 100);
        r.fcMode(LAND, 200);
        assertFalse(r.avoiding(300), "report only: it stops nothing (a LAND is its own)");
    }

    /** The follower's target goes over any mode but the avoidance's stop and a bottom-row drone's own LAND. */
    @Test
    void guidedMayGoOverAnythingButTheAvoidanceAndABottomRowLand() {
        assertTrue(FcOwnStop.guidedMayGo(GUIDED, false, false));
        assertTrue(FcOwnStop.guidedMayGo(GUIDED, true, true), "in GUIDED: the targets go");
        assertFalse(FcOwnStop.guidedMayGo(LOITER, true, false), "the avoidance's hover kept");
        assertFalse(FcOwnStop.guidedMayGo(LOITER, true, true));
        assertTrue(FcOwnStop.guidedMayGo(LOITER, false, false), "a LOITER not the avoidance's: taken back, as before");
        assertFalse(FcOwnStop.guidedMayGo(LAND, false, true), "bottom row: its FC's LAND kept");
        assertTrue(FcOwnStop.guidedMayGo(LAND, false, false), "above it: taken back (it would land on the drones below)");
        assertTrue(FcOwnStop.guidedMayGo(RTL, false, true), "an RTL: not this rule's (Q-62: ownWayHome, asked first)");
        assertTrue(FcOwnStop.guidedMayGo(-1, false, false), "not known: as before");
    }

    private static GroupOrder order(int flags, int seq) {
        return new GroupOrder(GroupOrder.FLAG_LEAD_KNOWN | flags, seq, 59.9, 10.7, 0, 0, 30, 0, 150, 120, 10, 59.9, 10.7, 150, 0, 0);
    }

    /** Nothing under it: the newest order while orders come; cut off, its last order or its exit plan. */
    @Test
    void theBottomRowIsTheNewestOrdersWordWhileOrdersComeAndThePlansTooWhenCutOff() {
        FollowerBrain b = new FollowerBrain(1000);
        assertFalse(b.bottomRow(), "no order yet");
        b.order(order(GroupOrder.FLAG_BOTTOM_ROW, 1), 0);
        assertTrue(b.bottomRow());
        b.plan(new ExitPlan(ExitPlan.FLAG_BOTTOM_ROW, 1, 100, 0, 60, 59.9, 10.7, 160));
        b.order(order(0, 2), 100);
        b.tick(200, 100, 59.9, 10.7, 80, true);
        assertFalse(b.bottomRow(), "moved up a layer: its newest order says so, an older plan doesn't count");
        b.tick(200 + 2000, 100, 59.9, 10.7, 80, true); // cut off: its hold
        assertEquals(FollowerBrain.HOLD, b.phase());
        assertTrue(b.bottomRow(), "cut off: its exit plan's word too (as its own landing at 3 %)");
    }

    /**
     * Q-62 (2026-11-25, the pilot: "Keep ArduPilot's RTL: it goes home; the group lets it go"): a way home - RTL, Smart RTL,
     * Auto RTL - that the phone's last order didn't name is ArduPilot's own (its fence, a failsafe), and so is the LAND it
     * goes on to from there. One the phone or its PC asked is not: the exit plan's RTL at its lane's end, the PC's command.
     */
    @Test
    void aWayHomeThePhoneDidntAskIsArduPilotsOwn() {
        for (int home : new int[]{RTL, FcOwnStop.MODE_SMART_RTL, FcOwnStop.MODE_AUTO_RTL}) {
            FcOwnStop s = new FcOwnStop();
            s.asked(GUIDED); // the follower's target
            s.fcMode(GUIDED, 0);
            assertFalse(s.ownWayHome(), "following");
            s.fcMode(home, 100);
            assertTrue(s.ownWayHome(), "the phone asked GUIDED: " + home + " is ArduPilot's own");
            s.fcMode(LAND, 200);
            assertTrue(s.ownWayHome(), "the LAND it goes on to: still its own way home (" + home + ")");
            s.fcMode(LOITER, 300);
            assertFalse(s.ownWayHome(), "out of it: over (" + home + ")");
        }
        FcOwnStop n = new FcOwnStop(); // nothing asked yet: a phone just started
        n.fcMode(RTL, 100);
        assertTrue(n.ownWayHome());
        FcOwnStop h = new FcOwnStop(); // the follower's hold, then ArduPilot's RTL
        h.asked(LOITER);
        h.fcMode(LOITER, 100);
        h.fcMode(RTL, 900);
        assertTrue(h.ownWayHome(), "the phone asked LOITER: the RTL is ArduPilot's");

        FcOwnStop e = new FcOwnStop(); // its exit plan's RTL at the lane's end
        e.fcMode(GUIDED, 0);
        e.asked(RTL);
        e.fcMode(RTL, 600);
        assertFalse(e.ownWayHome(), "asked: the phone's own");
        e.fcMode(LAND, 900);
        assertFalse(e.ownWayHome(), "and a LAND after it is not kept as ArduPilot's way home");
        FcOwnStop f = new FcOwnStop(); // a Smart RTL asked, ArduPilot's RTL in its place (no path)
        f.asked(FcOwnStop.MODE_SMART_RTL);
        f.fcMode(RTL, 100);
        assertFalse(f.ownWayHome(), "a way home asked: the phone's");
        FcOwnStop p = new FcOwnStop(); // ArduPilot's own, then the PC asks a mode
        p.fcMode(GUIDED, 0);
        p.fcMode(RTL, 100);
        assertTrue(p.ownWayHome());
        p.asked(RTL);
        assertFalse(p.ownWayHome(), "asked since: the PC's from then");
        FcOwnStop l = new FcOwnStop(); // a LAND alone: Q-28's (bottom row), not a way home
        l.asked(GUIDED);
        l.fcMode(GUIDED, 0);
        l.fcMode(LAND, 100);
        assertFalse(l.ownWayHome());
        assertTrue(FcOwnStop.wayHome(RTL) && FcOwnStop.wayHome(21) && FcOwnStop.wayHome(27));
        assertFalse(FcOwnStop.wayHome(LAND) || FcOwnStop.wayHome(LOITER) || FcOwnStop.wayHome(GUIDED) || FcOwnStop.wayHome(-1));
    }

    /** Q-62: the report's OWN_WAY_HOME bit (64, free until now) goes and comes back with the others. */
    @Test
    void theOwnWayHomeFlagGoesInTheReport() {
        FleetStatus s = new FleetStatus();
        s.flags = FleetStatus.ARMED | FleetStatus.GNSS | FleetStatus.PC_HEARD | FleetStatus.OWN_WAY_HOME;
        s.mode = RTL;
        byte[] d = s.encode();
        FleetStatus b = FleetStatus.decode(d, d.length);
        assertNotNull(b);
        assertTrue(b.has(FleetStatus.OWN_WAY_HOME) && b.has(FleetStatus.PC_HEARD) && !b.has(FleetStatus.AVOIDING));
        assertEquals(RTL, b.mode);
        assertEquals(0, FleetStatus.OWN_WAY_HOME & (FleetStatus.ARMED | FleetStatus.GNSS | FleetStatus.LANDED | FleetStatus.PILOTED
                | FleetStatus.PC_HEARD | FleetStatus.AVOIDING));
    }

    /** The report's AVOIDING bit (32, free until now) goes and comes back with the others. */
    @Test
    void theAvoidingFlagGoesInTheReport() {
        FleetStatus s = new FleetStatus();
        s.flags = FleetStatus.ARMED | FleetStatus.GNSS | FleetStatus.PC_HEARD | FleetStatus.AVOIDING;
        byte[] d = s.encode();
        FleetStatus b = FleetStatus.decode(d, d.length);
        assertNotNull(b);
        assertTrue(b.has(FleetStatus.AVOIDING) && b.has(FleetStatus.PC_HEARD) && !b.has(FleetStatus.LANDED) && !b.has(FleetStatus.PILOTED));
        assertEquals(0, FleetStatus.AVOIDING & (FleetStatus.ARMED | FleetStatus.GNSS | FleetStatus.LANDED | FleetStatus.PILOTED | FleetStatus.PC_HEARD));
    }
}
