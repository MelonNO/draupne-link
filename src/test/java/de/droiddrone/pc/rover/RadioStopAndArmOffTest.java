package de.droiddrone.pc.rover;

import de.droiddrone.pc.Joystick;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static de.droiddrone.pc.rover.RadioControlsTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Review R4-10: the radio's STOP, and its ARM switch turned OFF, work whoever drives - the pad too. */
class RadioStopAndArmOffTest {
    static final Joystick.Info TX16S = RadioDrivingTest.TX16S;
    final DriveModeTest.ModePort port = new DriveModeTest.ModePort();
    final RoverDrivingTest.FakePads pads = new RoverDrivingTest.FakePads();
    long now = 5_000;
    final RoverDriving driving = new RoverDriving(port, new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now, 51),
            new GamepadInput(pads), () -> RoverDriving.Pick.AUTO, () -> now);
    final RoverSettings settings = RoverSettings.inMemory();
    /** ARM switch on (axis 4), STOP on button 9, released. */
    Joystick.State radio = tx16s(0, 0, 0, 0, 1f);

    @BeforeEach
    void setUp() {
        settings.radio(RadioControls.parse("steer=a0+;throttle=a2+;arm=a4+;stop=b9+;device=" + TX16S.name()));
        driving.settings(settings);
        driving.drive().onRoverState(DriveModeTest.state(true, false, true));
    }

    void poll(int n) {
        for (int i = 0; i < n; i++) {
            now += 4;
            if (i % 50 == 0) driving.drive().onRoverState(DriveModeTest.state(true, false, true));
            driving.poll(radio, TX16S);
        }
    }

    @Test
    void thePadDrivesTheRadiosStopCancelsASelfDrivingAction() {
        poll(20);
        assertEquals(RoverDriving.Use.PAD, driving.using(), "the pad drives");
        radio = button(radio, 9, true);
        poll(5);
        assertEquals(0, port.stops, "round 4: the driver's own driving - nothing to cancel, no STOP");
        radio = button(radio, 9, false);
        poll(5);
        port.mode = de.droiddrone.rover.RoverRules.MODE_RTL; // HOME
        radio = button(radio, 9, true);
        poll(5);
        assertEquals(1, port.stops, "while it drives itself: the radio's STOP control cancels it (HOLD)");
        port.mode = de.droiddrone.rover.RoverRules.MODE_HOLD; // the rover holds (else the STOP is sent again, A4)
        poll(100);
        assertEquals(1, port.stops, "once per press");
    }

    @Test
    void thePadDrivesTheRadiosArmOffDisarms() {
        poll(20);
        radio = with(radio, 4, -1f);
        poll(5);
        assertTrue(port.sets.stream().anyMatch(s -> s.item == RoverWire.SET_DISARM), "ARM OFF from any source");
    }

    @Test
    void aRadioPluggedInWithItsSwitchOffDisarmsNothing() {
        radio = with(radio, 4, -1f);
        poll(50);
        assertTrue(port.sets.stream().noneMatch(s -> s.item == RoverWire.SET_DISARM), "a level found off is no turning off");
        assertEquals(0, port.stops);
    }

    @Test
    void stopSavedAndReadBack() {
        RadioControls c = settings.radio();
        assertEquals(new RadioControls.Binding(true, 9, false), c.stop());
        assertEquals(c, RadioControls.parse(c.format()));
    }
}
