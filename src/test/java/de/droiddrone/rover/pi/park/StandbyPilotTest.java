package de.droiddrone.rover.pi.park;

import de.droiddrone.common.PacketIds;
import de.droiddrone.common.UdpCommon;
import de.droiddrone.rover.pi.health.CommandRunner;
import de.droiddrone.rover.pi.video.PiVideo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Found on the real rover (2 Dec 14:40): the pilot connected, ARMED and driving, and standby closed the camera
 * ("nobody watches") - the picture away for seconds. Standby rested on the video sender's "streaming", which a
 * session's end clears (PiLink ends the session at a reconnect: the PC's Connect with a new session id after a stall),
 * while the real PC (ControlLink) takes the stream to go on across a reconnect, as a phone's does, and asks for it
 * again only after its own checks (VIDEO_CHECK_MS, VIDEO_DEAD_MS and the retry): a picture in flight across the
 * reconnect makes it wait - 16 s in the field. The rule now: the camera's stream is never closed while a pilot's
 * session is up or was heard within 60 s, while the rover is armed or was within 60 s; standby only with no session at
 * all, no observer, no overwatch. 20 minutes of simulated time, the real PC's packets.
 */
class StandbyPilotTest {
    static final long TICK = 200;

    /** The Pi's link as ParkPart reads it: the pilot's session (null: none), when it was last heard. */
    static final class Link implements ParkPart.Link {
        volatile InetSocketAddress pilot;
        volatile long heardAt = Long.MIN_VALUE / 2, now;

        @Override public InetSocketAddress pilot() { return pilot; }
        @Override public boolean sendTo(InetSocketAddress to, byte[] packet) { return false; }

        /** As PiLink.pilotSilentMs: since the pilot's last packet (pings 20 a second while connected). */
        @Override
        public long pilotSilentMs() {
            return now - heardAt;
        }
    }

    static byte[] config() throws Exception {
        return de.droiddrone.rover.pi.video.WeakLinkSwitchTestConfig.config(1280, 720, 30, 4);
    }

    @Test
    void aConnectedArmedPilotNeverLosesTheCameraOverTwentyMinutesWithAReconnect(@TempDir Path dir) throws Exception {
        boolean[] disarmed = {false}; // armed, driving
        ParkHost host = new ParkHost(dir);
        host.fc = OverwatchTest.fc(disarmed);
        host.pilotFresh = true;
        PiVideo video = PiVideo.external(d -> {}, null);
        Link link = new Link();
        link.pilot = new InetSocketAddress(InetAddress.getLoopbackAddress(), 9);
        ParkPart park = new ParkPart(video, null, null, link, CommandRunner.NONE);
        park.start(host);
        try {
            video.start();
            // the session's start, as ControlLink sends it: Config, the profile, StartVideo
            byte[] c = config();
            video.handle(c, c.length);
            video.handle(new byte[]{PacketIds.VIDEO_PROFILE, 8}, 2);
            video.handle(new byte[]{UdpCommon.StartVideo, 0, 1}, 3);
            long reconnectAt = 7 * 60_000 + 10_000, startVideoAgainAt = reconnectAt + 16_000;
            int closes = 0;
            for (long t = 0; t <= 20 * 60_000; t += TICK) {
                link.now = t;
                link.heardAt = t; // pings 20 a second, frames 50 a second: always fresh
                if (t % 30_000 == 0) video.handle(new byte[]{PacketIds.KEY_FRAME_REQUEST}, 1);
                if (t == reconnectAt) {
                    video.sessionEnded(); // PiLink: the PC's Connect with a new session id ends the old one
                    video.handle(c, c.length); // the new session's Config and profile; no StartVideo (the PC takes the stream to go on)
                    video.handle(new byte[]{PacketIds.VIDEO_PROFILE, 8}, 2);
                }
                if (t == startVideoAgainAt) video.handle(new byte[]{UdpCommon.StartVideo, 0, 2}, 3); // the PC's video-dead rule, late
                park.tick(t);
                if (!video.cameraWanted()) closes++;
            }
            assertEquals(0, closes, "the camera's stream closed in " + closes + " ticks while the pilot was connected and armed");
        } finally {
            park.close();
            video.close();
        }
    }

    @Test
    void standbyOnlyWithNoSessionNoObserverNoOverwatchAndAMinuteAfterTheLastPilotOrArming(@TempDir Path dir) throws Exception {
        boolean[] disarmed = {true};
        ParkHost host = new ParkHost(dir);
        host.fc = OverwatchTest.fc(disarmed);
        PiVideo video = PiVideo.external(d -> {}, null);
        Link link = new Link();
        link.pilot = new InetSocketAddress(InetAddress.getLoopbackAddress(), 9);
        ParkPart park = new ParkPart(video, null, null, link, CommandRunner.NONE);
        park.start(host);
        try {
            video.start();
            long t = 0;
            for (; t < 30_000; t += TICK) { // a session up, disarmed, no StartVideo (a watcher, or the PC between asks)
                link.now = t;
                link.heardAt = t;
                park.tick(t);
                assertTrue(video.cameraWanted(), "a session is up: open at " + t);
            }
            link.pilot = null; // the session gone; its last packet now
            long goneAt = t;
            for (; t < goneAt + 120_000; t += TICK) {
                link.now = t;
                park.tick(t);
                if (t - goneAt < 60_000) assertTrue(video.cameraWanted(), "within a minute of the pilot: open at " + (t - goneAt));
            }
            assertFalse(video.cameraWanted(), "no session, no observer, no overwatch for over a minute: standby");
            assertTrue(park.standby());
            // armed with nobody connected (the pilot gone during a drive): open, and a minute after it
            disarmed[0] = false;
            link.now = t;
            park.tick(t);
            assertTrue(video.cameraWanted(), "armed: open at once");
            disarmed[0] = true;
            long disarmedAt = t;
            for (t += TICK; t < disarmedAt + 120_000; t += TICK) {
                link.now = t;
                park.tick(t);
                if (t - disarmedAt < 60_000) assertTrue(video.cameraWanted(), "within a minute of being armed: open at " + (t - disarmedAt));
            }
            assertFalse(video.cameraWanted());
        } finally {
            park.close();
            video.close();
        }
    }
}
