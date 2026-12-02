package de.droiddrone.pc.rover;

import de.droiddrone.pc.Joystick;

import java.util.HashSet;
import java.util.Set;

/**
 * CONTROLS' learning: the pilot moves one control at a time as asked, and the one that moved is that function - an
 * axis (its way round by the way it moved) or a button (on = as it is after the flip). The state when the step began
 * is the rest it is measured from; the first control found is kept until the next step. A control already given to
 * another function is never taken twice. Pure: the dialog feeds it the radio's states.
 */
public final class ControlsLearner {
    /** What the pilot is asked to do for each function (RadioControls.NAMES' order), and whether it may be skipped. */
    public record Step(String name, String label, String prompt, boolean optional) {}

    public static final Step[] STEPS = {
            new Step("steer", "STEERING", "Move the steering stick to the RIGHT", false),
            new Step("throttle", "THROTTLE", "Push the throttle stick UP (forward)", false),
            new Step("arm", "ARM", "Flip the ARM switch to ARMED", false),
            new Step("speed", "MANUAL / SPEED", "Flip the MANUAL / SPEED switch to SPEED", true),
            new Step("yaw", "CAMERA LEFT / RIGHT", "Move the camera stick to the RIGHT", true),
            new Step("pitch", "CAMERA UP / DOWN", "Move the camera stick UP", true),
            new Step("zoom", "ZOOM", "Move the zoom control to zoom IN", true)};

    /** An axis counts as moved this far from its rest. */
    public static final float MOVED = 0.6f;

    private Joystick.State rest;
    private RadioControls.Binding found;

    /** A step begins: this is the rest. */
    public void begin(Joystick.State now) {
        rest = copy(now);
        found = null;
    }

    /** The control found for this step so far (null: none yet), looking at this state; kept once found. */
    public RadioControls.Binding look(Joystick.State now, RadioControls taken) {
        if (found != null || now == null) return found;
        if (rest == null) {
            begin(now);
            return null;
        }
        Set<String> used = used(taken);
        int best = -1;
        float bestDelta = 0;
        float[] a = now.axes(), r = rest.axes();
        if (a != null && r != null) {
            for (int i = 0; i < Math.min(a.length, r.length); i++) {
                float d = a[i] - r[i];
                if (!Float.isFinite(d) || used.contains("a" + i)) continue;
                if (Math.abs(d) >= MOVED && Math.abs(d) > Math.abs(bestDelta)) {
                    best = i;
                    bestDelta = d;
                }
            }
        }
        if (best >= 0) return found = new RadioControls.Binding(false, best, bestDelta < 0);
        boolean[] b = now.buttons(), rb = rest.buttons();
        if (b != null && rb != null) {
            for (int i = 0; i < Math.min(b.length, rb.length); i++) {
                if (b[i] != rb[i] && !used.contains("b" + i)) return found = new RadioControls.Binding(true, i, !b[i]);
            }
        }
        return null;
    }

    private static Set<String> used(RadioControls taken) {
        Set<String> u = new HashSet<>();
        if (taken == null) return u;
        for (String n : RadioControls.NAMES) {
            RadioControls.Binding x = taken.get(n);
            if (x != null) u.add((x.button() ? "b" : "a") + x.index());
        }
        return u;
    }

    private static Joystick.State copy(Joystick.State s) {
        if (s == null) return null;
        return new Joystick.State(s.axes() == null ? null : s.axes().clone(), s.buttons() == null ? null : s.buttons().clone());
    }

    /** A binding in short words for the dialog: "axis 3", "button 5, reversed", "-". */
    public static String words(RadioControls.Binding b) {
        if (b == null) return "-";
        return (b.button() ? "button " : "axis ") + (b.index() + 1) + (b.inverted() ? ", reversed" : "");
    }
}
