package de.droiddrone.pc.gui;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.Window;

/**
 * SETUP > Set up a new vehicle (rover round 4, the pilot: one entry, the first slide a choice between rover and drone;
 * for a drone then ArduPilot or Betaflight). Each choice opens the existing guide for it, unchanged: the rover's guide,
 * the ArduPilot drone setup, or the Betaflight drone setup. This window only asks; it closes when a guide opens.
 * Window thread only.
 */
final class VehicleSetupChooser extends JDialog {
    static final String FIRST = "vehicle", DRONE = "drone";

    private final CardLayout pages = new CardLayout();
    private final JPanel cards = new JPanel(pages);
    private final Runnable rover, ardupilot, betaflight;
    private String page = FIRST;

    /** Opens it. @param rover the rover's guide; @param ardupilot the ArduPilot drone's; @param betaflight the Betaflight drone's */
    static VehicleSetupChooser open(Window owner, Runnable rover, Runnable ardupilot, Runnable betaflight) {
        VehicleSetupChooser c = new VehicleSetupChooser(owner, rover, ardupilot, betaflight);
        c.setVisible(true);
        return c;
    }

    VehicleSetupChooser(Window owner, Runnable rover, Runnable ardupilot, Runnable betaflight) {
        super(owner, "Set up a new vehicle", ModalityType.MODELESS);
        this.rover = rover;
        this.ardupilot = ardupilot;
        this.betaflight = betaflight;
        cards.setOpaque(false);
        cards.add(page("What will you set up?", null,
                choice("ROVER", "Router, Pi, Pixhawk, camera, controls", () -> go(this.rover)),
                choice("DRONE", "Its flight controller and its device", () -> show(DRONE))), FIRST);
        cards.add(page("Which flight controller does the drone have?", () -> show(FIRST),
                choice("ARDUPILOT", "An ArduPilot board on USB", () -> go(this.ardupilot)),
                choice("BETAFLIGHT", "A Betaflight board and its device", () -> go(this.betaflight))), DRONE);
        JPanel root = new JPanel(new BorderLayout());
        root.setBackground(Theme.PANEL);
        root.setBorder(BorderFactory.createEmptyBorder(16, 18, 14, 18));
        root.add(cards, BorderLayout.CENTER);
        setContentPane(root);
        pack();
        setLocationRelativeTo(owner);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
    }

    private JPanel page(String question, Runnable back, JComponent a, JComponent b) {
        JPanel p = new JPanel(new BorderLayout(0, 14));
        p.setOpaque(false);
        p.add(Theme.label(question, Theme.headingFont(15f), Theme.TEXT), BorderLayout.NORTH);
        JPanel two = new JPanel(new GridLayout(1, 2, 12, 0));
        two.setOpaque(false);
        two.add(a);
        two.add(b);
        p.add(two, BorderLayout.CENTER);
        JPanel south = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        south.setOpaque(false);
        if (back != null) {
            JButton bk = Theme.secondaryButton("BACK");
            bk.addActionListener(e -> back.run());
            south.add(bk);
        }
        JButton cancel = Theme.secondaryButton("CANCEL");
        cancel.addActionListener(e -> dispose());
        south.add(cancel);
        p.add(south, BorderLayout.SOUTH);
        return p;
    }

    private static JComponent choice(String word, String line, Runnable act) {
        JPanel c = new JPanel(new BorderLayout(0, 6));
        c.setOpaque(false);
        JButton b = Theme.primaryButton(word);
        b.setName(word);
        b.addActionListener(e -> act.run());
        c.add(b, BorderLayout.NORTH);
        c.add(Theme.label("<html><div style='width:180px'>" + line + "</div></html>", Theme.font(Font.PLAIN, 12f), Theme.MUTED),
                BorderLayout.CENTER);
        return c;
    }

    private void show(String p) {
        page = p;
        pages.show(cards, p);
    }

    private void go(Runnable guide) {
        dispose();
        guide.run();
    }

    // ------------------------------------------------------------------ tests

    /** The page shown: {@link #FIRST} or {@link #DRONE}. */
    String page() {
        return page;
    }

    /** A choice or button pressed by its word (ROVER, DRONE, ARDUPILOT, BETAFLIGHT, BACK, CANCEL) on the page shown. */
    boolean press(String word) {
        for (java.awt.Component card : cards.getComponents()) {
            if (!card.isVisible()) continue;
            for (JButton b : buttons((java.awt.Container) card)) {
                if (b.getText().equals(word)) {
                    b.doClick();
                    return true;
                }
            }
        }
        return false;
    }

    private static java.util.List<JButton> buttons(java.awt.Container c) {
        java.util.List<JButton> out = new java.util.ArrayList<>();
        for (java.awt.Component k : c.getComponents()) {
            if (k instanceof JButton b) out.add(b);
            if (k instanceof java.awt.Container kc) out.addAll(buttons(kc));
        }
        return out;
    }
}
