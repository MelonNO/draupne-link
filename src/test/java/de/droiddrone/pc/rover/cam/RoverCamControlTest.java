package de.droiddrone.pc.rover.cam;

import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.RoverLinkPort;
import de.droiddrone.pc.rover.RoverSets;
import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/** The rover camera's buttons on the PC (round 2): what goes to the rover, and the words from what it reports. */
class RoverCamControlTest {
    static final class Port implements RoverLinkPort {
        final List<RoverWire.Aim> aims = new ArrayList<>();
        final List<RoverWire.Set> sets = new ArrayList<>();
        boolean ground = true;

        @Override
        public boolean send(byte packetId, byte[] payload) {
            if (packetId == RoverWire.ROVER_AIM) aims.add(RoverWire.Aim.decode(payload, 0, payload.length));
            else if (packetId == RoverWire.ROVER_SET) sets.add(RoverWire.Set.decode(payload, 0, payload.length));
            return true;
        }

        @Override
        public boolean stop() {
            return true;
        }

        @Override
        public boolean go() {
            return true;
        }

        @Override
        public int mode() {
            return -1;
        }

        @Override
        public boolean isGroundVehicle() {
            return ground;
        }
    }

    private final Port port = new Port();
    private final AtomicLong now = new AtomicLong(1000);
    private final RoverSets sets = new RoverSets(p -> port.send(RoverWire.ROVER_SET, p), 100);
    private final RoverCamControl c = new RoverCamControl(port, sets, now::get);

    private static RoverCamWire.State cam(int flags, int recordS) {
        RoverCamWire.State s = new RoverCamWire.State();
        s.flags = flags;
        s.recordS = recordS;
        return s;
    }

    @Test
    void lookBackIsOneAimWithItsBit() {
        assertTrue(c.lookBack());
        assertEquals(1, port.aims.size());
        RoverWire.Aim a = port.aims.get(0);
        assertTrue(a.lookBack);
        assertFalse(a.lookForward);
        assertEquals(0, a.yawRate);
        assertEquals(0, a.pitchRate);
        assertEquals(0, a.zoomRate, "no zoom change with it");
        port.ground = false;
        assertFalse(c.lookBack(), "a drone: nothing");
        assertEquals(1, port.aims.size());
    }

    @Test
    void photoRecordAndTheSwitchesAreSets() {
        c.photo();
        assertEquals(RoverCamWire.SET_PHOTO, port.sets.get(0).item);
        RoverWire.State answer = new RoverWire.State();
        answer.lastSetSeq = port.sets.get(0).seq;
        answer.lastSetResult = RoverWire.RESULT_DONE;
        sets.onState(answer, now.get());
        c.record(true);
        RoverWire.Set r = port.sets.get(port.sets.size() - 1);
        assertEquals(RoverCamWire.SET_RECORD, r.item);
        assertEquals(1, r.value);
        assertTrue(c.pending(RoverCamWire.SET_RECORD));
        answer.lastSetSeq = r.seq;
        sets.onState(answer, now.get());
        c.backWhenReversing(false);
        RoverWire.Set b = port.sets.get(port.sets.size() - 1);
        assertEquals(RoverCamWire.SET_BACK_WHEN_REVERSING, b.item);
        assertEquals(0, b.value);
        answer.lastSetSeq = b.seq;
        sets.onState(answer, now.get());
        c.recordWhenArmed(true);
        assertEquals(RoverCamWire.SET_RECORD_WHEN_ARMED, port.sets.get(port.sets.size() - 1).item);
    }

    @Test
    void recordingWordsAreTheCamerasOwn() {
        assertEquals("REC ?", RoverCamControl.recordingWords(null));
        assertEquals("REC ?", RoverCamControl.recordingWords(cam(RoverCamWire.FLAG_RECORDING, 5)), "not reported: not known");
        assertEquals("NOT RECORDING", RoverCamControl.recordingWords(cam(RoverCamWire.FLAG_REPORTED, RoverCamWire.UNKNOWN)));
        assertEquals("REC 01:23", RoverCamControl.recordingWords(cam(RoverCamWire.FLAG_REPORTED | RoverCamWire.FLAG_RECORDING, 83)));
        assertTrue(RoverCamControl.recording(cam(RoverCamWire.FLAG_REPORTED | RoverCamWire.FLAG_RECORDING, 83)));
        RoverCamWire.State dead = cam(RoverCamWire.FLAG_REPORTED | RoverCamWire.FLAG_RECORDING | RoverCamWire.FLAG_GIMBAL_FROZEN, 83);
        assertEquals("REC ?", RoverCamControl.recordingWords(dead), "a dead camera's old word is no word");
        assertFalse(RoverCamControl.recording(dead));
        RoverCamWire.State noCard = cam(RoverCamWire.FLAG_REPORTED, RoverCamWire.UNKNOWN);
        noCard.flags2 = RoverCamWire.FLAG2_NO_CARD;
        assertEquals("NO CARD", RoverCamControl.recordingWords(noCard));
    }

