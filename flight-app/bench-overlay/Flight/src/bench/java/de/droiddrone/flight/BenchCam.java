/*
 *  This file is part of DRAUPNE Flight, the phone app of DRAUPNE Link (based on DroidDrone).
 *
 *  It is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License
 *  as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later
 *  version. It is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied
 *  warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for more
 *  details. You should have received a copy of the GNU General Public License along with it. If not, see
 *  <https://www.gnu.org/licenses/>.
 */

package de.droiddrone.flight;

import static de.droiddrone.common.Logcat.log;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Build;
import android.os.SystemClock;
import android.view.Surface;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;

/**
 * The SITL lab's camera (the rig's build only, NEVER RELEASED): the drone's picture drawn on the PC - its 3D world
 * seen from where the SITL drone is, as it is tilted - and sent here, in place of the emulator's own camera (a test
 * pattern that has nothing to do with the flight).
 * <p>
 * Chosen by a system property adb sets, as {@link BenchFc}'s: {@code adb shell setprop debug.draupne.cam tcp:<port>},
 * carried to the PC by {@code adb reverse}. Not set (never after a restart) - the phone's own camera, as the released
 * app.
 * <p>
 * The wire: the phone says {@code int 0x4443414D ('DCAM'), short width, short height, byte fps} - the picture its
 * encoder is set to - and then reads {@code int length, length bytes of JPEG} for each picture (length 0: nothing,
 * still there). The fps byte's top bit (WATCH_FLAG, 2026-11-24): the phone overwatches - the lab sends the drone's view
 * of the world even when the pilot's video is made on the PC, and each picture goes to the motion detection too
 * (before, BenchCam gave it none and every lab drone put to OVERWATCH was BLIND). Each picture is drawn into the stream encoder's surface; the encoder takes it from there as from a
 * camera. Without the PC a grey picture says so, so the link still has video.
 */
final class BenchCam {
    /** True in this build alone: CameraManager's other way is compiled in. */
    static final boolean BUILT_IN = true;
    static final String PROPERTY = "debug.draupne.cam";
    static final int MAGIC = 0x4443414D;
    /** In the hello's fps byte: overwatch wants the pictures (the camera's analysis on). */
    static final int WATCH_FLAG = 0x80;
    /** Pictures to the motion detection at most this often (it takes about 5 a second). */
    static final long ANALYSIS_EVERY_MS = 150;

    private static final byte[] LOOPBACK = {127, 0, 0, 1};
    private static final long REREAD_MS = 2000;
    private static volatile int port;
    private static volatile long readAt;

    private BenchCam() {
    }

    /** The property says tcp:&lt;port&gt; (read again at most every 2 s: CameraManager asks many times a second). */
    static boolean wanted() {
        long now = SystemClock.elapsedRealtime();
        if (readAt == 0 || now - readAt > REREAD_MS) {
            readAt = now;
            String v = property();
            int p = 0;
            if (v.startsWith("tcp:")) {
                try {
                    p = Integer.parseInt(v.substring(4).trim());
                } catch (NumberFormatException ignored) {
                    // not a port
                }
            }
            if (p != port) log("BenchCam: " + (p > 0 ? "the SITL lab's camera on tcp:" + p : "the phone's own camera"));
            port = p > 0 && p < 65536 ? p : 0;
        }
        return port > 0;
    }

    static Camera create(Context context, Config config) {
        return new LabCamera(config);
    }

    private static String property() {
        try {
            Object v = Class.forName("android.os.SystemProperties").getMethod("get", String.class).invoke(null, PROPERTY);
            return v == null ? "" : v.toString().trim();
        } catch (Throwable e) {
            return "";
        }
    }

    /** The encoder's picture at most this wide (the lab's SitlCamera.MAX_W). */
    static final int MAX_W = 960;

