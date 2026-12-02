package de.droiddrone.pc.rover;

import de.droiddrone.pc.Joystick;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static de.droiddrone.pc.rover.RadioControlsTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Review R4-7: the frozen-radio stop (radio.frozenStopS) for a radio driving by its CONTROLS assignment. */
class RadioFrozenTest {
    static final Joystick.Info TX16S = RadioDrivingTest.TX16S;
    final DriveModeTest.ModePort port = new DriveModeTest.ModePort();
    final RoverDrivingTest.FakePads pads = new RoverDrivingTest.FakePads();
    long now = 5_000;
    final RoverDriving driving = new RoverDriving(port, new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now, 61),
            new GamepadInput(pads), () -> RoverDriving.Pick.AUTO, () -> now);
    final Map<String, String> file = new HashMap<>(Map.of("radio.frozenStopS", "3"));
    Joystick.State radio = tx16s(0, 0, 0.3f, 0, -1f);
    boolean armed = true;

    RoverDriving.Out poll() {
        now += 20;
        if (now % 200 < 20) driving.drive().onRoverState(DriveModeTest.state(armed, false, true));
        return driving.poll(radio, TX16S);
    }

    @Test
    void anArmedRoversRadioUnchangedForTheLimitGetsNoFrames() {
        pads.there = false;
        RoverSettings s = new RoverSettings(file::get, file::putAll);
        s.radio(C);
        driving.settings(s);
        driving.drive().onRoverState(DriveModeTest.state(true, false, true));
        RoverDriving.Out o = null;
        for (int i = 0; i < 100; i++) o = poll(); // 2 s, bit for bit the same
        assertNotNull(o.frame());
        for (int i = 0; i < 60; i++) o = poll(); // past 3 s
        assertNull(o.frame(), "frozen: no frames - the rover holds");
        assertTrue(driving.radioFrozen());
        assertTrue(port.events.stream().anyMatch(e -> e.startsWith("RADIO FROZEN")));
        radio = with(radio, 0, 0.001f); // it moves
        assertNotNull(poll().frame(), "frames again");
        assertFalse(driving.radioFrozen());
    }

    @Test
    void offByDefaultAndNeverForADisarmedRover() {
        pads.there = false;
        RoverSettings none = RoverSettings.inMemory();
        none.radio(C);
        driving.settings(none);
        assertEquals(0, none.frozenStopMs());
        for (int i = 0; i < 400; i++) assertNotNull(poll().frame());
        RoverSettings s = new RoverSettings(file::get, file::putAll);
        s.radio(C);
        driving.settings(s);
        armed = false;
        driving.drive().onRoverState(DriveModeTest.state(false, false, true));
        for (int i = 0; i < 400; i++) assertNotNull(poll().frame(), "disarmed: never frozen-stopped");
    }
}
