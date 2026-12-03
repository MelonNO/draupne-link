package de.droiddrone.pc.rover;

import de.droiddrone.rover.RoverRules;

/**
 * Round 10: PadMapper exactly as it was at dea80eb3 (before the layout could be changed), kept here unchanged as the
 * reference that PadMapper with the default layout must match reading for reading (PadLayoutSameAsTodayTest).
 * <p>
 * The pad layout (the pilot's decision) as numbers, one poll at a time. No GLFW: GamepadInput feeds it what GLFW read.
 * <ul>
 * <li>right trigger forward, left trigger reverse: throttle = 1500 + 500 * (RT - LT), exactly 1500 with both out;</li>
 * <li>left stick X steers: 1500 +/- 500, a small dead zone, exactly 1500 at rest;</li>
 * <li>right stick aims the camera (dead zone, slight expo), LB / RB zoom out / in while held;</li>
 * <li>every button pressed once does what PadButtons' one table says (round 4: the D-pad the throttle limit and the
 * camera forward / back, Y PHOTO, the stick clicks MANUAL / SPEED and REC, A / X / B lights and diffs);</li>
 * <li>Menu and View: pressed, and how long held (DriveInput judges ARM / DISARM, LOCK and the self-driving's cancel).</li>
 * </ul>
 * Not thread-safe: the joystick thread only.
 */
final class TodayPadMapper {
    /** Steering stick: inside this (of full travel) it reads centre. A worn pad rests up to about 0.05 off. */
    public static final float STEER_DEAD = 0.10f;
    /** A trigger pressed less than this (0..1) is out. */
    public static final float TRIGGER_DEAD = 0.05f;
    /** Camera stick dead zone and expo (0 = linear, 1 = cubic). */
    public static final float AIM_DEAD = 0.15f, AIM_EXPO = 0.3f;

    /** A trigger reads released (out) at or below this: seen once, it is trusted (A2). */
    public static final float TRIGGER_SEEN_OUT = -0.9f;
    private boolean[] last = new boolean[PadState.BUTTONS];
    /** A2: each trigger has read released since the pad (re)appeared (left, right). */
    private boolean leftSeenOut, rightSeenOut;
    private long menuDownAt = -1, viewDownAt = -1;

    /**
     * The pilot's feel, two settings (RoverSettings): how the triggers' travel becomes throttle, and the steering's expo -
     * 0..1 each; 0 is straight, exactly as the first test build drove. k: out = (1 - k) * in + k * in^3 (fine near the
     * middle, full at the end).
     */
    public record Curves(double trigger, double steer) {
        public static final Curves STRAIGHT = new Curves(0, 0);
        /** What the CONTROLS dialog offers first when the pilot finds the throttle too sharp. */
        public static final double SOFT = 0.5;

        public Curves {
            trigger = Double.isFinite(trigger) ? Math.max(0, Math.min(1, trigger)) : 0;
            steer = Double.isFinite(steer) ? Math.max(0, Math.min(1, steer)) : 0;
        }
    }

    private volatile Curves curves = Curves.STRAIGHT;

    /** The curves from now on (null: straight). */
    public void curves(Curves c) {
        curves = c == null ? Curves.STRAIGHT : c;
    }

    public Curves curves() {
        return curves;
    }

    /** in (-1..1) through the curve k: unchanged at 0. */
    static float curve(float in, double k) {
        if (k <= 0) return in;
        return (float) ((1 - k) * in + k * in * in * in);
    }

