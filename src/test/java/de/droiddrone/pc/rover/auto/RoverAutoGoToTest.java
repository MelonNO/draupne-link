package de.droiddrone.pc.rover.auto;

import de.droiddrone.common.FcCommand;
import de.droiddrone.pc.map.Mercator;
import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Click-to-go (rover round 2): the approval box's plan - target, distance, speed, the true diffs (round 4: no gear), or why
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
        assertEquals("FRONT DIFF LOCKED, REAR DIFF OPEN", p.outputs());
        assertTrue(rover.sent.isEmpty(), "a plan sends nothing");
        assertEquals(0, rover.stops);
    }

    @Test
    void refusalsInPlainWords() {
        rover.state.flags &= ~RoverWire.FLAG_FC_LINK; // round 6: the lock is gone - the next refusal in line
        assertEquals("The Pi has no link to the Pixhawk", auto.planGoTo(LAT, LON).refusal());
        rover.state = FakeAutoPort.ready();
        rover.state.aux[RoverWire.REAR_DIFF] = RoverWire.POS_BETWEEN;
        assertEquals("Rear diff still moving: not at an end", auto.planGoTo(LAT, LON).refusal());
        rover.state = FakeAutoPort.ready();
        rover.state.aux[RoverWire.FRONT_DIFF] = RoverWire.POS_UNKNOWN;
        assertEquals("Front diff not known: not at an end", auto.planGoTo(LAT, LON).refusal());
        assertEquals("FRONT DIFF ?, REAR DIFF OPEN", auto.planGoTo(LAT, LON).outputs());
        rover.state = FakeAutoPort.ready();
        rover.state.aux[RoverWire.GEAR] = RoverWire.POS_BETWEEN; // round 4: the gear's place means nothing any more
        assertNull(auto.planGoTo(LAT, LON).refusal());
        rover.state = FakeAutoPort.ready();
        rover.state.flags &= ~RoverWire.FLAG_ARMED;
        rover.armed = false;
        // round 11 (G1, the pilot: "GO arms and drives"): a rover both words say is disarmed is offered GO HERE - it arms first
        assertNull(auto.planGoTo(LAT, LON).refusal());
        assertTrue(auto.planGoTo(LAT, LON).arms());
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
        assertEquals("A diff not at an end", auto.planGoTo(LAT, LON).refusal());
        d.flags = RoverDriveWire.FLAG_OUTPUTS_OK;
        rover.state.extras.put(RoverDriveWire.EXTRA_ID, d.encode());
        assertEquals("Position not good enough yet: wait for GPS", auto.planGoTo(LAT, LON).refusal());
        rover.state.extras.clear(); // an older Pi without the entry: the PC's own reading only
        assertNull(auto.planGoTo(LAT, LON).refusal());
        assertEquals(RoverDriveWire.DEFAULT_AUTO_LIMIT_X10 / 10.0, auto.planGoTo(LAT, LON).speedKmh(), 1e-9);
    }

    @Test
    void aRoverThatSwitchesNoDiffsHasNoneToWaitFor() {
        for (int i = 0; i < 3; i++) rover.state.aux[i] = RoverWire.POS_UNKNOWN; // no outputs part on its Pi
        assertNull(auto.planGoTo(LAT, LON).refusal(), "the Pi says its outputs are fine");
        assertEquals("none switched by this rover", auto.planGoTo(LAT, LON).outputs());
        RoverDriveWire.State d = RoverDriveWire.State.of(rover.state);
        d.flags = RoverDriveWire.FLAG_POSITION_OK;
        rover.state.extras.put(RoverDriveWire.EXTRA_ID, d.encode());
        assertEquals("Front diff not known: not at an end", auto.planGoTo(LAT, LON).refusal(), "the Pi does not say so");
        rover.state.extras.clear();
        assertEquals("Front diff not known: not at an end", auto.planGoTo(LAT, LON).refusal(), "an older Pi: the PC's own reading");
    }

    /**
     * The coordinator's rule (ArduRover 4.7.3: RTL asked while disarmed raises an internal error, then it refuses to arm
     * until restarted): nothing self-driving is asked of a rover that is not armed by both words - its telemetry and its
     * Pi's flag.
     */
    @Test
    void onlyAnArmedRoverIsAskedAnything() {
        rover.state.flags &= ~RoverWire.FLAG_ARMED; // the Pi says disarmed, the telemetry still armed
        assertEquals(AutoCheck.ARM_FIRST, auto.planGoTo(LAT, LON).refusal());
        rover.state = FakeAutoPort.ready();
        rover.armed = false; // the telemetry says disarmed, the Pi's flag still armed
        RoverRoute r = new RoverRoute("Track", java.util.List.of(new RoverRoute.Point(LAT, LON)), 5, false);
        for (RoverAuto.Plan p : new RoverAuto.Plan[]{auto.planGoTo(LAT, LON), auto.planHome(), auto.planHomeTrack(), auto.planRoute(r)}) {
            assertEquals(AutoCheck.ARM_FIRST, p.refusal(), p.kind().toString());
        }
        auto.setHomePoint(LAT, LON);
        assertEquals(AutoCheck.ARM_FIRST, auto.planHomePoint().refusal());
        // plans made armed, the rover disarmed before GO: nothing goes
        rover.armed = true;
        RoverAuto.Plan go = auto.planGoTo(LAT, LON), home = auto.planHome(), route = auto.planRoute(r);
        assertNull(go.refusal());
        rover.armed = false;
        assertEquals(AutoCheck.ARM_FIRST, auto.start(go));
        assertEquals(AutoCheck.ARM_FIRST, auto.start(home));
        assertEquals(AutoCheck.ARM_FIRST, auto.startRoute(route, r, false));
        assertTrue(rover.sent.isEmpty());
        assertTrue(rover.places.isEmpty());
        assertTrue(rover.uploads.isEmpty());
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
        assertTrue(rover.sent.isEmpty(), "no command: the place goes through the rover's tunnel (DO_REPOSITION)");
        assertEquals(1, rover.places.size());
        assertArrayEquals(new double[]{LAT, LON, 6.0 / 3.6}, rover.places.get(0), 1e-9, "at the self-driving limit, m/s");
        assertEquals("GO HERE: ASKED", auto.status());
        assertArrayEquals(new double[]{LAT, LON}, auto.target());
        tick(500);
        assertTrue(auto.busy());
        rover.tunnelAnswers(null); // ArduRover took it
        assertEquals(1, rover.placesSent.size());
        rover.mode = RoverRules.MODE_GUIDED;
        tick(200);
        assertEquals("GO HERE: 111 m TO GO", auto.status());
        rover.fix = new AutoPort.Fix(59.9009, 10.7, true, 5.5, 0, 0); // 11 m left, moving
        tick(200);
        assertEquals("GO HERE: 11 m TO GO", auto.status());
        rover.fix = new AutoPort.Fix(LAT - 0.00001, LON, true, 0.3, 0, 0); // 1 m left, stopped
        tick(200);
        assertEquals("ARRIVED", auto.status());
        assertEquals(1, rover.sent.size());
        assertEquals(RoverRules.MODE_HOLD, rover.commands().get(0).mode, "HOLD on arrival");
        assertFalse(auto.busy());
        rover.mode = RoverRules.MODE_HOLD;
        for (int i = 0; i < 30; i++) tick(200);
        assertEquals(1, rover.sent.size(), "nothing after");
        assertEquals(1, rover.places.size());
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
        rover.state.flags &= ~RoverWire.FLAG_FC_LINK;
        assertNotNull(auto.start(refused));
        assertTrue(rover.sent.isEmpty());
        assertTrue(rover.places.isEmpty());
    }

    @Test
    void refusedByThePiIsSaidAndNeverSentAgain() {
        assertNull(auto.start(auto.planGoTo(LAT, LON)));
        tick(300);
        rover.state.aux[RoverWire.REAR_DIFF] = RoverWire.POS_BETWEEN;
        rover.tunnelAnswers("the rover said no, or did not answer"); // the Pi kept it from the Pixhawk
        assertEquals("REFUSED: Rear diff still moving: not at an end", auto.status(), "the PC's own reading of why");
        assertFalse(auto.busy());
        rover.state = FakeAutoPort.ready();
        assertNull(auto.start(auto.planGoTo(LAT, LON)));
        rover.tunnelAnswers(RoverGuided.refused(4));
        assertEquals("REFUSED: ArduRover could not take GUIDED (no position estimate yet?)", auto.status(), "nothing the PC sees: ArduRover's own word");
        for (int i = 0; i < 30; i++) tick(200);
        assertEquals(2, rover.places.size(), "never sent again by itself");
        assertTrue(rover.sent.isEmpty());
    }

    /** SITL: ArduRover answered the place FAILED and still went into GUIDED (standing, no target): it is held. */
    @Test
    void aStartRefusedThatEnteredGuidedAnywayIsHeld() {
        assertNull(auto.start(auto.planGoTo(LAT, LON)));
        rover.tunnelAnswers(RoverGuided.refused(4));
        assertEquals(0, rover.stops);
        rover.mode = RoverRules.MODE_GUIDED;
        tick(200);
        assertEquals(1, rover.stops, "HOLD");
        rover.mode = RoverRules.MODE_HOLD;
        for (int i = 0; i < 30; i++) tick(200);
        assertEquals(1, rover.stops);
        assertTrue(rover.log.stream().anyMatch(l -> l.startsWith("HOLD: the rover showed GUIDED")), rover.log.toString());
    }

    @Test
    void aRefusedModeCommandIsKnownByItsAnswer() {
        rover.ack = new AutoPort.Ack(176, 2, now - 1); // an answer from before this HOME: not its refusal
        assertNull(auto.start(auto.planHome()));
        tick(200);
        assertTrue(auto.busy());
        assertEquals("HOME: ASKED", auto.status());
        rover.ack = new AutoPort.Ack(176, 2, now); // DENIED
        tick(100);
        assertEquals("REFUSED: the rover's rules", auto.status());
        assertFalse(auto.busy());
    }

    @Test
    void notTakenIsSaidAndNeverSentAgain() {
        assertNull(auto.start(auto.planGoTo(LAT, LON)));
        for (int i = 0; i < 39; i++) tick(200);
        assertTrue(auto.busy(), "the tunnel's answer waited for up to 8 s");
        tick(300);
        assertEquals("NOT TAKEN: still HOLD", auto.status());
        assertFalse(auto.busy());
        assertEquals(1, rover.places.size());
        // answered (taken by ArduRover) but the mode never shows GUIDED
        assertNull(auto.start(auto.planGoTo(LAT, LON)));
        rover.tunnelAnswers(null);
        for (int i = 0; i < 20; i++) tick(200);
        assertTrue(auto.busy());
        tick(300);
        assertEquals("NOT TAKEN: still HOLD", auto.status());
        assertEquals(2, rover.places.size());
    }

    @Test
    void stopBeforeThePlaceWentKeepsItFromGoing() {
        assertNull(auto.start(auto.planGoTo(LAT, LON)));
        auto.stop("screen"); // while the tunnel still opens
        rover.tunnelAnswers(null);
        assertTrue(rover.placesSent.isEmpty(), "asked right before it goes: not wanted, not sent");
        assertEquals("CANCELLED", auto.status());
    }

    @Test
    void thePilotsStopOrGoElsewhereEndsItToo() {
        assertNull(auto.start(auto.planGoTo(LAT, LON)));
        auto.pilotActed("STOP"); // the pad's View, the rover's own STOP button, the mode bar
        rover.tunnelAnswers(null);
        assertTrue(rover.placesSent.isEmpty());
        assertEquals("CANCELLED", auto.status());
        assertNull(auto.start(auto.planGoTo(LAT, LON)));
        auto.pilotActed("GO"); // the pilot drives by hand
        rover.tunnelAnswers(null);
        assertTrue(rover.placesSent.isEmpty());
        assertEquals("ENDED: GO", auto.status());
    }

    @Test
    void aStartThatOvertookTheStopIsHeldAgain() {
        assertNull(auto.start(auto.planGoTo(LAT, LON)));
        rover.tunnelAnswers(null);
        auto.stop("screen");
        assertEquals(1, rover.stops);
        rover.mode = RoverRules.MODE_GUIDED; // the place overtook the HOLD on the way
        tick(200);
        assertEquals(2, rover.stops, "held again");
        tick(200);
        assertEquals(2, rover.stops, "not more than twice a second");
        tick(400);
        assertEquals(3, rover.stops);
        rover.mode = RoverRules.MODE_HOLD;
        for (int i = 0; i < 30; i++) tick(200);
        assertEquals(3, rover.stops);
        rover.mode = RoverRules.MODE_RTL; // long after the STOP: not this guard's (the rover's own drive back)
        tick(200);
        assertEquals(3, rover.stops);
    }

    @Test
    void stopAlwaysWinsAndNothingResumes() {
        assertNull(auto.start(auto.planGoTo(LAT, LON)));
        auto.stop("test");
        assertEquals(1, rover.stops);
        assertEquals("CANCELLED", auto.status());
        assertNull(auto.target());
        rover.mode = RoverRules.MODE_HOLD;
        for (int i = 0; i < 30; i++) tick(200);
        assertTrue(rover.sent.isEmpty(), "nothing sent again after STOP");
        assertEquals("CANCELLED", auto.status());
        auto.stop("again"); // STOP with nothing under way: still goes
        assertEquals(2, rover.stops);
        rover.linkUp = false;
        auto.stop("no link");
        assertEquals("CANCEL NOT SENT", auto.status());
    }

    @Test
    void anyOtherModeEndsIt() {
        assertNull(auto.start(auto.planGoTo(LAT, LON)));
        rover.tunnelAnswers(null);
        rover.mode = RoverRules.MODE_GUIDED;
        tick(200);
        rover.mode = RoverRules.MODE_MANUAL; // the pilot's GO on the pad
        tick(200);
        assertEquals("ENDED: now MANUAL", auto.status());
        rover.mode = RoverRules.MODE_GUIDED;
        for (int i = 0; i < 10; i++) tick(200);
        assertTrue(rover.sent.isEmpty());
        assertEquals(1, rover.places.size());
        assertFalse(auto.busy());
    }

    @Test
    void anotherLinkEndsIt() {
        assertNull(auto.start(auto.planGoTo(LAT, LON)));
        rover.tunnelAnswers(null);
        rover.mode = RoverRules.MODE_GUIDED;
        tick(200);
        rover.name = "RoverBravo";
        tick(200);
        assertEquals("ENDED: link changed", auto.status());
        assertTrue(rover.sent.isEmpty());
    }

    @Test
    void noLinkNoJob() {
        rover.linkUp = false;
        assertEquals("Not sent: no link to the rover", auto.start(auto.planHome()));
        assertFalse(auto.busy());
    }

    private void tick(long ms) {
        now += ms;
        rover.again(); // the rover talks 5 times a second
        auto.tick();
    }
}
