package de.droiddrone.pc.rover.review4;

import de.droiddrone.pc.rover.RadioControls;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.rover.RoverRules;
import org.junit.jupiter.api.Test;

import static de.droiddrone.pc.rover.review4.Review4Rig.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Review R4 (2026-12-02): the TX16S's ARM switch as DriveInput.radioTick reads it. Its rules: a switch found on must go
 * off first, an off-to-on flip arms (and GO follows by itself), off disarms. Each test here is a way round them; all
 * fail on rover-int 132c2488.
 */
class RadioArmSwitchReview4Test {
    final Review4Rig rig = new Review4Rig();

    /**
     * CONTROLS: LEARN AGAIN, the new ARM switch flipped to ARMED as the dialog asks (and left there), SAVE. The radio's
     * "seen off" and "was on" flags are the OLD switch's, so the new switch, found ON, counts as flipped on now: the rover
     * is armed by SAVE, and GO (MANUAL) follows by itself once it says ARMED. Found on, it must go off first.
     */
    @Test
    void savingANewAssignmentWithItsArmSwitchOnNeverArms() {
        rig.pollFor(100); // the radio drives by the old assignment, its ARM switch (axis 4) off
        assertFalse(rig.driving.drive().armOn());
        rig.radio = with(rig.radio, 5, 1f); // LEARN AGAIN: the ARM step found axis 5, flipped to ARMED and left there
        rig.pollFor(100);
        assertFalse(rig.driving.drive().armOn(), "the old assignment's switch is still off");
        rig.settings.radio(RadioControls.parse("steer=a0+;throttle=a2+;arm=a5+;speed=b3+;device=" + TX16S.name())); // SAVE
        RoverDriving.Out o = rig.poll();
        assertNotNull(o.frame());
        assertEquals(1000, o.frame()[ARM_CH], "a switch found on after SAVE must go off first: the frame's ARM stays low");
        assertFalse(rig.driving.drive().armOn());
        rig.says(state(true));
        rig.pollFor(50);
        assertEquals(0, rig.port.gos, "no GO by itself after SAVE");
    }

    /**
     * CONTROLS: LEARN with the assignment in use. Its ARM step has the pilot flip ARM to ARMED; learning ends at the last
     * step (before SAVE) and the radio drives again with the switch still on - counted as a fresh flip: ARM.
     */
    @Test
    void learningThatEndsWithTheArmSwitchOnNeverArms() {
        rig.pollFor(100);
        rig.driving.learning(true);
        rig.radio = with(rig.radio, 0, 1f); // STEERING: right
        rig.pollFor(200);
        rig.radio = with(rig.radio, 0, 0f);
        rig.radio = with(rig.radio, 2, 1f); // THROTTLE: up
        rig.pollFor(200);
        rig.radio = with(rig.radio, 2, 0f); // back to the centre (stop on a rover)
        rig.radio = with(rig.radio, 4, 1f); // ARM: flipped to ARMED, as asked
        rig.pollFor(200);
        rig.radio = button(rig.radio, 3, true); // MANUAL / SPEED: to SPEED, as asked
        rig.pollFor(1500); // the camera steps skipped
        rig.driving.learning(false); // the last step's NEXT
        RoverDriving.Out o = rig.poll();
        assertNotNull(o.frame());
        assertEquals(1000, o.frame()[ARM_CH], "the ARM switch left on by the learning is no new flip: ARM stays low");
        assertFalse(rig.driving.drive().armOn());
    }

    /**
     * A rover found ARMED (a reconnect within the Pi's 30 s, the PC restarted): the radio's switch, still on, is refused
     * ("switch ARM off first"). The pilot flips it OFF - and nothing is asked of the rover: DISARM goes only when this
     * PC's own ARM is on. The pad's View held and the screen's DISARM always ask SET_DISARM; the radio's switch must too.
     */
    @Test
    void theArmSwitchTurnedOffDisarmsARoverFoundArmed() {
        rig.says(state(true));
        rig.radio = with(rig.radio, 4, 1f); // on, as it was when the link went
        rig.pollFor(50);
        assertFalse(rig.driving.drive().armOn());
        rig.radio = with(rig.radio, 4, -1f); // the pilot: ARM off - disarm it
        rig.pollFor(50);
        assertTrue(rig.port.disarmAsked(), "the ARM switch turned off asks DISARM of an armed rover");
    }

    /**
     * Armed by the radio and driving; the radio's USB goes (the rover holds by its link-loss rule, still armed); the pilot
     * turns ARM off meanwhile; the radio is back. Its switch reads OFF, yet this PC's ARM stays on: the frames carry ARM
     * ON and no DISARM is asked - the rover stays armed against the pilot's switch (a speed-switch flip GOes again).
     */
    @Test
    void aRadioBackWithItsArmSwitchOffDoesNotKeepTheRoverArmed() {
        rig.pollFor(100);
        rig.radio = with(rig.radio, 4, 1f); // ARM
        rig.poll();
        assertTrue(rig.driving.drive().armOn());
        rig.says(state(true));
        rig.pollFor(50);
        assertEquals(java.util.List.of(RoverRules.MODE_MANUAL), rig.port.asked,
                "round 4: the switch's mode asked after the radio's ARM (no GO)");
        rig.port.mode = RoverRules.MODE_MANUAL;
        rig.pollFor(200);
        rig.radio = null; // the radio's USB lost
        rig.pollFor(800);
        rig.port.mode = RoverRules.MODE_HOLD; // the Pi held it; still armed
        rig.radio = with(tx16s(0, 0, 0, 0, -1f, -1f), 4, -1f); // back, the pilot has turned ARM off meanwhile
        RoverDriving.Out o = rig.poll();
        assertNotNull(o.frame());
        assertEquals(1000, o.frame()[ARM_CH], "the radio's switch says OFF: ARM low in the frame");
        assertFalse(rig.driving.drive().armOn());
    }
}
