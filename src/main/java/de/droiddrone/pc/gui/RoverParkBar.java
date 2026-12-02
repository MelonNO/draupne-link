package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.park.RoverParkText;
import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import java.awt.FlowLayout;
import java.util.function.BiConsumer;

/**
 * The parked rover's row: how the overwatch watches - HOLD (the camera stays) or SWEEP (between the saved views) -
 * SAVE VIEW (where the camera looks now), CLEAR VIEWS, and the park state in a few words ({@link RoverParkText}). The
 * OVERWATCH itself is the PC's usual OVERWATCH (POWER_MODE 3, the card and the clips); this row only sets how the rover
 * does it. Buttons go as ROVER_SET items through the caller's sender (RoverSets.request). Swing thread only.
 * <p>Joining it (one line where the rover panel is built): {@code add(new RoverParkBar((item, value) -> sets.request(item,
 * value, MonoClock.ms())))} and on each new state {@code parkBar.show(link.getRoverState())}.
 */
public final class RoverParkBar extends JPanel {
    final JButton hold = Theme.secondaryButton("HOLD"), sweep = Theme.secondaryButton("SWEEP"),
            save = Theme.secondaryButton("SAVE VIEW"), clear = Theme.secondaryButton("CLEAR VIEWS");
    final JLabel state = new JLabel("");
    private final BiConsumer<Integer, Integer> set;
    private RoverWire.State last;

    /** @param set (ROVER_SET item, value) to the rover */
    public RoverParkBar(BiConsumer<Integer, Integer> set) {
        super(new FlowLayout(FlowLayout.LEFT, 6, 2));
        this.set = set;
        setOpaque(false);
        JLabel title = new JLabel("PARKED");
        title.setForeground(Theme.MUTED);
        add(title);
        for (JButton b : new JButton[]{hold, sweep, save, clear}) {
            b.setFocusable(false);
            b.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Theme.LINE, 1), BorderFactory.createEmptyBorder(3, 7, 3, 7)));
            add(b);
        }
        state.setForeground(Theme.TEXT);
        add(state);
        hold.setToolTipText("Overwatch keeps the camera where it is");
        sweep.setToolTipText("Overwatch turns the camera between the saved views");
        save.setToolTipText("Save where the camera looks now as a view");
        clear.setToolTipText("Forget the saved views");
        hold.addActionListener(e -> set.accept(RoverParkWire.SET_OVERWATCH, RoverParkWire.OVERWATCH_HOLD));
        sweep.addActionListener(e -> set.accept(RoverParkWire.SET_OVERWATCH, RoverParkWire.OVERWATCH_SWEEP));
        save.addActionListener(e -> set.accept(RoverParkWire.SET_SAVE_VIEW, RoverParkText.nextViewSlot(last)));
        clear.addActionListener(e -> set.accept(RoverParkWire.SET_CLEAR_VIEWS, 1));
        show(null);
    }

    /** The rover's state now (null: none yet). */
    public void show(RoverWire.State s) {
        last = s;
        boolean any = s != null && s.extra(RoverParkWire.EXTRA_PARK) != null;
        boolean armed = s != null && s.has(RoverWire.FLAG_ARMED);
        hold.setEnabled(any && !armed);
        sweep.setEnabled(any && !armed && RoverParkText.sweepPossible(s));
        save.setEnabled(any && s.has(RoverWire.FLAG_GIMBAL));
        clear.setEnabled(any);
        String t = RoverParkText.line(s);
        if (!t.equals(state.getText())) state.setText(t);
    }
}
