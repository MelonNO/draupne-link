package de.droiddrone.pc.gui;

import de.droiddrone.common.FleetCmd;
import de.droiddrone.common.launch.LaunchSequence;
import de.droiddrone.common.launch.LaunchWire;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-24, the pilot's second round on reserves: "HOLDING AT 40 M should just be HOLDING", "a drone in a group
 * following has the state NOT LAUNCHED", "drones in overwatch are still not joining as a reserve". Names made up.
 */
class ReserveFixes2Test {
    private final List<String> log = new CopyOnWriteArrayList<>();
    private FleetOps ops;
    private DatagramSocket phone;

    @AfterEach
    void close() {
        if (ops != null) ops.close();
        if (phone != null) phone.close();
    }

    private static LaunchWire.Status status(int state, double heightM) {
        LaunchWire.Status s = new LaunchWire.Status();
        s.state = state;
        s.heightM = heightM;
        s.callId = 3;
        s.markId = 7;
        return s;
    }

    /** The words carry no heights: the HEIGHT column has them. */
    @Test
    void theWordsHaveNoHeights() {
        assertEquals("CLIMBING", FleetOps.comingWord(status(LaunchSequence.CLIMBING, 23), true));
        assertEquals("UP", FleetOps.comingWord(status(LaunchSequence.ON_THE_WAY, 40), false));
        assertEquals("TO FORMATION", FleetOps.comingWord(status(LaunchSequence.ON_THE_WAY, 40), true));
        for (int st : new int[]{LaunchSequence.CALLED, LaunchSequence.WAKING, LaunchSequence.CHECKING, LaunchSequence.BEEPING,
                LaunchSequence.ARMING, LaunchSequence.CLIMBING, LaunchSequence.ON_THE_WAY, LaunchSequence.WAITING_FOR_TRANSIT,
                LaunchSequence.IN_TRANSIT}) {
            String w = FleetOps.comingWord(status(st, 55), st % 2 == 0);
            assertFalse(w != null && w.matches(".*\\d+ ?M.*"), "no height in " + w);
        }
    }

    /** A follower's word is the group's: an old NOT LAUNCHED never stands over it. */
    @Test
    void aGroupMembersWordIsTheGroups() {
        LaunchWire.Status old = status(LaunchSequence.NOT_LAUNCHED, 0);
        assertFalse(FleetOps.launchWordWins(old, true, false, false, false, 1000), "in the group: the group's word");
        assertTrue(FleetOps.launchWordWins(old, false, false, false, false, 1000), "on the ground, just refused: NOT LAUNCHED");
        assertFalse(FleetOps.launchWordWins(old, false, false, false, false, FleetOps.FINISHED_WORD_MS + 1),
                "a minute on: a reserve again (its RESERVE word, FLEET's modes)");
        assertFalse(FleetOps.launchWordWins(old, false, false, false, true, 1000), "flown here now: an old launch says nothing");
        assertTrue(FleetOps.launchWordWins(status(LaunchSequence.CLIMBING, 20), false, false, false, false, 600_000),
                "on its way: its launch's word, however long");
        assertFalse(FleetOps.launchWordWins(status(LaunchSequence.CLIMBING, 20), true, false, false, false, 1000));
        assertFalse(FleetOps.launchWordWins(null, false, false, false, false, 0));
    }

    /**
     * A mark a sleeping phone never heard (asleep between its windows) goes again until its phone answers - before it
     * went once, and the launch order came back MARK GONE.
     */
    @Test
    void aMarkGoesAgainUntilItsPhoneAnswers() throws Exception {
        phone = new DatagramSocket(0, InetAddress.getLoopbackAddress());
        phone.setSoTimeout(3000);
        InetSocketAddress at = new InetSocketAddress(InetAddress.getLoopbackAddress(), phone.getLocalPort());
        ops = new FleetOps(new FleetOps.Host() {
            public String flownPhone() {
                return "Lead";
            }

            public InetSocketAddress addressOf(String p) {
                return at;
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
        });
        ops.linkForTests();
        ops.markForTests("Sleeper", 7, Double.NaN, Double.NaN); // marked, its phone asleep: no answer yet
        assertFalse(ops.markTaken("Sleeper"));
        javax.swing.SwingUtilities.invokeAndWait(ops::tickReserves);
        assertEquals(FleetCmd.MARK, received(), "the mark again, at once (none sent for it yet)");
        // its phone wakes for its window and takes it: answered, nothing more goes
        LaunchWire.Status took = new LaunchWire.Status();
        took.callId = 0;
        took.markId = 7;
        took.markValid = true;
        javax.swing.SwingUtilities.invokeAndWait(() -> ops.markAnswer("Sleeper", took));
        assertTrue(ops.markTaken("Sleeper"));
        Thread.sleep(FleetOps.MARK_RESEND_MS + 200);
        javax.swing.SwingUtilities.invokeAndWait(ops::tickReserves);
        phone.setSoTimeout(800);
        byte inner = 0;
        try {
            while (true) {
                byte b = received();
                if (b == FleetCmd.MARK) inner = b;
            }
        } catch (java.net.SocketTimeoutException e) {
            // nothing more came
        }
        assertEquals(0, inner, "answered: no more marks");
    }

    /** The next command the fake phone hears: its inner packet's id. */
    private byte received() throws Exception {
        byte[] buf = new byte[1500];
        while (true) {
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            phone.receive(p);
            FleetCmd c = FleetCmd.read(p.getData(), p.getLength());
            if (c != null) return c.inner();
        }
    }
}
