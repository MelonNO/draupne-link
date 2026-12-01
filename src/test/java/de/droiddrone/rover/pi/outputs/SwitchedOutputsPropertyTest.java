package de.droiddrone.rover.pi.outputs;

import static de.droiddrone.rover.RoverWire.AUX_COUNT;
import static de.droiddrone.rover.RoverWire.LIGHTS;
import static de.droiddrone.rover.RoverWire.RESULT_DID_NOT_MOVE;
import static de.droiddrone.rover.RoverWire.RESULT_DONE;
import static de.droiddrone.rover.RoverWire.RESULT_NO_FC;
import static de.droiddrone.rover.RoverWire.RESULT_REFUSED_LOCKED;
import static de.droiddrone.rover.RoverWire.RESULT_REFUSED_SPEED;
import static de.droiddrone.rover.RoverWire.RESULT_WORKING;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.droiddrone.rover.RoverRules;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Random requests mixed with everything that can go wrong (lock, Pixhawk link, speed, lost presses, an output that
 * does not move, readings gone, zero or between, cancel), at random frame rates, script loop rates and delays. After
 * every run: no request flipped its output twice, no channel was held up longer than one press, never two channels at
 * once, nothing was pressed that no request asked for, every request got its answer, and throttle was never free
 * while a channel was up or right after a flip.
 */
class SwitchedOutputsPropertyTest {
    private static final int RUNS = 250;
    private static final int PRESS_MS = OutputsConfig.defaults().pressMs;

    @Test
    void randomSequencesNeverDoubleToggleNorHoldAChannelUp() {
        int[] byResult = new int[16];
        int presses = 0, secondPresses = 0, flips = 0;
        for (int run = 0; run < RUNS; run++) {
            long seed = 0x5EED00L + run;
            RoverOutputsSim s;
            try {
                s = oneRun(seed);
            } catch (AssertionError e) {
                throw new AssertionError("seed " + seed + ": " + e.getMessage(), e);
            }
            for (long[] res : s.results) byResult[(int) res[3]]++;
            for (int code = 0; code < byResult.length; code++) if (code != RESULT_WORKING) byResult[code] += s.answeredAtOnce[code];
            for (long[] p : s.presses) {
                presses++;
                if (p[2] == 2) secondPresses++;
            }
            flips += s.toggles.size();
        }
        // the runs really went through every path
        String seen = "presses " + presses + ", second " + secondPresses + ", flips " + flips + ", results " + java.util.Arrays.toString(byResult);
        System.out.println("SwitchedOutputsPropertyTest: " + seen);
        assertTrue(presses > 2 * RUNS && secondPresses > RUNS / 10 && flips > RUNS, seen);
        for (int code : new int[] { RESULT_DONE, RESULT_DID_NOT_MOVE, RESULT_NO_FC, RESULT_REFUSED_LOCKED, RESULT_REFUSED_SPEED }) {
            assertTrue(byResult[code] > RUNS / 25, "result " + code + " seldom: " + seen);
        }
    }

    private static RoverOutputsSim oneRun(long seed) {
        Random r = new Random(seed);
        int hz = 20 + r.nextInt(31);
        OutputsConfig cfg = OutputsConfig.defaults();
        if (r.nextInt(3) == 0) cfg.idleUs = 1000;
        RoverOutputsSim s = new RoverOutputsSim(cfg, hz, seed);
        s.frameJitterMs = r.nextInt(6);
        s.servoDelayMs = 20 + r.nextInt(200);
        s.servoPeriodMs = 200 + r.nextInt(101);
        s.scriptPeriodMs = r.nextInt(4) == 0 ? 50 + r.nextInt(51) : 5 + r.nextInt(16);
        s.linkDelayMs = 1 + r.nextInt(30);
        boolean linkTrouble = r.nextBoolean();
        int[] working = new int[AUX_COUNT];
        s.runFor(1500 + r.nextInt(1500));
        long end = s.t + 30_000;
        while (s.t < end) {
            int what = r.nextInt(100);
            int ch = RoverOutputsSim.TOGGLED_CH[r.nextInt(3)];
            if (what < 45) {
                int item = r.nextInt(AUX_COUNT);
                if (s.request(item, r.nextInt(2)) == RESULT_WORKING) working[item]++;
            } else if (what < 53) {
                s.locked = !s.locked && r.nextInt(3) == 0;
            } else if (what < 60) {
                if (linkTrouble) s.fcLinked = !s.fcLinked || r.nextInt(3) != 0;
            } else if (what < 68) {
                s.armed = r.nextBoolean();
                int k = r.nextInt(4);
                s.speedMs = k == 0 ? Double.NaN : k == 1 ? r.nextDouble() * 3 : r.nextDouble() * RoverRules.AUX_MAX_SPEED_MS;
            } else if (what < 76) {
                if (s.losePresses[ch] < 2) s.losePresses[ch]++;
            } else if (what < 80) {
                s.stuck[ch] = !s.stuck[ch];
            } else if (what < 85) {
                s.reportsOn = !s.reportsOn || r.nextInt(3) != 0;
            } else if (what < 90) {
                int k = r.nextInt(4);
                s.reportOverride[ch] = k == 0 ? -1 : k == 1 ? 1500 : 0;
            } else if (what < 92) {
                s.so.cancel(RESULT_NO_FC, s.t);
            }
            s.runFor(20 + r.nextInt(1000));
        }
        // calm: everything well again, nothing asked: everything must come to rest by itself
        s.locked = false;
        s.fcLinked = true;
        s.reportsOn = true;
        java.util.Arrays.fill(s.reportOverride, 0);
        s.runFor(12_000);
        check(s, working, linkTrouble);
        return s;
    }

