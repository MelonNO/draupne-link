package de.droiddrone.pc.rover;

import de.droiddrone.pc.Joystick;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static de.droiddrone.pc.rover.RadioControlsTest.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 3: the radio's four switches (front diff, rear diff, gear, lights) ask their position on a change, as the pad's
 * X / B / Y / A ask theirs; a switch found in a position (after a learning, a SAVE, the radio's return) is only noted.
 */
class RadioSwitchesTest {
    static final Joystick.Info TX16S = RadioDrivingTest.TX16S;
    /** The assignment with the four: front diff axis 5, rear diff axis 6, gear button 7, lights button 8. */
    static final RadioControls WITH = RadioControls.parse("steer=a0+;throttle=a2+;arm=a4+;fdiff=a5+;rdiff=a6+;gear=b7+;lights=b8+;device="
            + TX16S.name());
    final DriveModeTest.ModePort port = new DriveModeTest.ModePort();
    final RoverDrivingTest.FakePads pads = new RoverDrivingTest.FakePads();
    long now = 9_000;
    final RoverDriving driving = new RoverDriving(port, new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now, 81),
            new GamepadInput(pads), () -> RoverDriving.Pick.AUTO, () -> now);
    final RoverSettings settings = RoverSettings.inMemory();
    Joystick.State radio = tx16s(0, 0, 0, 0, -1f, -1f, -1f, 0);

    @BeforeEach
    void setUp() {
        pads.there = false;
        settings.radio(WITH);
        driving.settings(settings);
        driving.drive().onRoverState(DriveModeTest.state(false, false, true)); // every output at its off end
    }

    void poll(int n) {
        for (int i = 0; i < n; i++) {
            now += 4;
            if (i % 50 == 0) driving.drive().onRoverState(DriveModeTest.state(false, false, true));
            driving.poll(radio, radio == null ? null : TX16S);
        }
    }

    List<RoverWire.Set> asked(int item) {
        return port.sets.stream().filter(x -> x.item == item).toList();
    }

    @Test
    void eachSwitchAsksItsPositionOnAChange() {
        poll(10);
        assertTrue(asked(RoverWire.FRONT_DIFF).isEmpty(), "a first look only notes");
        radio = with(radio, 5, 1f); // front diff switch to LOCKED
        poll(5);
        assertEquals(1, asked(RoverWire.FRONT_DIFF).get(0).value);
        radio = with(radio, 6, 1f);
        poll(60); // (one ROVER_SET in flight at a time)
        radio = button(radio, 7, true);
        poll(60);
        radio = button(radio, 8, true);
        poll(60);
        for (int item : new int[]{RoverWire.REAR_DIFF, RoverWire.LIGHTS})
            assertTrue(!asked(item).isEmpty() || driving.drive().sets().pending(item), "asked (one in flight at a time): " + item);
        assertTrue(asked(RoverWire.GEAR).isEmpty() && !driving.drive().sets().pending(RoverWire.GEAR), "round 4: no gear");
        radio = with(radio, 5, -1f); // back to OPEN: OFF asked
        poll(2000); // the others given up meanwhile (nobody answers here)
        List<RoverWire.Set> f = asked(RoverWire.FRONT_DIFF);
        assertEquals(0, f.get(f.size() - 1).value);
    }

    @Test
    void learnAndSaveNeverSwitchADiff() {
        poll(10);
        driving.learning(true); // LEARN SWITCHES: the pilot flips the front diff switch to LOCKED and leaves it
        radio = with(radio, 5, 1f);
        poll(50);
        driving.learning(false);
        poll(50);
        assertTrue(asked(RoverWire.FRONT_DIFF).isEmpty(), "left on by the learning: no change asked");
        // SAVE of another assignment with its rear diff switch found LOCKED
        radio = with(radio, 3, 1f);
        settings.radio(RadioControls.parse("steer=a0+;throttle=a2+;arm=a4+;rdiff=a3+;device=" + TX16S.name()));
        poll(50);
        assertTrue(asked(RoverWire.REAR_DIFF).isEmpty(), "found on after SAVE: only noted");
    }

    @Test
    void aRadioBackWithASwitchMovedMeanwhileIsOnlyNoted() {
        poll(10);
        radio = null; // unplugged
        poll(20);
        radio = with(tx16s(0, 0, 0, 0, -1f, -1f, -1f, 0), 5, 1f); // back, the front diff switch moved meanwhile
        poll(50);
        assertTrue(asked(RoverWire.FRONT_DIFF).isEmpty());
    }

    @Test
    void savedAndReadBack() {
        assertEquals(new RadioControls.Binding(true, 8, false), WITH.lights());
        assertEquals(WITH.frontDiff(), WITH.aux(RoverWire.FRONT_DIFF));
        assertEquals(WITH, RadioControls.parse(WITH.format()));
    }
}
