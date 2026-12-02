package de.droiddrone.pc.rover;

import de.droiddrone.pc.Joystick;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Pad or radio for a rover; nothing at all for a drone; a lost pad; a change of controller. Made-up devices. */
class RoverDrivingTest {
    static final Joystick.Info PAD = new Joystick.Info(0, "Xbox Controller", "pad-guid");
    static final Joystick.Info RADIO = new Joystick.Info(1, "EdgeTX Radiomaster TX16S Joystick", "radio-guid");

    /** Pads that are there or not, at rest unless set. */
    static final class FakePads implements GamepadInput.Source {
        boolean there = true;
        PadState state = PadState.rest();
        final List<Joystick.Info> padList = new ArrayList<>(List.of(PAD));

        @Override
        public List<Joystick.Info> pads() {
            return there ? padList : List.of();
        }

        @Override
        public PadState read(Joystick.Info pad) {
            return there && pad.sameDevice(PAD) ? state : null;
        }

        @Override
        public boolean isPad(Joystick.Info device) {
            return device.sameDevice(PAD);
        }
    }

    final DriveInputTest.FakePort port = new DriveInputTest.FakePort();
    final FakePads pads = new FakePads();
    long now = 50_000;
    RoverDriving.Pick pick = RoverDriving.Pick.AUTO;
    final RoverDriving driving = new RoverDriving(port, new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now, 7),
            new GamepadInput(pads), () -> pick, () -> now);
    static final Joystick.State RADIO_STATE = new Joystick.State(new float[8], new boolean[8]);

    @Test
    void choiceRules() {
        assertEquals(RoverDriving.Use.PAD, RoverDriving.decide(RoverDriving.Pick.AUTO, true, false));
        assertEquals(RoverDriving.Use.PAD, RoverDriving.decide(RoverDriving.Pick.AUTO, true, true), "the pad, also with a radio there");
        assertEquals(RoverDriving.Use.RADIO, RoverDriving.decide(RoverDriving.Pick.AUTO, false, true), "no pad: the radio");
        assertEquals(RoverDriving.Use.RADIO, RoverDriving.decide(RoverDriving.Pick.AUTO, false, false));
        assertEquals(RoverDriving.Use.PAD, RoverDriving.decide(RoverDriving.Pick.PAD, true, true), "unless the pad was picked");
        assertEquals(RoverDriving.Use.PAD, RoverDriving.decide(RoverDriving.Pick.PAD, false, true), "never the radio by itself");
        assertEquals(RoverDriving.Use.RADIO, RoverDriving.decide(RoverDriving.Pick.RADIO, true, false));
        assertEquals(RoverDriving.Pick.AUTO, RoverDriving.Pick.parse(null));
        assertEquals(RoverDriving.Pick.PAD, RoverDriving.Pick.parse(" pad "));
        assertEquals(RoverDriving.Pick.AUTO, RoverDriving.Pick.parse("joystick"));
    }

    @Test
    void aDroneNeverHearsThePad() {
        port.ground = false;
        pads.state = PadState.rest().with(PadState.RIGHT_TRIGGER, 1f);
        assertNull(driving.poll(RADIO_STATE, RADIO), "the radio's input goes on as before");
        assertNull(driving.poll(null, null));
        assertNull(driving.poll(null, PAD), "even with only the pad selected as the radio");
        assertTrue(port.aims.isEmpty());
        assertTrue(port.sets.isEmpty());
    }

    @Test
    void theOnlyPadDrivesARoverEvenWhenSelectedAsTheRadio() {
        driving.poll(new Joystick.State(new float[6], new boolean[14]), PAD); // its triggers seen released once (A2)
        pads.state = PadState.rest().with(PadState.RIGHT_TRIGGER, 1f);
        RoverDriving.Out out = driving.poll(new Joystick.State(new float[6], new boolean[14]), PAD);
        assertNotNull(out);
        assertEquals(2000, out.frame()[3], "the pad's own mapping, not the radio mapping of its raw axes");
        assertEquals(RoverDriving.Use.PAD, driving.using());
    }

    @Test
    void thePadWinsInAutoEvenWithARadio() {
        RoverDriving.Out o = driving.poll(RADIO_STATE, RADIO);
        assertNotNull(o);
        assertNotNull(o.frame());
        assertEquals(RoverDriving.Use.PAD, driving.using());
    }

    @Test
    void aRadioPickedAndThenThePad() {
        pick = RoverDriving.Pick.RADIO;
        assertNull(driving.poll(RADIO_STATE, RADIO));
        assertEquals(RoverDriving.Use.RADIO, driving.using());
        pick = RoverDriving.Pick.PAD;
        RoverDriving.Out out = driving.poll(RADIO_STATE, RADIO);
        assertNotNull(out);
        assertEquals(1500, out.frame()[3], "A5: the radio had input - one centred frame first");
        now += 4;
        out = driving.poll(RADIO_STATE, RADIO);
        assertNull(out.frame(), "then no frames for a while");
        now += RoverDriving.SWITCH_GAP_MS;
        out = driving.poll(RADIO_STATE, RADIO);
        assertNotNull(out.frame());
        assertEquals(1500, out.frame()[3]);
    }

    @Test
    void aLostPadCentresOnceThenNoFramesAndComesBackAtOnce() {
        driving.poll(null, null); // its triggers seen released once (A2)
        now += 4;
        pads.state = PadState.rest().with(PadState.RIGHT_TRIGGER, 1f);
        assertEquals(2000, driving.poll(null, null).frame()[3]);
        pads.there = false;
        now += 4;
        RoverDriving.Out lost = driving.poll(null, null);
        assertNotNull(lost);
        assertEquals(1500, lost.frame()[3], "sticks centred at once");
        for (int i = 0; i < 10; i++) {
            now += 4;
            RoverDriving.Out o = driving.poll(null, null);
            assertNotNull(o, "still the pad's: no radio takes over");
            assertNull(o.frame(), "and no frames");
        }
        pads.there = true;
        pads.state = PadState.rest();
        now += 300;
        RoverDriving.Out back = driving.poll(null, null);
        assertNotNull(back.frame(), "a blip: the pad goes on, the RC session judges the resume");
    }

    @Test
    void aPickedPadGoneNeverHandsTheSticksToTheRadio() {
        pick = RoverDriving.Pick.PAD;
        assertNotNull(driving.poll(RADIO_STATE, RADIO).frame());
        pads.there = false;
        now += 4;
        driving.poll(RADIO_STATE, RADIO); // the centred frame
        for (int i = 0; i < 1000; i++) {
            now += 4;
            RoverDriving.Out o = driving.poll(RADIO_STATE, RADIO);
            assertNotNull(o);
            assertNull(o.frame());
        }
    }

    @Test
    void aRadioPluggedInWhileThePadDrivesChangesNothing() {
        assertNotNull(driving.poll(null, null).frame());
        now += 4;
        assertNotNull(driving.poll(RADIO_STATE, RADIO).frame(), "the pad drives on");
        assertEquals(RoverDriving.Use.PAD, driving.using());
    }

    @Test
    void thePadLostWithARadioThereNeverHandsTheSticksOver() {
        assertNotNull(driving.poll(RADIO_STATE, RADIO).frame());
        pads.there = false;
        now += 4;
        assertEquals(1500, driving.poll(RADIO_STATE, RADIO).frame()[3], "centred once");
        for (int i = 0; i < 1000; i++) {
            now += 4;
            RoverDriving.Out o = driving.poll(RADIO_STATE, RADIO);
            assertNotNull(o, "AUTO keeps the pad that drove: no frames, not the radio's");
            assertNull(o.frame());
        }
    }

    @Test
    void switchingThePadToTheRadioLeavesAGap() {
        assertNotNull(driving.poll(null, null).frame());
        now += 4;
        pick = RoverDriving.Pick.RADIO;
        RoverDriving.Out o = driving.poll(RADIO_STATE, RADIO);
        assertNotNull(o, "the switch is the pad side's");
        assertEquals(1500, o.frame()[3], "the pad's last word: sticks centred");
        now += 4;
        o = driving.poll(RADIO_STATE, RADIO);
        assertNotNull(o);
        assertNull(o.frame(), "then no frames");
        now += RoverDriving.SWITCH_GAP_MS - 14;
        assertNull(driving.poll(RADIO_STATE, RADIO).frame());
        now += 10;
        assertNull(driving.poll(RADIO_STATE, RADIO), "then the radio's as before - through the RC session's start rule");
    }

    @Test
    void radioPickedWithOnlyThePadSelectedSendsNothing() {
        pick = RoverDriving.Pick.RADIO;
        pads.state = PadState.rest().with(PadState.RIGHT_TRIGGER, 1f);
        RoverDriving.Out o = driving.poll(new Joystick.State(new float[6], new boolean[14]), PAD);
        assertNotNull(o, "not handed to the radio's mapping");
        assertNull(o.frame());
        assertNull(driving.poll(RADIO_STATE, RADIO), "a real radio selected: as before");
    }

    @Test
    void theRoversStateReachesTheSetsThroughDriving() {
        RoverWire.State s = DriveInputTest.state(false, false);
        driving.drive().onRoverState(s);
        driving.poll(null, null);
        pads.state = PadState.rest().press(PadState.Y, true); // round 5: Y is the lights
        now += 4;
        driving.poll(null, null);
        assertEquals(1, port.sets.size());
        assertEquals(RoverWire.LIGHTS, port.sets.get(0).item);
        assertEquals(1, port.sets.get(0).value);
    }
}
