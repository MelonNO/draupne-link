package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.auto.RoadRoute;
import de.droiddrone.pc.rover.auto.RoverRoute;
import de.droiddrone.pc.rover.roads.RoadPath;

import javax.swing.JDialog;
import java.awt.Window;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * GO HERE BY ROADS (rover round 2): from the rover to the place clicked along roads and trails - builder J's box
 * (RoverRoadsBox: finds the path, draws it with its marked stretches, APPROVE / CANCEL) in a small window of its own; its
 * APPROVE only hands the path over: here it becomes the rover's route (thinned, forwards, at the self-driving limit) in
 * the rover's own route box, with J's marks as the pilot's notes - nothing starts before that box's START.
 * Window thread only.
 */
final class RoverAutoRoads {
    private final RoverAutoStrip strip;
    /** Makes J's box with its two hooks; tests give one with a made-up planner. */
    BiFunction<Consumer<RoadPath>, Runnable, RoverRoadsBox> boxes = RoverRoadsBox::forThisPc;
    /** The map the path is drawn on (the map window's if open, else the small one); null: none. */
    Supplier<MapView> map = () -> null;
    private JDialog dialog;
    private RoverRoadsBox box;

    RoverAutoRoads(RoverAutoStrip strip) {
        this.strip = strip;
    }

    /** A path from start to end ({lat, lon}) asked of J's box, shown in its window. */
    void ask(double[] start, double[] end) {
        if (box == null) {
            box = boxes.apply(this::approved, this::cancelled);
            Window owner = strip.owner();
            dialog = new JDialog(owner, "Road path", java.awt.Dialog.ModalityType.MODELESS);
            dialog.setContentPane(box);
            dialog.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
            dialog.addWindowListener(new java.awt.event.WindowAdapter() {
                @Override
                public void windowClosing(java.awt.event.WindowEvent e) {
                    cancelled();
                }
            });
            dialog.pack();
            dialog.setLocationRelativeTo(owner);
        }
        MapView m = map.get();
        if (m != null) box.attach(m);
        if (strip.showBoxes) dialog.setVisible(true);
        box.ask(start, end);
    }

    /** J's APPROVE: the path, now the rover's route in its box (START there). */
    private void approved(RoadPath p) {
        close();
        RoverRoute r = RoadRoute.of(p);
        List<String> notes = RoadRoute.notes(p);
        strip.routes().showRoad(r, notes);
    }

    private void cancelled() {
        close();
    }

    private void close() {
        if (box != null) box.detach();
        if (dialog != null) dialog.dispose();
        box = null;
        dialog = null;
    }

    /** J's box open now (tests); null: none. */
    RoverRoadsBox box() {
        return box;
    }
}
