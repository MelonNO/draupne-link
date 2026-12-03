package de.droiddrone.pc.rover.auto;

import de.droiddrone.pc.rover.RoverSets;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 11 (G1, the pilot: "GO arms and drives"): GO HERE on a rover both its words say is DISARMED - the plan says
 * ARMS AND DRIVES, GO asks the rover's Pi to arm it (one request, the approval's own), the place goes only once the
 * rover says ARMED, then today's GO HERE to the end. Refusals in the pilot's words; STOP and a DISARM always win; nothing
 * is asked again by itself. HOME and routes are not changed: they still want an armed rover. The rover made up.
 */
class RoverAutoArmToDriveTest {
    /** FakeAutoPort with the arming request, its answer, the sticks and the Pixhawk's reason. */
    static final class ArmPort extends FakeAutoPort {
        int armRequests;
        AutoPort.SetAnswer answer;
        String sticksWhy;
        boolean armOnItsWay;
        String reason;
        long reasonSince = Long.MIN_VALUE;

        @Override
        public boolean armToDrive() {
            armRequests++;
            return linkUp;
        }

        @Override
        public AutoPort.SetAnswer setAnswer(int item) {
            return item == RoverWire.SET_ARM_TO_DRIVE ? answer : null;
        }

        @Override
        public String sticksWhy() {
            return sticksWhy;
        }

        @Override
        public boolean armOnItsWay() {
            return armOnItsWay;
        }

        @Override
        public String armReason(long since) {
            reasonSince = since;
            return reason;
        }

        void disarmed() {
            state.flags &= ~RoverWire.FLAG_ARMED;
            armed = false;
            again();
        }

        void nowArmed() {
            state.flags |= RoverWire.FLAG_ARMED;
            armed = true;
            again();
        }
    }

    private final ArmPort rover = new ArmPort();
    private long now = 10_000;
    private final RoverAuto auto = new RoverAuto(rover, () -> now);
    private static final double LAT = 59.901, LON = 10.7;

    {
        rover.disarmed();
    }

    private void tick(long ms) {
        now += ms;
        rover.again();
        auto.tick();
    }

    @Test
    void aDisarmedRoverIsOfferedGoHereThatArmsAndDrives() {
        RoverAuto.Plan p = auto.planGoTo(LAT, LON);
        assertTrue(p.mayStart(), String.valueOf(p.refusal()));
        assertTrue(p.arms(), "the plan says it arms");
        assertTrue(p.lines().stream().anyMatch(l -> l.contains(AutoCheck.ARMS_AND_DRIVES)), p.lines().toString());
        rover.nowArmed();
        assertFalse(auto.planGoTo(LAT, LON).arms(), "armed: it only drives");
        assertTrue(auto.planGoTo(LAT, LON).lines().stream().noneMatch(l -> l.contains(AutoCheck.ARMS_AND_DRIVES)));
        assertEquals(0, rover.armRequests, "a plan asks nothing");
    }

    @Test
    void goArmsFirstThenTheOnePlaceThenDrivesArrivesAndHolds() {
        assertNull(auto.start(auto.planGoTo(LAT, LON)));
        assertEquals(1, rover.armRequests);
        assertTrue(rover.places.isEmpty(), "no place before it is armed");
        assertEquals("GO HERE: ARMING", auto.status());
        tick(200);
        tick(200);
        assertTrue(rover.places.isEmpty());
        rover.answer = new AutoPort.SetAnswer(RoverWire.RESULT_DONE, now);
        rover.nowArmed();
        tick(200);
        assertEquals(1, rover.places.size(), "armed: the place goes");
        assertEquals("GO HERE: ASKED", auto.status());
        rover.tunnelAnswers(null);
        rover.mode = RoverRules.MODE_GUIDED;
        tick(200);
        assertEquals("GO HERE: 111 m TO GO", auto.status());
        rover.fix = new AutoPort.Fix(LAT - 0.00001, LON, true, 0.3, 0, 0);
        tick(200);
        assertEquals("ARRIVED", auto.status());
        assertEquals(RoverRules.MODE_HOLD, rover.commands().get(0).mode, "HOLD on arrival, armed - as GO HERE always ended");
        rover.mode = RoverRules.MODE_HOLD;
        for (int i = 0; i < 30; i++) tick(200);
        assertEquals(1, rover.armRequests, "never asked again");
        assertEquals(1, rover.places.size());
    }

