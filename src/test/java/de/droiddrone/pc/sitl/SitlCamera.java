package de.droiddrone.pc.sitl;

import de.droiddrone.common.group.GeoLocal;
import de.droiddrone.pc.fleet.LabCameraView;
import de.droiddrone.pc.setup.ardu.MavSession;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.function.Supplier;

/**
 * The SITL lab: one phone drone's camera. The phone app's bench build (BenchCam, {@code debug.draupne.cam}) connects
 * here through {@code adb reverse}, says the picture its encoder is set to, and gets the virtual world drawn from
 * where its SITL drone is and how it is tilted ({@link LabCameraView}), as JPEG pictures at the rate it asked for.
 * <p>
 * The pose comes from ArduPilot itself over the lab's own connection to the drone's first port (ATTITUDE and
 * GLOBAL_POSITION_INT asked for at 30 a second there; the phone's port is not touched). Pictures are drawn at most
 * {@link #MAX_W} wide: the phone scales them to its encoder's size (a 1080p picture drawn and packed for each of eight
 * drones would take the PC's processor from the emulators).
 */
final class SitlCamera implements AutoCloseable {
    /** The phone says this first (BenchCam.MAGIC, 'DCAM'). */
    static final int MAGIC = 0x4443414D;
    /** Pictures at most this wide; the phone's aspect kept. */
    static final int MAX_W = 960;
    static final float JPEG_QUALITY = 0.8f;

    /** Where the drone is and how it is tilted: north, east (m from the lab's place), height over home (m), roll, pitch, heading (deg). */
    record Pose(double north, double east, double alt, double rollDeg, double pitchDeg, double headingDeg) {}

    private final ServerSocket server;
    private final Supplier<Pose> pose;
    private final LabCameraView view;
    private final Thread acceptor;
    private volatile Socket client;
    private volatile boolean open = true;
    private volatile long frames;

    /**
     * The phone's camera while the video is made on the PC (LabVideo): a small grey picture STILL_FPS times a second,
     * nothing drawn - its bench camera stays connected (without it, it tried to connect once a second and each video
     * restart waited for it; 2026-11-24, the phone's flight controller data came in bursts) and its own video, which
     * the relay drops, costs next to nothing.
     */
    static SitlCamera still(String name, int port) throws IOException {
        return new SitlCamera(name, port, null, null);
    }

    /**
     * As above - but while the phone overwatches (its hello's WATCH_FLAG, BenchCam) the drone's view of the real ground
     * from watch, small and slow (WATCH_W wide, STILL_FPS a second): its motion detection sees the lab's world. Before
     * (2026-11-24) it got the grey still - or nothing - and every lab drone put to OVERWATCH was BLIND.
     */
    static SitlCamera still(String name, int port, Supplier<Pose> watch, de.droiddrone.pc.fleet.LabGround ground) throws IOException {
        SitlCamera c = new SitlCamera(name, port, null, ground);
        c.watchPose = watch;
        return c;
    }

    /** The hello's fps byte, top bit: the phone overwatches (BenchCam.WATCH_FLAG). */
    static final int WATCH_FLAG = 0x80;
    /** An overwatching phone's picture width (its aspect kept). */
    static final int WATCH_W = 640;
    /** Where the drone is, for an overwatching phone's picture while the pilot's video is the PC's (null: grey still only). */
    private volatile Supplier<Pose> watchPose;

    static final int STILL_FPS = 4;

    /** port 0: any free one (tests); the virtual drones' world. */
    SitlCamera(String name, int port, Supplier<Pose> pose) throws IOException {
        this(name, port, pose, null);
    }

