package de.droiddrone.pc.rover.auto;

import de.droiddrone.common.FcCommand;
import de.droiddrone.pc.map.Mercator;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Click-to-go (rover round 2): the approval box's plan - target, distance, speed, the true diff and gear state, or why
 * not in plain words - and the one command only on GO, watched to the end; STOP always wins, nothing is sent again by
 * itself. The rover made up (FakeAutoPort).
 */
class RoverAutoGoToTest {
    private final FakeAutoPort rover = new FakeAutoPort();
    private long now = 10_000;
    private final RoverAuto auto = new RoverAuto(rover, () -> now);
    /** About 111 m north of the rover. */
    private static final double LAT = 59.901, LON = 10.7;

    @Test
    void thePlanShowsTargetDistanceSpeedAndTheTrueOutputsAndSendsNothing() {
        RoverAuto.Plan p = auto.planGoTo(LAT, LON);
        assertTrue(p.mayStart(), String.valueOf(p.refusal()));
        assertEquals(RoverAuto.Kind.GO_TO, p.kind());
        assertEquals("RoverAlpha", p.rover());
        assertEquals(Mercator.distanceM(59.9, 10.7, LAT, LON), p.distanceM(), 1e-6);
        assertEquals(111, Math.round(p.distanceM()), "about 111 m");
        assertEquals(6.0, p.speedKmh(), 1e-9, "the self-driving limit the rover says");
        assertEquals("FRONT DIFF LOCKED, REAR DIFF OPEN, GEAR LOW", p.outputs());
        assertTrue(rover.sent.isEmpty(), "a plan sends nothing");
        assertEquals(0, rover.stops);
    }

    @Test
    void refusalsInPlainWords() {
        rover.state.flags |= RoverWire.FLAG_LOCKED;
        assertEquals("LOCKED: press UNLOCK first", auto.planGoTo(LAT, LON).refusal());
        rover.state = FakeAutoPort.ready();
        rover.state.aux[RoverWire.REAR_DIFF] = RoverWire.POS_BETWEEN;
        assertEquals("Rear diff still moving: not at an end", auto.planGoTo(LAT, LON).refusal());
        rover.state = FakeAutoPort.ready();
        rover.state.aux[RoverWire.GEAR] = RoverWire.POS_UNKNOWN;
        assertEquals("Gear not known: not at an end", auto.planGoTo(LAT, LON).refusal());
        assertEquals("FRONT DIFF LOCKED, REAR DIFF OPEN, GEAR ?", auto.planGoTo(LAT, LON).outputs());
        rover.state = FakeAutoPort.ready();
        rover.state.flags &= ~RoverWire.FLAG_ARMED;
        rover.armed = false;
        assertEquals("Not armed: ARM first", auto.planGoTo(LAT, LON).refusal());
        rover.armed = true;
        rover.state = FakeAutoPort.ready();
        rover.fix = new AutoPort.Fix(59.9, 10.7, false, 0, 0, 0);
        assertEquals("No position: wait for GPS", auto.planGoTo(LAT, LON).refusal());
        rover.fix = null;
        assertEquals("No position: wait for GPS", auto.planGoTo(LAT, LON).refusal());
        rover.fix = new AutoPort.Fix(59.9, 10.7, true, 0, 0, 0);
        rover.state.flags &= ~RoverWire.FLAG_FC_LINK;
        assertEquals("The Pi has no link to the Pixhawk", auto.planGoTo(LAT, LON).refusal());
        rover.state = null;
        assertEquals("No word from the rover", auto.planGoTo(LAT, LON).refusal());
        rover.state = FakeAutoPort.ready();
        rover.pilot = false;
        assertEquals("No rover flown from here", auto.planGoTo(LAT, LON).refusal());
        rover.pilot = true;
        assertEquals("Already there", auto.planGoTo(59.9, 10.70001).refusal());
        assertTrue(rover.sent.isEmpty());
    }

    @Test
    void thePisOwnWordOnOutputsAndPositionCounts() {
        RoverDriveWire.State d = RoverDriveWire.State.of(rover.state);
        d.flags = RoverDriveWire.FLAG_POSITION_OK; // the Pi: outputs not OK, though each reads at an end
        rover.state.extras.put(RoverDriveWire.EXTRA_ID, d.encode());
        assertEquals("Diffs or gear not at an end", auto.planGoTo(LAT, LON).refusal());
        d.flags = RoverDriveWire.FLAG_OUTPUTS_OK;
        rover.state.extras.put(RoverDriveWire.EXTRA_ID, d.encode());
        assertEquals("Position not good enough yet: wait for GPS", auto.planGoTo(LAT, LON).refusal());
        rover.state.extras.clear(); // an older Pi without the entry: the PC's own reading only
        assertNull(auto.planGoTo(LAT, LON).refusal());
        assertEquals(RoverDriveWire.DEFAULT_AUTO_LIMIT_X10 / 10.0, auto.planGoTo(LAT, LON).speedKmh(), 1e-9);
    }

    @Test
    void aStaleStateIsNoWord() {
        assertNull(auto.planGoTo(LAT, LON).refusal());
        now += AutoCheck.STATE_FRESH_MS + 1; // nothing new from the rover
        assertEquals("No word from the rover", auto.planGoTo(LAT, LON).refusal());
        rover.again();
        assertNull(auto.planGoTo(LAT, LON).refusal());
    }

