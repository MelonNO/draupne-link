package de.droiddrone.pc.fleet;

import de.droiddrone.pc.map.TileCache;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The SITL lab's real ground: the tile maths, and (LAB_GROUND_SHOT=folder) pictures of the lab's place to look at. */
class LabGroundTest {
    /**
     * Q-34 (2026-11-25, the pilot: "lift"): another drone near the camera stands on the ground as the camera draws it (flat
     * at the camera's height within PLANE_M), at its own height over its own ground - as the BTR; farther, as it is.
     */
    @org.junit.jupiter.api.Test
    void anotherDroneNearTheCameraIsDrawnOnItsDrawnGroundAsTheBtr() {
        // the road 14 m under the post's ground, 60 m off; a drone 3 m over the road
        org.junit.jupiter.api.Assertions.assertEquals(303, LabGround.drawnDroneUp(289, 286, 300, 60), 1e-9, "on the plane, 3 m over it");
        org.junit.jupiter.api.Assertions.assertEquals(300, LabGround.drawnDroneUp(280, 286, 300, 60), 1e-9, "never under its ground");
        org.junit.jupiter.api.Assertions.assertEquals(289, LabGround.drawnDroneUp(289, 286, 300, LabGround.PLANE_M + 1), 1e-9, "farther: its own height");
        org.junit.jupiter.api.Assertions.assertEquals(330, LabGround.drawnDroneUp(330, 320, 300, 60), 1e-9, "over higher ground: as it is");
    }


    @Test
    void theImageryZoomCoversTwoKilometresWithTheTexture() {
        for (double lat : new double[]{0, 45, 60.86, 70}) {
            int z = LabGround.zoomFor(lat);
            double side = 156543.03392 * Math.cos(Math.toRadians(lat)) / (1L << z) * LabGround.TEX;
            assertTrue(side >= LabGround.SIDE_M && side < 2 * LabGround.SIDE_M, lat + ": zoom " + z + " covers " + side + " m");
        }
        assertEquals(16, LabGround.zoomFor(60.86), "the lab's place: zoom 16, about 1.2 m a pixel");
    }

    @Test
    void mercatorThereAndBack() {
        double lat = 60.862802, lon = 11.751004;
        int z = 16;
        assertEquals(lat, LabGround.latOf(LabGround.worldY(lat, z), z), 1e-9);
        assertEquals(lon, LabGround.lonOf(LabGround.worldX(lon, z), z), 1e-9);
    }

    /** 2026-11-24, the pilot: "i cant see any of the other drones" - never under 12 pixels across. */
    @Test
    void anotherDroneStaysInSightFarOff() {
        double f = 480; // a 960-wide picture, 90 degrees across
        assertEquals(1, LabGround.spotScale(5, f), 1e-9, "close: true size");
        double far = LabGround.spotScale(1000, f);
        assertEquals(LabGround.DRONE_MIN_PX, LabGround.DRONE_M * far * f / 1000, 1e-6, "1 km off: 12 pixels across");
        assertTrue(LabGround.spotScale(60, f) > 1, "60 m off (the apron): drawn larger than its 2 pixels");
    }

    /** LAB_GROUND_SHOT=folder: the lab's place from four drone poses, as PNGs, with the time each picture took. */
    @Test
    void picturesOfTheLabsPlace() throws Exception {
        String out = System.getenv("LAB_GROUND_SHOT");
        if (out == null || out.isBlank()) return;
        Path dir = Files.createDirectories(Path.of(out));
        LabGround g = LabGround.build(60.862802, 11.751004, 272, new TileCache(TileCache.defaultDir()));
        System.out.println(g.summary());
        LabCameraView view = new LabCameraView("shot", g);
        BufferedImage img = new BufferedImage(960, 540, BufferedImage.TYPE_INT_RGB);
        double[][] poses = { // north, east, height, roll, pitch, heading
                {-1.7, 52.2, 0, 0.1, 0.1, 337.3}, // phone 3's drone on the ground (2026-11-24, as ArduPilot said)
                {0, 0, 0, 0, 0, 0},
                {0, 0, 30, 0, -5, 90},
                {50, 0, 80, 0, -35, 180},
                {0, 0, 120, 20, -15, 270}};
        for (int i = 0; i < poses.length; i++) {
            double[] p = poses[i];
            view.render(img, p[0], p[1], p[2], p[3], p[4], p[5], 0); // once to warm up
            long t0 = System.nanoTime();
            for (int k = 0; k < 5; k++) view.render(img, p[0], p[1], p[2], p[3], p[4], p[5], 0);
            double ms = (System.nanoTime() - t0) / 5e6;
            ImageIO.write(img, "png", dir.resolve("ground-" + i + ".png").toFile());
            System.out.printf("pose %d: %.1f ms a picture%n", i, ms);
        }
        // other drones in the picture (Drone setup's 3D drone): 6 m ahead banking, 15 m ahead, 40 m off to the right
        view.setOthers(() -> java.util.List.of(new double[]{6, 0, 20.5, 25, -10, 30}, new double[]{15, -3, 19, 0, 0, 180},
                new double[]{35, 20, 22, 0, 0, 90}, new double[]{400, -60, 30, 0, 0, 0}, new double[]{900, 150, 0, 0, 0, 0}));
        view.render(img, 0, 0, 20, 0, 0, 0, 0);
        ImageIO.write(img, "png", dir.resolve("ground-drones.png").toFile());
        view.setOthers(null);
    }
}