    /** ground: the real ground at the lab's place (null: the virtual drones' world). */
    SitlCamera(String name, int port, Supplier<Pose> pose, de.droiddrone.pc.fleet.LabGround ground) throws IOException {
        this.pose = pose;
        view = new LabCameraView(name, ground);
        server = new ServerSocket();
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), port));
        acceptor = new Thread(this::acceptLoop, "sitlCamera-" + name);
        acceptor.setDaemon(true);
        acceptor.start();
    }

    /**
     * The phone's camera port for SITL instance n: in the instance's own block of ten (5760 + 10n ..), one SITL leaves free.
     * 2026-12-01 (lab): on the phone's own loopback only (debug.draupne.cam, the adb reverse's phone end); the PC's end
     * is a fresh port each lab (SitlLab.phone: port 0) - a crashed lab's emulator kept its adb reverse to the fixed one.
     */
    static int port(int instance) {
        return 5768 + 10 * instance;
    }

    int port() {
        return server.getLocalPort();
    }

    /** The other drones to draw in the picture: each {north, east, height, roll, pitch, heading}. */
    void showOthers(Supplier<List<double[]>> others) {
        view.setOthers(others);
    }

    long frames() {
        return frames;
    }

    /**
     * The pose read from ArduPilot over fc: ATTITUDE and GLOBAL_POSITION_INT asked for at 30 a second (on this
     * connection only), north and east from the lab's place (lat0, lon0), height over its ground (ground0 m above sea level).
     */
    static Supplier<Pose> fromArduPilot(MavSession fc, double lat0, double lon0, double ground0) throws IOException, InterruptedException {
        AttitudeSmoother att = new AttitudeSmoother(SMOOTH_S);
        fc.onPacket(p -> {
            if (p.msgid == com.MAVLink.common.msg_attitude.MAVLINK_MSG_ID_ATTITUDE) {
                com.MAVLink.common.msg_attitude a = new com.MAVLink.common.msg_attitude(p);
                att.add(a.time_boot_ms / 1000.0, Math.toDegrees(a.roll), Math.toDegrees(a.pitch), Math.toDegrees(a.yaw));
            }
        });
        fc.stream(com.MAVLink.common.msg_attitude.MAVLINK_MSG_ID_ATTITUDE, 30);
        fc.stream(com.MAVLink.common.msg_global_position_int.MAVLINK_MSG_ID_GLOBAL_POSITION_INT, 30);
        return () -> {
            double[] p = fc.position(); // lat, lon, alt, height over home, ...
            double[] a = att.now();
            double r = a[0], pi = a[1], y = a[2];
            if (p == null) return new Pose(0, 0, 0, r, pi, y);
            // over the lab's ground from the height above sea level: each drone's home stands at its own spot's ground
            return new Pose(GeoLocal.north(lat0, lon0, p[0], p[1]), GeoLocal.east(lat0, lon0, p[0], p[1]), p[2] - ground0, r, pi, y);
        };
    }

    /**
     * The camera's angles smoothed this much (s, time constant). SITL's quad shakes about +-1.7 deg many times a
     * second in a steady hover - its true attitude, not ArduPilot's estimate (SITL lab, 2026-11-24) - and the picture
     * jumped with it; a real camera's picture doesn't. 0.15 s keeps the pilot's moves, adds about 0.1 s.
     */
    static final double SMOOTH_S = 0.15;

    /** Roll, pitch and heading smoothed over time (heading across north the short way). Any thread. */
    static final class AttitudeSmoother {
        private final double tau;
        private double t = Double.NaN, roll, pitch, heading;

        AttitudeSmoother(double tauS) {
            tau = tauS;
        }

        synchronized void add(double timeS, double rollDeg, double pitchDeg, double headingDeg) {
            if (Double.isNaN(t) || timeS < t || timeS - t > 2) { // the first, or after a restart or a gap: as it is
                roll = rollDeg;
                pitch = pitchDeg;
                heading = headingDeg;
            } else {
                double k = 1 - Math.exp(-(timeS - t) / tau);
                roll += (rollDeg - roll) * k;
                pitch += (pitchDeg - pitch) * k;
                double d = ((headingDeg - heading) % 360 + 540) % 360 - 180;
                heading = ((heading + d * k) % 360 + 360) % 360;
            }
            t = timeS;
        }

        synchronized double[] now() {
            return new double[]{roll, pitch, heading};
        }
    }

    private void acceptLoop() {
        while (open) {
            try {
                Socket s = server.accept();
                Socket old = client;
                client = s;
                if (old != null) old.close(); // the phone's camera opened again: the newest connection is the one
                Thread t = new Thread(() -> serve(s), acceptor.getName() + "-serve");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                if (!open) return;
            }
        }
    }

    private void serve(Socket s) {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        try (s) {
            s.setTcpNoDelay(true);
            s.setSoTimeout(10_000);
            DataInputStream in = new DataInputStream(s.getInputStream());
            if (in.readInt() != MAGIC) return;
            int w = in.readUnsignedShort(), h = in.readUnsignedShort(), said = in.readUnsignedByte();
            int fps = Math.max(1, Math.min(60, said & ~WATCH_FLAG));
            if (w < 16 || h < 16) return;
            Supplier<Pose> watch = watchPose;
            boolean watching = (said & WATCH_FLAG) != 0 && pose == null && watch != null; // overwatch: the world, small and slow
            Supplier<Pose> drawn = pose != null ? pose : watching ? watch : null;
            boolean still = drawn == null; // video made on the PC: the phone's camera gets a small grey picture only
            int dw = still ? 160 : watching ? Math.min(w, WATCH_W) : Math.min(w, MAX_W);
            int dh = still ? 90 : Math.max(16, (int) Math.round((double) h * dw / w)) & ~1;
            if (still || watching) fps = STILL_FPS;
            BufferedImage img = new BufferedImage(dw, dh, BufferedImage.TYPE_INT_RGB);
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(JPEG_QUALITY);
            DataOutputStream out = new DataOutputStream(s.getOutputStream());
            ByteArrayOutputStream jpeg = new ByteArrayOutputStream(256 * 1024);
            long periodNs = 1_000_000_000L / fps, next = System.nanoTime();
            while (open && client == s) {
                if (still) {
                    java.awt.Graphics2D g = img.createGraphics();
                    g.setColor(new java.awt.Color(0x3a3f47));
                    g.fillRect(0, 0, img.getWidth(), img.getHeight());
                    g.dispose();
                } else {
                    Pose p = drawn.get();
                    view.render(img, p.north(), p.east(), p.alt(), p.rollDeg(), p.pitchDeg(), p.headingDeg(), System.currentTimeMillis());
                }
                jpeg.reset();
                try (MemoryCacheImageOutputStream ios = new MemoryCacheImageOutputStream(jpeg)) {
                    writer.setOutput(ios);
                    writer.write(null, new IIOImage(img, null, null), param);
                }
                out.writeInt(jpeg.size());
                jpeg.writeTo(out);
                out.flush();
                frames++;
                next += periodNs;
                long wait = next - System.nanoTime();
                if (wait > 0) Thread.sleep(wait / 1_000_000, (int) (wait % 1_000_000));
                else next = System.nanoTime(); // behind: no catching up in a burst
            }
        } catch (IOException | InterruptedException | RuntimeException e) {
            // the phone closed its camera, or the lab ends
        } finally {
            writer.dispose();
        }
    }

    @Override
    public void close() {
        open = false;
        try {
            server.close();
        } catch (IOException ignored) {
            // closed
        }
        Socket c = client;
        if (c != null) {
            try {
                c.close();
            } catch (IOException ignored) {
                // gone
            }
        }
    }
}