    private static void check(RoverOutputsSim s, int[] working, boolean linkTrouble) {
        long bound = PRESS_MS + s.maxFrameGapMs;
        for (int item = 0; item < AUX_COUNT; item++) {
            if (item == LIGHTS) continue;
            int ch = s.so.config().outputs[item].rcChannel;
            // never held up longer than one press (first high frame to the release frame)
            assertTrue(s.maxPiHighMs[ch] <= bound, "channel " + ch + " sent high " + s.maxPiHighMs[ch] + " ms > " + bound);
            if (!linkTrouble) assertTrue(s.maxHighMs[ch] <= bound, "channel " + ch + " high at the Pixhawk " + s.maxHighMs[ch] + " ms");
            assertEquals(s.idleUs, s.rcIn[ch], "released at the end");

            // jobs: from one first press to the next; at most two presses and at most one real flip each
            List<Long> starts = new ArrayList<>();
            int jobPresses = 0;
            for (long[] p : s.presses) {
                if (p[1] != item) continue;
                if (p[2] == 1) {
                    starts.add(p[0]);
                    jobPresses = 1;
                } else {
                    assertEquals(2, p[2], "press number");
                    jobPresses++;
                    assertTrue(jobPresses <= 2, "more than two presses for one request");
                }
            }
            for (long[] tg : s.toggles) {
                if (tg[1] != ch) continue;
                assertFalse(starts.isEmpty() || tg[0] < starts.get(0), "a flip before any press of output " + ch);
            }
            for (int k = 0; k < starts.size(); k++) {
                long from = starts.get(k), to = k + 1 < starts.size() ? starts.get(k + 1) : Long.MAX_VALUE;
                int flips = 0;
                for (long[] tg : s.toggles) if (tg[1] == ch && tg[0] >= from && tg[0] < to) flips++;
                assertTrue(flips <= 1, "request pressed at " + from + " flipped output " + ch + " " + flips + " times");
            }
            // nothing pressed on its own: each first press belongs to a request that answered WORKING
            assertTrue(starts.size() <= working[item], "item " + item + ": " + starts.size() + " jobs for " + working[item] + " requests");
            assertTrue(s.countResults(item) <= working[item], "more answers than requests");
            assertTrue(s.so.result(item) != RESULT_WORKING, "item " + item + " still working at rest");
        }
        assertFalse(s.so.busy());
        assertTrue(s.so.result(LIGHTS) != RESULT_WORKING);
        if (!linkTrouble) assertEquals(0, s.simultaneousHigh, "two channels up at the Pixhawk at once");

        // per frame: never two channels sent high; throttle never free while one is sent high or right after a flip
        for (int i = 0; i < s.frames.size(); i++) {
            int[] f = s.frames.get(i);
            long ft = s.frameTimes.get(i);
            int high = 0;
            for (int ch : RoverOutputsSim.TOGGLED_CH) if (f[ch] > 1600) high++;
            assertTrue(high <= 1, "two channels high in the frame at " + ft);
            if (s.frameBlockedState.get(i)) assertEquals(0, high, "pressed while locked or unlinked, frame at " + ft);
            if (s.frameAllowed.get(i)) {
                assertEquals(0, high, "throttle free in a frame with a press, at " + ft);
                // a frame that never reaches the Pixhawk carries no throttle; the first one that does after a link
                // gap is held (the release frame of a cut press marks a change)
                if (!s.frameDelivered.get(i)) continue;
                for (long[] tg : s.toggles) {
                    // the flip comes inside its press, before the release reaches the Pixhawk (settle counts from the release)
                    assertFalse(tg[0] <= ft && ft - tg[0] < RoverRules.AUX_SETTLE_MS - s.linkDelayMs,
                            "throttle free " + (ft - tg[0]) + " ms after a flip, at " + ft);
                }
            }
        }
    }
}
