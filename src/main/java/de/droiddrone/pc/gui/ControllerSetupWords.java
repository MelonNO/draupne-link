package de.droiddrone.pc.gui;

import de.droiddrone.pc.Joystick;
import de.droiddrone.pc.rover.RadioControls;
import de.droiddrone.pc.rover.RoverDriving;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Round 10 (the pilot: "Remove the controller UI from the bottom of the main screen, create an item called 'set up the
 * controller'"): the words and rules of SETUP > Set up the controller, without Swing. The choice is kept under today's
 * keys - the radio's name ({@code joystick}, which JoystickService reads at the start) and the rover's AUTO / PAD /
 * RADIO ({@link RoverDriving#PICK_KEY}, read at each connect). The locks say what CALIBRATE said on the old controller
 * card.
 */
final class ControllerSetupWords {
    private ControllerSetupWords() {
    }

    static final String AUTO = "AUTO";

    enum Kind { PAD, RADIO }

    /** A row of the list: AUTO (device null) or a controller Windows sees, by its name. */
    record Choice(String key, Joystick.Info device, Kind kind, boolean inUse) {
        String label() {
            if (device == null) return AUTO;
            return key.toUpperCase(Locale.ROOT) + " - " + kind + (inUse ? " - IN USE" : "");
        }
    }

    /** Why a button is locked: its title and the line under it. */
    record Lock(String title, String reason) {
    }

    /** A pad (Xbox-style) or a radio, by its name (as the calibrations tell them apart). */
    static Kind kindOf(Joystick.Info d) {
        return d != null && PadView.looksLikePad(d.name()) ? Kind.PAD : Kind.RADIO;
    }

    /** AUTO first, then every controller Windows sees, in its order; the one read now marked. */
    static List<Choice> choices(List<Joystick.Info> seen, Joystick.Info inUse) {
        List<Choice> out = new ArrayList<>();
        out.add(new Choice(AUTO, null, null, false));
        if (seen != null) for (Joystick.Info d : seen) out.add(new Choice(d.name(), d, kindOf(d), inUse != null && d.sameDevice(inUse)));
        return out;
    }

    /** The row shown chosen: AUTO while the rover's choice is AUTO (or never set), else the controller kept by name. */
    static String chosenKey(String savedJoystick, String savedPick) {
        if (RoverDriving.Pick.parse(savedPick) == RoverDriving.Pick.AUTO) return AUTO;
        return savedJoystick == null || savedJoystick.isBlank() ? AUTO : savedJoystick;
    }

    /** The first radio among these (no pad), or null. */
    static Joystick.Info firstRadio(List<Joystick.Info> seen) {
        if (seen != null) for (Joystick.Info d : seen) if (kindOf(d) == Kind.RADIO) return d;
        return null;
    }

    /**
     * What a choice keeps. AUTO: the rover as today's rule (the pad when there, else the radio), a drone the radio
     * plugged in (none: the radio's choice stays). A controller: it, for a drone and for a rover.
     */
    static Map<String, String> stores(Choice c, List<Joystick.Info> seen) {
        Map<String, String> out = new LinkedHashMap<>();
        if (c.device() == null) {
            out.put(RoverDriving.PICK_KEY, RoverDriving.Pick.AUTO.name());
            Joystick.Info radio = firstRadio(seen);
            if (radio != null) out.put(MainWindow.JOYSTICK_KEY, radio.name());
            return out;
        }
        out.put(RoverDriving.PICK_KEY, c.kind() == Kind.PAD ? RoverDriving.Pick.PAD.name() : RoverDriving.Pick.RADIO.name());
        out.put(MainWindow.JOYSTICK_KEY, c.device().name());
        return out;
    }

    /** The device JoystickService reads from the choice on (null: unchanged). */
    static Joystick.Info selects(Choice c, List<Joystick.Info> seen) {
        return c.device() != null ? c.device() : firstRadio(seen);
    }

    /** The list: locked while connected (the old card's list was). */
    static Lock selectLock(boolean connected, String endButton) {
        return connected ? new Lock("LOCKED", "Locked while connected: " + endButton + " first") : null;
    }

    /** CALIBRATE FOR A DRONE: as CALIBRATE was - never while connected, never with no controller. */
    static Lock droneLock(boolean connected, String endButton, boolean controller) {
        if (connected) return new Lock("CALIBRATE IS LOCKED", "Connected: " + endButton + " first. No sticks may reach the drone while calibrating.");
        if (!controller) return new Lock("NO CONTROLLER", "Plug the radio in by USB, choose 'USB Joystick (HID)' on it, then CALIBRATE again.");
        return null;
    }

    /**
     * CALIBRATE FOR A ROVER: as CALIBRATE's ROVER was - with no link this PC's controller; connected, only on a rover
     * known disarmed (on that connection's driving); never while a drone is connected.
     */
    static Lock roverLock(boolean connected, boolean roverLinked, boolean roverDisarmed, boolean controller) {
        if (connected && !roverLinked) return new Lock("CALIBRATE IS LOCKED", RoverCalibration.DRONE_NOT_ROVER);
        if (connected && !roverDisarmed) return new Lock("DISARM FIRST", "The rover is armed (or not heard): disarm it, then CALIBRATE FOR A ROVER.");
        if (!controller) return new Lock("NO CONTROLLER", "Plug in the pad or the radio by USB, then CALIBRATE again.");
        return null;
    }

    static String plugged(boolean present) {
        return present ? "PLUGGED IN" : "NOT PLUGGED IN";
    }

    static String droneState(boolean mappingValid, boolean calibrated) {
        return !mappingValid ? "DRONE: MAPPING INVALID" : calibrated ? "DRONE: CALIBRATED" : "DRONE: NOT CALIBRATED";
    }

    static String roverState(boolean calibrated) {
        return calibrated ? "ROVER: CALIBRATED" : "ROVER: NOT CALIBRATED";
    }

    // ------------------------------------------------------------------ the LINK card's line (the card's warnings)

    /** A line and its colour. */
    record Line(String text, java.awt.Color colour) {
    }

    /**
     * What the LINK card's controller line is made of.
     * @param rover           the vehicle chosen or connected is a rover
     * @param controller      a controller is plugged in and read
     * @param otherDrives     the keys drive instead (a rover's KEYS, DEMO's keys)
     * @param connected       connected from here
     * @param osdShown        the OSD is on (F2 off: its warnings are not seen)
     * @param rcWaiting       what the sticks wait for while connected and not live (null: live, or not connected)
     * @param blockers        what blocks the drone's arming, the OSD's names (null: nothing)
     * @param armSwitchUnread the drone's arm switch was not read by Drone setup
     * @param armed           the vehicle reports armed
     */
    record LinkState(boolean rover, boolean controller, boolean otherDrives, boolean mappingValid, boolean calibrated,
                     boolean connected, boolean osdShown, String rcWaiting, String blockers, boolean armSwitchUnread, boolean armed) {
        LinkState rover(boolean r) {
            return new LinkState(r, controller, otherDrives, mappingValid, calibrated, connected, osdShown, rcWaiting, blockers, armSwitchUnread, armed);
        }

        LinkState controller(boolean c) {
            return new LinkState(rover, c, otherDrives, mappingValid, calibrated, connected, osdShown, rcWaiting, blockers, armSwitchUnread, armed);
        }

        LinkState otherDrives(boolean o) {
            return new LinkState(rover, controller, o, mappingValid, calibrated, connected, osdShown, rcWaiting, blockers, armSwitchUnread, armed);
        }

        LinkState mapping(boolean valid, boolean cal) {
            return new LinkState(rover, controller, otherDrives, valid, cal, connected, osdShown, rcWaiting, blockers, armSwitchUnread, armed);
        }

        LinkState osd(boolean shown) {
            return new LinkState(rover, controller, otherDrives, mappingValid, calibrated, connected, shown, rcWaiting, blockers, armSwitchUnread, armed);
        }

        LinkState connected(boolean c, String waiting, String block, boolean unread, boolean isArmed) {
            return new LinkState(rover, controller, otherDrives, mappingValid, calibrated, c, osdShown, waiting, block, unread, isArmed);
        }
    }

    /** No controller at all: a drone's radio, or a rover's pad or radio (the old card's words). */
    static String noController(boolean rover) {
        return rover ? "NO CONTROLLER - PLUG IN THE PAD OR RADIO" : "NO CONTROLLER - PLUG IN THE RADIO (USB)";
    }

    /**
     * The LINK card's one controller line, or null when nothing is wrong: no controller; a drone's mapping invalid or not
     * calibrated; and with the OSD off while connected, the drone's warnings the OSD would show (sticks off, arming
     * blocked, arm switch not read - by the OSD's own rules), a rover's sticks off.
     */
    static Line linkLine(LinkState s) {
        if (!s.controller() && !s.otherDrives()) return new Line(noController(s.rover()), Theme.BAD);
        if (!s.rover() && !s.mappingValid()) return new Line("MAPPING INVALID - SET UP THE CONTROLLER", Theme.BAD);
        if (!s.rover() && !s.calibrated()) return new Line("NOT CALIBRATED - SET UP THE CONTROLLER", Theme.WARN);
        if (!s.connected() || s.osdShown()) return null;
        if (s.rcWaiting() != null) return new Line(OsdRenderer.rcOffText(s.rcWaiting()), Theme.WARN);
        if (s.rover() || s.armed()) return null;
        if (s.blockers() != null && !s.blockers().isBlank()) return new Line("ARMING BLOCKED: " + s.blockers(), Theme.WARN);
        if (s.armSwitchUnread()) return new Line("ARM SWITCH NOT READ - RUN DRONE SETUP", Theme.WARN);
        return null;
    }

    /** Calibrated for a rover: a pad's learnt calibration or its own layout, a radio's complete controls made on it. */
    static boolean roverCalibrated(Joystick.Info d, Function<String, String> settings) {
        if (d == null) return false;
        if (kindOf(d) == Kind.PAD) {
            String learnt = settings.apply(de.droiddrone.pc.rover.PadCalibrationWizard.KEY);
            String layout = settings.apply(de.droiddrone.pc.rover.PadLayout.key(d)); // round 10: this pad's own layout (builder C1)
            return learnt != null && !learnt.isBlank() || layout != null && !layout.isBlank();
        }
        RadioControls r = RadioControls.parse(settings.apply(RadioControls.KEY));
        return r.complete() && r.matches(d);
    }
}
