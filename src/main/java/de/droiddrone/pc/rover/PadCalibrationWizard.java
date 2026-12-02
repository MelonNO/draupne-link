package de.droiddrone.pc.rover;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The rover's Xbox pad calibration (round 4, the pilot: "the end results should be almost identical to the drone
 * calibration with the TX16 only with the XBOX controller and set to the rover setup"): the drone's wizard, step for
 * step, for the pad - the steering stick to both ends and its centre, each trigger fully in and released, the camera
 * stick four ways, each button once with what it does on the rover, then "Check and save" with the ranges and centres
 * learnt, the dead zones, and pass or fail for every control. The pad's controls are fixed (the Xbox layout), so the
 * steps check each one works and learn how far it goes and where it rests; nothing is reassigned.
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
    public record Step(Kind kind, String control, String title, String hint, int index, int way, boolean optional, String row) {}

    /** A stick or trigger counts as at its end this far; one that stops short is taken where it rests still. */
    public static final float FULL = 0.9f, SHORT = 0.6f;
    public static final long HOLD_MS = 400, SHORT_HOLD_MS = 1200, STILL_MS = 500, RELEASE_MS = 250;
    public static final float STILL_TOLERANCE = 0.01f;
    /** On "Check and save": a range this far counts as full, a rest within the dead zone as centred. */
    public static final float PASS_RANGE = 0.95f;
    /** Another control this far from its rest while one is asked: the pilot moved the wrong one. */
    public static final float WRONG = 0.6f;

    public static final String KEY = "rover.pad.calibration";

    private static final int LX = PadState.LEFT_X, LY = PadState.LEFT_Y, RX = PadState.RIGHT_X, RY = PadState.RIGHT_Y,
            LT = PadState.LEFT_TRIGGER, RT = PadState.RIGHT_TRIGGER;

    public static final List<Step> STEPS = List.of(
            new Step(Kind.END, "STEER", "Steer right", "LEFT STICK fully RIGHT and hold.", LX, 1, false, null),
            new Step(Kind.END, "STEER", "Steer left", "LEFT STICK fully LEFT and hold.", LX, -1, false, "STEERING"),
            new Step(Kind.CENTRE, "NONE", "Centre the sticks", "Both sticks to the centre, triggers out. Thumbs off. Then press Next.", -1, 0, false, null),
            new Step(Kind.TRIGGER_IN, "RT", "Throttle: RT in", "RT fully IN and hold. RT drives forward.", RT, 1, false, null),
            new Step(Kind.TRIGGER_OUT, "RT", "Release RT", "Let RT go, fully out.", RT, 0, false, "RT  FORWARD"),
            new Step(Kind.TRIGGER_IN, "LT", "Brake: LT in", "LT fully IN and hold. LT brakes, then reverses.", LT, 1, false, null),
            new Step(Kind.TRIGGER_OUT, "LT", "Release LT", "Let LT go, fully out.", LT, 0, false, "LT  BRAKE / REVERSE"),
            new Step(Kind.END, "CAMERA", "Camera right", "RIGHT STICK fully RIGHT and hold.", RX, 1, true, null),
            new Step(Kind.END, "CAMERA", "Camera left", "RIGHT STICK fully LEFT and hold.", RX, -1, true, "CAMERA  LEFT / RIGHT"),
            new Step(Kind.END, "CAMERA", "Camera up", "RIGHT STICK fully UP and hold.", RY, -1, true, null),
            new Step(Kind.END, "CAMERA", "Camera down", "RIGHT STICK fully DOWN and hold.", RY, 1, true, "CAMERA  UP / DOWN"),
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

    /** Each axis's smallest and largest reading seen, and its rest (the centre step; a trigger: released). */
    private final float[] min = new float[PadState.AXES], max = new float[PadState.AXES], rest = new float[PadState.AXES];
    private final boolean[] restKnown = new boolean[PadState.AXES];
    /** The controls this wizard saw work (STEP controls by their rows), and those left out. */
    private final Set<String> seen = new LinkedHashSet<>(), skipped = new LinkedHashSet<>();
    private int index;
    private boolean fromSaved;
    private PadState last;
    private long heldSince = -1, stillSince = -1, releasedSince = -1;
    private float[] stillRef;
    private double[] stillSum;
    private int stillCount;
    private boolean pressed;
    private String wrong;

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
        w.index = STEPS.size() - 1;
        w.fromSaved = true;
        return w;
    }

    /** Nothing saved: "Check and save" with nothing learnt - every control NOT SEEN until CALIBRATE. */
    public static PadCalibrationWizard notCalibrated() {
        PadCalibrationWizard w = new PadCalibrationWizard();
        w.index = STEPS.size() - 1;
        w.fromSaved = true;
        return w;
    }

    /** Learnt nothing (opened with nothing saved, no steps since). */
    public boolean isEmpty() {
        return Float.isNaN(min(PadState.LEFT_X)) && seen.isEmpty();
    }

    public boolean isCheckingSaved() {
        return fromSaved;
    }

    public Step step() {
        return STEPS.get(index);
    }

    public int stepIndex() {
        return index;
    }

    public static int stepCount() {
        return STEPS.size();
    }

    /** The control the pilot moved instead of the asked one (its words), or null. */
    public String wrong() {
        return wrong;
    }

    /** 0..1: how far the asked control has been held (END, TRIGGER_IN), for the status line. */
    public double holdProgress(long now) {
        if (heldSince < 0) return 0;
        return Math.min(1, (now - heldSince) / (double) HOLD_MS);
    }

    public void update(PadState s, long now) {
        if (s == null) return;
        last = s;
        Step st = step();
        if (st.kind() == Kind.CHECK) { // the check only shows: saving what was there changes nothing
            wrong = null;
            return;
        }
        for (int i = 0; i < PadState.AXES; i++) {
            float v = s.axis(i);
            min[i] = Math.min(min[i], v);
            max[i] = Math.max(max[i], v);
        }
        wrong = wrongControl(s, st);
        switch (st.kind()) {
            case END -> {
                float v = s.axis(st.index()) * st.way();
                boolean full = v >= FULL, near = v >= SHORT && still(s, now);
                if (!full && !near) {
                    heldSince = -1;
                    return;
                }
                if (heldSince < 0) heldSince = now;
                if (now - heldSince >= (full ? HOLD_MS : SHORT_HOLD_MS)) {
                    if (st.row() != null) seen.add(st.row());
                    advance();
                }
            }
            case CENTRE -> still(s, now);
            case TRIGGER_IN -> {
                float v = trigger(s.axis(st.index()));
                boolean full = v >= FULL, near = v >= SHORT && still(s, now);
                if (!full && !near) {
                    heldSince = -1;
                    return;
                }
                if (heldSince < 0) heldSince = now;
                if (now - heldSince >= (full ? HOLD_MS : SHORT_HOLD_MS)) advance();
            }
            case TRIGGER_OUT -> {
                float v = trigger(s.axis(st.index()));
                if (v > 0.08f) {
                    releasedSince = -1;
                    return;
                }
                if (releasedSince < 0) releasedSince = now;
                if (now - releasedSince >= RELEASE_MS) {
                    rest[st.index()] = s.axis(st.index());
                    restKnown[st.index()] = true;
                    seen.add(st.row());
                    advance();
                }
            }
            case BUTTON -> {
                if (s.button(st.index())) {
                    pressed = true;
                } else if (pressed) { // pressed and let go: on, so the next step does not see this press
                    seen.add(st.row());
                    advance();
                }
            }
            case CHECK -> { }
        }
    }

    /** The sticks have rested STILL_MS (and their average over it is kept for the centre). */
    private boolean still(PadState s, long now) {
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
        return now - stillSince >= STILL_MS;
    }

    /** CENTRE: the sticks rested long enough, the triggers out - Next may take the centres. */
    public boolean centreReady(long now) {
        if (step().kind() != Kind.CENTRE || stillRef == null || last == null) return false;
        return now - stillSince >= STILL_MS && trigger(last.axis(LT)) < 0.1f && trigger(last.axis(RT)) < 0.1f;
    }

    public boolean canNext(long now) {
        return switch (step().kind()) {
            case CENTRE -> centreReady(now);
            case CHECK -> true;
            default -> false; // the steps go on by themselves when done
        };
    }

    public void next(long now) {
        Step st = step();
        if (st.kind() == Kind.CENTRE) {
            if (!centreReady(now)) return;
            int[] sticks = {LX, LY, RX, RY};
            for (int k = 0; k < sticks.length; k++) {
                rest[sticks[k]] = (float) (stillSum[k] / Math.max(1, stillCount));
                restKnown[sticks[k]] = true;
            }
            advance();
        }
    }

    public boolean canSkip() {
        return step().optional();
    }

    public void skip() {
        Step st = step();
        if (!st.optional()) return;
        if (st.row() != null) skipped.add(st.row());
        advance();
    }

    public boolean canBack() {
        return index > 0 && !fromSaved;
    }

    public void back() {
        if (!canBack()) return;
        index--;
        Step st = step();
        if (st.row() != null) {
            seen.remove(st.row());
            skipped.remove(st.row());
        }
        reset();
    }

    private void advance() {
        if (index < STEPS.size() - 1) index++;
        reset();
    }

    private void reset() {
        heldSince = stillSince = releasedSince = -1;
        stillRef = null;
        pressed = false;
        wrong = null;
    }

    /** A trigger as 0 (out) .. 1 (in). */
    public static float trigger(float v) {
        return Math.max(0, Math.min(1, (v + 1) / 2));
    }

    /** What the pilot moved that the step did not ask for, in words ("RT", "B"), or null. */
    private String wrongControl(PadState s, Step st) {
        if (st.kind() == Kind.CHECK || st.kind() == Kind.CENTRE) return null;
        String[] axisNames = {"LEFT STICK", "LEFT STICK", "RIGHT STICK", "RIGHT STICK", "LT", "RT"};
        for (int i = 0; i < PadState.AXES; i++) {
            if (i == st.index() || st.kind() == Kind.END && sameStick(i, st.index())) continue;
            float v = i == LT || i == RT ? trigger(s.axis(i)) : Math.abs(s.axis(i) - (restKnown[i] ? rest[i] : 0));
            if (v >= WRONG) return axisNames[i];
        }
        String[] buttonNames = {"A", "B", "X", "Y", "LB", "RB", "VIEW", "MENU", "XBOX", "LEFT STICK CLICK", "RIGHT STICK CLICK",
                "D-PAD UP", "D-PAD RIGHT", "D-PAD DOWN", "D-PAD LEFT"};
        for (int b = 0; b < buttonNames.length; b++) {
            if (st.kind() == Kind.BUTTON && b == st.index()) continue;
            if (s.button(b)) return buttonNames[b];
        }
        return null;
    }

    private static boolean sameStick(int a, int b) {
        return a / 2 == b / 2 && a < 4 && b < 4;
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
