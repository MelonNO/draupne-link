package de.droiddrone.rover.pi.park;

import de.droiddrone.common.OverwatchProtocol;
import de.droiddrone.common.PacketIds;
import de.droiddrone.common.UdpCommon;
import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.PiPart;
import de.droiddrone.rover.pi.health.CommandRunner;
import de.droiddrone.rover.pi.video.ObserverTiles;
import de.droiddrone.rover.pi.video.PiVideo;

import java.net.InetSocketAddress;

/**
 * The parked rover as a part of the Pi program: standby (the camera's stream closed when nobody watches -
 * {@link StandbyRule}), overwatch ({@link Overwatch}), deep sleep ({@link DeepSleep}) and their state in ROVER_STATE
 * ({@link RoverParkWire#EXTRA_PARK}). The PC asks for them as it asks a phone: POWER_MODE [0x6E][mode][checkMin]...
 * from the pilot's session - 0 normal, 1 standby (the rover's standby is by itself: answered, nothing else), 2 deep
 * sleep, 3 overwatch (OverwatchProtocol.request's tail) - and the rover answers with the phone's PHONE_POWER record,
 * the mode it is in (a refused one: the mode it stays in).
 */
public final class ParkPart implements PiPart {
    /** The phone's PHONE_POWER record (FcTelemetry.PHONE_POWER): [code i16][mode u8][interval u8][sleepInS u16][caps u8]. */
    static final short PHONE_POWER = 0x40F5;

    private final PiVideo video;
    private final ObserverTiles tiles;
    private final Overwatch overwatch;
    private final DeepSleep sleep;
    private final StandbyRule standby = new StandbyRule();
    private Host host;
    private volatile int intervalMin = 10;

    /** The Pi's link as the parked rover needs it: the pilot PC's address, and a packet out of the link's port. */
    public interface Link {
        /** The pilot PC's link address now (PiLink.pilot), null: none. */
        InetSocketAddress pilot();

        /** PiLink.sendTo: from the link's port (its Tailscale address); answers come back to {@link #onPacket}. */
        boolean sendTo(InetSocketAddress to, byte[] packet);

        /** PiLink.pilotSilentMs: since the last packet of a pilot's session (pings 20 a second), large: none. */
        long pilotSilentMs();
    }

    /**
     * The camera's stream stays open this long after the last pilot's packet and after the rover was last armed (the
     * coordinator's rule after the field, 2 Dec 14:40): standby only for a rover with no pilot session at all, no
     * observer and no overwatch.
     */
    public static final long KEEP_MS = 60_000;
    private final Link link;
    private long lastArmedAt = Long.MIN_VALUE / 2;

    /**
     * Deep sleep and overwatch are refused until PiLink hands this part the PC's answers ({@link #wired}): without them
     * a rover put to sleep could never be woken by its PC's answer, and a clip never fetched.
     */
    private volatile boolean wired;

    /**
     * @param tiles     null: no observation
     * @param overwatch null: none
     * @param runner    the system's (the deep sleep's helper); a virtual rover's runs nothing
     */
    public ParkPart(PiVideo video, ObserverTiles tiles, Overwatch overwatch, Link link, CommandRunner runner) {
        this.link = link;
        this.video = video;
        this.tiles = tiles;
        this.overwatch = overwatch;
        this.sleep = new DeepSleep(new DeepSleep.Env() {
            @Override
            public InetSocketAddress pilot() {
                return link.pilot();
            }

            @Override
            public void phonePower(int mode, int interval, int sleepInS) {
                ParkPart.this.phonePower(mode, interval, sleepInS);
            }

            @Override
            public boolean sendTo(InetSocketAddress to, byte[] packet) {
                return link.sendTo(to, packet);
            }
        }, runner);
    }

    /** PiLink hands this part the PC's answers (H's line: {@code link.park(part.wired()::onPacket)}): sleep and overwatch allowed. */
    public ParkPart wired() {
        wired = true;
        return this;
    }

    /**
     * A packet that came to the Pi's link port from outside the pilot's session, past PiLink's Tailscale filter: the
     * PC's overwatch COMMAND or a SLEEP_ANSWER. Each part takes it only from its own PC (see Overwatch / DeepSleep).
     * Never blocks (the link's receive thread).
     * @return true: this part's (taken or dropped)
     */
    public boolean onPacket(byte[] d, int len, InetSocketAddress from) {
        if (sleep.checkingIn() && sleep.onPacket(d, len, from)) return true;
        return overwatch != null && overwatch.onPacket(d, len, from);
    }

    /** The overwatch watches (the observer tiles' rule: never an observer source then). */
    public boolean overwatching() {
        return overwatch != null && overwatch.running();
    }

    /** Normal power for the observers: not overwatching, no deep sleep asked (standby counts as normal). */
    public boolean normalPower() {
        return !overwatching() && !sleep.sleeping();
    }

    @Override
    public void start(Host host) {
        this.host = host;
        if (overwatch != null) overwatch.start(host);
        sleep.start(host);
        host.on(PacketIds.POWER_MODE, this::powerMode);
    }

