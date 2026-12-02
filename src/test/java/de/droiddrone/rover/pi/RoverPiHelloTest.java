package de.droiddrone.rover.pi;

import static org.junit.jupiter.api.Assertions.*;

import com.MAVLink.common.msg_command_long;
import com.MAVLink.common.msg_rc_channels_override;
import de.droiddrone.common.FcCommand;
import de.droiddrone.pc.ControlLink;
import de.droiddrone.pc.PcConfig;
import de.droiddrone.rover.RoverRules;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.testing.Waits;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Any PC on the tailnet may connect, watch and take over by the phone's rules - but only a PC that said hello
 * (ROVER_SET SET_HELLO) drives: the released app (this tree's ControlLink, no rover support) is a watcher.
 */
class RoverPiHelloTest {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    @TempDir
    Path state;
    private FakeArduRover rover;
    private RoverPi pi;
    private ControlLink released;
    private RawPc a, b;
    private volatile boolean radioOn;
    private Thread radio;

    private void up(String key) throws Exception {
        Files.writeString(state.resolve(RoverLock.FILE), "unlocked");
        rover = new FakeArduRover();
        RoverPi.Options o = new RoverPi.Options();
        o.bind = LOOP;
        o.allowAnyNetwork = true; // loopback: tests and the bench only
        o.port = 0;
        o.key = key;
        o.stateDir = state;
        o.outputs = null; // the switched outputs: RoverPiPartsTest
        java.nio.file.Files.writeString(state.resolve(RoverPi.LIMIT_FILE), "100"); // full travel: the tests' figures
        pi = new RoverPi(o, rover).start();
        Waits.waitFor(() -> pi.fcLink().alive() && pi.sticks().mapKnown(), 5000, "the Pixhawk and its map");
    }

    @AfterEach
    void down() throws Exception {
        radioOn = false;
        if (radio != null) radio.join(2000);
        if (released != null) released.close();
        if (a != null) a.close();
        if (b != null) b.close();
        if (pi != null) pi.close();
        if (rover != null) rover.close();
    }

    private InetSocketAddress piAt() {
        return new InetSocketAddress(LOOP, pi.link().localPort());
    }

    private static void helloUntilTaken(RawPc pc, RoverPi pi) throws Exception {
        for (int i = 0; i < 30 && !pi.link().roverAware(); i++) {
            pc.hello(RoverWire.VERSION);
            Thread.sleep(100);
        }
        assertTrue(pi.link().roverAware(), "hello taken");
    }

    private static void connectUntil(RawPc pc, java.util.function.BooleanSupplier done, long ms, String what) throws Exception {
        long end = FcLink.now() + ms;
        while (!done.getAsBoolean() && FcLink.now() < end) {
            pc.connect();
            Thread.sleep(150);
        }
        assertTrue(done.getAsBoolean(), what);
    }

    @Test
    void theReleasedAppIsAWatcherItsCopterSticksNeverReachTheRoverAndARoverAwarePcTakesOver() throws Exception {
        PcConfig config = PcConfig.defaults();
        up(config.getKey());
        rover.armed = true; // armed in MANUAL
        released = new ControlLink(config, LOOP, pi.link().localPort(), 0);
        released.setRoverHello(false); // the released app: no rover support, never a hello
        released.start();
        Waits.waitFor(() -> released.getState() == ControlLink.State.READY && released.getFcInfo() != null
                && released.getTelemetry().getPhonePcBuild() == RoverPi.PHONE_LEVEL, 10_000, "the released app READY");
        // its resting copter sticks (throttle 1000: full reverse on a rover), ARM flicked, 50 a second
        radioOn = true;
        radio = new Thread(() -> {
            int i = 0;
            while (radioOn) {
                released.sendRc(new short[]{1000, 1500, 1500, 1000, (short) ((i++ / 10) % 2 == 0 ? 1000 : 2000), 1500, 1500, 1500});
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "releasedRadio");
        radio.setDaemon(true);
        radio.start();
        // an old app's Copter RTL (Rover's FOLLOW) by command and through the tunnel - raw: today's PC refuses them itself
        PcHello.rawCommand(released, pi, FcCommand.mode(6));
        PcHello.raw(released, pi, de.droiddrone.common.MavTunnel.PACKET,
                new msg_command_long(1, 6, 0, 0, 0, 0, 0, 176, (short) 1, (short) 1, (short) 0, 255, 190, true).pack().encodePacket());
        Waits.waitFor(() -> pi.link().watcherFrames() > 100, 5000, "its frames at the Pi");
        Waits.waitFor(() -> rover.mode == RoverRules.MODE_HOLD, 3000, "no pilot frames: the link-loss rule's HOLD");
        assertFalse(pi.link().roverAware());
        assertTrue(pi.link().watcherPackets() >= 2, "its mode command and tunnel frame dropped: " + pi.link().watcherPackets());
        for (msg_rc_channels_override o : rover.overrides()) {
            assertEquals(1500, o.chan1_raw, "steering: neutral only");
            assertEquals(1500, o.chan2_raw, "throttle: neutral only");
        }
        assertTrue(rover.commands(400).isEmpty(), "never armed or disarmed by it");
        for (msg_command_long c : rover.commands(176)) assertEquals(RoverRules.MODE_HOLD, Math.round(c.param2), "no mode but the Pi's HOLD");
        assertTrue(rover.armed);

        // a rover-aware PC on another port: the watcher's session gives way at once
        a = new RawPc(piAt(), LOOP, config.getKey());
        long until = FcLink.now() + 5000;
        while (!(pi.link().roverAware() && pi.link().pilot().getPort() == a.port()) && FcLink.now() < until) {
            if (!(pi.link().inSession() && pi.link().pilot().getPort() == a.port())) a.connect();
            Thread.sleep(60);
            a.hello(RoverWire.VERSION);
            Thread.sleep(60);
        }
        assertTrue(pi.link().roverAware() && pi.link().pilot().getPort() == a.port(), "the rover-aware PC pilots");
        // the pilot takes MANUAL as the app does (centred first; the sticks drive only in MANUAL)
        for (int i = 0; i < 10; i++) {
            a.sticks(1500, 1500, 1500, 1500, 1000, 1500, 1500, 1500);
            Thread.sleep(20);
        }
        a.raw(FcCommand.mode(RoverRules.MODE_MANUAL));
        long end0 = FcLink.now() + 1000;
        while (rover.mode != RoverRules.MODE_MANUAL && FcLink.now() < end0) {
            a.sticks(1500, 1500, 1500, 1500, 1000, 1500, 1500, 1500);
            Thread.sleep(20);
        }
        for (int i = 0; i < 10; i++) {
            a.sticks(1500, 1500, 1500, 1500, 1000, 1500, 1500, 1500);
            Thread.sleep(20);
        }
        int overridesBefore = rover.overrides().size();
        long end = FcLink.now() + 2500;
        int sessions = pi.link().sessions();
        while (FcLink.now() < end) {
            a.sticks(1600, 1500, 1500, 1550, 1000, 1500, 1500, 1500);
            Thread.sleep(20);
        }
        assertEquals(sessions, pi.link().sessions(), "the released app (still sending Connects) never took the session back");
        assertEquals(a.port(), pi.link().pilot().getPort());
        List<msg_rc_channels_override> after = rover.overrides().subList(overridesBefore, rover.overrides().size());
        assertTrue(after.stream().anyMatch(o -> o.chan1_raw == 1600 && o.chan2_raw == 1550), "the rover-aware pilot's sticks");
        for (msg_rc_channels_override o : after) {
            assertTrue(o.chan2_raw == 1550 || o.chan2_raw == 1500, "only the pilot's throttle or neutral: " + o.chan2_raw);
            assertTrue(o.chan1_raw == 1600 || o.chan1_raw == 1500, "only the pilot's steering or neutral: " + o.chan1_raw);
        }
        assertEquals(RoverRules.MODE_MANUAL, rover.mode, "the pilot's own mode command, nothing else");
    }

    @Test
    void aHelloOfZeroIsRefusedAndTheHelloBelongsToTheSession() throws Exception {
        up("k");
        a = new RawPc(piAt(), LOOP, "k");
        connectUntil(a, () -> pi.link().inSession(), 3000, "a session");
        Waits.waitFor(() -> a.last() != null, 3000, "ROVER_STATE to a watcher");
        a.set(5, RoverWire.SET_HELLO, 0);
        Waits.waitFor(() -> a.last().lastSetSeq == 5, 2000, "answered");
        assertEquals(RoverWire.RESULT_UNKNOWN_ITEM, a.last().lastSetResult);
        assertFalse(pi.link().roverAware());
        a.set(6, RoverWire.SET_THROTTLE_LIMIT, 30);
        Thread.sleep(300);
        assertEquals(100, pi.sticks().limitPct(), "a watcher sets nothing");
        a.set(7, RoverWire.SET_HELLO, RoverWire.VERSION);
        Waits.waitFor(() -> a.last().lastSetSeq == 7, 2000, "answered");
        assertEquals(RoverWire.RESULT_DONE, a.last().lastSetResult);
        assertTrue(pi.link().roverAware());
        // the same PC connects anew (a reconnect): a new session, a watcher until it says hello again
        Thread.sleep(1100);
        int s0 = pi.link().sessions();
        connectUntil(a, () -> pi.link().sessions() > s0, 3000, "a new session");
        assertFalse(pi.link().roverAware());
    }

    @Test
    void anyTailnetPcCanTakeOverByThePhonesRulesAndNoneIsRemembered() throws Exception {
        up("k");
        a = new RawPc(piAt(), LOOP, "k");
        connectUntil(a, () -> pi.link().inSession(), 3000, "PC A's session");
        helloUntilTaken(a, pi);
        b = new RawPc(piAt(), InetAddress.getByAddress(new byte[]{127, 0, 0, 2}), "k"); // another PC: another address
        // while A is heard: B is told where the pilot is, and watches through it
        for (int i = 0; i < 6; i++) {
            a.sticks(1500, 1500, 1500, 1500, 1000);
            b.connect();
            Thread.sleep(150);
        }
        assertEquals(a.port(), pi.link().pilot().getPort(), "A still the pilot");
        Waits.waitFor(() -> b.others.stream().anyMatch(d -> d[0] == de.droiddrone.common.PacketIds.SPECTATE_PILOT_AT), 2000, "PILOT_AT to B");
        // A goes away; the rover disarmed: B takes over once A has been silent Takeover.PILOT_ALIVE_MS
        a.close();
        long goneAt = FcLink.now();
        connectUntil(b, () -> pi.link().inSession() && pi.link().pilot().getAddress().equals(b.socket.getLocalAddress()),
                de.droiddrone.common.Takeover.PILOT_ALIVE_MS + 6000, "B the pilot");
        assertTrue(FcLink.now() - goneAt >= de.droiddrone.common.Takeover.PILOT_ALIVE_MS - 500, "not before A's silence");
        helloUntilTaken(b, pi);
        rover.armed = true;
        Waits.waitFor(() -> pi.fcLink().armed(), 3000, "armed");
        long end = FcLink.now() + 1000;
        while (FcLink.now() < end) {
            b.sticks(1650, 1500, 1500, 1580, 2000);
            Thread.sleep(20);
        }
        Waits.waitFor(() -> rover.lastOverride().chan1_raw == 1650 && rover.lastOverride().chan2_raw == 1580, 2000, "B drives");
        // nothing in the state folder names a PC
        try (Stream<Path> files = Files.walk(state)) {
            for (Path f : files.filter(Files::isRegularFile).toList()) {
                String text = Files.readString(f);
                assertFalse(text.contains(LOOP.getHostAddress()) || text.contains(b.socket.getLocalAddress().getHostAddress()), f + " names an address: " + text);
                assertFalse(text.contains(String.valueOf(a.port())) || text.contains(String.valueOf(b.port())), f + " names a port: " + text);
            }
        }
    }
}
