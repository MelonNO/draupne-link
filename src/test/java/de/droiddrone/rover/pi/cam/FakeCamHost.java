package de.droiddrone.rover.pi.cam;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.Messages.MAVLinkMessage;
import de.droiddrone.rover.pi.FcPort;
import de.droiddrone.rover.pi.PiLink;
import de.droiddrone.rover.pi.PiPart;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * The Pi's core as a camera part sees it, made up: a Pixhawk (FcPort) with parameters, outputs, armed or not, the
 * commands it was sent and the listeners to feed; the lock; the slow thread run at once; packets to the pilot kept.
 */
final class FakeCamHost implements PiPart.Host {
    final Fc fc = new Fc();
    volatile boolean locked;
    volatile boolean pilotFresh = true;
    final Path stateDir;
    final List<String> log = new CopyOnWriteArrayList<>();
    final List<byte[]> toPilot = new CopyOnWriteArrayList<>();
    final Map<Byte, PiLink.Handler> handlers = new ConcurrentHashMap<>();

    FakeCamHost(Path stateDir) {
        this.stateDir = stateDir;
    }

    @Override
    public FcPort fc() {
        return fc;
    }

    /** The made-up FcPort's own refusal (round 6: the Pi has no lock; Host.locked() is gone). */
    public boolean locked() {
        return locked;
    }

    @Override
    public boolean pilotFresh() {
        return pilotFresh;
    }

    @Override
    public boolean sendToPilot(byte packet, byte[] payload) {
        byte[] p = new byte[payload.length + 1];
        p[0] = packet;
        System.arraycopy(payload, 0, p, 1, payload.length);
        toPilot.add(p);
        return true;
    }

    @Override
    public void on(byte packet, PiLink.Handler handler) {
        handlers.put(packet, handler);
    }

    @Override
    public void slow(Runnable work) {
        work.run();
    }

    @Override
    public Path stateDir() {
        return stateDir;
    }

    @Override
    public void log(String line) {
        log.add(line);
    }

    /** One COMMAND_LONG as sent: the command and its seven parameters. */
    record Cmd(int command, float[] p) {}

    final class Fc implements FcPort {
        final Map<String, Float> params = new ConcurrentHashMap<>();
        final List<String> requested = new CopyOnWriteArrayList<>();
        final int[] servo = new int[17];
        volatile boolean alive = true, armed, disarmedKnown = true;
        volatile int mode;
        final List<Cmd> commands = new CopyOnWriteArrayList<>();
        private final Map<Integer, List<Consumer<MAVLinkPacket>>> listeners = new HashMap<>();

        @Override
        public boolean alive() {
            return alive;
        }

        @Override
        public int fcSysId() {
            return 1;
        }

        @Override
        public boolean armed() {
            return armed;
        }

        @Override
        public boolean disarmedKnown() {
            return disarmedKnown;
        }

        @Override
        public int mode() {
            return mode;
        }

        @Override
        public double groundSpeedMs() {
            return 0;
        }

        @Override
        public int servoUs(int output) {
            return output >= 1 && output <= 16 ? servo[output] : 0;
        }

        @Override
        public Float param(String name) {
            return params.get(name);
        }

        @Override
        public void requestParam(String name) {
            requested.add(name);
        }

        @Override
        public boolean send(MAVLinkPacket p) {
            return !locked;
        }

        @Override
        public int command(int command, float p1, float p2, float p3, float p4, float p5, float p6, float p7, long timeoutMs) {
            return commandNoWait(command, p1, p2, p3, p4, p5, p6, p7) ? RESULT_ACCEPTED : locked ? RESULT_LOCKED : RESULT_NO_FC;
        }

        /** As the real one: the lock lets only reading commands by (REQUEST_MESSAGE and friends). */
        @Override
        public boolean commandNoWait(int command, float p1, float p2, float p3, float p4, float p5, float p6, float p7) {
            if (!alive) return false;
            if (locked && command != 512 && command != 511) return false;
            commands.add(new Cmd(command, new float[]{p1, p2, p3, p4, p5, p6, p7}));
            return true;
        }

        @Override
        public synchronized void onMessage(int msgId, Consumer<MAVLinkPacket> listener) {
            listeners.computeIfAbsent(msgId, k -> new ArrayList<>()).add(listener);
        }

        @Override
        public synchronized void removeListener(int msgId, Consumer<MAVLinkPacket> listener) {
            List<Consumer<MAVLinkPacket>> l = listeners.get(msgId);
            if (l != null) l.remove(listener);
        }

        /** A message from the Pixhawk to every listener of its id. */
        void deliver(MAVLinkMessage m) {
            m.isMavlink2 = true;
            MAVLinkPacket p = m.pack();
            p.sysid = 1;
            p.compid = 1;
            List<Consumer<MAVLinkPacket>> l;
            synchronized (this) {
                l = new ArrayList<>(listeners.getOrDefault(p.msgid, List.of()));
            }
            l.forEach(c -> c.accept(p));
        }

        List<Cmd> commands(int command) {
            List<Cmd> r = new ArrayList<>();
            for (Cmd c : commands) if (c.command() == command) r.add(c);
            return r;
        }

        /** The rover's throttle on output 2 (function 70), trim 1500, not reversed - as the real rover's. */
        void throttleOnOutput2() {
            params.put("SERVO1_FUNCTION", 26f);
            params.put("SERVO2_FUNCTION", 70f);
            for (int i = 3; i <= 8; i++) params.put("SERVO" + i + "_FUNCTION", 0f);
            params.put("SERVO2_REVERSED", 0f);
            params.put("SERVO2_TRIM", 1500f);
            servo[2] = 1500;
        }
    }
}
