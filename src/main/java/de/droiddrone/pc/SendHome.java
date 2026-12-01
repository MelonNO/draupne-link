package de.droiddrone.pc;

import java.util.function.Consumer;

/**
 * Q-3 (2026-11-25, the pilot): LOST DRONE or OUT OF ACTION on an ArduPilot drone that still answers sends it home (RTL)
 * first. Before, ending the link sent the phone a clean Disconnect, the phone took it for the pilot leaving on purpose
 * (UnattendedHold) and hovered it where it was, and this PC let go of its "may be flying" hold. Now RTL goes out - again
 * once a second - and the link ends once a status read after it shows RTL (the phone's hold leaves a drone going home
 * alone), or after {@link #WAIT_MS} all the same. The window's thread is never held: a Swing timer looks.
 */
public final class SendHome {
    /** RTL not shown this long after it went out: the link ends all the same. */
    public static final long WAIT_MS = 3000;
    static final long RESEND_MS = 1000;

    private SendHome() {
    }

    /** This PC's pilot link to an ArduPilot drone that answers, its fresh status armed: it can be sent home. */
    public static boolean answersArmed(ControlLink l, long now) {
        if (l == null) return false;
        // rover work (2026-12-01): no RTL to a ground vehicle yet (not rover-correct): it isn't sent home, its link just
        // ends - its Pi stops it (HOLD) when the PC goes silent
        if (l.vehicleForCommands().ground()) return false;
        FcTelemetry t = l.getTelemetry();
        FcTelemetry.Status st = t.getStatus();
        de.droiddrone.common.FcInfo fc = l.getFcInfo();
        boolean ardu = t.fromArduPilot() || st != null && st.isArduPilot()
                || fc != null && fc.getFcVariant() == de.droiddrone.common.FcInfo.FC_VARIANT_ARDUPILOT;
        return answersArmed(l.isSpectator() || l.isWatchOnly(), l.getState(), ardu, st == null ? -1 : now - st.receivedAt(),
                st != null && st.armed());
    }

    /** Pure: a pilot's link, READY, to an ArduPilot drone whose status is fresh and says armed. */
    static boolean answersArmed(boolean watching, ControlLink.State state, boolean arduPilot, long statusAgeMs, boolean armed) {
        return !watching && state == ControlLink.State.READY && arduPilot && statusAgeMs >= 0
                && statusAgeMs < RcSession.FC_ARMED_FRESH_MS && armed;
    }

    /** A status read after sentAt shows RTL. */
    static boolean shows(ControlLink l, long sentAt) {
        FcTelemetry t = l.getTelemetry();
        FcTelemetry.Status st = t.getStatus();
        return st != null && st.receivedAt() > sentAt && t.getArduMode() == ArduModes.RTL;
    }

    /**
     * RTL now, again once a second; then - on the Swing thread, once - when it shows, or after {@link #WAIT_MS}:
     * then.accept(true). 2026-11-25 (test day, AG-TIDY): the link no longer the window's meanwhile (ended, or another one
     * made): then.accept(false) at once - no more RTL to it, and the caller completes without ending a link. Before, the
     * end came after the wait all the same and the window's own check (connection == c) dropped it: LOST DRONE or OUT OF
     * ACTION never completed, and nothing was said.
     * @param linked l is still the window's link
     * @param log    the window's log
     */
    public static void start(ControlLink l, java.util.function.BooleanSupplier linked, Consumer<String> log, Consumer<Boolean> then) {
        long sentAt = MonoClock.ms();
        l.sendFcCommand(de.droiddrone.common.FcCommand.mode(ArduModes.RTL));
        long[] lastSent = {sentAt};
        javax.swing.Timer t = new javax.swing.Timer(100, null);
        t.addActionListener(e -> {
            long now = MonoClock.ms();
            boolean shown = shows(l, sentAt);
            if (!linked.getAsBoolean()) {
                t.stop();
                if (!shown) log.accept("The link changed before RTL showed.");
                then.accept(false);
                return;
            }
            if (shown || now - sentAt >= WAIT_MS) {
                t.stop();
                if (!shown) log.accept("RTL not shown in " + WAIT_MS / 1000 + " s: the link ends all the same.");
                then.accept(true);
                return;
            }
            if (now - lastSent[0] >= RESEND_MS) {
                lastSent[0] = now;
                l.sendFcCommand(de.droiddrone.common.FcCommand.mode(ArduModes.RTL));
            }
        });
        t.start();
    }
}
