package de.droiddrone.rover.pi.outputs;

import static de.droiddrone.rover.RoverWire.FRONT_DIFF;
import static de.droiddrone.rover.RoverWire.GEAR;
import static de.droiddrone.rover.RoverWire.LIGHTS;
import static de.droiddrone.rover.RoverWire.POS_BETWEEN;
import static de.droiddrone.rover.RoverWire.POS_OFF;
import static de.droiddrone.rover.RoverWire.POS_ON;
import static de.droiddrone.rover.RoverWire.POS_UNKNOWN;
import static de.droiddrone.rover.RoverWire.REAR_DIFF;
import static de.droiddrone.rover.RoverWire.RESULT_DID_NOT_MOVE;
import static de.droiddrone.rover.RoverWire.RESULT_DONE;
import static de.droiddrone.rover.RoverWire.RESULT_NO_FC;
import static de.droiddrone.rover.RoverWire.RESULT_REFUSED_LOCKED;
import static de.droiddrone.rover.RoverWire.RESULT_REFUSED_SPEED;
import static de.droiddrone.rover.RoverWire.RESULT_UNKNOWN_ITEM;
import static de.droiddrone.rover.RoverWire.RESULT_WORKING;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.droiddrone.rover.RoverRules;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class SwitchedOutputsTest {
    private static final int PRESS_MS = 200, VERIFY_MS = 1000;

    /** A booted rover with the default settings (rest value 1000) and the Pixhawk as measured. */
    private static RoverOutputsSim booted(int hz) {
        return booted(hz, OutputsConfig.defaults().idleUs);
    }

    /**
     * A booted rover: readings flowing, everything at its off end, the interlock settled. Rest value 0 ("released")
     * only works on a Pixhawk where a released channel reads low, so that variant runs on one (see
     * restValueZeroOnTheRealPixhawk... for what the real one does).
     */
    private static RoverOutputsSim booted(int hz, int idleUs) {
        OutputsConfig c = OutputsConfig.defaults();
        c.idleUs = idleUs;
        RoverOutputsSim s = new RoverOutputsSim(c, hz, hz + idleUs);
        if (idleUs == 0) s.releaseKeepsLast = false;
        s.runFor(2500);
        assertEquals(POS_OFF, s.so.position(FRONT_DIFF, s.t));
        assertEquals(POS_OFF, s.so.position(REAR_DIFF, s.t));
        assertEquals(POS_UNKNOWN, s.so.position(GEAR, s.t), "no gear output (round 4)");
        return s;
    }

    private static int highFrames(RoverOutputsSim s, int ch) {
        int n = 0;
        for (int[] f : s.frames) if (f[ch] > 1600) n++;
        return n;
    }

    @ParameterizedTest
    @CsvSource({ "20, 1000", "50, 1000", "20, 0", "50, 0" })
    void setOnThenOff(int hz, int idleUs) {
        RoverOutputsSim s = booted(hz, idleUs);
        assertEquals(RESULT_WORKING, s.request(FRONT_DIFF, 1));
        assertEquals(RESULT_WORKING, s.so.result(FRONT_DIFF));
        assertEquals(RESULT_DONE, s.runUntilResult(FRONT_DIFF, 3000));
        assertEquals(RESULT_DONE, s.so.result(FRONT_DIFF));
        assertEquals(RoverOutputsSim.MAX, s.output[3]);
        assertEquals(POS_ON, s.so.position(FRONT_DIFF, s.t));
        assertEquals(1, s.pressCount(FRONT_DIFF));
        assertEquals(1, s.toggleCount(3));
        // held exactly the press time at the Pixhawk, in whole frames; then released
        assertEquals(PRESS_MS, s.maxHighMs[3]);
        assertEquals(PRESS_MS, s.maxPiHighMs[3]);
        assertEquals(PRESS_MS / (1000 / hz), highFrames(s, 3));
        assertEquals(s.idleUs, s.rcIn[3]);
        // nothing else moved
        assertEquals(RoverOutputsSim.MIN, s.output[4]);
        assertEquals(RoverOutputsSim.MIN, s.output[6]);
        assertEquals(0, highFrames(s, 4) + highFrames(s, 6));

        s.runFor(500);
        assertEquals(RESULT_WORKING, s.request(FRONT_DIFF, 0));
        assertEquals(RESULT_DONE, s.runUntilResult(FRONT_DIFF, 3000));
        assertEquals(RoverOutputsSim.MIN, s.output[3]);
        assertEquals(POS_OFF, s.so.position(FRONT_DIFF, s.t));
        assertEquals(2, s.pressCount(FRONT_DIFF));
        assertEquals(2, s.toggleCount(3));
        s.runFor(5000);
        assertEquals(2, s.toggleCount(3), "nothing on its own afterwards");
        assertEquals(s.idleUs, s.rcIn[3]);
    }

    @ParameterizedTest
    @CsvSource({ "20, 1000", "50, 1000", "20, 0", "50, 0" })
    void gearAndRearDiffUseTheirOwnChannels(int hz, int idleUs) {
        RoverOutputsSim s = booted(hz, idleUs);
        assertEquals(RESULT_UNKNOWN_ITEM, s.request(GEAR, 1), "no gear (round 4)");
        assertEquals(RESULT_WORKING, s.request(REAR_DIFF, 1));
        assertEquals(RESULT_DONE, s.runUntilResult(REAR_DIFF, 3000));
        assertEquals(RoverOutputsSim.MIN, s.output[6], "the script's gear output untouched");
        assertEquals(0, highFrames(s, 6), "channel 6 never pressed");
        assertEquals(RoverOutputsSim.MAX, s.output[4]);
        assertEquals(RoverOutputsSim.MIN, s.output[3]);
        assertEquals(0, highFrames(s, 3));
    }

    @ParameterizedTest
    @CsvSource({ "20, 1000", "50, 1000", "20, 0", "50, 0" })
    void alreadyThereTouchesNothing(int hz, int idleUs) {
        RoverOutputsSim s = booted(hz, idleUs);
        assertEquals(RESULT_DONE, s.request(REAR_DIFF, 0));
        assertEquals(RESULT_DONE, s.so.result(REAR_DIFF));
        s.runFor(3000);
        assertEquals(0, s.pressCount(REAR_DIFF));
        assertEquals(0, highFrames(s, 4));
        assertEquals(0, s.results.size(), "a final answer at once has no callback");
    }

    @ParameterizedTest
    @CsvSource({ "20, 1000", "50, 1000", "20, 0", "50, 0" })
    void lostPressGetsOneMoreAndNeverADoubleToggle(int hz, int idleUs) {
        RoverOutputsSim s = booted(hz, idleUs);
        s.losePresses[4] = 1;
        assertEquals(RESULT_WORKING, s.request(REAR_DIFF, 1));
        assertEquals(RESULT_DONE, s.runUntilResult(REAR_DIFF, 5000));
        assertEquals(2, s.pressCount(REAR_DIFF));
        assertEquals(1, s.toggleCount(4));
        assertEquals(1, s.risesAbove1800[4], "the Pixhawk saw only the second press");
        assertEquals(RoverOutputsSim.MAX, s.output[4]);
        long first = s.presses.get(0)[0], second = s.presses.get(1)[0];
        assertTrue(second - first >= PRESS_MS + VERIFY_MS, "second press only after the whole verify time: " + (second - first));
        assertEquals(PRESS_MS, s.maxPiHighMs[4]);
    }

    @ParameterizedTest
    @CsvSource({ "20, 1000", "50, 1000", "20, 0", "50, 0" })
    void outputThatNeverMovesEndsAfterExactlyTwoPresses(int hz, int idleUs) {
        RoverOutputsSim s = booted(hz, idleUs);
        s.stuck[3] = true;
        assertEquals(RESULT_WORKING, s.request(FRONT_DIFF, 1));
        assertEquals(RESULT_DID_NOT_MOVE, s.runUntilResult(FRONT_DIFF, 6000));
        assertEquals(2, s.pressCount(FRONT_DIFF));
        assertEquals(2, s.risesAbove1800[3]);
        s.runFor(10_000);
        assertEquals(2, s.pressCount(FRONT_DIFF), "never retried on its own");
        assertEquals(RESULT_DID_NOT_MOVE, s.so.result(FRONT_DIFF));
        assertFalse(s.so.busy());
    }

    @ParameterizedTest
    @CsvSource({ "20, 1000", "50, 1000", "20, 0", "50, 0" })
    void readingGoneMidWayMeansNoSecondPress(int hz, int idleUs) {
        RoverOutputsSim s = booted(hz, idleUs);
        s.losePresses[3] = 1; // the press is lost AND the readings stop: a second press would be blind
        assertEquals(RESULT_WORKING, s.request(FRONT_DIFF, 1));
        s.runFor(100);
        assertEquals(1, s.pressCount(FRONT_DIFF));
        s.reportsOn = false;
        assertEquals(RESULT_NO_FC, s.runUntilResult(FRONT_DIFF, 5000));
        s.runFor(5000);
        assertEquals(1, s.pressCount(FRONT_DIFF));
    }

    @ParameterizedTest
    @CsvSource({ "20, 1000", "50, 1000", "20, 0", "50, 0" })
    void readingZeroMidWayMeansNoSecondPress(int hz, int idleUs) {
        RoverOutputsSim s = booted(hz, idleUs);
        s.losePresses[3] = 1;
        assertEquals(RESULT_WORKING, s.request(FRONT_DIFF, 1));
        s.runFor(500);
        s.reportOverride[3] = -1; // one report of 0, then the truth again (still the old end)
        s.runFor(250);
        s.reportOverride[3] = 0;
        long r = s.runUntilResult(FRONT_DIFF, 5000);
        assertEquals(RESULT_DID_NOT_MOVE, r);
        assertEquals(1, s.pressCount(FRONT_DIFF));
        assertEquals(RoverOutputsSim.MIN, s.output[3]);
    }

    @ParameterizedTest
    @CsvSource({ "20, 1000", "50, 1000", "20, 0", "50, 0" })
    void readingBetweenMeansNoSecondPress(int hz, int idleUs) {
        RoverOutputsSim s = booted(hz, idleUs);
        s.losePresses[4] = 1;
        assertEquals(RESULT_WORKING, s.request(REAR_DIFF, 1));
        s.runFor(300);
        s.reportOverride[4] = 1500;
        assertEquals(RESULT_DID_NOT_MOVE, s.runUntilResult(REAR_DIFF, 5000));
        assertEquals(1, s.pressCount(REAR_DIFF));
        assertEquals(POS_BETWEEN, s.so.position(REAR_DIFF, s.t));
    }

    /** Runs until the first press of {@code item} is on, plus {@code extraMs}. */
    private static void intoPress(RoverOutputsSim s, int item, long extraMs) {
        while (s.pressCount(item) == 0) s.step();
        s.runFor(extraMs);
        assertTrue(s.so.pressing());
    }

    @ParameterizedTest
    @CsvSource({ "20, 1000", "50, 1000", "20, 0", "50, 0" })
    void lockMidPressReleasesInTheNextFrame(int hz, int idleUs) {
        RoverOutputsSim s = booted(hz, idleUs);
        assertEquals(RESULT_WORKING, s.request(FRONT_DIFF, 1));
        intoPress(s, FRONT_DIFF, 30);
        long at = s.t + 1;
        s.locked = true;
        assertEquals(RESULT_REFUSED_LOCKED, s.runUntilResult(FRONT_DIFF, 1000));
        assertEquals(s.idleUs, s.firstFrameValueFrom(at, 3), "the first frame after the lock releases");
        assertFalse(s.so.pressing());
        s.runFor(3000);
        assertTrue(s.maxPiHighMs[3] <= 30 + 1000 / hz, "held " + s.maxPiHighMs[3]);
        assertEquals(1, s.pressCount(FRONT_DIFF));
        assertEquals(0, s.toggleCount(3), "cut before the script's 60 ms");
    }

    @ParameterizedTest
    @CsvSource({ "20, 1000", "50, 1000", "20, 0", "50, 0" })
    void linkLossMidPressReleasesInTheNextFrame(int hz, int idleUs) {
        RoverOutputsSim s = booted(hz, idleUs);
        assertEquals(RESULT_WORKING, s.request(REAR_DIFF, 1));
        intoPress(s, REAR_DIFF, 100);
        long at = s.t + 1;
        s.fcLinked = false;
        assertEquals(RESULT_NO_FC, s.runUntilResult(REAR_DIFF, 1000));
        assertEquals(s.idleUs, s.firstFrameValueFrom(at, 4));
        s.fcLinked = true;
        s.runFor(5000);
        assertEquals(1, s.pressCount(REAR_DIFF), "nothing retried when the link came back");
        assertEquals(s.idleUs, s.rcIn[4]);
    }

    @ParameterizedTest
    @CsvSource({ "20, 1000", "50, 1000", "20, 0", "50, 0" })
    void cancelMidPressReleasesInTheNextFrame(int hz, int idleUs) {
        RoverOutputsSim s = booted(hz, idleUs);
        assertEquals(RESULT_WORKING, s.request(REAR_DIFF, 1));
        intoPress(s, REAR_DIFF, 40);
        s.so.cancel(RESULT_NO_FC, s.t);
        assertEquals(RESULT_NO_FC, s.so.result(REAR_DIFF));
        long at = s.t + 1;
        s.runFor(5000);
        assertEquals(s.idleUs, s.firstFrameValueFrom(at, 4));
        assertEquals(1, s.pressCount(REAR_DIFF));
    }

    @ParameterizedTest
    @CsvSource({ "20, 1000", "50, 1000", "20, 0", "50, 0" })
    void twoRequestsAtOnceArePressedOneAfterTheOther(int hz, int idleUs) {
        RoverOutputsSim s = booted(hz, idleUs);
        assertEquals(RESULT_WORKING, s.request(FRONT_DIFF, 1));
        assertEquals(RESULT_WORKING, s.request(REAR_DIFF, 1));
        assertEquals(RESULT_WORKING, s.so.result(REAR_DIFF));
        s.runFor(6000);
        assertEquals(RESULT_DONE, s.so.result(FRONT_DIFF));
        assertEquals(RESULT_DONE, s.so.result(REAR_DIFF));
        assertEquals(0, s.simultaneousHigh, "never two channels pressed at once");
        assertEquals(FRONT_DIFF, s.presses.get(0)[1], "in request order");
        assertEquals(REAR_DIFF, s.presses.get(1)[1]);
        assertEquals(RoverOutputsSim.MAX, s.output[3]);
        assertEquals(RoverOutputsSim.MAX, s.output[4]);
    }

    @ParameterizedTest
    @CsvSource({ "20, 1000", "50, 1000", "20, 0", "50, 0" })
    void repeatAndOppositeOfTheRunningRequest(int hz, int idleUs) {
        RoverOutputsSim s = booted(hz, idleUs);
        assertEquals(RESULT_WORKING, s.request(FRONT_DIFF, 1));
        intoPress(s, FRONT_DIFF, 20);
        assertEquals(RESULT_WORKING, s.request(FRONT_DIFF, 1), "a repeat is the same request");
        assertEquals(RESULT_WORKING, s.request(FRONT_DIFF, 0), "the opposite waits its turn");
        assertEquals(RESULT_WORKING, s.runUntilResult(FRONT_DIFF, 3000) == RESULT_DONE ? s.so.result(FRONT_DIFF) : -1,
                "the first one done, the latest still working");
        s.runFor(8000);
        assertEquals(2, s.toggleCount(3));
        assertEquals(RoverOutputsSim.MIN, s.output[3]);
        assertEquals(RESULT_DONE, s.so.result(FRONT_DIFF));
        assertEquals(2, s.countResults(FRONT_DIFF));
    }

    @ParameterizedTest
    @CsvSource({ "20, 1000", "50, 1000", "20, 0", "50, 0" })
    void aChangeOfMindBeforeThePressPressesNothing(int hz, int idleUs) {
        RoverOutputsSim s = booted(hz, idleUs);
        assertEquals(RESULT_WORKING, s.request(REAR_DIFF, 1));
        assertEquals(RESULT_DONE, s.request(REAR_DIFF, 0), "still off, nothing was pressed");
        assertEquals(RESULT_WORKING, s.request(REAR_DIFF, 1));
        assertEquals(RESULT_DONE, s.runUntilResult(REAR_DIFF, 3000));
        s.runFor(3000);
        assertEquals(1, s.pressCount(REAR_DIFF));
        assertEquals(1, s.toggleCount(4));
        assertEquals(1, s.countResults(REAR_DIFF), "the replaced one reports nothing");
        assertFalse(s.so.busy());
    }

    @Test
    void theLatestRequestsAnswerStaysWhenAnOlderOneEnds() {
        RoverOutputsSim s = booted(50);
        assertEquals(RESULT_WORKING, s.request(REAR_DIFF, 1));
        intoPress(s, REAR_DIFF, 20);
        s.speedMs = 3;
        assertEquals(RESULT_REFUSED_SPEED, s.request(REAR_DIFF, 0));
        assertEquals(RESULT_REFUSED_SPEED, s.so.result(REAR_DIFF));
        s.runFor(3000);
        assertEquals(RESULT_DONE, s.lastResult(REAR_DIFF), "the running one still finished and reported");
        assertEquals(RESULT_REFUSED_SPEED, s.so.result(REAR_DIFF), "the latest answer is kept");
        assertEquals(RoverOutputsSim.MAX, s.output[4]);
    }

    @ParameterizedTest
    @CsvSource({ "20, 1000", "50, 1000", "20, 0", "50, 0" })
    void aQueuedRequestIsReplacedByANewerOne(int hz, int idleUs) {
        RoverOutputsSim s = booted(hz, idleUs);
        assertEquals(RESULT_WORKING, s.request(REAR_DIFF, 1));
        assertEquals(RESULT_WORKING, s.request(FRONT_DIFF, 1)); // queued behind the gear
        assertEquals(RESULT_DONE, s.request(FRONT_DIFF, 0), "the newest wish: already off; the queued 'on' is dropped");
        s.runFor(6000);
        assertEquals(0, s.pressCount(FRONT_DIFF));
        assertEquals(RoverOutputsSim.MIN, s.output[3]);
        assertEquals(RoverOutputsSim.MAX, s.output[4]);
    }

    /** The script's own loop period: a 200 ms press holds two of its looks 60 ms apart for loops up to 100 ms. */
    @ParameterizedTest
    @ValueSource(ints = { 1, 20, 50, 100 })
    void scriptLoopRates(int scriptPeriodMs) {
        for (int hz : new int[] { 20, 50 }) {
            RoverOutputsSim s = new RoverOutputsSim(hz, scriptPeriodMs);
            s.scriptPeriodMs = scriptPeriodMs;
            s.runFor(2500);
            for (int round = 0; round < 6; round++) {
                assertEquals(RESULT_WORKING, s.request(REAR_DIFF, (round + 1) % 2));
                assertEquals(RESULT_DONE, s.runUntilResult(REAR_DIFF, 4000));
                s.runFor(300);
            }
            assertEquals(6, s.pressCount(REAR_DIFF), "one press each at " + hz + " Hz, script every " + scriptPeriodMs + " ms");
            assertEquals(6, s.toggleCount(4));
        }
    }

    @ParameterizedTest
    @ValueSource(ints = { 20, 50 })
    void theDefaultRestValueIsSentOnTheSwitchedChannels(int hz) {
        RoverOutputsSim s = new RoverOutputsSim(OutputsConfig.defaults(), hz, 3);
        s.runFor(2500);
        assertEquals(RESULT_WORKING, s.request(FRONT_DIFF, 1));
        assertEquals(RESULT_DONE, s.runUntilResult(FRONT_DIFF, 3000));
        s.runFor(200);
        assertEquals(1, s.toggleCount(3));
        int[] last = s.frames.get(s.frames.size() - 1);
        assertEquals(1000, last[3]);
        assertEquals(1000, last[4]);
        assertEquals(0, last[6], "no gear (round 4): channel 6 not ours, never sent");
        assertEquals(1100, last[5], "lights: off from the start");
        assertEquals(0, last[7], "not ours");
    }

    /**
     * Rest value 0 on the real Pixhawk (measured): the released channel keeps reading 1900 after the first press, the
     * script never re-arms and ignores every later press. Should someone configure 0 again, a request ends
     * DID_NOT_MOVE after exactly two presses, the output is never flipped twice and nothing is retried.
     */
    @ParameterizedTest
    @ValueSource(ints = { 20, 50 })
    void restValueZeroOnTheRealPixhawkEndsDidNotMoveWithoutADoubleToggle(int hz) {
        OutputsConfig c = OutputsConfig.defaults();
        c.idleUs = 0;
        RoverOutputsSim s = new RoverOutputsSim(c, hz, 11);
        assertTrue(s.releaseKeepsLast);
        s.runFor(2500);
        assertEquals(RESULT_WORKING, s.request(FRONT_DIFF, 1));
        assertEquals(RESULT_DONE, s.runUntilResult(FRONT_DIFF, 3000), "the very first press still works");
        s.runFor(500);
        assertEquals(1900, s.rcIn[3], "released, but the Pixhawk keeps the last override");
        assertEquals(RESULT_WORKING, s.request(FRONT_DIFF, 0));
        assertEquals(RESULT_DID_NOT_MOVE, s.runUntilResult(FRONT_DIFF, 6000));
        assertEquals(3, s.pressCount(FRONT_DIFF), "one press, then two for the request that failed");
        assertEquals(1, s.toggleCount(3), "never flipped back by a late or doubled press");
        assertEquals(1, s.risesAbove1800[3], "the Pixhawk only ever saw one rise");
        assertEquals(RoverOutputsSim.MAX, s.output[3]);
        assertEquals(RESULT_DONE, s.request(FRONT_DIFF, 1), "it reads what is true");
        s.runFor(10_000);
        assertEquals(3, s.pressCount(FRONT_DIFF), "nothing retried on its own");
        assertEquals(1, s.toggleCount(3));
        // the same rover with the rest value 1000: the second change works
        RoverOutputsSim ok = new RoverOutputsSim(OutputsConfig.defaults(), hz, 11);
        ok.runFor(2500);
        assertEquals(RESULT_WORKING, ok.request(FRONT_DIFF, 1));
        assertEquals(RESULT_DONE, ok.runUntilResult(FRONT_DIFF, 3000));
        ok.runFor(500);
        assertEquals(RESULT_WORKING, ok.request(FRONT_DIFF, 0));
        assertEquals(RESULT_DONE, ok.runUntilResult(FRONT_DIFF, 3000));
        assertEquals(2, ok.pressCount(FRONT_DIFF));
        assertEquals(2, ok.toggleCount(3));
    }

    @Test
    void refusals() {
        RoverOutputsSim s = booted(50);
        double fast = RoverRules.AUX_MAX_SPEED_MS + 0.01;
        assertEquals(RESULT_REFUSED_SPEED, s.so.request(FRONT_DIFF, 1, fast, true, false, true, s.t));
        assertEquals(RESULT_REFUSED_SPEED, s.so.request(FRONT_DIFF, 1, fast, false, false, true, s.t), "towed fast, disarmed");
        assertEquals(RESULT_REFUSED_SPEED, s.so.request(REAR_DIFF, 1, Double.NaN, true, false, true, s.t), "unknown speed, armed");
        assertEquals(RESULT_REFUSED_LOCKED, s.so.request(FRONT_DIFF, 1, 0, false, true, true, s.t));
        assertEquals(RESULT_NO_FC, s.so.request(FRONT_DIFF, 1, 0, false, false, false, s.t));
        assertEquals(RESULT_UNKNOWN_ITEM, s.so.request(GEAR, 1, 0, false, false, true, s.t), "no gear (round 4)");
        assertEquals(RESULT_UNKNOWN_ITEM, s.so.request(7, 1, 0, false, false, true, s.t));
        assertEquals(RESULT_UNKNOWN_ITEM, s.so.request(-1, 1, 0, false, false, true, s.t));
        assertEquals(RESULT_UNKNOWN_ITEM, s.so.request(GEAR, 2, 0, false, false, true, s.t));
        assertEquals(RESULT_REFUSED_SPEED, s.so.result(REAR_DIFF));
        s.runFor(4000);
        assertEquals(0, s.presses.size());
        for (int ch : RoverOutputsSim.TOGGLED_CH) assertEquals(0, highFrames(s, ch));

        // at the speed limit itself, or unknown while disarmed: fine
        assertEquals(RESULT_WORKING, s.so.request(FRONT_DIFF, 1, RoverRules.AUX_MAX_SPEED_MS, true, false, true, s.t));
        assertEquals(RESULT_DONE, s.runUntilResult(FRONT_DIFF, 3000));
        assertEquals(RESULT_WORKING, s.so.request(REAR_DIFF, 1, Double.NaN, false, false, true, s.t));
        assertEquals(RESULT_DONE, s.runUntilResult(REAR_DIFF, 3000));
    }

    @Test
    void refusedWhenTheOutputIsNotKnown() {
        RoverOutputsSim s = new RoverOutputsSim(50, 1);
        assertEquals(RESULT_NO_FC, s.request(FRONT_DIFF, 1), "no reading yet");
        s.runFor(2500);
        s.reportOverride[4] = 1500;
        s.runFor(600);
        assertEquals(RESULT_NO_FC, s.request(REAR_DIFF, 1), "between");
        s.reportOverride[4] = 0;
        s.reportsOn = false;
        s.runFor(2100);
        assertEquals(POS_UNKNOWN, s.so.position(FRONT_DIFF, s.t));
        assertEquals(RESULT_NO_FC, s.request(FRONT_DIFF, 1), "stale");
        s.runFor(3000);
        assertEquals(0, s.presses.size());
    }

    @Test
    void speedOrLockChangedWhileQueuedIsCheckedAgain() {
        RoverOutputsSim s = booted(50);
        assertEquals(RESULT_WORKING, s.request(FRONT_DIFF, 1));
        assertEquals(RESULT_WORKING, s.request(REAR_DIFF, 1));
        intoPress(s, FRONT_DIFF, 10);
        s.speedMs = 3; // rolling by the time the gear's turn comes
        s.runFor(4000);
        assertEquals(RESULT_DONE, s.so.result(FRONT_DIFF));
        assertEquals(RESULT_REFUSED_SPEED, s.so.result(REAR_DIFF));
        assertEquals(0, s.pressCount(REAR_DIFF));
    }

    @Test
    void lockDuringVerifyStopsTheSecondPress() {
        RoverOutputsSim s = booted(50);
        s.losePresses[3] = 1;
        assertEquals(RESULT_WORKING, s.request(FRONT_DIFF, 1));
        s.runFor(600);
        s.locked = true;
        assertEquals(RESULT_REFUSED_LOCKED, s.runUntilResult(FRONT_DIFF, 3000));
        assertEquals(1, s.pressCount(FRONT_DIFF));
    }

    @ParameterizedTest
    @CsvSource({ "20, 1000", "50, 1000", "20, 0", "50, 0" })
    void lightsArePassedThrough(int hz, int idleUs) {
        RoverOutputsSim s = booted(hz, idleUs);
        for (int[] f : s.frames) assertEquals(1100, f[5], "off from the first frame");
        assertEquals(POS_OFF, s.so.position(LIGHTS, s.t), "so the read-back knows it");
        s.locked = true;
        s.armed = true;
        s.speedMs = 5;
        int from = s.frames.size();
        assertEquals(RESULT_WORKING, s.request(LIGHTS, 1));
        assertEquals(RESULT_DONE, s.runUntilResult(LIGHTS, 2000));
        assertEquals(POS_ON, s.so.position(LIGHTS, s.t));
        for (int i = from; i < s.frames.size(); i++) assertEquals(1900, s.frames.get(i)[5]);
        assertEquals(RESULT_WORKING, s.request(LIGHTS, 0));
        assertEquals(RESULT_DONE, s.runUntilResult(LIGHTS, 2000));
        assertEquals(1100, s.frames.get(s.frames.size() - 1)[5]);
        assertEquals(RESULT_DONE, s.request(LIGHTS, 0), "already there");
        s.fcLinked = false;
        assertEquals(RESULT_NO_FC, s.request(LIGHTS, 1));
        s.runFor(1000);
        assertEquals(1100, s.frames.get(s.frames.size() - 1)[5], "a refused wish changes nothing");
        assertEquals(0, s.presses.size(), "lights are never pressed");
    }

    @ParameterizedTest
    @ValueSource(ints = { 20, 50 })
    void lightsReadOffWithinASecondOfTheFirstFrame(int hz) {
        RoverOutputsSim s = new RoverOutputsSim(hz, 21);
        assertEquals(0, s.output[5], "the Pixhawk's output 5 is 0 until RC5 is first sent");
        long first = -1;
        while (s.so.position(LIGHTS, s.t) != POS_OFF && s.t < 3000) {
            s.step();
            if (first < 0 && !s.frames.isEmpty()) first = s.frameTimes.get(0);
        }
        assertTrue(s.t - first <= 1000, "off read back " + (s.t - first) + " ms after the first frame");
        assertEquals(1100, s.output[5]);
        s.runFor(2000);
        assertEquals(RESULT_WORKING, s.request(LIGHTS, 1), "an ordinary off -> on");
        assertEquals(RESULT_DONE, s.runUntilResult(LIGHTS, 2000));
        assertTrue(s.lock.throttleAllowed(s.t), "lights never block throttle");
    }

    @Test
    void lightsAreAcceptedWhileTheReadBackIsUnknown() {
        OutputsConfig c = OutputsConfig.defaults();
        c.lightsStartOff = false; // released until asked: output 5 stays 0, the read-back unknown
        RoverOutputsSim s = new RoverOutputsSim(c, 50, 22);
        s.runFor(2500);
        for (int[] f : s.frames) assertEquals(0, f[5]);
        assertEquals(0, s.output[5]);
        assertEquals(POS_UNKNOWN, s.so.position(LIGHTS, s.t));
        assertEquals(RESULT_WORKING, s.request(LIGHTS, 1), "unknown never blocks lights");
        assertEquals(RESULT_DONE, s.runUntilResult(LIGHTS, 2000));
        assertEquals(POS_ON, s.so.position(LIGHTS, s.t));
        // no read-back at all (before any SERVO_OUTPUT_RAW): accepted, sent, DID_NOT_MOVE after the lights check time
        SwitchedOutputs so = new SwitchedOutputs(OutputsConfig.defaults(), null);
        assertEquals(RESULT_WORKING, so.request(LIGHTS, 1, Double.NaN, true, true, true, 0));
        assertEquals(1900, so.channelUs(5, 20));
        so.tick(1499);
        assertEquals(RESULT_WORKING, so.result(LIGHTS));
        so.tick(1500);
        assertEquals(RESULT_DID_NOT_MOVE, so.result(LIGHTS));
        assertEquals(1900, so.channelUs(5, 1520), "the value stays sent");
        assertEquals(RESULT_NO_FC, so.request(LIGHTS, 0, 0, false, false, false, 1600), "only a link down refuses lights");
    }

    @Test
    void lightsHoldTheirLastValueWhenFramesStop() {
        RoverOutputsSim s = booted(50);
        assertEquals(RESULT_WORKING, s.request(LIGHTS, 1));
        assertEquals(RESULT_DONE, s.runUntilResult(LIGHTS, 2000));
        s.framesOn = false;
        s.runFor(5000);
        assertEquals(1900, s.output[5], "the pass-through keeps its last value");
    }

    @Test
    void lightsThatDoNotFollowEndDidNotMoveButKeepTheValue() {
        RoverOutputsSim s = booted(50);
        s.reportOverride[5] = 1500;
        assertEquals(RESULT_WORKING, s.request(LIGHTS, 1));
        assertEquals(RESULT_DID_NOT_MOVE, s.runUntilResult(LIGHTS, 3000));
        s.runFor(100);
        assertEquals(1900, s.frames.get(s.frames.size() - 1)[5]);
    }

    @Test
    void channelsItDoesNotOwnAreReleased() {
        for (int idle : new int[] { 1000, 0 }) {
            OutputsConfig c = OutputsConfig.defaults();
            c.idleUs = idle;
            SwitchedOutputs so = new SwitchedOutputs(c, null);
            for (int ch : new int[] { 1, 2, 6, 7, 8, 12 }) { // 6: no gear (round 4)
                assertFalse(so.owns(ch));
                assertEquals(0, so.channelUs(ch, 100), "not ours: released");
            }
            for (int ch : new int[] { 3, 4 }) {
                assertTrue(so.owns(ch));
                assertEquals(idle, so.channelUs(ch, 100), "diffs at rest");
            }
            assertTrue(so.owns(5));
            assertEquals(1100, so.channelUs(5, 100), "lights: off from the first frame");
        }
        assertEquals(1000, OutputsConfig.defaults().idleUs, "the real rover rests at 1000");
        OutputsConfig c = OutputsConfig.defaults();
        c.lightsStartOff = false;
        assertEquals(0, new SwitchedOutputs(c, null).channelUs(5, 100), "lights: released until asked");
    }

    @Test
    void positionsFromTheReadBack() {
        SwitchedOutputs so = new SwitchedOutputs(OutputsConfig.defaults(), null);
        assertEquals(POS_UNKNOWN, so.position(FRONT_DIFF, 0));
        so.onServoOutput(new int[] { 1500, 1500, 1125, 1875, 1300, 0 }, 1000);
        assertEquals(POS_OFF, so.position(FRONT_DIFF, 1000));
        assertEquals(POS_ON, so.position(REAR_DIFF, 1000));
        assertEquals(POS_BETWEEN, so.position(LIGHTS, 1000));
        assertEquals(POS_UNKNOWN, so.position(GEAR, 1000));
        so.onServoOutput(new int[] { 1500, 1500, 1126, 1874, 1100 }, 1100);
        assertEquals(POS_BETWEEN, so.position(FRONT_DIFF, 1100));
        assertEquals(POS_BETWEEN, so.position(REAR_DIFF, 1100));
        assertEquals(POS_OFF, so.position(LIGHTS, 1100));
        assertEquals(POS_UNKNOWN, so.position(GEAR, 1100), "a short message");
        assertEquals(POS_OFF, so.position(LIGHTS, 3100));
        assertEquals(POS_UNKNOWN, so.position(LIGHTS, 3101), "older than 2 s");
        assertEquals(POS_UNKNOWN, so.position(9, 1100));
    }

    @Test
    void configIsChecked() {
        OutputsConfig c = OutputsConfig.defaults();
        c.outputs[REAR_DIFF].rcChannel = 3;
        assertThrows(IllegalArgumentException.class, () -> new SwitchedOutputs(c, null));
        OutputsConfig d = OutputsConfig.defaults();
        d.pressMs = 60;
        assertThrows(IllegalArgumentException.class, d::validate);
        OutputsConfig e = OutputsConfig.defaults();
        e.outputs[LIGHTS].onUs = 1140;
        assertThrows(IllegalArgumentException.class, e::validate);
        OutputsConfig f = OutputsConfig.defaults();
        f.pressUs = 1800;
        assertThrows(IllegalArgumentException.class, f::validate);
        OutputsConfig g = OutputsConfig.defaults();
        g.outputs[REAR_DIFF].rcChannel = 9; // a 0 there means "ignore", not "release"
        assertThrows(IllegalArgumentException.class, g::validate);
        OutputsConfig h = OutputsConfig.defaults();
        h.idleUs = 1700;
        assertThrows(IllegalArgumentException.class, h::validate);
        // the outputs keep their own copy
        OutputsConfig k = OutputsConfig.defaults();
        SwitchedOutputs so = new SwitchedOutputs(k, null);
        k.pressMs = 5;
        assertEquals(200, so.config().pressMs);
    }

    @Test
    void otherEndsAndChannelsFromTheConfig() {
        OutputsConfig c = OutputsConfig.defaults();
        c.outputs[LIGHTS].offUs = 1000;
        c.outputs[LIGHTS].onUs = 1700;
        SwitchedOutputs so = new SwitchedOutputs(c, null);
        so.onServoOutput(new int[] { 0, 0, 1100, 1100, 1000, 1100 }, 0);
        assertEquals(RESULT_WORKING, so.request(LIGHTS, 1, 0, false, false, true, 0));
        assertEquals(1700, so.channelUs(5, 20));
        so.onServoOutput(new int[] { 0, 0, 1100, 1100, 1700, 1100 }, 100);
        assertEquals(RESULT_DONE, so.result(LIGHTS));
        assertEquals(POS_ON, so.position(LIGHTS, 100));
    }
}
