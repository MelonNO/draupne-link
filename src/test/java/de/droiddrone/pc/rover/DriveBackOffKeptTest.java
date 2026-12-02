package de.droiddrone.pc.rover;

import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Review R4-8: DRIVE BACK OFF is kept through a link outage and sent when the rover's word comes back. */
class DriveBackOffKeptTest {
    final DriveModeTest.ModePort port = new DriveModeTest.ModePort();
    long now = 30_000;
    int seq = 300;
    final DriveInput drive = new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now, () -> ++seq);
    final DriveSettings settings = new DriveSettings(drive);

    RoverWire.State on() {
        RoverDriveWire.State d = new RoverDriveWire.State();
        d.waitS = 30;
        return DriveSettingsTest.withDriving(d, true);
    }

    long offsAsked() {
        return port.sets.stream().filter(s -> s.item == RoverDriveWire.SET_LINKLOSS_WAIT && s.value == RoverDriveWire.WAIT_NEVER).count();
    }

    @Test
    void anOffSurvivesAnOutage() {
        drive.onRoverState(on());
        assertTrue(settings.pressDriveBack());
        assertEquals(1, offsAsked());
        // the link goes: no state for more than 2 s - what was asked is dropped (A9)
        for (int i = 0; i < 40; i++) {
            now += 100;
            drive.service();
            settings.service();
        }
        assertTrue(settings.offWanted(), "kept, and shown as not yet taken");
        long before = offsAsked();
        drive.onRoverState(on()); // back, still on
        settings.service();
        assertTrue(offsAsked() > before, "asked again when the rover's word returns");
        RoverDriveWire.State off = new RoverDriveWire.State();
        RoverWire.State s = DriveSettingsTest.withDriving(off, true);
        s.lastSetSeq = port.sets.get(port.sets.size() - 1).seq;
        s.lastSetResult = RoverWire.RESULT_DONE;
        now += 50;
        drive.onRoverState(s);
        settings.service();
        assertFalse(settings.offWanted(), "taken");
    }
}
