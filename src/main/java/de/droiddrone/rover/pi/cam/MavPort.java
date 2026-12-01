package de.droiddrone.rover.pi.cam;

import com.MAVLink.Messages.MAVLinkMessage;
import com.MAVLink.common.msg_command_long;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * The Pi program's way to the Pixhawk, as the camera and gimbal side needs it. The Pi's FcLink implements it; the
 * tests use a fake.
 *
 * <p>Plain Java, no AWT: the Pi program is headless.
 */
public interface MavPort {
    /**
     * One message to the Pixhawk, fire and forget. The port fills in this side's sysid / compid and the sequence and
     * frames it as MAVLink 2 when {@link MAVLinkMessage#isMavlink2} is set (needed for ids above 255, e.g. 287
     * GIMBAL_MANAGER_SET_PITCHYAW). Called on the control thread: must not block for more than a serial write.
     */
    void send(MAVLinkMessage m);

    /**
     * A COMMAND_LONG to the Pixhawk (targets and fields as given; sysid / compid / framing as {@link #send}). The
     * port matches the COMMAND_ACK by its command number, retries as it sees fit and completes the future with the
     * MAV_RESULT, or -1 when no answer came. Never blocks the caller. Retries should stop within about a second: a
     * late look-forward retry would pull the camera back after the pilot has started to turn it.
     */
    CompletableFuture<Integer> command(msg_command_long cmd);

    /** Every message with this id from the Pixhawk, on the port's receive thread. */
    void on(int msgId, Consumer<MAVLinkMessage> listener);
}
