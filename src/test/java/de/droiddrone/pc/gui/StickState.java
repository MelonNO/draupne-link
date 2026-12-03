package de.droiddrone.pc.gui;

import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.FcTelemetry;
import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.RcSession;

import javax.swing.SwingUtilities;
import java.awt.Window;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Round 10: the bench's look at the sticks and the flight controller, now that the controller card (whose lines the
 * scenarios read: "RC OUTPUT: LIVE", "FC: ARMED", "FC: NO DATA" ...) is gone. The same facts the card's lines were made
 * of, read from the main window on its own thread. What the pilot sees of them is on the OSD (painted, not readable as
 * text) and in the LINK card's controller line ({@link #linkLine}).
 */
public final class StickState {
    private StickState() {
    }

    private static <T> T edt(Supplier<T> s) {
        if (SwingUtilities.isEventDispatchThread()) return s.get();
        AtomicReference<T> out = new AtomicReference<>();
        try {
            SwingUtilities.invokeAndWait(() -> out.set(s.get()));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return out.get();
    }

    private static Object field(Object of, String name) {
        try {
            java.lang.reflect.Field f = MainWindow.class.getDeclaredField(name);
            f.setAccessible(true);
            return f.get(of);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("No field MainWindow." + name + ": " + e);
        }
    }

    private static RcSession session(Window main) {
        return (RcSession) field(main, "session");
    }

    private static ControlLink link(Window main) {
        de.droiddrone.pc.Connection c = (de.droiddrone.pc.Connection) field(main, "connection");
        return c == null ? null : c.getLink();
    }

    /** The sticks go out (the card's RC OUTPUT: LIVE). */
    public static boolean live(Window main) {
        return edt(() -> {
            RcSession s = session(main);
            return s != null && s.isRcEnabled();
        });
    }

    /** Connected from here (the card said RC OUTPUT: NOT CONNECTED while not). */
    public static boolean connected(Window main) {
        return edt(() -> field(main, "connection") != null);
    }

    /** What the sticks wait for while connected and not live (the card's RC OUTPUT: OFF - ..., the OSD's RC OFF - ...); null: live or not connected. */
    public static String waiting(Window main) {
        return edt(() -> {
            RcSession s = session(main);
            return s == null || s.isRcEnabled() ? null : s.waitingFor() == null ? "THROTTLE DOWN" : s.waitingFor();
        });
    }

    /** The flight controller's fresh state as the card read it: "ARMED", "DISARMED", "NOT ON THE DEVICE", "NO DATA", or null (not connected). */
    public static String fc(Window main) {
        return edt(() -> {
            ControlLink l = link(main);
            if (l == null) return null;
            if (l.isFcLost()) return "NOT ON THE DEVICE";
            FcTelemetry.Status st = l.getTelemetry().getStatus();
            if (st == null || MonoClock.ms() - st.receivedAt() > 3000 || !st.armedKnown()) return "NO DATA";
            return st.armed() ? "ARMED" : "DISARMED";
        });
    }

    /** What blocks the arming now (the OSD's names, space between), "" for nothing; null with no fresh state. */
    public static String blockers(Window main) {
        return edt(() -> {
            ControlLink l = link(main);
            FcTelemetry.Status st = l == null ? null : l.getTelemetry().getStatus();
            if (st == null || MonoClock.ms() - st.receivedAt() > 3000) return null;
            return String.join(" ", st.blockers().stream().map(FcTelemetry.Blocker::osdName).toList());
        });
    }

    /** The LINK card's controller line as shown now (NO CONTROLLER ..., NOT CALIBRATED ...); null while it is folded away. */
    public static String linkLine(Window main) {
        return edt(() -> {
            WrappingText t = (WrappingText) field(main, "controllerLine");
            try {
                java.lang.reflect.Method shown = MainWindow.class.getDeclaredMethod("shown", javax.swing.JComponent.class);
                shown.setAccessible(true);
                if (!(Boolean) shown.invoke(main, t)) return null;
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("No MainWindow.shown: " + e);
            }
            return de.droiddrone.bench.Ui.norm(t.getText()).trim();
        });
    }
}
