package de.droiddrone.pc.rover;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The rover's Xbox pad calibration (round 4, the pilot: "the end results should be almost identical to the drone
 * calibration with the TX16 only with the XBOX controller and set to the rover setup"): steering, the centre, accelerate
 * and brake, the camera, then every button's function, then "Check and save" with the ranges and centres learnt, the
 * dead zones, and pass or fail for every function.
 * <p>
 * Round 10 (the pilot: "the rover controler calibration needs to make it possible to remap buttons or joystickdirections.
 * if the user is prompted to stick right and they stick left. left is now right."; it replaces round 7's "any order"):
 * each step asks for a FUNCTION, in a fixed order, and whatever the pilot moves or presses that can serve it BECOMES it
 * ({@link #layout}): asked STEER RIGHT, the left stick pushed left - that axis reversed; the other stick - the steering is
 * there; asked TRACK, B pressed - B is TRACK. What cannot serve the function (a button for steering, a trigger for the
 * camera) is waited past in silence; the hint names what fits ("A STICK"). A control taken from another function leaves
 * that one without - it is asked again (the first step not done comes next). A control still held from the step before
 * is not taken until it has been let go. The second end of an axis and the letting go of a trigger are the same
 * control's. Ranges and rests are learnt as before: a stick's ends (reached, or held still short), the centre with hands
 * off and NEXT, a trigger's rest when let go. SKIP leaves a function out (no control), BACK takes the last step back,
 * DEFAULT LAYOUT puts today's Xbox layout back (a function whose control changes is asked again). Nothing is ever "wrong".
 * <p>
 * Pure: the window feeds it the pad's states and the time. Stick Y as GLFW reads it (+ down); a trigger -1 out .. 1 in.
 */
public final class PadCalibrationWizard {
    public enum Kind { END, CENTRE, TRIGGER_IN, TRIGGER_OUT, BUTTON, CHECK }

    /**
     * One step as shown now: its kind, the control the picture shows (PadRender's names: STEER, RT, CAMERA, A ...; the one
     * being moved, else the function's own, else today's as a suggestion), the title and the hint, the axis or button, the
     * way (+1 / -1, an END), whether SKIP may leave it out, its row on "Check and save" (null: none of its own) and the
     * function it asks (null: the centre and the check).
     */
    public record Step(Kind kind, String control, String title, String hint, int index, int way, boolean optional, String row,
                       PadLayout.Fn fn) {}

    /** A stick or trigger counts as at its end this far (once reached); one that stops short is taken where it rests still. */
    public static final float FULL = 0.9f, SHORT = 0.6f;
    /** A stick this far out, a trigger this far in, a button down: the pilot is moving it. */
    public static final float ENGAGE = 0.3f;
    /** A control held from the step before is free again once it reads nearer its rest than this. */
    public static final float AT_REST = 0.15f;
    public static final long SHORT_HOLD_MS = 1200, STILL_MS = 500, RELEASE_MS = 250;
    public static final float STILL_TOLERANCE = 0.01f;
    /** On "Check and save": a range this far counts as full, a rest within the dead zone as centred. */
    public static final float PASS_RANGE = 0.95f;

    public static final String KEY = "rover.pad.calibration";
    /** The centre step's line in the checklist (it has no row on "Check and save"). */
    public static final String CENTRE_ITEM = "CENTRE  HANDS OFF";

    private static final int LX = PadState.LEFT_X, LY = PadState.LEFT_Y, RX = PadState.RIGHT_X, RY = PadState.RIGHT_Y,
            LT = PadState.LEFT_TRIGGER, RT = PadState.RIGHT_TRIGGER;

    /** A step of the walk: its kind, function, whether it is the function's second step, title, job, SKIP, row. */
    private record T(Kind kind, PadLayout.Fn fn, boolean second, String title, String job, boolean optional, String row) {}

    private static final List<T> WALK = List.of(
            new T(Kind.END, PadLayout.Fn.STEER, false, "Steer right", null, false, null),
            new T(Kind.END, PadLayout.Fn.STEER, true, "Steer left", null, false, "STEERING"),
            new T(Kind.CENTRE, null, false, "Centre the sticks", null, false, null),
            new T(Kind.TRIGGER_IN, PadLayout.Fn.ACCELERATE, false, "Accelerate", null, false, null),
            new T(Kind.TRIGGER_OUT, PadLayout.Fn.ACCELERATE, true, "Let it go", null, false, "RT  FORWARD"),
            new T(Kind.TRIGGER_IN, PadLayout.Fn.BRAKE, false, "Brake / reverse", null, false, null),
            new T(Kind.TRIGGER_OUT, PadLayout.Fn.BRAKE, true, "Let it go", null, false, "LT  BRAKE / REVERSE"),
            new T(Kind.END, PadLayout.Fn.CAM_YAW, false, "Camera right", null, true, null),
            new T(Kind.END, PadLayout.Fn.CAM_YAW, true, "Camera left", null, true, "CAMERA  LEFT / RIGHT"),
            new T(Kind.END, PadLayout.Fn.CAM_PITCH, false, "Camera up", null, true, null),
            new T(Kind.END, PadLayout.Fn.CAM_PITCH, true, "Camera down", null, true, "CAMERA  UP / DOWN"),
            new T(Kind.BUTTON, PadLayout.Fn.ZOOM_IN, false, "Zoom in", "Zoom in (held).", true, "RB  ZOOM IN"),
            new T(Kind.BUTTON, PadLayout.Fn.ZOOM_OUT, false, "Zoom out", "Zoom out (held).", true, "LB  ZOOM OUT"),
            new T(Kind.BUTTON, PadLayout.Fn.ARM, false, "Arm / disarm", "Driving: hold 1 s to arm / disarm.", false, "MENU  ARM / DISARM (HOLD 1 S)"),
            new T(Kind.BUTTON, PadLayout.Fn.CANCEL, false, "Cancel", "Driving: a tap cancels a self-driving action.", true, "VIEW  CANCEL SELF-DRIVING"),
            new T(Kind.BUTTON, PadLayout.Fn.TRACK, false, "Track", "The camera locks onto what is at the centre.", true, "A  TRACK"),
            new T(Kind.BUTTON, PadLayout.Fn.FRONT_DIFF, false, "Front diff", "Front diff.", true, "X  FRONT DIFF"),
            new T(Kind.BUTTON, PadLayout.Fn.REAR_DIFF, false, "Rear diff", "Rear diff.", true, "B  REAR DIFF"),
            new T(Kind.BUTTON, PadLayout.Fn.LIGHTS, false, "Lights", "Lights on / off.", true, "Y  LIGHTS"),
            new T(Kind.BUTTON, PadLayout.Fn.THROTTLE_UP, false, "Throttle limit up", "Throttle limit up.", true, "D-PAD RIGHT  LIMIT UP"),
            new T(Kind.BUTTON, PadLayout.Fn.THROTTLE_DOWN, false, "Throttle limit down", "Throttle limit down.", true, "D-PAD LEFT  LIMIT DOWN"),
            new T(Kind.BUTTON, PadLayout.Fn.CAM_FORWARD, false, "Camera forward", "Camera forward.", true, "D-PAD UP  CAMERA FORWARD"),
            new T(Kind.BUTTON, PadLayout.Fn.CAM_BACK, false, "Camera back", "Camera back.", true, "D-PAD DOWN  CAMERA BACK"),
            new T(Kind.BUTTON, PadLayout.Fn.DRIVE_MODE, false, "Manual / speed", "MANUAL / SPEED.", true, "LEFT STICK CLICK  MANUAL / SPEED"),
            new T(Kind.BUTTON, PadLayout.Fn.AUTOFOCUS, false, "Focus", "Autofocus at the centre.", true, "RIGHT STICK CLICK  AUTOFOCUS"),
            new T(Kind.CHECK, null, false, "Check and save", "Move every stick, trigger and button: each must follow. Then FINISH.", false, null));

    private static final int N = WALK.size(), CHECK = N - 1;
    private static final long NONE = Long.MIN_VALUE;
    /** Each step's line in the checklist: its function's row (on its last step), or the centre's. */
    private static final String[] ITEM = new String[N];
    private static final List<String> ITEMS;
    /** Every step as it reads with today's layout (nothing moved). */
    public static final List<Step> STEPS;

    static {
        Set<String> items = new LinkedHashSet<>();
        for (int i = 0; i < CHECK; i++) {
            T t = WALK.get(i);
            String item = t.kind() == Kind.CENTRE ? CENTRE_ITEM : t.row();
            for (int j = i + 1; item == null && j < CHECK; j++) if (WALK.get(j).fn() == t.fn() && WALK.get(j).row() != null) item = WALK.get(j).row();
            if (item == null) throw new IllegalStateException(t.title() + ": no line in the checklist");
            ITEM[i] = item;
            items.add(item);
        }
        ITEMS = List.copyOf(items);
        List<Step> steps = new ArrayList<>();
        for (int i = 0; i < N; i++) steps.add(view(i, PadLayout.DEFAULT, null));
        STEPS = List.copyOf(steps);
    }

    /** Each axis's smallest and largest reading seen, and its rest (the centre step; a trigger: released). */
    private final float[] min = new float[PadState.AXES], max = new float[PadState.AXES], rest = new float[PadState.AXES];
    private final boolean[] restKnown = new boolean[PadState.AXES];
    /** The functions' rows whose steps were all done here (or as saved), and those left out. */
    private final Set<String> seen = new LinkedHashSet<>(), skipped = new LinkedHashSet<>();
    /** The layout learnt so far (the one it opened with, then what the pilot gave). */
    private PadLayout working;
    /** The step shown now: the first not done (BACK's first); CHECK when all are done or left out. */
    private int index;
    private boolean fromSaved;
    private PadState last;
    private long lastNow;

    private final boolean[] done = new boolean[N], left = new boolean[N];
    /** The steps done or left out, the latest first (BACK takes the latest back). */
    private final Deque<Integer> history = new ArrayDeque<>();
    /** The step BACK took back: shown until it is done again (-1: none). */
    private int focus = -1;

    // the step shown: the control being moved (its first step: any that fits), since when it is held at its end or short
    private PadLayout.Control moving;
    private long heldSince = NONE, releasedSince = NONE;
    private boolean heldFull, following;
    /** Controls still held from the step before: not taken until they read at rest. */
    private final boolean[] heldAxis = new boolean[PadState.AXES], heldButton = new boolean[PadState.BUTTONS];

    // the sticks at rest, shared by every step (the centre's average, a stick or trigger that stops short)
    private long stillSince = NONE;
    private float[] stillRef;
    private double[] stillSum;
    private int stillCount;

    public PadCalibrationWizard() {
        this(PadLayout.DEFAULT);
    }

    /** From the first step, the functions on this layout's controls to start with (null: today's). */
    public PadCalibrationWizard(PadLayout start) {
        working = start == null ? PadLayout.DEFAULT : start;
        for (int i = 0; i < PadState.AXES; i++) {
            min[i] = Float.MAX_VALUE;
            max[i] = -Float.MAX_VALUE;
        }
    }

    /** Opened on "Check and save" with what this PC saved (null or unreadable: from the first step), today's layout. */
    public static PadCalibrationWizard checking(String saved) {
        return checking(saved, PadLayout.DEFAULT);
    }

    /** Opened on "Check and save" with what this PC saved and the pad's layout (unreadable: from the first step). */
    public static PadCalibrationWizard checking(String saved, PadLayout layout) {
        PadCalibrationWizard w = new PadCalibrationWizard(layout);
        if (!w.decode(saved)) return new PadCalibrationWizard(layout);
        w.index = CHECK;
        w.fromSaved = true;
        return w;
    }

    /** Nothing saved: "Check and save" with nothing learnt - every control NOT SEEN until CALIBRATE. */
    public static PadCalibrationWizard notCalibrated() {
        return notCalibrated(PadLayout.DEFAULT);
    }

    public static PadCalibrationWizard notCalibrated(PadLayout layout) {
        PadCalibrationWizard w = new PadCalibrationWizard(layout);
        w.index = CHECK;
        w.fromSaved = true;
        return w;
    }

    /** The layout learnt so far: which control does which function. */
    public PadLayout layout() {
        return working;
    }

    /** Why SAVE may not keep this layout ("ARM / DISARM: no control yet"); null: it may. */
    public String saveBlocked() {
        List<PadLayout.Fn> m = working.missing();
        return m.isEmpty() ? null : m.get(0).words + ": no control yet";
    }

    /**
     * DEFAULT LAYOUT: today's Xbox layout back. During the steps a function whose control changes is asked again; on
     * "Check and save" its row reads NOT SEEN until it is calibrated.
     */
    public void defaultLayout() {
        PadLayout old = working;
        working = PadLayout.DEFAULT;
        for (PadLayout.Fn f : PadLayout.Fn.values()) {
            if (Objects.equals(old.get(f), working.get(f))) continue;
            undo(f);
            for (int j = 0; j < CHECK; j++) if (WALK.get(j).fn() == f) { // also what was saved for it
                seen.remove(ITEM[j]);
                skipped.remove(ITEM[j]);
            }
        }
        if (index != CHECK) {
            holdOver();
            choose();
        }
    }

    /** Learnt nothing (opened with nothing saved, no steps since). */
    public boolean isEmpty() {
        return Float.isNaN(min(PadState.LEFT_X)) && seen.isEmpty();
    }

    public boolean isCheckingSaved() {
        return fromSaved;
    }

    /** The step shown now: the first not done, else "Check and save". */
    public Step step() {
        return view(index, working, index != CHECK && !WALK.get(index).second() ? moving : null);
    }

    public int stepIndex() {
        return index;
    }

    public static int stepCount() {
        return N;
    }

    /** The control of the step shown is being moved now. */
    public boolean following() {
        return following;
    }

    /** The step to do next (the one shown, while the steps run), or null when every one is done or left out. */
    public Step hintStep() {
        int h = hint();
        return h == CHECK ? null : view(h, working, null);
    }

    /** 0..1: how far a stick or trigger that stops short has been held still, for the status line. */
    public double holdProgress(long now) {
        if (index == CHECK || heldSince == NONE || heldFull) return 0;
        return Math.min(1, (now - heldSince) / (double) SHORT_HOLD_MS);
    }

    public void update(PadState s, long now) {
        if (s == null) return;
        last = s;
        lastNow = now;
        if (index == CHECK) return; // the check only shows: saving what was there changes nothing
        for (int i = 0; i < PadState.AXES; i++) {
            float v = s.axis(i);
            min[i] = Math.min(min[i], v);
            max[i] = Math.max(max[i], v);
        }
        stillTick(s, now);
        for (int i = 0; i < PadState.AXES; i++) if (heldAxis[i] && atRest(s, i)) heldAxis[i] = false;
        for (int b = 0; b < PadState.BUTTONS; b++) if (heldButton[b] && !s.button(b)) heldButton[b] = false;
        listen(index, s, now);
    }

    private static boolean isTrigger(int axis) {
        return axis == LT || axis == RT;
    }

    private static boolean atRest(PadState s, int axis) {
        return isTrigger(axis) ? trigger(s.axis(axis)) < AT_REST : Math.abs(s.axis(axis)) < AT_REST;
    }

    /** How far this control is pushed the way it serves: a stick that way (0 the other way), a trigger in, a button 0 / 1. */
    private static float amount(PadState s, PadLayout.Control c) {
        return switch (c.type()) {
            case STICK -> Math.max(0f, s.axis(c.index()) * c.sign());
            case TRIGGER -> trigger(s.axis(c.index()));
            case BUTTON -> s.button(c.index()) ? 1f : 0f;
        };
    }

    /** The step shown against the reading: what is moved, and the step done when it has what it needs. */
    private void listen(int i, PadState s, long now) {
        T t = WALK.get(i);
        switch (t.kind()) {
            case END, TRIGGER_IN -> {
                PadLayout.Control c;
                if (t.second()) {
                    PadLayout.Control own = working.get(t.fn());
                    c = own == null ? null : PadLayout.Control.stick(own.index(), -own.sign());
                    if (c != null && amount(s, c) < ENGAGE) c = null;
                } else {
                    c = pick(t.fn(), s);
                }
                if (!Objects.equals(c, moving)) heldSince = NONE;
                moving = c;
                following = c != null;
                if (c == null) return;
                float v = amount(s, c);
                boolean full = v >= FULL, near = v >= SHORT && sticksStill(now);
                if (!full && !near) {
                    heldSince = NONE;
                    return;
                }
                if (heldSince == NONE) heldSince = now;
                heldFull = full;
                if (full || now - heldSince >= SHORT_HOLD_MS) {
                    if (!t.second()) give(t.fn(), c);
                    complete(i, now);
                }
            }
            case TRIGGER_OUT -> {
                PadLayout.Control own = working.get(t.fn());
                if (own == null) return;
                boolean out = amount(s, own) <= 0.08f;
                following = !out;
                if (!out) {
                    releasedSince = NONE;
                    return;
                }
                if (releasedSince == NONE) releasedSince = now;
                if (now - releasedSince >= RELEASE_MS) {
                    if (own.type() == PadLayout.Control.Type.TRIGGER) {
                        rest[own.index()] = s.axis(own.index());
                        restKnown[own.index()] = true;
                    }
                    complete(i, now);
                }
            }
            case BUTTON -> {
                if (moving == null) {
                    for (int b = 0; b < PadState.BUTTONS && moving == null; b++) {
                        PadLayout.Control c = PadLayout.Control.button(b);
                        if (s.button(b) && !heldButton[b] && PadLayout.fits(t.fn(), c)) moving = c;
                    }
                }
                following = moving != null;
                if (moving != null && !s.button(moving.index())) { // pressed and let go: it is this function's
                    give(t.fn(), moving);
                    complete(i, now);
                }
            }
            case CENTRE, CHECK -> following = false;
        }
    }

    /** The control moved furthest now that can serve f and was not held from the step before (null: none). */
    private PadLayout.Control pick(PadLayout.Fn f, PadState s) {
        PadLayout.Control best = null;
        float bestV = 0;
        for (int a = 0; a < PadState.AXES; a++) {
            if (heldAxis[a]) continue;
            float v = s.axis(a);
            PadLayout.Control c = isTrigger(a) ? PadLayout.Control.trigger(a) : PadLayout.Control.stick(a, v < 0 ? -1 : 1);
            float m = amount(s, c);
            if (m >= ENGAGE && m > bestV && PadLayout.fits(f, c)) {
                best = c;
                bestV = m;
            }
        }
        return best;
    }

    /** c is f's from now on; the functions that had it are asked again. */
    private void give(PadLayout.Fn f, PadLayout.Control c) {
        Set<PadLayout.Fn> losers = working.losers(f, c);
        working = working.with(f, c);
        for (PadLayout.Fn g : losers) undo(g);
    }

    /** f's steps not done (nor left out) any more: asked again. */
    private void undo(PadLayout.Fn f) {
        for (int j = 0; j < CHECK; j++) {
            if (WALK.get(j).fn() != f) continue;
            done[j] = false;
            left[j] = false;
            history.remove(j);
            syncRow(ITEM[j]);
        }
    }

    private void complete(int i, long now) {
        settle(i, now, true);
        holdOver();
        choose();
    }

    /** What is not at rest now is held over: not taken by the next step until let go. */
    private void holdOver() {
        PadState s = last;
        if (s == null) return;
        for (int a = 0; a < PadState.AXES; a++) if (!atRest(s, a)) heldAxis[a] = true;
        for (int b = 0; b < PadState.BUTTONS; b++) if (s.button(b)) heldButton[b] = true;
    }

    private boolean settledStep(int i) {
        return done[i] || left[i];
    }

    /** Done (or left out by SKIP): its line in the checklist and on "Check and save" follow. */
    private void settle(int i, long now, boolean isDone) {
        if (isDone) {
            done[i] = true;
            left[i] = false;
        } else {
            left[i] = true;
        }
        history.remove(i);
        history.push(i);
        if (focus == i) focus = -1;
        syncRow(ITEM[i]);
    }

    /** A row is seen when all its steps are done; left out when one is skipped and not all are done. */
    private void syncRow(String item) {
        if (item == null || item.equals(CENTRE_ITEM)) return;
        boolean all = true, anyLeft = false;
        for (int j = 0; j < CHECK; j++) {
            if (!item.equals(ITEM[j])) continue;
            all &= done[j];
            anyLeft |= left[j];
        }
        if (all) {
            seen.add(item);
            skipped.remove(item);
        } else {
            seen.remove(item);
            if (anyLeft) skipped.add(item); else skipped.remove(item);
        }
    }

    /** The step to show: the first not done (BACK's first); a new one starts with nothing moved. */
    private void choose() {
        int h = hint();
        if (h != index) {
            index = h;
            moving = null;
            heldSince = releasedSince = NONE;
            heldFull = following = false;
        }
    }

    /** The first step not done or left out (BACK's step first); CHECK when there is none. */
    private int hint() {
        if (focus >= 0 && !settledStep(focus)) return focus;
        for (int i = 0; i < CHECK; i++) if (!settledStep(i)) return i;
        return CHECK;
    }

    /** Every update: how long the sticks have rested (their sum since, for the centre). */
    private void stillTick(PadState s, long now) {
        int[] sticks = {LX, LY, RX, RY};
        boolean moved = stillRef == null;
        for (int k = 0; !moved && k < sticks.length; k++) moved = Math.abs(s.axis(sticks[k]) - stillRef[k]) > STILL_TOLERANCE;
        if (moved) {
            stillRef = new float[sticks.length];
            for (int k = 0; k < sticks.length; k++) stillRef[k] = s.axis(sticks[k]);
            stillSince = now;
            stillSum = new double[sticks.length];
            stillCount = 0;
        }
        for (int k = 0; k < sticks.length; k++) stillSum[k] += s.axis(sticks[k]);
        stillCount++;
    }

    private boolean sticksStill(long now) {
        return stillRef != null && now - stillSince >= STILL_MS;
    }

    /** CENTRE: the sticks rested long enough, the triggers out - Next may take the centres. */
    public boolean centreReady(long now) {
        if (step().kind() != Kind.CENTRE || stillRef == null || last == null) return false;
        return sticksStill(now) && trigger(last.axis(LT)) < 0.1f && trigger(last.axis(RT)) < 0.1f;
    }

    public boolean canNext(long now) {
        return switch (step().kind()) {
            case CENTRE -> centreReady(now);
            case CHECK -> true;
            default -> false; // the steps are done by the pad itself
        };
    }

    public void next(long now) {
        if (step().kind() != Kind.CENTRE || !centreReady(now)) return;
        int[] sticks = {LX, LY, RX, RY};
        for (int k = 0; k < sticks.length; k++) {
            rest[sticks[k]] = (float) (stillSum[k] / Math.max(1, stillCount));
            restKnown[sticks[k]] = true;
        }
        complete(index, now);
    }

    public boolean canSkip() {
        return index != CHECK && step().optional();
    }

    /** SKIP: the function shown left out - no control, all its steps not done yet. */
    public void skip() {
        if (!canSkip()) return;
        PadLayout.Fn f = WALK.get(index).fn();
        for (int j = 0; j < CHECK; j++) if (WALK.get(j).fn() == f && !settledStep(j)) settle(j, lastNow, false);
        working = working.without(f);
        holdOver();
        choose();
    }

    public boolean canBack() {
        return !fromSaved && !history.isEmpty();
    }

    /** BACK: the step done or left out last is taken back and shown until it is done again. */
    public void back() {
        if (!canBack()) return;
        int i = history.pop();
        done[i] = false;
        left[i] = false;
        syncRow(ITEM[i]);
        focus = i;
        holdOver();
        choose();
        moving = null;
        heldSince = releasedSince = NONE;
    }

    /** A trigger as 0 (out) .. 1 (in). */
    public static float trigger(float v) {
        return Math.max(0, Math.min(1, (v + 1) / 2));
    }

    // ------------------------------------------------------------------ how a step reads

    /** PadRender's name of a control (the left stick is STEER, the right CAMERA, as the picture's parts are named). */
    public static String pictureName(PadLayout.Control c) {
        if (c == null) return "NONE";
        return switch (c.type()) {
            case STICK -> c.index() <= LY ? "STEER" : "CAMERA";
            case TRIGGER -> c.index() == RT ? "RT" : "LT";
            case BUTTON -> switch (c.index()) {
                case PadState.A -> "A";
                case PadState.B -> "B";
                case PadState.X -> "X";
                case PadState.Y -> "Y";
                case PadState.LB -> "LB";
                case PadState.RB -> "RB";
                case PadState.VIEW -> "VIEW";
                case PadState.MENU -> "MENU";
                case PadState.LEFT_THUMB -> "LS_CLICK";
                case PadState.RIGHT_THUMB -> "RS_CLICK";
                case PadState.DPAD_UP -> "DUP";
                case PadState.DPAD_RIGHT -> "DRIGHT";
                case PadState.DPAD_DOWN -> "DDOWN";
                case PadState.DPAD_LEFT -> "DLEFT";
                default -> "GUIDE";
            };
        };
    }

    /** Step i as it reads with this layout, the control moved now (null: none) shown. */
    private static Step view(int i, PadLayout l, PadLayout.Control moved) {
        T t = WALK.get(i);
        if (t.fn() == null) {
            String hint = t.kind() == Kind.CENTRE ? "Both sticks to the centre, triggers out. Thumbs off. Then press Next." : t.job();
            return new Step(t.kind(), "NONE", t.title(), hint, -1, 0, t.optional(), t.row(), null);
        }
        PadLayout.Control own = l.get(t.fn());
        PadLayout.Control shown = moved != null ? moved : own != null ? own : PadLayout.DEFAULT.get(t.fn());
        String now = "Now: " + PadLayout.words(own) + ".";
        String hint = switch (t.kind()) {
            case END -> t.second()
                    ? "The same stick, fully: " + PadLayout.Control.stick(shown.index(), -shown.sign()).words() + "."
                    : t.fn().kinds() + ", fully - the one you want. " + now;
            case TRIGGER_IN -> t.fn().kinds() + ", fully - the one you want. " + now;
            case TRIGGER_OUT -> shown.type() == PadLayout.Control.Type.TRIGGER ? "Let " + shown.words() + " go, fully out." : "Let the stick go.";
            case BUTTON -> t.job() + " " + t.fn().kinds() + " - the one you want. " + now;
            default -> "";
        };
        int way = t.kind() == Kind.END ? (t.second() ? -shown.sign() : shown.sign())
                : t.kind() == Kind.TRIGGER_IN || t.kind() == Kind.TRIGGER_OUT ? shown.sign() : 0; // a stick half: its way
        return new Step(t.kind(), pictureName(shown), t.title(), hint, shown.index(), way, t.optional(), t.row(), t.fn());
    }

    /** The function a checklist line or "Check and save" row is (null: the centre's, or none). */
    public static PadLayout.Fn fnOf(String row) {
        for (int i = 0; i < CHECK; i++) if (ITEM[i].equals(row)) return WALK.get(i).fn();
        return null;
    }

    // ------------------------------------------------------------------ the checklist

    /** A line of the checklist: DONE, NOW (being moved), NEXT (asked, nothing moved), SKIPPED, or TODO. */
    public enum Mark { TODO, NEXT, NOW, DONE, SKIPPED }

    public record Item(String name, Mark mark) {}

    /** Every function's line (the centre's too), in the walk's order. */
    public List<Item> checklist() {
        Map<String, Mark> marks = new LinkedHashMap<>();
        for (String item : ITEMS) {
            boolean all = true, anyLeft = false;
            for (int j = 0; j < CHECK; j++) {
                if (!item.equals(ITEM[j])) continue;
                all &= done[j];
                anyLeft |= left[j];
            }
            boolean current = index != CHECK && item.equals(ITEM[index]);
            marks.put(item, current ? (following ? Mark.NOW : Mark.NEXT) : all ? Mark.DONE : anyLeft ? Mark.SKIPPED : Mark.TODO);
        }
        List<Item> out = new ArrayList<>();
        marks.forEach((k, v) -> out.add(new Item(k, v)));
        return out;
    }

    public static int itemCount() {
        return ITEMS.size();
    }

    /** Lines whose steps are all done. */
    public int itemsDone() {
        int n = 0;
        for (String item : ITEMS) {
            boolean all = true;
            for (int j = 0; j < CHECK; j++) if (item.equals(ITEM[j])) all &= done[j];
            if (all) n++;
        }
        return n;
    }

    // ------------------------------------------------------------------ what was learnt, and the check

    /** The function's verdict on "Check and save": PASS, or why not. */
    public record Verdict(String row, boolean pass, String words) {}

    public float min(int axis) {
        return min[axis] == Float.MAX_VALUE ? Float.NaN : min[axis];
    }

    public float max(int axis) {
        return max[axis] == -Float.MAX_VALUE ? Float.NaN : max[axis];
    }

    /** An axis's rest (a stick's centre, a trigger's released reading); NaN: not learnt. */
    public float rest(int axis) {
        return restKnown[axis] ? rest[axis] : Float.NaN;
    }

    /** Every function's row with PASS, or what is wrong with its control (a stick resting off centre steers by itself). */
    public List<Verdict> verdicts() {
        List<Verdict> out = new ArrayList<>();
        out.add(axis("STEERING", PadLayout.Fn.STEER, PadMapper.STEER_DEAD));
        out.add(half("RT  FORWARD", PadLayout.Fn.ACCELERATE));
        out.add(half("LT  BRAKE / REVERSE", PadLayout.Fn.BRAKE));
        out.add(axis("CAMERA  LEFT / RIGHT", PadLayout.Fn.CAM_YAW, PadMapper.AIM_DEAD));
        out.add(axis("CAMERA  UP / DOWN", PadLayout.Fn.CAM_PITCH, PadMapper.AIM_DEAD));
        for (T t : WALK) {
            if (t.kind() != Kind.BUTTON) continue;
            boolean ok = seen.contains(t.row()) && working.get(t.fn()) != null;
            out.add(new Verdict(t.row(), ok, ok ? "PASS" : skipped.contains(t.row()) ? "SKIPPED"
                    : working.get(t.fn()) == null ? "NO CONTROL" : "NOT SEEN"));
        }
        return out;
    }

    private Verdict axis(String row, PadLayout.Fn f, float dead) {
        PadLayout.Control c = working.get(f);
        if (skipped.contains(row)) return new Verdict(row, false, "SKIPPED");
        if (c == null) return new Verdict(row, false, "NO CONTROL");
        int a = c.index();
        float lo = min(a), hi = max(a), r = rest(a);
        if (Float.isNaN(lo) || !seen.contains(row) && !fromSaved) return new Verdict(row, false, "NOT SEEN");
        if (-lo < PASS_RANGE || hi < PASS_RANGE) {
            float pos = c.sign() > 0 ? hi : -lo, neg = c.sign() > 0 ? -lo : hi; // the function's way first: right, up
            return new Verdict(row, false, String.format(Locale.ROOT, "SHORT: %d %% / %d %%", pct(neg), pct(pos)));
        }
        if (!Float.isNaN(r) && Math.abs(r) >= dead) return new Verdict(row, false, String.format(Locale.ROOT, "RESTS AT %d %%: OUTSIDE ITS DEAD ZONE", pct(r)));
        return new Verdict(row, true, "PASS");
    }

    private Verdict half(String row, PadLayout.Fn f) {
        PadLayout.Control c = working.get(f);
        if (c == null) return new Verdict(row, false, "NO CONTROL");
        int a = c.index();
        if (c.type() == PadLayout.Control.Type.TRIGGER) {
            float hi = max(a), r = rest(a);
            if (Float.isNaN(hi) || !seen.contains(row) && !fromSaved) return new Verdict(row, false, "NOT SEEN");
            if (trigger(hi) < PASS_RANGE) return new Verdict(row, false, String.format(Locale.ROOT, "SHORT: %d %%", pct(trigger(hi))));
            if (!Float.isNaN(r) && trigger(r) >= PadMapper.TRIGGER_DEAD) return new Verdict(row, false,
                    String.format(Locale.ROOT, "RESTS AT %d %%: OUTSIDE ITS DEAD ZONE", pct(trigger(r))));
            return new Verdict(row, true, "PASS");
        }
        float far = c.sign() > 0 ? max(a) : -min(a), r = rest(a);
        if (Float.isNaN(far) || !seen.contains(row) && !fromSaved) return new Verdict(row, false, "NOT SEEN");
        if (far < PASS_RANGE) return new Verdict(row, false, String.format(Locale.ROOT, "SHORT: %d %%", pct(far)));
        if (!Float.isNaN(r) && Math.abs(r) >= PadMapper.STEER_DEAD) return new Verdict(row, false,
                String.format(Locale.ROOT, "RESTS AT %d %%: OUTSIDE ITS DEAD ZONE", pct(r)));
        return new Verdict(row, true, "PASS");
    }

    private static int pct(float v) {
        return Math.round(v * 100);
    }

    /** Every function passed (a skipped one does not). */
    public boolean allPass() {
        for (Verdict v : verdicts()) if (!v.pass()) return false;
        return true;
    }

    public Set<String> seenRows() {
        return Collections.unmodifiableSet(seen);
    }

    // ------------------------------------------------------------------ kept on this PC

    /** "lx=-1.000:0.010:0.998;...;seen=A  TRACK|..." - what FINISH saves; read back by {@link #checking}. */
    public String encode() {
        StringBuilder b = new StringBuilder();
        String[] names = {"lx", "ly", "rx", "ry", "lt", "rt"};
        for (int i = 0; i < PadState.AXES; i++) {
            if (Float.isNaN(min(i))) continue;
            b.append(names[i]).append('=').append(String.format(Locale.ROOT, "%.3f:%s:%.3f", min(i),
                    Float.isNaN(rest(i)) ? "" : String.format(Locale.ROOT, "%.3f", rest(i)), max(i))).append(';');
        }
        b.append("seen=").append(String.join("|", seen)).append(';');
        b.append("skipped=").append(String.join("|", skipped));
        return b.toString();
    }

    /**
     * A row as saved, in today's words: a row is known by its control's words before the job (the row's id since round
     * 10), so a calibration saved before the pad's jobs changed (rounds 5 and 6: "A  LIGHTS" is now "A  TRACK") still
     * shows its functions seen.
     */
    static String currentRow(String saved) {
        for (T t : WALK) if (saved.equals(t.row())) return saved; // today's words already
        int cut = saved.indexOf("  ");
        String control = cut < 0 ? saved : saved.substring(0, cut);
        for (T t : WALK) {
            if (t.row() == null) continue;
            int c = t.row().indexOf("  ");
            if ((c < 0 ? t.row() : t.row().substring(0, c)).equals(control)) return t.row();
        }
        return saved;
    }

    private boolean decode(String text) {
        if (text == null || text.isBlank()) return false;
        String[] names = {"lx", "ly", "rx", "ry", "lt", "rt"};
        try {
            boolean any = false;
            for (String part : text.split(";")) {
                int eq = part.indexOf('=');
                if (eq < 0) continue;
                String k = part.substring(0, eq).trim(), v = part.substring(eq + 1);
                if (k.equals("seen") || k.equals("skipped")) {
                    for (String r : v.split("\\|")) if (!r.isBlank()) (k.equals("seen") ? seen : skipped).add(currentRow(r));
                    continue;
                }
                int i = java.util.Arrays.asList(names).indexOf(k);
                if (i < 0) continue;
                String[] f = v.split(":", -1);
                if (f.length != 3) return false;
                min[i] = Float.parseFloat(f[0]);
                max[i] = Float.parseFloat(f[2]);
                if (!f[1].isBlank()) {
                    rest[i] = Float.parseFloat(f[1]);
                    restKnown[i] = true;
                }
                if (!Float.isFinite(min[i]) || !Float.isFinite(max[i])) return false;
                any = true;
            }
            return any;
        } catch (NumberFormatException e) {
            return false;
        }
    }
}
