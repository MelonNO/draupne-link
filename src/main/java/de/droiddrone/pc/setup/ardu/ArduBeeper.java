package de.droiddrone.pc.setup.ardu;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 2026-12-01 (Q-81, the pilot: "switch"; F-177): a beeper for an ArduPilot drone, to find one in the grass, with no phone
 * release. ArduPilot has no BEEPER mode (Betaflight's AUX14 is its RC18, past its 16 channels); it has the Lost Copter
 * Sound switch (RCx_OPTION 30, LOST_VEHICLE_SOUND): high plays the lost-vehicle tune. Drone setup's SETTINGS puts it on a
 * free AUX - the highest one ArduPilot's switches reach (AUX12 = RC16) that nothing else uses - and the PC's BEEPER
 * button moves that AUX in the stick frames (RcSession.setArduBeeper), as it moves AUX14 for Betaflight.
 * <p>
 * Free: not this PC's ARM or mode switch, no switch of this PC's radio mapping or of its other uses (PREARM, GPS rescue,
 * the fleet's buttons), and on the board RCx_OPTION 0 there (or already 30). One beeper: the sound on any other channel
 * is taken off. The tune comes from the board's buzzer (NTF_BUZZ_TYPES); not tried on a real drone.
 */
public final class ArduBeeper {
    /** ArduPilot's Lost Copter Sound switch function (RC_Channel::AUX_FUNC::LOST_VEHICLE_SOUND). */
    public static final int RC_OPTION_LOST_VEHICLE_SOUND = 30;
    /** ArduPilot's switches reach RC16: AUX12 (frame channel 4 + AUX). */
    public static final int MAX_AUX = 12;

    private ArduBeeper() {
    }

    /**
     * The AUX for the beeper on this board: where it has the sound now, if that AUX is free; else the highest free one
     * whose RCx_OPTION is 0. 0: none free (not set).
     * @param taken AUX numbers this PC uses (its ARM, its mode switch, its radio's switches)
     * @param now   the board's parameters
     */
    public static int aux(Set<Integer> taken, Map<String, Float> now) {
        for (int n = MAX_AUX; n >= 1; n--) if (!taken.contains(n) && option(now, n) == RC_OPTION_LOST_VEHICLE_SOUND) return n;
        for (int n = MAX_AUX; n >= 1; n--) if (!taken.contains(n) && option(now, n) == 0) return n;
        return 0;
    }

    /** RCx_OPTION of this AUX's channel, -1 when the board has none. */
    private static int option(Map<String, Float> now, int aux) {
        Float o = now.get("RC" + (4 + aux) + "_OPTION");
        return o == null ? -1 : Math.round(o);
    }

    /**
     * What SETTINGS writes for it: the sound on this AUX (0: on none), and off on every other channel - one BEEPER, the
     * button's; never ARM's channel (the plan puts ARM there).
     */
    public static Map<String, ArduPlan.Wanted> wanted(int aux, int armAux, Map<String, Float> now) {
        Map<String, ArduPlan.Wanted> w = new LinkedHashMap<>();
        for (int ch = 1; ch <= 4 + MAX_AUX; ch++) {
            if (aux > 0 && ch == 4 + aux || ch == 4 + armAux) continue;
            Float o = now.get("RC" + ch + "_OPTION");
            if (o != null && Math.round(o) == RC_OPTION_LOST_VEHICLE_SOUND) w.put("RC" + ch + "_OPTION", new ArduPlan.Wanted(0, "old BEEPER switch off"));
        }
        if (aux > 0) w.put("RC" + (4 + aux) + "_OPTION", new ArduPlan.Wanted(RC_OPTION_LOST_VEHICLE_SOUND, "BEEPER on AUX" + aux + " (Lost Copter Sound)"));
        return w;
    }

    /** The board has the sound on this AUX now. */
    public static boolean onBoard(int aux, Map<String, Float> now) {
        return aux >= 1 && aux <= MAX_AUX && option(now, aux) == RC_OPTION_LOST_VEHICLE_SOUND;
    }

    /** SETTINGS' line with the switches: "Switches: ARM AUX1, modes AUX2, BEEPER AUX12 (the BEEPER button)". */
    public static String line(int armAux, int modeAux, int beeperAux) {
        return "Switches: ARM AUX" + armAux + ", modes AUX" + modeAux + ", "
                + (beeperAux > 0 ? "BEEPER AUX" + beeperAux + " (the BEEPER button)" : "BEEPER not set: no free AUX up to AUX" + MAX_AUX);
    }

    /**
     * The AUX numbers this PC's radio and its switches use (up to AUX12): every AUX its mapping drives, ARM, the mode
     * switch, PREARM, GPS rescue and the fleet's buttons (ModeSwitch.purposes) - the beeper goes on none of them.
     */
    public static Set<Integer> takenOnThisPc(de.droiddrone.pc.PcConfig config) {
        Set<Integer> t = new HashSet<>();
        String[] specs = config.getChannelSpecs();
        for (int n = 1; n <= MAX_AUX; n++) if (3 + n < specs.length && specs[3 + n] != null) t.add(n);
        de.droiddrone.pc.setup.ModeSwitch.Purpose[] p = de.droiddrone.pc.setup.ModeSwitch.purposes(config);
        for (int i = 0; i < p.length; i++) if (p[i] != null) t.add(i + 1);
        t.add(de.droiddrone.pc.setup.ModeSwitch.parseArmAux(config.getString(de.droiddrone.pc.setup.ModeSwitch.ARM_KEY)));
        t.add(de.droiddrone.pc.setup.ModeSwitch.parsePrearmAux(config.getString(de.droiddrone.pc.setup.ModeSwitch.PREARM_KEY)));
        // the rescue switch sends RTL to an ArduPilot drone whether or not Betaflight's failsafe is GPS rescue (MainWindow)
        t.add(de.droiddrone.pc.setup.ModeSwitch.parseRescueAux(config.getString(de.droiddrone.pc.setup.ModeSwitch.RESCUE_KEY)));
        de.droiddrone.pc.setup.ModeSwitch modes = de.droiddrone.pc.setup.ModeSwitch.parse(config.getString(de.droiddrone.pc.setup.ModeSwitch.KEY));
        if (modes != null) t.add(modes.aux());
        if (de.droiddrone.pc.FleetSwitches.onRadio(config)) {
            t.add(de.droiddrone.pc.FleetSwitches.aux(config.getString(de.droiddrone.pc.FleetSwitches.DISCARD_LEAD_KEY),
                    de.droiddrone.pc.FleetSwitches.DEFAULT_DISCARD_LEAD_AUX));
            t.add(de.droiddrone.pc.FleetSwitches.aux(config.getString(de.droiddrone.pc.FleetSwitches.CALL_RESERVE_KEY),
                    de.droiddrone.pc.FleetSwitches.DEFAULT_CALL_RESERVE_AUX));
        }
        t.remove(0); // "leave as it is" / off
        return t;
    }
}
