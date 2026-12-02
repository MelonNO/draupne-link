package de.droiddrone.rover.pi.park;

import de.droiddrone.common.OverwatchProtocol;
import de.droiddrone.common.PacketIds;
import de.droiddrone.common.UdpCommon;
import de.droiddrone.rover.RoverParkWire;
import de.droiddrone.rover.RoverWire;
import de.droiddrone.rover.pi.FcPort;
import de.droiddrone.rover.pi.health.CommandRunner;
import de.droiddrone.rover.pi.video.AnnexB;
import de.droiddrone.rover.pi.video.RtspSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.locks.LockSupport;

import static de.droiddrone.testing.Waits.waitFor;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** The rover's overwatch: its rules on a made-up clock, and an alert and its clip end to end with the bundled ffmpeg. */
class OverwatchTest {
    /** A Pixhawk that says only whether it is known DISARMED. */
    static FcPort fc(boolean[] disarmed) {
        return (FcPort) java.lang.reflect.Proxy.newProxyInstance(FcPort.class.getClassLoader(), new Class<?>[]{FcPort.class},
                (p, m, a) -> switch (m.getName()) {
                    case "disarmedKnown" -> disarmed[0];
                    case "armed" -> !disarmed[0];
                    case "alive" -> true;
                    default -> m.getReturnType() == boolean.class ? false : m.getReturnType() == int.class ? 0
                            : m.getReturnType() == double.class ? Double.NaN : null;
                });
    }

    static final class Aim implements ViewAim {
        volatile double yaw = 10, pitch = -5;
        final List<String> aimed = Collections.synchronizedList(new ArrayList<>());

        @Override public double[] now() { return new double[]{yaw, pitch}; }

        @Override
        public boolean aim(double y, double p) {
            aimed.add(Math.round(y) + "/" + Math.round(p));
            yaw = y;
            pitch = p;
            return true;
        }
    }

    static Overwatch.Env env(RtspSource camera, InetSocketAddress pc, String ffmpeg) {
        return new Overwatch.Env() {
            @Override public InetSocketAddress pilot() { return pc; }
            @Override public double[] position() { return new double[]{59.91, 10.75}; }
            @Override public String name() { return "RoverAlpha"; }
            @Override public RtspSource camera() { return camera; }
            @Override public String ffmpeg() { return ffmpeg; }
            @Override public boolean sendTo(InetSocketAddress to, byte[] packet) { return false; }
        };
    }

    /** The Pi's link for ParkPart: the pilot's address, nothing sent. */
    static ParkPart.Link parkLink(InetSocketAddress pilot) {
        return new ParkPart.Link() {
            @Override public InetSocketAddress pilot() { return pilot; }
            @Override public boolean sendTo(InetSocketAddress to, byte[] packet) { return false; }
            @Override public long pilotSilentMs() { return Long.MAX_VALUE / 2; }
        };
    }

