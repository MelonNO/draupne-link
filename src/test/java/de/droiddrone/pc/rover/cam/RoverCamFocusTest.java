package de.droiddrone.pc.rover.cam;

import de.droiddrone.pc.rover.RoverSets;
import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 5, the pilot: "the right joystick press to be autofocus, in the center of the screen" - the PC's side: one
 * ROVER_SET FOCUS per press, a short FOCUS on the picture, and a refusal in words.
 */
class RoverCamFocusTest {
    private final RoverCamControlTest.Port port = new RoverCamControlTest.Port();
    private final AtomicLong now = new AtomicLong(1000);
    private final RoverSets sets = new RoverSets(p -> port.send(RoverWire.ROVER_SET, p), 100);
    private final RoverCamControl c = new RoverCamControl(port, sets, now::get);

    private static RoverCamWire.State focusAnswer(int result, int answers) {
        RoverCamWire.State s = new RoverCamWire.State();
        s.flags = RoverCamWire.FLAG_REPORTED;
        s.focusResult = result;
        s.focusAnswers = answers;
        return s;
    }

    @Test
    void aPressIsOneFocusSetAndAShortFocusWord() {
        c.onState(focusAnswer(RoverCamWire.RESULT_NONE, 0), now.get());
        assertFalse(c.focusing(now.get()));
        c.focus();
        assertEquals(1, port.sets.size());
        assertEquals(RoverCamWire.SET_FOCUS, port.sets.get(0).item);
        assertTrue(c.focusing(now.get()), "FOCUS on the picture at once");
        c.onState(focusAnswer(0, 1), now.addAndGet(200));
        assertNull(c.answer(now.get()), "accepted: nothing more to say");
        assertTrue(c.focusing(now.get()));
        now.addAndGet(RoverCamControl.FOCUS_SHOWN_MS);
        assertFalse(c.focusing(now.get()), "a short word");
    }

    @Test
    void aRefusedOrUnsentFocusIsSaidAndTheWordGoes() {
        c.onState(focusAnswer(RoverCamWire.RESULT_NONE, 0), now.get());
        c.focus();
        c.onState(focusAnswer(RoverCamWire.RESULT_NOT_SENT, 1), now.addAndGet(100));
        assertEquals("FOCUS NOT SENT", c.answer(now.get()));
        assertTrue(RoverCamControl.bad(c.answer(now.get())));
        assertFalse(c.focusing(now.get()), "no FOCUS beside its refusal");
        assertEquals("FOCUS: NOT SUPPORTED", RoverCamControl.focusAnswerWords(3));
        assertEquals("FOCUS FAILED", RoverCamControl.focusAnswerWords(4));
        assertEquals("FOCUS: NO ANSWER", RoverCamControl.focusAnswerWords(RoverCamWire.RESULT_NO_ANSWER));
    }

    @Test
    void anotherPcsFocusIsNotThisPilots() {
        c.onState(focusAnswer(RoverCamWire.RESULT_NONE, 0), now.get());
        c.onState(focusAnswer(4, 1), now.addAndGet(100));
        assertNull(c.answer(now.get()));
    }
}
