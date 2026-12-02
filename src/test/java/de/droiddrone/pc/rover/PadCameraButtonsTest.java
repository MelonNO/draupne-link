package de.droiddrone.pc.rover;

import de.droiddrone.pc.rover.cam.RoverCamPad;
import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The pad's camera buttons wired through the driving (builder L's RoverCamPad): D-pad RIGHT a PHOTO, D-pad DOWN LOOK
 * BACK, one press each, only while the pad drives; the camera row shares the same control; no button does two things.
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

    long photos() {
        return port.sets.stream().filter(x -> x.item == RoverCamWire.SET_PHOTO).count();
    }

    long lookBacks() {
        return port.aims.stream().map(p -> RoverWire.Aim.decode(p, 0, p.length)).filter(a -> a.lookBack).count();
    }

    @Test
    void dpadRightPhotoDpadDownLookBackOncePerPress() {
        poll(PadState.rest());
        for (int i = 0; i < 50; i++) poll(PadState.rest().press(PadState.DPAD_RIGHT, true)); // held
        assertEquals(1, photos(), "one PHOTO per press");
        poll(PadState.rest());
        for (int i = 0; i < 50; i++) poll(PadState.rest().press(PadState.DPAD_DOWN, true));
        assertEquals(1, lookBacks(), "one LOOK BACK per press");
        assertNotNull(driving.cam());
        assertSame(driving.cam(), driving.cam(), "one control per connection, for the camera row too");
    }

    @Test
    void notWhileTheKeysDrive() {
        pads.there = false;
        driving.keys().on(true, now);
        poll(PadState.rest().press(PadState.DPAD_RIGHT, true));
        poll(PadState.rest());
        assertEquals(0, photos());
        assertEquals(RoverDriving.Use.KEYS, driving.using());
    }

    /** Which of the pad's acts a button alone does (the driving's and the camera's). */
    static List<String> acts(int button) {
        PadMapper m = new PadMapper();
        m.next(PadState.rest(), 0);
        PadReading r = m.next(PadState.rest().press(button, true), 4);
        List<String> a = new ArrayList<>();
        if (r.lookForward()) a.add("look forward");
        if (r.lights()) a.add("lights");
        if (r.rearDiff()) a.add("rear diff");
        if (r.frontDiff()) a.add("front diff");
        if (r.gear()) a.add("gear");
        if (r.menuPressed()) a.add("menu");
        if (r.viewPressed()) a.add("view");
        if (r.speedToggle()) a.add("speed");
        if (r.zoomRate() != 0) a.add("zoom");
        RoverCamPad cam = new RoverCamPad();
        cam.next(PadState.rest());
        RoverCamPad.Presses p = cam.next(PadState.rest().press(button, true));
        if (p.photo()) a.add("photo");
        if (p.lookBack()) a.add("look back");
        return a;
    }

    @Test
    void noButtonDoesTwoThings() {
        for (int b = 0; b < PadState.BUTTONS; b++) assertTrue(acts(b).size() <= 1, "button " + b + ": " + acts(b));
        assertEquals(List.of("speed"), acts(PadState.DPAD_UP));
        assertEquals(List.of("photo"), acts(PadState.DPAD_RIGHT));
        assertEquals(List.of("look back"), acts(PadState.DPAD_DOWN));
        assertEquals(List.of("look forward"), acts(PadState.RIGHT_THUMB));
    }
}
