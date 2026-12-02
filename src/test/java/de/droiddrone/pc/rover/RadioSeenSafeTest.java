package de.droiddrone.pc.rover;

import de.droiddrone.pc.Joystick;
import de.droiddrone.rover.RoverRules;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static de.droiddrone.pc.rover.RadioControlsTest.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Review R4-1, the rest of it: after a learning or a SAVE every radio control is seen in its safe state first - a new
 * throttle axis is trusted only at its centre, a MANUAL / SPEED switch moved while learning is no flip.
 */
class RadioSeenSafeTest {
    static final Joystick.Info TX16S = RadioDrivingTest.TX16S;
    final DriveModeTest.ModePort port = new DriveModeTest.ModePort();
    final RoverDrivingTest.FakePads pads = new RoverDrivingTest.FakePads();
    long now = 90_000;
    final RoverDriving driving = new RoverDriving(port, new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now, 41),
            new GamepadInput(pads), () -> RoverDriving.Pick.AUTO, () -> now);
    final RoverSettings settings = RoverSettings.inMemory();
    Joystick.State radio = tx16s(0, 0, 0, 0, -1f, 0, 0, 0);

    @BeforeEach
    void setUp() {
        pads.there = false;
        settings.radio(C);
        driving.settings(settings);
        port.mode = RoverRules.MODE_HOLD;
        driving.drive().onRoverState(DriveModeTest.state(false, false, true));
    }

    RoverDriving.Out poll() {
        now += 4;
        if (now % 200 < 4) driving.drive().onRoverState(DriveModeTest.state(port.mode != RoverRules.MODE_HOLD || armed, false, true));
        return driving.poll(radio, TX16S);
    }

    boolean armed;

    @Test
    void aNewThrottleAxisIsTrustedOnlyAtItsCentre() {
        for (int i = 0; i < 20; i++) poll();
        radio = with(radio, 7, 1f); // the new throttle axis, at full
        settings.radio(RadioControls.parse("steer=a0+;throttle=a7+;arm=a4+;speed=b3+;device=" + TX16S.name())); // SAVE
        assertEquals(1500, poll().frame()[3], "not seen at its centre yet");
        radio = with(radio, 7, 0f);
        poll();
        radio = with(radio, 7, 0.5f);
        assertTrue(poll().frame()[3] > 1600, "seen at the centre: it drives");
    }

    @Test
    void theSpeedSwitchMovedWhileLearningIsNoFlip() {
        for (int i = 0; i < 20; i++) poll();
        driving.drive().onRoverState(DriveModeTest.state(true, false, true));
        armed = true;
        driving.learning(true);
        radio = button(radio, 3, true); // SPEED, as the learning asks
        for (int i = 0; i < 100; i++) poll();
        driving.learning(false);
        for (int i = 0; i < 100; i++) poll();
        assertTrue(port.asked.isEmpty(), "no mode asked: the switch's position was only noted");
        assertEquals(0, port.gos);
    }

    @Test
    void theSpeedSwitchNeverGoesARoverThisRadioDidNotArm() {
        armed = true;
        driving.drive().onRoverState(DriveModeTest.state(true, false, true)); // found armed (a reconnect)
        for (int i = 0; i < 20; i++) poll();
        radio = button(radio, 3, true); // SPEED flipped
        for (int i = 0; i < 20; i++) poll();
        radio = button(radio, 3, false); // MANUAL flipped
        for (int i = 0; i < 20; i++) poll();
        assertTrue(port.asked.isEmpty());
        assertEquals(0, port.gos, "no GO: this radio never armed it");
    }
}