    @Test
    void refusedBeforeGoInPlainWords() {
        rover.sticksWhy = "release the trigger";
        assertEquals("Sticks not at rest: release the trigger", auto.planGoTo(LAT, LON).refusal());
        rover.sticksWhy = null;
        rover.armOnItsWay = true;
        assertEquals("ARM on its way: wait", auto.planGoTo(LAT, LON).refusal());
        rover.armOnItsWay = false;
        rover.mode = RoverRules.MODE_GUIDED; // disarmed in GUIDED (it stays in its mode when disarmed)
        assertEquals("Arms only in HOLD or MANUAL (now GUIDED)", auto.planGoTo(LAT, LON).refusal());
        rover.mode = RoverRules.MODE_MANUAL;
        assertNull(auto.planGoTo(LAT, LON).refusal());
        rover.state.aux[RoverWire.REAR_DIFF] = RoverWire.POS_BETWEEN;
        assertEquals("Rear diff still moving: not at an end", auto.planGoTo(LAT, LON).refusal());
        rover.state.aux[RoverWire.REAR_DIFF] = RoverWire.POS_OFF;
        rover.fix = null;
        assertEquals("No position: wait for GPS", auto.planGoTo(LAT, LON).refusal());
        rover.fix = new AutoPort.Fix(59.9, 10.7, true, 0, 0, 0);
        rover.pilot = false; // a watcher's or a spectator's PC
        assertEquals("No rover flown from here", auto.planGoTo(LAT, LON).refusal());
        assertNotNull(auto.start(auto.planGoTo(LAT, LON)), "nothing starts from a watcher's PC");
        rover.pilot = true;
        rover.sticksWhy = "centre steering";
        assertEquals("Sticks not at rest: centre steering", auto.start(auto.planGoTo(LAT, LON)), "judged again at GO");
        assertEquals(0, rover.armRequests);
        assertTrue(rover.places.isEmpty() && rover.sent.isEmpty());
    }

    @Test
    void theRoversNoIsSaidAndNothingIsAskedAgain() {
        long goAt = now;
        assertNull(auto.start(auto.planGoTo(LAT, LON)));
        rover.reason = "Battery 1 below minimum arming voltage";
        rover.answer = new AutoPort.SetAnswer(RoverWire.RESULT_DID_NOT_MOVE, now + 100);
        tick(200);
        assertEquals("NOT ARMED: The Pixhawk said no: Battery 1 below minimum arming voltage", auto.status());
        assertFalse(auto.busy());
        assertEquals(goAt, rover.reasonSince, "its reason from after the request only");
        for (int[] c : new int[][]{{RoverWire.RESULT_BAD_VALUE}, {RoverWire.RESULT_REFUSED_MODE}, {RoverSets.RESULT_NO_ANSWER},
                {RoverWire.RESULT_UNKNOWN_ITEM}}) {
            assertNull(auto.start(auto.planGoTo(LAT, LON)));
            rover.answer = new AutoPort.SetAnswer(c[0], now + 1);
            tick(200);
            assertFalse(auto.busy(), "ended: " + c[0]);
        }
        assertTrue(rover.places.isEmpty(), "no place to a rover that did not arm");
        rover.answer = new AutoPort.SetAnswer(RoverWire.RESULT_BAD_VALUE, now);
        assertNull(auto.start(auto.planGoTo(LAT, LON)));
        rover.answer = new AutoPort.SetAnswer(RoverWire.RESULT_BAD_VALUE, now + 1);
        tick(200);
        assertEquals("NOT ARMED: too old - GO again", auto.status());
        assertNull(auto.start(auto.planGoTo(LAT, LON)));
        rover.answer = new AutoPort.SetAnswer(RoverWire.RESULT_REFUSED_MODE, now + 1);
        rover.sticksWhy = "release the trigger"; // pressed in between: the PC's own reading of why
        tick(200);
        assertEquals("NOT ARMED: Sticks not at rest: release the trigger", auto.status());
        int asked = rover.armRequests;
        for (int i = 0; i < 30; i++) tick(200);
        assertEquals(asked, rover.armRequests, "never asked again by itself");
        assertTrue(rover.places.isEmpty());
    }

    @Test
    void anAnswerFromBeforeThisGoIsNotItsAnswer() {
        rover.answer = new AutoPort.SetAnswer(RoverWire.RESULT_REFUSED_MODE, now - 1);
        assertNull(auto.start(auto.planGoTo(LAT, LON)));
        tick(200);
        assertTrue(auto.busy());
        assertEquals("GO HERE: ARMING", auto.status());
    }

