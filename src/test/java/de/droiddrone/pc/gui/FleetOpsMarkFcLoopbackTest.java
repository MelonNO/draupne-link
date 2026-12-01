package de.droiddrone.pc.gui;

import de.droiddrone.pc.MonoClock;
import de.droiddrone.pc.air.virt.VirtualFleetPhone;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-30 F-239 (the lab's lab-group-discard-no-group) on loopback UDP: right after this PC's Config the drone's phone
 * reopens its FC's port and refuses a mark until the FC's first heartbeat on it ("not an ArduPilot FC", sent as FC
 * UNHEALTHY). DISCARD LEAD on the ground marked the drone flown here in that gap; the refusal dropped the mark for good
 * and the scene waited 90 s for "phone took it". The phone is a stand-in that refuses its first marks that way; the
 * window's link to it (when its Config was taken, when its FC's data last came) is made up. Names and places made up.
 */
class FleetOpsMarkFcLoopbackTest {
    static final double LAT = 60.0, LON = 10.0, GROUND = 0;
    private final List<String> log = new CopyOnWriteArrayList<>();
    private VirtualFleetPhone phone;
    private FleetOps ops;
    /** The window's link to R1: when its phone took the Config (MonoClock ms; 0: not yet). */
    private volatile long readyAt;
    /** Its FC's data comes now, as it does 20 times a second; false: none on this link yet. */
    private volatile boolean fcFlowing;
    /** R1 is flown here: the window has a link to it. */
    private volatile boolean linked = true;

    @AfterEach
    void close() {
        if (ops != null) ops.close();
        if (phone != null) phone.close();
    }

    /** R1 landed, flown here; its phone answers marks and refuses the first fcUnreadMarks as its FC's port reopens. */
    private void start(int fcUnreadMarks) throws Exception {
        phone = new VirtualFleetPhone("R1", LAT, LON, GROUND, -150, 60, 0, "DD");
        phone.landed();
        phone.answersMarks = true;
        phone.fcUnreadMarks.set(fcUnreadMarks);
        ops = new FleetOps(new FleetOps.Host() {
            public String flownPhone() {
                return linked ? "R1" : null;
            }

            // no @Override: the code before F-239 (no such method) compiles this test too - and fails it
            public long[] fcLinkAges(String p) {
                if (!linked || !"R1".equalsIgnoreCase(p)) return null;
                long now = MonoClock.ms(), r = readyAt, f = fcFlowing ? now : 0;
                return new long[]{r == 0 ? Long.MAX_VALUE : now - r, f == 0 ? Long.MAX_VALUE : now - f};
            }

            public InetSocketAddress addressOf(String p) {
                return "R1".equalsIgnoreCase(p) ? phone.address() : null;
            }

            public String key() {
                return "DD";
            }

            public void log(String line) {
                log.add(line);
            }

            public void alert(String text) {
                log.add("! " + text);
            }

            public void flyNow(String p) {
            }

            public long checkInWaitMs(String p) {
                return 0; // awake
            }

            public boolean confirm(String question) {
                return true;
            }
        });
    }

