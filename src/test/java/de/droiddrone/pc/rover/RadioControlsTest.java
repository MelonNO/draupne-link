package de.droiddrone.pc.rover;

import de.droiddrone.pc.Joystick;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The radio's assignment: saved and read back, learnt by moving each control, read as the rover's reading. */
class RadioControlsTest {
    /** A TX16S as EdgeTX shows it: 8 axes, 24 buttons, everything at rest (throttle stick at the bottom: -1 on axis 2). */
    static Joystick.State tx16s(float... axes) {
        float[] a = new float[8];
        System.arraycopy(axes, 0, a, 0, Math.min(axes.length, 8));
        return new Joystick.State(a, new boolean[24]);
    }

    static Joystick.State with(Joystick.State s, int axis, float v) {
        float[] a = s.axes().clone();
        a[axis] = v;
        return new Joystick.State(a, s.buttons().clone());
    }

    static Joystick.State button(Joystick.State s, int b, boolean down) {
        boolean[] x = s.buttons().clone();
        x[b] = down;
        return new Joystick.State(s.axes().clone(), x);
    }

    /** The assignment the tests use: steering axis 0, throttle axis 2, ARM switch axis 4, SPEED switch button 3 reversed... */
    static final RadioControls C = RadioControls.parse("steer=a0+;throttle=a2+;arm=a4+;speed=b3+;yaw=a3+;pitch=a1-;zoom=a6+;device=EdgeTX Radiomaster TX16S Joystick");

    @Test
    void savedAndReadBack() {
        assertTrue(C.complete());
        assertEquals(new RadioControls.Binding(false, 2, false), C.throttle());
        assertEquals(new RadioControls.Binding(false, 1, true), C.pitch());
        assertEquals(new RadioControls.Binding(true, 3, false), C.speed());
        assertEquals(C, RadioControls.parse(C.format()));
        assertEquals(RadioControls.NONE, RadioControls.parse(""));
        assertEquals(RadioControls.NONE, RadioControls.parse(null));
        assertEquals(RadioControls.NONE, RadioControls.parse("steer=a0+;throttle=x2+"), "a damaged line drives nothing");
        assertFalse(RadioControls.parse("steer=a0+;throttle=a2+").complete(), "no ARM: cannot drive");
        assertFalse(RadioControls.parse("steer=a0+;throttle=b2+;arm=b1+").complete(), "throttle on a button: no");
        assertTrue(C.matches(new Joystick.Info(3, "EdgeTX Radiomaster TX16S Joystick", "g")));
        assertFalse(C.matches(new Joystick.Info(3, "Some other joystick", "g")), "assigned on another device");
        assertTrue(C.withDevice(null).matches(new Joystick.Info(3, "x", "g")));
    }

    @Test
    void throttleCentreIsStopUpForwardDownReverseOnlyOnceSeenAtTheCentre() {
        RadioMapper m = new RadioMapper();
        Joystick.State s = tx16s(0, 0, -1f); // the throttle stick at the bottom: full reverse if taken
        RadioMapper.Reading r = m.next(s, C);
        assertEquals(1500, r.throttleUs(), "not seen at the centre yet: the centre");
        assertFalse(r.throttleUsable());
        r = m.next(with(s, 2, 0.5f), C);
        assertEquals(1500, r.throttleUs(), "passing it on the way up is not seeing it at rest: not yet");
        r = m.next(with(s, 2, 0.02f), C);
        assertTrue(r.throttleUsable(), "at the centre: trusted");
        assertTrue(r.throttleCentred());
        assertEquals(1500, r.throttleUs());
        assertEquals(2000, m.next(with(s, 2, 1f), C).throttleUs(), "up: forward");
        assertEquals(1000, m.next(with(s, 2, -1f), C).throttleUs(), "down: reverse");
        assertFalse(m.next(with(s, 2, -1f), C).throttleCentred());
        m.lost();
        assertEquals(1500, m.next(with(s, 2, 1f), C).throttleUs(), "back after a loss: the centre again first");
    }

