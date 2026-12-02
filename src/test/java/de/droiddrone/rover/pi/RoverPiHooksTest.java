package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.rover.RoverDriveWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.testing.Waits;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The core's hooks for the parts built apart (PiPart): their SET items, their state entries, their tick, their packets
 * (the rover-aware pilot's only), their close; a part that throws is skipped. And the driving part's wire
 * (RoverDriveWire, extras entry 1): its SET items, kept in the state folder.
 */
class RoverPiHooksTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    static final byte PART_PACKET = RoverWire.ROVER_PARK;
    @TempDir
    Path state;
    private FakeArduRover rover;
    private RoverPi pi;
    private RawPc pc;

    /** A tiny part: item 200 (its own), an entry 40, counts its ticks, keeps its packets, says on which thread. */
    static final class TinyPart implements PiPart {
        PiPart.Host host;
        final AtomicInteger ticks = new AtomicInteger(), fills = new AtomicInteger(), closes = new AtomicInteger();
        final List<String> threads = new CopyOnWriteArrayList<>();
        final List<byte[]> packets = new CopyOnWriteArrayList<>();
        volatile int value;

        @Override
        public void start(Host host) {
            this.host = host;
            host.on(PART_PACKET, (d, off, len) -> packets.add(java.util.Arrays.copyOfRange(d, off, off + len)));
        }

        @Override
        public int set(int item, int v, long nowMs) {
            if (item != 200) return NOT_MINE;
            threads.add("set:" + Thread.currentThread().getName());
            value = v;
            return RoverWire.RESULT_DONE;
        }

        @Override
        public void fill(RoverWire.State s, long nowMs) {
            fills.incrementAndGet();
            threads.add("fill:" + Thread.currentThread().getName());
            s.extras.put(40, new byte[]{(byte) value});
        }

        @Override
        public void tick(long nowMs) {
            ticks.incrementAndGet();
            threads.add("tick:" + Thread.currentThread().getName());
        }

        @Override
        public void close() {
            closes.incrementAndGet();
        }
    }

    /** A part that throws everywhere. */
    static final class BadPart implements PiPart {
        final AtomicInteger calls = new AtomicInteger();

        @Override
        public int set(int item, int value, long nowMs) {
            calls.incrementAndGet();
            throw new IllegalStateException("bad set");
        }

        @Override
        public void fill(RoverWire.State state, long nowMs) {
            calls.incrementAndGet();
            throw new IllegalStateException("bad fill");
        }

        @Override
        public void tick(long nowMs) {
            calls.incrementAndGet();
            throw new IllegalStateException("bad tick");
        }

        @Override
        public void close() {
            throw new IllegalStateException("bad close");
        }
    }

    private RoverPi.Options options() {
        RoverPi.Options o = new RoverPi.Options();
        o.bind = LOOP;
        o.allowAnyNetwork = true;
        o.port = 0;
        o.key = "k";
        o.stateDir = state;
        o.outputs = null;
        return o;
    }

    private void connect(boolean hello) throws Exception {
        pc = new RawPc(new InetSocketAddress(LOOP, pi.link().localPort()), LOOP, "k");
        long end = FcLink.now() + 5000;
        while (!(hello ? pi.link().roverAware() : pi.link().inSession()) && FcLink.now() < end) {
            if (!pi.link().inSession()) pc.connect();
            Thread.sleep(60);
            if (hello) pc.hello(RoverWire.VERSION);
            Thread.sleep(60);
        }
        assertTrue(hello ? pi.link().roverAware() : pi.link().inSession());
    }

    @AfterEach
    void down() {
        if (pc != null) pc.close();
        if (pi != null) pi.close();
        if (rover != null) rover.close();
    }

    private RoverWire.State answered(int seq) throws Exception {
        Waits.waitFor(() -> pc.last() != null && pc.last().lastSetSeq == seq, 3000, "SET " + seq + " answered");
        return pc.last();
    }

    @Test
    void thePartsTheirItemsEntriesTicksPacketsAndClose() throws Exception {
        rover = new FakeArduRover();
        pi = new RoverPi(options(), rover);
        BadPart bad = new BadPart();
        TinyPart tiny = new TinyPart();
        pi.add(bad).add(tiny); // the bad one first: its throws never keep the next from its turn
        pi.start();
        // one handler per number; never a core number
        PiLink.Handler other = (d, off, len) -> fail("a second handler");
        tiny.host.on(PART_PACKET, other);
        tiny.host.on(RoverWire.ROVER_SET, other);
        assertSame(pi, tiny.host);
        assertEquals(state, tiny.host.stateDir());

        // a watcher's packet never reaches the part
        connect(false);
        pc.raw(new byte[]{PART_PACKET, 7, 7});
        Thread.sleep(300);
        assertTrue(tiny.packets.isEmpty(), "a watcher's packet");
        // the rover-aware pilot's does
        pc.hello(RoverWire.VERSION);
        Waits.waitFor(() -> pi.link().roverAware(), 3000, "hello");
        pc.raw(new byte[]{PART_PACKET, 1, 2, 3});
        Waits.waitFor(() -> tiny.packets.size() == 1, 3000, "the pilot's packet");
        assertArrayEquals(new byte[]{1, 2, 3}, tiny.packets.get(0));

        // its item: past the part that throws
        pc.set(1, 200, 9);
        RoverWire.State s = answered(1);
        assertEquals(RoverWire.RESULT_DONE, s.lastSetResult);
        assertEquals(9, tiny.value);
        Waits.waitFor(() -> pc.last().extra(40) != null && pc.last().extra(40)[0] == 9, 3000, "its entry in ROVER_STATE");
        // nobody's item
        pc.set(2, 201, 1);
        assertEquals(RoverWire.RESULT_UNKNOWN_ITEM, answered(2).lastSetResult);
        // the core's own entry is there beside it
        assertNotNull(RoverDriveWire.State.of(pc.last()));

        // tick: five a second, on the state thread; fill on the state thread too, set on the session thread
        int t0 = tiny.ticks.get();
        Thread.sleep(2000);
        int n = tiny.ticks.get() - t0;
        assertTrue(n >= 7 && n <= 12, "ticks in 2 s: " + n);
        for (String t : tiny.threads) {
            if (t.startsWith("set:")) assertEquals("set:roverPiSession", t);
            else assertTrue(t.endsWith(":roverPiTick"), t);
        }
        assertTrue(bad.calls.get() > 10, "the bad part is asked every time");
        assertTrue(pi.partThrows() > 10);

        pi.close();
        assertEquals(1, tiny.closes.get(), "closed once, past the one that throws");
        pi = null;
    }

    @Test
    void theDrivingSettingsTheirLimitsAndKeptOverARestart() throws Exception {
        rover = new FakeArduRover();
        pi = new RoverPi(options(), rover).start();
        connect(true);
        Waits.waitFor(() -> pc.last() != null && RoverDriveWire.State.of(pc.last()) != null, 3000, "entry 1");
        RoverDriveWire.State d = RoverDriveWire.State.of(pc.last());
        assertEquals(RoverDriveWire.WAIT_NEVER, d.waitS, "driving back is off until the pilot switches it on");
        assertEquals(RoverDriveWire.DEFAULT_HAND_LIMIT_X10, d.handLimitX10);
        assertEquals(RoverDriveWire.DEFAULT_AUTO_LIMIT_X10, d.autoLimitX10);
        assertEquals(RoverDriveWire.PHASE_NONE, d.phase);
        assertFalse(d.has(RoverDriveWire.FLAG_POSITION_OK), "no GPS on the fake");
        assertTrue(d.has(RoverDriveWire.FLAG_OUTPUTS_OK), "no outputs part: no such rule");

        pc.set(1, RoverDriveWire.SET_SPEED_LIMIT_HAND, 150);
        assertEquals(RoverWire.RESULT_DONE, answered(1).lastSetResult);
        pc.set(2, RoverDriveWire.SET_SPEED_LIMIT_AUTO, 5);
        assertEquals(RoverWire.RESULT_BAD_VALUE, answered(2).lastSetResult, "below 1 km/h");
        pc.set(3, RoverDriveWire.SET_SPEED_LIMIT_AUTO, 251);
        assertEquals(RoverWire.RESULT_BAD_VALUE, answered(3).lastSetResult, "above 25 km/h");
        pc.set(4, RoverDriveWire.SET_SPEED_LIMIT_AUTO, 45);
        assertEquals(RoverWire.RESULT_DONE, answered(4).lastSetResult);
        pc.set(5, RoverDriveWire.SET_LINKLOSS_WAIT, 4);
        assertEquals(RoverWire.RESULT_BAD_VALUE, answered(5).lastSetResult);
        pc.set(6, RoverDriveWire.SET_LINKLOSS_WAIT, 30);
        assertEquals(RoverWire.RESULT_DONE, answered(6).lastSetResult);
        pc.set(7, RoverDriveWire.SET_CONTINUE_WITHOUT_LINK, 1);
        assertEquals(RoverWire.RESULT_DONE, answered(7).lastSetResult);
        pc.set(8, RoverDriveWire.SET_SPEED_LIMIT_HAND, 0);
        assertEquals(RoverWire.RESULT_DONE, answered(8).lastSetResult, "0: no hand limit");
        pc.set(9, RoverDriveWire.SET_SPEED_LIMIT_HAND, 120);
        assertEquals(RoverWire.RESULT_DONE, answered(9).lastSetResult);
        Waits.waitFor(() -> {
            RoverDriveWire.State x = RoverDriveWire.State.of(pc.last());
            return x.handLimitX10 == 120 && x.autoLimitX10 == 45 && x.waitS == 30 && x.has(RoverDriveWire.FLAG_CONTINUE_WITHOUT_LINK);
        }, 3000, "the entry shows them");
        Waits.waitFor(() -> Files.exists(state.resolve(RoverDrive.WAIT_FILE)) && Files.exists(state.resolve(RoverDrive.HAND_FILE))
                && "120".equals(read(RoverDrive.HAND_FILE)), 3000, "kept");

        // a restart: the limits and the wait come back, "continue without link" does not
        pc.close();
        pi.close();
        rover.close();
        rover = new FakeArduRover();
        pi = new RoverPi(options(), rover).start();
        RoverDriveWire.State back = pi.driveState(FcLink.now());
        assertEquals(120, back.handLimitX10);
        assertEquals(45, back.autoLimitX10);
        assertEquals(30, back.waitS);
        assertFalse(back.has(RoverDriveWire.FLAG_CONTINUE_WITHOUT_LINK), "never kept");
    }

    private String read(String file) {
        try {
            return Files.readString(state.resolve(file)).trim();
        } catch (Exception e) {
            return "";
        }
    }
}
