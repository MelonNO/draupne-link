package de.droiddrone.pc.fleet;

import de.droiddrone.pc.air.virt.VirtualFleetPhone;

import java.util.function.Consumer;

/**
 * 2026-11-26 (Q-99 flyable demo): a DEMO wedge drone's camera - the virtual fleet's own picture ({@link Scene}, the
 * ground below the drone as it flies) and stream ({@link VirtualVideo}: H.264, as the phone sends it) for a
 * {@link VirtualFleetPhone}. It streams only while that phone's pilot session asked for it (StartVideo): ten encoders at
 * once would be too much, and only the drone in session is seen. Every camera of the demo has one world (one seed), so
 * the ground looks the same from each drone.
 */
public final class DemoCamera implements VirtualFleetPhone.Camera {
    /** Its picture: the PC's usual size and rate, a bitrate a loopback link carries without loss. */
    static final int WIDTH = 1280, HEIGHT = 720, FPS = 30, BIT_RATE = 2_000_000;
    /** The demo's world (the scene's seed): one for all its drones. */
    static final long WORLD = 9901;

    private final VirtualFleetPhone phone;
    private final Scene scene;
    private final VirtualVideo video;
    private volatile boolean on;
    /** The phone's session the stream started in (its count): a new session's StartVideo starts it anew. */
    private volatile int startedIn = -1;

    public DemoCamera(VirtualFleetPhone phone, String name, int slot, Consumer<String> log) {
        this.phone = phone;
        this.scene = new Scene(name, WORLD);
        Consumer<String> say = log == null ? s -> { } : s -> log.accept(name + ": " + s);
        this.video = new VirtualVideo(new VirtualVideo.Drone() {
            @Override public boolean running() { return on && phone.inSession() && phone.sessions() == startedIn; }
            @Override public String name() { return name; }
            @Override public int cameraWidthNow() { return WIDTH; }
            @Override public int cameraHeightNow() { return HEIGHT; }
            @Override public int cameraFpsNow() { return FPS; }
            @Override public int bitRateNow() { return BIT_RATE; }
            @Override public boolean keyFramesTwice() { return false; }
            @Override public boolean groupParity() { return false; }
            @Override public boolean observedOnly() { return false; }
            @Override public void renderPicture(java.awt.image.BufferedImage img, long nowMs) {
                double[] p = phone.cameraPose();
                scene.render(img, new Scene.View(p[0], p[1], p[2], p[3], p[4], p[5]), nowMs, null);
            }
            @Override public void streamOut(byte[] data) { phone.videoOut(data); }
            @Override public void frameTime(int frameNum, long capturedNs) { }
        }, 100 + slot, say);
    }

    /** StartVideo: on - started anew in a new session, its config and a key frame again in the same one. */
    @Override
    public synchronized void start() {
        int s = phone.sessions();
        on = true;
        if (!video.isOn() || s != startedIn) {
            video.stop();
            startedIn = s;
            video.start();
        } else {
            video.resendConfig();
        }
        video.requestKeyFrame();
    }

    @Override
    public void config() {
        video.resendConfig();
    }

    @Override
    public void keyFrame() {
        video.requestKeyFrame();
    }

    @Override
    public synchronized void stop() {
        if (!on && !video.isOn()) return;
        on = false;
        video.stop();
    }

    /** It streams now (tests). */
    public boolean streaming() {
        return on && video.isOn();
    }
}
