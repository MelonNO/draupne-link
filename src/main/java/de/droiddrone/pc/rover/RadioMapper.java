package de.droiddrone.pc.rover;

import de.droiddrone.pc.Joystick;
import de.droiddrone.rover.RoverRules;

/**
 * The radio's state as the rover's reading, by the pilot's assignment ({@link RadioControls}). Throttle on a radio
 * stick that does not spring back: the centre is stop, up forward, down reverse - and the stick must have been seen
 * at the centre (since the radio (re)appeared) before it can drive, as the pad's triggers must have been seen released.
 * Until then the throttle reads the centre and nothing arms or goes. Not thread-safe: the joystick thread only.
 */
public final class RadioMapper {
    /** The steering stick reads centre inside this (a radio's sticks rest within a percent or two). */
    public static final float STEER_DEAD = 0.03f;
    /** The throttle stick counts as at the centre (stopped) inside this, and is seen there to start. */
    public static final float THROTTLE_CENTRE = 0.05f;
    /** The camera stick and zoom: dead zone. */
    public static final float AIM_DEAD = 0.10f;

    /** What one poll of the radio means for the rover. */
    public record Reading(int steeringUs, int throttleUs, boolean throttleUsable, boolean throttleCentred, boolean armSwitch,
                          int speedSwitch, int yawRate, int pitchRate, int zoomRate) {
        /** speedSwitch: -1 no such switch, 0 MANUAL, 1 SPEED. */
        public static final int NO_SWITCH = -1, MANUAL = 0, SPEED = 1;
    }

    private boolean throttleSeenCentre;

    /** The reading of this state by these controls (complete ones; the caller checks). */
    public Reading next(Joystick.State s, RadioControls c) {
        float steer = PadMapper.dead(c.steer().value(s), STEER_DEAD);
        float throttle = c.throttle().value(s);
        boolean centred = Math.abs(throttle) <= THROTTLE_CENTRE;
        if (centred) throttleSeenCentre = true;
        float t = PadMapper.dead(throttle, THROTTLE_CENTRE);
        int throttleUs = throttleSeenCentre ? PadMapper.toUs(t) : RoverRules.NEUTRAL_US;
        boolean arm = c.arm() != null && c.arm().on(s);
        int speed = c.speed() == null ? Reading.NO_SWITCH : c.speed().on(s) ? Reading.SPEED : Reading.MANUAL;
        int yaw = c.yaw() == null ? 0 : rate(c.yaw().value(s));
        int pitch = c.pitch() == null ? 0 : rate(c.pitch().value(s));
        int zoom = c.zoom() == null ? 0 : rate(c.zoom().value(s));
        return new Reading(PadMapper.toUs(steer), throttleUs, throttleSeenCentre, centred, arm, speed, yaw, pitch, zoom);
    }

    /** The radio went away: its throttle is trusted again only once seen at the centre. */
    public void lost() {
        throttleSeenCentre = false;
    }

    static int rate(float v) {
        return Math.round(100f * PadMapper.dead(v, AIM_DEAD));
    }
}
