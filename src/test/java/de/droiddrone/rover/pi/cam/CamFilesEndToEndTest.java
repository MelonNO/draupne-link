package de.droiddrone.rover.pi.cam;

import de.droiddrone.pc.rover.RoverLinkPort;
import de.droiddrone.pc.rover.cam.RoverCamFiles;
import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The card's files from the PC's side to the Pi's and back (round 2), the link made up: a list page, then a photo
 * downloaded in pieces - with every seventh piece lost on the way, asked again until the file is whole.
 */
class CamFilesEndToEndTest {
    @TempDir
    Path dir;

    private final AtomicLong now = new AtomicLong(1000);
    private FakeCamHost host;
    private final List<byte[]> toPi = new ArrayList<>();
    private int sentToPc;

    private final RoverLinkPort port = new RoverLinkPort() {
        @Override
        public boolean send(byte id, byte[] payload) {
            if (id == RoverWire.ROVER_CAM) toPi.add(payload);
            return true;
        }

        @Override
        public boolean stop() {
            return true;
        }

        @Override
        public boolean go() {
            return true;
        }

        @Override
        public int mode() {
            return -1;
        }

        @Override
        public boolean isGroundVehicle() {
            return true;
        }
    };

    /** Everything on the way, both ways; every lossEvery-th piece to the PC lost (0: none). */
    private void pump(RoverCamFiles pc, int lossEvery) {
        for (int round = 0; round < 50 && (!toPi.isEmpty() || !host.toPilot.isEmpty()); round++) {
            List<byte[]> asks = new ArrayList<>(toPi);
            toPi.clear();
            for (byte[] a : asks) host.handlers.get(RoverWire.ROVER_CAM).handle(a, 0, a.length);
            List<byte[]> back = new ArrayList<>(host.toPilot);
            host.toPilot.clear();
            for (byte[] b : back) {
                sentToPc++;
                if (lossEvery > 0 && sentToPc % lossEvery == 0) continue;
                pc.onPacket(java.util.Arrays.copyOfRange(b, 1, b.length));
            }
        }
    }

    @Test
    void aPhotoArrivesWholeThroughLostPieces() throws Exception {
        host = new FakeCamHost(dir);
        byte[] photo = new byte[45_678];
        new java.util.Random(4).nextBytes(photo);
        Map<String, byte[]> server = new HashMap<>();
        String base = "http://192.0.2.25:82/cgi-bin/media.cgi/api/v1/";
        server.put(base + "getmediacount?media_type=0&path=", "{\"code\":200,\"data\":{\"media_type\":0,\"count\":1,\"path\":\"\"},\"success\":true}".getBytes(StandardCharsets.UTF_8));
        server.put(base + "getmedialist?media_type=0&path=&start=0&count=20", ("{\"code\":200,\"data\":{\"media_type\":0,\"path\":\"\",\"list\":["
                + "{\"name\":\"IMG_0001.jpg\",\"url\":\"http://192.168.144.25:82/photo/IMG_0001.jpg\"}]},\"success\":true}").getBytes(StandardCharsets.UTF_8));
        server.put("http://192.0.2.25:82/photo/IMG_0001.jpg", photo);
        CamPart part = new CamPart(null, "rtsp://192.0.2.25:8554/main.264", now::get, (url, max) -> {
            byte[] b = server.get(url);
            if (b == null) throw new IOException("HTTP 404");
            return b;
        });
        part.start(host);
        RoverCamFiles pc = new RoverCamFiles(port, now::get);
        pc.askList(RoverCamWire.MEDIA_PHOTO, 0);
        pump(pc, 0);
        assertEquals(List.of("IMG_0001.jpg"), pc.names());
        assertEquals(1, pc.listTotal());
        assertNull(pc.listWords());
        Path target = RoverCamFiles.targetFor(dir.resolve("downloads"), "IMG_0001.jpg");
        pc.download(RoverCamWire.MEDIA_PHOTO, 0, "IMG_0001.jpg", target);
        for (int i = 0; i < 400 && !pc.done(); i++) {
            pump(pc, 7);
            now.addAndGet(RoverCamFiles.RETRY_MS);
            pc.service();
        }
        assertTrue(pc.done(), pc.downloadWords());
        assertArrayEquals(photo, Files.readAllBytes(target));
        assertEquals("IMG_0001.jpg SAVED", pc.downloadWords());
    }

    @Test
    void aNameFromTheCameraIsMadeSafeForThisPc() {
        Path folder = dir.resolve("d");
        assertEquals(folder.resolve("a_b_c.jpg"), RoverCamFiles.targetFor(folder, "a/b" + '\\' + "c.jpg"));
        assertEquals(folder.resolve("file"), RoverCamFiles.targetFor(folder, ".."));
        assertEquals(folder.resolve("file"), RoverCamFiles.targetFor(folder, null));
    }
}
