package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import com.MAVLink.MAVLinkPacket;
import com.MAVLink.Parser;
import com.MAVLink.common.msg_command_long;
import com.MAVLink.common.msg_param_request_read;
import com.MAVLink.common.msg_param_value;
import com.MAVLink.minimal.msg_heartbeat;
import de.droiddrone.common.MavTunnel;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.pc.setup.ardu.MavSession;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.testing.Ports;
import de.droiddrone.testing.Waits;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The tunnel, a Pi started under an armed rover, a gimbal's heartbeat, the wires and the options. */
class RoverPiMoreTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    @TempDir
    Path state;
    private FakeArduRover rover;
    private RoverPi pi;
    private ControlLink pc;

    @AfterEach
    void down() {
        if (pc != null) pc.close();
        if (pi != null) pi.close();
        if (rover != null) rover.close();
    }

    private RoverPi.Options options(String key) {
        RoverPi.Options o = new RoverPi.Options();
        o.bind = LOOP;
        o.allowAnyNetwork = true; // loopback: tests and the bench only
        o.port = 0;
        o.key = key;
        o.stateDir = state;
        o.outputs = null; // the switched outputs: RoverPiPartsTest
        return o;
    }

    private static byte[] paramRead(String name) {
        byte[] id = new byte[16];
        System.arraycopy(name.getBytes(), 0, id, 0, name.length());
        return new msg_param_request_read((short) -1, (short) 1, (short) 1, id, 255, 190, true).pack().encodePacket();
    }

    private static byte[] command(int cmd, float p1, float p2) {
        return new msg_command_long(p1, p2, 0, 0, 0, 0, 0, cmd, (short) 1, (short) 1, (short) 0, 255, 190, true).pack().encodePacket();
    }

    @Test
    void thePcsTunnelPassesMavTunnelsFilterThenTheLock() throws Exception {
        Files.writeString(state.resolve(RoverLock.FILE), "unlocked");
        PcConfig config = PcConfig.defaults();
        rover = new FakeArduRover();
        pi = new RoverPi(options(config.getKey()), rover).start();
        pc = new ControlLink(config, LOOP, pi.link().localPort(), 0);
        List<MAVLinkPacket> back = new CopyOnWriteArrayList<>();
        Parser parser = new Parser();
        pc.addTunnelListener(frames -> {
            synchronized (parser) {
                for (byte b : frames) {
                    MAVLinkPacket p = parser.mavlink_parse_char(b & 0xff);
                    if (p != null) back.add(p);
                }
            }
        });
        pc.start();
        Waits.waitFor(() -> pc.getState() == ControlLink.State.READY && pc.getFcInfo() != null
                && pc.getTelemetry().getPhonePcBuild() == RoverPi.PHONE_LEVEL, 10_000, "the link READY, the FC known");
        PcHello.say(pc, pi);
        assertTrue(pc.sendTunnel(paramRead("RCMAP_THROTTLE")));
        Waits.waitFor(() -> back.stream().anyMatch(p -> p.msgid == msg_param_value.MAVLINK_MSG_ID_PARAM_VALUE
                && "RCMAP_THROTTLE".equals(new msg_param_value(MavSession.pad(p)).getParam_Id().trim())), 3000, "the answer back through the tunnel");
        Waits.waitFor(() -> back.stream().anyMatch(p -> p.msgid == msg_heartbeat.MAVLINK_MSG_ID_HEARTBEAT), 3000, "the Pixhawk's heartbeat in the tunnel");
        // a mode through the tunnel: the mode rule as for the mode bar - STEERING refused, HOLD taken
        PcHello.raw(pc, pi, MavTunnel.PACKET, command(176, 1, RoverRules.MODE_STEERING));
        Thread.sleep(400);
        assertEquals(RoverRules.MODE_MANUAL, rover.mode, "STEERING refused");
        PcHello.raw(pc, pi, MavTunnel.PACKET, command(300, 0, 0)); // past the PC's own refusal of routes
        assertTrue(pc.sendTunnel(command(176, 1, RoverRules.MODE_HOLD)));
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_HOLD, 3000, "the tunnel's HOLD");
        assertTrue(rover.commands(300).isEmpty(), "MISSION_START never through the tunnel in this build");
        // ARM through the tunnel: never (MavTunnel's filter), unlocked or not
        PcHello.raw(pc, pi, MavTunnel.PACKET, command(400, 1, 0)); // past the PC's own refusal: the Pi's filter holds
        Thread.sleep(400);
        assertTrue(rover.commands(400).isEmpty());
        assertFalse(rover.armed);
        // locked: the tunnel's mode stays in the Pi
        pi.lock().set(true);
        int refused = pi.fcLink().refusedByLock();
        PcHello.raw(pc, pi, MavTunnel.PACKET, command(176, 1, RoverRules.MODE_HOLD));
        Waits.waitFor(() -> pi.fcLink().refusedByLock() > refused, 3000, "refused by the lock");
        assertEquals(RoverRules.MODE_HOLD, rover.mode);
    }

    @Test
    void aPiStartedUnderAnArmedRoverWithNoPilotStopsIt() throws Exception {
        Files.writeString(state.resolve(RoverLock.FILE), "unlocked");
        rover = new FakeArduRover();
        rover.mode = RoverRules.MODE_AUTO;
        rover.armed = true;
        long t0 = FcLink.now();
        pi = new RoverPi(options("k"), rover).start();
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_HOLD, 4000, "HOLD");
        assertTrue(FcLink.now() - t0 < 3000, "soon after the start");
    }

    @Test
    void aGimbalsHeartbeatIsNotThePixhawks() throws Exception {
        rover = new FakeArduRover();
        pi = new RoverPi(options("k"), rover).start();
        Waits.waitFor(() -> pi.fcLink().alive() && pi.fcLink().mavType() == RoverRules.MAV_TYPE_GROUND_ROVER, 3000, "the rover");
        List<MAVLinkPacket> heard = new CopyOnWriteArrayList<>();
        pi.fc().onMessage(msg_heartbeat.MAVLINK_MSG_ID_HEARTBEAT, heard::add);
        rover.heartbeatMs = 5000; // its own heartbeat rarely, the gimbal's often
        for (int i = 0; i < 10; i++) {
            rover.out(new msg_heartbeat(7, (short) 26, (short) 3, (short) 128, (short) 4, (short) 3, FakeArduRover.SYSID, 154, true).pack());
            Thread.sleep(20);
        }
        Waits.waitFor(() -> heard.stream().anyMatch(p -> p.compid == 154), 2000, "the gimbal's heartbeat to the listeners");
        assertEquals(RoverRules.MAV_TYPE_GROUND_ROVER, pi.fcLink().mavType());
        assertFalse(pi.fcLink().armed(), "the gimbal's armed bit is not the rover's");
        assertEquals(0, pi.fcLink().mode());
    }

    @Test
    void theTcpWireTalksToASimulatorsSerialAndComesBackAfterARestart() throws Exception {
        try (ServerSocket sim = new ServerSocket(0, 1, LOOP)) {
            MavSession.Wire wire = FcWires.open("tcp:" + LOOP.getHostAddress() + ":" + sim.getLocalPort());
            FcLink fc = new FcLink(wire, new RoverLock(state)).start();
            try {
                for (int round = 0; round < 2; round++) {
                    try (Socket s = sim.accept()) {
                        s.setSoTimeout(3000);
                        OutputStream out = s.getOutputStream();
                        InputStream in = s.getInputStream();
                        out.write(new msg_heartbeat(0, (short) 10, (short) 3, (short) 1, (short) 4, (short) 3, 1, 1, true).pack().encodePacket());
                        out.flush();
                        Parser parser = new Parser();
                        boolean gcsHeartbeat = false;
                        long end = FcLink.now() + 3000;
                        while (!gcsHeartbeat && FcLink.now() < end) {
                            int b = in.read();
                            if (b < 0) break;
                            MAVLinkPacket p = parser.mavlink_parse_char(b);
                            if (p != null && p.msgid == 0 && p.sysid == FcLink.GCS_SYSID && p.compid == FcLink.GCS_COMPID) gcsHeartbeat = true;
                        }
                        assertTrue(gcsHeartbeat, "the Pi's ground station heartbeat, round " + round);
                        Waits.waitFor(fc::alive, 3000, "the simulator's heartbeat at the Pi, round " + round);
                    }
                }
            } finally {
                fc.close();
            }
        }
    }

    @Test
    void theUdpWireAnswersWhereTheSimulatorSends() throws Exception {
        int port = Ports.free();
        MavSession.Wire wire = FcWires.open("udp:" + port);
        FcLink fc = new FcLink(wire, new RoverLock(state)).start();
        try (DatagramSocket sim = new DatagramSocket(0, LOOP)) {
            sim.setSoTimeout(3000);
            byte[] hb = new msg_heartbeat(0, (short) 10, (short) 3, (short) 1, (short) 4, (short) 3, 1, 1, true).pack().encodePacket();
            long end = FcLink.now() + 4000;
            while (!fc.alive() && FcLink.now() < end) {
                sim.send(new DatagramPacket(hb, hb.length, new InetSocketAddress(LOOP, port)));
                Thread.sleep(100);
            }
            assertTrue(fc.alive());
            byte[] buf = new byte[600];
            DatagramPacket p = new DatagramPacket(buf, buf.length);
            sim.receive(p);
            assertTrue(p.getLength() > 8, "the Pi answers the simulator's address");
        } finally {
            fc.close();
        }
    }

    @Test
    void optionsFromTheCommandLineOverTheStateFolder() throws Exception {
        Files.writeString(state.resolve("rover.properties"), "key=fromfile\nfc=tcp:127.0.0.1:1\nname=RoverDelta\narmIndex=5\n");
        RoverPi.Options o = RoverPi.Options.parse(new String[]{"--state", state.toString(), "--fc", "serial:/dev/ttyACM0:921600",
                "--bind", LOOP.getHostAddress()});
        assertEquals("fromfile", o.key);
        assertEquals("serial:/dev/ttyACM0:921600", o.fc);
        assertEquals("RoverDelta", o.name);
        assertEquals(5, o.armIndex);
        assertEquals(new RoverPi.Options().port, o.port, "the phone's port by default");
        assertEquals(LOOP, o.bind);
        assertThrows(IllegalArgumentException.class, () -> RoverPi.Options.parse(new String[]{"--nonsense", "1"}));
        assertNull(o.camera, "no camera unless configured");
        assertNotNull(o.outputs, "the outputs part on by default");
        RoverPi.Options v = RoverPi.Options.parse(new String[]{"--state", state.toString(), "--camera", "rtsp://camera.invalid/main",
                "--ffmpeg", "/usr/bin/ffmpeg", "--outputs", "off"});
        assertEquals("rtsp://camera.invalid/main", v.camera);
        assertEquals("/usr/bin/ffmpeg", v.ffmpeg);
        assertNull(v.outputs);
        assertNull(RoverPi.Options.parse(new String[]{"--state", state.toString(), "--camera", ""}).camera, "an empty CAMERA_URL: no camera");
        assertThrows(IllegalArgumentException.class, () -> RoverPi.Options.parse(new String[]{"--outputs", "maybe"}));
        assertThrows(IllegalArgumentException.class, () -> FcWires.open("serial:"));
        assertThrows(IllegalArgumentException.class, () -> FcWires.open("bluetooth:x"));
    }
}