    @Test
    void refusedArmedViewsKeptSweepTurnsAndArmingEndsIt(@TempDir Path dir) throws Exception {
        boolean[] disarmed = {false};
        ParkHost host = new ParkHost(dir);
        host.fc = fc(disarmed);
        Aim aim = new Aim();
        RtspSource camera = RtspSource.external(au -> {});
        Overwatch o = new Overwatch(env(camera, new InetSocketAddress(InetAddress.getLoopbackAddress(), 9), "ffmpeg"), aim,
                (c, ms) -> new CommandRunner.Result(-1, "not here"));
        o.start(host);
        try {
            assertFalse(o.begin(1234, 2, 0, 10, 0), "armed (not known disarmed): refused");
            assertFalse(o.running());
            assertEquals(RoverWire.RESULT_REFUSED_MODE, o.set(RoverParkWire.SET_OVERWATCH, RoverParkWire.OVERWATCH_SWEEP, 0), "SWEEP needs two views");
            assertEquals(RoverWire.RESULT_DONE, o.set(RoverParkWire.SET_SAVE_VIEW, 0, 0));
            aim.yaw = 60;
            aim.pitch = -10;
            assertEquals(RoverWire.RESULT_DONE, o.set(RoverParkWire.SET_SAVE_VIEW, 1, 0));
            assertEquals(List.of("10.00 -5.00", "60.00 -10.00"), Files.readAllLines(dir.resolve(Overwatch.VIEWS_FILE)), "kept in the state folder");
            assertEquals(RoverWire.RESULT_DONE, o.set(RoverParkWire.SET_SWEEP_SECONDS, 20, 0));
            assertEquals(RoverWire.RESULT_DONE, o.set(RoverParkWire.SET_OVERWATCH, RoverParkWire.OVERWATCH_SWEEP, 0));
            // a new program finds the views again
            Overwatch again = new Overwatch(env(camera, null, "ffmpeg"), aim, (c, ms) -> new CommandRunner.Result(0, ""));
            again.start(host);
            assertEquals(2, again.views());

            disarmed[0] = true;
            assertTrue(o.begin(1234, 2, 0, 10, 0));
            assertEquals(RoverParkWire.OVERWATCH_SWEEP, o.mode());
            o.tick(0);
            assertEquals(List.of("10/-5"), aim.aimed, "the first view at once");
            o.tick(19_000);
            assertEquals(1, aim.aimed.size(), "20 s on each");
            o.tick(20_000);
            o.tick(40_000);
            assertEquals(List.of("10/-5", "60/-10", "10/-5"), aim.aimed, "between the saved views in turn");
            disarmed[0] = false; // armed
            o.tick(40_200);
            assertFalse(o.running(), "never while armed");
            assertTrue(String.join("\n", host.log).contains("not known DISARMED"), String.join("\n", host.log));
        } finally {
            o.close();
        }
    }

    @Test
    void thePcsPowerModeStartsItAndPhonePowerAnswers(@TempDir Path dir) throws Exception {
        boolean[] disarmed = {true};
        ParkHost host = new ParkHost(dir);
        host.fc = fc(disarmed);
        RtspSource camera = RtspSource.external(au -> {});
        Overwatch o = new Overwatch(env(camera, new InetSocketAddress(InetAddress.getLoopbackAddress(), 9), "ffmpeg"), new Aim(),
                (c, ms) -> new CommandRunner.Result(0, ""));
        de.droiddrone.rover.pi.video.PiVideo video = de.droiddrone.rover.pi.video.PiVideo.external(d -> {}, null);
        ParkPart park = new ParkPart(video, null, o, parkLink(null), (c, ms) -> new CommandRunner.Result(0, ""));
        try {
            park.start(host);
            park.wired(); // PiLink hands the PC's answers over
            byte[] ask = OverwatchProtocol.request(PacketIds.POWER_MODE, 5, 3, 0, 777);
            host.fromPilot(PacketIds.POWER_MODE, java.util.Arrays.copyOfRange(ask, 1, ask.length));
            assertTrue(o.running());
            assertTrue(park.watched(), "overwatch keeps the camera open (no standby)");
            byte[] rec = host.toPilot.get(host.toPilot.size() - 1);
            assertEquals(UdpCommon.TelemetryData, host.toPilotIds.get(host.toPilotIds.size() - 1));
            assertEquals(0x40F5, ((rec[0] & 0xFF) << 8) | (rec[1] & 0xFF), "PHONE_POWER");
            assertEquals(3, rec[2], "mode 3: overwatching");
            RoverWire.State s = new RoverWire.State();
            park.fill(s, 0);
            assertEquals(RoverParkWire.Park.OVERWATCH, RoverParkWire.Park.decode(s.extra(RoverParkWire.EXTRA_PARK)).power());
            host.fromPilot(PacketIds.POWER_MODE, new byte[]{0, 5});
            assertFalse(o.running(), "normal again");
            assertEquals(0, host.toPilot.get(host.toPilot.size() - 1)[2]);
            disarmed[0] = false;
            host.fromPilot(PacketIds.POWER_MODE, java.util.Arrays.copyOfRange(ask, 1, ask.length));
            assertFalse(o.running(), "armed: refused");
            assertEquals(0, host.toPilot.get(host.toPilot.size() - 1)[2], "PHONE_POWER says it stays normal");
        } finally {
            park.close();
            video.close();
        }
    }

