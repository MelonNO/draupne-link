package de.droiddrone.pc.rover;

import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 5: the pad's buttons by the pilot's one table (PadButtons) - D-pad left / right the throttle limit, D-pad up
 * the camera forward, D-pad down back, left-stick click MANUAL / SPEED, A TRACK (builder T's call), right-stick click
 * autofocus (builder L's call), Y lights, X / B the diffs; no photo, no record; one press each, only while the pad
 * drives; no button does two things.
 */
class PadCameraButtonsTest {
    final DriveInputTest.FakePort port = new DriveInputTest.FakePort();
    final RoverDrivingTest.FakePads pads = new RoverDrivingTest.FakePads();
    long now = 40_000;
    final RoverDriving driving = new RoverDriving(port, new DriveInput(port, DriveInput.Layout.DEFAULT, () -> now, 31),
            new GamepadInput(pads), () -> RoverDriving.Pick.AUTO, () -> now);

    RoverDriving.Out poll(PadState s) {
        pads.state = s;
        now += 4;
        return driving.poll(null, null);
    }

    long sets(int item) {
        return port.sets.stream().filter(x -> x.item == item).count();
    }

    long lookBacks() {
        return port.aims.stream().map(p -> RoverWire.Aim.decode(p, 0, p.length)).filter(a -> a.lookBack).count();
    }

    long lookForwards() {
        return port.aims.stream().map(p -> RoverWire.Aim.decode(p, 0, p.length)).filter(a -> a.lookForward).count();
    }

    @Test
    void aTrackRightClickFocusDpadDownLookBackDpadUpLookForwardOncePerPress() {
        int[] tracks = {0}, focuses = {0};
        driving.trackAction(() -> tracks[0]++);
        driving.focusAction(() -> focuses[0]++);
        poll(PadState.rest());
        for (int i = 0; i < 50; i++) poll(PadState.rest().press(PadState.A, true)); // held
        assertEquals(1, tracks[0], "one TRACK per press");
        poll(PadState.rest());
        for (int i = 0; i < 50; i++) poll(PadState.rest().press(PadState.RIGHT_THUMB, true));
        assertEquals(1, focuses[0], "one autofocus per press");
        poll(PadState.rest());
        for (int i = 0; i < 50; i++) poll(PadState.rest().press(PadState.DPAD_DOWN, true));
        assertEquals(1, lookBacks(), "one LOOK BACK per press");
        poll(PadState.rest());
        for (int i = 0; i < 50; i++) poll(PadState.rest().press(PadState.DPAD_UP, true));
        assertEquals(1, lookForwards(), "one LOOK FORWARD per press");
        assertEquals(0, sets(RoverCamWire.SET_PHOTO) + sets(RoverCamWire.SET_RECORD), "no photo, no record from the pad");
        assertSame(driving.cam(), driving.cam(), "one control per connection, for the camera row too");
    }

    @Test
    void withoutTheirCallsAAndTheClickDoNothing() {
        poll(PadState.rest());
        poll(PadState.rest().press(PadState.A, true));
        poll(PadState.rest().press(PadState.RIGHT_THUMB, true));
        assertTrue(port.sets.isEmpty() && port.aims.isEmpty(), "nothing sent");
    }

    @Test
    void notWhileTheKeysDrive() {
        pads.there = false;
        driving.keys().on(true, now);
        int[] tracks = {0};
        driving.trackAction(() -> tracks[0]++);
        poll(PadState.rest().press(PadState.A, true));
        poll(PadState.rest());
        assertEquals(0, tracks[0]);
        assertEquals(RoverDriving.Use.KEYS, driving.using());
    }

    /** Which of the pad's acts a button alone does (PadMapper's reading: the table, Menu, View, zoom). */
    static List<String> acts(int button) {
        PadMapper m = new PadMapper();
        m.next(PadState.rest(), 0);
        PadReading r = m.next(PadState.rest().press(button, true), 4);
        List<String> a = new ArrayList<>();
        for (PadButtons.Act x : r.acts()) a.add(x.words);
        if (r.menuPressed()) a.add("menu");
        if (r.viewPressed()) a.add("view");
        if (r.zoomRate() != 0) a.add("zoom");
        return a;
    }

    @Test
    void noButtonDoesTwoThingsAndTheTableIsThePilots() {
        for (int b = 0; b < PadState.BUTTONS; b++) assertTrue(acts(b).size() <= 1, "button " + b + ": " + acts(b));
        assertEquals(List.of("throttle limit down"), acts(PadState.DPAD_LEFT));
        assertEquals(List.of("throttle limit up"), acts(PadState.DPAD_RIGHT));
        assertEquals(List.of("camera forward"), acts(PadState.DPAD_UP));
        assertEquals(List.of("camera back"), acts(PadState.DPAD_DOWN));
        assertEquals(List.of("MANUAL / SPEED"), acts(PadState.LEFT_THUMB));
        assertEquals(List.of("lights"), acts(PadState.Y));
        assertEquals(List.of("autofocus"), acts(PadState.RIGHT_THUMB));
        assertEquals(List.of("track"), acts(PadState.A));
        assertEquals(List.of("front diff"), acts(PadState.X));
        assertEquals(List.of("rear diff"), acts(PadState.B));
        assertEquals(List.of("menu"), acts(PadState.MENU));
        assertEquals(List.of("view"), acts(PadState.VIEW));
        assertEquals(List.of(), acts(PadState.GUIDE));
    }
}