    /** ARGB pixels (w x h, both even) as NV21: the luma, then V and U by turns at half size each way. */
    static byte[] toNv21(int[] argb, int w, int h, byte[] out) {
        int frame = w * h;
        if (out == null || out.length != frame * 3 / 2) out = new byte[frame * 3 / 2];
        int vu = frame;
        for (int j = 0; j < h; j++) {
            for (int i = 0; i < w; i++) {
                int c = argb[j * w + i];
                int r = (c >> 16) & 0xff, g = (c >> 8) & 0xff, bl = c & 0xff;
                out[j * w + i] = (byte) clamp(((66 * r + 129 * g + 25 * bl + 128) >> 8) + 16);
                if ((j & 1) == 0 && (i & 1) == 0) {
                    out[vu++] = (byte) clamp(((112 * r - 94 * g - 18 * bl + 128) >> 8) + 128);
                    out[vu++] = (byte) clamp(((-38 * r - 74 * g + 112 * bl + 128) >> 8) + 128);
                }
            }
        }
        return out;
    }

    private static int clamp(int v) {
        return v < 0 ? 0 : Math.min(255, v);
    }

    /** The camera: the PC's pictures into the encoder's surface. */
    private static final class LabCamera implements Camera {
        private final Config config;
        private volatile StreamEncoder streamEncoder;
        private volatile boolean opened;
        private volatile Thread drawer;
        private volatile Socket socket;
        private int width = 1280, height = 720, fps = 30;
        private volatile long lastFrameAt;
        /** MotionWatch wants pictures (overwatch): each one goes to it too, and the hello says so. */
        private volatile boolean analysis;
        private int[] argb;
        private byte[] nv21;
        private com.serenegiant.libuvccamera.IFrameCallback analysisSink;
        private int sinkW, sinkH;
        private long analysedAt;
        private volatile int currentFps;
        private int framesThisSecond;
        private long secondStartedAt;

        LabCamera(Config config) {
            this.config = config;
        }

        @Override
        public boolean initialize(StreamEncoder streamEncoder, Mp4Recorder mp4Recorder) {
            this.streamEncoder = streamEncoder;
            width = Math.max(16, config.getCameraResolutionWidth());
            height = Math.max(16, config.getCameraResolutionHeight());
            // at most the lab's own picture (it draws 960 wide): an emulator encodes 1080p in software at 6 - 9 frames
            // a second, and the video lagged far behind the flight. The PC asks for its size three times, then takes this.
            if (width > MAX_W) {
                height = Math.max(16, (int) Math.round((double) height * MAX_W / width) & ~1);
                width = MAX_W;
            }
            fps = Math.max(1, Math.min(60, config.getCameraFpsMax()));
            return true;
        }

        @Override
        public boolean openCamera() {
            StreamEncoder se = streamEncoder;
            if (se == null) return false;
            Surface s = se.isVideoEncoderInitialized() ? se.getSurface() : null;
            if (s == null) s = se.initializeVideo();
            if (s == null) return false;
            opened = true;
            startDrawer();
            log("BenchCam: open, " + width + "x" + height + " at " + fps + " fps");
            return true;
        }

        /**
         * A start on the open camera (Udp closed the stream encoder before it): a new encoder surface, as the phone's own
         * camera makes one for its new session (InternalCamera.startPreview). F-204 (2026-11-26): before, the drawer
         * went on with no surface - no picture, "the camera starts its session" every 5 s until a Disconnect closed it
         * (MobileMike woken from OVERWATCH by PILOT UAV, whose StartVideo came while overwatch's camera was open).
         */
        @Override
        public void startPreview() {
            if (!opened) return;
            StreamEncoder se = streamEncoder;
            if (se != null && (!se.isVideoEncoderInitialized() || se.getSurface() == null)) se.initializeVideo();
            startDrawer();
        }

        private synchronized void startDrawer() {
            Thread t = drawer;
            if (t != null && t.isAlive()) return;
            t = new Thread(this::drawLoop, "benchCam");
            t.setDaemon(true);
            drawer = t;
            t.start();
        }

