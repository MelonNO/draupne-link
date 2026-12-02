package de.droiddrone.pc.rover;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Review R4-5: LEARN only on a rover known disarmed at the press; learning starts with a centred frame for the radio too. */
class LearnOnlyDisarmedTest {
    final DriveModeTest.ModePort port = new DriveModeTest.ModePort();
    final RoverDrivingTest.FakePads pads = new RoverDrivingTest.FakePads();
    long now = 1000;
    final RoverDriving driving = new RoverDriving(port, new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now, 1),
            new GamepadInput(pads), () -> RoverDriving.Pick.AUTO, () -> now);

    @Test
    void onlyOnARoverKnownDisarmed() {
        assertEquals("no word from the rover", driving.learnRefused());
        driving.drive().onRoverState(DriveModeTest.state(true, false, true));
        assertEquals("disarm the rover first", driving.learnRefused());
        driving.drive().onRoverState(DriveModeTest.state(false, false, true));
        assertNull(driving.learnRefused());
        now += DriveInput.STATE_FRESH_MS + 1;
        assertEquals("no word from the rover", driving.learnRefused(), "an old word is no word");
    }

    @Test
    void theRadioDrivingByItsAssignmentIsCentredFirst() {
        pads.there = false;
        RoverSettings s = RoverSettings.inMemory();
        s.radio(RadioControlsTest.C);
        driving.settings(s);
        driving.drive().onRoverState(DriveModeTest.state(false, false, true));
        de.droiddrone.pc.Joystick.State r = RadioControlsTest.tx16s(0, 0, 0, 0, -1f);
        for (int i = 0; i < 10; i++) {
            now += 4;
            driving.poll(r, RadioDrivingTest.TX16S);
        }
        r = RadioControlsTest.with(r, 2, 0.8f);
        now += 4;
        assertTrue(driving.poll(r, RadioDrivingTest.TX16S).frame()[3] > 1700);
        driving.learning(true);
        now += 4;
        RoverDriving.Out o = driving.poll(r, RadioDrivingTest.TX16S);
        assertNotNull(o.frame(), "a centred frame first");
        assertEquals(1500, o.frame()[3]);
        now += 4;
        assertNull(driving.poll(r, RadioDrivingTest.TX16S).frame(), "then none");
    }
}
