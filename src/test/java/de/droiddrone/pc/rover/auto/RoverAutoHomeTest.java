package de.droiddrone.pc.rover.auto;

import de.droiddrone.common.FcCommand;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * HOME (rover round 2): back to where it was armed (ArduRover's RTL), to the home point the pilot set on the map
 * (GUIDED there), or the way it came (SMART_RTL, "HOME (TRACK)"); each only by the approval box's GO, arrived = HOLD.
 * STOP is one call that always goes and always wins; nothing resumes by itself. The rover made up.
 */
class RoverAutoHomeTest {
    private final FakeAutoPort rover = new FakeAutoPort();
    private long now = 50_000;
    private final RoverAuto auto = new RoverAuto(rover, () -> now);

    {
        rover.fix = new AutoPort.Fix(59.902, 10.7, true, 0, 0, 0); // about 222 m north of home
    }

    @Test
    void homeIsRtlToWhereItWasArmed() {
        RoverAuto.Plan p = auto.planHome();
        assertNull(p.refusal());
        assertEquals(59.9, p.lat(), 1e-9);
        assertEquals(222, Math.round(p.distanceM()));
        assertTrue(rover.sent.isEmpty());
        assertNull(auto.start(p));
        assertEquals(RoverRules.MODE_RTL, rover.commands().get(0).mode);
        assertEquals("HOME: ASKED", auto.status());
        rover.mode = RoverRules.MODE_RTL;
        tick(200);
        assertEquals("HOME: 222 m TO GO", auto.status());
        rover.fix = new AutoPort.Fix(59.90001, 10.7, true, 0.2, 0, 0);
        tick(200);
        assertEquals("ARRIVED", auto.status());
        assertEquals(RoverRules.MODE_HOLD, rover.commands().get(1).mode);
        for (int i = 0; i < 20; i++) tick(200);
        assertEquals(2, rover.sent.size());
    }

    /** SITL: RTL alone drove 8.1 km/h (WP_SPEED) with a 6 km/h limit; RTL then DO_CHANGE_SPEED 1.67: 6.5 peak. */
    @Test
    void homeGetsTheSelfDrivingLimitOnceItDrivesOrIsHeld() {
        assertNull(auto.start(auto.planHome()));
        tick(200);
        assertTrue(rover.limits.isEmpty(), "not before RTL shows (in HOLD ArduRover refuses it)");
        rover.mode = RoverRules.MODE_RTL;
        tick(200);
        assertEquals(List.of(6.0 / 3.6), rover.limits);
        tick(200);
        assertEquals(1, rover.limits.size(), "once");
        assertTrue(auto.busy());
        // the same again, the limit not taken: HOLD
        auto.stop("test");
        rover.mode = RoverRules.MODE_HOLD;
        tick(5000);
        rover.limitAnswer = "the self-driving limit was not taken: held (ArduRover refused (4))";
        assertNull(auto.start(auto.planHomeTrack()));
        rover.mode = RoverRules.MODE_SMART_RTL;
        int stops = rover.stops;
        tick(200);
        assertEquals(stops + 1, rover.stops, "held");
        assertEquals("HELD: the self-driving limit was not taken: held (ArduRover refused (4))", auto.status());
        assertFalse(auto.busy());
    }

    @Test
    void homeWithTheArmedSpotNotKnownHereStillAsksTheRover() {
        rover.home = null;
        RoverAuto.Plan p = auto.planHome();
        assertNull(p.refusal(), "ArduRover keeps its own home; the PC only lacks it for the box");
        assertTrue(Double.isNaN(p.distanceM()));
        assertTrue(p.lines().get(0).contains("not known here"));
        assertNull(auto.start(p));
        assertEquals(RoverRules.MODE_RTL, rover.commands().get(0).mode);
        assertNull(auto.target(), "no point to mark");
    }

    @Test
    void homeTrackIsSmartRtl() {
        assertNull(auto.start(auto.planHomeTrack()));
        assertEquals(RoverRules.MODE_SMART_RTL, rover.commands().get(0).mode);
        rover.mode = RoverRules.MODE_SMART_RTL;
        tick(200);
        assertEquals(RoverAuto.Kind.HOME_TRACK, auto.running());
        assertTrue(auto.status().startsWith("HOME (TRACK): "), auto.status());
    }

    @Test
    void homePointIsGuidedToThePointSet() {
        assertNull(auto.planHomePoint(), "none set");
        auto.setHomePoint(59.903, 10.701);
        RoverAuto.Plan p = auto.planHomePoint();
        assertEquals(RoverAuto.Kind.HOME_POINT, p.kind());
        assertNull(auto.start(p));
        assertTrue(rover.sent.isEmpty());
        assertEquals(59.903, rover.places.get(0)[0], 1e-9, "GUIDED to the point through the rover's tunnel");
        assertEquals(10.701, rover.places.get(0)[1], 1e-9);
        auto.clearHomePoint();
        assertNull(auto.planHomePoint());
        auto.setHomePoint(91, 0);
        assertNull(auto.homePoint(), "off the globe: not taken");
    }

    @Test
    void homeIsRefusedForTheSameReasons() {
        rover.state.aux[RoverWire.FRONT_DIFF] = RoverWire.POS_BETWEEN;
        assertEquals("Front diff still moving: not at an end", auto.planHome().refusal());
        assertEquals("Front diff still moving: not at an end", auto.start(auto.planHome()));
        assertEquals("Front diff still moving: not at an end", auto.start(auto.planHomeTrack()));
        assertTrue(rover.sent.isEmpty());
    }

    @Test
    void stopDuringHomeEndsItAndTheRtlNeverComesBack() {
        assertNull(auto.start(auto.planHome()));
        rover.mode = RoverRules.MODE_RTL;
        tick(200);
        auto.stop("pad");
        assertEquals(1, rover.stops);
        rover.mode = RoverRules.MODE_HOLD;
        for (int i = 0; i < 30; i++) tick(200);
        assertEquals(1, rover.sent.size(), "only the RTL; HOLD went by the STOP");
        assertEquals("CANCELLED", auto.status());
        assertFalse(auto.busy());
    }

    @Test
    void theLinkLossHoldEndsItToo() {
        assertNull(auto.start(auto.planHome()));
        rover.mode = RoverRules.MODE_RTL;
        tick(200);
        rover.mode = RoverRules.MODE_HOLD; // the Pi's link-loss HOLD
        tick(200);
        assertEquals("ENDED: now HOLD", auto.status());
        rover.mode = RoverRules.MODE_RTL; // the rover's own drive back after its wait: not this PC's job
        for (int i = 0; i < 10; i++) tick(200);
        assertEquals(1, rover.sent.size());
        assertFalse(auto.busy());
    }

    private void tick(long ms) {
        now += ms;
        rover.again();
        auto.tick();
    }
}
