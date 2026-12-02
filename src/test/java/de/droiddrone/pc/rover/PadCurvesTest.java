package de.droiddrone.pc.rover;

import org.junit.jupiter.api.Test;

import static de.droiddrone.pc.rover.PadState.*;
import static org.junit.jupiter.api.Assertions.*;

/** The pad's trigger curve and steering expo: straight by default (as the first drive), softer near the middle when set. */
class PadCurvesTest {
    /** The first test build's mapping, written out: the reference "unchanged" is measured against. */
    static int lastNightThrottle(float rtAxis, float ltAxis) {
        return PadMapper.toUs(PadMapper.trigger(rtAxis) - PadMapper.trigger(ltAxis));
    }

    static int lastNightSteering(float x) {
        return PadMapper.toUs(PadMapper.dead(x, PadMapper.STEER_DEAD));
    }

    @Test
    void byDefaultExactlyAsLastNight() {
        PadMapper m = new PadMapper();
        assertEquals(PadMapper.Curves.STRAIGHT, m.curves());
        m.next(PadState.rest(), 0); // the triggers seen released
        for (float t = -1f; t <= 1f; t += 0.01f) {
            PadReading r = m.next(PadState.rest().with(RIGHT_TRIGGER, t), 0);
            assertEquals(lastNightThrottle(t, -1f), r.throttleUs(), "right trigger " + t);
            r = m.next(PadState.rest().with(LEFT_TRIGGER, t), 0);
            assertEquals(lastNightThrottle(-1f, t), r.throttleUs(), "left trigger " + t);
            r = m.next(PadState.rest().with(LEFT_X, t), 0);
            assertEquals(lastNightSteering(t), r.steeringUs(), "steering " + t);
        }
        RoverSettings s = RoverSettings.inMemory();
        assertEquals(PadMapper.Curves.STRAIGHT, s.curves(), "nothing saved: straight");
    }

    @Test
    void aCurveIsFinerNearTheMiddleAndFullAtTheEnd() {
        PadMapper m = new PadMapper();
        m.next(PadState.rest(), 0);
        m.curves(new PadMapper.Curves(PadMapper.Curves.SOFT, 0.4));
        int half = m.next(PadState.rest().with(RIGHT_TRIGGER, 0f), 0).throttleUs(); // half pressed
        assertTrue(half < lastNightThrottle(0f, -1f), "softer at half: " + half);
        assertTrue(half > 1500);
        assertEquals(2000, m.next(PadState.rest().with(RIGHT_TRIGGER, 1f), 0).throttleUs(), "full is full");
        assertEquals(1000, m.next(PadState.rest().with(LEFT_TRIGGER, 1f), 0).throttleUs());
        assertEquals(1500, m.next(PadState.rest(), 0).throttleUs(), "released is the centre");
        assertTrue(m.next(PadState.rest(), 0).triggersReleased());
        int prev = 1500;
        for (float t = -1f; t <= 1f; t += 0.02f) { // never backwards
            int us = m.next(PadState.rest().with(RIGHT_TRIGGER, t), 0).throttleUs();
            assertTrue(us >= prev, "monotonic at " + t);
            prev = us;
        }
        int steer = m.next(PadState.rest().with(LEFT_X, 0.5f), 0).steeringUs();
        assertTrue(steer < lastNightSteering(0.5f) && steer > 1500, "expo: finer near the middle " + steer);
        assertEquals(2000, m.next(PadState.rest().with(LEFT_X, 1f), 0).steeringUs());
        assertEquals(1000, m.next(PadState.rest().with(LEFT_X, -1f), 0).steeringUs());
    }

    @Test
    void outOfRangeSettingsAreClamped() {
        assertEquals(new PadMapper.Curves(1, 0), new PadMapper.Curves(7, -2));
        assertEquals(PadMapper.Curves.STRAIGHT, new PadMapper.Curves(Double.NaN, Double.POSITIVE_INFINITY));
        java.util.Map<String, String> file = new java.util.HashMap<>(java.util.Map.of(RoverSettings.TRIGGER_CURVE_KEY, "abc"));
        assertEquals(PadMapper.Curves.STRAIGHT, new RoverSettings(file::get, file::putAll).curves(), "an unreadable setting: straight");
    }

    @Test
    void thePadDrivesWithTheSavedCurve() {
        RoverDrivingTest.FakePads pads = new RoverDrivingTest.FakePads();
        DriveInputTest.FakePort port = new DriveInputTest.FakePort();
        long[] now = {1000};
        RoverDriving d = new RoverDriving(port, new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now[0], 3),
                new GamepadInput(pads), () -> RoverDriving.Pick.AUTO, () -> now[0]);
        RoverSettings s = RoverSettings.inMemory();
        s.curves(new PadMapper.Curves(0.5, 0));
        d.settings(s);
        d.poll(null, null);
        pads.state = PadState.rest().with(RIGHT_TRIGGER, 0f);
        now[0] += 4;
        int soft = d.poll(null, null).frame()[3];
        assertTrue(soft < lastNightThrottle(0f, -1f), "the saved curve: " + soft);
        s.curves(PadMapper.Curves.STRAIGHT);
        now[0] += 4;
        assertEquals(lastNightThrottle(0f, -1f), d.poll(null, null).frame()[3], "changed in CONTROLS: at once");
    }
}
