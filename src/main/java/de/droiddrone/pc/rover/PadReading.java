package de.droiddrone.pc.rover;

/**
 * What one poll of the pad means for the rover (PadMapper): stick values in microseconds, camera rates, button presses
 * since the last poll and how long the hold buttons have been held. Plain values.
 *
 * @param steeringUs        1000..2000, exactly 1500 at rest
 * @param throttleUs        1000..2000, 1500 + 500 * (right trigger - left trigger), exactly 1500 with both released
 * @param triggersReleased  both triggers out (inside their dead zone)
 * @param yawRate           camera, -100..100, + right
 * @param pitchRate         camera, -100..100, + up
 * @param zoomRate          -100 (LB held), +100 (RB held), 0
 * @param lookForward       right-stick click pressed since the last poll
 * @param lights            A pressed since the last poll
 * @param rearDiff          B pressed
 * @param frontDiff         X pressed
 * @param gear              Y pressed
 * @param menuDown          Menu (Start) down now; menuHeldMs how long (0: not down)
 * @param viewPressed       View (Back) pressed since the last poll; viewDown down now; viewHeldMs how long
 * @param triggersUsable    both triggers have read released (at or near -1) since the pad (re)appeared - until then the
 *                          throttle is 1500 whatever they say (A2: some drivers report 0 until first used)
 * @param speedToggle       D-pad up pressed since the last poll: MANUAL / SPEED (asked only with the sticks at rest)
 */
public record PadReading(int steeringUs, int throttleUs, boolean triggersReleased, int yawRate, int pitchRate,
                         int zoomRate, boolean lookForward, boolean lights, boolean rearDiff, boolean frontDiff,
                         boolean gear, boolean menuPressed, boolean menuDown, long menuHeldMs, boolean viewPressed,
                         boolean viewDown, long viewHeldMs, boolean triggersUsable, boolean speedToggle) {

    /** The same poll without the face buttons and the D-pad's acts (the pad menu has them: round 3). */
    public PadReading withoutMenuButtons() {
        return new PadReading(steeringUs, throttleUs, triggersReleased, yawRate, pitchRate, zoomRate, lookForward, false, false,
                false, false, menuPressed, menuDown, menuHeldMs, viewPressed, viewDown, viewHeldMs, triggersUsable, false);
    }

    /** The camera is asked to move (any rate not zero). */
    public boolean aiming() {
        return yawRate != 0 || pitchRate != 0 || zoomRate != 0;
    }
}