    /**
     * A grey yard with a dark figure walking across it (synthetic, made here), fed at the camera's pace: the real
     * MotionDetector finds it, the ALERT reaches a PC socket (resent until ACK), the PC's CONNECT ends the watch, and
     * the clip (from the pre-roll on, copied into an MP4) comes in chunks with the right SHA-256.
     */
    @Test
    void aWalkerRaisesTheAlertAndTheClipComesWithItsPreRoll(@TempDir Path dir) throws Exception {
        String ffmpeg;
        try {
            ffmpeg = org.bytedeco.javacpp.Loader.load(org.bytedeco.ffmpeg.ffmpeg.class);
        } catch (Throwable e) {
            ffmpeg = null;
        }
        assumeTrue(ffmpeg != null, "no bundled ffmpeg");
        Path h264 = dir.resolve("yard.h264");
        Process mk = new ProcessBuilder(ffmpeg, "-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i",
                "color=c=0x808080:s=640x360:r=30,noise=alls=4:allf=t[bg];color=c=0x202020:s=24x60:r=30[fg];[bg][fg]overlay=x='if(lt(t,6),-50,(t-6)*60)':y=200:shortest=1",
                "-t", "16", "-c:v", "libopenh264", "-b:v", "1000k", "-g", "60", "-f", "h264", h264.toString()).redirectErrorStream(true).start();
        String said = new String(mk.getInputStream().readAllBytes());
        mk.waitFor();
        assertTrue(Files.exists(h264) && Files.size(h264) > 10_000, said);
        List<AnnexB.AccessUnit> aus = new ArrayList<>();
        AnnexB cut = new AnnexB(null, 4 << 20, aus::add);
        byte[] all = Files.readAllBytes(h264);
        cut.feed(all, 0, all.length);
        cut.flush();

        boolean[] disarmed = {true};
        ParkHost host = new ParkHost(dir);
        host.fc = fc(disarmed);
        RtspSource camera = RtspSource.external(au -> {});
        try (DatagramSocket pc = new DatagramSocket(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0)); FakePiPort port = new FakePiPort()) {
            pc.setSoTimeout(200);
            Overwatch o = new Overwatch(ParkSendersTest.env(camera, (InetSocketAddress) pc.getLocalSocketAddress(), port, ffmpeg), new Aim(),
                    CommandRunner.SYSTEM);
            port.target = o::onPacket;
            o.start(host);
            boolean[] run = {true};
            Thread tick = new Thread(() -> {
                while (run[0]) {
                    o.tick(System.nanoTime() / 1_000_000L);
                    LockSupport.parkNanos(200_000_000L);
                }
            }, "owTick");
            tick.setDaemon(true);
            try {
                assertTrue(o.begin(4242, 3, 0, 10, System.nanoTime() / 1_000_000L));
                tick.start();
                Thread feed = new Thread(() -> {
                    long next = System.nanoTime();
                    for (AnnexB.AccessUnit a : aus) {
                        camera.offer(a);
                        next += 33_333_333L;
                        long w = next - System.nanoTime();
                        if (w > 0) LockSupport.parkNanos(w);
                    }
                }, "yardCamera");
                feed.setDaemon(true);
                feed.start();
                // the PC: wait for the ALERT
                OverwatchProtocol.Alert alert = null;
                List<String> seen = new ArrayList<>();
                long until = System.currentTimeMillis() + 60_000; // the detection's own pace: the walker appears at 6 s
                byte[] buf = new byte[2048];
                while (alert == null && System.currentTimeMillis() < until) {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    try {
                        pc.receive(p);
                    } catch (java.net.SocketTimeoutException e) {
                        continue;
                    }
                    seen.add(String.format("0x%02X", buf[0]));
                    if (buf[0] == OverwatchProtocol.ALERT) alert = OverwatchProtocol.readAlert(buf, p.getLength());
                }
                assertNotNull(alert, "an ALERT (pictures analysed " + o.picturesSeen() + ", packets " + seen + ", log " + host.log + ")");
                assertEquals(4242, alert.token);
                assertEquals("RoverAlpha", alert.name);
                System.out.println("overwatch: ALERT event " + alert.event + " after " + o.picturesSeen() + " analysis pictures, box x " + alert.x);
                // where the rover's overwatch socket is: the ALERT's sender
                DatagramPacket again = new DatagramPacket(buf, buf.length);
                long t2 = System.currentTimeMillis() + 3000;
                InetSocketAddress from = null;
                while (from == null && System.currentTimeMillis() < t2) {
                    try {
                        pc.receive(again);
                        if (buf[0] == OverwatchProtocol.ALERT) from = (InetSocketAddress) again.getSocketAddress();
                    } catch (java.net.SocketTimeoutException ignored) {
                        // resent every second
                    }
                }
                assertNotNull(from, "resent until acknowledged");
                byte[] ack = OverwatchProtocol.command(4242, alert.event, OverwatchProtocol.CMD_ACK);
                pc.send(new DatagramPacket(ack, ack.length, from));
                Thread.sleep(1500);
                byte[] connect = OverwatchProtocol.command(4242, alert.event, OverwatchProtocol.CMD_CONNECT);
                pc.send(new DatagramPacket(connect, connect.length, from));
                waitFor(() -> !o.running(), 3000, "the PC's CONNECT ends the watch");
                // the clip's INFO, then the chunks
                OverwatchProtocol.ClipInfo info = null;
                long t3 = System.currentTimeMillis() + 60_000; // INFO every 5 s once ffmpeg made the MP4
                while (info == null && System.currentTimeMillis() < t3) {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    try {
                        pc.receive(p);
                    } catch (java.net.SocketTimeoutException e) {
                        continue;
                    }
                    if (buf[0] == OverwatchProtocol.CLIP && OverwatchProtocol.clipType(buf, p.getLength()) == OverwatchProtocol.CLIP_INFO) {
                        info = OverwatchProtocol.readClipInfo(buf, p.getLength());
                    }
                }
                assertNotNull(info, "the clip's INFO (" + host.log + ")");
                assertTrue(info.durationMs >= 2000, "the pre-roll and the event: " + info.durationMs + " ms");
                ByteArrayOutputStream got = new ByteArrayOutputStream();
                pc.setSoTimeout(3000); // a busy PC: the chunks come when the worker gets its turn
                while (got.size() < info.size) {
                    int count = 32;
                    byte[] get = OverwatchProtocol.command(4242, info.event, OverwatchProtocol.CMD_CLIP_GET, got.size(), count);
                    pc.send(new DatagramPacket(get, get.length, from));
                    int before = got.size();
                    for (int i = 0; i < count && got.size() < info.size; i++) {
                        DatagramPacket p = new DatagramPacket(buf, buf.length);
                        try {
                            pc.receive(p);
                        } catch (java.net.SocketTimeoutException e) {
                            break;
                        }
                        if (buf[0] != OverwatchProtocol.CLIP || OverwatchProtocol.clipType(buf, p.getLength()) != OverwatchProtocol.CLIP_CHUNK) continue;
                        long off = OverwatchProtocol.chunkOffset(buf);
                        if (off != got.size()) continue;
                        int head = p.getLength() - (int) Math.min(OverwatchProtocol.FRAGMENT, info.size - off);
                        got.write(buf, head, p.getLength() - head);
                    }
                    assertTrue(got.size() > before, "chunks come");
                }
                byte[] clip = got.toByteArray();
                assertArrayEquals(info.sha256, MessageDigest.getInstance("SHA-256").digest(clip), "the clip whole");
                Path mp4 = dir.resolve("got.mp4");
                Files.write(mp4, clip);
                Process probe = new ProcessBuilder(ffmpeg, "-hide_banner", "-v", "error", "-i", mp4.toString(), "-f", "null", "-")
                        .redirectErrorStream(true).start();
                String err = new String(probe.getInputStream().readAllBytes());
                assertEquals(0, probe.waitFor(), "a playable MP4: " + err);
                System.out.println("overwatch: clip " + info.size / 1024 + " KB, " + info.durationMs + " ms, " + info.width + "x" + info.height);
                byte[] done = OverwatchProtocol.clipDone(4242, info.event, true, info.startedAt);
                pc.send(new DatagramPacket(done, done.length, from));
                waitFor(() -> String.join("\n", host.log).contains("the PC has the clip"), 3000, "the clip let go");
            } finally {
                run[0] = false;
                o.close();
            }
        }
    }
}