    /** The reading of this poll at now (ms, any monotonic clock). */
    public PadReading next(PadState s, long now) {
        if (s == null) s = PadState.rest();
        Curves c = curves;
        float steer = curve(dead(s.axis(PadState.LEFT_X), STEER_DEAD), c.steer());
        int steeringUs = toUs(steer);
        if (s.axis(PadState.LEFT_TRIGGER) <= TRIGGER_SEEN_OUT) leftSeenOut = true;
        if (s.axis(PadState.RIGHT_TRIGGER) <= TRIGGER_SEEN_OUT) rightSeenOut = true;
        boolean usable = leftSeenOut && rightSeenOut;
        float lt = curve(trigger(s.axis(PadState.LEFT_TRIGGER)), c.trigger()), rt = curve(trigger(s.axis(PadState.RIGHT_TRIGGER)), c.trigger());
        // A2 (round 3: per trigger, silently): a trigger not yet seen released may be a driver's 0 for "no data" (47 %) -
        // it counts as released (no throttle from it) until it has read fully released once; no step asked of the pilot
        float ltUsed = leftSeenOut ? lt : 0f, rtUsed = rightSeenOut ? rt : 0f;
        int throttleUs = toUs(rtUsed - ltUsed);
        boolean released = ltUsed == 0f && rtUsed == 0f;
        int yaw = rate(s.axis(PadState.RIGHT_X));
        int pitch = rate(-s.axis(PadState.RIGHT_Y)); // GLFW: stick up is -1; the camera's + is up
        boolean in = s.button(PadState.RB), out = s.button(PadState.LB);
        int zoom = in == out ? 0 : in ? 100 : -100;
        boolean menu = s.button(PadState.MENU), view = s.button(PadState.VIEW);
        boolean menuPressed = menu && !last[PadState.MENU], viewPressed = view && !last[PadState.VIEW];
        if (menuPressed) menuDownAt = now;
        if (!menu) menuDownAt = -1;
        if (viewPressed) viewDownAt = now;
        if (!view) viewDownAt = -1;
        java.util.EnumSet<PadButtons.Act> acts = java.util.EnumSet.noneOf(PadButtons.Act.class);
        for (PadButtons.Act a : PadButtons.Act.values()) if (pressed(s, PadButtons.button(a))) acts.add(a);
        PadReading r = new PadReading(steeringUs, throttleUs, released, yaw, pitch, zoom, acts, menuPressed, menu,
                menuDownAt < 0 ? 0 : Math.max(0, now - menuDownAt), viewPressed, view,
                viewDownAt < 0 ? 0 : Math.max(0, now - viewDownAt), usable);
        boolean[] b = new boolean[PadState.BUTTONS];
        for (int i = 0; i < b.length; i++) b[i] = s.button(i);
        last = b;
        return r;
    }

    /**
     * The pad went away: everything let go. A button still down when it comes back is not a new press (it never went
     * up here), and no hold counts on from before.
     */
    public void lost() {
        boolean[] b = new boolean[PadState.BUTTONS];
        java.util.Arrays.fill(b, true);
        last = b;
        menuDownAt = -1;
        viewDownAt = -1;
        leftSeenOut = false; // A2: trusted again only once each reads released
        rightSeenOut = false;
    }

    private boolean pressed(PadState s, int button) {
        return s.button(button) && !last[button];
    }

    /** -1..1 to 1000..2000, 0 exactly 1500. */
    static int toUs(float v) {
        float c = Math.max(-1f, Math.min(1f, v));
        return RoverRules.NEUTRAL_US + Math.round(500f * c);
    }

    /** A dead zone with the rest of the travel stretched to full, so the output starts at 0 at its edge. */
    static float dead(float v, float zone) {
        if (!Float.isFinite(v)) return 0f;
        float a = Math.abs(v);
        if (a <= zone) return 0f;
        float out = Math.min(1f, (a - zone) / (1f - zone));
        return Math.signum(v) * out;
    }

    /** GLFW's trigger -1 (out) .. 1 (in) as 0..1, 0 inside the dead zone. */
    static float trigger(float axis) {
        float t = Math.max(0f, Math.min(1f, (axis + 1f) / 2f));
        return t < TRIGGER_DEAD ? 0f : (t - TRIGGER_DEAD) / (1f - TRIGGER_DEAD);
    }

    /** A camera stick axis as a rate -100..100: dead zone, then a slight expo for fine aiming near the middle. */
    static int rate(float axis) {
        float d = dead(axis, AIM_DEAD);
        float e = (1f - AIM_EXPO) * d + AIM_EXPO * d * d * d;
        return Math.round(100f * Math.max(-1f, Math.min(1f, e)));
    }
}
