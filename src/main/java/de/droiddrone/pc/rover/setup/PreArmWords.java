package de.droiddrone.pc.rover.setup;

import java.util.Locale;

/**
 * "Set up a new rover", CALIBRATE's PRE-ARM CHECK (round 8): what to do about each refusal a factory-new Pixhawk 6X's
 * ArduRover gives, in one short line beside ArduRover's own text. The texts are ArduRover 4.7's ("PreArm: ..." and
 * "Arm: ..."); what is not known here gets no line. Plain words, no Swing.
 */
public final class PreArmWords {
    private PreArmWords() {
    }

    /** The next step for this refusal, or null when there is none to give. */
    public static String advice(String text) {
        if (text == null) return null;
        String t = text.toLowerCase(Locale.ROOT);
        if (!t.startsWith("prearm") && !t.startsWith("arm")) return null;
        if (t.contains("radio failsafe")) return "No sticks yet: normal until the Pi sends them.";
        if (t.contains("not initialised") || t.contains("not initialized")) return "Wait: ArduRover is still starting.";
        if (t.contains("battery") && (t.contains("failsafe") || t.contains("low") || t.contains("minimum"))) {
            return "The pack is low (below 3.2 V a cell): charge it. ArduRover refuses to arm until then.";
        }
        if (t.contains("accel") && t.contains("calibrat")) return "LEVEL: the rover still, on flat ground.";
        if (t.contains("inconsistent")) return "Wait a minute with the rover still: it clears by itself.";
        if (t.contains("compass") || t.contains("mag field") || t.contains("mag ")) return "COMPASS BY HEADING outdoors, or COMPASS OFF FOR NOW.";
        if (t.contains("requires reboot") || t.contains("reboot required")) return "RESTART PIXHAWK (SETTINGS).";
        if (t.contains("mount") || t.contains("gimbal")) return "The gimbal does not answer: its cable, and GIMBAL ON SERIAL on SETTINGS (TELEM1 = 1).";
        if (t.contains("safety switch")) return "SETTINGS writes BRD_SAFETY_DEFLT 0: RESTART PIXHAWK.";
        if (t.contains("logging") || t.contains("sd card")) return "A microSD card in the Pixhawk: logs and the switch script live on it.";
        if (t.contains("battery")) return "The battery plugged in, and POWER MODULE on SETTINGS right.";
        if (t.contains("not neutral")) return "A stick off centre: steering and throttle at 1500.";
        if (t.contains("position estimate") || t.contains("not armable")) return "Arm in MANUAL or HOLD only.";
        return null;
    }
}
