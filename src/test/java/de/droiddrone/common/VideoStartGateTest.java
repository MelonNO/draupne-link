package de.droiddrone.common;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * F-204 (2026-11-26, the SITL lab): MobileMike woken from OVERWATCH by PILOT UAV at 12:41:36 - no video until a Disconnect.
 * The phone's log: the camera started again for the pilot ("BenchCam: open"), overwatch's late "camera off" left alone
 * ("its camera off came after the camera was started again - left as it is"); at 12:41:39 the PC's StartVideo started a
 * new session on the open camera, which gave nothing; then every 5 s "StartVideo while the camera starts its session: left
 * to finish" and, 4 s after each start, another start on the same open camera - two minutes of it.
 */
class VideoStartGateTest {
    static final long T = 2_496_000; // 12:41:36 on the phone's clock, more or less

    /** The order of that wake: overwatch's camera, the pilot's start, overwatch's late off - the start wins. */
    @Test
    void theStartWinsOverALateCameraOff() {
        CameraOwner owner = new CameraOwner();
        owner.overwatchTakes(); // OVERWATCH opened its camera
        assertTrue(owner.videoTakes(), "the pilot's start takes overwatch's camera (its watch-only and recorder go)");
        assertFalse(owner.isOverwatchs(), "overwatch's camera off, queued after the start: left as it is");
    }

    /** A session that never starts is not started again on the same open camera: the camera is closed and opened. */
    @Test
    void aSessionStuckStartingIsReopened() {
        VideoStartGate g = new VideoStartGate();
        assertEquals(VideoStartGate.OPEN, g.how(false, false, T), "a closed camera: opened");
        assertNull(g.busy(false, false, false, false, true, true, T), "an open, running camera, never started here: may start");
        assertEquals(VideoStartGate.ON_OPEN, g.how(true, true, T), "a running open camera (overwatch's): a session on it");
        g.started(T); // 12:41:39 - the session on the open camera gives nothing
        long t = T + 2500;
        assertEquals("the camera starts its session", g.busy(false, false, false, false, true, false, t), "let finish");
        t = T + VideoStartGate.FIRST_FRAME_MS;
        assertNull(g.busy(false, false, false, false, true, false, t), "4 s and nothing: a start may run");
        assertEquals(VideoStartGate.REOPEN, g.how(true, false, t), "closed and opened again, not another session on it");
        g.started(t);
        assertEquals("the camera starts its session", g.busy(false, false, false, false, true, false, t + 100));
        assertEquals(VideoStartGate.OPEN, g.how(false, false, t + 100), "closed meanwhile: opened");
        // the camera gives pictures: an asked-again start runs on the open camera, as before
        assertEquals(VideoStartGate.ON_OPEN, g.how(true, true, t + 60_000));
    }

    @Test
    void whatAStartWaitsFor() {
        VideoStartGate g = new VideoStartGate();
        assertEquals("a video start is under way", g.busy(true, false, false, false, false, false, T));
        assertEquals("the watchdog restarts the video", g.busy(false, true, false, false, false, false, T));
        assertEquals("a config change restarts the camera", g.busy(false, false, true, false, false, false, T));
        assertEquals("the camera opens", g.busy(false, false, false, true, false, false, T));
        assertNull(g.busy(false, false, false, false, false, false, T), "closed: may start");
        assertEquals(-1, g.sinceStartMs(T));
        g.started(T);
        assertEquals(1234, g.sinceStartMs(T + 1234));
    }

    /**
     * The phone asks the gate: StartVideo and an observer's start close a stuck camera first (reopenIfStuck), and every
     * start tells it when it ran. A size or codec change's start on the open camera (a session stopped on purpose) is
     * not reopened. The lab's camera makes a new encoder for a session on its open camera, as the phone's own does.
     */
    @Test
    void thePhoneUsesTheGate() throws Exception {
        Path root = Path.of("").toAbsolutePath();
        while (root != null && !Files.exists(root.resolve("settings.gradle"))) root = root.getParent();
        assertNotNull(root);
        String udp = Files.readString(root.resolve("flight-app/overlay/Flight/src/main/java/de/droiddrone/flight/Udp.java"), StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
        String start = section(udp, "case UdpCommon.StartVideo:", "case SET_BITRATE:");
        assertTrue(start.indexOf("reopenIfStuck();") > 0 && start.indexOf("reopenIfStuck();") < start.indexOf("startVideoStream(wantedHevc());"),
                "StartVideo: a stuck camera closed before the start");
        String reopen = section(udp, "private void reopenIfStuck() {", "\n    }");
        assertTrue(reopen.contains("videoGate.how(") && reopen.contains("VideoStartGate.REOPEN") && reopen.contains("camera.close();"));
        String now = section(udp, "private void startVideoStreamNow(boolean isHevc) {", "\n    }");
        assertTrue(now.contains("videoGate.started("), "every start tells the gate");
        assertFalse(now.contains("reopenIfStuck"), "a size or codec change's start stays on the open camera");
        String busy = section(udp, "private String videoStartBusy() {", "\n    }");
        assertTrue(busy.contains("videoGate.busy("));
        String observer = section(udp, "the camera stopped (taken away, a watchdog that gave up): started again", "int step = Observe.stepFor");
        assertTrue(observer.indexOf("reopenIfStuck();") > 0 && observer.indexOf("reopenIfStuck();") < observer.indexOf("startVideoStream("));
        String off = section(udp, "void overwatchCamera(final boolean on) {", "cameraOwner.overwatchTakes();");
        assertTrue(off.indexOf("if (!cameraOwner.isOverwatchs())") < off.indexOf("camera.close();"), "a late camera off never closes the start's camera");
        String bench = Files.readString(root.resolve("flight-app/bench-overlay/Flight/src/bench/java/de/droiddrone/flight/BenchCam.java"), StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
        String preview = section(bench, "public void startPreview() {", "\n        }");
        assertTrue(preview.indexOf("se.initializeVideo()") > 0 && preview.indexOf("se.initializeVideo()") < preview.indexOf("startDrawer();"),
                "BenchCam: a new encoder surface for a start on the open camera");
    }

    private static String section(String text, String from, String to) {
        int a = text.indexOf(from);
        assertTrue(a >= 0, "found: " + from);
        int b = text.indexOf(to, a + from.length());
        assertTrue(b > a, "its end: " + to);
        return text.substring(a, b);
    }
}
