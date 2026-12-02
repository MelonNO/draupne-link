package de.droiddrone.pc;

import de.droiddrone.common.DataReader;
import de.droiddrone.common.DataWriter;
import de.droiddrone.common.FcCommand;
import de.droiddrone.common.FcCommon;
import de.droiddrone.common.FcInfo;
import de.droiddrone.common.ReceiverBuffer;
import de.droiddrone.common.SavedPacket;
import de.droiddrone.common.SettingsCommon;
import de.droiddrone.common.TelemetryData;
import de.droiddrone.common.TelemetryRecords;
import de.droiddrone.common.UdpCommon;
import de.droiddrone.common.UdpPacketData;
import de.droiddrone.common.UdpSender;
import de.droiddrone.rover.RoverRules;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static de.droiddrone.testing.Waits.waitFor;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Rover work (2026-12-01): a ground vehicle end to end - the app's own RcSession and the real ControlLink, in front of a
 * made-up rover Pi ({@link Pi}: the phone's protocol, FcInfo MAV_TYPE 10, version "2.3.0-pc.66-rover.1", the heartbeat's
 * mode and armed word once a second). The sticks start only centred, ARM arms it only centred, and no Copter mode or
 * moving command reaches it - MANUAL and HOLD do. Real time, loopback only.
 */
class RoverLinkEndToEndTest {
    /** The radio's frame: steering (roll), pitch, yaw, throttle, ARM (AUX1). */
    static final int ARM = 4;

    private final List<String> log = new CopyOnWriteArrayList<>();
    private final RcMapper mapper = new RcMapper(new String[]{"axis0", "axis1", "axis2", "axis3", "axis4"});
    private Pi pi;
    private ControlLink link;
    private RcSession session;
    private volatile int steering = 1500, throttle = 1000, arm = 1000;
    private volatile boolean sending;
    private Thread sticks;

    @AfterEach
    void tearDown() throws InterruptedException {
        sending = false;
        if (sticks != null) sticks.join(1000);
        if (link != null) link.close();
        if (pi != null) pi.close();
    }

    private static float axis(int us) {
        return (us - 1000) / 500f - 1f;
    }

