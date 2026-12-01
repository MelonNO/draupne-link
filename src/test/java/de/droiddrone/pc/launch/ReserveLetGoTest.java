package de.droiddrone.pc.launch;

import de.droiddrone.common.launch.LaunchIntent;
import de.droiddrone.common.launch.LaunchSequence;
import org.junit.jupiter.api.Test;

import static de.droiddrone.pc.launch.LaunchSequenceTest.cancel;
import static de.droiddrone.pc.launch.LaunchSequenceTest.order;
import static de.droiddrone.pc.launch.ReserveJoinsTest.onTheWay;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Q-63 (2026-11-25, the pilot: "Q-29's hold for them too (LOITER, home after 10 min or at low battery)"): a reserve on
 * its way to the group let go by its PC - the group ended (DISBAND), or its call given up while it flies (a CANCEL after
 * arming) - is held as a follower let go (the phone's UnattendedHold). Its launch's rules stand aside from the phone's
 * next tick (takeLetGo); the state, the PC's word for it, is left as it is. Before, the launch's own rule went on (LOITER
 * 12 s into the PC's silence, home at 2 min), and a cancel after arming changed nothing. PhoneFleetRoleSourceTest flies it
 * on the phone's own files.
 */
class ReserveLetGoTest {
    @Test
    void aReserveLetGoOnItsWayIsNoLongerUnderItsLaunchsRules() {
        LaunchSequenceTest.Phone p = onTheWay();
        assertTrue(p.seq.underWay());
        p.seq.letGo(); // DISBAND (the receive thread)
        assertTrue(p.seq.underWay(), "until the phone's tick takes it");
        assertTrue(p.seq.takeLetGo(), "taken: the hold has it");
        assertFalse(p.seq.underWay(), "the launch's rules stand aside");
        assertFalse(p.seq.takeLetGo(), "once");
        assertEquals(LaunchSequence.ON_THE_WAY, p.seq.state(), "its word left as it is");
        assertTrue(LaunchSequence.keepsGcsAlive(p.seq.state()), "the FC's ground station still");
        p.armed = false; // down and disarmed later: the launch ends as before
        p.run(500, false, null);
        assertEquals(LaunchSequence.LAUNCH_FAILED, p.seq.state());
        assertEquals(LaunchSequence.LANDED, p.seq.reason());
    }

    @Test
    void aCancelWithItsMotorsRunningLetsItGoAndBeforeArmingCancelsAsBefore() {
        LaunchSequenceTest.Phone p = onTheWay(); // given up on its way
        p.take(p.seq.order(cancel(4), p.t));
        assertFalse(p.seq.takeLetGo(), "another call's cancel: nothing");
        p.take(p.seq.order(cancel(11), p.t));
        assertEquals(LaunchSequence.ON_THE_WAY, p.seq.state());
        assertTrue(p.seq.takeLetGo());
        assertFalse(p.seq.underWay());

        LaunchSequenceTest.Phone c = new LaunchSequenceTest.Phone(LaunchChecksTest.mark()); // given up in its climb
        c.take(c.seq.order(order(7, 6), c.t));
        c.seq.fcReady(true);
        c.run(9000, false, null);
        assertEquals(LaunchSequence.CLIMBING, c.seq.state());
        c.take(c.seq.order(cancel(6), c.t));
        assertFalse(c.seq.takeLetGo(), "the climb is the phone's own (AL-14)");
        assertTrue(c.seq.underWay());
        c.run(30_000, false, null);
        assertEquals(LaunchSequence.ON_THE_WAY, c.seq.state(), "the climb went on to its layer");
        assertFalse(c.types().contains(LaunchIntent.MOTORS_OFF));
        assertTrue(c.seq.takeLetGo(), "taken at the top of its climb");
        assertFalse(c.seq.underWay());

        LaunchSequenceTest.Phone b = new LaunchSequenceTest.Phone(LaunchChecksTest.mark()); // before arming
        b.take(b.seq.order(order(7, 5), b.t));
        b.seq.fcReady(true);
        b.run(6000, false, null);
        assertEquals(LaunchSequence.BEEPING, b.seq.state());
        b.take(b.seq.order(cancel(5), b.t));
        assertEquals(LaunchSequence.CANCELLED, b.seq.state(), "a cancel, as before");
        assertFalse(b.seq.takeLetGo());
        b.seq.letGo(); // DISBAND on the ground: nothing to let go
        assertFalse(b.seq.takeLetGo());
    }

    @Test
    void aPilotOrAGroupTakesItInstead() {
        LaunchSequenceTest.Phone p = onTheWay();
        p.seq.letGo();
        p.seq.piloted(); // a pilot's session came first
        assertFalse(p.seq.takeLetGo(), "the pilot's: no hold");
        assertFalse(p.seq.underWay());

        LaunchSequenceTest.Phone g = onTheWay();
        g.seq.letGo();
        g.take(g.seq.followerOrder(g.t, 100, 0)); // a group's order after it: the group has it
        assertFalse(g.seq.takeLetGo());
        assertEquals(LaunchSequence.IN_TRANSIT, g.seq.state());
        assertTrue(g.seq.underWay());

        LaunchSequenceTest.Phone h = onTheWay();
        h.seq.letGo();
        assertTrue(h.seq.takeLetGo());
        h.take(h.seq.followerOrder(h.t, 100, 0)); // held, then a new group takes it: its rules again
        assertTrue(h.seq.underWay());
    }
}
