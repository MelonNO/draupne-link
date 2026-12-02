package de.droiddrone.pc.rover;

import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The speed limits and the link-loss settings: shown as the rover reports them, changed by ROVER_SET; driving back off
 * until the pilot switches it on with a second press; the link-loss words.
 */
class DriveSettingsTest {
    final DriveModeTest.ModePort port = new DriveModeTest.ModePort();
    long now = 30_000;
    int seq = 100;
    final DriveInput drive = new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now, () -> ++seq);
    final DriveSettings settings = new DriveSettings(drive);

    static RoverWire.State withDriving(RoverDriveWire.State d, boolean armed) {
        RoverWire.State s = new RoverWire.State();
        s.flags = RoverWire.FLAG_FC_LINK | (armed ? RoverWire.FLAG_ARMED : 0);
        s.throttleLimitPct = 40;
        for (int i = 0; i < RoverWire.AUX_COUNT; i++) s.aux[i] = RoverWire.POS_OFF;
        if (d != null) s.extras.put(RoverDriveWire.EXTRA_ID, d.encode());
        return s;
    }

    @BeforeEach
    void state() {
        drive.onRoverState(withDriving(new RoverDriveWire.State(), true)); // armed: no start limit asked
        port.sets.clear();
    }

    RoverWire.Set last() {
        return port.sets.get(port.sets.size() - 1);
    }

    /** The rover takes the request in flight and reports this entry. */
    void answer(RoverDriveWire.State d) {
        RoverWire.State s = withDriving(d, true);
        s.lastSetSeq = last().seq;
        s.lastSetResult = RoverWire.RESULT_DONE;
        now += 50;
        drive.onRoverState(s);
    }

    @Test
    void limitsGoAsSetsInKmhTimesTenWithTheLinksNumbers() {
        assertTrue(settings.setHandKmh(12));
        assertEquals(RoverDriveWire.SET_SPEED_LIMIT_HAND, last().item);
        assertEquals(120, last().value);
        assertEquals(seq, last().seq, "the number drawn from the one source");
        RoverDriveWire.State d = new RoverDriveWire.State();
        d.handLimitX10 = 120;
        answer(d);
        assertEquals(120, settings.reported().handLimitX10);
        assertTrue(settings.setAutoKmh(99));
        assertEquals(RoverDriveWire.SET_SPEED_LIMIT_AUTO, last().item);
        assertEquals(RoverDriveWire.AUTO_LIMIT_MAX_X10, last().value, "clamped to what the rover takes");
        assertFalse(settings.pending(RoverDriveWire.SET_SPEED_LIMIT_HAND));
        assertTrue(settings.pending(RoverDriveWire.SET_SPEED_LIMIT_AUTO));
        answer(d);
        assertTrue(settings.setHandKmh(0));
        assertEquals(RoverDriveWire.SET_SPEED_LIMIT_HAND, last().item);
        assertEquals(DriveSettings.MIN_KMH * 10, last().value, "never 0 (no limit) from the screen");
    }

    @Test
    void driveBackIsOffUntilSwitchedOnWithASecondPress() {
        assertFalse(DriveSettings.driveBackOn(settings.reported()), "the rover's default: hold only");
        assertFalse(settings.pressDriveBack(), "the first press only asks to confirm");
        assertTrue(port.sets.isEmpty(), "nothing asked of the rover");
        assertTrue(settings.confirming());
        now += DriveSettings.CONFIRM_MS + 1;
        drive.onRoverState(withDriving(new RoverDriveWire.State(), true)); // the rover's states go on
        assertFalse(settings.confirming());
        assertFalse(settings.pressDriveBack(), "too late: a first press again");
        assertTrue(port.sets.isEmpty());
        now += 500;
        assertTrue(settings.pressDriveBack());
        assertEquals(RoverDriveWire.SET_LINKLOSS_WAIT, last().item);
        assertEquals(RoverDriveWire.OFFERED_WAIT_S, last().value);
        RoverDriveWire.State d = new RoverDriveWire.State();
        d.waitS = 30;
        answer(d);
        assertTrue(DriveSettings.driveBackOn(settings.reported()));
        assertTrue(settings.stepWait(1));
        assertEquals(45, last().value);
        d.waitS = 45;
        answer(d);
        assertTrue(settings.stepWait(-1));
        assertEquals(30, last().value);
        answer(d);
        assertTrue(settings.pressDriveBack(), "on: one press switches it off");
        assertEquals(RoverDriveWire.WAIT_NEVER, last().value);
    }

    @Test
    void theWaitStepsOnlyWhileOn() {
        assertFalse(settings.stepWait(1));
        assertTrue(port.sets.isEmpty());
        assertEquals(5, DriveSettings.step(5, -1));
        assertEquals(10, DriveSettings.step(5, 1));
        assertEquals(30, DriveSettings.step(40, -1), "between steps: the nearest that way");
        assertEquals(45, DriveSettings.step(40, 1));
        assertEquals(3600, DriveSettings.step(3600, 1));
    }

    @Test
    void aRoverWithoutTheDrivingPartAsksNothing() {
        drive.onRoverState(withDriving(null, true));
        assertNull(settings.reported());
        assertFalse(settings.setHandKmh(10));
        assertFalse(settings.pressDriveBack());
        assertFalse(settings.pressDriveBack());
        assertTrue(port.sets.isEmpty());
        assertEquals("Drive back: not on this rover", drive.note(now));
    }

    @Test
    void aRefusedSettingIsShownInWords() {
        settings.setAutoKmh(5);
        RoverWire.State s = withDriving(new RoverDriveWire.State(), true);
        s.lastSetSeq = last().seq;
        s.lastSetResult = RoverWire.RESULT_BAD_VALUE;
        drive.onRoverState(s);
        assertEquals("Self limit: Out of range", drive.refusal(now));
    }

    @Test
    void words() {
        assertEquals("10 km/h", DriveSettings.kmh(100));
        assertEquals("6.5 km/h", DriveSettings.kmh(65));
        assertEquals("NONE", DriveSettings.kmh(0));
        assertEquals("OFF", DriveSettings.waitWords(RoverDriveWire.WAIT_NEVER));
        assertEquals("30 s", DriveSettings.waitWords(30));
        assertEquals("2 min", DriveSettings.waitWords(120));
        assertEquals("90 s", DriveSettings.waitWords(90));
    }

    @Test
    void theLinkLossInLargeWordsAsTheRoverReportsIt() {
        RoverDriveWire.State d = new RoverDriveWire.State();
        assertNull(DriveSettings.linkLoss(d));
        assertNull(DriveSettings.linkLoss(null));
        d.phase = RoverDriveWire.PHASE_WAITING;
        d.waitS = 30;
        d.leftS = 23;
        assertEquals(new DriveSettings.Banner("LINK LOST - DRIVING BACK IN 23 s", DriveSettings.Level.ALARM), DriveSettings.linkLoss(d));
        d.phase = RoverDriveWire.PHASE_DRIVING_BACK;
        assertEquals("LINK LOST - DRIVING BACK", DriveSettings.linkLoss(d).text());
        d.phase = RoverDriveWire.PHASE_HOLDING;
        assertEquals(new DriveSettings.Banner("LINK LOST - HOLDING", DriveSettings.Level.WARN), DriveSettings.linkLoss(d));
        d.phase = RoverDriveWire.PHASE_CONTINUING;
        assertEquals("LINK LOST - ROUTE GOES ON", DriveSettings.linkLoss(d).text());
        d.phase = RoverDriveWire.PHASE_BACK;
        assertEquals("DROVE BACK - HOLDING", DriveSettings.linkLoss(d).text());
    }

    @Test
    void noWordFromTheRoverWhatItWasSetToDo() {
        RoverDriveWire.State d = new RoverDriveWire.State();
        RoverWire.State armed = withDriving(d, true);
        long at = 100_000;
        assertNull(DriveSettings.noLink(armed, at, at + 1000), "still fresh");
        assertNull(DriveSettings.noLink(withDriving(d, false), at, at + 10_000), "disarmed: nothing to say");
        assertEquals(new DriveSettings.Banner("NO LINK - ROVER HOLDS", DriveSettings.Level.WARN), DriveSettings.noLink(armed, at, at + 3000));
        d.waitS = 30;
        armed = withDriving(d, true);
        // its count starts about LINK_LOST_MS after the last state: 30 s from then
        assertEquals("NO LINK - DRIVES BACK IN ~28 s", DriveSettings.noLink(armed, at, at + 3000).text());
        assertEquals(DriveSettings.Level.ALARM, DriveSettings.noLink(armed, at, at + 3000).level());
        assertEquals("NO LINK - MAY BE DRIVING BACK", DriveSettings.noLink(armed, at, at + 31_000 + RoverRules.LINK_LOST_MS).text());
        d.phase = RoverDriveWire.PHASE_WAITING;
        d.leftS = 10; // the rover's own count at its last word
        assertEquals("NO LINK - DRIVES BACK IN ~7 s", DriveSettings.noLink(withDriving(d, true), at, at + 3000).text());
        d.phase = RoverDriveWire.PHASE_DRIVING_BACK;
        assertEquals("NO LINK - DRIVING BACK", DriveSettings.noLink(withDriving(d, true), at, at + 3000).text());
    }
}
