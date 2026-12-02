package de.droiddrone.pc.rover.setup;

import java.util.Locale;

/**
 * Which Pixhawk output drives what on one rover (1-based, as SERVOn_ and SERVO_OUTPUT_RAW count them). The setup's
 * plan takes it as an input: the real rover has its throttle on output 2, ArduPilot's simulator only drives its model
 * from output 3 (docs/rover/SITL-FINDINGS.md, "The simulator"), so the two are planned alike from their own maps.
 * <p>
 * The RC channels the Pi drives the switches with are not part of the map: they are the Pi's (OutputsConfig) and the
 * switch script's - front diff RC3, rear diff RC4, lights RC5 ({@link RoverPlan}). Round 4 (the pilot, 2 Dec): the gear
 * servo is removed - output 6 and channel 6 are unused.
 */
public record RoverOutputs(int steering, int throttle, int frontDiff, int rearDiff, int lights) {
    /** The real rover (the pilot's wiring): 1 steering, 2 throttle, 3 front diff, 4 rear diff, 5 lights; 6 unused. */
    public static final RoverOutputs REAL = new RoverOutputs(1, 2, 3, 4, 5);
    /**
     * ArduRover's simulator: its rover model steers from output 1 and drives from output 3 only, so the throttle is on 3
     * and the front diff moves to output 9; the rest as the real rover.
     */
    public static final RoverOutputs SIMULATOR = new RoverOutputs(1, 3, 9, 4, 5);

    public static final int MAX_OUTPUT = 16;

    public RoverOutputs {
        int[] all = {steering, throttle, frontDiff, rearDiff, lights};
        for (int i = 0; i < all.length; i++) {
            if (all[i] < 1 || all[i] > MAX_OUTPUT) throw new IllegalArgumentException("output " + all[i] + ": 1 to " + MAX_OUTPUT);
            for (int j = 0; j < i; j++) {
                if (all[i] == all[j]) throw new IllegalArgumentException("output " + all[i] + " named twice");
            }
        }
    }

    /** Every output this map uses. */
    public int[] all() {
        return new int[]{steering, throttle, frontDiff, rearDiff, lights};
    }

    /** This output is one of the map's. */
    public boolean uses(int output) {
        for (int o : all()) if (o == output) return true;
        return false;
    }

    /** "1 steering, 2 throttle, 3 front diff, 4 rear diff, 5 lights" (in output order). */
    public String describe() {
        String[] name = new String[MAX_OUTPUT + 1];
        name[steering] = "steering";
        name[throttle] = "throttle";
        name[frontDiff] = "front diff";
        name[rearDiff] = "rear diff";
        name[lights] = "lights";
        StringBuilder sb = new StringBuilder();
        for (int o = 1; o <= MAX_OUTPUT; o++) {
            if (name[o] == null) continue;
            if (sb.length() > 0) sb.append(", ");
            sb.append(String.format(Locale.ROOT, "%d %s", o, name[o]));
        }
        return sb.toString();
    }
}
