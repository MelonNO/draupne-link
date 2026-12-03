package de.droiddrone.rover.pi.park;

import de.droiddrone.common.OverwatchProtocol;
import de.droiddrone.rover.pi.health.CommandRunner;
import de.droiddrone.rover.pi.video.RtspSource;
import de.droiddrone.testing.Waits;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Round 11 (O1: the rover's alert card stayed empty until a clip came - minutes, with something that keeps moving):
 * the rover now sends the moment of the alert as the event's picture (the phone's pre-roll unit, which the PC's card
 * shows until a live picture comes), once the PC has the alert, and again when it asks (CMD_PREROLL). DEMO's cart on
 * made-up time; the bundled ffmpeg makes the JPEG, as on the Pi.
 */
class OverwatchAlertPictureTest {
    final List<byte[]> sent = new CopyOnWriteArrayList<>();

    @Test
    void theAlertsPictureComesOnceThePcHasTheAlert(@TempDir Path dir) throws Exception {
        String ffmpeg;
        try {
            ffmpeg = org.bytedeco.javacpp.Loader.load(org.bytedeco.ffmpeg.ffmpeg.class);
        } catch (Throwable e) {
            ffmpeg = null;
        }
        assumeTrue(ffmpeg != null, "no bundled ffmpeg");
        ParkHost host = new ParkHost(dir);
        host.fc = OverwatchTest.fc(new boolean[]{true});
        InetSocketAddress pc = new InetSocketAddress(InetAddress.getLoopbackAddress(), 9);
        String ff = ffmpeg;
        Overwatch o = new Overwatch(new Overwatch.Env() {
            @Override public InetSocketAddress pilot() { return pc; }
            @Override public double[] position() { return new double[]{59.91, 10.75}; }
            @Override public String name() { return "RoverYankee"; }
            @Override public RtspSource camera() { return RtspSource.external(au -> {}); }
            @Override public String ffmpeg() { return ff; }
            @Override public boolean sendTo(InetSocketAddress to, byte[] p) {
                sent.add(p.clone());
                return true;
            }
        }, new OverwatchTest.Aim(), CommandRunner.SYSTEM);
        o.start(host);
        try {
            assertTrue(o.begin(0x5eed1106, 2, 0, de.droiddrone.common.SleepCheck.ALWAYS, 0));
            OverwatchProtocol.Alert alert = null;
            for (long t = 0; t < 60_000 && alert == null; t += 250) {
                o.picture(OverwatchSameMotionTest.demoPicture(t, -1), OverwatchSameMotionTest.W, OverwatchSameMotionTest.H, t);
                for (byte[] p : sent) if (p[0] == OverwatchProtocol.ALERT) alert = OverwatchProtocol.readAlert(p, p.length);
            }
            assertNotNull(alert, "the cart's alert");
            Thread.sleep(1500); // the picture is made meanwhile: nothing goes before the PC has the alert
            assertTrue(units().isEmpty(), "no picture before the PC's ACK");
            byte[] ack = OverwatchProtocol.command(alert.token, alert.event, OverwatchProtocol.CMD_ACK);
            o.onCommand(OverwatchProtocol.readCommand(ack, ack.length));
            Waits.waitFor(() -> !units().isEmpty(), 10_000, "the alert's picture", host.log);
            BufferedImage img = picture(units(), alert.event);
            assertEquals(OverwatchSameMotionTest.W, img.getWidth());
            assertEquals(OverwatchSameMotionTest.H, img.getHeight());
            int before = units().size();
            o.onCommand(OverwatchProtocol.readCommand(ack, ack.length));
            assertEquals(before, units().size(), "once a PC has it, not with every ACK");
            byte[] again = OverwatchProtocol.command(alert.token, alert.event, OverwatchProtocol.CMD_PREROLL);
            o.onCommand(OverwatchProtocol.readCommand(again, again.length));
            assertTrue(units().size() > before, "again when the PC asks for it");
        } finally {
            o.close();
        }
    }

    /** The pre-roll fragments sent. */
    List<OverwatchProtocol.Fragment> units() {
        List<OverwatchProtocol.Fragment> out = new java.util.ArrayList<>();
        for (byte[] p : sent) {
            if (p[0] != OverwatchProtocol.PREVIEW) continue;
            OverwatchProtocol.Fragment f = OverwatchProtocol.readFragment(p, p.length);
            if (f != null && f.type == OverwatchProtocol.UNIT_PREROLL) out.add(f);
        }
        return out;
    }

    /** The first unit's fragments put together: [capturedAt i64][jpeg] -> the picture. */
    static BufferedImage picture(List<OverwatchProtocol.Fragment> fs, int event) throws Exception {
        int unit = fs.get(0).unit;
        byte[] all = new byte[(int) fs.get(0).total];
        int got = 0;
        for (OverwatchProtocol.Fragment f : fs) {
            if (f.unit != unit) continue;
            assertEquals(event, f.event);
            System.arraycopy(f.data, f.dataOffset, all, (int) f.offset, f.dataLength);
            got += f.dataLength;
        }
        assertEquals(all.length, got, "the whole unit");
        long at = 0;
        for (int i = 0; i < 8; i++) at = (at << 8) | (all[i] & 0xff);
        assertTrue(Math.abs(System.currentTimeMillis() - at) < 60_000, "its time: the alert's");
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(all, 8, all.length - 8));
        assertNotNull(img, "a JPEG the PC reads");
        return img;
    }
}