        private void drawLoop() {
            Thread me = Thread.currentThread();
            Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
            Bitmap reuse = null;
            long lastWaitingAt = 0;
            while (opened && drawer == me) {
                Socket s = new Socket();
                try {
                    s.setTcpNoDelay(true);
                    s.connect(new InetSocketAddress(InetAddress.getByAddress(LOOPBACK), port), 500);
                    s.setSoTimeout(0); // the drawer gives up after 3 s without a picture; closing the socket ends the reader
                    socket = s;
                    DataOutputStream out = new DataOutputStream(s.getOutputStream());
                    out.writeInt(MAGIC);
                    out.writeShort(width);
                    out.writeShort(height);
                    out.writeByte(analysis ? fps | WATCH_FLAG : fps);
                    out.flush();
                    // a reader takes every picture off the wire at once and keeps only the newest: the drawing (decode,
                    // draw, the software encoder) is slower than the PC sends in an emulator, and pictures waiting in
                    // the socket's buffers made the video seconds late - it never followed the flight
                    final DataInputStream in = new DataInputStream(s.getInputStream());
                    final Object slot = new Object();
                    final byte[][] newest = new byte[1][];
                    final IOException[] failed = new IOException[1];
                    Thread reader = new Thread(() -> {
                        try {
                            while (true) {
                                int len = in.readInt();
                                if (len <= 0) continue;
                                if (len > 16 * 1024 * 1024) throw new IOException("a picture of " + len + " bytes");
                                byte[] b = new byte[len];
                                in.readFully(b);
                                synchronized (slot) {
                                    newest[0] = b; // an older one not drawn yet is dropped
                                    slot.notifyAll();
                                }
                            }
                        } catch (IOException e) {
                            synchronized (slot) {
                                failed[0] = e;
                                slot.notifyAll();
                            }
                        }
                    }, "benchCamRead");
                    reader.setDaemon(true);
                    reader.start();
                    while (opened && drawer == me) {
                        byte[] buf;
                        synchronized (slot) {
                            long until = SystemClock.elapsedRealtime() + 3000;
                            while (newest[0] == null && failed[0] == null && opened && drawer == me) {
                                long left = until - SystemClock.elapsedRealtime();
                                if (left <= 0) throw new IOException("no picture for 3 s");
                                try {
                                    slot.wait(left);
                                } catch (InterruptedException e) {
                                    throw new IOException("interrupted");
                                }
                            }
                            if (failed[0] != null) throw failed[0];
                            buf = newest[0];
                            newest[0] = null;
                        }
                        if (buf == null) break;
                        int len = buf.length;
                        BitmapFactory.Options o = new BitmapFactory.Options();
                        o.inMutable = true;
                        o.inPreferredConfig = Bitmap.Config.ARGB_8888;
                        o.inBitmap = reuse;
                        Bitmap b;
                        try {
                            b = BitmapFactory.decodeByteArray(buf, 0, len, o);
                        } catch (IllegalArgumentException e) { // another size: not reused
                            o.inBitmap = null;
                            b = BitmapFactory.decodeByteArray(buf, 0, len, o);
                        }
                        if (b == null) continue;
                        reuse = b;
                        if (analysis) analyse(b);
                        if (draw(b, paint, null)) counted();
                    }
                } catch (IOException | RuntimeException e) {
                    long now = SystemClock.elapsedRealtime();
                    if (now - lastWaitingAt > 5000) log("BenchCam: no picture from the PC (" + e + ")");
                    lastWaitingAt = now;
                } finally {
                    try {
                        s.close();
                    } catch (IOException ignored) {
                        // gone
                    }
                    socket = null;
                }
                // no PC: a grey picture that says so, a few a second, so the link still has a video
                for (int i = 0; i < 4 && opened && drawer == me; i++) {
                    if (draw(null, paint, "SITL LAB: NO PICTURE FROM THE PC")) counted();
                    SystemClock.sleep(250);
                }
            }
        }

        /** pc.35's analysis for the lab: MotionWatch's pictures on or off (asked every 0.1 s; acted on at a change). */
        @Override
        public void setAnalysis(boolean on) {
            if (on == analysis) return;
            analysis = on;
            if (on) MotionWatch.setFrameRate(0); // the lab's rate, not the internal camera's last
            log("BenchCam: motion detection's pictures " + (on ? "on" : "off"));
            Socket s = socket; // the hello says it anew: the lab sends the world's view while it watches
            if (s != null) {
                try {
                    s.close();
                } catch (IOException ignored) {
                    // gone
                }
            }
        }