    /** The window's once-a-second refresh, ten times a second here, until ok or ms are up. */
    private boolean ticking(BooleanSupplier ok, long ms) throws Exception {
        return de.droiddrone.testing.Waits.until(() -> {
            try {
                SwingUtilities.invokeAndWait(ops::tickReserves);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            return ok.getAsBoolean();
        }, ms, 100);
    }

    private boolean took() {
        return log.stream().anyMatch(l -> l.contains("SAFE TO AUTOLAUNCH: R1's phone took it."));
    }

    private boolean saidRefused() {
        return log.stream().anyMatch(l -> l.startsWith("! SAFE TO AUTOLAUNCH refused by R1"));
    }

    private boolean marked() throws Exception {
        boolean[] m = new boolean[1];
        SwingUtilities.invokeAndWait(() -> m[0] = ops.isMarked("R1"));
        return m[0];
    }

    /** DISCARD LEAD on the ground, as the lab's scene: the drone flown here marked SAFE TO AUTOLAUNCH. */
    private void discard() throws Exception {
        SwingUtilities.invokeAndWait(ops::discardWithoutGroup);
    }

    /**
     * The lab's night: the Config taken 1 s ago, the FC's data still fresh here (its port closed a moment ago), the
     * mark refused - sent again once FC data has come since, and taken.
     */
    @Test
    void aMarkRefusedWhileItsPhoneReopensItsFcGoesAgainAndIsTaken() throws Exception {
        start(1);
        readyAt = MonoClock.ms() - 1000;
        fcFlowing = true;
        discard();
        assertTrue(ticking(this::took, 8000), "its phone took it: " + log);
        assertTrue(marked(), "marked: " + log);
        assertFalse(saidRefused(), "no refusal said: " + log);
        assertEquals(2, phone.marksHeard.get(), "refused once, sent again once: " + log);
        assertTrue(log.stream().anyMatch(l -> l.contains("R1's phone hasn't read its FC yet - sending again.")), log.toString());
    }

    /** Right after the Config, no FC data on this PC's link yet: the mark waits for it, then goes and is taken. */
    @Test
    void noMarkGoesBeforeItsFcDataComesOnThisPcsLink() throws Exception {
        start(0);
        readyAt = MonoClock.ms() - 300;
        discard();
        assertFalse(ticking(() -> phone.marksHeard.get() > 0, 1500), "nothing sent while its FC's data is stale: " + log);
        assertTrue(marked(), "marked here, held: " + log);
        assertTrue(log.stream().anyMatch(l -> l.contains("SAFE TO AUTOLAUNCH: R1 - sent once its FC's data comes.")), log.toString());
        fcFlowing = true;
        assertTrue(ticking(this::took, 5000), "sent once its FC's data came, and taken: " + log);
        assertEquals(1, phone.marksHeard.get(), log.toString());
        assertFalse(saidRefused(), log.toString());
    }

    /** Its phone never reads its FC: sent again MARK_FC_TRIES times, then the refusal is said as before and the mark is off. */
    @Test
    void aRefusalStandsAfterItsTries() throws Exception {
        start(100);
        readyAt = MonoClock.ms() - 1000;
        fcFlowing = true;
        discard();
        assertTrue(ticking(this::saidRefused, 8000), "the refusal said at last: " + log);
        assertTrue(log.contains("! SAFE TO AUTOLAUNCH refused by R1: FC UNHEALTHY."), log.toString());
        assertEquals(1 + FleetOps.MARK_FC_TRIES, phone.marksHeard.get(), log.toString());
        assertFalse(marked(), log.toString());
    }

    /** Long after the link came up, its FC's data fresh: no reopening to wait for - the refusal is said at once. */
    @Test
    void aRefusalLongAfterTheLinkCameUpIsSaidAtOnce() throws Exception {
        start(1);
        readyAt = MonoClock.ms() - 60_000;
        fcFlowing = true;
        discard();
        assertTrue(ticking(this::saidRefused, 5000), "said: " + log);
        assertEquals(1, phone.marksHeard.get(), log.toString());
        assertFalse(marked(), log.toString());
    }

    /** A drone not flown here (nothing known of its FC's port): its phone's refusal is said at once, as before. */
    @Test
    void aRefusalOfADroneNotLinkedHereIsSaidAtOnce() throws Exception {
        start(1);
        linked = false;
        SwingUtilities.invokeAndWait(() -> ops.items("R1").stream().filter(i -> i.getText().startsWith(FleetOps.MARK_ITEM))
                .findFirst().orElseThrow(() -> new AssertionError("no " + FleetOps.MARK_ITEM)).doClick());
        assertTrue(ticking(this::saidRefused, 5000), "said: " + log);
        assertEquals(1, phone.marksHeard.get(), log.toString());
        assertFalse(marked(), log.toString());
    }
}
