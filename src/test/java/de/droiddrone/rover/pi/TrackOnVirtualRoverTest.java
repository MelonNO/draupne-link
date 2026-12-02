package de.droiddrone.rover.pi;

import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.rover.DriveInput;
import de.droiddrone.pc.rover.RoverLinkPort;
import de.droiddrone.pc.rover.track.GreyPicture;
import de.droiddrone.pc.rover.track.RoverTracking;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.virt.VirtualArduRover;
import de.droiddrone.rover.pi.virt.VirtualRover;
import de.droiddrone.rover.pi.virt.VirtualRoverCamera;
import de.droiddrone.rover.pi.virt.VirtualTrackTargets;
import de.droiddrone.testing.Waits;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 5 (T) end to end on a virtual rover (DEMO's kind): the virtual camera's picture with its cart (what
 * VirtualRoverCamera draws, at the tracker's 640 x 360, 200 ms old when it reaches the tracker) -> the PC's tracker and
 * loop -> the real DriveInput's ROVER_AIM over the PC's own link -> the real Pi program's GimbalControl -> the made-up
 * Pixhawk's gimbal -> the next picture. A locks on the cart in front; the cart drives 6 m to the side and back (up to
 * 5.7 deg/s); the gimbal follows it; A again lets go and the gimbal stands.
 */
class TrackOnVirtualRoverTest {
    static final int W = 640, H = 360;
    static final long PICTURE_AGE_MS = 200;

    private VirtualRover rover;
    private ControlLink pc;
    private DriveInput drive;
    private RoverTracking tracking;
    private volatile boolean on;
    private Thread joystick, camera;
    private volatile long cartFrom = Long.MAX_VALUE; // the cart stands at the middle of its track until the lock

    @AfterEach
    void down() throws Exception {
        on = false;
        if (joystick != null) joystick.join(2000);
        if (camera != null) camera.join(2000);
        if (drive != null) RoverTracking.bind(drive, null);
        if (pc != null) pc.close();
        if (rover != null) rover.close();
    }

    static RoverLinkPort port(ControlLink link) {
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

    private long cartMs() {
        return Math.max(0, MonoClock.ms() - cartFrom);
    }

    /** The cart's bearing from the rover against its nose, and the gimbal's yaw, deg. */
    private double[] bearingAndYaw(double startLat, double startLon) {
        VirtualArduRover.Snapshot s = rover.fc().snapshot();
        double camN = (s.lat() - startLat) * 111_320.0, camE = (s.lon() - startLon) * 111_320.0 * Math.cos(Math.toRadians(startLat));
        double[] c = VirtualTrackTargets.cart(cartMs());
        double bearing = Math.toDegrees(Math.atan2(c[1] - camE, c[0] - camN)) - s.headingDeg();
        return new double[]{bearing, s.gimbalYawDeg()};
    }

    @Test
    void aLocksOnTheCartAndTheGimbalFollowsItAsItDrivesThenAAgainLetsGo() throws Exception {
        PcConfig config = PcConfig.defaults();
        VirtualRover.Options o = new VirtualRover.Options();
        o.key = config.getKey();
        o.name = "RoverTango";
        o.unlocked = true;
        rover = VirtualRover.start(o);
        pc = new ControlLink(config, rover.address(), rover.port(), 0);
        pc.start();
        Waits.waitFor(() -> pc.getState() == ControlLink.State.READY, 10_000, "the link READY");
        PcHello.say(pc, rover.pi());
        Waits.waitFor(() -> pc.isGroundVehicle() && pc.roverHelloAnswered(), 8000, "a rover");
        drive = new DriveInput(port(pc), DriveInput.Layout.DEFAULT, MonoClock::ms, pc::nextRoverSeq);
        pc.setRoverStateSink(drive::onRoverState);
        tracking = new RoverTracking(MonoClock::ms);
        RoverTracking.bind(drive, tracking);
        Waits.waitFor(() -> rover.pi().fcLink().param("MNT1_TYPE") != null && drive.freshState() != null
                && drive.freshState().has(RoverWire.FLAG_GIMBAL), 10_000, "the gimbal in the rover's state at the PC");
        VirtualArduRover.Snapshot first = rover.fc().snapshot();
        double startLat = first.lat(), startLon = first.lon();
        on = true;
        joystick = new Thread(() -> { // the window's joystick thread: the pad not driving, the camera's aim still goes
            while (on) {
                drive.service();
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "testJoystick");
        camera = new Thread(() -> { // the virtual camera at 25 pictures a second, each reaching the tracker 200 ms later
            int[] px = new int[W * H];
            ArrayDeque<GreyPicture> late = new ArrayDeque<>();
            while (on) {
                long now = MonoClock.ms();
                VirtualArduRover.Snapshot s = rover.fc().snapshot();
                double camN = (s.lat() - startLat) * 111_320.0, camE = (s.lon() - startLon) * 111_320.0 * Math.cos(Math.toRadians(startLat));
                double yaw = s.headingDeg() + s.gimbalYawDeg(), hfov = VirtualRoverCamera.hfov(s.zoomTimes());
                VirtualRoverCamera.render(px, W, H, camN, camE, 1.0, yaw, s.gimbalPitchDeg(), hfov);
                VirtualTrackTargets.draw(px, W, H, camN, camE, 1.0, yaw, s.gimbalPitchDeg(), hfov, cartMs());
                for (int d = 5; d <= 11; d++) { // the camera's own small cross in the middle, as VirtualRoverCamera draws it
                    px[H / 2 * W + W / 2 - d] = px[H / 2 * W + W / 2 + d] = 0xffffff;
                    px[(H / 2 - d) * W + W / 2] = px[(H / 2 + d) * W + W / 2] = 0xffffff;
                }
                late.add(GreyPicture.fromRgb(px, W, H, now, (int) PICTURE_AGE_MS));
                while (!late.isEmpty() && late.peek().atMs() + PICTURE_AGE_MS <= now) tracking.offer(late.poll());
                try {
                    Thread.sleep(40);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "testVirtualCamera");
        joystick.start();
        camera.start();
        Thread.sleep(600); // pictures flowing
        double[] ahead = bearingAndYaw(startLat, startLon);
        assertEquals(0, ahead[0] - ahead[1], 1.5, "the cart straight ahead, under the crosshair");

        tracking.toggle(); // A
        Waits.waitFor(() -> tracking.mode() == RoverTracking.Mode.LOCKED, 3000, "locked on the cart");
        cartFrom = MonoClock.ms(); // the cart drives off: 6 m east, back, 6 m west ...
        long start = MonoClock.ms();
        double worst = 0, widest = 0, worstBox = 0;
        int lostSeen = 0;
        while (MonoClock.ms() - start < 14_000) {
            Thread.sleep(100);
            assertNotEquals(RoverTracking.Mode.OFF, tracking.mode(), "let go while following, after " + (MonoClock.ms() - start) + " ms");
            if (tracking.mode() == RoverTracking.Mode.LOST) lostSeen++;
            double[] by = bearingAndYaw(startLat, startLon);
            widest = Math.max(widest, Math.abs(by[1]));
            if (MonoClock.ms() - start > 2500) {
                worst = Math.max(worst, Math.abs(by[0] - by[1]));
                RoverTracking.View v = tracking.view();
                worstBox = Math.max(worstBox, Math.max(Math.abs(v.cx() - 0.5), Math.abs(v.cy() - 0.5)));
            }
        }
        System.out.printf(Locale.ROOT, "tracking on the virtual rover: the gimbal turned to %.1f deg, at most %.2f deg off the cart after 2.5 s,"
                + " the square at most %.2f of the picture from its centre, LOST seen %d times%n", widest, worst, worstBox, lostSeen);
        assertTrue(widest > 15, "the gimbal followed the cart out to " + widest + " deg");
        assertTrue(worst < 4, "the cart at most " + worst + " deg off the gimbal's aim");
        assertTrue(worstBox < 0.15, "the square " + worstBox + " of the picture from its centre");

        tracking.toggle(); // A again
        assertEquals(RoverTracking.Mode.OFF, tracking.mode());
        Thread.sleep(500); // the last ROVER_AIM (an all-zero one) has reached the gimbal
        double y0 = rover.fc().snapshot().gimbalYawDeg();
        Thread.sleep(800);
        assertEquals(y0, rover.fc().snapshot().gimbalYawDeg(), 0.3, "let go: the gimbal stands");
    }
}
