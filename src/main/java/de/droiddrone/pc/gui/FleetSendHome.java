package de.droiddrone.pc.gui;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 2026-12-01 (Q-80, the pilot: "Ask first, then send it home (RTL) and mark it, as for the drone you fly"): OUT OF ACTION
 * on a drone in the air that isn't flown here - a reserve, a follower, an AUTOLAUNCH holder. Before, it was marked at once
 * and its DEEP SLEEP queued, taken only once it landed, while it flew on. Now, as Q-3's SendHome does over the pilot link,
 * RTL goes out over the fleet link (FleetOps.sendHome) - again once a second - and the mark comes once its report shows
 * RTL, or after {@link de.droiddrone.pc.SendHome#WAIT_MS} all the same. A Swing timer looks; the window's thread never waits.
 */
final class FleetSendHome {
    /** Q-80: the question before it (yes: sent home, then marked; no: nothing). */
    static String question(String drone) {
        return drone + " is in the air.\nMark it OUT OF ACTION? It is sent home (RTL) first.";
    }

    /** What the timer does at a look. */
    enum Step { WAIT, AGAIN, SHOWN, TIMED_OUT }

    /**
     * Pure: RTL shown in a report since it went - done; not in WAIT_MS - done all the same; else RTL again once a second.
     * @param shown       a report since it went says RTL
     * @param sinceSentMs since the first RTL
     * @param sinceLastMs since the last RTL
     */
    static Step step(boolean shown, long sinceSentMs, long sinceLastMs) {
        if (shown) return Step.SHOWN;
        if (sinceSentMs >= de.droiddrone.pc.SendHome.WAIT_MS) return Step.TIMED_OUT;
        return sinceLastMs >= RESEND_MS ? Step.AGAIN : Step.WAIT;
    }

    static final long RESEND_MS = 1000;

    private FleetSendHome() {
    }

    /**
     * RTL now (rtl), again once a second; then - on the Swing thread, once - when it shows, or after WAIT_MS: then.run().
     * @param shows a report since the first RTL says RTL
     */
    static void start(Runnable rtl, BooleanSupplier shows, Consumer<String> log, String drone, Runnable then) {
        long sentAt = de.droiddrone.pc.MonoClock.ms();
        rtl.run();
        long[] lastSent = {sentAt};
        javax.swing.Timer t = new javax.swing.Timer(100, null);
        t.addActionListener(e -> {
            long now = de.droiddrone.pc.MonoClock.ms();
            Step s = step(shows.getAsBoolean(), now - sentAt, now - lastSent[0]);
            if (s == Step.AGAIN) {
                lastSent[0] = now;
                rtl.run();
            } else if (s != Step.WAIT) {
                t.stop();
                if (s == Step.TIMED_OUT) log.accept("OUT OF ACTION: " + drone + " - RTL not shown in "
                        + de.droiddrone.pc.SendHome.WAIT_MS / 1000 + " s, marked all the same.");
                then.run();
            }
        });
        t.start();
    }
}
