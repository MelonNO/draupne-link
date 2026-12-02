package de.droiddrone.pc.gui;

import de.droiddrone.pc.rover.GamepadInput;
import de.droiddrone.pc.rover.PadMenu;
import de.droiddrone.pc.rover.PadState;
import de.droiddrone.pc.rover.RoverDriving;
import de.droiddrone.pc.rover.RoverUiPart;
import de.droiddrone.rover.RoverWire;

import javax.swing.SwingUtilities;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.util.List;

/**
 * The self-driving part joined to builder G's pad menu and rover OSD (round 3, RoverUiPart): the pad menu's HOME item
 * (armed only) and the self-driving OSD (RoverAutoOsd: what it does, refusals in plain words, the HOME approval).
 * The window's one {@link RoverAutoUi} does the work ({@link RoverAutoUi#current}).
 * <p>
 * In the pad menu: A on HOME shows the approval on the OSD; then A held 1 s goes, D-pad left / right picks the way home,
 * B (which closes the menu) cancels. The pad menu calls on the joystick thread; everything is handed to the window's.
 */
public final class RoverAutoUiPart implements RoverUiPart {
    static final String SECTION = "SELF-DRIVING";

    public RoverAutoUiPart() {
    }

    @Override
    public List<PadMenu.Item> menuItems(RoverDriving d) {
        return List.of(homeItem(d));
    }

    static PadMenu.Item homeItem(RoverDriving d) {
        return new PadMenu.Item() {
            @Override
            public String section() {
                return SECTION;
            }

            @Override
            public String label() {
                return "HOME";
            }

            @Override
            public String value() {
                RoverAutoUi ui = RoverAutoUi.current();
                if (ui == null) return "";
                RoverAutoPadHome h = ui.padHome();
                if (h.isOpen()) return h.wayWord();
                String why = h.itemWhyNot();
                return why == null ? "" : why.toUpperCase(java.util.Locale.ROOT);
            }

            @Override
            public boolean enabled() {
                RoverAutoUi ui = RoverAutoUi.current();
                return ui != null && ui.padHome().itemEnabled();
            }

            @Override
            public boolean left() {
                return turn(-1);
            }

            @Override
            public boolean right() {
                return turn(1);
            }

            private boolean turn(int dir) {
                RoverAutoUi ui = RoverAutoUi.current();
                if (ui == null || !ui.padHome().isOpen()) return false;
                SwingUtilities.invokeLater(() -> ui.padHome().change(dir));
                return true;
            }

            @Override
            public void act() {
                RoverAutoUi ui = RoverAutoUi.current();
                if (ui == null) return;
                SwingUtilities.invokeLater(() -> {
                    RoverAutoPadHome h = ui.padHome();
                    h.bind(() -> d.menu().isOpen(), () -> aDown(d)); // B closes the menu: the approval with it
                    if (!h.isOpen()) h.openApproval(); // the first A: the approval, nothing sent
                    else h.a(true); // A again: held from now; let go early (aDown false) - nothing
                });
            }
        };
    }

    @Override
    public void paintOsd(Graphics2D g, Rectangle picture, RoverDriving d, RoverWire.State s) {
        RoverAutoUi ui = RoverAutoUi.current();
        if (ui == null || picture == null || picture.width <= 0) return;
        Graphics2D r = (Graphics2D) g.create();
        try {
            r.translate(picture.x, picture.y);
            r.clipRect(0, 0, picture.width, picture.height);
            RoverAutoOsd.paint(r, picture.width, picture.height, ui.osdLines(), null); // the approval: G's movable element (APPROVAL)
        } finally {
            r.dispose();
        }
    }

    /**
     * The pad's A held now. RoverDriving does not offer its pad's state yet (asked of builder G: a public padState());
     * until then it is read from its pad by reflection. Anything not readable: false - the hold never completes, so HOME
     * cannot start from the pad (never the other way round).
     */
    static boolean aDown(RoverDriving d) {
        PadState s = padState(d);
        return s != null && s.button(PadState.A);
    }

    static PadState padState(RoverDriving d) {
        if (d == null) return null;
        try {
            return (PadState) RoverDriving.class.getMethod("padState").invoke(d); // G's accessor, once it is there
        } catch (ReflectiveOperationException | RuntimeException e) {
            // not there yet
        }
        try {
            java.lang.reflect.Field f = RoverDriving.class.getDeclaredField("pad");
            f.setAccessible(true);
            Object pad = f.get(d);
            return pad instanceof GamepadInput g ? g.lastState() : null;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }
}
