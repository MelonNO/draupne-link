package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.auto.Drives;
import de.droiddrone.pc.rover.auto.RoverRoute;

import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Window;
import java.util.List;
import java.util.function.Supplier;

/**
 * Earlier drives (rover round 2): the rovers' saved drives (this rover's first, then the others'; never a drone's), and
 * for the one picked DRIVE IT AGAIN (the same way, forwards) or BACKWARDS (from its end to its start, in reverse gear).
 * Either puts the drive, thinned, into the rover's route box - the approval and START are there. Window thread only;
 * the files are read off it.
 */
final class RoverAutoDrives extends JDialog {
    private final DefaultListModel<Drives.Drive> model = new DefaultListModel<>();
    private final JList<Drives.Drive> list = new JList<>(model);
    private final JLabel note = Theme.label("Reading drives...", Theme.font(Font.PLAIN, 12f), Theme.MUTED);
    private final JButton again = Theme.primaryButton("DRIVE IT AGAIN");
    private final JButton backwards = Theme.secondaryButton("BACKWARDS");
    private final RoverAutoRoutes routes;

    /** @param drives reads the drives (off Swing's thread) */
    RoverAutoDrives(Window owner, Supplier<List<Drives.Drive>> drives, RoverAutoRoutes routes) {
        super(owner, "Earlier drives", ModalityType.MODELESS);
        this.routes = routes;
        JPanel root = new JPanel(new BorderLayout(0, 8));
        root.setBackground(Theme.PANEL);
        root.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setBackground(Theme.PANEL_2);
        list.setForeground(Theme.TEXT);
        list.setFont(Theme.font(Font.PLAIN, 13f));
        list.setCellRenderer((l, d, i, sel, focus) -> {
            JLabel c = Theme.label(d.title(), Theme.font(Font.PLAIN, 13f), sel ? Theme.BG : Theme.TEXT);
            c.setOpaque(true);
            c.setBackground(sel ? Theme.ACCENT : Theme.PANEL_2);
            c.setBorder(BorderFactory.createEmptyBorder(3, 6, 3, 6));
            return c;
        });
        JScrollPane scroll = new JScrollPane(list);
        scroll.setPreferredSize(new Dimension(380, 220));
        root.add(note, BorderLayout.NORTH);
        root.add(scroll, BorderLayout.CENTER);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        buttons.setOpaque(false);
        JButton close = Theme.secondaryButton("CLOSE");
        buttons.add(again);
        buttons.add(backwards);
        buttons.add(close);
        root.add(buttons, BorderLayout.SOUTH);
        setContentPane(root);
        again.setToolTipText("The drive's way again, forwards: into the route box (START there)");
        backwards.setToolTipText("From the drive's end back to its start in reverse gear: into the route box (START there)");
        again.addActionListener(e -> use(false));
        backwards.addActionListener(e -> use(true));
        close.addActionListener(e -> dispose());
        list.addListSelectionListener(e -> buttons());
        buttons();
        pack();
        setLocationRelativeTo(owner);
        Thread t = new Thread(() -> {
            List<Drives.Drive> found = drives.get();
            SwingUtilities.invokeLater(() -> shown(found));
        }, "roverDrives");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    private void shown(List<Drives.Drive> found) {
        model.clear();
        for (Drives.Drive d : found) model.addElement(d);
        note.setText(found.isEmpty() ? "No rover drives saved yet (a drive is saved once the rover was armed)." : "Pick a drive:");
        if (!found.isEmpty()) list.setSelectedIndex(0);
        buttons();
    }

    private void buttons() {
        boolean picked = list.getSelectedValue() != null;
        again.setEnabled(picked);
        backwards.setEnabled(picked);
    }

    private void use(boolean back) {
        Drives.Drive d = list.getSelectedValue();
        if (d == null) return;
        note.setText("Reading the drive...");
        Thread t = new Thread(() -> {
            RoverRoute r;
            String why = null;
            try {
                r = Drives.route(d, Double.NaN, back);
                if (r.size() == 0) why = "That drive has no armed points with a position.";
            } catch (Exception e) {
                r = null;
                why = "Can't read that drive: " + (e.getMessage() == null ? e : e.getMessage());
            }
            RoverRoute route = r;
            String problem = why;
            SwingUtilities.invokeLater(() -> {
                if (problem != null) {
                    note.setText(problem);
                    return;
                }
                note.setText(route.size() + " points from " + d.rover() + "'s drive: see the route box.");
                routes.showDrive(route);
            });
        }, "roverDriveRead");
        t.setDaemon(true);
        t.start();
    }

    /** Tests: the drives listed. */
    int listed() {
        return model.size();
    }

    void pick(int i) {
        list.setSelectedIndex(i);
    }

    void clickAgain() {
        again.doClick();
    }

    void clickBackwards() {
        backwards.doClick();
    }

    String noteText() {
        return note.getText();
    }
}
