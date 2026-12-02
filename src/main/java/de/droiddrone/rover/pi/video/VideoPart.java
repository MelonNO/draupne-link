package de.droiddrone.rover.pi.video;

import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.PiPart;

/**
 * The video side as a part of the Pi program: ROVER_STATE's FLAG_CAMERA (set or cleared: a picture within 2 s) and the
 * video extra ({@link RoverParkWire#EXTRA_VIDEO}: the stream going to the pilot, what it really sends, the camera's
 * picture age and rate, the small stream's size and its re-encode delay, the observers); the observer tiles' tick.
 * Registered after the gimbal's filler, so its camera flag is the last word.
 */
public final class VideoPart implements PiPart {
    private final PiVideo video;
    private final ObserverTiles tiles;

    /** @param tiles null: no observation */
    public VideoPart(PiVideo video, ObserverTiles tiles) {
        this.video = video;
        this.tiles = tiles;
    }

    @Override
    public void tick(long nowMs) {
        if (tiles != null) tiles.tick(nowMs);
    }

    @Override
    public void fill(RoverWire.State state, long nowMs) {
        video.fill(state);
        state.extras.put(RoverParkWire.EXTRA_VIDEO, extra().encode());
    }

    /** The video extra as it is now. */
    public RoverParkWire.Video extra() {
        RtspSource s = video.source();
        long age = s.pictureAgeMs();
        VideoAsk.Small w = video.wanted();
        Transcoder t = video.path() == PiVideo.Path.SMALL ? video.transcoder() : null;
        return new RoverParkWire.Video(video.path() == PiVideo.Path.SMALL ? RoverParkWire.Video.PATH_SMALL : RoverParkWire.Video.PATH_CAMERA,
                video.kbpsSent(), age < 0 ? RoverParkWire.Video.AGE_NONE : (int) Math.min(65534, age),
                w == null ? 0 : w.width(), w == null ? 0 : w.height(), w == null ? 0 : w.fps(), w == null ? 0 : w.kbps(),
                t == null ? 0 : (int) Math.round(t.delayMsAvg()), tiles == null ? 0 : tiles.observers(), s.kbps(), s.fps());
    }

    @Override
    public void close() {
        if (tiles != null) tiles.close();
    }
}
