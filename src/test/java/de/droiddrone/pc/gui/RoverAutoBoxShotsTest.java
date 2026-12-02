package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.auto.RoadRoute;
import de.droiddrone.pc.rover.roads.Mark;
import de.droiddrone.pc.rover.roads.RoadPath;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover round 3: the route box with a road path's marks (motorway, motor road, no access with the same weight as a public
 * road; gates and fords counted) and the GO HERE box, painted offscreen (made, never shown). With DRAUPNE_ROUND3_SHOTS
 * set, written to %LOCALAPPDATA%\DraupneRover\round3\shots\i-box-*.png to be looked at.
 */
class RoverAutoBoxShotsTest {
    static final double LAT = 59.9, LON = 10.7, M = 1 / 111_320.0;

    static RoadPath road() {
        List<double[]> pts = new ArrayList<>();
        for (int i = 0; i <= 40; i++) pts.add(new double[]{LAT + i * 50 * M, LON + (i > 20 ? (i - 20) * 50 * M * 2 : 0)});
        List<RoadPath.Stretch> marks = List.of(
                new RoadPath.Stretch(Mark.OFF_WAY, 0, 1, 0, 30, ""),
                new RoadPath.Stretch(Mark.PUBLIC_ROAD, 1, 10, 30, 480, ""),
                new RoadPath.Stretch(Mark.MOTORWAY, 10, 20, 480, 1000, ""),
                new RoadPath.Stretch(Mark.MOTOR_ROAD, 20, 25, 1000, 1250, ""),
                new RoadPath.Stretch(Mark.NO_ACCESS, 25, 27, 1250, 1350, ""),
                new RoadPath.Stretch(Mark.GATE, 27, 27, 1350, 1350, "gate"),
                new RoadPath.Stretch(Mark.FORD, 33, 33, 1700, 1700, "ford"));
        return new RoadPath(RoadPath.Status.FOUND, "", pts, 2100, 1300, marks);
    }

    private static BufferedImage paint(java.awt.Container c) {
        c.doLayout();
        BufferedImage img = new BufferedImage(c.getWidth(), c.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        c.printAll(g);
        g.dispose();
        return img;
    }

    @Test
    void theRouteBoxWithARoadsMarksAndTheGoHereBox() throws Exception {
        String shots = System.getenv("DRAUPNE_ROUND3_SHOTS");
        Path out = shots == null ? null : Path.of(System.getenv("LOCALAPPDATA"), "DraupneRover", "round3", "shots");
        if (out != null) Files.createDirectories(out);
        RoverAutoGoHereTest.Port port = new RoverAutoGoHereTest.Port();
        BufferedImage[] img = new BufferedImage[2];
        List<String> notes = RoadRoute.notes(road());
        SwingUtilities.invokeAndWait(() -> {
            RoverAutoUi ui = new RoverAutoUi(null, port);
            ui.showBoxes = false;
            ui.routes().showRoad(RoadRoute.of(road()), notes);
            RoverAutoBox box = ui.box();
            box.pack();
            img[0] = paint(box.getContentPane());
            box.close();
            ui.goHere("RoverAlpha", LAT + 0.001, LON);
            ui.box().pack();
            img[1] = paint(ui.box().getContentPane());
            ui.box().close();
        });
        assertTrue(notes.contains("520 m motorway: your risk assessment."), notes.toString());
        assertTrue(notes.contains("250 m motor road: your risk assessment."), notes.toString());
        assertTrue(notes.contains("100 m no access: your risk assessment."), notes.toString());
        assertTrue(notes.contains("450 m public road: your risk assessment."), notes.toString());
        assertTrue(img[0].getWidth() > 200 && img[0].getHeight() > 200);
        if (out != null) {
            ImageIO.write(img[0], "png", out.resolve("i-box-route-road.png").toFile());
            ImageIO.write(img[1], "png", out.resolve("i-box-go-here.png").toFile());
        }
    }
}
