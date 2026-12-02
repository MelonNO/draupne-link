package de.droiddrone.pc;

import de.droiddrone.common.DataReader;
import de.droiddrone.common.FcCommon;
import de.droiddrone.common.ReceiverBuffer;
import de.droiddrone.common.SavedPacket;
import de.droiddrone.common.SettingsCommon;
import de.droiddrone.common.UdpCommon;
import de.droiddrone.common.UdpPacketData;
import de.droiddrone.common.UdpSender;
import de.droiddrone.pc.video.TestStreams;
import de.droiddrone.pc.video.VideoPipeline;
import de.droiddrone.testing.Ports;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static de.droiddrone.testing.Waits.waitFor;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Runs ControlLink against a fake Flight phone built from upstream's own ReceiverBuffer/UdpSender in
 * "direct mode" (isServer = true), the same way upstream Flight/Udp.java sets them up.
 */
class ControlLinkTest {
    /** Free ports, new ones for every test: the fake phone listens on the first, the link on the second. */
    private final int phonePort = Ports.free(), pcPort = Ports.free();

    private FakeFlightPhone phone;
    private ControlLink link;
    private Connection connection;

    @AfterEach
    void tearDown() {
        if (link != null) link.close();
        if (connection != null) connection.close();
        if (phone != null) phone.close();
    }

    /** Records what the video pipeline would put on screen. */
    static final class CapturingSink implements VideoPipeline.FrameSink {
        final int[] pixels = new int[160 * 120];
        final AtomicInteger presented = new AtomicInteger();
        volatile int startedWidth;

        @Override
        public void videoStarted(int width, int height, boolean mirror) {
            startedWidth = width;
        }

        @Override
        public int[] targetSize() {
            return new int[]{160, 120};
        }

        @Override
        public int[] beginFrame(int width, int height) {
            return pixels;
        }

        @Override
        public void presentFrame() {
            presented.incrementAndGet();
        }
    }

