package de.droiddrone.rover.pi.park;

import de.droiddrone.rover.pi.RoverPi;
import de.droiddrone.rover.pi.cam.GimbalControl;
import de.droiddrone.rover.pi.health.CommandRunner;
import de.droiddrone.rover.pi.health.MadeUpHealth;
import de.droiddrone.rover.pi.health.PiHealth;
import de.droiddrone.rover.pi.health.RouterWatch;
import de.droiddrone.rover.pi.video.ObserverTiles;
import de.droiddrone.rover.pi.video.PiVideo;
import de.droiddrone.rover.pi.video.RtspSource;
import de.droiddrone.rover.pi.video.VideoPart;

import java.net.InetSocketAddress;
import java.nio.file.Path;

/**
 * Builder N's parts joined to the Pi program from RoverPi's constructor, after the video is made:
 * <pre>
 * parkPart = de.droiddrone.rover.pi.park.ParkJoin.join(this, video, gimbal, tiles);
 * if (parkPart != null) link.park(parkPart.wired()::onPacket); // PiLink: COMMAND (0x7B) and SLEEP_ANSWER (0x70) from outside the session
 * </pre>
 * - the Pi's health, the router's mobile network, and with a camera (video not null) the video extra, standby and
 * overwatch (a rover has no deep sleep, round 4). The observer tiles' power rule reads {@code parkPart.normalPower()} and
 * {@code parkPart.overwatching()}. A virtual rover joins with {@link #join(RoverPi, PiVideo, GimbalControl, ObserverTiles,
 * CommandRunner, boolean)} and {@link CommandRunner#NONE}, no router: it runs no system command (no vcgencmd) and asks
 * no router; only its own ffmpeg (the overwatch's clip).
 */
public final class ParkJoin {
    private ParkJoin() {}

    /** The rover's Pi: the system's runner (vcgencmd), the router read. Null: no camera, no park part. */
    public static ParkPart join(RoverPi pi, PiVideo video, GimbalControl gimbal, ObserverTiles tiles) {
        return join(pi, video, gimbal, tiles, CommandRunner.SYSTEM, true);
    }

    /**
     * @param runner the system commands' runner (vcgencmd: CommandRunner.SYSTEM on the Pi, CommandRunner.NONE on a virtual rover)
     * @param router read the router's mobile network (never on a virtual rover)
     * @return the park part (null without a camera)
     */
    public static ParkPart join(RoverPi pi, PiVideo video, GimbalControl gimbal, ObserverTiles tiles, CommandRunner runner, boolean router) {
        CommandRunner system = runner == null ? CommandRunner.NONE : runner;
        // round 7 night: a virtual rover (NONE) gets a healthy Pi's made-up figures - no vcgencmd, nothing of the PC read
        pi.add(system == CommandRunner.NONE ? new MadeUpHealth() : new PiHealth(system, Path.of("/")));
        if (router) pi.add(new RouterWatch());
        if (video == null) return null;
        video.log(line -> System.out.println("RoverPi: " + line));
        video.sessionPc(() -> pi.link().pilot()); // a reconnect of the same PC keeps the stream going
        pi.add(new VideoPart(video, tiles));
        String ffmpeg = video.smallOptions().ffmpeg;
        Overwatch.Env env = new Overwatch.Env() {
            @Override
            public InetSocketAddress pilot() {
                return pi.link().pilot();
            }

            @Override
            public double[] position() {
                double[] p = pi.telemetry().position();
                return p == null ? null : new double[]{p[0], p[1]};
            }

            @Override
            public String name() {
                return pi.name();
            }

            @Override
            public RtspSource camera() {
                return video.source();
            }

            @Override
            public String ffmpeg() {
                return ffmpeg;
            }

            @Override
            public boolean sendTo(InetSocketAddress to, byte[] packet) {
                return pi.link().sendTo(to, packet);
            }

            @Override
            public long pilotSilentMs() {
                return pi.link().pilotSilentMs();
            }
        };
        ParkPart part = new ParkPart(video, tiles, new Overwatch(env, views(gimbal), onlyFfmpeg(ffmpeg)), new ParkPart.Link() {
            @Override
            public InetSocketAddress pilot() {
                return pi.link().pilot();
            }

            @Override
            public boolean sendTo(InetSocketAddress to, byte[] packet) {
                return pi.link().sendTo(to, packet);
            }

            @Override
            public long pilotSilentMs() {
                return pi.link().pilotSilentMs();
            }
        });
        pi.add(part);
        return part;
    }

    /** The overwatch's clip is made by the video's own ffmpeg, and nothing else is run through it. */
    static CommandRunner onlyFfmpeg(String ffmpeg) {
        return (command, timeoutMs) -> !command.isEmpty() && command.get(0).equals(ffmpeg) ? CommandRunner.SYSTEM.run(command, timeoutMs)
                : new CommandRunner.Result(-1, "not run: only " + ffmpeg + " is");
    }

    /** The overwatch's views through GimbalControl (builder L's): where it looks, and its absolute aim (lookAt). */
    static ViewAim views(GimbalControl g) {
        if (g == null) return ViewAim.NONE;
        return new ViewAim() {
            @Override
            public double[] now() {
                return g.hasGimbal() && g.isYawKnown() ? new double[]{g.getYawCd() / 100.0, g.getPitchCd() / 100.0} : null;
            }

            @Override
            public boolean aim(double yawDeg, double pitchDeg) {
                return g.lookAt(yawDeg, pitchDeg);
            }

            @Override
            public double zoomPct() { // round 9: a zone's zoom
                return g.hasGimbal() ? g.getZoomPct() : Double.NaN;
            }

            @Override
            public boolean zoom(double pct) {
                return g.zoomTo(pct);
            }

            @Override
            public void handOver() {
                g.handOver();
            }
        };
    }
}
