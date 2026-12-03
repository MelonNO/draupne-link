package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.RoverDriving;

import java.awt.Color;

/**
 * The controller card's lines by the vehicle's kind (round 7 night, the rover walk: a disarmed rover's card said the
 * drone's "FC: READY TO ARM - ARM SWITCH NOT READ" in amber). The arm switch read there is the Drone setup's (RcSession's
 * armSwitch: never one for a rover, whose ARM gate is its own channel); a rover is armed by the controller that drives
 * it - the pad's Menu held (as the OSD's NOT ARMED hint says), the keys' Enter held, the radio's learnt ARM switch. A
 * drone's lines are as they were.
 */
final class RoverCardWords {
    private RoverCardWords() {
    }

    /**
     * The FC line of a disarmed vehicle with nothing blocking its arming.
     * @param armSwitchUnread the drone's: no arm switch read from Drone setup
     * @param rover           a rover is connected from here
     * @param use             the controller driving the rover (null: not decided yet)
     */
    static String readyToArm(boolean armSwitchUnread, boolean rover, RoverDriving.Use use) {
        if (!rover) return MainWindow.readyToArmText(armSwitchUnread);
        if (use == null) return "FC: DISARMED";
        return "FC: DISARMED - " + switch (use) { // the OSD's NOT ARMED hint (RoverDriveOsd.hintWords), in the card's capitals
            case PAD -> "HOLD MENU TO ARM";
            case KEYS -> "HOLD ENTER TO ARM";
            case RADIO -> "SWITCH ARM ON";
        };
    }

    /** That line's colour: amber only for a drone whose arm switch was not read; green otherwise. */
    static Color readyToArmColour(boolean armSwitchUnread, boolean rover) {
        return armSwitchUnread && !rover ? Theme.WARN : Theme.OK;
    }

    /** No controller at all: a drone's radio, or a rover's pad or radio. */
    static String noController(boolean rover) {
        return rover ? "NO CONTROLLER - PLUG IN THE PAD OR RADIO" : "NO CONTROLLER - PLUG IN THE RADIO (USB)";
    }
}
