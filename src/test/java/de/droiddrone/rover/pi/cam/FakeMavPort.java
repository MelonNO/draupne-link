package de.droiddrone.rover.pi.cam;

import com.MAVLink.Messages.MAVLinkMessage;
import com.MAVLink.common.msg_command_long;
import com.MAVLink.common.msg_gimbal_manager_set_pitchyaw;
import com.MAVLink.enums.MAV_CMD;
import com.MAVLink.enums.MAV_RESULT;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** A Pixhawk that records what it is sent and answers every command with {@link #result}. */
final class FakeMavPort implements MavPort {
    final List<MAVLinkMessage> sent = new ArrayList<>();
    final List<msg_command_long> commands = new ArrayList<>();
    private final Map<Integer, List<Consumer<MAVLinkMessage>>> listeners = new HashMap<>();
    volatile int result = MAV_RESULT.MAV_RESULT_ACCEPTED;

    @Override
    public synchronized void send(MAVLinkMessage m) {
        sent.add(m);
    }

    @Override
    public synchronized CompletableFuture<Integer> command(msg_command_long cmd) {
        commands.add(cmd);
        return CompletableFuture.completedFuture(result);
    }

    @Override
    public synchronized void on(int msgId, Consumer<MAVLinkMessage> listener) {
        listeners.computeIfAbsent(msgId, k -> new ArrayList<>()).add(listener);
    }

    void deliver(MAVLinkMessage m) {
        List<Consumer<MAVLinkMessage>> l;
        synchronized (this) {
            l = new ArrayList<>(listeners.getOrDefault(m.msgid, List.of()));
        }
        l.forEach(c -> c.accept(m));
    }

    synchronized List<msg_gimbal_manager_set_pitchyaw> pitchYaws() {
        List<msg_gimbal_manager_set_pitchyaw> r = new ArrayList<>();
        for (MAVLinkMessage m : sent) if (m instanceof msg_gimbal_manager_set_pitchyaw p) r.add(p);
        return r;
    }

    synchronized List<msg_command_long> zooms() {
        return commands(MAV_CMD.MAV_CMD_SET_CAMERA_ZOOM);
    }

    synchronized List<msg_command_long> commands(int command) {
        List<msg_command_long> r = new ArrayList<>();
        for (msg_command_long c : commands) if (c.command == command) r.add(c);
        return r;
    }

    synchronized msg_command_long lastCommand(int command) {
        List<msg_command_long> r = commands(command);
        return r.isEmpty() ? null : r.get(r.size() - 1);
    }

    synchronized msg_gimbal_manager_set_pitchyaw lastPitchYaw() {
        List<msg_gimbal_manager_set_pitchyaw> p = pitchYaws();
        return p.isEmpty() ? null : p.get(p.size() - 1);
    }
}