    @Test
    void noAnswerInTimeEndsItAndALateArmGetsNoPlace() {
        assertNull(auto.start(auto.planGoTo(LAT, LON)));
        for (int i = 0; i < RoverAuto.ARM_WAIT_MS / 200 - 1; i++) tick(200);
        assertTrue(auto.busy());
        tick(400);
        assertEquals("NOT ARMED: no answer", auto.status());
        assertFalse(auto.busy());
        rover.nowArmed(); // armed late after all
        for (int i = 0; i < 20; i++) tick(200);
        assertTrue(rover.places.isEmpty(), "the approval is over: no place");
        assertEquals(1, rover.armRequests);
    }

    @Test
    void stopOrViewWhileArmingKeepsThePlaceFromGoing() {
        assertNull(auto.start(auto.planGoTo(LAT, LON)));
        auto.pilotActed("STOP"); // View's tap, the map's STOP
        assertEquals("CANCELLED", auto.status());
        rover.answer = new AutoPort.SetAnswer(RoverWire.RESULT_DONE, now + 1);
        rover.nowArmed();
        for (int i = 0; i < 20; i++) tick(200);
        assertTrue(rover.places.isEmpty(), "cancelled: no place");
        rover.disarmed();
        assertNull(auto.start(auto.planGoTo(LAT, LON)));
        auto.stop("screen");
        rover.nowArmed();
        for (int i = 0; i < 20; i++) tick(200);
        assertTrue(rover.places.isEmpty());
    }

    /** Any trigger press ends it: pressed while the Pi arms the rover, the place never goes (the Pi's own rule ends a drive). */
    @Test
    void aTriggerPressedWhileItArmsKeepsThePlaceFromGoing() {
        assertNull(auto.start(auto.planGoTo(LAT, LON)));
        rover.sticksWhy = "release the trigger";
        rover.answer = new AutoPort.SetAnswer(RoverWire.RESULT_DONE, now + 1);
        rover.nowArmed();
        tick(200);
        assertTrue(rover.places.isEmpty(), "no place with the trigger pressed");
        assertEquals("CANCELLED: release the trigger", auto.status());
        assertFalse(auto.busy());
        rover.sticksWhy = null;
        for (int i = 0; i < 20; i++) tick(200);
        assertTrue(rover.places.isEmpty(), "nothing goes on by itself");
    }

    @Test
    void aDisarmAfterTheArmEndsItAndNothingResumes() {
        assertNull(auto.start(auto.planGoTo(LAT, LON)));
        rover.answer = new AutoPort.SetAnswer(RoverWire.RESULT_DONE, now + 1);
        rover.nowArmed();
        tick(200);
        assertEquals(1, rover.places.size());
        rover.disarmed(); // Menu held: DISARM
        tick(200);
        assertEquals("ENDED: DISARMED", auto.status());
        assertFalse(auto.busy());
        rover.tunnelAnswers(null); // the place's answer late
        assertTrue(rover.placesSent.isEmpty(), "not sent after the DISARM");
        for (int i = 0; i < 20; i++) tick(200);
        assertEquals(1, rover.armRequests);
        assertEquals(1, rover.places.size());
    }

    @Test
    void whatThePilotSawIsWhatGoDoes() {
        rover.nowArmed();
        RoverAuto.Plan drives = auto.planGoTo(LAT, LON);
        rover.disarmed(); // disarmed while the box showed "drives"
        assertEquals("Not armed now: look again", auto.start(drives));
        assertEquals(0, rover.armRequests);
        RoverAuto.Plan arms = auto.planGoTo(LAT, LON);
        rover.nowArmed(); // armed meanwhile (Menu): it only drives
        assertNull(auto.start(arms));
        assertEquals(0, rover.armRequests);
        assertEquals(1, rover.places.size());
    }

    @Test
    void homeAndRoutesStillWantAnArmedRover() {
        assertEquals(AutoCheck.ARM_FIRST, auto.planHome().refusal());
        assertEquals(AutoCheck.ARM_FIRST, auto.planHomeTrack().refusal());
        auto.setHomePoint(LAT, LON);
        assertEquals(AutoCheck.ARM_FIRST, auto.planHomePoint().refusal());
        assertFalse(auto.planHome().arms());
        RoverRoute r = new RoverRoute("Track", java.util.List.of(new RoverRoute.Point(LAT, LON)), 5, false);
        assertEquals(AutoCheck.ARM_FIRST, auto.planRoute(r).refusal());
    }

    @Test
    void wordsThatDisagreeAreNoGo() {
        rover.state.flags |= RoverWire.FLAG_ARMED; // the Pi says armed, the telemetry not (yet)
        rover.again();
        assertEquals(AutoCheck.ARM_FIRST, auto.planGoTo(LAT, LON).refusal());
        assertFalse(auto.planGoTo(LAT, LON).arms());
    }
}
