package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.roads.OsmRoads;
import de.droiddrone.pc.rover.roads.RoadPath;
import de.droiddrone.pc.rover.roads.Roads;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics2D;
import java.util.concurrent.Executor;
import java.util.function.BiFunction;
import java.util.function.Consumer;

/**
 * Roads and trails for a rover, the pilot's side: the end point is clicked (the self-driving part calls {@link #ask}),
 * the path is found off the Swing thread and drawn on the map with its marked stretches, a short list says what it is
 * ("2.3 km, 14 min, 1 gate, 300 m public road"), and APPROVE hands the path's points to the self-driving part's hook;
 * CANCEL drops it. Nothing here drives or starts anything. FETCH ROADS asks for the area's ways when none are kept
 * (never while a vehicle may be armed: Roads says so). The sources' attribution is always shown.
 * <p>
 * On the map it is MapView's overlay, in front of whatever overlay was there ({@link #attach}): that one is still drawn.
 */
final class RoverRoadsBox extends JPanel implements MapView.Overlay {
    static final String ATTRIBUTION = "Roads © OpenStreetMap contributors (ODbL). Norway: Statens vegvesen (NLOD), © Kartverket (CC BY 4.0).";
    static final String FINDING = "Finding a path...";
    static final String FETCHING = "Fetching roads...";

    private final BiFunction<double[], double[], RoadPath> planner;
    private final BiFunction<double[], double[], OsmRoads.Report> fetcher;
    private final Executor work;
    private final Consumer<RoadPath> onApprove;
    private final Runnable onCancel;
    final JLabel summary = Theme.label(" ", Theme.font(Font.BOLD, 13f), Theme.TEXT);
    final JLabel note = Theme.label(" ", Theme.font(Font.PLAIN, 12f), Theme.WARN);
    final JLabel attribution = Theme.label(ATTRIBUTION, Theme.font(Font.PLAIN, 10.5f), Theme.MUTED);
    final JButton approve = Theme.primaryButton("APPROVE");
    final JButton cancel = Theme.secondaryButton("CANCEL");
    final JButton fetch = Theme.secondaryButton("FETCH ROADS");
    private volatile RoadPath path;
    private double[] from, to;
    private int asked; // the newest request: an older answer coming late is dropped
    private MapView map;
    private MapView.Overlay before;

    /** This PC's roads, worked out on a thread of its own. */
    static RoverRoadsBox forThisPc(Consumer<RoadPath> onApprove, Runnable onCancel) {
        Roads roads = Roads.forThisPc();
        Executor one = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "rover-roads");
            t.setDaemon(true);
            return t;
        });
        return new RoverRoadsBox(roads::plan, roads::fetch, one, onApprove, onCancel);
    }

    /**
     * @param onApprove the self-driving part's hook: gets the approved path (its points in driving order)
     * @param onCancel  told when the pilot cancels
     */
    RoverRoadsBox(BiFunction<double[], double[], RoadPath> planner, BiFunction<double[], double[], OsmRoads.Report> fetcher,
                  Executor work, Consumer<RoadPath> onApprove, Runnable onCancel) {
        this.planner = planner;
        this.fetcher = fetcher;
        this.work = work;
        this.onApprove = onApprove;
        this.onCancel = onCancel;
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        setBackground(Theme.PANEL);
        setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
        Theme.transparent(buttons);
        buttons.add(approve);
        buttons.add(cancel);
        buttons.add(fetch);
        for (javax.swing.JComponent c : new javax.swing.JComponent[]{summary, note, buttons, attribution}) c.setAlignmentX(LEFT_ALIGNMENT);
        add(Theme.label("ROAD PATH", Theme.headingFont(12.5f), Theme.ACCENT));
        add(summary);
        add(note);
        add(buttons);
        add(attribution);
        Theme.greyWhenOff(cancel, fetch);
        approve.addActionListener(e -> approve());
        cancel.addActionListener(e -> cancel());
        fetch.addActionListener(e -> fetchRoads());
        clear();
    }

    /** The path on show (null: none). */
    RoadPath path() {
        return path;
    }

    /** A path from a start to the clicked end ({lat, lon}): found off the Swing thread, then shown. Swing thread. */
    void ask(double[] start, double[] end) {
        from = start.clone();
        to = end.clone();
        int n = ++asked;
        show(null);
        summary.setText(FINDING);
        note.setText(" ");
        cancel.setEnabled(true);
        double[] f = from, t = to;
        work.execute(() -> {
            RoadPath p = planner.apply(f, t);
            SwingUtilities.invokeLater(() -> {
                if (n == asked) show(p);
            });
        });
    }

    /** A path, or why there is none. Swing thread. */
    void show(RoadPath p) {
        path = p != null && p.found() ? p : null;
        approve.setEnabled(path != null);
        if (p != null) {
            summary.setText(p.found() ? p.summary() : "No path");
            note.setText(p.message().isEmpty() ? " " : p.message());
            boolean roadsMissing = p.status() == RoadPath.Status.NO_ROADS || p.message().contains(Roads.PART_MISSING);
            fetch.setVisible(roadsMissing);
            fetch.setEnabled(roadsMissing);
        }
        if (map != null) map.repaint();
    }

    private void approve() {
        RoadPath p = path;
        if (p == null) return;
        clear();
        onApprove.accept(p);
    }

    private void cancel() {
        clear();
        onCancel.run();
    }

    /** Nothing on show; a late answer to an earlier request is dropped. */
    void clear() {
        asked++;
        path = null;
        summary.setText("Click the end point on the map.");
        note.setText(" ");
        approve.setEnabled(false);
        cancel.setEnabled(false);
        fetch.setVisible(false);
        if (map != null) map.repaint();
    }

    private void fetchRoads() {
        if (from == null || to == null) return;
        int n = ++asked;
        double[] f = from, t = to;
        summary.setText(FETCHING);
        fetch.setEnabled(false);
        approve.setEnabled(false);
        work.execute(() -> {
            OsmRoads.Report r = fetcher.apply(f, t);
            RoadPath p = r.ok() ? planner.apply(f, t) : null;
            SwingUtilities.invokeLater(() -> {
                if (n != asked) return;
                if (p != null) {
                    show(p);
                } else {
                    summary.setText("No path");
                    note.setText(r.message());
                    fetch.setVisible(true);
                    fetch.setEnabled(true);
                }
            });
        });
    }

    // ---- on the map

    /** Drawn on this map, in front of the overlay it has now (which is still drawn). */
    void attach(MapView m) {
        if (map == m) return;
        detach();
        map = m;
        before = m.overlay();
        m.setOverlay(this);
    }

    /** Off the map again; the overlay it had before is put back (unless another took the place meanwhile). */
    void detach() {
        if (map == null) return;
        if (map.overlay() == this) map.setOverlay(before);
        map = null;
        before = null;
    }

    @Override
    public void under(Graphics2D g, MapProjection proj) {
        MapView.Overlay b = before;
        if (b != null) b.under(g, proj);
    }

    @Override
    public void over(Graphics2D g, MapProjection proj) {
        MapView.Overlay b = before;
        if (b != null) b.over(g, proj);
        RoverRoadsLayer.paint(g, path, proj);
    }
}
