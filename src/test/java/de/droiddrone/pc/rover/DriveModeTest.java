package de.droiddrone.pc.rover;

import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static de.droiddrone.pc.rover.PadState.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * MANUAL / SPEED (SPEED = ArduRover's ACRO) from the pad's D-pad up and the screen: asked only while it drives in one of
 * them with the sticks at rest; the screen's word is the mode the rover reports; every refusal in plain words.
 */
class DriveModeTest {
    /** A link that keeps the stick modes asked and answers as told. */
    static final class ModePort implements RoverLinkPort {
        final List<Integer> asked = new ArrayList<>();
        final List<RoverWire.Set> sets = new ArrayList<>();
        int mode = RoverRules.MODE_MANUAL, stops, gos;
        boolean link = true;
        ModeAnswer answer;
        final List<String> events = new ArrayList<>();

        @Override
        public boolean send(byte packetId, byte[] payload) {
            if (packetId == RoverWire.ROVER_SET) sets.add(RoverWire.Set.decode(payload, 0, payload.length));
            return link;
        }

        @Override
        public boolean stop() {
            stops++;
            return link;
        }

        @Override
        public boolean go() {
            gos++;
            return link;
        }

        @Override
        public boolean stickMode(int m) {
            asked.add(m);
            return link;
        }

        @Override
        public ModeAnswer modeAnswer() {
            return answer;
        }

        @Override
        public int mode() {
            return mode;
        }

        @Override
        public boolean isGroundVehicle() {
            return true;
        }

        @Override
        public void event(String line) {
            events.add(line);
        }
    }

    final ModePort port = new ModePort();
    long now = 20_000;
    final DriveInput drive = new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now, 900);
    final PadMapper mapper = new PadMapper();

    @BeforeEach
    void rested() {
        drive.tick(mapper.next(PadState.rest(), now)); // the pad's triggers trusted
        drive.onRoverState(state(true, false, true));
    }

    /** Armed or not, locked or not, with or without the Pi's driving entry (a Pi that knows SPEED). */
    static RoverWire.State state(boolean armed, boolean locked, boolean drivingPart) {
        RoverWire.State s = new RoverWire.State();
        s.flags = (armed ? RoverWire.FLAG_ARMED : 0) | (locked ? RoverWire.FLAG_LOCKED : 0) | RoverWire.FLAG_FC_LINK;
        s.throttleLimitPct = 40;
        for (int i = 0; i < RoverWire.AUX_COUNT; i++) s.aux[i] = RoverWire.POS_OFF;
        if (drivingPart) s.extras.put(RoverDriveWire.EXTRA_ID, drivingEntry(RoverDriveWire.FLAG_POSITION_OK).encode());
        return s;
    }

    static RoverDriveWire.State drivingEntry(int flags) {
        RoverDriveWire.State d = new RoverDriveWire.State();
        d.flags = flags;
        return d;
    }

    void tick(PadState p) {
        drive.tick(mapper.next(p, now));
    }

    /** The left-stick click (round 4: MANUAL / SPEED) pressed and let go, one poll each. */
    void dpad() {
        tick(PadState.rest().press(LEFT_THUMB, true));
        now += 4;
        tick(PadState.rest());
    }

    @Test
    void dpadUpAsksSpeedWhileDrivingInManualWithTheSticksAtRest() {
        dpad();
        assertEquals(List.of(RoverRules.MODE_ACRO), port.asked);
        assertEquals(RoverRules.MODE_ACRO, drive.modeAsked());
        assertEquals("SPEED ...", drive.note(now));
        port.mode = RoverRules.MODE_ACRO; // the rover reports it
        now += 100;
        tick(PadState.rest());
        assertEquals(-1, drive.modeAsked());
        assertEquals("SPEED", drive.note(now));
        assertNull(drive.modeRefusal(now));
        dpad();
        assertEquals(List.of(RoverRules.MODE_ACRO, RoverRules.MODE_MANUAL), port.asked, "and back: the other of what it reports");
    }

    @Test
    void heldDownItAsksOnce() {
        for (int i = 0; i < 100; i++) {
            tick(PadState.rest().press(LEFT_THUMB, true));
            now += 4;
        }
        assertEquals(1, port.asked.size());
    }

    @Test
    void neverWithATriggerOrTheSteeringOff() {
        tick(PadState.rest().with(RIGHT_TRIGGER, 0.2f));
        tick(PadState.rest().with(RIGHT_TRIGGER, 0.2f).press(LEFT_THUMB, true));
        assertTrue(port.asked.isEmpty());
        assertEquals("SPEED: release the trigger", drive.modeRefusal(now));
        now += 4;
        tick(PadState.rest().with(LEFT_X, 0.5f));
        tick(PadState.rest().with(LEFT_X, 0.5f).press(LEFT_THUMB, true));
        assertTrue(port.asked.isEmpty());
        now += 4;
        tick(PadState.rest().with(LEFT_X, 0.08f)); // inside the steering's dead zone: at rest
        tick(PadState.rest().with(LEFT_X, 0.08f).press(LEFT_THUMB, true));
        assertEquals(List.of(RoverRules.MODE_ACRO), port.asked);
    }

    @Test
    void onlyWhileItDrivesInManualOrSpeedOrStandsInHold() {
        port.mode = RoverRules.MODE_GUIDED;
        assertFalse(drive.askDriveMode(RoverRules.MODE_ACRO, "Screen"));
        assertEquals("SPEED: self-driving (View cancels it)", drive.modeRefusal(now), "round 4: no GO first - a cancel");
        assertFalse(drive.driveModeOffered());
        port.mode = RoverRules.MODE_HOLD;
        assertTrue(drive.driveModeOffered(), "round 4: from HOLD it is simply asked (no GO)");
        port.mode = RoverRules.MODE_MANUAL;
        assertTrue(drive.driveModeOffered());
        drive.onRoverState(state(false, false, true));
        assertFalse(drive.askDriveMode(RoverRules.MODE_ACRO, "Screen"));
        assertEquals("SPEED: not armed", drive.modeRefusal(now));
        assertFalse(drive.driveModeOffered());
        drive.onRoverState(state(true, true, true));
        assertFalse(drive.askDriveMode(RoverRules.MODE_ACRO, "Screen"));
        assertEquals("SPEED: locked", drive.modeRefusal(now));
        port.mode = -1;
        drive.onRoverState(state(true, false, true));
        assertFalse(drive.askDriveMode(RoverRules.MODE_ACRO, "Screen"));
        assertEquals("SPEED: mode unknown", drive.modeRefusal(now));
        assertTrue(port.asked.isEmpty());
        now += DriveInput.STATE_FRESH_MS + 1;
        port.mode = RoverRules.MODE_MANUAL;
        assertFalse(drive.askDriveMode(RoverRules.MODE_ACRO, "Screen"));
        assertEquals("SPEED: no rover state", drive.modeRefusal(now));
        assertFalse(drive.askDriveMode(RoverRules.MODE_HOLD, "Screen"), "only the two stick modes");
        assertTrue(port.asked.isEmpty());
    }

    @Test
    void alreadyInItAsksNothing() {
        assertFalse(drive.askDriveMode(RoverRules.MODE_MANUAL, "Screen"));
        assertTrue(port.asked.isEmpty());
        assertNull(drive.modeRefusal(now));
        assertEquals("MANUAL", drive.note(now));
    }

    @Test
    void thePisRefusalInPlainWords() {
        assertTrue(drive.askDriveMode(RoverRules.MODE_ACRO, "Screen"));
        now += 150;
        port.answer = new RoverLinkPort.ModeAnswer(DriveInput.MAV_DENIED, now);
        drive.service();
        assertEquals("SPEED refused: sticks not at rest", drive.modeRefusal(now));
        assertEquals(-1, drive.modeAsked());
        assertTrue(port.events.stream().anyMatch(e -> e.contains("refused SPEED")), port.events.toString());
    }

    @Test
    void thePixhawksRefusalIsGps() {
        assertTrue(drive.askDriveMode(RoverRules.MODE_ACRO, "Pad"));
        now += 150;
        port.answer = new RoverLinkPort.ModeAnswer(DriveInput.MAV_FAILED, now);
        drive.service();
        assertEquals("SPEED refused: needs GPS", drive.modeRefusal(now));
    }

    @Test
    void speedNeedsTheRoversPositionManualDoesNot() {
        RoverWire.State s = state(true, false, false);
        s.extras.put(RoverDriveWire.EXTRA_ID, drivingEntry(0).encode()); // no FLAG_POSITION_OK
        drive.onRoverState(s);
        assertFalse(drive.askDriveMode(RoverRules.MODE_ACRO, "Screen"));
        assertEquals("SPEED: needs GPS", drive.modeRefusal(now));
        assertTrue(port.asked.isEmpty());
        port.mode = RoverRules.MODE_ACRO;
        assertTrue(drive.askDriveMode(RoverRules.MODE_MANUAL, "Screen"), "back to MANUAL needs no GPS");
        // the Pi's own refusal for the same reason (its position went in between)
        port.mode = RoverRules.MODE_MANUAL;
        drive.onRoverState(state(true, false, true));
        assertTrue(drive.askDriveMode(RoverRules.MODE_ACRO, "Screen"));
        drive.onRoverState(s);
        now += 100;
        port.answer = new RoverLinkPort.ModeAnswer(DriveInput.MAV_DENIED, now);
        drive.service();
        assertEquals("SPEED refused: needs GPS", drive.modeRefusal(now));
    }

    @Test
    void aPiWithoutTheDrivingPartKnowsNoSpeed() {
        drive.onRoverState(state(true, false, false));
        assertTrue(drive.askDriveMode(RoverRules.MODE_ACRO, "Screen"), "asked all the same: the rover decides");
        now += 150;
        port.answer = new RoverLinkPort.ModeAnswer(DriveInput.MAV_DENIED, now);
        drive.service();
        assertEquals("SPEED refused: not on this rover (update it)", drive.modeRefusal(now));
    }

    @Test
    void anAnswerFromBeforeTheAskIsNotItsAnswer() {
        port.answer = new RoverLinkPort.ModeAnswer(DriveInput.MAV_DENIED, now - 1);
        assertTrue(drive.askDriveMode(RoverRules.MODE_ACRO, "Screen"));
        now += 100;
        drive.service();
        assertEquals(RoverRules.MODE_ACRO, drive.modeAsked(), "still waiting");
        assertNull(drive.modeRefusal(now));
        port.answer = new RoverLinkPort.ModeAnswer(DriveInput.MAV_ACCEPTED, now);
        drive.service();
        assertEquals(RoverRules.MODE_ACRO, drive.modeAsked(), "accepted: waiting for the rover to report it");
    }

    @Test
    void noAnswerInTwoSeconds() {
        assertTrue(drive.askDriveMode(RoverRules.MODE_ACRO, "Screen"));
        now += DriveInput.MODE_ANSWER_MS - 1;
        drive.service();
        assertNull(drive.modeRefusal(now));
        now += 1;
        drive.service();
        assertEquals("SPEED: no answer", drive.modeRefusal(now));
        now += DriveInput.NOTE_MS + 1;
        assertNull(drive.modeRefusal(now), "for a few seconds only");
    }

    @Test
    void aStopEndsTheWait() {
        assertTrue(drive.askDriveMode(RoverRules.MODE_ACRO, "Screen"));
        drive.stop("Screen");
        assertEquals(-1, drive.modeAsked());
        now += DriveInput.MODE_ANSWER_MS + 10;
        drive.service();
        assertNull(drive.modeRefusal(now), "no 'no answer' after a STOP");
    }

    @Test
    void noLinkNothingAsked() {
        port.link = false;
        assertFalse(drive.askDriveMode(RoverRules.MODE_ACRO, "Screen"));
        assertEquals("SPEED: not sent - no link", drive.modeRefusal(now));
        assertEquals(-1, drive.modeAsked());
    }

    @Test
    void theRadiosSticksCountWhenTheRadioDrives() {
        drive.tick(null); // the pad gone: the radio's frame decides
        port.mode = RoverRules.MODE_MANUAL;
        drive.radioSticks(new short[]{1500, 1500, 1500, 1700, 2000, 1500, 1500, 1500});
        assertFalse(drive.askDriveMode(RoverRules.MODE_ACRO, "Radio"));
        assertEquals("SPEED: throttle to stop", drive.modeRefusal(now));
        drive.radioSticks(new short[]{1500, 1500, 1500, 1500, 2000, 1500, 1500, 1500});
        assertTrue(drive.askDriveMode(RoverRules.MODE_ACRO, "Radio"));
    }

    @Test
    void answerWords() {
        RoverWire.State s = state(true, false, true);
        assertEquals("busy, try again", DriveInput.answerWords(RoverRules.MODE_ACRO, DriveInput.MAV_BUSY, s));
        assertEquals("not on this rover", DriveInput.answerWords(RoverRules.MODE_ACRO, DriveInput.MAV_UNSUPPORTED, s));
        assertEquals("no Pixhawk", DriveInput.answerWords(RoverRules.MODE_MANUAL, DriveInput.NO_FC, s));
        assertEquals("the Pixhawk said no", DriveInput.answerWords(RoverRules.MODE_MANUAL, DriveInput.MAV_FAILED, s));
        assertEquals("locked", DriveInput.answerWords(RoverRules.MODE_ACRO, DriveInput.MAV_DENIED, state(true, true, true)));
        assertEquals("sticks not at rest", DriveInput.answerWords(RoverRules.MODE_MANUAL, DriveInput.MAV_DENIED, state(true, false, false)),
                "MANUAL is known to every rover");
    }
}
