package de.droiddrone.rover.pi.park;

import de.droiddrone.common.PacketIds;
import de.droiddrone.rover.pi.health.CommandRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static de.droiddrone.testing.Waits.waitFor;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Deep sleep with a made-up command runner (the real alarm-and-halt helper is the system install's) and a made-up PC on
 * loopback: refused while armed, the countdown in PHONE_POWER, the alarm for the next check-in, the check-in after the
 * start answered "sleep on" or "wake".
 */
class DeepSleepTest {
    static final class Env implements DeepSleep.Env {
        volatile InetSocketAddress pilot;
        /** The Pi's link port (null: nothing goes out). */
        volatile FakePiPort port;
        final List<int[]> power = Collections.synchronizedList(new ArrayList<>());

        @Override public InetSocketAddress pilot() { return pilot; }
        @Override public void phonePower(int mode, int intervalMin, int sleepInS) { power.add(new int[]{mode, intervalMin, sleepInS}); }

        @Override
        public boolean sendTo(InetSocketAddress to, byte[] packet) {
            FakePiPort p = port;
            return p != null && p.sendTo(to, packet);
        }
    }

    @Test
    void refusedArmedThenTheCountdownTheAlarmAndTheHalt(@TempDir Path dir) throws Exception {
        boolean[] disarmed = {false};
        ParkHost host = new ParkHost(dir);
        host.fc = OverwatchTest.fc(disarmed);
        Env env = new Env();
        env.pilot = new InetSocketAddress(InetAddress.getLoopbackAddress(), 9); // never sent to: the helper is made up
        List<List<String>> ran = Collections.synchronizedList(new ArrayList<>());
        DeepSleep s = new DeepSleep(env, (cmd, ms) -> {
            ran.add(cmd);
            return new CommandRunner.Result(0, "");
        });
        s.start(host);
        assertFalse(s.checkingIn(), "no sleep-state: a normal start");
        assertFalse(s.request(10), "armed: refused");
        assertTrue(ran.isEmpty());
        disarmed[0] = true;
        assertTrue(s.request(10));
        waitFor(() -> !ran.isEmpty(), 6000, "the helper run");
        assertEquals(List.of("sudo", "-n", DeepSleep.HELPER, String.valueOf(10 * 60 - DeepSleep.START_S)), ran.get(0),
                "the alarm for the next check-in, less the Pi's start");
        assertEquals(List.of("2/10/3", "2/10/2", "2/10/1"), env.power.stream().map(p -> p[0] + "/" + p[1] + "/" + p[2]).toList(),
                "PHONE_POWER counts down as the phone's");
        String state = Files.readString(dir.resolve(DeepSleep.STATE_FILE));
        assertTrue(state.contains("port=9") && state.contains("interval=10"), state);
    }

    @Test
    void armedDuringTheCountdownCallsItOff(@TempDir Path dir) throws Exception {
        boolean[] disarmed = {true};
        ParkHost host = new ParkHost(dir);
        host.fc = OverwatchTest.fc(disarmed);
        Env env = new Env();
        List<List<String>> ran = Collections.synchronizedList(new ArrayList<>());
        DeepSleep s = new DeepSleep(env, (cmd, ms) -> {
            ran.add(cmd);
            return new CommandRunner.Result(0, "");
        });
        s.start(host);
        assertTrue(s.request(5));
        Thread.sleep(300);
        disarmed[0] = false;
        waitFor(() -> !s.sleeping(), 4000, "called off");
        assertTrue(ran.isEmpty(), "no halt");
        assertEquals(0, env.power.get(env.power.size() - 1)[0], "PHONE_POWER: normal");
        assertFalse(Files.exists(dir.resolve(DeepSleep.STATE_FILE)));
    }

    @Test
    void aFailedHelperKeepsTheRoverAwake(@TempDir Path dir) throws Exception {
        ParkHost host = new ParkHost(dir);
        host.fc = OverwatchTest.fc(new boolean[]{true});
        Env env = new Env();
        DeepSleep s = new DeepSleep(env, (cmd, ms) -> new CommandRunner.Result(1, "sudo: a password is required"));
        s.start(host);
        s.sleepNow(10);
        assertFalse(s.sleeping());
        assertEquals(0, env.power.get(env.power.size() - 1)[0], "PHONE_POWER: it stays awake");
        assertTrue(String.join("\n", host.log).contains("stays awake"), String.join("\n", host.log));
    }

    @Test
    void afterTheStartItChecksInAndSleepsOnOrWakes(@TempDir Path dir) throws Exception {
        for (int wake : new int[]{0, 1}) {
            Path state = dir.resolve("w" + wake);
            Files.createDirectories(state);
            try (DatagramSocket pc = new DatagramSocket(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0)); FakePiPort port = new FakePiPort()) {
                pc.setSoTimeout(5000);
                Files.writeString(state.resolve(DeepSleep.STATE_FILE), "pc=" + InetAddress.getLoopbackAddress().getHostAddress()
                        + "\nport=" + pc.getLocalPort() + "\ninterval=7\n");
                ParkHost host = new ParkHost(state);
                host.fc = OverwatchTest.fc(new boolean[]{true});
                List<List<String>> ran = Collections.synchronizedList(new ArrayList<>());
                Env env = new Env();
                env.port = port;
                DeepSleep s = new DeepSleep(env, (cmd, ms) -> {
                    ran.add(cmd);
                    return new CommandRunner.Result(0, "");
                });
                port.target = s::onPacket;
                long t0 = System.nanoTime();
                s.start(host);
                assertTrue(s.checkingIn());
                byte[] buf = new byte[64];
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                pc.receive(p);
                long helloMs = (System.nanoTime() - t0) / 1_000_000L;
                assertEquals(PacketIds.SLEEP_HELLO, buf[0], "the sleeping phone's check-in");
                assertTrue(p.getLength() >= 6);
                assertEquals(7, buf[3], "its next check in minutes");
                byte[] answer = {PacketIds.SLEEP_ANSWER, (byte) wake};
                assertEquals(port.address(), p.getSocketAddress(), "from the Pi's link port");
                pc.send(new DatagramPacket(answer, answer.length, port.address()));
                waitFor(() -> !s.checkingIn(), 3000, "the window closed");
                if (wake == 1) {
                    assertTrue(ran.isEmpty(), "woken: no halt");
                    assertFalse(Files.exists(state.resolve(DeepSleep.STATE_FILE)), "the sleep is over");
                } else {
                    waitFor(() -> !ran.isEmpty(), 2000, "back to sleep");
                    assertEquals(String.valueOf(7 * 60 - DeepSleep.START_S), ran.get(0).get(ran.get(0).size() - 1));
                    assertTrue(Files.exists(state.resolve(DeepSleep.STATE_FILE)), "kept for the next start");
                }
                System.out.println("deep sleep: check-in " + helloMs + " ms after the start, answer " + (wake == 1 ? "wake" : "sleep on"));
            }
        }
    }
}
