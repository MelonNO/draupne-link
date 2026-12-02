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
import java.util.function.Supplier;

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

    /**
     * @param tiles     null: no observation
     * @param overwatch null: none
     * @param pilot     the pilot PC's link address now (PiLink.pilot)
     * @param runner    the system's (the deep sleep's helper)
     */
    public ParkPart(PiVideo video, ObserverTiles tiles, Overwatch overwatch, Supplier<InetSocketAddress> pilot, CommandRunner runner) {
        this.video = video;
        this.tiles = tiles;
        this.overwatch = overwatch;
        this.sleep = new DeepSleep(new DeepSleep.Env() {
            @Override
            public InetSocketAddress pilot() {
                return pilot.get();
            }

            @Override
            public void phonePower(int mode, int interval, int sleepInS) {
                ParkPart.this.phonePower(mode, interval, sleepInS);
            }
        }, runner);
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
                if (overwatch != null && overwatch.running()) overwatch.stop("deep sleep asked");
                if (!sleep.request(intervalMin)) phonePower(0, intervalMin, 0);
            }
            case OverwatchProtocol.MODE -> {
                int[] tail = OverwatchProtocol.readRequestTail(d, off + 2, off + len);
                boolean ok = overwatch != null && tail != null && overwatch.begin(tail[2], tail[0], tail[1], intervalMin, now);
                phonePower(ok ? OverwatchProtocol.MODE : 0, intervalMin, 0);
            }
            default -> phonePower(0, intervalMin, 0);
        }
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

    /** Somebody or something needs the camera's pictures. */
    public boolean watched() {
        return video.pilotWatching() || (tiles != null && tiles.watched()) || (overwatch != null && overwatch.running());
    }

    @Override
    public void tick(long nowMs) {
        if (overwatch != null) overwatch.tick(nowMs);
        video.cameraOn(standby.tick(watched(), nowMs));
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
                o == null ? 0 : o.views(), o == null ? 0 : o.alerts(), o == null ? RoverParkWire.DEFAULT_SWEEP_S : o.sweepS()).encode());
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
