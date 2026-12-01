package de.droiddrone.pc.rover;

/**
 * One poll of an Xbox-style pad in GLFW's gamepad layout (glfwGetGamepadState): six axes, -1..1, triggers resting at
 * -1; fifteen buttons. Plain data, no GLFW here, so the mapping can be tested with made-up states.
 */
public record PadState(float[] axes, boolean[] buttons) {
    /** Axes, as GLFW_GAMEPAD_AXIS_*. Stick Y is + down. */
    public static final int LEFT_X = 0, LEFT_Y = 1, RIGHT_X = 2, RIGHT_Y = 3, LEFT_TRIGGER = 4, RIGHT_TRIGGER = 5, AXES = 6;
    /** Buttons, as GLFW_GAMEPAD_BUTTON_*: VIEW is Back, MENU is Start. */
    public static final int A = 0, B = 1, X = 2, Y = 3, LB = 4, RB = 5, VIEW = 6, MENU = 7, GUIDE = 8, LEFT_THUMB = 9,
            RIGHT_THUMB = 10, DPAD_UP = 11, DPAD_RIGHT = 12, DPAD_DOWN = 13, DPAD_LEFT = 14, BUTTONS = 15;

    /** An axis; a missing one reads as at rest (0, a trigger -1). */
    public float axis(int i) {
        if (axes != null && i >= 0 && i < axes.length && Float.isFinite(axes[i])) return axes[i];
        return i == LEFT_TRIGGER || i == RIGHT_TRIGGER ? -1f : 0f;
    }

    public boolean button(int i) {
        return buttons != null && i >= 0 && i < buttons.length && buttons[i];
    }

    /** A pad untouched: sticks centred, triggers out, nothing pressed. */
    public static PadState rest() {
        float[] a = new float[AXES];
        a[LEFT_TRIGGER] = -1f;
        a[RIGHT_TRIGGER] = -1f;
        return new PadState(a, new boolean[BUTTONS]);
    }

    /** A copy with one axis set (tests and the mapper's callers). */
    public PadState with(int axis, float value) {
        float[] a = axes == null ? rest().axes : axes.clone();
        if (axis >= 0 && axis < a.length) a[axis] = value;
        return new PadState(a, buttons == null ? new boolean[BUTTONS] : buttons.clone());
    }

    /** A copy with one button down or up. */
    public PadState press(int button, boolean down) {
        boolean[] b = buttons == null ? new boolean[BUTTONS] : buttons.clone();
        if (button >= 0 && button < b.length) b[button] = down;
        return new PadState(axes == null ? rest().axes : axes.clone(), b);
    }
}
