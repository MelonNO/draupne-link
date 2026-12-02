package de.droiddrone.pc.rover;

import java.util.Set;

/**
 * What one poll of the pad means for the rover (PadMapper): stick values in microseconds, camera rates, the buttons'
 * acts pressed since the last poll (PadButtons' table) and how long Menu and View have been held. Plain values.
 *
 * @param steeringUs        1000..2000, exactly 1500 at rest
 * @param throttleUs        1000..2000, 1500 + 500 * (right trigger - left trigger), exactly 1500 with both released
 * @param triggersReleased  both triggers out (inside their dead zone)
 * @param yawRate           camera, -100..100, + right
 * @param pitchRate         camera, -100..100, + up
 * @param zoomRate          -100 (LB held), +100 (RB held), 0
 * @param acts              the acts whose button went down since the last poll (round 4: one table, PadButtons)
 * @param menuDown          Menu (Start) down now; menuHeldMs how long (0: not down)
 * @param viewPressed       View (Back) pressed since the last poll; viewDown down now; viewHeldMs how long
 * @param triggersUsable    both triggers have read released (at or near -1) since the pad (re)appeared - until then the
 *                          throttle is 1500 whatever they say (A2: some drivers report 0 until first used)
 */
public record PadReading(int steeringUs, int throttleUs, boolean triggersReleased, int yawRate, int pitchRate,
                         int zoomRate, Set<PadButtons.Act> acts, boolean menuPressed, boolean menuDown, long menuHeldMs,
                         boolean viewPressed, boolean viewDown, long viewHeldMs, boolean triggersUsable) {

    public PadReading {
        acts = acts == null || acts.isEmpty() ? Set.of() : Set.copyOf(acts);
    }

    /** This act's button went down since the last poll. */
    public boolean pressed(PadButtons.Act a) {
        return acts.contains(a);
    }

    public boolean lookForward() {
        return pressed(PadButtons.Act.CAM_FORWARD);
    }

    public boolean lights() {
        return pressed(PadButtons.Act.LIGHTS);
    }

    public boolean frontDiff() {
        return pressed(PadButtons.Act.FRONT_DIFF);
    }

    public boolean rearDiff() {
        return pressed(PadButtons.Act.REAR_DIFF);
    }

    /** MANUAL / SPEED (asked only with the sticks at rest). */
    public boolean speedToggle() {
        return pressed(PadButtons.Act.DRIVE_MODE);
    }

    /** The camera is asked to move (any rate not zero). */
    public boolean aiming() {
        return yawRate != 0 || pitchRate != 0 || zoomRate != 0;
    }
}