    @Test
    void anAnswerIsSaidOnlyAfterThisPcAskedAndForAWhile() {
        RoverCamWire.State s = cam(RoverCamWire.FLAG_REPORTED, RoverCamWire.UNKNOWN);
        c.onState(s, now.get());
        RoverCamWire.State other = cam(RoverCamWire.FLAG_REPORTED, RoverCamWire.UNKNOWN);
        other.photoAnswers = 1;
        other.photoResult = 0;
        c.onState(other, now.get());
        assertNull(c.answer(now.get()), "another PC's photo is not this pilot's");
        c.photo();
        RoverCamWire.State mine = cam(RoverCamWire.FLAG_REPORTED, RoverCamWire.UNKNOWN);
        mine.photoAnswers = 2;
        mine.photoResult = 4;
        c.onState(mine, now.get());
        assertEquals("PHOTO FAILED", c.answer(now.get()));
        assertTrue(RoverCamControl.bad("PHOTO FAILED"));
        assertFalse(RoverCamControl.bad(RoverCamControl.PHOTO_TAKEN));
        assertNull(c.answer(now.get() + RoverCamControl.ANSWER_SHOWN_MS + 1));
        assertEquals("PHOTO NOT SENT (LOCKED OR NO PIXHAWK)", RoverCamControl.photoWords(RoverCamWire.RESULT_NOT_SENT));
        assertEquals("REC FAILED", RoverCamControl.recordAnswerWords(4));
    }

    /** Round 4: the calls G's pad table makes - LOOK FORWARD (D-pad UP) and REC by hand (the right-stick click). */
    @Test
    void lookForwardAndRecordByHandForThePadsTable() {
        assertTrue(c.lookForward());
        RoverWire.Aim a = port.aims.get(port.aims.size() - 1);
        assertTrue(a.lookForward);
        assertFalse(a.lookBack);
        c.toggleRecord(cam(RoverCamWire.FLAG_REPORTED, RoverCamWire.UNKNOWN));
        RoverWire.Set start = port.sets.get(port.sets.size() - 1);
        assertEquals(RoverCamWire.SET_RECORD, start.item);
        assertEquals(1, start.value, "not recording: start");
        RoverWire.State answer = new RoverWire.State();
        answer.lastSetSeq = start.seq;
        answer.lastSetResult = RoverWire.RESULT_DONE;
        sets.onState(answer, now.get());
        c.onState(cam(RoverCamWire.FLAG_REPORTED | RoverCamWire.FLAG_RECORDING, 4), now.get());
        c.toggleRecord(null); // the camera's last word: it records
        RoverWire.Set stop = port.sets.get(port.sets.size() - 1);
        assertEquals(0, stop.value, "recording: stop");
        port.ground = false;
        assertFalse(c.lookForward(), "a drone: nothing");
    }

    @Test
    void thePadsPhotoAndLookBackOnThePress() {
        RoverCamPad pad = new RoverCamPad();
        PadState rest = PadState.rest();
        assertEquals(new RoverCamPad.Presses(false, false), pad.next(rest));
        PadState up = rest.press(PadState.DPAD_RIGHT, true);
        assertEquals(new RoverCamPad.Presses(true, false), pad.next(up));
        assertEquals(new RoverCamPad.Presses(false, false), pad.next(up), "held: once");
        pad.next(rest);
        pad.apply(rest.press(PadState.DPAD_DOWN, true), c);
        assertEquals(1, port.aims.size());
        assertTrue(port.aims.get(0).lookBack);
        pad.apply(rest.press(PadState.DPAD_RIGHT, true), c);
        assertEquals(RoverCamWire.SET_PHOTO, port.sets.get(port.sets.size() - 1).item);
        pad.apply(rest, null); // no rover: nothing
    }
}
