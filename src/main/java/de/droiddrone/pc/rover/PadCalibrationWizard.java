package de.droiddrone.pc.rover;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The rover's Xbox pad calibration (round 4, the pilot: "the end results should be almost identical to the drone
 * calibration with the TX16 only with the XBOX controller and set to the rover setup"): the steering stick to both ends
 * and its centre, each trigger fully in and released, the camera stick four ways, each button once with what it does on
 * the rover, then "Check and save" with the ranges and centres learnt, the dead zones, and pass or fail for every
 * control. The pad's controls are fixed (the Xbox layout), so the steps check each one works and learn how far it goes
 * and where it rests; nothing is reassigned.
 * <p>
 * Round 7 (the pilot, 3 Dec: "Calibration must follow the button inputs. and not say the user pressed the wrong
 * button."): the steps are a checklist in any order. Whatever control the pilot moves is the one being calibrated now -
 * its step becomes the current one, its ends, rest or press are taken from what he does (a stick: its circle - an end
 * counts once reached; a trigger: fully in, then let go; a button: one press), and it is ticked when it has what it
 * needs. Two moved at once are both followed. A ticked control is redone by moving it again. Nothing is ever "the wrong
 * one". With nothing moved, the current step is the first not done (only a hint; the list's order). The centre is taken
 * with hands off and Next, as before. Done - "Check and save" - when every step is done or skipped (SKIP only where it
 * may; it leaves out the current step's whole control).
 * <p>
 * Pure: the window feeds it the pad's states and the time. Stick Y as GLFW reads it (+ down); a trigger -1 out .. 1 in.
 */
public final class PadCalibrationWizard {
    public enum Kind { END, CENTRE, TRIGGER_IN, TRIGGER_OUT, BUTTON, CHECK }

    /**
     * One step: its kind, the control the picture shows (PadRender's names: STEER, RT, CAMERA, A ...), the title and the
     * hint (the drone's style: short, the control in capitals), the axis or button, the way (+1 / -1, an END), whether
     * SKIP may leave it out, and its row on "Check and save" (null: none of its own).
     */
    public record Step(Kind kind, String control, String title, String hint, int index, int way, boolean optional, String row) {
        /** Round 10 (stub): the function this step asks. */
        public PadLayout.Fn fn() {
            return null;
        }
    }

    /** A stick or trigger counts as at its end this far (once reached); one that stops short is taken where it rests still. */
    public static final float FULL = 0.9f, SHORT = 0.6f;
    /** A stick this far out that way, a trigger this far in, a button down: the pilot is moving it - it is followed. */
    public static final float ENGAGE = 0.3f;
    public static final long SHORT_HOLD_MS = 1200, STILL_MS = 500, RELEASE_MS = 250;
    public static final float STILL_TOLERANCE = 0.01f;
    /** On "Check and save": a range this far counts as full, a rest within the dead zone as centred. */
    public static final float PASS_RANGE = 0.95f;

    public static final String KEY = "rover.pad.calibration";
    /** The centre step's line in the checklist (it has no row on "Check and save"). */
    public static final String CENTRE_ITEM = "CENTRE  HANDS OFF";

    private static final int LX = PadState.LEFT_X, LY = PadState.LEFT_Y, RX = PadState.RIGHT_X, RY = PadState.RIGHT_Y,
            LT = PadState.LEFT_TRIGGER, RT = PadState.RIGHT_TRIGGER;

    public static final List<Step> STEPS = List.of(
            new Step(Kind.END, "STEER", "Steer right", "LEFT STICK fully RIGHT.", LX, 1, false, null),
            new Step(Kind.END, "STEER", "Steer left", "LEFT STICK fully LEFT.", LX, -1, false, "STEERING"),
            new Step(Kind.CENTRE, "NONE", "Centre the sticks", "Both sticks to the centre, triggers out. Thumbs off. Then press Next.", -1, 0, false, null),
            new Step(Kind.TRIGGER_IN, "RT", "Throttle: RT in", "RT fully IN. RT drives forward.", RT, 1, false, null),
            new Step(Kind.TRIGGER_OUT, "RT", "Release RT", "Let RT go, fully out.", RT, 0, false, "RT  FORWARD"),
            new Step(Kind.TRIGGER_IN, "LT", "Brake: LT in", "LT fully IN. LT brakes, then reverses.", LT, 1, false, null),
            new Step(Kind.TRIGGER_OUT, "LT", "Release LT", "Let LT go, fully out.", LT, 0, false, "LT  BRAKE / REVERSE"),
            new Step(Kind.END, "CAMERA", "Camera right", "RIGHT STICK fully RIGHT.", RX, 1, true, null),
            new Step(Kind.END, "CAMERA", "Camera left", "RIGHT STICK fully LEFT.", RX, -1, true, "CAMERA  LEFT / RIGHT"),
            new Step(Kind.END, "CAMERA", "Camera up", "RIGHT STICK fully UP.", RY, -1, true, null),
            new Step(Kind.END, "CAMERA", "Camera down", "RIGHT STICK fully DOWN.", RY, 1, true, "CAMERA  UP / DOWN"),
            new Step(Kind.BUTTON, "LB", "Press LB", "Zoom out (held).", PadState.LB, 0, true, "LB  ZOOM OUT"),
            new Step(Kind.BUTTON, "RB", "Press RB", "Zoom in (held).", PadState.RB, 0, true, "RB  ZOOM IN"),
            new Step(Kind.BUTTON, "A", "Press A", "TRACK: the camera locks onto what is at the centre.", PadState.A, 0, true, "A  TRACK"),
            new Step(Kind.BUTTON, "X", "Press X", "Front diff.", PadState.X, 0, true, "X  FRONT DIFF"),
            new Step(Kind.BUTTON, "B", "Press B", "Rear diff.", PadState.B, 0, true, "B  REAR DIFF"),
            new Step(Kind.BUTTON, "Y", "Press Y", "Lights on / off.", PadState.Y, 0, true, "Y  LIGHTS"),
            new Step(Kind.BUTTON, "DUP", "Press D-pad UP", "Camera forward.", PadState.DPAD_UP, 0, true, "D-PAD UP  CAMERA FORWARD"),
            new Step(Kind.BUTTON, "DDOWN", "Press D-pad DOWN", "Camera back.", PadState.DPAD_DOWN, 0, true, "D-PAD DOWN  CAMERA BACK"),
            new Step(Kind.BUTTON, "DLEFT", "Press D-pad LEFT", "Throttle limit down.", PadState.DPAD_LEFT, 0, true, "D-PAD LEFT  LIMIT DOWN"),
            new Step(Kind.BUTTON, "DRIGHT", "Press D-pad RIGHT", "Throttle limit up.", PadState.DPAD_RIGHT, 0, true, "D-PAD RIGHT  LIMIT UP"),
            new Step(Kind.BUTTON, "LS_CLICK", "Click the LEFT STICK", "Press it in: MANUAL / SPEED.", PadState.LEFT_THUMB, 0, true, "LEFT STICK CLICK  MANUAL / SPEED"),
            new Step(Kind.BUTTON, "RS_CLICK", "Click the RIGHT STICK", "Press it in: autofocus.", PadState.RIGHT_THUMB, 0, true, "RIGHT STICK CLICK  AUTOFOCUS"),
            new Step(Kind.BUTTON, "MENU", "Press MENU", "Driving: hold 1 s to arm / disarm.", PadState.MENU, 0, true, "MENU  ARM / DISARM (HOLD 1 S)"),
            new Step(Kind.BUTTON, "VIEW", "Press VIEW", "Driving: a tap cancels a self-driving action.", PadState.VIEW, 0, true, "VIEW  CANCEL SELF-DRIVING"),
            new Step(Kind.CHECK, "NONE", "Check and save", "Move every stick, trigger and button: each must follow. Then FINISH.", -1, 0, false, null));

    private static final int N = STEPS.size(), CHECK = N - 1;
    private static final long NONE = Long.MIN_VALUE;
    /** Each step's line in the checklist: its row, its pair's row (a stick's first end, a trigger's IN), or the centre's. */
    private static final String[] ITEM = new String[N];
    private static final List<String> ITEMS;

    static {
        Set<String> items = new LinkedHashSet<>();
        for (int i = 0; i < CHECK; i++) {
            Step st = STEPS.get(i);
            String item = st.kind() == Kind.CENTRE ? CENTRE_ITEM : st.row();
            for (int j = i + 1; item == null && j < CHECK; j++) {
                if (STEPS.get(j).control().equals(st.control()) && STEPS.get(j).row() != null) item = STEPS.get(j).row();
            }
            if (item == null) throw new IllegalStateException(st.title() + ": no line in the checklist");
            ITEM[i] = item;
            items.add(item);
        }
        ITEMS = List.copyOf(items);
    }

    /** Each axis's smallest and largest reading seen, and its rest (the centre step; a trigger: released). */
    private final float[] min = new float[PadState.AXES], max = new float[PadState.AXES], rest = new float[PadState.AXES];
    private final boolean[] restKnown = new boolean[PadState.AXES];
    /** The controls this wizard saw work (STEP controls by their rows), and those left out. */
    private final Set<String> seen = new LinkedHashSet<>(), skipped = new LinkedHashSet<>();
    /** The step shown now: the one being moved, else the first not done; CHECK when all are done or skipped. */
    private int index;
    private boolean fromSaved;
    private PadState last;
    private long lastNow;

    // each step's own: done or left out, when, and how far it is
    private final boolean[] done = new boolean[N], left = new boolean[N], pressed = new boolean[N], heldFull = new boolean[N];
    private final long[] settledAt = filled(), engagedSince = filled(), heldSince = filled(), releasedSince = filled();
    /** The steps being moved now (followed), from the last update. */
    private final boolean[] followed = new boolean[N];
    private boolean following;
    /** A trigger fully in and not yet let go: its release is asked for. */
    private final boolean[] pulled = new boolean[PadState.AXES];
    /** The steps done or left out, the latest first (BACK takes the latest back). */
    private final Deque<Integer> history = new ArrayDeque<>();
    /** The step BACK took back: the hint until it is done again (-1: none). */
    private int focus = -1;

    // the sticks at rest, shared by every step (the centre's average, a stick or trigger that stops short)
    private long stillSince = NONE;
    private float[] stillRef;
    private double[] stillSum;
    private int stillCount;

    private static long[] filled() {
        long[] a = new long[N];
        Arrays.fill(a, NONE);
        return a;
    }

    public PadCalibrationWizard() {
        for (int i = 0; i < PadState.AXES; i++) {
            min[i] = Float.MAX_VALUE;
            max[i] = -Float.MAX_VALUE;
        }
    }

    /** Opened on "Check and save" with what this PC saved (null or unreadable: from the first step). */
    public static PadCalibrationWizard checking(String saved) {
        PadCalibrationWizard w = new PadCalibrationWizard();
        if (!w.decode(saved)) return new PadCalibrationWizard();
        w.index = CHECK;
        w.fromSaved = true;
        return w;
    }

    /** Nothing saved: "Check and save" with nothing learnt - every control NOT SEEN until CALIBRATE. */
    public static PadCalibrationWizard notCalibrated() {
        PadCalibrationWizard w = new PadCalibrationWizard();
        w.index = CHECK;
        w.fromSaved = true;
        return w;
    }

    /** Round 10 (stub): opened on "Check and save" with this layout. */
    public static PadCalibrationWizard checking(String saved, PadLayout layout) {
        return checking(saved);
    }

    /** Round 10 (stub): the layout learnt so far. */
    public PadLayout layout() {
        return PadLayout.DEFAULT;
    }

    /** Round 10 (stub): today's layout back. */
    public void defaultLayout() {
    }

    /** Round 10 (stub): why SAVE may not keep this layout (null: it may). */
    public String saveBlocked() {
        return "stub";
    }

    /** Learnt nothing (opened with nothing saved, no steps since). */
    public boolean isEmpty() {
        return Float.isNaN(min(PadState.LEFT_X)) && seen.isEmpty();
    }

    public boolean isCheckingSaved() {
        return fromSaved;
    }

    /** The step shown now: the control being moved, else the first not done, else "Check and save". */
    public Step step() {
        return STEPS.get(index);
    }

    public int stepIndex() {
        return index;
    }

    public static int stepCount() {
        return STEPS.size();
    }

    /** The step shown is a control the pilot is moving now (not only the hint). */
    public boolean following() {
        return following;
    }

    /** The first step not done yet (the hint, "Next: ..."), or null when every one is done or left out. */
    public Step hintStep() {
        int h = hint();
        return h == CHECK ? null : STEPS.get(h);
    }

    /** 0..1: how far a stick or trigger that stops short has been held still (END, TRIGGER_IN), for the status line. */
    public double holdProgress(long now) {
        if (index == CHECK || heldSince[index] == NONE || heldFull[index]) return 0;
        return Math.min(1, (now - heldSince[index]) / (double) SHORT_HOLD_MS);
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
        for (int i = 0; i < CHECK; i++) track(i, s, now);
        choose();
    }

    /** One step against the reading: followed while moved, done when it has what it needs. */
    private void track(int i, PadState s, long now) {
        Step st = STEPS.get(i);
        switch (st.kind()) {
            case END, TRIGGER_IN -> {
                float v = st.kind() == Kind.END ? s.axis(st.index()) * st.way() : trigger(s.axis(st.index()));
                engage(i, v >= ENGAGE, now);
                boolean full = v >= FULL, near = v >= SHORT && sticksStill(now);
                if (!full && !near) {
                    heldSince[i] = NONE;
                    return;
                }
                if (heldSince[i] == NONE) heldSince[i] = now;
                heldFull[i] = full;
                if ((full || now - heldSince[i] >= SHORT_HOLD_MS) && (!done[i] || fresh(i))) {
                    settle(i, now, true);
                    if (st.kind() == Kind.TRIGGER_IN) pulled[st.index()] = true;
                }
            }
            case TRIGGER_OUT -> {
                int ax = st.index();
                engage(i, pulled[ax], now);
                if (!pulled[ax] || trigger(s.axis(ax)) > 0.08f) {
                    releasedSince[i] = NONE;
                    return;
                }
                if (releasedSince[i] == NONE) releasedSince[i] = now;
                if (now - releasedSince[i] >= RELEASE_MS) {
                    rest[ax] = s.axis(ax);
                    restKnown[ax] = true;
                    pulled[ax] = false;
                    settle(i, now, true);
                }
            }
            case BUTTON -> {
                boolean down = s.button(st.index());
                engage(i, down, now);
                if (down) {
                    pressed[i] = true;
                } else if (pressed[i]) { // pressed and let go
                    pressed[i] = false;
                    if (!done[i]) settle(i, now, true);
                }
            }
            case CENTRE, CHECK -> { }
        }
    }

    private void engage(int i, boolean on, long now) {
        if (!on) engagedSince[i] = NONE;
        else if (engagedSince[i] == NONE) engagedSince[i] = now;
    }

    /** Moved again since it was done or left out: a redo. */
    private boolean fresh(int i) {
        return engagedSince[i] != NONE && engagedSince[i] > settledAt[i];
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
        settledAt[i] = now;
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

    /** The step to show: of those moved now, one not done first, then the one moved last; else the hint. */
    private void choose() {
        int best = -1;
        boolean bestUndone = false;
        for (int i = 0; i < CHECK; i++) {
            followed[i] = engagedSince[i] != NONE && (!settledStep(i) || fresh(i));
            if (!followed[i]) continue;
            boolean undone = !done[i];
            if (best < 0 || undone && !bestUndone || undone == bestUndone && engagedSince[i] > engagedSince[best]) {
                best = i;
                bestUndone = undone;
            }
        }
        following = best >= 0;
        index = following ? best : hint();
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
        settle(index, now, true);
        choose();
    }

    public boolean canSkip() {
        return step().optional();
    }

    /** SKIP: the current step's control left out (all its steps not done yet); moving it later still calibrates it. */
    public void skip() {
        Step st = step();
        if (!st.optional()) return;
        String item = ITEM[index];
        for (int j = 0; j < CHECK; j++) if (item.equals(ITEM[j]) && !settledStep(j)) settle(j, lastNow, false);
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
        settledAt[i] = engagedSince[i] = heldSince[i] = releasedSince[i] = NONE;
        pressed[i] = false;
        syncRow(ITEM[i]);
        focus = i;
        choose();
    }

    /** A trigger as 0 (out) .. 1 (in). */
    public static float trigger(float v) {
        return Math.max(0, Math.min(1, (v + 1) / 2));
    }

    // ------------------------------------------------------------------ the checklist

    /** A line of the checklist: DONE, NOW (being moved), NEXT (the hint, nothing moved), SKIPPED, or TODO. */
    public enum Mark { TODO, NEXT, NOW, DONE, SKIPPED }

    public record Item(String name, Mark mark) {}

    /** Every control's line (the centre's too), in the list's order. */
    public List<Item> checklist() {
        Map<String, Mark> marks = new LinkedHashMap<>();
        for (String item : ITEMS) {
            boolean all = true, anyLeft = false, now = false;
            for (int j = 0; j < CHECK; j++) {
                if (!item.equals(ITEM[j])) continue;
                all &= done[j];
                anyLeft |= left[j];
                now |= followed[j] && index != CHECK;
            }
            boolean next = !following && index != CHECK && item.equals(ITEM[index]);
            marks.put(item, now ? Mark.NOW : next ? Mark.NEXT : all ? Mark.DONE : anyLeft ? Mark.SKIPPED : Mark.TODO);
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

    /** The control's verdict on "Check and save": PASS, or why not. */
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

    /** Every control's row with PASS, or what is wrong (a stick that rests off its centre steers by itself). */
    public List<Verdict> verdicts() {
        List<Verdict> out = new ArrayList<>();
        out.add(stick("STEERING", LX, PadMapper.STEER_DEAD, false));
        out.add(trig("RT  FORWARD", RT));
        out.add(trig("LT  BRAKE / REVERSE", LT));
        out.add(stick("CAMERA  LEFT / RIGHT", RX, PadMapper.AIM_DEAD, true));
        out.add(stick("CAMERA  UP / DOWN", RY, PadMapper.AIM_DEAD, true));
        for (Step st : STEPS) {
            if (st.kind() != Kind.BUTTON) continue;
            boolean ok = seen.contains(st.row());
            out.add(new Verdict(st.row(), ok, ok ? "PASS" : skipped.contains(st.row()) ? "SKIPPED" : "NOT SEEN"));
        }
        return out;
    }

    private Verdict stick(String row, int axis, float dead, boolean optional) {
        float lo = min(axis), hi = max(axis), c = rest(axis);
        if (skipped.contains(row)) return new Verdict(row, false, "SKIPPED");
        if (Float.isNaN(lo) || !seen.contains(row) && !fromSaved) return new Verdict(row, false, "NOT SEEN");
        if (-lo < PASS_RANGE || hi < PASS_RANGE) return new Verdict(row, false, String.format(Locale.ROOT, "SHORT: %d %% / %d %%", pct(-lo), pct(hi)));
        if (!Float.isNaN(c) && Math.abs(c) >= dead) return new Verdict(row, false, String.format(Locale.ROOT, "RESTS AT %d %%: OUTSIDE ITS DEAD ZONE", pct(c)));
        return new Verdict(row, true, "PASS");
    }

    private Verdict trig(String row, int axis) {
        float hi = max(axis), r = rest(axis);
        if (Float.isNaN(hi) || !seen.contains(row) && !fromSaved) return new Verdict(row, false, "NOT SEEN");
        if (trigger(hi) < PASS_RANGE) return new Verdict(row, false, String.format(Locale.ROOT, "SHORT: %d %%", pct(trigger(hi))));
        if (!Float.isNaN(r) && trigger(r) >= PadMapper.TRIGGER_DEAD) return new Verdict(row, false,
                String.format(Locale.ROOT, "RESTS AT %d %%: OUTSIDE ITS DEAD ZONE", pct(trigger(r))));
        return new Verdict(row, true, "PASS");
    }

    private static int pct(float v) {
        return Math.round(v * 100);
    }

    /** Every control passed (a skipped one does not). */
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
     * A row as saved, in today's words: a row is known by its control (the words before the job), so a calibration saved
     * before the pad's jobs changed (rounds 5 and 6: "A  LIGHTS" is now "A  TRACK") still shows its controls seen.
     */
    static String currentRow(String saved) {
        for (Step st : STEPS) if (saved.equals(st.row())) return saved; // today's words already
        int cut = saved.indexOf("  ");
        String control = cut < 0 ? saved : saved.substring(0, cut);
        for (Step st : STEPS) {
            if (st.row() == null) continue;
            int c = st.row().indexOf("  ");
            if ((c < 0 ? st.row() : st.row().substring(0, c)).equals(control)) return st.row();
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
