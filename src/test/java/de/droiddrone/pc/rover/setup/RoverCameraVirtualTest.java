package de.droiddrone.pc.rover.setup;

import de.droiddrone.pc.PcConfig;
import de.droiddrone.rover.pi.virt.VirtualRover;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 8: the setup's camera checks on a virtual rover with its made-up camera and Siyi gimbal, over the app's own
 * link (AppBench): PICTURE (frames counted as they arrive, the size and the rate said), AIM (a small move and back,
 * read from the rover's state), ZOOM (in and back). Nothing armed.
 */
class RoverCameraVirtualTest {
    private VirtualRover rover;
    private AppBench bench;
    private final List<String> lines = new CopyOnWriteArrayList<>();

    @AfterEach
    void down() {
        if (bench != null) bench.close();
        if (rover != null) rover.close();
    }

    private RoverCameraCheck start(boolean camera, boolean gimbal) throws Exception {
        PcConfig config = PcConfig.defaults();
        VirtualRover.Options o = new VirtualRover.Options();
        o.key = config.getKey();
        o.name = "RoverBravo";
        o.camera = camera;
        o.cameraWidth = 320;
        o.cameraHeight = 180;
        o.cameraFps = 20;
        o.fc.gimbal = gimbal;
        rover = VirtualRover.start(o);
        bench = new AppBench(config, () -> new AppBench.Target("RoverBravo", rover.address(), rover.port()), lines::add);
        return new RoverCameraCheck(bench);
    }

    private RoverSetupSteps.Outcome run(RoverCameraCheck c, RoverSetupSteps.CameraCheck k) {
        RoverSetupSteps.Outcome o = c.check(k, lines::add);
        lines.add(k + ": " + o);
        return o;
    }

    @Test
    void pictureAimAndZoomOnAVirtualRover() throws Exception {
        RoverCameraCheck c = start(true, true);
        RoverSetupSteps.Outcome p = run(c, RoverSetupSteps.CameraCheck.PICTURE);
        assertTrue(p.done(), "a picture: " + lines);
        assertTrue(p.line().contains("320x180"), "its size: " + p.line());
        assertTrue(p.line().contains("frames a second"), "its rate: " + p.line());
        double yaw0 = rover.fc().snapshot().gimbalYawDeg();
        RoverSetupSteps.Outcome a = run(c, RoverSetupSteps.CameraCheck.AIM);
        assertTrue(a.done(), "aimed and back: " + lines);
        assertEquals(yaw0, rover.fc().snapshot().gimbalYawDeg(), 3, "back where it looked");
        double zoom0 = rover.fc().snapshot().zoomTimes();
        RoverSetupSteps.Outcome z = run(c, RoverSetupSteps.CameraCheck.ZOOM);
        assertTrue(z.done(), "zoomed in and back: " + lines);
        assertEquals(zoom0, rover.fc().snapshot().zoomTimes(), 0.3, "back to its zoom");
        assertFalse(rover.fc().snapshot().armed(), "nothing armed");
    }

    @Test
    void noCameraNoPictureSaysWhatToDo() throws Exception {
        RoverCameraCheck c = start(false, true);
        RoverSetupSteps.Outcome p = run(c, RoverSetupSteps.CameraCheck.PICTURE);
        assertFalse(p.done(), lines.toString());
        assertTrue(p.line().startsWith("No picture"), p.line());
    }

    @Test
    void aGimbalThatDoesNotAnswerIsSaid() throws Exception {
        RoverCameraCheck c = start(false, false);
        RoverSetupSteps.Outcome a = run(c, RoverSetupSteps.CameraCheck.AIM);
        assertFalse(a.done(), lines.toString());
        assertTrue(a.line().contains("gimbal"), a.line());
    }

    @Test
    void recordIsGoneForARover() {
        for (RoverSetupSteps.CameraCheck k : RoverSetupSteps.CameraCheck.values()) assertNotEquals("RECORD", k.name(), "round 6: no record step");
    }
}
