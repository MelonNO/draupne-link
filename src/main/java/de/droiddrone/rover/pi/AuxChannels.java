package de.droiddrone.rover.pi;

/**
 * What every RC channel of the override frame says besides the pilot's two: steering on RCMAP_ROLL's channel and
 * throttle on RCMAP_THROTTLE's are the Pi's own; every other channel 1..18 comes from here (agent F: the lights, the
 * diff locks' and the gear's toggle channels, the mount). Asked for each channel of every frame the Pi sends (at least
 * 10 a second while unlocked), on the Pi's stick thread or the link's receive thread: quick, no blocking, no
 * exceptions.
 * <p>
 * {@link #LEAVE} (0) means "leave this channel alone": it goes out as MAVLink's ignore value, UINT16_MAX, never as 0 -
 * ArduRover 4.7 keeps a channel's LAST override value when 0 comes (measured: RC3 stayed at 1900 after a press), and a
 * value on a channel nobody owns can switch the rover's mode (the mode channel: HOLD to MANUAL in 0.43 s).
 * <p>
 * The pilot's stick frame never reaches these channels: a yaw or switch value above 1800 there would toggle a diff
 * lock on the rover's Lua script.
 */
@FunctionalInterface
public interface AuxChannels {
    /** "Leave this channel alone": sent as UINT16_MAX (MAVLink's ignore), never as 0. */
    int LEAVE = 0;
    /** The old name of {@link #LEAVE}; the same value. */
    int RELEASE = LEAVE;

    /** The default: the Pi defines nothing but steering and throttle. */
    AuxChannels LEAVE_ALL = rcChannel -> LEAVE;
    AuxChannels RELEASE_ALL = LEAVE_ALL;

    /**
     * @param rcChannel 1..18, never the steering's or the throttle's
     * @return the PWM in microseconds (clamped to 800..2200), or {@link #LEAVE}
     */
    int us(int rcChannel);
}