    /** POWER_MODE from the pilot's session: [0x6E][mode][checkIntervalMin] and, for overwatch, its tail. */
    void powerMode(byte[] d, int off, int len) {
        if (len < 2) return;
        int mode = d[off] & 0xFF, interval = d[off + 1] & 0xFF;
        if (interval != 0) intervalMin = interval; // 0: keep the interval there is (the phone's rule)
        long now = System.nanoTime() / 1_000_000L;
        switch (mode) {
            case 0 -> {
                sleep.cancel();
                if (overwatch != null && overwatch.running()) overwatch.stop("the PC asks normal");
                phonePower(0, intervalMin, 0);
            }
            case 1 -> phonePower(1, intervalMin, 0); // the rover's standby is its own rule: nobody watching
            case 2 -> {
                if (!wired) {
                    refusedUnwired("DEEP SLEEP");
                    return;
                }
                if (overwatch != null && overwatch.running()) overwatch.stop("deep sleep asked");
                if (!sleep.request(intervalMin)) phonePower(0, intervalMin, 0);
            }
            case OverwatchProtocol.MODE -> {
                if (!wired) {
                    refusedUnwired("OVERWATCH");
                    return;
                }
                int[] tail = OverwatchProtocol.readRequestTail(d, off + 2, off + len);
                boolean ok = overwatch != null && tail != null && overwatch.begin(tail[2], tail[0], tail[1], intervalMin, now);
                phonePower(ok ? OverwatchProtocol.MODE : 0, intervalMin, 0);
            }
            default -> phonePower(0, intervalMin, 0);
        }
    }

    private void refusedUnwired(String what) {
        if (host != null) host.log(what + " refused: the PC's answers do not reach this part (PiLink's park hook missing)");
        phonePower(0, intervalMin, 0);
    }

    /** PHONE_POWER to the pilot in a TelemetryData packet; caps: the camera can give the analysis picture (8). */
    void phonePower(int mode, int interval, int sleepInS) {
        Host h = host;
        if (h == null) return;
        byte[] r = new byte[7];
        r[0] = (byte) (PHONE_POWER >> 8);
        r[1] = (byte) PHONE_POWER;
        r[2] = (byte) mode;
        r[3] = (byte) interval;
        r[4] = (byte) (sleepInS >> 8);
        r[5] = (byte) sleepInS;
        r[6] = 8;
        h.sendToPilot(UdpCommon.TelemetryData, r);
    }

    /**
     * Why the camera's stream must stay open now, null: nothing (standby may close it). Never on a packet the PC sends
     * only now and then (a StartVideo, a config ask): a pilot's session up or heard within {@link #KEEP_MS}, the rover
     * armed (or not known disarmed) or armed within {@link #KEEP_MS}, a session's video asked, an observer, the overwatch.
     */
    String keepOpen(long now) {
        Host h = host;
        boolean armed = h == null || h.fc() == null || !h.fc().disarmedKnown();
        if (armed) {
            lastArmedAt = now;
            return "armed";
        }
        if (link != null && link.pilot() != null) return "a pilot's session";
        if (link != null && link.pilotSilentMs() < KEEP_MS) return "a pilot heard within a minute";
        if (h != null && h.pilotFresh()) return "the pilot's frames";
        if (now - lastArmedAt < KEEP_MS) return "armed within a minute";
        if (video.pilotWatching()) return "a session's video";
        if (tiles != null && tiles.watched()) return "an observer";
        if (overwatch != null && overwatch.running()) return "the overwatch";
        return null;
    }

    /** Somebody or something needs the camera's pictures (see {@link #keepOpen}). */
    public boolean watched() {
        return keepOpen(System.nanoTime() / 1_000_000L) != null;
    }

    @Override
    public void tick(long nowMs) {
        if (overwatch != null) overwatch.tick(nowMs);
        String why = keepOpen(nowMs);
        video.cameraOn(standby.tick(why != null, nowMs), why != null ? why : "nobody: no pilot's session, not armed, no observer, no overwatch for a minute");
    }

    @Override
    public int set(int item, int value, long nowMs) {
        return overwatch == null ? NOT_MINE : overwatch.set(item, value, nowMs);
    }

    @Override
    public void fill(RoverWire.State state, long nowMs) {
        int power = sleep.sleeping() ? RoverParkWire.Park.SLEEP_SOON : overwatch != null && overwatch.running() ? RoverParkWire.Park.OVERWATCH
                : standby.standby() ? RoverParkWire.Park.STANDBY : RoverParkWire.Park.NORMAL;
        int watchers = (video.pilotWatching() ? 1 : 0) + (tiles == null ? 0 : tiles.observers());
        Overwatch o = overwatch;
        state.extras.put(RoverParkWire.EXTRA_PARK, new RoverParkWire.Park(power, watchers, o == null ? 0 : o.mode(), o == null ? 0 : o.view(),
                o == null ? 0 : o.views(), o == null ? 0 : o.alerts(), o == null ? RoverParkWire.DEFAULT_SWEEP_S : o.sweepS(),
                o == null ? 0 : o.chosenMode()).encode());
    }

    public boolean standby() {
        return standby.standby();
    }

    public DeepSleep deepSleep() {
        return sleep;
    }

    @Override
    public void close() {
        if (overwatch != null) overwatch.close();
    }
}
