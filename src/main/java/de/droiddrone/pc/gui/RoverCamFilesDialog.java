package de.droiddrone.pc.gui;

import de.droiddrone.pc.AppPaths;
import de.droiddrone.pc.rover.cam.RoverCamFiles;
import de.droiddrone.rover.RoverCamWire;

import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.ListSelectionModel;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Window;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Supplier;

/**
 * Rover: the camera card's files (round 2). PHOTOS / VIDEOS, a page of 20 names (MORE: the next), DOWNLOAD into this
 * PC's downloads folder (rover-camera). The list and the file come through the rover's Pi from the camera's web server;
 * a file goes over the same link as the picture. Window thread only.
 */
final class RoverCamFilesDialog extends JDialog {
    private final Supplier<RoverCamFiles> files;
    private final DefaultListModel<String> model = new DefaultListModel<>();
    private final JList<String> list = new JList<>(model);
    private final JLabel count = Theme.label(" ", Theme.font(Font.PLAIN, 12f), Theme.MUTED);
    private final JLabel status = Theme.label(" ", Theme.font(Font.PLAIN, 12f), Theme.MUTED);
    private final JButton download = Theme.secondaryButton("DOWNLOAD");
    private int media = RoverCamWire.MEDIA_PHOTO;
    private List<String> shownNames = List.of();
    private final Timer timer;

    /** The VIDEO menu's line for it (round 3: the camera row went). */
    static final String MENU_TITLE = "Rover camera files", MENU_LINE = "Photos and videos on the rover camera's card";

    /** Opens it for this connection's rover (the VIDEO menu). */
    static RoverCamFilesDialog open(Window owner, Supplier<de.droiddrone.pc.rover.RoverDriving> driving) {
        RoverCamFilesDialog d = new RoverCamFilesDialog(owner, () -> RoverCamFiles.of(driving == null ? null : driving.get()));
        d.setVisible(true);
        return d;
    }

    RoverCamFilesDialog(Window owner, Supplier<RoverCamFiles> files) {
        super(owner, "Rover camera files", ModalityType.MODELESS);
        this.files = files;
        JPanel root = new JPanel(new BorderLayout(6, 6));
        root.setBackground(Theme.PANEL);
        root.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        top.setOpaque(false);
        JButton photos = Theme.secondaryButton("PHOTOS"), videos = Theme.secondaryButton("VIDEOS"),
                more = Theme.secondaryButton("MORE");
        photos.addActionListener(e -> ask(RoverCamWire.MEDIA_PHOTO, 0));
        videos.addActionListener(e -> ask(RoverCamWire.MEDIA_VIDEO, 0));
        more.addActionListener(e -> {
            RoverCamFiles f = files.get();
            if (f != null) ask(media, f.listStart() + RoverCamWire.LIST_MAX);
        });
        top.add(photos);
        top.add(videos);
        top.add(more);
        top.add(count);
        root.add(top, BorderLayout.NORTH);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setBackground(Theme.BG);
        list.setForeground(Theme.TEXT);
        JScrollPane scroll = new JScrollPane(list);
        scroll.setPreferredSize(new Dimension(380, 300));
        root.add(scroll, BorderLayout.CENTER);
        JPanel bottom = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        bottom.setOpaque(false);
        download.addActionListener(e -> download());
        bottom.add(download);
        bottom.add(status);
        root.add(bottom, BorderLayout.SOUTH);
        setContentPane(root);
        pack();
        setLocationRelativeTo(owner);
        timer = new Timer(200, e -> refresh());
        timer.start();
        ask(RoverCamWire.MEDIA_PHOTO, 0);
    }

    private void ask(int kind, int start) {
        media = kind;
        RoverCamFiles f = files.get();
        if (f != null) f.askList(kind, Math.max(0, start));
        refresh();
    }

    private void download() {
        RoverCamFiles f = files.get();
        int i = list.getSelectedIndex();
        if (f == null || i < 0 || i >= shownNames.size()) {
            status.setText("Pick a file first");
            return;
        }
        String name = shownNames.get(i);
        try {
            Path folder = AppPaths.downloadsDir().resolve("rover-camera");
            f.download(media, f.listStart() + i, name, RoverCamFiles.targetFor(folder, name));
        } catch (java.io.IOException e) {
            status.setText("No downloads folder: " + e.getMessage());
        }
        refresh();
    }

    private void refresh() {
        RoverCamFiles f = files.get();
        if (f == null) {
            status.setText("No rover");
            download.setEnabled(false);
            return;
        }
        f.service();
        List<String> names = f.names();
        if (!names.equals(shownNames)) {
            shownNames = names;
            model.clear();
            names.forEach(model::addElement);
        }
        String kind = media == RoverCamWire.MEDIA_PHOTO ? "photos" : "videos";
        int total = f.listTotal();
        String listWords = f.listWords();
        count.setText(listWords != null ? listWords : (total == RoverCamWire.TOTAL_UNKNOWN ? names.size() + " " + kind
                : (f.listStart() + 1) + "-" + (f.listStart() + names.size()) + " of " + total + " " + kind));
        String d = f.downloadWords();
        status.setText(d == null ? "Saved into the downloads folder, rover-camera" : d);
        download.setEnabled(!f.downloading());
    }

    @Override
    public void dispose() {
        timer.stop();
        super.dispose();
    }
}