    @Test
    void steeringSwitchesAndTheCamera() {
        RadioMapper m = new RadioMapper();
        Joystick.State s = tx16s(0.02f, 0, 0, 0, -1f);
        RadioMapper.Reading r = m.next(s, C);
        assertEquals(1500, r.steeringUs(), "a radio's stick rests within its small dead zone");
        assertFalse(r.armSwitch());
        assertEquals(RadioMapper.Reading.MANUAL, r.speedSwitch());
        r = m.next(button(with(with(s, 0, 1f), 4, 1f), 3, true), C);
        assertEquals(2000, r.steeringUs());
        assertTrue(r.armSwitch());
        assertEquals(RadioMapper.Reading.SPEED, r.speedSwitch());
        r = m.next(with(with(with(s, 3, 1f), 1, 1f), 6, -1f), C);
        assertEquals(100, r.yawRate());
        assertEquals(-100, r.pitchRate(), "pitch assigned reversed");
        assertEquals(-100, r.zoomRate());
        RadioControls noSpeed = C.with("speed", null).with("yaw", null);
        r = m.next(s, noSpeed);
        assertEquals(RadioMapper.Reading.NO_SWITCH, r.speedSwitch());
        assertEquals(0, r.yawRate());
    }

    @Test
    void learntByMovingEachControl() {
        ControlsLearner l = new ControlsLearner();
        Joystick.State rest = tx16s(0, 0, -1f, 0, -1f, 0, 0, 0);
        l.begin(rest);
        assertNull(l.look(with(rest, 0, 0.3f), RadioControls.NONE), "a small move is no answer");
        RadioControls.Binding steer = l.look(with(rest, 0, 0.9f), RadioControls.NONE);
        assertEquals(new RadioControls.Binding(false, 0, false), steer);
        assertEquals(steer, l.look(rest, RadioControls.NONE), "kept once found");
        RadioControls c = RadioControls.NONE.with("steer", steer);
        // the throttle pushed up from the bottom: axis 2, as it moved
        l.begin(rest);
        assertEquals(new RadioControls.Binding(false, 2, false), l.look(with(rest, 2, 1f), c));
        c = c.with("throttle", new RadioControls.Binding(false, 2, false));
        // a steering move while asked for ARM is not taken twice; the ARM switch on axis 4 is
        l.begin(rest);
        assertNull(l.look(with(rest, 0, 1f), c), "axis 0 is the steering's already");
        l.begin(rest);
        assertEquals(new RadioControls.Binding(false, 4, false), l.look(with(rest, 4, 1f), c));
        // a switch flipped the other way: reversed; a button released: its on is released
        l.begin(with(rest, 5, 1f));
        assertEquals(new RadioControls.Binding(false, 5, true), l.look(with(rest, 5, -1f), c));
        Joystick.State held = button(rest, 7, true);
        l.begin(held);
        assertEquals(new RadioControls.Binding(true, 7, true), l.look(rest, c));
        assertEquals("axis 3, reversed", ControlsLearner.words(new RadioControls.Binding(false, 2, true)));
        assertEquals("button 8", ControlsLearner.words(new RadioControls.Binding(true, 7, false)));
        assertEquals("-", ControlsLearner.words(null));
    }

    @Test
    void theSettingsKeepItPerPc() {
        java.util.Map<String, String> file = new java.util.HashMap<>();
        RoverSettings s = new RoverSettings(file::get, file::putAll);
        assertEquals(RadioControls.NONE, s.radio());
        assertEquals(PadMapper.Curves.STRAIGHT, s.curves(), "straight, as the first drive, until changed");
        assertEquals(RoverSettings.Tilt.DEFAULT, s.tilt());
        s.radio(C);
        s.curves(new PadMapper.Curves(0.5, 0.3));
        s.tilt(new RoverSettings.Tilt(20, 28, 12, 18));
        RoverSettings again = new RoverSettings(file::get, file::putAll);
        assertEquals(C, again.radio());
        assertEquals(new PadMapper.Curves(0.5, 0.3), again.curves());
        assertEquals(new RoverSettings.Tilt(20, 28, 12, 18), again.tilt());
        java.util.Map<String, String> old = new java.util.HashMap<>(java.util.Map.of("rover.tiltWarnDeg", "40"));
        assertEquals(RoverSettings.Tilt.DEFAULT, new RoverSettings(old::get, old::putAll).tilt(), "the old single value: ignored");
    }
}
