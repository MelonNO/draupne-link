package de.droiddrone.pc.rover;

import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import static de.droiddrone.pc.rover.PadLayout.Control.button;
import static de.droiddrone.pc.rover.PadLayout.Control.stick;
import static de.droiddrone.pc.rover.PadLayout.Control.trigger;
import static de.droiddrone.pc.rover.PadLayout.Fn.*;
import static de.droiddrone.pc.rover.PadState.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 10 (the pilot's order: what the calibration learns is what drives): the stick path reads every control through
 * the layout - a reversed steering stick steers the other way, a function moved to another control works there and no
 * longer on the old one; the stick half used to accelerate gives nothing on its other side unless that side brakes; the
 * "seen released once" rule and "at rest" are judged on the controls that HAVE throttle and brake; ARM is the mapped
 * control held 1 s with the steering and the throttle at rest on THEIR controls; a layout put in resets the mapper as a
 * lost pad does (no held button is a press, the throttle's controls must read released again).
 */
class PadRemapDrivesTest {
    long now = 10_000;

    static PadState rest() {
        return PadState.rest();
    }

    /** A mapper on this layout, its throttle's controls seen released once. */
    PadMapper mapper(PadLayout l) {
        PadMapper m = new PadMapper();
        m.layout(l);
        m.next(rest(), now);
        return m;
    }

    @Test
    void aReversedSteeringStickSteersTheOtherWay() {
        PadMapper m = mapper(PadLayout.DEFAULT.with(STEER, stick(LEFT_X, -1)));
        assertEquals(1000, m.next(rest().with(LEFT_X, 1f), now += 20).steeringUs(), "pushed right: left now");
        assertEquals(2000, m.next(rest().with(LEFT_X, -1f), now += 20).steeringUs(), "pushed left: right");
        assertEquals(1500, m.next(rest().with(LEFT_X, 0.08f), now += 20).steeringUs(), "the dead zone as before");
    }

    @Test
    void steeringMovedToTheOtherStickWorksThereOnly() {
        PadLayout l = PadLayout.DEFAULT.with(STEER, stick(RIGHT_X, 1));
        assertNull(l.get(CAM_YAW), "the camera lost its axis");
        PadMapper m = mapper(l);
        PadReading r = m.next(rest().with(RIGHT_X, 1f), now += 20);
        assertEquals(2000, r.steeringUs());
        assertEquals(0, r.yawRate(), "no camera from it any more");
        assertEquals(1500, m.next(rest().with(LEFT_X, 1f), now += 20).steeringUs(), "the left stick steers nothing");
    }

    @Test
    void aStickHalfAcceleratesAndItsOtherSideGivesNothingUnlessItBrakes() {
        PadMapper m = mapper(PadLayout.DEFAULT.with(ACCELERATE, stick(LEFT_Y, -1)));
        PadReading up = m.next(rest().with(LEFT_Y, -1f), now += 20);
        assertEquals(2000, up.throttleUs(), "stick up: full forward");
        assertFalse(up.triggersReleased());
        PadReading down = m.next(rest().with(LEFT_Y, 1f), now += 20);
        assertEquals(1500, down.throttleUs(), "stick down: nothing - that side is no one's");
        assertTrue(down.triggersReleased(), "at rest as far as the throttle goes");
        assertEquals(1500, m.next(rest().with(RIGHT_TRIGGER, 1f), now += 20).throttleUs(), "RT drives nothing any more");
        assertEquals(1000, m.next(rest().with(LEFT_TRIGGER, 1f), now += 20).throttleUs(), "LT still brakes");
        PadMapper both = mapper(PadLayout.DEFAULT.with(ACCELERATE, stick(LEFT_Y, -1)).with(BRAKE, stick(LEFT_Y, 1)));
        assertEquals(1000, both.next(rest().with(LEFT_Y, 1f), now += 20).throttleUs(), "down brakes when it is the brake's");
        assertEquals(1500, both.next(rest().with(LEFT_Y, 0.09f), now += 20).throttleUs(), "a stick's dead zone");
    }

    @Test
    void seenReleasedOnceIsJudgedOnTheThrottlesOwnControls() {
        // swapped triggers: LT accelerates, RT brakes; LT reads 0 (a driver's "no data", 47 %) until first used
        PadMapper m = new PadMapper();
        m.layout(PadLayout.DEFAULT.with(ACCELERATE, trigger(LEFT_TRIGGER)).with(BRAKE, trigger(RIGHT_TRIGGER)));
        PadReading r = m.next(rest().with(LEFT_TRIGGER, 0f), now += 20);
        assertEquals(1500, r.throttleUs(), "not yet seen released: no throttle from it");
        assertFalse(r.triggersUsable());
        r = m.next(rest().with(LEFT_TRIGGER, -1f), now += 20);
        assertTrue(r.triggersUsable());
        assertEquals(2000, m.next(rest().with(LEFT_TRIGGER, 1f), now += 20).throttleUs(), "LT forward once seen out");
        assertEquals(1000, m.next(rest().with(RIGHT_TRIGGER, 1f), now += 20).throttleUs(), "RT brakes / reverses");
        // accelerate on a stick: RT is no one's - its "no data" reading blocks nothing
        PadMapper s = new PadMapper();
        s.layout(PadLayout.DEFAULT.with(ACCELERATE, stick(LEFT_Y, -1)));
        assertTrue(s.next(rest().with(RIGHT_TRIGGER, 0f), now += 20).triggersUsable(), "LY at rest and LT out: usable");
        PadMapper p = new PadMapper();
        p.layout(PadLayout.DEFAULT.with(ACCELERATE, stick(LEFT_Y, -1)));
        PadReading pushed = p.next(rest().with(LEFT_Y, -1f), now += 20);
        assertEquals(1500, pushed.throttleUs(), "a stick held from the first poll is not trusted either");
        assertFalse(pushed.triggersUsable());
    }

    @Test
    void aNewLayoutIsALostPadNoHeldButtonIsAPressAndTheThrottleIsTrustedAfresh() {
        PadMapper m = mapper(PadLayout.DEFAULT);
        m.next(rest().press(B, true).with(RIGHT_TRIGGER, 1f), now += 20);
        m.layout(PadLayout.DEFAULT.with(TRACK, button(B)));
        PadReading r = m.next(rest().press(B, true).with(RIGHT_TRIGGER, 1f), now += 20);
        assertFalse(r.pressed(PadButtons.Act.TRACK), "B held across the change: no TRACK");
        assertEquals(1500, r.throttleUs(), "RT held across the change: no throttle until it reads released");
        m.next(rest(), now += 20);
        assertTrue(m.next(rest().press(B, true), now += 20).pressed(PadButtons.Act.TRACK), "B pressed afresh: TRACK");
        assertFalse(m.next(rest().press(A, true), now += 20).pressed(PadButtons.Act.TRACK), "A is nothing now");
        assertEquals(PadLayout.DEFAULT.with(TRACK, button(B)), m.layout());
    }

    @Test
    void buttonsAndZoomFollowTheirControls() {
        PadLayout l = PadLayout.DEFAULT.with(ZOOM_IN, button(Y)).with(CANCEL, button(DPAD_UP)).with(LIGHTS, button(RB));
        PadMapper m = mapper(l);
        assertEquals(100, m.next(rest().press(Y, true), now += 20).zoomRate());
        PadReading rb = m.next(rest().press(RB, true), now += 20);
        assertEquals(0, rb.zoomRate(), "RB zooms nothing now");
        assertTrue(rb.lights(), "RB is the lights");
        m.next(rest(), now += 20);
        PadReading up = m.next(rest().press(DPAD_UP, true), now += 20);
        assertTrue(up.viewPressed(), "the cancel is on D-pad up");
        assertFalse(up.lookForward(), "CAMERA FORWARD lost D-pad up");
        PadMapper skipped = mapper(PadLayout.DEFAULT.without(CANCEL).without(TRACK));
        PadReading v = skipped.next(rest().press(VIEW, true).press(A, true), now += 20);
        assertFalse(v.viewPressed(), "left out: nothing");
        assertFalse(v.pressed(PadButtons.Act.TRACK));
    }

    // ------------------------------------------------------------------ ARM through DriveInput

    final DriveModeTest.ModePort port = new DriveModeTest.ModePort();
    final DriveInput drive = new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now, 700);

    void hold(PadMapper m, PadState s, long ms) {
        RoverWire.State says = DriveModeTest.state(false, false, true);
        for (long end = now + ms; now < end; now += 4) {
            if (now % 200 < 4) drive.onRoverState(says);
            drive.tick(m.next(s, now));
        }
    }

    @Test
    void armIsTheMappedControlHeldOneSecondWithSteeringAndThrottleAtRestOnTheirControls() {
        port.mode = RoverRules.MODE_HOLD;
        drive.onRoverState(DriveModeTest.state(false, false, true));
        PadLayout l = PadLayout.DEFAULT.with(ARM, button(A)).with(STEER, stick(RIGHT_X, 1)).with(ACCELERATE, stick(LEFT_Y, -1));
        PadMapper m = mapper(l);
        hold(m, rest(), 100);
        hold(m, rest().press(MENU, true), 1200);
        assertFalse(drive.armOn(), "Menu is nothing now");
        hold(m, rest(), 50);
        hold(m, rest().press(A, true).with(RIGHT_X, 0.6f), 1200);
        assertFalse(drive.armOn(), "A held, steering (the right stick now) not centred: refused");
        hold(m, rest(), 50);
        hold(m, rest().press(A, true).with(LEFT_Y, -0.6f), 1200);
        assertFalse(drive.armOn(), "A held, accelerate (left stick up now) not at rest: refused");
        hold(m, rest(), 50);
        hold(m, rest().press(A, true).with(LEFT_X, 0.9f).with(RIGHT_TRIGGER, 1f), 1200);
        assertTrue(drive.armOn(), "the old steering stick and RT are no one's: at rest is judged on the mapped ones");
    }

    @Test
    void armHeldLessThanOneSecondOrBrokenByTheThrottleDoesNothing() {
        port.mode = RoverRules.MODE_HOLD;
        drive.onRoverState(DriveModeTest.state(false, false, true));
        PadMapper m = mapper(PadLayout.DEFAULT.with(ARM, button(LEFT_THUMB)).with(ACCELERATE, trigger(LEFT_TRIGGER))
                .with(BRAKE, trigger(RIGHT_TRIGGER)));
        hold(m, rest(), 100);
        hold(m, rest().press(LEFT_THUMB, true), 900);
        hold(m, rest(), 50);
        assertFalse(drive.armOn(), "0.9 s: nothing");
        hold(m, rest().press(LEFT_THUMB, true), 500);
        hold(m, rest().press(LEFT_THUMB, true).with(RIGHT_TRIGGER, 0.5f), 100);
        hold(m, rest().press(LEFT_THUMB, true), 700);
        assertFalse(drive.armOn(), "the brake (RT now) pulled during the hold: a new press is needed");
        hold(m, rest(), 50);
        hold(m, rest().press(LEFT_THUMB, true), 1100);
        assertTrue(drive.armOn());
    }
}
