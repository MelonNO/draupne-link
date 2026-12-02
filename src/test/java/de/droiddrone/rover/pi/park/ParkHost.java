package de.droiddrone.rover.pi.park;

import de.droiddrone.rover.pi.FcPort;
import de.droiddrone.rover.pi.PiLink;
import de.droiddrone.rover.pi.PiPart;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A made-up Pi core for builder N's parts (until RoverPi has the PiPart hook): slow work runs at once on the caller's
 * thread (or is kept for the test to run), packets to the pilot are kept, handlers registered by packet number.
 */
public final class ParkHost implements PiPart.Host {
    public final Path stateDir;
    public volatile FcPort fc;
    public volatile boolean locked, pilotFresh;
    public volatile boolean runSlowAtOnce = true;
    public final List<Runnable> slowQueue = Collections.synchronizedList(new ArrayList<>());
    public final List<byte[]> toPilot = Collections.synchronizedList(new ArrayList<>());
    public final List<Byte> toPilotIds = Collections.synchronizedList(new ArrayList<>());
    public final Map<Byte, PiLink.Handler> handlers = new ConcurrentHashMap<>();
    public final List<String> log = Collections.synchronizedList(new ArrayList<>());

    public ParkHost(Path stateDir) {
        this.stateDir = stateDir;
    }

    @Override public FcPort fc() { return fc; }
    public boolean locked() { return locked; } // round 6: Host.locked() is gone
    @Override public boolean pilotFresh() { return pilotFresh; }

    @Override
    public boolean sendToPilot(byte packet, byte[] payload) {
        toPilotIds.add(packet);
        toPilot.add(payload);
        return true;
    }

    @Override
    public void on(byte packet, PiLink.Handler handler) {
        handlers.put(packet, handler);
    }

    @Override
    public void slow(Runnable work) {
        if (runSlowAtOnce) work.run();
        else slowQueue.add(work);
    }

    /** The kept slow work, run now. */
    public void runSlow() {
        List<Runnable> l;
        synchronized (slowQueue) {
            l = new ArrayList<>(slowQueue);
            slowQueue.clear();
        }
        for (Runnable r : l) r.run();
    }

    @Override public Path stateDir() { return stateDir; }
    @Override public void log(String line) { log.add(line); }

    /** A packet from the pilot's session to the handler of its number: [id][payload]. */
    public void fromPilot(byte id, byte[] payload) {
        PiLink.Handler h = handlers.get(id);
        byte[] d = new byte[1 + payload.length];
        d[0] = id;
        System.arraycopy(payload, 0, d, 1, payload.length);
        if (h != null) h.handle(d, 1, payload.length);
    }
}
