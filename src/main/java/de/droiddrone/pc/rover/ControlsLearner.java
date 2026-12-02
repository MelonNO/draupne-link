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
            new Step("throttle", "THROTTLE", "Push the throttle stick UP (forward) and hold it", false),
            new Step("arm", "ARM", "Flip the ARM switch to ARMED and leave it", false),
            new Step("speed", "MANUAL / SPEED", "Flip the MANUAL / SPEED switch to SPEED and leave it", true),
            new Step("yaw", "CAMERA LEFT / RIGHT", "Hold the camera stick to the RIGHT", true),
            new Step("pitch", "CAMERA UP / DOWN", "Hold the camera stick UP", true),
            new Step("zoom", "ZOOM", "Move the zoom control to zoom IN and hold it", true)};

    /** An axis counts as moved this far from its rest. */
    public static final float MOVED = 0.6f;

    private Joystick.State rest;
    private RadioControls.Binding found;

    /** A step begins: this is the rest. */
    public void begin(Joystick.State now) {
        rest = copy(now);
        found = null;
        excursion = 0;
    }

    /** The farthest the found axis has gone from its rest in this step (its sign: the way it was moved). */
    private float excursion;

    /**
     * The control found for this step so far (null: none yet), looking at this state. The control is the first that moved
     * from the rest; which way round it is comes from where it is HELD now (review R4-4: a switch resting at ARMED when the
     * step began is flipped off and back to ARMED - the first change, to OFF, is not its "on"): an axis held beyond half
     * way reads "on" there; one let go towards the middle (a steering stick released) keeps the way it went; a button reads
     * "on" as it is now.
     */
    public RadioControls.Binding look(Joystick.State now, RadioControls taken) {
        if (now == null) return found;
        if (rest == null) {
            begin(now);
            return null;
        }
        if (found == null) found = first(now, taken);
        if (found == null) return null;
        if (found.button()) {
            boolean[] b = now.buttons();
            boolean pressed = b != null && found.index() < b.length && b[found.index()];
            return found = new RadioControls.Binding(true, found.index(), !pressed);
        }
        float cur = axis(now, found.index()), d = cur - axis(rest, found.index());
        if (Math.abs(d) > Math.abs(excursion)) excursion = d;
        boolean inverted = Math.abs(cur) >= HELD ? cur < 0 : excursion < 0;
        return found = new RadioControls.Binding(false, found.index(), inverted);
    }

    /** An axis counts as held at one side beyond this. */
    public static final float HELD = 0.5f;

    /**
     * The found control is held where the step asks now (for NEXT): an axis beyond half way to a side, a button always.
     * NEXT takes the binding as it is held then, never a position passed on the way.
     */
    public boolean held(Joystick.State now) {
        if (found == null || now == null) return false;
        return found.button() || Math.abs(axis(now, found.index())) >= HELD;
    }

    private static float axis(Joystick.State s, int i) {
        float[] a = s == null ? null : s.axes();
        if (a == null || i >= a.length || !Float.isFinite(a[i])) return 0;
        return a[i];
    }

    private RadioControls.Binding first(Joystick.State now, RadioControls taken) {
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
        if (best >= 0) {
            excursion = bestDelta;
            return new RadioControls.Binding(false, best, bestDelta < 0);
        }
        boolean[] b = now.buttons(), rb = rest.buttons();
        if (b != null && rb != null) {
            for (int i = 0; i < Math.min(b.length, rb.length); i++) {
                if (b[i] != rb[i] && !used.contains("b" + i)) return new RadioControls.Binding(true, i, !b[i]);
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
