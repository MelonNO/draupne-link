package de.droiddrone.rover.pi;

/**
 * What every RC channel of the override frame says besides the pilot's two: steering on RCMAP_ROLL's channel and
 * throttle on RCMAP_THROTTLE's are the Pi's own; every other channel 1..18 comes from here (agent F: the lights, the
 * diff locks' and the gear's toggle channels, the mount). Asked for each channel of every frame the Pi sends (at least
 * 10 a second while unlocked), on the stick thread or the Pi's tick thread: quick, no blocking, no exceptions.
 * <p>
 * The pilot's stick frame never reaches these channels: a yaw or switch value above 1800 there would toggle a diff
 * lock on the rover's Lua script.
 */
@FunctionalInterface
public interface AuxChannels {
    /** "Release this channel back to the RC radio" (MAVLink: 0 in channels 1-8, UINT16_MAX-1 in 9-18). */
    int RELEASE = 0;

    /** The default: every other channel released - the Pi defines nothing but steering and throttle. */
    AuxChannels RELEASE_ALL = rcChannel -> RELEASE;

    /**
     * @param rcChannel 1..18, never the steering's or the throttle's
     * @return the PWM in microseconds (800..2200), or {@link #RELEASE}
     */
    int us(int rcChannel);
}
