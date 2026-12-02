package de.droiddrone.pc.rover;

import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Round 3: builder G's pad-menu items - throttle limit, HAND and SELF limits, DRIVE BACK, KEYS. */
class DriveMenuItemsTest {
    final DriveModeTest.ModePort port = new DriveModeTest.ModePort();
    long now = 3000;
    final RoverDriving d = new RoverDriving(port, new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now, 77),
            new GamepadInput(new RoverDrivingTest.FakePads()), () -> RoverDriving.Pick.AUTO, () -> now);

    PadMenu.Item item(String label) {
        return d.menu().items().stream().filter(i -> i.label().equals(label)).findFirst().orElseThrow();
    }

    RoverWire.Set last() {
        return port.sets.get(port.sets.size() - 1);
    }

    void answer(RoverDriveWire.State dw) {
        RoverWire.State s = DriveSettingsTest.withDriving(dw, true);
        s.lastSetSeq = last().seq;
        s.lastSetResult = RoverWire.RESULT_DONE;
        now += 50;
        d.drive().onRoverState(s);
    }

    @Test
    void theItemsInOrder() {
        List<String> labels = d.menu().items().stream().filter(i -> i.section().equals(DriveMenuItems.DRIVING)).map(PadMenu.Item::label).toList();
        assertEquals(List.of("MODE", "THROTTLE LIMIT", "HAND LIMIT", "SELF LIMIT", "DRIVE BACK", "KEYS"), labels);
        assertEquals(List.of("FRONT DIFF", "REAR DIFF", "GEAR", "LIGHTS"), d.menu().items().stream()
                .filter(i -> i.section().equals(DriveMenuItems.SWITCHES)).map(PadMenu.Item::label).toList());
    }

    @Test
    void limitsAndDriveBack() {
        RoverDriveWire.State dw = new RoverDriveWire.State();
        d.drive().onRoverState(DriveSettingsTest.withDriving(dw, true));
        port.sets.clear();
        assertEquals("10 km/h", item("HAND LIMIT").value());
        assertTrue(item("HAND LIMIT").right());
        assertEquals(RoverDriveWire.SET_SPEED_LIMIT_HAND, last().item);
        assertEquals(110, last().value);
        dw.handLimitX10 = 110;
        answer(dw);
        assertEquals("11 km/h", item("HAND LIMIT").value());
        assertTrue(item("SELF LIMIT").left());
        assertEquals(50, last().value);
        dw.autoLimitX10 = 50;
        answer(dw);
        PadMenu.Item back = item("DRIVE BACK");
        assertEquals("OFF", back.value());
        assertFalse(back.left(), "off: nothing to turn");
        int n = port.sets.size();
        back.act();
        assertEquals(n, port.sets.size(), "the first A asks nothing");
        assertEquals("A AGAIN: ON", back.value());
        back.act();
        assertEquals(RoverDriveWire.SET_LINKLOSS_WAIT, last().item);
        assertEquals(RoverDriveWire.OFFERED_WAIT_S, last().value);
        dw.waitS = 30;
        answer(dw);
        assertEquals("30 s", back.value());
        assertTrue(back.right());
        assertEquals(45, last().value);
    }

    @Test
    void keys() {
        PadMenu.Item k = item("KEYS");
        assertEquals("OFF", k.value());
        k.act();
        assertTrue(d.keys().on());
        k.act();
        assertFalse(d.keys().on());
    }
}
