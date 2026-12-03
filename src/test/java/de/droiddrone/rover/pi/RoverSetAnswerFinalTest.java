package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.common.UdpCommon;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.testing.Waits;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Round 11 (G1, the coordinator's find): a ROVER_SET whose answer is finished by another thread - SET_DISARM (the slow
 * thread waits for the Pixhawk's ack) and SET_ARM_TO_DRIVE (the tick thread waits for the heartbeat's ARMED) - must end
 * with that answer. RoverPi.roverSet wrote the call's own first word (WORKING) AFTER the call: when the other thread had
 * answered first, DONE was overwritten with WORKING and never written again - the PC never heard DONE (the arm or the
 * disarm had happened). Many ARM / DISARM rounds in one session, the Pi's own lock held in short bursts (as its state
 * and tick threads hold it) so the threads meet at it in any order; every answer final within 3 s. A guard: the
 * interleaving is the scheduler's - it was seen once under load (DISARM answers left at WORKING), never forced here.
 */
class RoverSetAnswerFinalTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    @TempDir
    Path state;
    private FakeArduRover rover;
    private MissionFakeWire wire;
    private RoverPi pi;
    private RawPc pc;
    private volatile int seq = 11;
    private volatile boolean on = true;
    private final List<Thread> threads = new ArrayList<>();

    @AfterEach
    void down() throws Exception {
        on = false;
        for (Thread t : threads) t.join(2000);
        if (pc != null) pc.close();
        if (pi != null) pi.close();
        if (wire != null) wire.close();
    }

    private void frame() throws Exception {
        int[] ch = {1500, 1500, 1500, 1500, 1000, 1500, 1500, 1500};
        byte[] d = new byte[2 + 2 * ch.length + 5];
        d[0] = UdpCommon.RcFrame;
        d[1] = (byte) ch.length;
        for (int i = 0; i < ch.length; i++) {
            d[2 + 2 * i] = (byte) (ch[i] >> 8);
            d[3 + 2 * i] = (byte) ch[i];
        }
        int at = 2 + 2 * ch.length, s = seq & 0xFFFF, ms = (int) FcLink.now();
        seq++;
        d[at] = (byte) (s >> 8);
        d[at + 1] = (byte) s;
        d[at + 2] = (byte) (ms >> 8);
        d[at + 3] = (byte) ms;
        pc.raw(d);
    }

    private void thread(String name, int priority, Runnable r) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.setPriority(priority);
        threads.add(t);
        t.start();
    }

    /** The newest state's answer to this SET: its result, or -1 while none / WORKING. */
    private int answered(int s) {
        RoverWire.State st = pc.last();
        if (st == null || st.lastSetSeq != s || st.lastSetResult == RoverWire.RESULT_WORKING || st.lastSetResult == RoverWire.RESULT_NONE) return -1;
        return st.lastSetResult;
    }

    @Test
    void everyArmAndDisarmAnswerEndsFinal() throws Exception {
        rover = new FakeArduRover();
        rover.mode = RoverRules.MODE_HOLD;
        wire = new MissionFakeWire(rover);
        wire.gps = true;
        RoverPi.Options o = new RoverPi.Options();
        o.bind = LOOP;
        o.allowAnyNetwork = true;
        o.port = 0;
        o.key = "k";
        o.stateDir = state;
        o.outputs = null;
        o.systemCommands = false;
        o.router = false;
        pi = new RoverPi(o, wire).start();
        Waits.waitFor(() -> pi.fcLink().disarmedKnown() && pi.positionOk() && pi.speedOnPixhawk(), 8000, "disarmed, a position, the limit");
        pc = new RawPc(new InetSocketAddress(LOOP, pi.link().localPort()), LOOP, "k");
        thread("frames", Thread.MAX_PRIORITY, () -> { // the pilot's frames keep coming on a busy machine
            while (on) {
                try {
                    if (pc != null) frame();
                    Thread.sleep(20);
                } catch (Exception e) {
                    return;
                }
            }
        });
        long end = FcLink.now() + 5000;
        while (!pi.link().roverAware() && FcLink.now() < end) {
            if (!pi.link().inSession()) pc.connect();
            Thread.sleep(60);
            pc.hello(RoverWire.VERSION);
            Thread.sleep(60);
        }
        assertTrue(pi.link().roverAware());
        Thread.sleep(600);
        RoverPi lock = pi;
        thread("lockHog", Thread.NORM_PRIORITY, () -> { // the Pi's own lock held in bursts, as its state and tick threads hold it
            while (on) {
                synchronized (lock) {
                    java.util.concurrent.locks.LockSupport.parkNanos(5_000_000);
                }
                Thread.yield();
            }
        });
        int setSeq = 5000, stuck = 0, rounds = 60, lastStamp = -1;
        List<String> stuckAt = new ArrayList<>();
        for (int r = 0; r < rounds; r++) {
            for (boolean arm : new boolean[]{true, false}) {
                int s = setSeq++;
                if (arm) { // each approval its own stamp: the next frame's number, past the last one's
                    long w = FcLink.now() + 2000;
                    while (seq == lastStamp && FcLink.now() < w) Thread.sleep(5);
                    lastStamp = seq;
                }
                pc.set(s, arm ? RoverWire.SET_ARM_TO_DRIVE : RoverWire.SET_DISARM, arm ? lastStamp : 1);
                long until = FcLink.now() + 3000;
                while (answered(s) < 0 && FcLink.now() < until) Thread.sleep(5);
                int a = answered(s);
                if (a != RoverWire.RESULT_DONE) {
                    stuck++;
                    RoverWire.State st = pc.last();
                    stuckAt.add((arm ? "ARM" : "DISARM") + " round " + r + ": answer " + (st == null ? "none" : st.lastSetSeq + "/" + st.lastSetResult)
                            + ", rover " + (rover.armed ? "ARMED" : "disarmed"));
                    Waits.until(() -> rover.armed == arm, 3000); // go on from where the rover is
                }
                long settle = FcLink.now() + 3000; // the heartbeat says it before the next round
                while (pi.fcLink().armed() != arm && FcLink.now() < settle) Thread.sleep(5);
            }
        }
        assertEquals(List.of(), stuckAt, stuck + " of " + 2 * rounds + " answers never final");
    }
}
