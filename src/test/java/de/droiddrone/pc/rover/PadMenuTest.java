package de.droiddrone.pc.rover;

import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static de.droiddrone.pc.rover.PadState.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The pad menu (round 3, B): D-pad left opens it, B / D-pad left / 10 s close it, up / down move, left / right change,
 * A acts; while open the face buttons and the D-pad switch nothing else; sticks, triggers, Menu, View stay live.
 */
class PadMenuTest {
    final List<String> did = new ArrayList<>();

    PadMenu.Item item(String section, String label, boolean enabled, boolean turns) {
        return new PadMenu.Item() {
            @Override
            public String section() {
                return section;
            }

            @Override
            public String label() {
                return label;
            }

            @Override
            public String value() {
                return label.toLowerCase();
            }

            @Override
            public boolean enabled() {
                return enabled;
            }

            @Override
            public boolean left() {
                did.add(label + " left");
                return turns;
            }

            @Override
            public boolean right() {
                did.add(label + " right");
                return turns;
            }

            @Override
            public void act() {
                did.add(label + " act");
            }
        };
    }

    long now = 1000;
    final PadMenu menu = new PadMenu();

    boolean press(int button) {
        menu.poll(PadState.rest(), now);
        now += 20;
        boolean t = menu.poll(PadState.rest().press(button, true), now);
        now += 20;
        menu.poll(PadState.rest(), now);
        return t;
    }

    @Test
    void openMoveTurnActClose() {
        menu.add(item("DRIVING", "ONE", true, true));
        menu.add(item("CAMERA", "TWO", true, true));
        menu.add(item("DRIVING", "THREE", false, true)); // disabled, goes with its section
        menu.add(item("CAMERA", "FOUR", true, false));
        assertEquals(List.of("ONE", "THREE", "TWO", "FOUR"), menu.items().stream().map(PadMenu.Item::label).toList(),
                "an item goes at the end of its section");
        assertFalse(menu.isOpen());
        assertTrue(press(DPAD_LEFT));
        assertTrue(menu.isOpen());
        assertEquals("ONE", menu.selectedItem().label());
        press(DPAD_DOWN);
        assertEquals("TWO", menu.selectedItem().label(), "the disabled one skipped");
        press(DPAD_RIGHT);
        press(A);
        assertEquals(List.of("TWO right", "TWO act"), did);
        press(DPAD_DOWN);
        press(DPAD_DOWN);
        assertEquals("ONE", menu.selectedItem().label(), "round");
        press(DPAD_UP);
        assertEquals("FOUR", menu.selectedItem().label());
        press(DPAD_LEFT); // FOUR has nothing to turn: closes
        assertFalse(menu.isOpen());
        press(DPAD_LEFT);
        assertTrue(press(B));
        assertFalse(menu.isOpen(), "B closes");
    }

    @Test
    void closedAfterTenQuietSeconds() {
        menu.add(item("DRIVING", "ONE", true, true));
        press(DPAD_LEFT);
        now += PadMenu.TIMEOUT_MS + 1;
        menu.poll(PadState.rest(), now);
        assertFalse(menu.isOpen());
        assertFalse(menu.poll(null, now), "no pad: nothing taken");
    }

    @Test
    void whileOpenTheFaceButtonsSwitchNothingSticksTriggersMenuViewStayLive() {
        DriveModeTest.ModePort port = new DriveModeTest.ModePort();
        RoverDrivingTest.FakePads pads = new RoverDrivingTest.FakePads();
        long[] t = {5000};
        RoverDriving d = new RoverDriving(port, new DriveInput(port, DriveInput.Layout.DEFAULT, () -> t[0], 9),
                new GamepadInput(pads), () -> RoverDriving.Pick.AUTO, () -> t[0]);
        d.drive().onRoverState(DriveModeTest.state(true, false, true));
        port.mode = de.droiddrone.rover.RoverRules.MODE_HOLD; // MODE not offered: the menu's A has nothing to switch either
        java.util.function.Function<PadState, RoverDriving.Out> poll = s -> {
            pads.state = s;
            t[0] += 4;
            return d.poll(null, null);
        };
        poll.apply(PadState.rest());
        poll.apply(PadState.rest().press(DPAD_LEFT, true)); // open
        poll.apply(PadState.rest());
        assertTrue(d.menu().isOpen());
        for (int b : new int[]{A, X, Y, DPAD_UP, DPAD_RIGHT, DPAD_DOWN}) {
            poll.apply(PadState.rest().press(b, true));
            poll.apply(PadState.rest());
        }
        assertTrue(port.sets.stream().noneMatch(s -> s.item >= 0 && s.item <= 3 || s.item == 96),
                "no diff, gear, lights or photo asked: " + port.sets);
        assertTrue(port.asked.isEmpty(), "no MANUAL / SPEED");
        RoverDriving.Out o = poll.apply(PadState.rest().with(RIGHT_TRIGGER, 1f).with(LEFT_X, 1f));
        assertEquals(2000, o.frame()[3], "triggers live");
        assertEquals(2000, o.frame()[0], "sticks live");
        poll.apply(PadState.rest().press(VIEW, true));
        assertEquals(1, port.stops, "View live: STOP");
        poll.apply(PadState.rest().press(B, true));
        poll.apply(PadState.rest());
        assertFalse(d.menu().isOpen());
        poll.apply(PadState.rest().press(A, true)); // closed: A is the lights again
        assertTrue(port.sets.stream().anyMatch(s -> s.item == RoverWire.LIGHTS));
    }

    @Test
    void theThrottleLimitItem() {
        DriveModeTest.ModePort port = new DriveModeTest.ModePort();
        long[] t = {5000};
        RoverDriving d = new RoverDriving(port, new DriveInput(port, DriveInput.Layout.DEFAULT, () -> t[0], 9),
                new GamepadInput(new RoverDrivingTest.FakePads()), () -> RoverDriving.Pick.AUTO, () -> t[0]);
        PadMenu.Item limit = d.menu().items().stream().filter(i -> i.label().equals("THROTTLE LIMIT")).findFirst().orElseThrow();
        assertEquals("THROTTLE LIMIT", limit.label());
        assertFalse(limit.enabled(), "no rover state");
        d.drive().onRoverState(DriveModeTest.state(true, false, true)); // 40 %
        assertEquals("40 %", limit.value());
        assertTrue(limit.right());
        RoverWire.Set s = port.sets.get(port.sets.size() - 1);
        assertEquals(RoverWire.SET_THROTTLE_LIMIT, s.item);
        assertEquals(45, s.value);
        assertTrue(limit.right());
        assertEquals("40 % ...", limit.value(), "the rover's value until it answers");
        RoverWire.State taken = DriveModeTest.state(true, false, true);
        taken.lastSetSeq = s.seq;
        taken.lastSetResult = RoverWire.RESULT_DONE;
        d.drive().onRoverState(taken);
        assertEquals(50, port.sets.get(port.sets.size() - 1).value, "the second press added up: 50 asked next");
    }

    @Test
    void aPartJoinsByItsServicesLine() {
        assertTrue(RoverUiPart.all().stream().anyMatch(p -> p instanceof TestUiPart), "found by ServiceLoader");
        DriveModeTest.ModePort port = new DriveModeTest.ModePort();
        RoverDriving d = new RoverDriving(port, new DriveInput(port, DriveInput.Layout.DEFAULT, () -> 0L, 9),
                new GamepadInput(new RoverDrivingTest.FakePads()), () -> RoverDriving.Pick.AUTO, () -> 0L);
        assertTrue(d.menu().items().stream().anyMatch(i -> i.label().equals("JOINED")), "its item in the menu");
    }
}
