package de.droiddrone.pc.rover.auto;

import de.droiddrone.common.FcCommand;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover round 5, HOME in order: the diffs for the drive set first (only while the rover stands), waited for until the
 * rover says each is at its end and settled, then the start at the speed asked; refusals and waits in plain words;
 * CANCEL stops it; nothing sent again by itself. The rover made up (front diff locked, rear open at the start).
 */
class HomePrepTest {
    private final FakeAutoPort rover = new FakeAutoPort();
    private long now = 20_000;
    private final RoverAuto auto = new RoverAuto(rover, () -> now);
    private final HomePrep prep = new HomePrep(auto, rover, () -> now);

    private void tick(long ms) {
        now += ms;
        rover.again();
        prep.tick();
        auto.tick();
    }

    @Test
    void theDiffsFirstThenHomeAtTheSpeedAsked() {
        RoverAuto.Plan p = auto.planHome().withSpeed(4);
        assertNull(prep.begin(p, false, true)); // front OPEN (it is LOCKED), rear LOCKED (it is OPEN)
        assertEquals(2, rover.sets.size(), "both asked");
        assertArrayEquals(new int[]{RoverWire.FRONT_DIFF, 0}, rover.sets.get(0));
        assertArrayEquals(new int[]{RoverWire.REAR_DIFF, 1}, rover.sets.get(1));
        assertEquals("Waiting for: front diff OPEN, rear diff LOCKED", prep.words());
        tick(300);
        assertTrue(rover.sent.isEmpty(), "no start before the diffs are there");
        rover.state.aux[RoverWire.FRONT_DIFF] = RoverWire.POS_OFF;
        tick(300);
        assertEquals("Waiting for: rear diff LOCKED", prep.words());
        assertTrue(rover.sent.isEmpty());
        rover.state.aux[RoverWire.REAR_DIFF] = RoverWire.POS_ON;
        rover.state.flags |= RoverWire.FLAG_THROTTLE_BLOCKED; // just moved: settling
        tick(300);
        assertEquals("Waiting for: the diffs to settle", prep.words());
        assertTrue(rover.sent.isEmpty());
        rover.state.flags &= ~RoverWire.FLAG_THROTTLE_BLOCKED;
        tick(300);
        assertEquals(HomePrep.Phase.STARTED, prep.phase());
        assertEquals(1, rover.sent.size());
        assertEquals(RoverRules.MODE_RTL, rover.commands().get(0).mode);
        rover.mode = RoverRules.MODE_RTL;
        tick(200);
        assertEquals(java.util.List.of(4 / 3.6), rover.limits, "HOME at the speed asked, not the limit");
        assertEquals(2, rover.sets.size(), "each diff asked once");
    }

    @Test
    void diffsAlreadyThereStartAtOnce() {
        assertNull(prep.begin(auto.planHomeTrack(), true, false)); // as they are
        assertTrue(rover.sets.isEmpty());
        tick(200);
        assertEquals(RoverRules.MODE_SMART_RTL, rover.commands().get(0).mode);
        assertEquals(HomePrep.Phase.STARTED, prep.phase());
    }

    @Test
    void movingNoDiffChangeRefusalsAndTheWait() {
        rover.fix = new AutoPort.Fix(59.902, 10.7, true, 5, 0, 0);
        assertEquals("The diffs change only while the rover stands: stop it first", prep.begin(auto.planHome(), false, false));
        assertTrue(rover.sets.isEmpty() && rover.sent.isEmpty());
        rover.fix = new AutoPort.Fix(59.902, 10.7, true, 0, 0, 0);
        assertNull(prep.begin(auto.planHome(), false, false));
        rover.refusedSets.put(RoverWire.FRONT_DIFF, "Too fast");
        tick(200);
        assertEquals(HomePrep.Phase.FAILED, prep.phase());
        assertEquals("Front diff refused: Too fast", prep.words());
        rover.refusedSets.clear();
        assertNull(prep.begin(auto.planHome(), false, false));
        for (int i = 0; i < 40; i++) tick(300);
        assertEquals("Not there in 10 s: front diff OPEN", prep.words());
        assertTrue(rover.sent.isEmpty(), "never started");
        rover.state.aux[RoverWire.FRONT_DIFF] = RoverWire.POS_OFF;
        tick(300);
        assertTrue(rover.sent.isEmpty(), "nothing by itself after it gave up");
    }

    @Test
    void cancelStopsTheWaitAndARefusedPlanSendsNothing() {
        assertNull(prep.begin(auto.planHome(), false, false));
        prep.cancel();
        rover.state.aux[RoverWire.FRONT_DIFF] = RoverWire.POS_OFF;
        for (int i = 0; i < 10; i++) tick(300);
        assertTrue(rover.sent.isEmpty(), "cancelled: no start");
        rover.armed = false;
        assertEquals("Not armed: ARM first", prep.begin(auto.planHome(), false, false));
        assertEquals(1, rover.sets.size(), "only the first begin's diff");
    }
}
