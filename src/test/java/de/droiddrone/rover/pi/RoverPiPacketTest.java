package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import de.droiddrone.common.PacketIds;
import de.droiddrone.common.ReceiverBuffer;
import de.droiddrone.common.SavedPacket;
import de.droiddrone.common.SettingsCommon;
import de.droiddrone.common.UdpSender;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.testing.Waits;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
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

/** The rover's own packets (ROVER_STATE, ROVER_SET) and its name, from a PC made of the link's own parts. */
class RoverPiPacketTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    static final String KEY = "rover-test-key";
    @TempDir
    Path state;
    private FakeArduRover rover;
    private RoverPi pi;
    private RawPc pc;

    /** A PC's session as ControlLink keeps it underneath: a UdpSender and a client ReceiverBuffer. */
    static final class RawPc implements AutoCloseable {
        final DatagramSocket socket;
        final UdpSender sender;
        final ReceiverBuffer buffer;
        final InetSocketAddress pi;
        final List<byte[]> session = new CopyOnWriteArrayList<>(), names = new CopyOnWriteArrayList<>();
        volatile boolean open = true;

        RawPc(InetSocketAddress pi) throws Exception {
            this.pi = pi;
            socket = new DatagramSocket(0, LOOP);
            sender = new UdpSender(socket);
            buffer = new ReceiverBuffer(sender, false, KEY, null);
            Thread r = new Thread(() -> {
                byte[] buf = new byte[2000];
                while (open) {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    try {
                        socket.receive(p);
                    } catch (Exception e) {
                        return;
                    }
                    if (p.getLength() > 0 && buf[0] == PacketIds.NAME_REPLY) names.add(java.util.Arrays.copyOf(buf, p.getLength()));
                    else buffer.addPacket(p);
                }
            }, "rawPcReceive");
            r.setDaemon(true);
            r.start();
            Thread s = new Thread(() -> {
                while (open) {
                    SavedPacket sp;
                    while ((sp = buffer.getNextPacket()) != null) session.add(sp.data);
                    buffer.processTimer();
                    try {
                        Thread.sleep(2);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }, "rawPcSession");
            s.setDaemon(true);
            s.start();
        }

        void connect() {
            sender.connect(pi.getAddress(), pi.getPort());
            buffer.awaitAnswer();
            sender.sendConnect(0, KEY, SettingsCommon.versionCompatibleCode);
        }

        void raw(byte[] d) throws Exception {
            socket.send(new DatagramPacket(d, d.length, pi));
        }

        void set(int seq, int item, int value) throws Exception {
            byte[] p = new RoverWire.Set(seq, item, value).encode();
            byte[] d = new byte[p.length + 1];
            d[0] = RoverWire.ROVER_SET;
            System.arraycopy(p, 0, d, 1, p.length);
            raw(d);
        }

        List<RoverWire.State> states() {
            return session.stream().filter(d -> d[0] == RoverWire.ROVER_STATE).map(d -> RoverWire.State.decode(d, 1, d.length - 1)).toList();
        }

        RoverWire.State last() {
            List<RoverWire.State> s = states();
            return s.isEmpty() ? null : s.get(s.size() - 1);
        }

        @Override
        public void close() {
            open = false;
            socket.close();
            buffer.close();
            sender.close();
        }
    }

    private void up() throws Exception {
        rover = new FakeArduRover();
        RoverPi.Options o = new RoverPi.Options();
        o.bind = LOOP;
        o.port = 0;
        o.key = KEY;
        o.stateDir = state;
        o.name = "RoverBravo";
        pi = new RoverPi(o, rover).start();
        Waits.waitFor(() -> pi.fcLink().alive(), 5000, "the Pixhawk");
        pc = new RawPc(new InetSocketAddress(LOOP, pi.link().localPort()));
    }

    @AfterEach
    void down() {
        if (pc != null) pc.close();
        if (pi != null) pi.close();
        if (rover != null) rover.close();
    }

    @Test
    void roverStateFiveTimesASecondWithWhatThePiKnows() throws Exception {
        up();
        pc.connect();
        Waits.waitFor(() -> pi.link().inSession() && pc.last() != null, 5000, "a session and its first ROVER_STATE");
        Waits.waitFor(() -> pc.last().servoUs[3] == 1900, 3000, "the Pixhawk's outputs");
        int n0 = pc.states().size();
        Thread.sleep(1000);
        int n = pc.states().size() - n0;
        assertTrue(n >= 4 && n <= 7, "5 a second: " + n);
        RoverWire.State s = pc.last();
        assertTrue(s.has(RoverWire.FLAG_LOCKED), "a fresh Pi is locked");
        assertTrue(s.has(RoverWire.FLAG_FC_LINK));
        assertFalse(s.has(RoverWire.FLAG_ARMED));
        assertFalse(s.has(RoverWire.FLAG_THROTTLE_BLOCKED));
        assertArrayEquals(new int[]{1500, 1500, 1100, 1900, 1000, 1500}, s.servoUs);
        assertEquals(100, s.throttleLimitPct);
        assertEquals(0xFFFF, s.stickAgeMs, "no stick frame yet");
        assertEquals(RoverPi.ROVER_SW, s.roverSw);
        pi.addStateFiller(st -> {
            st.flags |= RoverWire.FLAG_CAMERA;
            st.zoomX10 = 20;
        });
        Waits.waitFor(() -> pc.last().has(RoverWire.FLAG_CAMERA) && pc.last().zoomX10 == 20, 2000, "a part's own fields");
    }

    @Test
    void roverSetAnswersInTheStateAndARepeatIsNotDoneTwice() throws Exception {
        up();
        AtomicInteger auxCalls = new AtomicInteger();
        pi.auxPort((item, value, now) -> {
            auxCalls.incrementAndGet();
            return item == RoverWire.LIGHTS ? RoverWire.RESULT_DONE : RoverWire.RESULT_DID_NOT_MOVE;
        });
        pc.connect();
        Waits.waitFor(() -> pc.last() != null, 5000, "ROVER_STATE");

        pc.set(1, RoverWire.SET_THROTTLE_LIMIT, 40);
        Waits.waitFor(() -> pc.last().lastSetSeq == 1, 2000, "seq 1 answered");
        assertEquals(RoverWire.RESULT_DONE, pc.last().lastSetResult);
        assertEquals(40, pc.last().throttleLimitPct);
        assertEquals(40, pi.sticks().limitPct());

        pc.set(2, RoverWire.SET_LOCK, 0);
        Waits.waitFor(() -> pc.last().lastSetSeq == 2, 2000, "seq 2 answered");
        assertEquals(RoverWire.RESULT_DONE, pc.last().lastSetResult);
        assertFalse(pc.last().has(RoverWire.FLAG_LOCKED));
        assertEquals("unlocked", Files.readString(state.resolve(RoverLock.FILE)).trim());

        pc.set(3, RoverWire.LIGHTS, 1);
        pc.set(3, RoverWire.LIGHTS, 1);
        pc.set(3, RoverWire.LIGHTS, 1);
        Waits.waitFor(() -> pc.last().lastSetSeq == 3, 2000, "seq 3 answered");
        assertEquals(RoverWire.RESULT_DONE, pc.last().lastSetResult);
        Thread.sleep(300);
        assertEquals(1, auxCalls.get(), "a repeat of the same seq is answered, not done again");

        pc.set(4, 99, 1);
        Waits.waitFor(() -> pc.last().lastSetSeq == 4, 2000, "seq 4 answered");
        assertEquals(RoverWire.RESULT_UNKNOWN_ITEM, pc.last().lastSetResult);

        rover.armed = true;
        Waits.waitFor(() -> pi.fcLink().armed(), 3000, "armed");
        pc.set(5, RoverWire.SET_LOCK, 1);
        Waits.waitFor(() -> pc.last().lastSetSeq == 5, 2000, "seq 5 answered");
        assertEquals(RoverWire.RESULT_REFUSED_ARMED, pc.last().lastSetResult);
        assertFalse(pi.lock().locked(), "the lock is changed only while disarmed");
        assertTrue(pc.last().has(RoverWire.FLAG_ARMED));
    }

    @Test
    void withoutAnAuxPartTheSwitchedOutputsAreUnknownItems() throws Exception {
        up();
        pc.connect();
        Waits.waitFor(() -> pc.last() != null, 5000, "ROVER_STATE");
        pc.set(7, RoverWire.FRONT_DIFF, 1);
        Waits.waitFor(() -> pc.last().lastSetSeq == 7, 2000, "answered");
        assertEquals(RoverWire.RESULT_UNKNOWN_ITEM, pc.last().lastSetResult);
    }

    @Test
    void theRoverAnswersItsNameAsKindTwoAndTakesTheMastersName() throws Exception {
        up();
        pc.raw(query(KEY));
        Waits.waitFor(() -> !pc.names.isEmpty(), 3000, "a NAME_REPLY");
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(pc.names.get(0), 1, pc.names.get(0).length - 1));
        assertEquals(KEY, in.readUTF());
        assertEquals(PiLink.NAME_KIND_ROVER, in.readUnsignedByte());
        assertEquals("RoverBravo", in.readUTF());
        assertEquals(RoverPi.DEVICE, in.readUTF());
        assertEquals(RoverPi.VERSION, in.readUTF());
        assertEquals(1, in.readUnsignedByte(), "the position block");
        assertEquals(0, in.readUnsignedByte(), "no GPS fix: no position, the reply all the same");
        pc.raw(query("another key"));
        // the master PC names it (it asked first, the Pixhawk is disarmed): kept in the state folder
        pc.raw(assign(KEY, "RoverCharlie"));
        Waits.waitFor(() -> "RoverCharlie".equals(pi.name()), 3000, "the new name");
        assertEquals("RoverCharlie", Files.readString(state.resolve(RoverPi.NAME_FILE)).trim());
        Thread.sleep(200);
        assertEquals(2, pc.names.size(), "another key: no answer");
    }

    static byte[] query(String key) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(b);
        out.writeByte(PacketIds.NAME_QUERY);
        out.writeUTF(key);
        return b.toByteArray();
    }

    static byte[] assign(String key, String name) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(b);
        out.writeByte(PacketIds.NAME_ASSIGN);
        out.writeUTF(key);
        out.writeUTF(name);
        return b.toByteArray();
    }
}
