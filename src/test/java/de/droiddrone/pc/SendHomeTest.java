package de.droiddrone.pc;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static de.droiddrone.testing.Waits.waitFor;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Q-3 (2026-11-25, the pilot): LOST DRONE or OUT OF ACTION on an ArduPilot drone that still answers sends it home first
 * - RTL, again while it doesn't show, and the link's end only once it shows (or after SendHome.WAIT_MS). Before, the
 * link ended at once: the phone took the clean Disconnect for the pilot leaving on purpose and hovered the drone. On
 * loopback against the made-up phone and ArduPilot of ArduPilotSticksEndToEndTest.
 */
class SendHomeTest {
    private final List<String> log = new CopyOnWriteArrayList<>();
    private ArduPilotSticksEndToEndTest.Ardu ardu;
    private ControlLink link;

    @AfterEach
    void tearDown() {
        if (link != null) link.close();
        if (ardu != null) ardu.close();
    }

    private void connect(boolean armed) throws Exception {
        ardu = new ArduPilotSticksEndToEndTest.Ardu(armed, ArduModes.POSHOLD);
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), ardu.port(), 0);
        link.start();
        waitFor(() -> link.getState() == ControlLink.State.READY && link.getTelemetry().getStatus() != null
                && link.getTelemetry().getStatus().isArduPilot(), 10_000, "the link READY, ArduPilot heard");
    }

    /** SendHome on the Swing thread, as the window does; the mode ArduPilot has when the link may end. */
    private int sendHome(AtomicInteger thenRuns) throws Exception {
        int[] modeAtEnd = {-1};
        javax.swing.SwingUtilities.invokeAndWait(() -> SendHome.start(link, () -> true, log::add, linked -> {
            modeAtEnd[0] = ardu.mode;
            thenRuns.incrementAndGet();
        }));
        waitFor(() -> thenRuns.get() > 0, SendHome.WAIT_MS + 3000, "the link's end let go");
        return modeAtEnd[0];
    }

    @Test
    void anArmedArduPilotDroneIsSentHomeBeforeTheLinkEnds() throws Exception {
        connect(true);
        waitFor(() -> SendHome.answersArmed(link, MonoClock.ms()), 4000, "armed, fresh");
        ardu.dropModeCommands.set(2); // the first RTL (sent twice) lost on the way: sent again
        AtomicInteger runs = new AtomicInteger();
        assertEquals(ArduModes.RTL, sendHome(runs), "RTL taken before the link ends");
        assertEquals(ArduModes.RTL, link.getTelemetry().getArduMode(), "and shown at the PC");
        assertTrue(ardu.modeCommands.get() >= 3, "sent again: " + ardu.modeCommands.get());
        Thread.sleep(300);
        assertEquals(1, runs.get(), "once");
        assertTrue(log.isEmpty(), log.toString());
    }

    @Test
    void rtlNeverShownLetsTheLinkEndAfterItsWait() throws Exception {
        connect(true);
        waitFor(() -> SendHome.answersArmed(link, MonoClock.ms()), 4000, "armed, fresh");
        ardu.refuseModes = true;
        long t0 = System.currentTimeMillis();
        AtomicInteger runs = new AtomicInteger();
        assertEquals(ArduModes.POSHOLD, sendHome(runs));
        assertTrue(System.currentTimeMillis() - t0 >= SendHome.WAIT_MS - 100, "after its wait");
        assertEquals(List.of("RTL not shown in 3 s: the link ends all the same."), log);
    }

    /**
     * 2026-11-25 (test day, AG-TIDY): the window's link changes while the drone goes home (the pilot ended it, or linked
     * another drone). The end comes at once, told the link is not the window's any more - the caller then completes LOST
     * DRONE or OUT OF ACTION without ending a link - and the log says RTL wasn't seen. Before, the end came after the wait
     * as if nothing had changed, and the window's own check (connection == c) dropped it: never marked, nothing said.
     */
    @Test
    void aLinkThatChangesDuringTheWaitEndsItAtOnceAndSaysSo() throws Exception {
        connect(true);
        waitFor(() -> SendHome.answersArmed(link, MonoClock.ms()), 4000, "armed, fresh");
        ardu.refuseModes = true; // RTL never shows
        java.util.concurrent.atomic.AtomicBoolean ours = new java.util.concurrent.atomic.AtomicBoolean(true);
        List<Boolean> ends = new CopyOnWriteArrayList<>();
        javax.swing.SwingUtilities.invokeAndWait(() -> SendHome.start(link, ours::get, log::add, ends::add));
        Thread.sleep(500);
        long changed = System.currentTimeMillis();
        ours.set(false); // the window's link is another one now
        waitFor(() -> !ends.isEmpty(), SendHome.WAIT_MS + 3000, "the end");
        assertTrue(System.currentTimeMillis() - changed < 1000, "at once, not after its wait");
        assertEquals(List.of(false), ends, "told the link changed");
        int sent = ardu.modeCommands.get();
        Thread.sleep(SendHome.WAIT_MS);
        assertEquals(List.of(false), ends, "once");
        assertEquals(sent, ardu.modeCommands.get(), "no more RTL to a link that is not the window's");
        assertEquals(List.of("The link changed before RTL showed."), log);
    }

    @Test
    void aDisarmedDroneIsNotSentHome() throws Exception {
        connect(false);
        Thread.sleep(2500);
        assertFalse(SendHome.answersArmed(link, MonoClock.ms()));
    }

    @Test
    void onlyAPilotsReadyLinkToAnArmedArduPilotDroneWithAFreshStatus() {
        assertTrue(SendHome.answersArmed(false, ControlLink.State.READY, true, 500, true));
        assertFalse(SendHome.answersArmed(true, ControlLink.State.READY, true, 500, true), "watching");
        assertFalse(SendHome.answersArmed(false, ControlLink.State.CONNECTING, true, 500, true), "it doesn't answer");
        assertFalse(SendHome.answersArmed(false, ControlLink.State.READY, false, 500, true), "Betaflight");
        assertFalse(SendHome.answersArmed(false, ControlLink.State.READY, true, 2500, true), "a stale status");
        assertFalse(SendHome.answersArmed(false, ControlLink.State.READY, true, -1, true), "no status");
        assertFalse(SendHome.answersArmed(false, ControlLink.State.READY, true, 500, false), "disarmed");
        assertNull(SendHome.class.getEnclosingClass());
    }

    @Test
    void theQuestionSaysItIsSentHome() {
        assertEquals("The drone is ARMED.\nMark MobileZulu OUT OF ACTION: it is sent home (RTL), then the link ends.",
                ArmedCheck.ARMED.questionSentHome("Mark MobileZulu OUT OF ACTION"));
        assertNull(ArmedCheck.CLEAR.questionSentHome("Mark MobileZulu OUT OF ACTION"));
    }
}
