package de.droiddrone.pc.gui;

import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.GamepadInput;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverLinkPort;
import de.droiddrone.pc.rover.track.RoverTracking;
import de.droiddrone.pc.video.H264Encoder;
import de.droiddrone.pc.video.VideoPipeline;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.virt.VirtualRover;
import de.droiddrone.rover.pi.virt.VirtualRoverCamera;
import de.droiddrone.rover.pi.virt.VirtualTrackTargets;
import de.droiddrone.testing.Waits;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Round 11 (D1, the pilot: "The moving tracker on rover does not show in the osd"): the tracking square through the
 * window's own paint, not the square painted by itself - a decoded picture -> the video's picture tap -> the tracker ->
 * its view -> the rover's OSD (RoverOsd.paintOverlay with the window's driving, RoverOsd.current as RoverPanel sets it)
 * -> VideoView.paintComponent's pixels, with the A press as MainWindow wires it. Proof that the square is there: the
 * same picture painted while tracking and again right after A lets go differs along the square's four sides and not
 * inside it (any background, the cart's white board too), and TRACK is in its box. Pictures for the eye to
 * %LOCALAPPDATA%\DraupneRover\round11\shots\D1-*.png.
 */
class RoverTrackSquareOnScreenTest {
    static final int W = 1280, H = 720;
    /** DEMO's camera (VirtualRover.Options): 800 x 450 at 25 pictures a second. */
    static final int VW = 800, VH = 450;

    private VideoPipeline video;
    private Thread camera;
    private final AtomicBoolean on = new AtomicBoolean(true);
    private RoverDriving wasCurrent = RoverOsd.current;
    private VirtualRover rover;
    private ControlLink pc;
    private RoverTracking bound;
    private DriveInput boundTo;

    @AfterEach
    void down() throws Exception {
        on.set(false);
        if (camera != null) camera.join(2000);
        RoverOsd.current = wasCurrent;
        if (bound != null) {
            bound.release("test");
            bound.attach(null, null, null);
            RoverTracking.bind(boundTo, null);
        }
        if (pc != null) pc.close();
        if (video != null) video.close();
        if (rover != null) rover.close();
    }

    static Path shots() throws Exception {
        Path dir = Path.of(System.getenv().getOrDefault("LOCALAPPDATA", System.getProperty("java.io.tmpdir")), "DraupneRover", "round11", "shots");
        Files.createDirectories(dir);
        return dir;
    }

    /** The window's video view for a rover: the OSD's sample figures, a rover's state, this layout. */
    static VideoView roverView(OsdLayout layout) {
        VideoView view = new VideoView();
        view.setSize(W, H);
        view.setOsdSource(new OsdPreview()::data);
        view.setOsdLayout(layout);
        RoverWire.State s = new RoverWire.State();
        s.flags = RoverWire.FLAG_FC_LINK | RoverWire.FLAG_GIMBAL;
        s.zoomX10 = 10;
        view.setRover(() -> true, () -> s);
        return view;
    }

    /**
     * DEMO's camera standing still (the cart in front, at the middle of its track), H.264 as the virtual rover sends it,
     * into the window's pipeline 25 times a second.
     */
    private void feed(VideoPipeline v) throws Exception {
        H264Encoder enc = new H264Encoder(VW, VH, 25, 1_200_000, 50);
        v.onVideoConfig(VW, VH, false, false, enc.config());
        camera = new Thread(() -> {
            int[] px = new int[VW * VH];
            VirtualRoverCamera.render(px, VW, VH, 0, 0, 1.0, 0, 0, VirtualRoverCamera.hfov(1));
            VirtualTrackTargets.draw(px, VW, VH, 0, 0, 1.0, 0, 0, VirtualRoverCamera.hfov(1), 0);
            short n = 0;
            try (enc) {
                while (on.get()) {
                    for (H264Encoder.Packet p : enc.encode(px, n == 0)) {
                        byte[] b = p.data();
                        v.onVideoFragment(p.keyFrame(), ++n, 0, b.length, b, 0, b.length);
                    }
                    Thread.sleep(40);
                }
            } catch (Exception e) {
                if (on.get()) e.printStackTrace();
            }
        }, "testCamera");
        camera.start();
    }

    /** VideoView's own paint into a picture of the window's size. */
    static BufferedImage paint(VideoView view) {
        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        view.paintComponent(g);
        g.dispose();
        return img;
    }

    /**
     * The pictures stop (the pipeline closed: the last one stays on the view); then the same picture painted while
     * tracking and again after A lets go (MainWindow's own call: of(drive).toggle()). The square's four sides and the
     * TRACK word are what differs.
     * @return the painted picture with the square
     */
    private BufferedImage assertSquareOnScreen(VideoView view, RoverDriving d, String shot) throws Exception {
        RoverTracking t = RoverTracking.of(d.drive());
        on.set(false);
        camera.join(2000);
        video.close(); // no picture after this one: A and B are the same picture
        paint(view); // takes the last picture handed over
        RoverTracking.View v = t.view();
        assertNotEquals(RoverTracking.Mode.OFF, v.mode(), "still tracking when painted");
        BufferedImage with = paint(view);
        t.toggle(); // A again: lets go at once
        assertEquals(RoverTracking.Mode.OFF, t.mode());
        BufferedImage without = paint(view);
        Rectangle pic = view.pictureRect();
        double[] c = v.shownCentre();
        double sw = v.w() * pic.width, sh = v.h() * pic.height;
        Rectangle2D sq = new Rectangle2D.Double(pic.x + c[0] * pic.width - sw / 2, pic.y + c[1] * pic.height - sh / 2, sw, sh);
        double[] sides = sidesDrawn(with, without, sq);
        String said = String.format(Locale.ROOT, "%s at %.0f,%.0f %.0fx%.0f: top %.2f bottom %.2f left %.2f right %.2f, inside %.3f",
                v.mode(), sq.getX(), sq.getY(), sq.getWidth(), sq.getHeight(), sides[0], sides[1], sides[2], sides[3], sides[4]);
        System.out.println(shot + ": the square " + said);
        for (int i = 0; i < 4; i++) assertTrue(sides[i] >= 0.9, "the square's side " + i + " drawn on the screen: " + said);
        assertTrue(sides[4] < 0.01, "nothing drawn inside it (the picture shows through): " + said);
        Rectangle2D word = RoverOsdItems.boxIn(pic, view.shownLayout(), RoverTrackUi.KEY);
        assertNotNull(word, "TRACK is on in this layout");
        assertTrue(differing(with, without, word.getBounds()) > 30, "TRACK drawn in its box while tracking");
        ImageIO.write(with, "png", shots().resolve(shot).toFile());
        return with;
    }

    /**
     * How much of each side of sq (top, bottom, left, right: the share of points along it, corners left out) has a
     * pixel within 4 px across it that differs between the two paints; [4]: the share of differing pixels inside.
     */
    static double[] sidesDrawn(BufferedImage a, BufferedImage b, Rectangle2D sq) {
        double[] out = new double[5];
        int x0 = (int) Math.round(sq.getX()), y0 = (int) Math.round(sq.getY());
        int x1 = (int) Math.round(sq.getMaxX()), y1 = (int) Math.round(sq.getMaxY());
        out[0] = along(a, b, x0 + 6, x1 - 6, y0, true);
        out[1] = along(a, b, x0 + 6, x1 - 6, y1, true);
        out[2] = along(a, b, y0 + 6, y1 - 6, x0, false);
        out[3] = along(a, b, y0 + 6, y1 - 6, x1, false);
        Rectangle inside = new Rectangle(x0 + 8, y0 + 8, Math.max(0, x1 - x0 - 16), Math.max(0, y1 - y0 - 16));
        out[4] = inside.isEmpty() ? 0 : differing(a, b, inside) / (double) (inside.width * inside.height);
        return out;
    }

    private static double along(BufferedImage a, BufferedImage b, int from, int to, int at, boolean horizontal) {
        int points = 0, hit = 0;
        for (int p = from; p <= to; p += 3) {
            points++;
            for (int d = -4; d <= 4; d++) {
                int x = horizontal ? p : at + d, y = horizontal ? at + d : p;
                if (x < 0 || y < 0 || x >= a.getWidth() || y >= a.getHeight()) continue;
                if (differs(a.getRGB(x, y), b.getRGB(x, y))) {
                    hit++;
                    break;
                }
            }
        }
        return points == 0 ? 0 : hit / (double) points;
    }

    static int differing(BufferedImage a, BufferedImage b, Rectangle r) {
        Rectangle in = r.intersection(new Rectangle(0, 0, a.getWidth(), a.getHeight()));
        int n = 0;
        for (int y = in.y; y < in.y + in.height; y++)
            for (int x = in.x; x < in.x + in.width; x++) if (differs(a.getRGB(x, y), b.getRGB(x, y))) n++;
        return n;
    }

    private static boolean differs(int p, int q) {
        return Math.abs((p >> 16 & 255) - (q >> 16 & 255)) + Math.abs((p >> 8 & 255) - (q >> 8 & 255)) + Math.abs((p & 255) - (q & 255)) > 24;
    }

    /** A rover's driving as the window builds one, on a ground vehicle's link; the OSD's driving as the window tick sets it. */
    private RoverDriving windowsDriving() {
        RoverDriving d = RoverLinkDownDisconnectTest.drivingAsTheWindowBuildsIt(true);
        RoverOsd.current = RoverPanel.osdDriving(d); // RoverPanel.follow, each window tick
        assertSame(d, RoverOsd.current);
        return d;
    }

    /** The pictures through the window's pipeline (software or on the GPU), A pressed, the square on the screen. */
    private void throughThePipeline(boolean gpu, OsdLayout layout, String shot) throws Exception {
        VideoView view = roverView(layout);
        RoverDriving d = windowsDriving();
        bound = new RoverTracking(MonoClock::ms); // this test's own tracker for this connection (the app's stays untouched)
        boundTo = d.drive();
        RoverTracking.bind(boundTo, bound);
        video = new VideoPipeline(view, () -> 40);
        video.setHardwareDecode(gpu);
        feed(video);
        Waits.waitFor(view::hasPicture, 20_000, "the picture on the view");
        if (gpu) assumeTrue(video.stats().hardware(), "no GPU decoding on this PC: " + video.stats().error());
        else assertFalse(video.stats().hardware());
        // MainWindow's A (its line in connect): the connection's video to the tracker, then lock / let go
        RoverTracking.of(d.drive()).attach(video, view::pictureFlipX, view::isUpsideDown);
        RoverTracking.of(d.drive()).toggle();
        Waits.waitFor(() -> bound.mode() == RoverTracking.Mode.LOCKED, 5000, "TRACK on");
        Thread.sleep(400); // a few pictures through the tracker after the lock
        assertSquareOnScreen(view, d, shot);
    }

    @Test
    void softwareDecodedPicturesGetTheSquareOnTheScreen() throws Exception {
        throughThePipeline(false, OsdLayout.defaults(), "D1-square-software.png");
    }

    /** The pilot decodes on the GPU (hardwareDecode=true): the tracker's picture is the copy brought back for the screen. */
    @Test
    void gpuDecodedPicturesGetTheSquareOnTheScreen() throws Exception {
        throughThePipeline(true, OsdLayout.defaults(), "D1-square-gpu.png");
    }

    /** The pilot's own layout (his screen of 2 Dec 22:32, read where it lies - never copied into the repository). */
    @Test
    void withThePilotsLayout() throws Exception {
        Path file = Path.of(System.getenv().getOrDefault("LOCALAPPDATA", ""), "DraupneRover", "round6", "pilot-osd-layout.properties");
        assumeTrue(Files.exists(file), "the pilot's layout is on the bench PC only");
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file)) {
            p.load(r);
        }
        throughThePipeline(true, OsdLayout.load(p::getProperty), "D1-square-pilot-layout.png");
    }

    /**
     * DEMO's rover end to end as the window has it: the virtual rover's own camera (H.264 through its Pi's video sender)
     * -> the PC's link -> the window's pipeline (on the GPU, as the pilot's setting) -> the view; the rover's driving on
     * that link, its stick path running (drive.service: the tracker's merge); MainWindow's two calls.
     */
    @Test
    void aDemoRoversCameraEndToEnd() throws Exception {
        PcConfig config = PcConfig.defaults();
        VirtualRover.Options o = new VirtualRover.Options();
        o.key = config.getKey();
        o.name = "RoverYankee";
        o.camera = true;
        rover = VirtualRover.start(o);
        pc = new ControlLink(config, rover.address(), rover.port(), 0);
        VideoView view = roverView(OsdLayout.defaults());
        video = new VideoPipeline(view, () -> 40);
        video.setHardwareDecode(true);
        pc.setVideoListener(video, false);
        video.attach(pc);
        pc.start();
        RoverLinkPort port = linkPort(pc);
        DriveInput drive = new DriveInput(port, DriveInput.Layout.DEFAULT, MonoClock::ms, pc::nextRoverSeq);
        pc.setRoverStateSink(drive::onRoverState);
        RoverDriving d = new RoverDriving(port, drive, new GamepadInput(new GamepadInput.Source() {
            public List<de.droiddrone.pc.Joystick.Info> pads() {
                return List.of();
            }

            public de.droiddrone.pc.rover.PadState read(de.droiddrone.pc.Joystick.Info pad) {
                return de.droiddrone.pc.rover.PadState.rest();
            }

            public boolean isPad(de.droiddrone.pc.Joystick.Info device) {
                return false;
            }
        }), () -> RoverDriving.Pick.AUTO, MonoClock::ms);
        view.setRover(pc::isGroundVehicle, pc::getRoverState); // MainWindow's two lines
        view.setRoverKindUnknown(() -> pc.vehicle() == null);
        Waits.waitFor(() -> view.hasPicture() && pc.isGroundVehicle() && drive.lastState() != null, 20_000, "the rover's picture and state");
        RoverOsd.current = RoverPanel.osdDriving(d); // the window tick
        assertSame(d, RoverOsd.current);
        camera = new Thread(() -> { // the joystick thread: the stick path, the tracker's merge in it
            while (on.get()) {
                drive.service();
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "testJoystick");
        camera.start();
        // MainWindow l.3078 (app() there is of(drive): nothing is bound in the app). A tracker of this test's own: the
        // app's one lets go when another connection's stick path asks it (another test's DriveInput in this JVM did)
        bound = new RoverTracking(MonoClock::ms);
        boundTo = drive;
        RoverTracking.bind(drive, bound);
        RoverTracking.of(d.drive()).attach(video, view::pictureFlipX, view::isUpsideDown);
        RoverTracking.of(d.drive()).toggle();
        Waits.waitFor(() -> bound.mode() == RoverTracking.Mode.LOCKED, 5000, "TRACK on");
        Thread.sleep(400);
        System.out.println("DEMO rover: decoded on the GPU " + video.stats().hardware() + ", " + video.stats().width() + "x" + video.stats().height());
        assertSquareOnScreen(view, d, "D1-square-demo-rover.png");
    }

    static RoverLinkPort linkPort(ControlLink link) {
        return new RoverLinkPort() {
            public boolean send(byte packetId, byte[] payload) {
                return link.sendRover(packetId, payload);
            }

            public boolean stop() {
                return true;
            }

            public boolean go() {
                return true;
            }

            public int mode() {
                return -1;
            }

            public boolean isGroundVehicle() {
                return link.isGroundVehicle();
            }
        };
    }
}
