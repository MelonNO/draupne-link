package de.droiddrone.pc.rover.cam;

import de.droiddrone.pc.rover.PadState;

/**
 * The pad's camera buttons (round 2): D-pad RIGHT takes a PHOTO, D-pad DOWN looks back (LOOK FORWARD stays on the
 * right stick's click; D-pad UP is MANUAL / SPEED). One press each, on the press. Not thread-safe: the joystick thread only, one per pad.
 * <p>
 * Not wired yet: the pad is read in GamepadInput (builder G's), which hands on a PadReading without these buttons. Its
 * poll needs to give each PadState here as well - see the round-2 report.
 */
public final class RoverCamPad {
    public static final int PHOTO_BUTTON = PadState.DPAD_RIGHT, LOOK_BACK_BUTTON = PadState.DPAD_DOWN;
    private boolean photoWas, backWas;

    /** What this poll asks: PHOTO, LOOK BACK, both or none (pressed since the last poll). */
    public record Presses(boolean photo, boolean lookBack) {}

    public Presses next(PadState s) {
        boolean p = s != null && s.button(PHOTO_BUTTON), b = s != null && s.button(LOOK_BACK_BUTTON);
        Presses r = new Presses(p && !photoWas, b && !backWas);
        photoWas = p;
        backWas = b;
        return r;
    }

    /** The presses of this poll to the camera's control (null: no rover). */
    public void apply(PadState s, RoverCamControl control) {
        Presses r = next(s);
        if (control == null) return;
        if (r.photo()) control.photo();
        if (r.lookBack()) control.lookBack();
    }
}