    @Test
    void goSendsOnePlaceThenDrivesArrivesAndHolds() {
        RoverAuto.Plan p = auto.planGoTo(LAT, LON);
        assertNull(auto.start(p));
        assertEquals(1, rover.sent.size());
        FcCommand c = rover.commands().get(0);
        assertEquals(FcCommand.GO_LOOK, c.kind, "the place, for the Pi to drive to in GUIDED by its rules");
        assertEquals(LAT, c.lat, 1e-7);
        assertEquals(LON, c.lon, 1e-7);
        assertEquals("GO HERE: ASKED", auto.status());
        assertArrayEquals(new double[]{LAT, LON}, auto.target());
        tick(500);
        assertTrue(auto.busy());
        rover.mode = RoverRules.MODE_GUIDED;
        tick(200);
        assertEquals("GO HERE: 111 m TO GO", auto.status());
        rover.fix = new AutoPort.Fix(59.9009, 10.7, true, 5.5, 0, 0); // 11 m left, moving
        tick(200);
        assertEquals("GO HERE: 11 m TO GO", auto.status());
        rover.fix = new AutoPort.Fix(LAT - 0.00001, LON, true, 0.3, 0, 0); // 1 m left, stopped
        tick(200);
        assertEquals("ARRIVED", auto.status());
        assertEquals(2, rover.sent.size());
        assertEquals(RoverRules.MODE_HOLD, rover.commands().get(1).mode, "HOLD on arrival");
        assertFalse(auto.busy());
        for (int i = 0; i < 30; i++) tick(200);
        assertEquals(2, rover.sent.size(), "nothing after");
    }

    @Test
    void theBoxCheckedAgainAtGo() {
        RoverAuto.Plan p = auto.planGoTo(LAT, LON);
        assertTrue(p.mayStart());
        rover.state.aux[RoverWire.FRONT_DIFF] = RoverWire.POS_BETWEEN; // moved while the box stood open
        assertEquals("Front diff still moving: not at an end", auto.start(p));
        assertTrue(rover.sent.isEmpty());
        rover.state = FakeAutoPort.ready();
        rover.name = "RoverBravo"; // another rover flown since
        assertEquals("Not the rover this was planned for", auto.start(p));
        assertTrue(rover.sent.isEmpty());
        RoverAuto.Plan refused = new RoverAuto(rover, () -> now).planGoTo(LAT, LON);
        rover.state.flags |= RoverWire.FLAG_LOCKED;
        assertNotNull(auto.start(refused));
        assertTrue(rover.sent.isEmpty());
    }

    @Test
    void refusedByThePiIsSaidAndNeverSentAgain() {
        assertNull(auto.start(auto.planGoTo(LAT, LON)));
        tick(300);
        rover.ack = new AutoPort.Ack(192, 2, now); // DENIED
        rover.state.aux[RoverWire.GEAR] = RoverWire.POS_BETWEEN;
        tick(100);
        assertEquals("REFUSED: Gear still moving: not at an end", auto.status());
        assertFalse(auto.busy());
        for (int i = 0; i < 30; i++) tick(200);
        assertEquals(1, rover.sent.size());
    }

    @Test
    void anOldAnswerIsNotThisOnesRefusal() {
        rover.ack = new AutoPort.Ack(192, 2, now - 1); // before this GO
        assertNull(auto.start(auto.planGoTo(LAT, LON)));
        tick(200);
        assertTrue(auto.busy());
        assertEquals("GO HERE: ASKED", auto.status());
    }

    @Test
    void notTakenIsSaidAndNeverSentAgain() {
        assertNull(auto.start(auto.planGoTo(LAT, LON)));
        for (int i = 0; i < 25; i++) tick(200);
        assertEquals("NOT TAKEN: still HOLD", auto.status());
        assertFalse(auto.busy());
        assertEquals(1, rover.sent.size());
    }

    @Test
    void stopAlwaysWinsAndNothingResumes() {
        assertNull(auto.start(auto.planGoTo(LAT, LON)));
        auto.stop("test");
        assertEquals(1, rover.stops);
        assertEquals("STOPPED", auto.status());
        assertNull(auto.target());
        rover.mode = RoverRules.MODE_GUIDED; // the place arrived late at the rover: the STOP's HOLD is what goes on
        for (int i = 0; i < 30; i++) tick(200);
        assertEquals(1, rover.sent.size(), "nothing sent again after STOP");
        assertEquals("STOPPED", auto.status());
        auto.stop("again"); // STOP with nothing under way: still goes
        assertEquals(2, rover.stops);
        rover.linkUp = false;
        auto.stop("no link");
        assertEquals("STOP NOT SENT", auto.status());
    }

    @Test
    void anyOtherModeEndsIt() {
        assertNull(auto.start(auto.planGoTo(LAT, LON)));
        rover.mode = RoverRules.MODE_GUIDED;
        tick(200);
        rover.mode = RoverRules.MODE_MANUAL; // the pilot's GO on the pad
        tick(200);
        assertEquals("ENDED: now MANUAL", auto.status());
        rover.mode = RoverRules.MODE_GUIDED;
        for (int i = 0; i < 10; i++) tick(200);
        assertEquals(1, rover.sent.size());
        assertFalse(auto.busy());
    }

    @Test
    void anotherLinkEndsIt() {
        assertNull(auto.start(auto.planGoTo(LAT, LON)));
        rover.mode = RoverRules.MODE_GUIDED;
        tick(200);
        rover.name = "RoverBravo";
        tick(200);
        assertEquals("ENDED: link changed", auto.status());
        assertEquals(1, rover.sent.size());
    }

    @Test
    void noLinkNoJob() {
        rover.linkUp = false;
        assertEquals("Not sent: no link to the rover", auto.start(auto.planGoTo(LAT, LON)));
        assertFalse(auto.busy());
    }

    private void tick(long ms) {
        now += ms;
        rover.again(); // the rover talks 5 times a second
        auto.tick();
    }
}