    @Test
    void videoStreamsFromPhoneToScreen() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        phone.videoStream = TestStreams.h264(320, 240, 40, 10);
        CapturingSink sink = new CapturingSink();
        try (VideoPipeline video = new VideoPipeline(sink, () -> 30)) {
            link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
            link.setVideoListener(video, false);
            video.attach(link);
            link.start();
            waitFor(() -> sink.presented.get() >= 30, 10_000, "decoded frames on screen");
            assertFalse(phone.requestedHevc, "asked for H.264 as configured");
            assertEquals(320, sink.startedWidth);
            int px = sink.pixels[60 * 160 + 80];
            assertTrue(((px >> 16) & 0xff) > 200 && ((px >> 8) & 0xff) < 60, "red picture, got " + Integer.toHexString(px));
            assertTrue(link.isVideoConfigReceived());
            assertNull(video.stats().error());
        }
    }

    /**
     * The test bench's F-025: an error at every turn of the link's thread - a setting that was no number threw before
     * the turn's own wait - went round without a pause, 40,000 times a second, each time a line in the log (64 MB in
     * ten seconds). Now a turn that fails waits like any other, and an error that repeats is said once in 5 s.
     */
    @Test
    void anErrorAtEveryTurnOfTheLinksThreadNeitherSpinsNorFloodsTheLog() throws Exception {
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        AtomicInteger turns = new AtomicInteger();
        link.sessionTurnHook = () -> {
            turns.incrementAndGet();
            throw new IllegalArgumentException("Setting 'cameraWidth' must be a number, got 'wide'");
        };
        java.io.PrintStream before = System.out;
        java.io.ByteArrayOutputStream said = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(said, true));
        try {
            link.start();
            Thread.sleep(2000);
        } finally {
            System.setOut(before);
        }
        int n = turns.get();
        long lines = said.toString().lines().filter(l -> l.contains("Session thread error")).count();
        assertTrue(n >= 10 && n <= 80, "the thread keeps its pace through the errors (a turn is 50 ms): " + n + " turns in 2 s");
        assertEquals(1, lines, "the same error is said once, not at every turn: " + lines + " lines");
        // and the thread is alive: the error gone, the link comes up
        link.sessionTurnHook = null;
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        waitFor(() -> link.getState() == ControlLink.State.READY, 10_000, "the link up once the error is gone");
    }

    @Test
    void lostFragmentDoesNotStopTheVideo() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        phone.videoStream = TestStreams.h264(320, 240, 40, 20, true); // textured: frames span several packets
        phone.dropFrame = 5; // a P-frame (key frames are 1 and 21)
        CapturingSink sink = new CapturingSink();
        try (VideoPipeline video = new VideoPipeline(sink, () -> 30)) {
            link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
            link.setVideoListener(video, true);
            video.attach(link);
            link.start();
            long end = System.currentTimeMillis() + 10_000;
            while (sink.presented.get() < 30 && System.currentTimeMillis() < end) Thread.sleep(50);
            assertTrue(sink.presented.get() >= 30, "presented " + sink.presented.get() + ", " + video.stats());
            VideoPipeline.Stats s = video.stats();
            assertEquals(1, s.damaged(), "the frame with the hole is shown concealed, not waited for");
            assertEquals(0, s.lost());
        }
    }

    @Test
    void noVideoRequestedWithoutListener() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
        Thread.sleep(700);
        assertEquals(0, phone.startVideoRequests.get(), "RC-only links (and the setup's link test) don't start the camera");
    }

    @Test
    void handshakeConfigAndRcReachThePhone() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();

        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
        ParsedConfig cfg = phone.config;
        assertNotNull(cfg);
        assertEquals(ControlLink.ANNOUNCED_RC_RATE, cfg.rcRefreshRate, "keeps the Flight app's frame-drop window at 1 ms");
        assertEquals(1280, cfg.cameraWidth);
        assertEquals(FcCommon.FC_PROTOCOL_AUTO, cfg.fcProtocol, "fleet AP-1: the phone tells MSP from MAVLink by the FC");
        assertEquals(0, cfg.trailingBytes, "Config packet must be fully consumed by the Flight parser layout");

        waitFor(() -> link.getFcInfo() != null, 3000, "FC info");
        assertEquals("Betaflight", link.getFcInfo().getFcName());

        short[] sticks = {1500, 1510, 1490, 1000, 1000, 2000};
        assertTrue(link.sendRc(sticks));
        waitFor(() -> !phone.rcFrames.isEmpty(), 2000, "RC frame");
        short[] received = phone.rcFrames.get(phone.rcFrames.size() - 1);
        assertEquals(8, received.length, "padded so the Flight app always applies Betaflight's channel map");
        assertArrayEquals(sticks, java.util.Arrays.copyOf(received, sticks.length));
    }

    /** The stick frame's bytes: upstream's layout, and with the sequence byte for phone apps that read it. */
    @Test
    void rcFrameCarriesASequenceByteOnlyWhenAsked() throws Exception {
        short[] frame = {1500, 1600, 1400, 1000, 2000, 1000, 1000, 1000};
        byte[] old = ControlLink.rcFrame(frame, -1);
        assertEquals(2 + 8 * 2, old.length, "[24][count][8 x int16]");
        assertEquals(UdpCommon.RcFrame, old[0]);
        assertEquals(8, old[1]);
        assertEquals(1600, ((old[4] & 0xff) << 8) | (old[5] & 0xff), "big-endian pitch");
        byte[] withSeq = ControlLink.rcFrame(frame, 200);
        assertEquals(old.length + 1, withSeq.length);
        assertArrayEquals(old, java.util.Arrays.copyOf(withSeq, old.length), "the same frame in front");
        assertEquals(200, withSeq[withSeq.length - 1] & 0xff);
        assertEquals(255, ControlLink.rcFrame(frame, 255)[withSeq.length - 1] & 0xff, "the whole byte");
    }

    /** A phone app from pc.19 on gets numbered frames; an older one (which refuses extra bytes) the old frames. */
    @Test
    void sequenceByteGoesOutOnlyToAPhoneAppThatReadsIt() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        phone.appVersion = "2.3.0-pc.18";
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
        waitFor(() -> "2.3.0-pc.18".equals(link.getTelemetry().getPhoneAppVersion()), 5000, "version known");
        short[] sticks = {1500, 1500, 1500, 1000};
        assertTrue(link.sendRc(sticks));
        waitFor(() -> phone.rcFrames.size() >= 1, 2000, "RC frame");
        assertTrue(phone.rcSeqs.isEmpty(), "pc.18: no sequence byte");
        phone.appVersion = "2.3.0-pc.19";
        waitFor(() -> link.getTelemetry().getPhonePcBuild() == 19, 5000, "newer version known");
        for (int i = 0; i < 3; i++) assertTrue(link.sendRc(sticks));
        waitFor(() -> phone.rcSeqs.size() >= 3, 2000, "numbered frames");
        int first = phone.rcSeqs.get(0);
        assertEquals(List.of(first, (first + 1) & 0xff, (first + 2) & 0xff), phone.rcSeqs.subList(0, 3), "counted up per frame");
        assertEquals(4, phone.rcFrames.size(), "every frame reached the phone whole");
    }

    /**
     * Live audio (1.0.45): a pc.34 phone is asked for the sound (AUDIO on, again each second), its config and frames
     * reach the listener; muted, the request stays on for STOP_AFTER_MUTED_MS (here: checked by AudioRequestTest) and
     * the speakers are the caller's.
     */
    @Test
    void liveAudioIsAskedForAndArrives() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        phone.appVersion = "2.3.0-pc.34";
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        List<de.droiddrone.pc.audio.AudioConfig> configs = new CopyOnWriteArrayList<>();
        List<byte[]> frames = new CopyOnWriteArrayList<>();
        link.setAudioListener(new ControlLink.AudioListener() {
            @Override
            public void onAudioConfig(de.droiddrone.pc.audio.AudioConfig config) {
                configs.add(config);
            }

            @Override
            public void onAudioFrame(de.droiddrone.pc.audio.AudioConfig config, byte[] frame, long arrivedMs) {
                frames.add(frame);
            }
        });
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
        waitFor(() -> phone.audioRequests.size() >= 2, 4000, "two audio requests");
        assertTrue(phone.audioRequests.get(0).on, "not muted: on");
        assertEquals(de.droiddrone.common.PcAudio.DEFAULT_KBPS, phone.audioRequests.get(0).kbps);
        assertEquals(ControlLink.AudioState.WAITING, link.audioState());
        phone.sendAudioFrame(new byte[]{1, 2, 3}); // before the config: kept from the listener (it can't be decoded)
        phone.sendAudioConfig();
        waitFor(() -> configs.size() == 1, 2000, "audio config");
        assertTrue(configs.get(0).sameAs(de.droiddrone.pc.audio.AudioConfig.DEFAULT), "48 kHz mono, its AudioSpecificConfig");
        phone.sendAudioFrame(new byte[]{4, 5, 6, 7});
        waitFor(() -> frames.size() == 1, 2000, "audio frame");
        assertArrayEquals(new byte[]{4, 5, 6, 7}, frames.get(0), "the raw frame, without its type byte");
        assertEquals(ControlLink.AudioState.ON, link.audioState());
    }

    /** A phone app older than pc.34 is never sent AUDIO; the window says why there is no sound. */
    @Test
    void anOlderPhoneGetsNoAudioRequest() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        phone.appVersion = "2.3.0-pc.33";
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
        waitFor(() -> link.getTelemetry().getPhonePcBuild() == 33, 5000, "version known");
        Thread.sleep(1500);
        assertTrue(phone.audioRequests.isEmpty(), "no AUDIO to pc.33");
        assertEquals(ControlLink.AudioState.OLD_PHONE, link.audioState());
    }

    /** Nothing from the phone for 2 s: the link counts as lost, well before upstream's 4000 ticks. */
    @Test
    void silenceOfTwoSecondsIsALinkLoss() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
        Thread.sleep(300);
        assertTrue(link.isConnected());
        phone.silent = true;
        long quietFrom = System.currentTimeMillis();
        waitFor(() -> !link.isConnected(), ControlLink.LINK_LOST_MS + 1500, "link lost");
        long took = System.currentTimeMillis() - quietFrom;
        assertTrue(took >= ControlLink.LINK_LOST_MS - 200, "not before the 2 s: " + took + " ms");
        assertEquals(ControlLink.State.CONNECTING, link.getState());
        // the phone back: the handshake again
        phone.silent = false;
        waitFor(() -> link.getState() == ControlLink.State.READY, 6000, "READY again");
    }

    @Test
    void linkLogRecordsTheTimeline(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        for (int i = 0; i < 25; i++) java.nio.file.Files.writeString(dir.resolve(String.format("link-20260101-0000%02d.csv", i)), "old");
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        phone.phoneStateFlags = 0b1001; // channel map known, camera open
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
        waitFor(() -> link.getTelemetry().getStatus() != null, 5000, "FC status");
        java.nio.file.Path file;
        try (LinkLog log = LinkLog.open(dir)) {
            file = log.file();
            short[] sticks = {1500, 1500, 1500, 1000, 1000};
            for (int i = 0; i < 5; i++) {
                link.sendRc(sticks);
                Thread.sleep(20);
            }
            waitFor(() -> {
                FcTelemetry.PhoneState s = link.getTelemetry().getPhoneState();
                return s != null && s.rcWriteAgeMs() == 4 && link.getPing() >= 0;
            }, 3000, "the phone's state after the sticks, and a ping");
            // F-215 (2026-11-26): and the frame as it went out - its mode channel held ("ignore")
            log.sample(link, true, true, 0, sticks, "direct", null, 7, new short[]{1500, 1500, 1500, 1000, (short) 0xFFFF});
            log.event("Joystick lost, test");
        }
        try (var files = java.nio.file.Files.list(dir)) {
            assertEquals(LinkLog.KEEP, files.count(), "only the newest logs are kept");
        }
        List<String> lines = java.nio.file.Files.readAllLines(file);
        assertEquals(LinkLog.HEADER, lines.get(0));
        String[] row = lines.get(1).split(",", -1);
        assertEquals("READY", row[1]);
        assertEquals("5", row[3], "RC frames in the interval");
        assertTrue(Integer.parseInt(row[4]) >= 15, "longest gap between them, ms");
        assertEquals("0", row[8], "no RXLOSS");
        assertEquals("ANGLE MSP", row[11], "the fake FC's arming blocks");
        assertEquals("1000", row[15], "throttle as sent");
        assertEquals("1500 1500 1500 1000 1000", row[16], "every channel as sent");
        assertTrue(Long.parseLong(row[18]) >= -1, "age of the last pong");
        assertEquals("direct", row[19], "Tailscale path");
        List<String> columns = List.of(LinkLog.HEADER.split(","));
        assertEquals("4", row[columns.indexOf("phone_rc_write_age_ms")]);
        assertEquals("3", row[columns.indexOf("phone_rc_in_to_out_ms")]);
        assertEquals("", row[columns.indexOf("phone_rc_seq")], "an old-layout frame: the phone saw no sequence");
        assertEquals("9", row[columns.indexOf("phone_flags")]);
        assertEquals(Integer.toString(Integer.parseInt(row[2]) / 2 + 3), row[columns.indexOf("pc_to_fc_ms")], "half the ping + the phone's in-to-out");
        assertEquals("7", row[columns.indexOf("glfw_poll_max_ms")]);
        assertEquals("event", columns.get(columns.size() - 1), "the event stays the last column");
        // F-215 (2026-11-26): the frame as it went out right before it, unsigned ("ignore" as 65535, not -1)
        assertEquals("sent", columns.get(columns.size() - 2));
        assertEquals("1500 1500 1500 1000 65535", row[columns.indexOf("sent")], "the frame as it went out");
        assertEquals("1500 1500 1500 1000 1000", row[16], "the radio's frame as before");
        // 1.0.70: the picture delay's four columns before those, blank without a figure (no video here)
        assertEquals(List.of("capture_to_send_ms", "video_net_ms", "g2g_ms", "g2g_max_ms"), columns.subList(columns.size() - 6, columns.size() - 2));
        for (int i = 3; i <= 6; i++) assertEquals("", row[row.length - i], columns.get(columns.size() - i));
        assertEquals("sticks_dropped_late", columns.get(columns.size() - 7), "the columns of before stand where they stood");
        assertEquals(LinkLog.HEADER.split(",").length, row.length, "every column in every row");
        assertEquals(LinkLog.HEADER.split(",").length, lines.get(2).replace("\"Joystick lost, test\"", "e").split(",", -1).length,
                "event rows too (the event's own comma is inside quotes)");
        assertTrue(lines.get(2).endsWith(",Joystick lost, test") || lines.get(2).endsWith(",\"Joystick lost, test\""));
    }

    @Test
    void phoneThatStopsForwardingFcDataCountsAsFcLost() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
        assertFalse(link.isFcLost(), "no verdict during the grace period");
        // the fake phone forwards FC data once (with the box names), then goes quiet - like an unplugged OTG cable
        waitFor(() -> link.getTelemetry().getStatus() != null, 5000, "FC data");
        assertFalse(link.isFcLost());
        waitFor(link::isFcLost, ControlLink.FC_GRACE_MS + ControlLink.FC_SILENCE_MS + 2000, "FC lost after the silence");
        assertEquals(ControlLink.State.READY, link.getState(), "the link to the phone itself is still up");
    }

    @Test
    void flightControllerStatusArrivesThroughTheLink() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getTelemetry().getStatus() != null, 8000, "FC status via telemetry");
        FcTelemetry.Status s = link.getTelemetry().getStatus();
        assertEquals(List.of("ANGLE", "MSP"), s.blockers().stream().map(FcTelemetry.Blocker::osdName).toList());
        assertEquals(List.of("ANGLE"), s.activeModes(), "mode names were requested and applied");
    }

    @Test
    void rcGoesOutOnlyWhenTheInputLoopSendsIt() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        short[] sticks = {1500, 1500, 1500, 1000};
        link.start();
        assertFalse(link.sendRc(sticks), "nothing is sent before the phone accepted the config");
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");

        assertTrue(link.sendRc(sticks));
        waitFor(() -> !phone.rcFrames.isEmpty(), 2000, "RC frame");
        Thread.sleep(500);
        assertEquals(1, phone.rcFrames.size(), "no background resends: a stalled input loop means no RC (failsafe)");
    }

    @Test
    @Tag("perf")
    void pacerHoldsItsRateOnWindows() throws Exception {
        Pacer pacer = new Pacer(100);
        long start = System.nanoTime();
        for (int i = 0; i < 50; i++) pacer.await();
        long ms = (System.nanoTime() - start) / 1_000_000;
        // a plain sleep(10) loop takes ~780 ms here (15.6 ms Windows timer ticks)
        assertTrue(ms >= 470 && ms <= 700, "50 ticks at 100 Hz took " + ms + " ms"); // wide enough for CI machines
    }

    /** The camera always gets a steady 30 fps, whatever the phone app or the settings file says. */
    @Test
    void cameraAlwaysRunsAtASteady30() throws Exception {
        for (String version : new String[]{"2.3.0-pc.12", "2.3.0-pc.11", null}) {
            phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
            phone.appVersion = version;
            PcConfig config = PcConfig.defaults();
            config.set("cameraFpsMin", "60"); // an old settings file: ignored
            config.set("cameraFpsMax", "60");
            link = new ControlLink(config, InetAddress.getLoopbackAddress(), phonePort, pcPort);
            link.start();
            waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
            assertEquals(30, phone.config.cameraFpsMin, "phone app " + version);
            assertEquals(30, phone.config.cameraFpsMax);
            link.close();
            phone.close();
        }
        link = null;
        phone = null;
    }

    @Test
    void keyFrameRequestsReachThePhoneAtMostEvery1Point5Seconds() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
        for (int i = 0; i < 40; i++) {
            link.requestKeyFrame();
            Thread.sleep(50);
        }
        waitFor(() -> phone.keyFrameRequests.get() >= 2, 2000, "requests at the phone");
        assertTrue(phone.keyFrameRequests.get() <= 2, "2 s of asking: " + phone.keyFrameRequests.get());
        assertEquals(phone.keyFrameRequests.get(), link.getKeyFrameRequests());
    }

    /**
     * 1.0.64: the request went once, unnumbered, and counted as sent - lost on the link that had just damaged a frame,
     * the next one was 1.5-6 s off. It goes three times now, a ping tick apart; the phone makes one key frame of them.
     */
    @Test
    void aKeyFrameRequestLostOnTheWayStillGetsItsKeyFrame() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
        phone.dropKeyFrameRequests.set(1);
        long asked = System.nanoTime();
        link.requestKeyFrame();
        assertTrue((System.nanoTime() - asked) / 1_000_000 < 20, "the one who asks never waits for the copies");
        waitFor(() -> phone.keyFrameRequests.get() == 1, 1000, "a key frame from the second copy");
        waitFor(() -> phone.keyFramePackets.get() == 1 + ControlLink.KEY_FRAME_REPEATS, 1000, "three packets in all");
        Thread.sleep(300);
        assertEquals(1 + ControlLink.KEY_FRAME_REPEATS, phone.keyFramePackets.get(), "and no more");
        assertEquals(1, phone.keyFrameRequests.get(), "one key frame, not three");
        assertEquals(1, link.getKeyFrameRequests(), "one request in the link log's count");
    }

    /**
     * 1.0.64: the profile is unnumbered and went once with each config. Lost while the config (resent until taken)
     * got through, the phone kept the last session's flags - key frames twice, parity, H.264 - under a PC on normal.
     */
    @Test
    void aVideoProfileLostWithTheFirstConfigIsSentAgain() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        phone.videoProfile = 1 | 2 | 4; // left in bad coverage mode by the session before
        phone.dropProfiles.set(1);
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
        waitFor(() -> phone.videoProfile == 0, 2000, "the normal profile, from the copy after the config");
        assertFalse(phone.configs.isEmpty());
    }

    /** 1.0.64: the Disconnect went once, unnumbered: lost, the phone streamed on until its own 4 s timeout. */
    @Test
    void theDisconnectGoesThreeTimes() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
        long t0 = System.nanoTime();
        link.close();
        long tookMs = (System.nanoTime() - t0) / 1_000_000;
        waitFor(() -> phone.disconnects.get() == ControlLink.DISCONNECT_SENDS, 1000, "three Disconnects at the phone");
        assertTrue(tookMs < 500, "close() took " + tookMs + " ms");
        // the port is free the moment close() returns: the name service and a reconnect bind it at once
        new DatagramSocket(pcPort).close();
    }

    /**
     * 1.0.64: the way to the phone dies right after a reconnect, before the new session's first pong, while the
     * phone's telemetry goes on. "No pong for 4.5 s" only counted pongs since the last READY: none came, so it never
     * fired, and the link sat READY with every stick frame dropped. Measured from the reconnect now.
     */
    @Test
    void aPhoneThatHearsNothingRightAfterAReconnectIsConnectedToAgain() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        phone.phoneStateFlags = 0; // it has telemetry to send
        phone.telemetryWithoutSession = true;
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
        waitFor(() -> link.getPing() >= 0, 3000, "pongs on this link");
        phone.silent = true;
        waitFor(() -> !link.isConnected(), ControlLink.LINK_LOST_MS + 1500, "link lost");
        int lost = phone.connects.get();
        waitFor(() -> phone.connects.get() > lost, 2000, "a Connect: the session thread has seen the loss");
        phone.deafAfterConfig = true; // back, and deaf as soon as the handshake is through
        phone.silent = false;
        waitFor(() -> link.getState() == ControlLink.State.READY && phone.deaf, 3000, "READY again, the phone deaf");
        waitFor(() -> !link.isConnected(), ControlLink.PONG_LOST_MS + 2500, "no pong since the reconnect is a link loss");
        int connects = phone.connects.get();
        Thread.sleep(500);
        assertTrue(phone.connects.get() > connects, "the Connects go out");
        phone.deafAfterConfig = false;
        phone.deaf = false;
        waitFor(() -> link.getState() == ControlLink.State.READY, 3000, "READY again by itself");
        Thread.sleep(ControlLink.PONG_LOST_MS + 500);
        assertEquals(ControlLink.State.READY, link.getState(), "and it stays up");
    }

    /**
     * 1.0.64: what RcSession watches after a loss - nothing says the phone hears this PC: no pong for a second while
     * its telemetry still comes (the link still READY), or the link not READY at all.
     */
    @Test
    void sticksUnheardSaysWhenNothingShowsThePhoneHearsThisPc() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        phone.phoneStateFlags = 0; // it has telemetry to send
        phone.telemetryWithoutSession = true;
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        assertFalse(link.sticksUnheard(), "not started");
        link.start();
        assertFalse(link.sticksUnheard(), "never up yet: no sticks either");
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
        waitFor(() -> link.getPing() >= 0, 3000, "pongs on this link");
        Thread.sleep(300);
        assertFalse(link.sticksUnheard());
        phone.deaf = true; // one way: it hears nothing, its telemetry goes on
        waitFor(link::sticksUnheard, ControlLink.PONG_SILENCE_MS + 1500, "no pong for a second");
        assertEquals(ControlLink.State.READY, link.getState(), "long before the link counts as lost");
        phone.deaf = false;
        waitFor(() -> !link.sticksUnheard(), 2000, "pongs again");
        phone.silent = true;
        waitFor(() -> link.getState() != ControlLink.State.READY, ControlLink.LINK_LOST_MS + 1500, "link lost");
        assertTrue(link.sticksUnheard());
        assertTrue(link.sticksWanted(), "and the sticks still go out");
        link.setDormant(true);
        assertFalse(link.sticksUnheard(), "asleep on purpose: no sticks, nothing to watch");
    }

    /** F-200 (2026-11-26, the pilot's SITL session): an overwatching phone was logged "Phone in DEEP SLEEP". */
    @Test
    void aDormantPhoneIsLoggedInTheModeItIsIn() {
        assertEquals("Drone in OVERWATCH: quiet until it is woken.", ControlLink.dormantLine(true));
        assertEquals("Drone in DEEP SLEEP: quiet until it is woken.", ControlLink.dormantLine(false));
    }

    /**
     * 1.0.64: the mode names - without them the armed state is unknown, and the sticks' start waits for it - are asked
     * for again after 1 s, not 2: their answer is an unnumbered telemetry packet, lost like any other.
     */
    @Test
    void lostModeNamesAreAskedForAgainWithinASecond() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        phone.dropBoxNames.set(1);
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getFcInfo() != null, 5000, "FC info");
        long t0 = System.nanoTime();
        waitFor(() -> link.getTelemetry().hasBoxNames(), 5000, "the mode names, from the second request");
        long tookMs = (System.nanoTime() - t0) / 1_000_000;
        assertTrue(tookMs < 1800, "names " + tookMs + " ms after the FC info (2 s and more before)");
        waitFor(() -> link.getTelemetry().isDisarmedNow(MonoClock.ms(), 2000), 1000, "and with them the armed state");
    }

    /**
     * 1.0.64, on a real link: the sticks don't start on "throttle low, arm off" before the flight controller has said
     * whether it is armed (the app as the pilot starts it: RcSession's public constructor).
     */
    @Test
    void theSticksWaitForTheFlightControllersWordOnARealLink() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        RcMapper five = new RcMapper(new String[]{"axis0", "axis1", "axis2", "axis3", "axis4"});
        List<String> said = new CopyOnWriteArrayList<>();
        RcSession session = new RcSession(link, five, said::add, new ArmSwitch(4, List.of(new int[]{1700, 2100})));
        Joystick.State atRest = new Joystick.State(new float[]{0, 0, 0, -1f, -1f}, new boolean[0]);
        link.start();
        boolean reading = false;
        long end = System.currentTimeMillis() + 8000;
        while (!session.isRcEnabled() && System.currentTimeMillis() < end) {
            session.onInput(atRest);
            if ("READING FC".equals(session.waitingFor())) {
                reading = true;
                assertTrue(phone.rcFrames.isEmpty(), "no frame while the FC's state is unknown");
            }
            Thread.sleep(5);
        }
        assertTrue(session.isRcEnabled(), "started: " + said);
        assertTrue(reading, "READING FC was shown meanwhile");
        assertTrue(link.getTelemetry().isDisarmedNow(MonoClock.ms(), RcSession.FC_ARMED_FRESH_MS + 200), "on the FC's DISARMED, not before");
        assertEquals("Throttle low, arm switch off - RC output enabled.", said.get(said.size() - 1));
        session.onInput(atRest);
        waitFor(() -> !phone.rcFrames.isEmpty(), 2000, "frames at the phone");
    }

    /**
     * 1.0.64: a sleeping phone's hello got its queued fleet mode and, right behind it, "sleep on" - which closes the
     * phone's window. The mode packet lost, the answer through: the mode waited a whole check interval more. A hello
     * that gets a mode gets no "sleep on"; the window stays open and the next hello (1.5 s on) gets the mode again.
     */
    @Test
    void aHelloThatGetsAFleetModeGetsNoSleepOn() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
        link.setDormant(true);
        phone.sleep();
        waitFor(() -> !link.isConnected(), 4000, "link lost");
        byte[] mode = de.droiddrone.common.FleetProtocol.request("DD",
                new de.droiddrone.common.FleetProtocol.Request(7, ControlLink.POWER_DEEP_SLEEP, 5, 0, 0, 0, pcPort));
        java.util.concurrent.atomic.AtomicReference<byte[]> queued = new java.util.concurrent.atomic.AtomicReference<>(mode);
        link.setFleetHello((address, hello) -> queued.get());
        phone.sendSleepHello(67, true, 5);
        waitFor(() -> phone.fleetModes.size() == 1, 8000, "the queued mode");
        assertArrayEquals(mode, phone.fleetModes.get(0));
        phone.sendSleepHello(67, true, 5); // the same window's next hello: the mode again
        waitFor(() -> phone.fleetModes.size() == 2, 8000, "the mode again");
        Thread.sleep(300);
        assertTrue(phone.sleepAnswers.isEmpty(), "no sleep on while the mode is still to be taken: " + phone.sleepAnswers);
        queued.set(null); // the phone's hello shows it taken: nothing queued any more
        phone.sendSleepHello(67, true, 5);
        waitFor(() -> phone.sleepAnswers.size() == 1, 8000, "sleep on, once the mode is through");
        assertEquals(0, phone.sleepAnswers.get(0));
        assertEquals(2, phone.fleetModes.size());
        // "wake" is never held back
        queued.set(mode);
        link.setDormant(false);
        phone.sendSleepHello(67, true, 5);
        waitFor(() -> phone.sleepAnswers.size() == 2, 8000, "wake");
        assertEquals(1, phone.sleepAnswers.get(1));
    }

    /** 1.0.64: the same for another phone's hello while this link holds the port. */
    @Test
    void anotherPhonesHelloThatGetsAFleetModeGetsNoSleepOn() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
        byte[] mode = de.droiddrone.common.FleetProtocol.request("DD",
                new de.droiddrone.common.FleetProtocol.Request(8, ControlLink.POWER_DEEP_SLEEP, 5, 0, 0, 0, pcPort));
        java.util.concurrent.atomic.AtomicReference<byte[]> queued = new java.util.concurrent.atomic.AtomicReference<>(mode);
        link.setFleetHello((address, hello) -> queued.get());
        link.setForeignSleepHandler((address, hello) -> false); // the window's answer: sleep on
        byte[] hello = {ControlLink.SLEEP_HELLO, 67, 1, 5, 0x0F, (byte) 0xA0};
        try (DatagramSocket other = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            other.setSoTimeout(700);
            DatagramPacket in = new DatagramPacket(new byte[64], 64);
            other.send(new DatagramPacket(hello, hello.length, InetAddress.getLoopbackAddress(), pcPort));
            other.receive(in);
            assertEquals(de.droiddrone.common.FleetProtocol.MODE, in.getData()[0], "the queued mode");
            assertThrows(java.net.SocketTimeoutException.class, () -> other.receive(in), "and no sleep on behind it");
            queued.set(null);
            other.send(new DatagramPacket(hello, hello.length, InetAddress.getLoopbackAddress(), pcPort));
            in.setLength(64);
            other.receive(in);
            assertEquals(ControlLink.SLEEP_ANSWER, in.getData()[0]);
            assertEquals(0, in.getData()[1], "nothing queued: sleep on, as ever");
        }
    }

    /**
     * 1.0.64: on a path with a round trip over a second the Connects (every 150 ms) kept going out until the first
     * answer was back; the phone takes those of one second as one session and starts another on each later one, and
     * this side started its numbering over at every answer. Known slow (the last ping over 700 ms), they go in rounds.
     */
    @Test
    void connectsOnASlowPathGoInRoundsThatWaitForTheAnswer() throws Exception {
        // the last pong 2 s old, as when a loss is seen
        assertEquals(0, ControlLink.connectRoundMs(ControlLink.SLOW_PATH_PING_MS, 2000), "a fast path: no rounds");
        for (long t = 0; t < 10_000; t += 50) assertFalse(ControlLink.connectHeld(t, 0), "a fast path: as before");
        long round = ControlLink.connectRoundMs(1200, 2000);
        assertEquals(1800, round, "1.5 round trips");
        assertFalse(ControlLink.connectHeld(Long.MAX_VALUE, round), "no round yet: the first Connect goes at once");
        for (long t = 0; t < ControlLink.CONNECT_BURST_MS; t += 50) assertFalse(ControlLink.connectHeld(t, round), "the burst");
        for (long t = ControlLink.CONNECT_BURST_MS; t < round; t += 50) assertTrue(ControlLink.connectHeld(t, round), "waiting for the answer at " + t);
        assertFalse(ControlLink.connectHeld(round, round), "the next round");
        assertEquals(ControlLink.SLOW_PATH_WAIT_MAX_MS, ControlLink.connectRoundMs(10_000, 0), "never longer without a Connect");
        assertTrue(ControlLink.CONNECT_BURST_MS + 200 < de.droiddrone.common.SessionGate.SAME_SESSION_MS,
                "a burst is one session to the phone");
        // never past the phone's own session timeout after the last pong: until then it takes the sticks without a
        // Connect; once it may have let go, the sticks wait for one - at full pace
        assertEquals(1000, ControlLink.connectRoundMs(1200, ControlLink.PHONE_SESSION_MS - 1000));
        assertEquals(0, ControlLink.connectRoundMs(1200, ControlLink.PHONE_SESSION_MS));
        assertEquals(0, ControlLink.connectRoundMs(1200, Long.MAX_VALUE), "no pong ever");
        for (long age = ControlLink.PHONE_SESSION_MS - ControlLink.CONNECT_BURST_MS; age < 20_000; age += 100) {
            long late = ControlLink.connectRoundMs(5000, age);
            for (long t = 0; t < 5000; t += 50) assertFalse(ControlLink.connectHeld(t, late), "pong " + age + " ms old: no wait");
        }

        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        phone.pongDelayMs = 900;
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
        waitFor(() -> link.getPing() > ControlLink.SLOW_PATH_PING_MS, 5000, "a slow ping");
        phone.silent = true;
        int before = phone.connects.get();
        waitFor(() -> !link.isConnected(), ControlLink.LINK_LOST_MS + 1500, "link lost");
        // the round: Connects for 0.6 s, then none until 1.35 s (1.5 x the 900 ms ping) after its first
        Thread.sleep(ControlLink.CONNECT_BURST_MS + 150);
        int burst = phone.connects.get() - before;
        assertTrue(burst >= 2, "the burst went out at once: " + burst);
        Thread.sleep(350);
        assertEquals(burst, phone.connects.get() - before, "none while the answer may be on its way (one every 150 ms before)");
        waitFor(() -> phone.connects.get() - before > burst, 2000, "the next round");
    }

    /** DEEP SLEEP: the mode reaches the phone; while the PC is dormant no Connect goes out; WAKE brings the link back. */
    @Test
    void powerModeReachesThePhoneAndADormantLinkSendsNoConnect() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
        link.sendPowerMode(ControlLink.POWER_DEEP_SLEEP, 2);
        // the waits are long: the release runner is slow and a thread may get no turn for a second or more
        waitFor(() -> !phone.powerModes.isEmpty(), 8000, "the power mode at the phone");
        assertArrayEquals(new int[]{ControlLink.POWER_DEEP_SLEEP, 2}, phone.powerModes.get(0));
        // the phone sleeps (silent, its socket closed); this PC, told so, keeps quiet: a Connect in a listening
        // window would wake it
        link.setDormant(true);
        phone.sleep();
        waitFor(() -> !link.isConnected(), 4000, "link lost");
        int before = phone.connects.get();
        Thread.sleep(1500);
        assertEquals(before, phone.connects.get(), "no Connect while dormant");
        // the phone's check window: "still here" with its battery; the dormant PC says sleep on
        phone.sendSleepHello(67, true, 5);
        waitFor(() -> !phone.sleepAnswers.isEmpty(), 8000, "the PC's answer to the hello");
        assertEquals(0, phone.sleepAnswers.get(0), "dormant: sleep on");
        ControlLink.SleepHello hello = link.getSleepHello();
        assertNotNull(hello);
        assertEquals(67, hello.batteryPercent());
        assertTrue(hello.charging());
        assertEquals(5, hello.nextCheckMin());
        assertEquals(0x0FA0, hello.milliVolts());
        assertEquals(before, phone.connects.get(), "a hello wakes nothing while dormant");
        // WAKE: the next hello is answered with 1, the Connects resume, and the phone, listening again, takes one
        link.setDormant(false);
        phone.sendSleepHello(66, false, 5);
        waitFor(() -> phone.sleepAnswers.size() >= 2, 8000, "the second answer");
        assertEquals(1, phone.sleepAnswers.get(1), "after WAKE: wake");
        phone.silent = false;
        waitFor(() -> phone.connects.get() > before, 8000, "a Connect after WAKE");
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "the link back");
    }

    /** A weak link (the phone's bitrate setting low for 5 s): bad coverage mode, 640x360; the sticks keep going. */
    @Test
    void aWeakLinkSwitchesToBadCoverageMode() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        phone.encoderBitRate = 250_000;
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
        assertEquals(1280, phone.config.cameraWidth);
        waitFor(() -> phone.config.cameraWidth == 640, (int) TierPolicy.LOW_RES_AFTER_MS + 3000, "640x360");
        assertTrue(link.isRobust());
        waitFor(() -> phone.videoProfile > 0 && (phone.videoProfile & 1) == 1, 2000, "key frames twice");
        assertEquals(ControlLink.ROBUST_MAX_STEP, link.maxBitrateStep(), "up to 1 Mbit/s");
        assertEquals(1_000_000, de.droiddrone.pc.video.BitrateControl.STEPS_BPS[ControlLink.ROBUST_MAX_STEP]);
        assertEquals(2 | 4, phone.videoProfile & 6, "a parity per group, H.264 (the setting is H.265)");
        assertEquals(ControlLink.State.READY, link.getState(), "still flying");
        int rcBefore = phone.rcFrames.size();
        assertTrue(link.sendRc(new short[]{1500, 1500, 1500, 1000}), "sticks go out during the switch");
        waitFor(() -> phone.rcFrames.size() > rcBefore, 2000, "sticks at the phone");
    }

    /** The phone ignores the switch (its config arrives, the picture stays): the PC sends the size again. */
    @Test
    void aSwitchThePhoneDidntMakeIsSentAgain() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        phone.encoderBitRate = 250_000;
        phone.videoStream = TestStreams.h264(320, 240, 600, 10); // the stream stays 320 wide: the switch is never made
        ControlLinkTest.CapturingSink sink = new ControlLinkTest.CapturingSink();
        try (VideoPipeline video = new VideoPipeline(sink, () -> 30)) {
            PcConfig config = PcConfig.defaults();
            config.set("cameraWidth", "320");
            config.set("cameraHeight", "240");
            link = new ControlLink(config, InetAddress.getLoopbackAddress(), phonePort, pcPort);
            link.setVideoListener(video, false);
            video.attach(link);
            link.start();
            waitFor(() -> link.isRobust(), (int) TierPolicy.LOW_RES_AFTER_MS + 4000, "switched down");
            int after = phone.configs.size();
            waitFor(() -> phone.configs.size() >= after + 2, (int) ControlLink.VERIFY_AFTER_MS + 3000, "sent again");
            assertEquals(240, phone.configs.get(phone.configs.size() - 1).cameraWidth, "the small size again");
        }
    }

    /**
     * 2026-11-25 (test day, AG-REC): the whole round of "Video size not applied yet: resending (1..3)" - a phone that never
     * makes the size (the lab's virtual drone kept 480 wide under SHARP): the size goes out again VERIFY_TRIES times,
     * VERIFY_AFTER_MS apart, then the pilot is told once and nothing more is sent.
     */
    @Test
    void aSizeThePhoneNeverMakesIsSentThreeTimesThenThePilotIsTold() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        phone.videoStream = TestStreams.h264(320, 240, 900, 10); // 30 s of a stream that stays 320 wide
        ControlLinkTest.CapturingSink sink = new ControlLinkTest.CapturingSink();
        List<String> events = new CopyOnWriteArrayList<>();
        try (VideoPipeline video = new VideoPipeline(sink, () -> 30)) {
            PcConfig config = PcConfig.defaults();
            config.set(ControlLink.VIDEO_MODE_KEY, "sharp");
            link = new ControlLink(config, InetAddress.getLoopbackAddress(), phonePort, pcPort);
            link.setEvents(events::add);
            link.setVideoListener(video, false);
            video.attach(link);
            link.start();
            waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
            int atReady = phone.configs.size();
            assertEquals(1920, phone.configs.get(atReady - 1).cameraWidth, "the sharp size from the first config");
            String kept = "Video: the device kept the picture size (320 wide).";
            waitFor(() -> events.contains(kept), (int) (ControlLink.VERIFY_AFTER_MS * (ControlLink.VERIFY_TRIES + 1)) + 4000,
                    "the pilot told: " + events);
            int resent = phone.configs.size() - atReady;
            assertEquals(ControlLink.VERIFY_TRIES, resent, "sent again " + ControlLink.VERIFY_TRIES + " times");
            assertTrue(phone.configs.subList(atReady, phone.configs.size()).stream().allMatch(c -> c.cameraWidth == 1920), "the sharp size each time");
            Thread.sleep(ControlLink.VERIFY_AFTER_MS + 1000);
            assertEquals(atReady + resent, phone.configs.size(), "nothing more once told");
            assertEquals(1, events.stream().filter(kept::equals).count(), "told once");
        }
    }

    @Test
    void videoRobustAndSharpAreObeyedAtOnce() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        PcConfig config = PcConfig.defaults();
        config.set(ControlLink.VIDEO_MODE_KEY, "robust");
        link = new ControlLink(config, InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
        waitFor(() -> phone.config.cameraWidth == 640 && phone.videoProfile > 0 && (phone.videoProfile & 1) == 1, 3000, "bad coverage mode from the start");
        assertEquals(640, phone.configs.get(0).cameraWidth, "the very first config already carries the small size (1.0.33)");
        assertEquals(4, PcConfig.defaults().getBitrateLimitMbps());
        link.setVideoMode(ControlLink.VideoMode.SHARP);
        waitFor(() -> phone.config.cameraWidth == 1920 && phone.videoProfile == 0, 3000, "the sharp picture (1.0.34)");
        assertEquals(ControlLink.Tier.SHARP, link.getTier());
        assertEquals(7, link.maxBitrateStep(), "the sharp 8 Mbit/s");
        assertEquals(8_000_000, de.droiddrone.pc.video.BitrateControl.STEPS_BPS[link.maxBitrateStep()]);
        assertFalse(link.isRobust());
        // the pilot (1.0.39): ROBUST did nothing while the sharp tier was on - every choice takes at once, from any tier
        link.setVideoMode(ControlLink.VideoMode.ROBUST);
        waitFor(() -> phone.config.cameraWidth == 640 && (phone.videoProfile & 1) == 1, 3000, "ROBUST straight from the sharp tier");
        assertEquals(ControlLink.Tier.ROBUST, link.getTier());
        link.setVideoMode(ControlLink.VideoMode.SURVIVAL);
        waitFor(() -> phone.config.cameraWidth == 480 && phone.config.cameraFpsMax == 15, 3000, "SURVIVAL: 480x270 at 15 fps");
        assertEquals(ControlLink.SURVIVAL_MAX_STEP, link.maxBitrateStep());
        link.setVideoMode(ControlLink.VideoMode.NORMAL);
        waitFor(() -> phone.config.cameraWidth == 1280 && phone.config.cameraFpsMax == 30 && phone.videoProfile == 0, 3000, "NORMAL: 1280x720");
        assertEquals(ControlLink.Tier.NORMAL, link.getTier());
        assertEquals(5, link.maxBitrateStep(), "the set 4 Mbit/s");
    }

    @Test
    void everyVideoChoiceHoldsItsTier() {
        assertNull(ControlLink.VideoMode.AUTO.forced());
        for (ControlLink.VideoMode m : ControlLink.VideoMode.values()) {
            if (m != ControlLink.VideoMode.AUTO) assertEquals(m.name(), m.forced().name(), "a button for every tier AUTO can pick");
        }
        assertEquals(ControlLink.Tier.values().length + 1, ControlLink.VideoMode.values().length);
        assertEquals(ControlLink.VideoMode.ROBUST, ControlLink.VideoMode.parse("robust"), "the saved settings still read");
        assertEquals(ControlLink.VideoMode.AUTO, ControlLink.VideoMode.parse(null));
    }

    /**
     * The calm that earns the sharp tier is counted from the session's start (1.0.53): the tier's start time and the
     * last stall began at 0, so a phone already at the normal top went sharp on the first tick - an 8 Mbit/s burst on
     * a link nobody had judged yet.
     */
    @Test
    void autoWaitsTheWholeCalmBeforeTheSharpTier() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        phone.encoderBitRate = 4_000_000; // at the normal top from the start
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.setSharpAfterMsForTest(4000);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
        Thread.sleep(2000); // telemetry with the bitrate has come, half the calm has passed
        assertEquals(ControlLink.Tier.NORMAL, link.getTier(), "not sharp before the calm has lasted");
        waitFor(() -> link.getTier() == ControlLink.Tier.SHARP, 6000, "sharp once it has");
    }

    /**
     * AUTO earns the sharp tier (1.0.34): calm at the normal top bitrate, no stall, for SHARP_AFTER_MS - then the
     * sharp size and limit go out. A stall ends it at once: back to the normal picture, from where bad coverage mode
     * is judged as before.
     */
    @Test
    void autoGoesSharpWhenTheLinkIsCalmAndBackAtAStall() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        phone.encoderBitRate = 4_000_000; // the phone sits at the normal top
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.setSharpAfterMsForTest(1500);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
        assertEquals(1280, phone.configs.get(0).cameraWidth, "a session starts on the normal picture");
        waitFor(() -> link.getTier() == ControlLink.Tier.SHARP && phone.config.cameraWidth == 1920, 5000, "sharp after the calm");
        assertEquals(7, link.maxBitrateStep(), "up to 8 Mbit/s");
        assertEquals(0, phone.videoProfile, "no bad coverage flags in the sharp tier");
        phone.silent = true; // a stall: no pong for STALL_EVENT_MS, well under a link loss
        Thread.sleep(TierPolicy.STALL_EVENT_MS + 400);
        phone.silent = false;
        waitFor(() -> link.getTier() == ControlLink.Tier.NORMAL && phone.config.cameraWidth == 1280, 3000, "the normal picture after the stall");
        assertEquals(5, link.maxBitrateStep(), "the set 4 Mbit/s");
    }

    /**
     * With a spectator watching, AUTO stays on the normal picture and leaves the sharp one: the relay sends the picture
     * out again through this PC's upload, and at 8 Mbit/s the ping to the drone went from 50 to 300 - 700 ms (2026-11-05).
     */
    @Test
    void autoStaysOffTheSharpTierWhileSomeoneWatches() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        phone.encoderBitRate = 4_000_000;
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.setSharpAfterMsForTest(1500);
        link.setWatchersForTest(1);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
        Thread.sleep(3500); // well past the calm that earns the sharp tier
        assertEquals(ControlLink.Tier.NORMAL, link.getTier(), "no sharp tier while watched");
        link.setWatchersForTest(0);
        waitFor(() -> link.getTier() == ControlLink.Tier.SHARP && phone.config.cameraWidth == 1920, 5000, "sharp once nobody watches");
        link.setWatchersForTest(1);
        waitFor(() -> link.getTier() == ControlLink.Tier.NORMAL && phone.config.cameraWidth == 1280, 3000, "back to the normal picture when someone watches");
    }

    /** A phone that reports no bitrate setting (older than pc.13) is never judged calm at the top: no sharp tier. */
    @Test
    void aPhoneThatReportsNoBitrateNeverGoesSharp() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.setSharpAfterMsForTest(500);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
        Thread.sleep(2500);
        assertEquals(ControlLink.Tier.NORMAL, link.getTier());
        assertTrue(phone.configs.stream().allMatch(c -> c.cameraWidth == 1280));
    }

    /**
     * The phone keeps its video profile across sessions (pc.26 never clears it): a phone left in bad coverage mode by
     * the session before would send key frames twice, parity and H.264 to a PC that takes it for normal. So the profile
     * goes out with the first config of every session, the normal one too (1.0.34).
     */
    /**
     * 1.0.70: with the video shown, the profile asks for frame times (bit 3) in every tier - and bits 0-2, all a phone
     * app before pc.53 reads, are what 1.0.66 sent: nothing on the normal picture, 1 | 2 | 4 in bad coverage mode.
     */
    @Test
    void theProfileAsksForFrameTimesInEveryTierAndLeavesTheOlderBitsAsTheyWere() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        PcConfig config = PcConfig.defaults();
        config.set(ControlLink.VIDEO_MODE_KEY, "NORMAL");
        link = new ControlLink(config, InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.setVideoListener(new ControlLink.VideoListener() {
            @Override
            public void onVideoConfig(int width, int height, boolean hevc, boolean frontCamera, byte[] codecConfig) {
            }

            @Override
            public void onVideoFragment(boolean keyFrame, short frameNum, int offset, int frameSize, byte[] buf, int dataOffset, int length) {
            }
        }, true);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY && phone.videoProfileRaw >= 0, 5000, "link READY, a profile");
        assertEquals(ControlLink.PROFILE_FRAME_TIMES, phone.videoProfileRaw & ControlLink.PROFILE_FRAME_TIMES, "frame times asked for");
        assertEquals(0, phone.videoProfile, "the normal picture: bits 0-2 as 1.0.66 sent them");
        link.setVideoMode(ControlLink.VideoMode.ROBUST);
        waitFor(() -> phone.videoProfile == (1 | 2 | 4), 3000, "bad coverage mode: key frames twice, parity per group, H.264");
        assertEquals(ControlLink.PROFILE_FRAME_TIMES, phone.videoProfileRaw & ControlLink.PROFILE_FRAME_TIMES, "and frame times there too");
        link.setVideoMode(ControlLink.VideoMode.SHARP);
        waitFor(() -> phone.videoProfile == 0 && link.getTier() == ControlLink.Tier.SHARP, 3000, "the sharp tier: bits 0-2 clear again");
        assertEquals(ControlLink.PROFILE_FRAME_TIMES, phone.videoProfileRaw & ControlLink.PROFILE_FRAME_TIMES);
    }

    /** Without a video listener nothing is shown, so nothing is asked: the profile is 1.0.66's to the bit. */
    @Test
    void aLinkWithoutVideoAsksForNoFrameTimes() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY && phone.videoProfileRaw >= 0, 5000, "link READY, a profile");
        assertEquals(0, phone.videoProfileRaw);
    }

    /**
     * 1.0.71, the session id on the wire: one id for the Connects of a try, the next id for a try unanswered for a
     * second, and a new one after every session that was up. F-001 (the pilot, 2026-11-20): a second only while the
     * phone is heard - one heard not at all keeps its id 4 s (a link dead one way: a session a second on the phone).
     */
    @Test
    void theConnectCarriesOneIdATryAndANewOneAfterASession() throws Exception {
        try (DatagramSocket phoneSocket = new DatagramSocket(phonePort, InetAddress.getLoopbackAddress())) {
            phoneSocket.setSoTimeout(100);
            link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
            link.start();
            byte[] buf = new byte[1200];
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            List<Long> ids = new java.util.ArrayList<>(), firstAt = new java.util.ArrayList<>(), lastAt = new java.util.ArrayList<>();
            byte[] connect = null;
            long start = System.currentTimeMillis();
            long unheard = de.droiddrone.common.SessionGate.Ids.UNHEARD_KEEP_MS;
            while (System.currentTimeMillis() - start < 2 * unheard + 700) { // a phone that answers nothing, heard not at all
                try {
                    phoneSocket.receive(p);
                } catch (java.net.SocketTimeoutException e) {
                    continue;
                }
                if (p.getLength() < 1 || buf[0] != UdpCommon.Connect) continue;
                connect = java.util.Arrays.copyOf(buf, p.getLength());
                long id = de.droiddrone.common.SessionGate.sessionId(connect, connect.length), at = System.currentTimeMillis() - start;
                assertNotEquals(de.droiddrone.common.SessionGate.NO_ID, id, "every Connect carries one");
                assertEquals(0, connect[connect.length - 1], "and the byte for the phone's answer, 0");
                if (ids.isEmpty() || ids.get(ids.size() - 1) != id) {
                    ids.add(id);
                    firstAt.add(at);
                    lastAt.add(at);
                } else {
                    lastAt.set(lastAt.size() - 1, at);
                }
            }
            assertTrue(ids.size() >= 2 && ids.size() <= 3, "heard not at all: a new id about every 4 s: " + ids + " first sent at " + firstAt);
            for (int i = 1; i < ids.size(); i++) {
                assertEquals((ids.get(i - 1) + 1) & 0xFFFFFFFFL, ids.get(i), "counted up, try by try");
                assertTrue(firstAt.get(i) - firstAt.get(i - 1) >= unheard - 60, "a try is kept 4 s: " + firstAt);
            }
            assertTrue(lastAt.get(0) - firstAt.get(0) <= unheard + 400, "the first try's Connects: " + firstAt.get(0) + " - " + lastAt.get(0));
            // now the phone is heard (anything at all from it; here a datagram the PC does not know) but still answers no
            // Connect: its answers may be what is lost - a new id after a second, as before F-001
            long heardFrom = System.currentTimeMillis(), lastBefore = ids.get(ids.size() - 1), newer = -1, newerAt = -1;
            byte[] noise = {(byte) 0x7E, 0, 0, 0, 0, 0};
            while (newer < 0 && System.currentTimeMillis() - heardFrom < 3000) {
                phoneSocket.send(new DatagramPacket(noise, noise.length, InetAddress.getLoopbackAddress(), pcPort));
                try {
                    phoneSocket.receive(p);
                } catch (java.net.SocketTimeoutException e) {
                    continue;
                }
                if (p.getLength() < 1 || buf[0] != UdpCommon.Connect) continue;
                long id = de.droiddrone.common.SessionGate.sessionId(buf, p.getLength());
                if (id != lastBefore) {
                    newer = id;
                    newerAt = System.currentTimeMillis() - heardFrom;
                    connect = java.util.Arrays.copyOf(buf, p.getLength());
                }
            }
            assertEquals((lastBefore + 1) & 0xFFFFFFFFL, newer, "heard: the next id");
            assertTrue(newerAt <= de.droiddrone.common.SessionGate.SAME_SESSION_MS + 600, "within about a second of being heard: " + newerAt + " ms");
            ids.add(newer);
            // answered as a phone app before pc.53 answers: the Connect back as it came - taken, whatever its id
            long lastId = ids.get(ids.size() - 1);
            byte[] answer = connect;
            phoneSocket.send(new DatagramPacket(answer, answer.length, InetAddress.getLoopbackAddress(), pcPort));
            waitFor(() -> link.getSessionStarts() == 1, 2000, "the answer starts the session");
            // nothing more comes: 2 s later the link counts as lost, and the next try has an id of its own - at once
            long next = -1;
            long until = System.currentTimeMillis() + 6000;
            while (next < 0 && System.currentTimeMillis() < until) {
                try {
                    phoneSocket.receive(p);
                } catch (java.net.SocketTimeoutException e) {
                    continue;
                }
                if (p.getLength() > 0 && buf[0] == UdpCommon.Connect) next = de.droiddrone.common.SessionGate.sessionId(buf, p.getLength());
            }
            assertEquals((lastId + 1) & 0xFFFFFFFFL, next, "a session was up: the id is spent");
        }
    }

    /**
     * A damaged answer to a Connect (found by the protocol fuzz, 2026-11-24): the receive buffer refuses it, and it
     * starts nothing here either - the phone's own answers after it are taken as ever. The link's own receive thread
     * (never started: no session thread, no Connects of its own), on a socket that hands it the datagrams one by one.
     */
    @Test
    void aDamagedAnswerStartsNothingAndTheAnswersAfterItAreTaken() throws Exception {
        PcConfig config = PcConfig.defaults();
        ControlLink link = new ControlLink(config, InetAddress.getLoopbackAddress(), phonePort, pcPort);
        long[] id = triesOf(link, 4); // the answers are to this link's own tries
        byte[] damaged = answer(config.getKey(), id[1]);
        damaged[6] ^= 0x01; // a letter of the key
        byte[] cut = java.util.Arrays.copyOf(answer(config.getKey(), id[2]), 7); // the key cut short
        List<byte[]> datagrams = List.of(answer(config.getKey(), id[0]), cut, damaged, answer(config.getKey(), id[1]), answer(config.getKey(), id[2]),
                answer(config.getKey(), id[3]));
        List<Long> startsAfter = new java.util.ArrayList<>();
        List<String> logged = receiveOnly(link, config, datagrams, i -> startsAfter.add(link.getSessionStarts()));
        assertEquals(List.of(1L, 1L, 1L, 2L, 3L, 4L), startsAfter, "the phone's answers each start the session, the damaged two nothing; logged: " + logged);
        assertTrue(logged.stream().noneMatch(l -> l.contains("Exception")), "nothing thrown on the receive thread: " + logged);
    }

    /**
     * 2026-11-24: an answer that says the phone told the session by the id is taken only when the id is one this PC
     * gave out lately (its last eight tries). Any other id starts nothing and changes nothing: not the session's id,
     * not when the phone last answered, not the count of starts, not the receive buffer. An answer without the mark
     * (an older phone app) is taken as ever.
     */
    @Test
    void aMarkedAnswerCountsOnlyForAnIdThisPcGaveOut() throws Exception {
        PcConfig config = PcConfig.defaults();
        ControlLink link = new ControlLink(config, InetAddress.getLoopbackAddress(), phonePort, pcPort);
        String key = config.getKey();
        long[] id = triesOf(link, 2); // two tries, the first given up unanswered
        long notYet = (id[1] + 1) & 0xFFFFFFFFL; // the next this PC would give: not given out
        byte[] unmarked = answer(key, notYet);
        unmarked[unmarked.length - 1] = 0; // as the PC sent it: a phone app that tells sessions by the clock
        List<byte[]> datagrams = List.of(
                answer(key, notYet),                                   // 0: no try of this PC's: refused
                answer(key, id[1]),                                    // 1: the try in hand: taken
                answer(key, (id[1] + 5) & 0xFFFFFFFFL),                // 2: newer than the session's, never given out: refused
                answer(key, id[1] ^ 0x8000_0000L),                     // 3: far off: refused
                unmarked,                                              // 4: no mark: taken as ever, whatever its id
                answer(key, id[0]));                                   // 5: the older try, given out: taken
        java.lang.reflect.Field answeredId = ControlLink.class.getDeclaredField("answeredId");
        java.lang.reflect.Field answeredAt = ControlLink.class.getDeclaredField("connectAnsweredAt");
        java.lang.reflect.Field buffer = ControlLink.class.getDeclaredField("receiverBuffer");
        for (java.lang.reflect.Field f : List.of(answeredId, answeredAt, buffer)) f.setAccessible(true);
        List<List<Long>> after = new java.util.ArrayList<>();
        after.add(List.of(0L, de.droiddrone.common.SessionGate.NO_ID, 0L, 0L)); // before the first
        List<String> logged = receiveOnly(link, config, datagrams, i -> {
            try {
                after.add(List.of(link.getSessionStarts(), answeredId.getLong(link), answeredAt.getLong(link),
                        ((ReceiverBuffer) buffer.get(link)).isConnected() ? 1L : 0L));
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        });
        String said = "after each answer [starts, the session's id, answered at, buffer up]: " + after + "; logged: " + logged;
        for (int refused : new int[]{0, 2, 3}) assertEquals(after.get(refused), after.get(refused + 1), "answer " + refused + " changed nothing - " + said);
        assertEquals(List.of(0L, 1L, 1L, 1L, 2L, 3L), after.subList(1, after.size()).stream().map(s -> s.get(0)).toList(), said);
        assertEquals(id[1], after.get(2).get(1), "the try in hand's answer is the session's - " + said);
        assertNotEquals(after.get(1).get(2), after.get(2).get(2), "and it counts as the phone's answer - " + said);
        assertEquals(1L, after.get(2).get(3), "its buffer up - " + said);
        assertEquals(id[0], after.get(6).get(1), "an older try of this PC's, after an unmarked answer: taken - " + said);
        assertTrue(logged.stream().noneMatch(l -> l.contains("Exception")), "nothing thrown on the receive thread: " + logged);
    }

    /** The ids of n tries of this link's: a Connect each, every one after the last was given up unanswered. */
    private static long[] triesOf(ControlLink link, int n) throws java.io.IOException {
        long[] ids = new long[n];
        for (int i = 0; i < n; i++) {
            byte[] c = link.buildConnectPacket(1_000_000L + i * 10_000L, 0);
            ids[i] = de.droiddrone.common.SessionGate.sessionId(c, c.length);
        }
        return ids;
    }

    /**
     * The link's own receive thread (never started: no session thread, no Connects of its own) on a socket that hands it
     * these datagrams one by one, from the phone's address and port, a few ms apart; after each, step gets its index.
     * Returns what the thread logged.
     */
    private List<String> receiveOnly(ControlLink link, PcConfig config, List<byte[]> datagrams, java.util.function.IntConsumer step) throws Exception {
        List<String> logged = new CopyOnWriteArrayList<>();
        java.lang.reflect.Field running = ControlLink.class.getDeclaredField("running");
        running.setAccessible(true);
        DatagramSocket socket = new DatagramSocket((java.net.SocketAddress) null) { // unbound: nothing sent, nothing taken
            int next;

            @Override
            public void send(DatagramPacket p) {
            }

            @Override
            public void receive(DatagramPacket p) throws java.io.IOException {
                if (next > 0) step.accept(next - 1);
                try {
                    Thread.sleep(2); // the link's clock moves on between two datagrams
                } catch (InterruptedException e) {
                    throw new java.io.InterruptedIOException();
                }
                if (next == datagrams.size()) {
                    try {
                        running.set(link, false);
                    } catch (IllegalAccessException e) {
                        throw new IllegalStateException(e);
                    }
                    throw new java.net.SocketException("over");
                }
                byte[] d = datagrams.get(next++);
                System.arraycopy(d, 0, p.getData(), 0, d.length);
                p.setLength(d.length);
                p.setAddress(InetAddress.getLoopbackAddress());
                p.setPort(phonePort);
            }
        };
        UdpSender sender = new UdpSender(socket);
        sender.connect(InetAddress.getLoopbackAddress(), phonePort);
        java.io.PrintStream out = System.out;
        System.setOut(new java.io.PrintStream(new java.io.OutputStream() { // the receive thread's log: "Receiver error: ..."
            final StringBuilder line = new StringBuilder();

            @Override
            public void write(int b) {
                if (b != '\n') line.append((char) b);
                else {
                    logged.add(line.toString());
                    line.setLength(0);
                }
            }
        }, true));
        try {
            for (String[] f : new String[][]{{"socket"}, {"udpSender"}, {"receiverBuffer"}, {"running"}}) {
                java.lang.reflect.Field field = ControlLink.class.getDeclaredField(f[0]);
                field.setAccessible(true);
                field.set(link, switch (f[0]) {
                    case "socket" -> socket;
                    case "udpSender" -> sender;
                    case "receiverBuffer" -> new ReceiverBuffer(sender, false, config.getKey(), config.getKey());
                    default -> true;
                });
            }
            java.lang.reflect.Method receiverRun = ControlLink.class.getDeclaredMethod("receiverRun");
            receiverRun.setAccessible(true);
            receiverRun.invoke(link);
        } finally {
            System.setOut(out);
            sender.close();
            socket.close();
        }
        return logged;
    }

    /** The phone's answer: this link's Connect as buildConnectPacket writes it, marked "told by the id" as the phone marks it. */
    private static byte[] answer(String key, long sessionId) throws java.io.IOException {
        UdpPacketData p = new UdpPacketData(UdpCommon.Connect, -1);
        p.daos.writeByte(1);
        p.daos.writeUTF(key);
        p.daos.writeShort(SettingsCommon.versionCompatibleCode);
        p.daos.writeInt((int) sessionId);
        p.daos.writeByte(de.droiddrone.common.SessionGate.ANSWER_BY_ID);
        return p.getData();
    }

    @Test
    void theVideoProfileGoesOutWithTheFirstConfigOfEverySession() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        phone.videoProfile = 1 | 2 | 4; // left in bad coverage mode by the session before
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
        waitFor(() -> phone.videoProfile == 0, 2000, "the normal profile, with the first config");
        assertFalse(phone.configs.isEmpty());
    }

    /** Bad coverage mode not enough (the bitrate at the bottom for 5 s more): the survival tier, 480x270 at 15 fps. */
    @Test
    void aLinkThatCantCarryBadCoverageModeGetsTheSurvivalTier() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        phone.encoderBitRate = 250_000;
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getTier() == ControlLink.Tier.ROBUST, (int) TierPolicy.LOW_RES_AFTER_MS + 3000, "bad coverage mode");
        waitFor(() -> link.getTier() == ControlLink.Tier.SURVIVAL, (int) TierPolicy.LOW_RES_AFTER_MS + 3000, "the survival tier");
        waitFor(() -> phone.config.cameraWidth == 480 && phone.config.cameraFpsMax == 15, 3000, "480x270 at 15 fps");
        assertEquals(ControlLink.SURVIVAL_MAX_STEP, link.maxBitrateStep());
        assertEquals(250_000, de.droiddrone.pc.video.BitrateControl.STEPS_BPS[link.maxBitrateStep()], "up to 250 kbit/s");
        assertTrue(link.isRobust());
        link.setVideoMode(ControlLink.VideoMode.SHARP);
        waitFor(() -> link.getTier() == ControlLink.Tier.SHARP && phone.config.cameraWidth == 1920 && phone.config.cameraFpsMax == 30, 3000, "SHARP: the sharp picture at 30 fps");
    }

    /**
     * The sticks keep going through a link loss (1.0.33): the phone's uplink is the weak direction on 4G, and a
     * drone whose sticks arrive is under control while its video and telemetry are gone. The flight controller's
     * state is kept too, so the armed-resume rule has it; the handshake comes at once when the phone is heard.
     */
    @Test
    void sticksAndFcStateSurviveALinkLoss() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
        waitFor(() -> link.getTelemetry().hasBoxNames() && link.getFcInfo() != null, 5000, "FC state");
        short[] sticks = {1500, 1500, 1500, 1400, 2000};
        assertTrue(link.sendRc(sticks));
        phone.silent = true;
        waitFor(() -> !link.isConnected(), ControlLink.LINK_LOST_MS + 1500, "link lost");
        assertEquals(ControlLink.State.CONNECTING, link.getState());
        assertTrue(link.sticksWanted(), "the sticks are still wanted");
        assertTrue(link.sendRc(sticks), "and still go out, blind");
        assertNotNull(link.getFcInfo(), "the FC's state is kept through a short loss");
        assertTrue(link.getTelemetry().hasBoxNames());
        int connects = phone.connects.get();
        Thread.sleep(700);
        assertTrue(phone.connects.get() - connects >= 3, "Connect every " + ControlLink.CONNECT_FAST_MS + " ms after a loss: " + (phone.connects.get() - connects));
        int frames = phone.rcFrames.size();
        phone.silent = false;
        long back = System.currentTimeMillis();
        assertTrue(link.sendRc(sticks));
        waitFor(() -> phone.rcFrames.size() > frames, 2000, "the frame reaches the phone the moment it listens");
        waitFor(() -> link.getState() == ControlLink.State.READY, 3000, "READY again");
        assertTrue(System.currentTimeMillis() - back < 1500, "the handshake within a few round trips");
        assertNotNull(link.getFcInfo());
    }

    /**
     * 1.0.64: the phone hears nothing from the PC for more than its 4 s session timeout while its own telemetry still
     * reaches the PC (one direction dead: the PC's upload clogged, a tunnel re-routing one way first). The phone then
     * takes nothing but a Connect - and the PC, kept "connected" by that telemetry, never sent one: video and LINK
     * STALL, every stick frame dropped, until a DISCONNECT by hand. Pongs gone that long is a link loss now.
     */
    @Test
    void aPhoneThatHearsNothingForSecondsIsConnectedToAgainByItself() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        phone.phoneStateFlags = 0; // it has telemetry to send
        phone.telemetryWithoutSession = true; // as the real phone sends it
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
        waitFor(() -> link.getPing() >= 0, 3000, "pongs on this link");
        Thread.sleep(300); // pongs after READY
        short[] sticks = {1500, 1500, 1500, 1400, 2000};
        phone.deaf = true;
        waitFor(() -> !phone.receiverBuffer.isConnected(), 7000, "the phone's own session times out");
        waitFor(() -> !link.isConnected(), ControlLink.PONG_LOST_MS + 2500, "no pong for seconds is a link loss, telemetry or not");
        int connects = phone.connects.get();
        Thread.sleep(500);
        assertTrue(phone.connects.get() > connects, "the Connects go out");
        phone.deaf = false;
        waitFor(() -> link.getState() == ControlLink.State.READY, 3000, "READY again by itself");
        int frames = phone.rcFrames.size();
        assertTrue(link.sendRc(sticks));
        waitFor(() -> phone.rcFrames.size() > frames, 2000, "and the sticks reach the phone");
        Thread.sleep(ControlLink.PONG_LOST_MS + 500);
        assertEquals(ControlLink.State.READY, link.getState(), "and it stays up");
    }

    /** The link comes back and the video never stopped: the stream is not asked for again (no encoder restart). */
    @Test
    void aReconnectLeavesARunningStreamAlone() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        phone.videoStream = TestStreams.h264(320, 240, 900, 10); // 30 s of frames
        CapturingSink sink = new CapturingSink();
        try (VideoPipeline video = new VideoPipeline(sink, () -> 30)) {
            link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
            link.setVideoListener(video, false);
            video.attach(link);
            link.start();
            waitFor(() -> sink.presented.get() >= 10, 10_000, "pictures");
            assertEquals(1, phone.startVideoRequests.get());
            phone.silent = true;
            waitFor(() -> !link.isConnected(), ControlLink.LINK_LOST_MS + 1500, "link lost");
            int shown = sink.presented.get();
            phone.silent = false;
            waitFor(() -> sink.presented.get() > shown + 5, 3000, "pictures again, with the config in hand");
            waitFor(() -> link.getState() == ControlLink.State.READY, 3000, "READY again");
            Thread.sleep(ControlLink.VIDEO_CHECK_MS + 700);
            assertEquals(1, phone.startVideoRequests.get(), "the stream was never asked for again");
            assertTrue(link.isVideoConfigReceived());
        }
    }

    /** The link comes back but the stream really stopped (the phone app restarted): it is asked for again. */
    @Test
    void aStreamThatStoppedIsAskedForAgainAfterAReconnect() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        phone.videoStream = TestStreams.h264(320, 240, 60, 10); // 2 s of frames, then nothing
        phone.appVersion = "2.3.0-pc.26";
        CapturingSink sink = new CapturingSink();
        try (VideoPipeline video = new VideoPipeline(sink, () -> 30)) {
            link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
            link.setVideoListener(video, false);
            video.attach(link);
            link.start();
            waitFor(() -> sink.presented.get() >= 10, 10_000, "pictures");
            waitFor(() -> phone.startVideoRequests.get() >= 2, ControlLink.VIDEO_DEAD_MS + 6000,
                    "the stream ended while telemetry goes on: StartVideo again (the watchdog)");
        }
    }

    /** Phone app pc.26 reads a 16-bit stick sequence; pc.19-25 one byte; older none. */
    @Test
    void theStickSequenceIsSixteenBitsForAPhoneAppThatReadsIt() throws Exception {
        short[] frame = {1500, 1600, 1400, 1000, 2000, 1000, 1000, 1000};
        byte[] wide = ControlLink.rcFrame(frame, 0x1234, true);
        assertEquals(2 + 8 * 2 + 2, wide.length);
        assertEquals(0x12, wide[wide.length - 2] & 0xff);
        assertEquals(0x34, wide[wide.length - 1] & 0xff);
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        phone.appVersion = "2.3.0-pc.26";
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getTelemetry().getPhonePcBuild() == 26, 5000, "version known");
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY"); // the version can come first
        short[] sticks = {1500, 1500, 1500, 1000};
        for (int i = 0; i < 3; i++) assertTrue(link.sendRc(sticks));
        waitFor(() -> phone.rcSeqs.size() >= 3, 2000, "numbered frames");
        int first = phone.rcSeqs.get(0);
        assertEquals(List.of(first, first + 1, first + 2), phone.rcSeqs.subList(0, 3));
        assertEquals(3, phone.rcSeqWidth, "two bytes");
    }

    /** SET_BITRATE (pc.26): the step outright; an older phone app gets one relative step. */
    @Test
    void theBitrateStepGoesOutrightToAPhoneAppThatTakesIt() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        phone.appVersion = "2.3.0-pc.25";
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY && link.getTelemetry().getPhonePcBuild() == 25, 5000, "READY, version known");
        link.sendBitrateStep(3, 5);
        waitFor(() -> phone.bitRateChanges.size() == 1, 2000, "one relative step");
        assertEquals(false, phone.bitRateChanges.get(0), "down");
        assertTrue(phone.bitRateSteps.isEmpty());
        phone.appVersion = "2.3.0-pc.26";
        waitFor(() -> link.getTelemetry().getPhonePcBuild() == 26, 5000, "newer version known");
        link.sendBitrateStep(3, 5);
        waitFor(() -> phone.bitRateSteps.size() == 1, 2000, "the step itself");
        assertEquals(3, phone.bitRateSteps.get(0));
        assertEquals(1, phone.bitRateChanges.size(), "no relative step for it");
    }

    @Test
    void anOlderPhoneAppNeverSwitchesResolution() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode); // reports no encoder setting
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
        Thread.sleep(TierPolicy.LOW_RES_AFTER_MS + 1000);
        assertFalse(link.isRobust());
        assertTrue(phone.configs.stream().allMatch(c -> c.cameraWidth == 1280));
    }

    @Test
    void wrongKeyNeverConnects() throws Exception {
        phone = new FakeFlightPhone(phonePort, "SECRET", SettingsCommon.versionCompatibleCode);
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        Thread.sleep(1500);
        assertEquals(ControlLink.State.CONNECTING, link.getState());
        assertNull(phone.config);
    }

    @Test
    void versionMismatchIsReported() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode + 1);
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.VERSION_MISMATCH, 5000, "version mismatch");
    }

    /**
     * F-112: VersionMismatch is the phone's answer to a Config it can't take. One that comes while the link is up - its
     * Config taken - changes nothing: the link stays READY and the sticks go on (before, they stopped until DISCONNECT).
     */
    @Test
    void aVersionAnswerWhileTheLinkIsUpChangesNothing() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY, 5000, "link READY");
        short[] sticks = {1500, 1500, 1500, 1000};
        assertTrue(link.sendRc(sticks));
        waitFor(() -> !phone.rcFrames.isEmpty(), 2000, "sticks at the phone");

        phone.sendVersionMismatch();
        Thread.sleep(500); // on loopback it is there and handed on within milliseconds
        assertEquals(ControlLink.State.READY, link.getState());
        assertTrue(link.sticksWanted(), "the sticks are still wanted");
        int before = phone.rcFrames.size();
        for (int i = 0; i < 10; i++) {
            assertTrue(link.sendRc(sticks), "frame " + i + " goes out");
            Thread.sleep(20);
        }
        waitFor(() -> phone.rcFrames.size() >= before + 10, 2000, "every frame at the phone");
        assertEquals(ControlLink.State.READY, link.getState());
    }

    /**
     * F-112: a phone that can't serve this version is asked again every VERSION_RETRY_MS, not given up and never at the
     * handshake's pace: the Config while the link is up (the phone judges the version by it), a Connect while it is
     * down. Each Config is answered with VersionMismatch again: VERSION_MISMATCH stays, and no stick frame goes.
     */
    @Test
    void aPhoneThatCantServeThisVersionIsAskedAgainEveryFiveSeconds() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode + 1);
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.VERSION_MISMATCH, 5000, "version mismatch");
        short[] sticks = {1500, 1500, 1500, 1000};
        assertFalse(link.sticksWanted());
        assertFalse(link.sendRc(sticks), "no stick frame");
        // the link stays up (the phone answers the pings): the Config again, 5 s later - not every 250 ms
        int configs = phone.configPackets.get();
        long since = System.currentTimeMillis();
        waitFor(() -> phone.configPackets.get() > configs, ControlLink.VERSION_RETRY_MS + 1500, "the Config again");
        long took = System.currentTimeMillis() - since;
        assertTrue(took >= ControlLink.VERSION_RETRY_MS - 1000, "about 5 s later: " + took + " ms");
        assertEquals(configs + 1, phone.configPackets.get(), "one Config");
        Thread.sleep(300);
        assertEquals(ControlLink.State.VERSION_MISMATCH, link.getState(), "answered with VersionMismatch again");
        // the phone gone quiet: a Connect every 5 s - not every 150 or 500 ms
        phone.silent = true;
        waitFor(() -> !link.isConnected(), ControlLink.LINK_LOST_MS + 1500, "link lost");
        assertEquals(ControlLink.State.VERSION_MISMATCH, link.getState(), "the words stay");
        int connects = phone.connects.get();
        waitFor(() -> phone.connects.get() > connects, ControlLink.VERSION_RETRY_MS + 1500, "a Connect");
        int first = phone.connects.get();
        Thread.sleep(ControlLink.VERSION_RETRY_MS - 1000);
        assertEquals(first, phone.connects.get(), "no Connect for 4 s");
        waitFor(() -> phone.connects.get() > first, 2500, "the next Connect, about 5 s after");
        assertFalse(link.sticksWanted());
        assertTrue(phone.rcFrames.isEmpty(), "no stick frame reached the phone");
    }

    /**
     * F-112: one VersionMismatch while connecting, then the phone takes the Config: asked again 5 s later, the link
     * comes up READY and the sticks go (before, it stayed at VERSION MISMATCH until DISCONNECT).
     */
    @Test
    void oneVersionAnswerWhileConnectingThenTheConfigTakenBringsTheLinkUp() throws Exception {
        phone = new FakeFlightPhone(phonePort, "DD", SettingsCommon.versionCompatibleCode);
        phone.mismatchesLeft.set(1);
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phonePort, pcPort);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.VERSION_MISMATCH, 5000, "version mismatch");
        assertFalse(link.sticksWanted());
        waitFor(() -> link.getState() == ControlLink.State.READY, ControlLink.VERSION_RETRY_MS + 3000, "READY once the phone takes the Config");
        assertTrue(link.sticksWanted());
        assertNotNull(phone.config, "the phone has the config");
        short[] sticks = {1500, 1500, 1500, 1000};
        assertTrue(link.sendRc(sticks));
        waitFor(() -> !phone.rcFrames.isEmpty(), 2000, "sticks at the phone");
    }

    static class ParsedConfig {
        int cameraWidth, cameraFpsMin, cameraFpsMax, rcRefreshRate, fcProtocol, trailingBytes;
    }

    /** Minimal Flight app: accepts Connect, parses Config exactly like upstream Flight Config.processReceivedConfig, records RC. */
    static class FakeFlightPhone {
        final DatagramSocket socket;
        final UdpSender udpSender;
        volatile ReceiverBuffer receiverBuffer;
        final int versionCode;
        final String key;
        final boolean viaRelay;
        volatile boolean running = true;
        /** The app version it reports (DRAUPNE Flight's PcLinkStats record, every 0.1 s while connected); null = none. */
        volatile String appVersion;
        /** The encoder bitrate setting it reports (pc.13's record); -1 = none, like older apps. */
        volatile int encoderBitRate = -1;
        /** The flags of the PHONE_STATE record it reports (pc.19 on); -1 = none, like older apps. */
        volatile int phoneStateFlags = -1;
        /** Gone quiet: drops everything that comes in and sends nothing, like a phone whose 4G is gone. */
        volatile boolean silent;
        /** Hears nothing (its downlink dead) but still sends; its session times out by itself after 4 s. */
        volatile boolean deaf;
        /** Its telemetry goes out with or without a session, as the real phone's does (Udp.sendTelemetryData). */
        volatile boolean telemetryWithoutSession;
        /** The sequence byte of every RC frame that carried one (pc.19 layout), in order. */
        final List<Integer> rcSeqs = new CopyOnWriteArrayList<>();
        /**
         * Key frames made on request (pc.13 on): one per 300 ms at most, whatever comes, as the phone's
         * StreamEncoder.requestKeyFrame - the PC sends each request three times (1.0.64).
         */
        final AtomicInteger keyFrameRequests = new AtomicInteger();
        /** Every key frame request packet that reached the socket, the ones lost on the way (below) too. */
        final AtomicInteger keyFramePackets = new AtomicInteger();
        private volatile long keyFrameMadeAt = Long.MIN_VALUE / 2;
        /** The next this many key frame requests / video profiles are lost on the way. */
        final AtomicInteger dropKeyFrameRequests = new AtomicInteger(), dropProfiles = new AtomicInteger();
        /** Disconnect packets received. */
        final AtomicInteger disconnects = new AtomicInteger();
        /** Every Config that reached the buffer thread, taken or not. */
        final AtomicInteger configPackets = new AtomicInteger();
        /** The next this many Configs are answered with VersionMismatch, whatever version they carry. */
        final AtomicInteger mismatchesLeft = new AtomicInteger();

        /** A VersionMismatch now, numbered in this session's numbering as the phone's answers are. */
        void sendVersionMismatch() throws java.io.IOException {
            udpSender.sendPacket(new UdpPacketData(UdpCommon.VersionMismatch).getData());
        }
        /** The answers to the next this many BoxNames requests are lost on the way. */
        final AtomicInteger dropBoxNames = new AtomicInteger();
        /** Goes deaf the moment it has taken a config: the way to it dies right after the (re)connect. */
        volatile boolean deafAfterConfig;
        /** FLEET_MODE packets that reached the socket, in order. */
        final List<byte[]> fleetModes = new CopyOnWriteArrayList<>();
        /** The PC's pings are answered this much later: a slow path. */
        volatile long pongDelayMs;
        private final java.util.Timer pongTimer = new java.util.Timer("fakePhonePong", true);
        /** The PC's live audio requests (AUDIO, pc.34 on), in order. */
        final List<de.droiddrone.common.PcAudio.Request> audioRequests = new CopyOnWriteArrayList<>();

        /** The stream's config as the Flight app sends it (numbered, acknowledged): 48 kHz mono AAC-LC. */
        void sendAudioConfig() throws java.io.IOException {
            UdpPacketData d = new UdpPacketData(UdpCommon.AudioInitialFrame);
            d.daos.writeInt(48_000);
            d.daos.writeByte(1);
            d.daos.writeByte(2); // Android's ENCODING_PCM_16BIT
            d.daos.write(new byte[]{0x11, (byte) 0x88});
            udpSender.sendPacket(d.getData());
        }

        /** One raw AAC frame (unnumbered, fire and forget). */
        void sendAudioFrame(byte[] aac) throws java.io.IOException {
            UdpPacketData d = new UdpPacketData(UdpCommon.AudioFrame);
            d.daos.write(aac);
            udpSender.sendPacket(d.getData());
        }
        /** PowerMode packets as {mode, checkIntervalMin}, and every Connect that reached the socket. */
        final List<int[]> powerModes = new CopyOnWriteArrayList<>();
        final AtomicInteger connects = new AtomicInteger();
        /** The PC's answers to this phone's sleep hellos: 0 sleep on, 1 wake. */
        final List<Integer> sleepAnswers = new CopyOnWriteArrayList<>();

        /**
         * Gone to sleep: silent, and its session dropped (the real phone closes its socket), so only a Connect
         * brings it back - the PC's pings, which go on once the link has been up (1.0.33), are not answered.
         */
        void sleep() {
            silent = true;
            ReceiverBuffer old = receiverBuffer;
            receiverBuffer = new ReceiverBuffer(udpSender, !viaRelay, key, null);
            old.close();
        }

        /** The sleeping phone's "still here" from a check window (pc.22), to the PC it last flew with. */
        void sendSleepHello(int batteryPercent, boolean charging, int nextCheckMin) {
            udpSender.sendPacket(new byte[]{ControlLink.SLEEP_HELLO, (byte) batteryPercent, (byte) (charging ? 1 : 0), (byte) nextCheckMin, 0x0F, (byte) 0xA0});
        }
        /** The last video profile received (pc.15 on): -1 = none yet, else its flags (bit 0: key frames twice). */
        volatile int videoProfile = -1;
        /** The profile's whole byte as it came (1.0.70 sets bits a phone app before pc.53 never looks at). */
        volatile int videoProfileRaw = -1;
        /** ChangeBitRate packets (true = up) and SET_BITRATE steps (pc.26), in order. */
        final List<Boolean> bitRateChanges = new CopyOnWriteArrayList<>();
        final List<Integer> bitRateSteps = new CopyOnWriteArrayList<>();
        /** How many bytes the last stick frame's sequence took: 0, 1 (pc.19) or 2 (pc.26) - stored as width + 1. */
        volatile int rcSeqWidth;
        /** Every config received, in order (a resolution switch sends a new one). */
        final List<ParsedConfig> configs = new CopyOnWriteArrayList<>();
        /** Spectator mode answers sent (DRAUPNE Flight pc.11 and on); 0 with answerSpectators off, like older apps. */
        final AtomicInteger spectatorAnswers = new AtomicInteger();
        volatile boolean answerSpectators = true;
        /**
         * A phone still holding a session that is gone: every Connect is answered with PILOT_AT naming this address
         * instead of being accepted (seen on 2026-11-02 after a link loss, naming the PC's own previous session).
         */
        volatile Spectate.Address staleSession;

        /** Its session ends at once, as when the pilot's old address went silent for 4 s (the next Connect taken starts one). */
        void endSession() {
            ReceiverBuffer old = receiverBuffer;
            receiverBuffer = new ReceiverBuffer(udpSender, !viaRelay, key, null);
            old.close();
        }
        volatile ParsedConfig config;
        final List<short[]> rcFrames = new CopyOnWriteArrayList<>();

        FakeFlightPhone(int port, String key, int versionCode) throws Exception {
            this(port, key, versionCode, -1);
        }

        /** @param relayPort >= 0: "Connect over server" mode, like upstream Flight with ConnectionMode.overServer */
        FakeFlightPhone(int port, String key, int versionCode, int relayPort) throws Exception {
            this.versionCode = versionCode;
            this.key = key;
            viaRelay = relayPort >= 0;
            socket = new DatagramSocket(port, InetAddress.getLoopbackAddress());
            udpSender = new UdpSender(socket);
            receiverBuffer = new ReceiverBuffer(udpSender, !viaRelay, key, null);
            if (viaRelay) {
                udpSender.connect(InetAddress.getLoopbackAddress(), relayPort);
                Thread connector = new Thread(() -> {
                    while (running) {
                        try {
                            if (!receiverBuffer.isConnected()) udpSender.sendConnect(0, key, versionCode);
                            Thread.sleep(500);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                });
                connector.setDaemon(true);
                connector.start();
            }
            Thread stats = new Thread(() -> {
                while (running) {
                    try {
                        String v = appVersion;
                        int bps = encoderBitRate;
                        int flags = phoneStateFlags;
                        if ((v != null || bps > 0 || flags >= 0) && (receiverBuffer.isConnected() || telemetryWithoutSession && udpSender.isActive()) && !silent) {
                            UdpPacketData d = new UdpPacketData(UdpCommon.TelemetryData);
                            if (v != null) {
                                byte[] name = v.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                                d.daos.writeShort(0x40F1); // PcLinkStats.APP_VERSION_CODE
                                d.daos.writeShort(name.length);
                                d.daos.write(name);
                            }
                            if (bps > 0) {
                                d.daos.writeShort(0x40F2); // PcLinkStats.ENCODER_CODE
                                d.daos.writeInt(bps);
                                d.daos.writeByte(0);
                            }
                            if (flags >= 0) {
                                d.daos.writeShort(0x40F4); // PcLinkStats.PHONE_STATE_CODE
                                d.daos.writeByte(flags);
                                d.daos.writeByte(rcSeqs.isEmpty() ? 255 : rcSeqs.get(rcSeqs.size() - 1));
                                d.daos.writeShort(rcFrames.isEmpty() ? 65535 : 4);
                                d.daos.writeShort(rcFrames.isEmpty() ? 65535 : 3);
                            }
                            udpSender.sendPacket(d.getData());
                        }
                        Thread.sleep(100);
                    } catch (Exception e) {
                        return;
                    }
                }
            });
            stats.setDaemon(true);
            stats.start();
            Thread receiver = new Thread(() -> {
                byte[] buf = new byte[UdpCommon.packetLength];
                DatagramPacket packet = new DatagramPacket(buf, buf.length);
                while (running) {
                    try {
                        socket.receive(packet);
                        if (packet.getLength() > 0 && packet.getData()[0] == UdpCommon.Connect) connects.incrementAndGet();
                        if (packet.getLength() > 1 && packet.getData()[0] == ControlLink.SLEEP_ANSWER) {
                            sleepAnswers.add((int) packet.getData()[1]);
                            continue;
                        }
                        if (packet.getLength() > 0 && packet.getData()[0] == de.droiddrone.common.FleetProtocol.MODE) {
                            fleetModes.add(java.util.Arrays.copyOf(packet.getData(), packet.getLength()));
                            continue;
                        }
                        if (silent || deaf) continue;
                        // like DRAUPNE Flight's Udp.receiverRun in direct mode: once a PC is connected, nothing from
                        // another one gets in; a second PC asking is told where the first one is
                        if (!viaRelay && receiverBuffer.isConnected()) {
                            if (!packet.getAddress().equals(udpSender.getIp()) || packet.getPort() != udpSender.getPort()) {
                                answerSpectator(packet, true);
                                continue;
                            }
                        } else if (!viaRelay && packet.getLength() > 0 && packet.getData()[0] == Spectate.PILOT_QUERY) {
                            answerSpectator(packet, false);
                            continue;
                        } else if (!viaRelay && staleSession != null && packet.getLength() > 0 && packet.getData()[0] == UdpCommon.Connect) {
                            answerSpectator(packet, true);
                            continue;
                        }
                        receiverBuffer.addPacket(packet);
                    } catch (Exception ignored) {
                    }
                }
            });
            receiver.setDaemon(true);
            receiver.start();
            Thread buffer = new Thread(() -> {
                while (running) {
                    try {
                        SavedPacket p;
                        while ((p = receiverBuffer.getNextPacket()) != null) process(p);
                        if (!silent) receiverBuffer.processTimer(); // its own pings would still go out
                        Thread.sleep(1);
                    } catch (Exception ignored) {
                    }
                }
            });
            buffer.setDaemon(true);
            buffer.start();
        }

        /** Same checks as DRAUPNE Flight's Udp.answerSpectator. */
        private void answerSpectator(DatagramPacket packet, boolean flying) throws java.io.IOException {
            if (!answerSpectators) return;
            byte[] d = packet.getData();
            int keyAt = d[0] == Spectate.PILOT_QUERY ? 1 : flying && d[0] == UdpCommon.Connect ? 4 : -1;
            if (keyAt < 0 || packet.getLength() < keyAt + 2) return;
            int n = ((d[keyAt] & 0xff) << 8) | (d[keyAt + 1] & 0xff);
            if (!key.equals(new String(d, keyAt + 2, n, java.nio.charset.StandardCharsets.UTF_8))) return;
            Spectate.Address stale = staleSession;
            byte[] answer = !flying ? new byte[]{Spectate.NO_PILOT}
                    : stale != null ? Spectate.pilotAt(stale.ip(), stale.port()) : Spectate.pilotAt(udpSender.getIp(), udpSender.getPort());
            spectatorAnswers.incrementAndGet();
            socket.send(new DatagramPacket(answer, answer.length, packet.getAddress(), packet.getPort()));
        }

        void process(SavedPacket packet) throws Exception {
            DataReader r = new DataReader(packet.data, true);
            byte name = r.readByte();
            if (UdpCommon.isPacketNumbered(name)) r.readShort();
            switch (name) {
                case UdpCommon.Config -> {
                    configPackets.incrementAndGet();
                    if (r.readShort() != versionCode || mismatchesLeft.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
                        udpSender.sendPacket(new UdpPacketData(UdpCommon.VersionMismatch).getData());
                        return;
                    }
                    ParsedConfig c = new ParsedConfig();
                    for (int i = 0; i < SettingsCommon.maxCamerasCount; i++) {
                        if (i > 0) r.readBoolean();
                        r.readUTF();
                        int w = r.readShort();
                        r.readShort();
                        int fpsMin = r.readShort(), fpsMax = r.readShort();
                        if (i == 0) {
                            c.cameraWidth = w;
                            c.cameraFpsMin = fpsMin;
                            c.cameraFpsMax = fpsMax;
                        }
                        r.readBoolean(); r.readByte(); r.readBoolean();
                    }
                    r.readUnsignedByteAsInt(); r.readBoolean(); r.readByte(); r.readUnsignedByteAsInt();
                    r.readBoolean(); r.readShort(); r.readBoolean(); r.readShort();
                    r.readUnsignedByteAsInt();
                    c.rcRefreshRate = r.readUnsignedByteAsInt();
                    r.readInt(); r.readByte(); r.readBoolean(); r.readUTF();
                    c.fcProtocol = r.readByte();
                    r.readUnsignedByteAsInt(); r.readUnsignedByteAsInt(); r.readUnsignedByteAsInt();
                    r.readUTF(); r.readUnsignedShortAsInt();
                    c.trailingBytes = r.getRemaining();
                    config = c;
                    configs.add(c);
                    udpSender.sendPacket(new UdpPacketData(UdpCommon.ConfigReceived).getData());
                    if (deafAfterConfig) deaf = true;
                }
                case UdpCommon.FcInfo -> {
                    UdpPacketData d = new UdpPacketData(UdpCommon.FcInfo);
                    d.daos.write(new byte[]{2, 4, 5, 1, 0, 1, 46, 0}); // Betaflight 4.5.1, MSP API 1.46
                    udpSender.sendPacket(d.getData());
                }
                case UdpCommon.Ping -> { // like Flight Udp.processData: the PC's ping comes back as a pong at once
                    boolean toEndPoint = r.readBoolean();
                    long time = r.readLong();
                    if (deaf) return; // one that was waiting when it went deaf
                    long delay = pongDelayMs;
                    if (delay <= 0) {
                        udpSender.sendPong(toEndPoint, time, (byte) -1);
                    } else {
                        pongTimer.schedule(new java.util.TimerTask() {
                            @Override
                            public void run() {
                                if (running && !silent) udpSender.sendPong(toEndPoint, time, (byte) -1);
                            }
                        }, delay);
                    }
                }
                case ControlLink.KEY_FRAME_REQUEST -> {
                    keyFramePackets.incrementAndGet();
                    if (dropKeyFrameRequests.get() > 0) {
                        dropKeyFrameRequests.decrementAndGet();
                        return;
                    }
                    long at = System.nanoTime() / 1_000_000;
                    if (at - keyFrameMadeAt >= 300) {
                        keyFrameMadeAt = at;
                        keyFrameRequests.incrementAndGet();
                    }
                }
                case UdpCommon.Disconnect -> disconnects.incrementAndGet();
                case de.droiddrone.common.PcAudio.PACKET -> audioRequests.add(de.droiddrone.common.PcAudio.decode(packet.data, packet.data.length));
                case ControlLink.POWER_MODE -> powerModes.add(new int[]{r.readByte(), r.readByte()});
                case ControlLink.VIDEO_PROFILE -> {
                    if (dropProfiles.get() > 0) {
                        dropProfiles.decrementAndGet();
                        return;
                    }
                    int flags = r.readByte();
                    videoProfileRaw = flags;
                    videoProfile = flags & 7; // as every released phone app reads it: by mask, bits 0-2 at most
                }
                case ControlLink.SET_BITRATE -> bitRateSteps.add(r.readUnsignedByteAsInt());
                case UdpCommon.ChangeBitRate -> bitRateChanges.add(r.readBoolean());
                case UdpCommon.GetVideoConfig -> videoConfigRequests.incrementAndGet();
                case UdpCommon.RcFrame -> {
                    int count = r.readByte();
                    short[] ch = new short[count];
                    for (int i = 0; i < count; i++) ch[i] = r.readShort();
                    // pc.19 on: a trailing sequence byte is read; pc.26 two; an older app refuses any length but count * 2
                    rcSeqWidth = r.getRemaining() + 1;
                    if (r.getRemaining() == 1) rcSeqs.add(r.readUnsignedByteAsInt());
                    else if (r.getRemaining() == 2) rcSeqs.add(r.readUnsignedShortAsInt());
                    else if (r.getRemaining() != 0) return;
                    rcFrames.add(ch);
                }
                case UdpCommon.BoxNames -> {
                    if (dropBoxNames.get() > 0) { // the answer (an unnumbered telemetry packet) lost on the way
                        dropBoxNames.decrementAndGet();
                        return;
                    }
                    // like Flight: Betaflight's answers go out as telemetry records
                    UdpPacketData names = new UdpPacketData(UdpCommon.TelemetryData);
                    names.daos.write(FcTelemetryTest.boxNamesPacket("ARM;ANGLE;HORIZON;"));
                    udpSender.sendPacket(names.getData());
                    UdpPacketData status = new UdpPacketData(UdpCommon.TelemetryData);
                    status.daos.write(FcTelemetryTest.betaflightPacket(1 << 8 | 1 << 16, 0b10));
                    udpSender.sendPacket(status.getData());
                }
                case UdpCommon.StartVideo -> {
                    startVideoRequests.incrementAndGet();
                    requestedHevc = r.readBoolean();
                    TestStreams.Stream stream = videoStream;
                    if (stream != null && !videoStarted) {
                        videoStarted = true;
                        Thread sender = new Thread(() -> sendVideo(stream), "fakeVideo");
                        sender.setDaemon(true);
                        sender.start();
                    }
                }
                default -> {
                }
            }
        }

        // ---------------------------------------------------------------- video, like upstream Flight Udp

        volatile TestStreams.Stream videoStream;
        volatile int dropFrame = -1; // "lose" the second fragment of this frame on the network
        volatile boolean requestedHevc = true;
        volatile boolean videoStarted;
        final java.util.concurrent.atomic.AtomicInteger startVideoRequests = new java.util.concurrent.atomic.AtomicInteger();
        final java.util.concurrent.atomic.AtomicInteger videoConfigRequests = new java.util.concurrent.atomic.AtomicInteger();

        private void sendVideo(TestStreams.Stream stream) {
            try {
                // sendVideoInitialFrame: numbered, acknowledged
                UdpPacketData init = new UdpPacketData(UdpCommon.VideoInitialFrame);
                init.daos.writeShort(320);
                init.daos.writeShort(240);
                init.daos.writeBoolean(false);
                init.daos.writeBoolean(false);
                init.daos.write(stream.codecConfig());
                udpSender.sendPacket(init.getData());
                short frameNum = 0;
                for (TestStreams.Packet p : stream.packets()) {
                    if (!running) return;
                    frameNum++;
                    byte[] buf = p.data();
                    int offset = 0;
                    int fragmentInFrame = 0;
                    while (offset < buf.length) { // sendKeyFrame / sendVideoFrame, header-size quirk included
                        UdpPacketData d = new UdpPacketData(p.keyFrame() ? UdpCommon.KeyFrame : UdpCommon.VideoFrame);
                        d.daos.writeShort(frameNum);
                        d.daos.writeInt(offset);
                        int headerSize = 9;
                        if (offset == 0) {
                            d.daos.writeInt(buf.length);
                            headerSize += 4;
                        }
                        int dataSize = UdpCommon.packetLength - headerSize;
                        int n = Math.min(dataSize, buf.length - offset);
                        d.daos.write(buf, offset, n);
                        offset += n;
                        boolean lose = frameNum == dropFrame && fragmentInFrame++ == 1;
                        if (!lose && !silent) udpSender.sendPacket(d.getData()); // silent: the frames go lost too
                    }
                    Thread.sleep(33);
                }
            } catch (Exception ignored) {
            }
        }

        void close() {
            running = false;
            pongTimer.cancel();
            udpSender.close();
            receiverBuffer.close();
            socket.close();
        }
    }
}