    private void connect() throws Exception {
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), pi.port(), 0);
        link.setEvents(l -> log.add("LINK: " + l));
        link.start();
        RcSession s = new RcSession(link, mapper, l -> log.add("PC: " + l), (ArmSwitch) null);
        ControlLink gated = link;
        s.setArduArmGate(ARM, () -> {
            FcTelemetry.Status st = gated.getTelemetry().getStatus();
            return gated.getTelemetry().fromArduPilot() || st != null && st.isArduPilot();
        });
        session = s;
        sending = true;
        sticks = new Thread(() -> {
            while (sending) {
                s.onInput(new Joystick.State(new float[]{axis(steering), 0, 0, axis(throttle), axis(arm)}, new boolean[0]));
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "testGamepad");
        sticks.setDaemon(true);
        sticks.start();
    }

    @Test
    void aRoverStartsAndArmsOnlyCentredAndTakesNoCopterMode() throws Exception {
        pi = new Pi();
        connect();
        waitFor(() -> link.vehicle() == ArduVehicle.ROVER, 10_000, "the link knows a rover: " + log);
        waitFor(() -> link.getTelemetry().isDisarmedNow(MonoClock.ms(), RcSession.FC_ARMED_FRESH_MS), 10_000, "it");
        Thread.sleep(600);
        assertFalse(session.isRcEnabled(), "throttle at full reverse: no sticks");
        assertEquals(0, pi.framesTaken.get(), "no frame reached the rover");
        assertEquals(1, link.getTelemetry().getRoverBuild());

        arm = 2000; // ARM on in full reverse
        Thread.sleep(600);
        assertFalse(pi.armed, "never armed in full reverse");
        assertEquals(0, pi.arms.get());

        throttle = 1500; // centred, ARM still on: live, ARM held (turned on in full reverse)
        waitFor(() -> session.isRcEnabled(), 3000, "centred: live " + log);
        Thread.sleep(300);
        assertFalse(pi.armed, "ARM turned on in full reverse stays held");
        arm = 1000;
        Thread.sleep(200);
        throttle = 1000; // ARM turned on in full reverse while live
        Thread.sleep(200);
        arm = 2000;
        Thread.sleep(400);
        assertFalse(pi.armed, "held: not centred");
        assertEquals(RcSession.ARM_HELD_CENTRE, session.armHeldWhy());
        arm = 1000;
        throttle = 1500;
        Thread.sleep(200);
        arm = 2000;
        waitFor(() -> pi.armed, 3000, "centred: it arms");
        assertEquals(1500, pi.throttleAtArm, "armed with the throttle centred");

        // no Copter number and nothing that moves it by command
        for (int copter : new int[]{ArduModes.RTL, ArduModes.LAND, ArduModes.POSHOLD, ArduModes.SMART_RTL, ArduModes.AUTO_RTL}) {
            assertFalse(link.sendFcCommand(FcCommand.mode(copter)), "Copter's " + ArduModes.name(copter, 2));
        }
        assertFalse(link.sendFcCommand(FcCommand.simple(FcCommand.MISSION_START)));
        assertFalse(link.sendFcCommand(FcCommand.goLook(60, 10)));
        assertFalse(link.sendMissionBlock(new byte[]{1, 2, 3}), "no route");
        com.MAVLink.common.msg_command_int reposition = new com.MAVLink.common.msg_command_int();
        reposition.command = 192;
        reposition.isMavlink2 = true;
        assertFalse(link.sendTunnel(reposition.pack().encodePacket()), "no GUIDED POINT through the tunnel");
        assertFalse(SendHome.answersArmed(link, MonoClock.ms()), "never sent home");
        // the mode bar's two
        assertTrue(link.sendFcCommand(FcCommand.mode(RoverRules.MODE_HOLD)));
        waitFor(() -> pi.mode == RoverRules.MODE_HOLD, 3000, "it");
        assertTrue(link.sendFcCommand(FcCommand.mode(RoverRules.MODE_MANUAL)));
        waitFor(() -> pi.mode == RoverRules.MODE_MANUAL, 3000, "it");
        assertEquals(List.of(RoverRules.MODE_HOLD, RoverRules.MODE_MANUAL), pi.modesAsked, "only these reached it");
        assertTrue(pi.firstThrottle >= 1450 && pi.firstThrottle <= 1550, "the first frame it got was centred: " + pi.firstThrottle);
    }

    /**
     * The hello: ROVER_SET SET_HELLO = RoverWire.VERSION every 300 ms until the rover's ROVER_STATE names its number, then
     * no more; every ROVER_STATE to the sink. The pad at rest (DriveInput's idle frame through onStandIn): the rover's
     * first frame is steering 1500, throttle 1500, ARM off. A new session: a new hello, answered again.
     */
    @Test
    void theHelloIsSentUntilAnsweredAndTheIdlePadIsCentred() throws Exception {
        pi = new Pi();
        pi.needHello = true;
        link = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), pi.port(), 0);
        List<de.droiddrone.rover.RoverWire.State> states = new CopyOnWriteArrayList<>();
        link.setRoverStateSink(states::add);
        link.start();
        RcSession s = new RcSession(link, mapper, l -> log.add("PC: " + l), (ArmSwitch) null);
        session = s;
        short[] idlePad = {1500, 1500, 1500, 1500, 1000, 1500, 1500, 1500}; // DriveInput.frame at rest: centred, ARM off
        sending = true;
        sticks = new Thread(() -> {
            while (sending) {
                s.onStandIn(idlePad);
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "testPad");
        sticks.setDaemon(true);
        sticks.start();
        waitFor(() -> link.roverHelloAnswered(), 10_000, "the hello answered");
        assertTrue(link.isGroundVehicle());
        de.droiddrone.rover.RoverWire.Set hello = pi.hellos.get(0);
        assertEquals(de.droiddrone.rover.RoverWire.SET_HELLO, hello.item);
        assertEquals(de.droiddrone.rover.RoverWire.VERSION, hello.value);
        assertNotEquals(0, hello.seq);
        waitFor(() -> !states.isEmpty(), 3000, "ROVER_STATE handed on");
        assertEquals(hello.seq, link.getRoverState().lastSetSeq);
        waitFor(() -> pi.framesTaken.get() > 5, 5000, "the pad's frames reach it after the hello");
        int[] first = pi.firstFrame;
        assertEquals(1500, first[0], "steering");
        assertEquals(1500, first[3], "throttle");
        assertEquals(1000, first[ARM], "ARM off");
        assertEquals(1500, first[1]);
        assertEquals(1500, first[2]);
        // review A8: one source - the next number after the hello's (nothing else drew one)
        assertEquals(hello.seq == 0xFFFF ? 1 : hello.seq + 1, link.nextRoverSeq(), "the hello took the number before");
        int hellos = pi.hellos.size();
        Thread.sleep(1000);
        assertEquals(hellos, pi.hellos.size(), "answered: no more hellos");

        long starts = link.getSessionStarts();
        pi.restart(); // the Pi program starts over: a new session needs a new hello
        waitFor(() -> link.getSessionStarts() > starts && link.roverHelloAnswered(), 20_000, "a new session, a new hello answered");
        assertTrue(pi.hellos.size() > hellos);
        int second = pi.hellos.get(pi.hellos.size() - 1).seq;
        assertNotEquals(hello.seq, second, "a new number");
        int ahead = (second - hello.seq) & 0xFFFF;
        assertTrue(ahead > 0 && ahead < 0x8000, "newer than the first hello's: " + hello.seq + " then " + second);
    }

    /** A phone's link never gets a hello or any rover packet. */
    @Test
    void aPhoneGetsNoRoverPackets() throws Exception {
        ArduPilotSticksEndToEndTest.Ardu phone = new ArduPilotSticksEndToEndTest.Ardu(false, 5);
        ControlLink l = new ControlLink(PcConfig.defaults(), InetAddress.getLoopbackAddress(), phone.port(), 0);
        try {
            l.start();
            waitFor(() -> l.getFcInfo() != null && l.isConnected(), 10_000, "connected to the phone");
            assertFalse(l.isGroundVehicle());
            assertFalse(l.sendRover(de.droiddrone.rover.RoverWire.ROVER_SET, new de.droiddrone.rover.RoverWire.Set(7, 16, 50).encode()));
            assertFalse(l.sendRover(de.droiddrone.rover.RoverWire.ROVER_AIM, new de.droiddrone.rover.RoverWire.Aim().encode()));
            Thread.sleep(700);
            assertFalse(l.roverHelloAnswered());
        } finally {
            l.close();
            phone.close();
        }
    }

    /** A made-up rover Pi: the phone's protocol, an ArduRover behind it. */
    static final class Pi implements AutoCloseable {
        static final FcInfo ARDUROVER = new FcInfo(FcInfo.FC_VARIANT_ARDUPILOT, 4, 6, 0, 0, 0, 3, RoverRules.MAV_TYPE_GROUND_ROVER);
        static final String APP_VERSION = "2.3.0-pc.66-rover.1";
        final DatagramSocket socket;
        final UdpSender sender;
        volatile ReceiverBuffer session;
        volatile boolean open = true;
        volatile boolean armed;
        volatile int mode = RoverRules.MODE_HOLD;
        volatile int throttleAtArm = -1;
        final List<Integer> modesAsked = new CopyOnWriteArrayList<>();
        final AtomicInteger arms = new AtomicInteger(), framesTaken = new AtomicInteger();
        /** The throttle in the first stick frame it got (-1: none yet), and that whole frame's first five channels. */
        volatile int firstThrottle = -1;
        volatile int[] firstFrame;
        private boolean armWas;
        /** As the real Pi: no sticks taken before this session's hello (needHello); the hellos and other sets it got. */
        volatile boolean needHello, helloed;
        volatile int lastSetSeq;
        final List<de.droiddrone.rover.RoverWire.Set> hellos = new CopyOnWriteArrayList<>();

        /** The Pi program starts over: its session gone, the next Connect makes a new one that needs a new hello. */
        void restart() throws IOException {
            ReceiverBuffer old = session;
            session = new ReceiverBuffer(sender, true, PcConfig.defaults().getKey(), null);
            helloed = false;
            old.close();
        }

        Pi() throws IOException {
            socket = new DatagramSocket(0, InetAddress.getLoopbackAddress());
            sender = new UdpSender(socket);
            session = new ReceiverBuffer(sender, true, PcConfig.defaults().getKey(), null);
            thread(this::receive, "piReceive");
            thread(this::sessionRun, "piSession");
            thread(this::heartbeats, "piHeartbeat");
        }

        private static void thread(Runnable r, String name) {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            t.start();
        }

        int port() {
            return socket.getLocalPort();
        }

        private void receive() {
            byte[] buf = new byte[4096];
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            while (open) {
                try {
                    p.setLength(buf.length);
                    socket.receive(p);
                    int len = p.getLength();
                    if (len < 1) continue;
                    byte[] d = java.util.Arrays.copyOf(buf, len);
                    if (d[0] == UdpCommon.RcFrame) {
                        if (session.isConnected()) frame(d);
                        continue;
                    }
                    session.addPacket(new DatagramPacket(d, len, p.getAddress(), p.getPort()));
                } catch (IOException | RuntimeException e) {
                    if (!open) return;
                }
            }
        }

        private static int channel(byte[] d, int i) {
            int at = 2 + 2 * i;
            return (d[at] & 0xff) << 8 | (d[at + 1] & 0xff);
        }

        /** A stick frame: ArduRover's ARM switch (AUX1) arms it on its low to high change. */
        private synchronized void frame(byte[] d) {
            int count = d[1] & 0xff;
            if (count <= ARM) return;
            if (needHello && !helloed) return; // the real Pi drops a session's sticks until its hello
            framesTaken.incrementAndGet();
            int throttle = channel(d, 3);
            if (firstThrottle < 0) {
                firstThrottle = throttle;
                firstFrame = new int[]{channel(d, 0), channel(d, 1), channel(d, 2), channel(d, 3), channel(d, ARM)};
            }
            boolean on = channel(d, ARM) > 1200;
            if (on && !armWas && !armed) {
                armed = true;
                throttleAtArm = throttle;
                arms.incrementAndGet();
            } else if (!on && armWas && armed) {
                armed = false;
            }
            armWas = on;
        }

        private void sessionRun() {
            while (open) {
                try {
                    ReceiverBuffer b = session;
                    SavedPacket packet;
                    while ((packet = b.getNextPacket()) != null) data(packet.data);
                    b.processTimer();
                    Thread.sleep(2);
                } catch (InterruptedException e) {
                    return;
                } catch (RuntimeException ignored) {
                    // the next packet
                }
            }
        }

        private void data(byte[] data) {
            DataReader r = new DataReader(data, true);
            byte name = r.readByte();
            if (UdpCommon.isPacketNumbered(name)) r.readShort();
            try {
                switch (name) {
                    case UdpCommon.Ping -> {
                        boolean toEndPoint = r.readBoolean();
                        long time = r.readLong();
                        byte target = r.getRemaining() > 0 ? r.readByte() : -1;
                        sender.sendPong(toEndPoint, time, target);
                    }
                    case UdpCommon.Config -> sender.sendPacket(new UdpPacketData(r.readShort() == SettingsCommon.versionCompatibleCode
                            ? UdpCommon.ConfigReceived : UdpCommon.VersionMismatch).getData());
                    case UdpCommon.FcInfo -> {
                        UdpPacketData p = new UdpPacketData(UdpCommon.FcInfo);
                        for (int b : new int[]{FcInfo.FC_VARIANT_ARDUPILOT, 4, 6, 0, 0, 0, 3, RoverRules.MAV_TYPE_GROUND_ROVER}) {
                            p.daos.writeByte(b);
                        }
                        sender.sendPacket(p.getData());
                    }
                    case de.droiddrone.rover.RoverWire.ROVER_SET -> {
                        de.droiddrone.rover.RoverWire.Set s = de.droiddrone.rover.RoverWire.Set.decode(data, 1, data.length - 1);
                        if (s == null) return;
                        lastSetSeq = s.seq;
                        if (s.item == de.droiddrone.rover.RoverWire.SET_HELLO) {
                            hellos.add(s);
                            helloed = s.value >= 1;
                        }
                    }
                    case FcCommand.PACKET -> {
                        byte[] c = new byte[1 + r.getRemaining()];
                        c[0] = name;
                        r.read(c, 1, c.length - 1);
                        FcCommand k = FcCommand.read(c, c.length);
                        if (k == null || k.kind != FcCommand.MODE) return;
                        if (modesAsked.isEmpty() || modesAsked.get(modesAsked.size() - 1) != k.mode) modesAsked.add(k.mode);
                        mode = k.mode;
                    }
                    default -> {
                    }
                }
            } catch (IOException | RuntimeException ignored) {
                // the next one
            }
        }

        /** Once a second in a session: the heartbeat's mode and armed word, and the Pi's version. */
        private void heartbeats() {
            while (open) {
                try {
                    if (session.isConnected()) {
                        UdpPacketData p = new UdpPacketData(UdpCommon.TelemetryData);
                        DataWriter w = new DataWriter(true);
                        w.writeInt(mode);
                        w.writeBoolean(armed);
                        TelemetryRecords.write(new TelemetryData(FcCommon.DD_MAVLINK_MODE, w.getData()), ARDUROVER, p.daos);
                        byte[] v = APP_VERSION.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                        p.daos.writeShort(0x40F1); // FcTelemetry.PHONE_APP_VERSION
                        p.daos.writeShort(v.length);
                        p.daos.write(v);
                        sender.sendPacket(p.getData());
                        de.droiddrone.rover.RoverWire.State st = new de.droiddrone.rover.RoverWire.State();
                        st.lastSetSeq = lastSetSeq;
                        st.roverSw = 1;
                        UdpPacketData r = new UdpPacketData(de.droiddrone.rover.RoverWire.ROVER_STATE);
                        r.daos.write(st.encode());
                        sender.sendPacket(r.getData());
                    }
                    Thread.sleep(250);
                } catch (InterruptedException e) {
                    return;
                } catch (IOException | RuntimeException ignored) {
                    // the next heartbeat
                }
            }
        }

        @Override
        public void close() {
            open = false;
            sender.close();
            session.close();
            socket.close();
        }
    }
}
