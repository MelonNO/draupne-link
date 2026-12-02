package de.droiddrone.rover.pi.park;

import de.droiddrone.rover.pi.RoverPi;
import de.droiddrone.rover.pi.cam.GimbalControl;
import de.droiddrone.rover.pi.health.CommandRunner;
import de.droiddrone.rover.pi.health.PiHealth;
import de.droiddrone.rover.pi.health.RouterWatch;
import de.droiddrone.rover.pi.video.ObserverTiles;
import de.droiddrone.rover.pi.video.PiVideo;
import de.droiddrone.rover.pi.video.RtspSource;
import de.droiddrone.rover.pi.video.VideoPart;

import java.net.InetSocketAddress;

/**
 * Builder N's parts joined to the Pi program with ONE line in RoverPi's constructor, after the video is made:
 * {@code de.droiddrone.rover.pi.park.ParkJoin.join(this, video, gimbal, null);} - the Pi's health, the router's 4G,
 * and with a camera (video not null) the video extra, standby, overwatch and deep sleep. Observer tiles need PiLink to
 * hand over OBSERVE / OBSERVE_STOP from outside the session: until it does, pass null (none).
 */
public final class ParkJoin {
    private ParkJoin() {}

    /**
     * @param video null: no camera (health and router only)
     * @param tiles null: no observation (PiLink has no way for OBSERVE yet)
     */
    public static void join(RoverPi pi, PiVideo video, GimbalControl gimbal, ObserverTiles tiles) {
        pi.add(new PiHealth());
        pi.add(new RouterWatch());
        if (video == null) return;
        video.log(line -> System.out.println("RoverPi: " + line));
        pi.add(new VideoPart(video, tiles));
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
                return video.smallOptions().ffmpeg;
            }
        };
        pi.add(new ParkPart(video, tiles, new Overwatch(env, views(gimbal), CommandRunner.SYSTEM), () -> pi.link().pilot(),
                CommandRunner.SYSTEM));
    }

    /**
     * The overwatch's views through GimbalControl: where it looks is read; SWEEP turns to a view with
     * GimbalControl.lookAt (its MAV_CMD 1000 path, inside the mount's limits): false while the pilot's stick moves the
     * camera or moved it within 30 s, or when the lock keeps the command back.
     */
    static ViewAim views(GimbalControl g) {
        if (g == null) return ViewAim.NONE;
        return new ViewAim() {
            @Override
            public double[] now() {
                return g.hasGimbal() && g.isYawKnown() ? new double[]{g.getYawCd() / 100.0, g.getPitchCd() / 100.0} : null;
            }

            @Override
            public boolean aim(double yawDeg, double pitchDeg) {
                return g.lookAt(yawDeg, pitchDeg); // builder L: one look command inside the mount's limits; a pilot's move wins
            }
        };
    }
}
