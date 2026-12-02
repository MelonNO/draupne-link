package de.droiddrone.pc;

import de.droiddrone.common.PacketIds;
import de.droiddrone.common.UdpCommon;
import de.droiddrone.rover.pi.video.VideoAsk;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The rover's Pi reads the PC's weak-reception tiers from the very packets the PC sends a phone: the PC's real Config
 * and profile for each tier (ControlLink.buildConfigPacket, profileFlags), SET_BITRATE and ChangeBitRate.
 */
class RoverVideoAskTest {
    /** The PC in a tier, as its session start puts it there for a chosen VIDEO mode. */
    static ControlLink linkIn(ControlLink.VideoMode mode) throws Exception {
        ControlLink link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), 1, 0); // never started
        java.lang.reflect.Field f = ControlLink.class.getDeclaredField("tierPolicy");
        f.setAccessible(true);
        ((TierPolicy) f.get(link)).sessionStart(0, mode);
        return link;
    }

    static VideoAsk asked(ControlLink link) throws Exception {
        VideoAsk a = new VideoAsk();
        a.camera(1280, 720, 30);
        byte[] c = link.buildConfigPacket();
        a.packet(c, c.length);
        a.packet(new byte[]{PacketIds.VIDEO_PROFILE, (byte) link.profileFlags()}, 2);
        return a;
    }

    @Test
    void theNormalAndSharpPicturesPassTheCameraThrough() throws Exception {
        assertNull(asked(linkIn(ControlLink.VideoMode.NORMAL)).small());
        assertNull(asked(linkIn(ControlLink.VideoMode.SHARP)).small());
        assertNull(asked(linkIn(ControlLink.VideoMode.AUTO)).small());
    }

    @Test
    void badCoverageModeIsTheSmallStreamAtItsTop() throws Exception {
        ControlLink link = linkIn(ControlLink.VideoMode.ROBUST);
        VideoAsk a = asked(link);
        VideoAsk.Small s = a.small();
        assertNotNull(s, a.describe());
        assertEquals(link.cameraWidth(), s.width());
        assertEquals(link.cameraHeight(), s.height());
        assertEquals(30, s.fps());
        assertEquals(VideoAsk.ROBUST_TOP_KBPS, s.kbps());
        assertTrue(s.width() <= 640 && s.height() <= 360, s.toString());
    }

    @Test
    void theSurvivalTierIsSmallerAndSlower() throws Exception {
        VideoAsk.Small s = asked(linkIn(ControlLink.VideoMode.SURVIVAL)).small();
        assertNotNull(s);
        assertTrue(s.width() <= 480 && s.height() <= 270, s.toString());
        assertEquals(15, s.fps());
        assertEquals(VideoAsk.SURVIVAL_TOP_KBPS, s.kbps());
    }

    @Test
    void theBitrateStepsFollowThePcCappedByTheTier() throws Exception {
        VideoAsk a = asked(linkIn(ControlLink.VideoMode.ROBUST));
        assertTrue(a.packet(new byte[]{PacketIds.SET_BITRATE, 1}, 2), "250 kbit/s asked");
        assertEquals(250, a.small().kbps());
        a.packet(new byte[]{PacketIds.SET_BITRATE, 6}, 2); // 6 Mbit/s: over the tier's top
        assertEquals(VideoAsk.ROBUST_TOP_KBPS, a.small().kbps());
        a.packet(new byte[]{PacketIds.SET_BITRATE, 2}, 2);
        assertEquals(500, a.small().kbps());
        // the older relative step: one down from 500
        a.packet(new byte[]{UdpCommon.ChangeBitRate, 0, 1, 0}, 4);
        assertEquals(250, a.small().kbps());
    }

    @Test
    void backToNormalIsPassThroughAgainAndANewSessionForgets() throws Exception {
        VideoAsk a = asked(linkIn(ControlLink.VideoMode.ROBUST));
        assertNotNull(a.small());
        ControlLink normal = linkIn(ControlLink.VideoMode.NORMAL);
        byte[] c = normal.buildConfigPacket();
        a.packet(c, c.length);
        assertTrue(a.packet(new byte[]{PacketIds.VIDEO_PROFILE, (byte) normal.profileFlags()}, 2), "the profile without the weak bits");
        assertNull(a.small());
        VideoAsk b = asked(linkIn(ControlLink.VideoMode.ROBUST));
        b.reset();
        assertNull(b.small(), "a new session starts as pass-through until its PC says otherwise");
    }

    @Test
    void theWeakProfileWithoutAConfigIsStillPassThrough() {
        VideoAsk a = new VideoAsk();
        a.packet(new byte[]{PacketIds.VIDEO_PROFILE, 3}, 2);
        assertNull(a.small(), "no size asked yet");
        assertTrue(a.weak());
    }

    @Test
    void neverLargerThanTheCameraAndAlwaysEven() throws Exception {
        VideoAsk a = asked(linkIn(ControlLink.VideoMode.ROBUST));
        a.camera(426, 241, 30); // a small odd camera
        VideoAsk.Small s = a.small();
        assertTrue(s.width() <= 426 && s.height() <= 241, s.toString());
        assertEquals(0, s.width() % 2);
        assertEquals(0, s.height() % 2);
    }
}