        @Override
        public boolean analysisAvailable() {
            return opened;
        }

        /** A picture to MotionWatch as the USB camera gives it (NV21, its own size), at most every ANALYSIS_EVERY_MS. */
        private void analyse(Bitmap b) {
            long now = SystemClock.elapsedRealtime();
            if (now - analysedAt < ANALYSIS_EVERY_MS) return;
            analysedAt = now;
            int w = b.getWidth() & ~1, h = b.getHeight() & ~1;
            if (w < 16 || h < 16) return;
            if (argb == null || argb.length != w * h) argb = new int[w * h];
            b.getPixels(argb, 0, w, 0, 0, w, h);
            nv21 = toNv21(argb, w, h, nv21);
            if (analysisSink == null || sinkW != w || sinkH != h) {
                analysisSink = MotionWatch.uvcFrames(w, h);
                sinkW = w;
                sinkH = h;
            }
            try {
                analysisSink.onFrame(java.nio.ByteBuffer.wrap(nv21));
            } catch (RuntimeException e) {
                log("BenchCam: motion detection's picture: " + e);
            }
        }

        /** One picture into the encoder's surface (a picture, or a grey one with words); false when there was no surface. */
        private boolean draw(Bitmap b, Paint paint, String words) {
            StreamEncoder se = streamEncoder;
            Surface surface = se == null ? null : se.getSurface();
            if (surface == null || !surface.isValid()) return false;
            Canvas c = null;
            try {
                c = Build.VERSION.SDK_INT >= 23 ? surface.lockHardwareCanvas() : surface.lockCanvas(null);
                int w = c.getWidth(), h = c.getHeight();
                if (b != null) {
                    c.drawBitmap(b, null, new Rect(0, 0, w, h), paint);
                } else {
                    c.drawColor(Color.rgb(40, 44, 52));
                    Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);
                    t.setColor(Color.rgb(220, 220, 220));
                    t.setTextSize(h / 18f);
                    t.setTextAlign(Paint.Align.CENTER);
                    c.drawText(words, w / 2f, h / 2f, t);
                }
                return true;
            } catch (RuntimeException e) { // the encoder closed its surface under us: the next one
                return false;
            } finally {
                if (c != null) {
                    try {
                        surface.unlockCanvasAndPost(c);
                    } catch (RuntimeException ignored) {
                        // released meanwhile
                    }
                }
            }
        }

        private void counted() {
            long now = SystemClock.elapsedRealtime();
            lastFrameAt = now;
            framesThisSecond++;
            if (now - secondStartedAt >= 1000) {
                currentFps = framesThisSecond;
                framesThisSecond = 0;
                secondStartedAt = now;
            }
        }

        @Override
        public int getCurrentFps() {
            return SystemClock.elapsedRealtime() - lastFrameAt > 2000 ? 0 : currentFps;
        }

        @Override
        public int getTargetFps() {
            return fps;
        }

        @Override
        public boolean isOpened(String cameraId) {
            return opened;
        }

        @Override
        public void startCapture() {
            // no recording on the phone in the lab
        }

        @Override
        public void stopCapture() {
        }

        @Override
        public boolean isStarted() {
            return opened && lastFrameAt > 0 && SystemClock.elapsedRealtime() - lastFrameAt < 3000;
        }

        @Override
        public int getWidth() {
            return width;
        }

        @Override
        public int getHeight() {
            return height;
        }

        @Override
        public boolean isFrontFacing() {
            return false;
        }

        @Override
        public void close() {
            opened = false;
            Thread t = drawer;
            drawer = null;
            Socket s = socket;
            if (s != null) {
                try {
                    s.close();
                } catch (IOException ignored) {
                    // gone
                }
            }
            if (t != null && t != Thread.currentThread()) {
                try {
                    t.join(1000);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            lastFrameAt = 0;
        }
    }
}
