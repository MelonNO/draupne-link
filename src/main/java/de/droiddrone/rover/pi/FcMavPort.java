package de.droiddrone.rover.pi;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.Messages.MAVLinkMessage;
import com.MAVLink.common.msg_command_ack;
import com.MAVLink.common.msg_command_long;
import de.droiddrone.rover.pi.cam.MavPort;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * The camera part's way to the Pixhawk (GimbalControl's MavPort) over the Pi's FcLink: every message through FcLink's
 * choke point - the lock refuses the gimbal's moves and zoom like any other moving message (locked = not sent), reads
 * pass. A command's future completes with the COMMAND_ACK's result, or -1 when none came within {@link #ACK_MS} or the
 * command was not sent (locked, no wire). No retries: a late look-forward would pull the camera back.
 */
public final class FcMavPort implements MavPort, AutoCloseable {
    static final long ACK_MS = 1000;
    private final FcLink fc;
    private final ScheduledExecutorService timeouts = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "roverMavPortTimeouts");
        t.setDaemon(true);
        return t;
    });

    public FcMavPort(FcLink fc) {
        this.fc = fc;
    }

    @Override
    public void send(MAVLinkMessage m) {
        if (m == null) return;
        m.isMavlink2 = true;
        fc.send(m.pack());
    }

    @Override
    public CompletableFuture<Integer> command(msg_command_long cmd) {
        CompletableFuture<Integer> f = new CompletableFuture<>();
        if (cmd == null) {
            f.complete(-1);
            return f;
        }
        int command = cmd.command;
        Consumer<MAVLinkPacket> ack = p -> {
            msg_command_ack a = new msg_command_ack(p);
            if (a.command == command && a.result != FcPort.RESULT_IN_PROGRESS) f.complete((int) a.result);
        };
        fc.onMessage(msg_command_ack.MAVLINK_MSG_ID_COMMAND_ACK, ack);
        f.whenComplete((r, e) -> fc.removeListener(msg_command_ack.MAVLINK_MSG_ID_COMMAND_ACK, ack));
        cmd.isMavlink2 = true;
        if (!fc.send(cmd.pack())) {
            f.complete(-1);
            return f;
        }
        try {
            timeouts.schedule(() -> f.complete(-1), ACK_MS, TimeUnit.MILLISECONDS);
        } catch (RuntimeException e) {
            f.complete(-1);
        }
        return f;
    }

    @Override
    public void on(int msgId, Consumer<MAVLinkMessage> listener) {
        if (listener == null) return;
        fc.onMessage(msgId, p -> {
            MAVLinkMessage m = p.unpack();
            if (m != null) listener.accept(m);
        });
    }

    @Override
    public void close() {
        timeouts.shutdownNow();
    }
}
