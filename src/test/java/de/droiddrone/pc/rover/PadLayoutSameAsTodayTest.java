package de.droiddrone.pc.rover;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 10: with no layout saved the pad drives exactly as before - PadMapper with the default layout (none set, and the
 * default set) gives the same reading as today's mapper (TodayPadMapper, the copy of dea80eb3) for every poll of a long
 * random sweep: the sticks and triggers at their edges and anywhere, buttons pressed and held, the pad lost and back,
 * the curves changed, the clock standing and jumping.
 */
class PadLayoutSameAsTodayTest {
    static final float[] EDGES = {0f, -0f, 1f, -1f, 0.1f, -0.1f, 0.1000001f, -0.1000001f, 0.15f, -0.15f, 0.05f, -0.05f,
            -0.9f, -0.9000001f, -0.8999999f, -0.89f, 0.95f, -0.95f, 0.5f, -0.5f, 1.2f, -1.3f, Float.NaN,
            Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.MIN_VALUE, -Float.MIN_VALUE};

    @Test
    void theDefaultLayoutReadsAsTodaysMapperPollForPoll() {
        Random rnd = new Random(20261203L);
        TodayPadMapper today = new TodayPadMapper();
        PadMapper none = new PadMapper();
        PadMapper set = new PadMapper();
        set.layout(PadLayout.DEFAULT);
        float[] axes = PadState.rest().axes().clone();
        boolean[] buttons = new boolean[PadState.BUTTONS];
        long now = 5_000;
        int differing = 0;
        for (int i = 0; i < 300_000; i++) {
            int what = rnd.nextInt(100);
            if (what < 40) { // an axis somewhere
                int a = rnd.nextInt(PadState.AXES);
                axes[a] = rnd.nextInt(3) == 0 ? EDGES[rnd.nextInt(EDGES.length)] : rnd.nextFloat() * 2.2f - 1.1f;
            } else if (what < 70) { // a button down or up
                int b = rnd.nextInt(PadState.BUTTONS);
                buttons[b] = !buttons[b];
            } else if (what < 71) {
                today.lost();
                none.lost();
                set.lost();
            } else if (what < 72) {
                double t = rnd.nextInt(4) == 0 ? 0 : rnd.nextDouble() * 1.4 - 0.2, s = rnd.nextInt(4) == 0 ? 0 : rnd.nextDouble() * 1.4 - 0.2;
                today.curves(new TodayPadMapper.Curves(t, s));
                none.curves(new PadMapper.Curves(t, s));
                set.curves(new PadMapper.Curves(t, s));
            } else if (what < 74) { // at rest
                axes = PadState.rest().axes().clone();
                buttons = new boolean[PadState.BUTTONS];
            }
            now += switch (rnd.nextInt(10)) {
                case 0 -> 0;
                case 1 -> 1000 + rnd.nextInt(3000);
                default -> rnd.nextInt(40);
            };
            PadState s = rnd.nextInt(500) == 0 ? null : rnd.nextInt(200) == 0 ? new PadState(null, null)
                    : new PadState(axes.clone(), buttons.clone());
            PadReading want = today.next(s, now), a = none.next(s, now), b = set.next(s, now);
            if (!want.equals(a) || !want.equals(b)) {
                differing++;
                assertEquals(want, a, "poll " + i + " with no layout set");
                assertEquals(want, b, "poll " + i + " with the default layout set");
            }
        }
        assertEquals(0, differing);
    }

    @Test
    void theDefaultLayoutSetAgainChangesNothing() {
        PadMapper m = new PadMapper();
        TodayPadMapper t = new TodayPadMapper();
        PadState held = PadState.rest().press(PadState.A, true).press(PadState.MENU, true).with(PadState.RIGHT_TRIGGER, -1f);
        assertEquals(t.next(held, 100), m.next(held, 100));
        m.layout(PadLayout.DEFAULT); // the same layout: no reset (a held Menu keeps counting, the triggers stay trusted)
        PadState more = held.with(PadState.RIGHT_TRIGGER, 1f);
        assertEquals(t.next(more, 900), m.next(more, 900));
        assertEquals(800, m.next(more, 900).menuHeldMs());
    }
}
