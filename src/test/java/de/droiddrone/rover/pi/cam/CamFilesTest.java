package de.droiddrone.rover.pi.cam;

import de.droiddrone.rover.RoverCamWire;
import de.droiddrone.rover.RoverWire;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/** The card's files through the Pi (round 2): a list page, then a file in pieces, from a made-up camera web server. */
class CamFilesTest {
    @TempDir
    Path dir;

    private final AtomicLong now = new AtomicLong(1000);
    private final Map<String, byte[]> server = new HashMap<>();
    private final List<String> asked = new ArrayList<>();
    private FakeCamHost host;

    private CamPart make(String camera) {
        host = new FakeCamHost(dir);
        CamPart part = new CamPart(null, camera, now::get, (url, max) -> {
            asked.add(url);
            byte[] b = server.get(url);
            if (b == null) throw new IOException("HTTP 404");
            if (b.length > max) throw new SiyiMedia.TooBig(b.length + " bytes");
            return b;
        });
        part.start(host);
        return part;
    }

    private void ask(byte[] payload) {
        host.handlers.get(RoverWire.ROVER_CAM).handle(payload, 0, payload.length);
    }

    private List<RoverCamWire.Data> pieces() {
        List<RoverCamWire.Data> out = new ArrayList<>();
        for (byte[] p : host.toPilot) {
            RoverCamWire.Data d = RoverCamWire.Data.decode(p, 1, p.length - 1);
            if (d != null) out.add(d);
        }
        return out;
    }

    private RoverCamWire.ListReply lastList() {
        RoverCamWire.ListReply r = null;
        for (byte[] p : host.toPilot) {
            RoverCamWire.ListReply l = RoverCamWire.ListReply.decode(p, 1, p.length - 1);
            if (l != null) r = l;
        }
        return r;
    }

    private void serveTwoPhotos(byte[] second) {
        String base = "http://192.0.2.25:82/cgi-bin/media.cgi/api/v1/";
        server.put(base + "getmediacount?media_type=0&path=", "{\"code\":200,\"data\":{\"media_type\":0,\"count\":2,\"path\":\"\"},\"success\":true}".getBytes(StandardCharsets.UTF_8));
        server.put(base + "getmedialist?media_type=0&path=&start=0&count=20", ("{\"code\":200,\"data\":{\"media_type\":0,\"path\":\"\",\"list\":["
                + "{\"name\":\"IMG_0001.jpg\",\"url\":\"http://192.168.144.25:82/photo/IMG_0001.jpg\"},"
                + "{\"name\":\"IMG_0002.jpg\",\"url\":\"http://192.168.144.25:82/photo/IMG_0002.jpg\"}]},\"success\":true}").getBytes(StandardCharsets.UTF_8));
        server.put("http://192.0.2.25:82/photo/IMG_0002.jpg", second);
    }

    @Test
    void aListPageThenAFileInPieces() {
        make("rtsp://192.0.2.25:8554/main.264");
        byte[] photo = new byte[2500];
        for (int i = 0; i < photo.length; i++) photo[i] = (byte) (i * 7);
        serveTwoPhotos(photo);
        ask(new RoverCamWire.ListAsk(5, RoverCamWire.MEDIA_PHOTO, 0, 20).encode());
        RoverCamWire.ListReply l = lastList();
        assertNotNull(l);
        assertEquals(5, l.req());
        assertEquals(RoverCamWire.FILE_OK, l.result());
        assertEquals(2, l.total());
        assertEquals(List.of("IMG_0001.jpg", "IMG_0002.jpg"), l.names());
        ask(new RoverCamWire.FetchAsk(6, RoverCamWire.MEDIA_PHOTO, 1, 0, 8).encode());
        assertEquals(RoverCamWire.FILE_LOADING, pieces().get(0).result(), "first it comes from the camera");
        assertTrue(asked.contains("http://192.0.2.25:82/photo/IMG_0002.jpg"), "fetched with the camera's address put in");
        host.toPilot.clear();
        ask(new RoverCamWire.FetchAsk(7, RoverCamWire.MEDIA_PHOTO, 1, 0, 8).encode());
        List<RoverCamWire.Data> d = pieces();
        assertEquals(3, d.size(), "2500 bytes: three pieces");
        byte[] got = new byte[2500];
        for (RoverCamWire.Data x : d) {
            assertEquals(RoverCamWire.FILE_OK, x.result());
            assertEquals(2500, x.size());
            System.arraycopy(x.bytes(), 0, got, (int) x.offset(), x.bytes().length);
        }
        assertArrayEquals(photo, got);
        host.toPilot.clear();
        ask(new RoverCamWire.FetchAsk(8, RoverCamWire.MEDIA_PHOTO, 1, 2000, 8).encode());
        assertEquals(1, pieces().size(), "from 2000: the last 500");
        assertEquals(500, pieces().get(0).bytes().length);
    }

    @Test
    void whatCannotBeHadIsSaid() {
        make("rtsp://192.0.2.25:8554/main.264");
        serveTwoPhotos(new byte[RoverCamWire.FILE_MAX_BYTES + 1]);
        ask(new RoverCamWire.FetchAsk(1, RoverCamWire.MEDIA_PHOTO, 1, 0, 1).encode());
        assertEquals(RoverCamWire.FILE_NOT_FOUND, pieces().get(0).result(), "not in a list read yet");
        ask(new RoverCamWire.ListAsk(2, RoverCamWire.MEDIA_PHOTO, 0, 20).encode());
        host.toPilot.clear();
        ask(new RoverCamWire.FetchAsk(3, RoverCamWire.MEDIA_PHOTO, 1, 0, 1).encode());
        ask(new RoverCamWire.FetchAsk(4, RoverCamWire.MEDIA_PHOTO, 1, 0, 1).encode());
        assertEquals(RoverCamWire.FILE_TOO_BIG, pieces().get(1).result());
        host.toPilot.clear();
        ask(new RoverCamWire.FetchAsk(5, RoverCamWire.MEDIA_PHOTO, 0, 0, 1).encode()); // IMG_0001: the server has none
        ask(new RoverCamWire.FetchAsk(6, RoverCamWire.MEDIA_PHOTO, 0, 0, 1).encode());
        assertEquals(RoverCamWire.FILE_CAMERA_FAILED, pieces().get(1).result());
        host.toPilot.clear();
        ask(new RoverCamWire.ListAsk(7, RoverCamWire.MEDIA_VIDEO, 0, 20).encode());
        assertEquals(RoverCamWire.FILE_CAMERA_FAILED, lastList().result(), "the server said no");
        host.toPilot.clear();
        ask(new RoverCamWire.ListAsk(8, 7, 0, 20).encode());
        assertEquals(RoverCamWire.FILE_BAD, lastList().result());
    }

    @Test
    void noCameraAddressNoFiles() {
        make(null);
        ask(new RoverCamWire.ListAsk(1, RoverCamWire.MEDIA_PHOTO, 0, 20).encode());
        assertEquals(RoverCamWire.FILE_NO_CAMERA, lastList().result());
        ask(new RoverCamWire.FetchAsk(2, RoverCamWire.MEDIA_PHOTO, 0, 0, 1).encode());
        assertEquals(RoverCamWire.FILE_NO_CAMERA, pieces().get(0).result());
        assertTrue(asked.isEmpty());
    }

    @Test
    void aFileNobodyWantsLeavesMemory() {
        CamPart part = make("rtsp://192.0.2.25:8554/main.264");
        serveTwoPhotos(new byte[1500]);
        ask(new RoverCamWire.ListAsk(1, RoverCamWire.MEDIA_PHOTO, 0, 20).encode());
        ask(new RoverCamWire.FetchAsk(2, RoverCamWire.MEDIA_PHOTO, 1, 0, 1).encode());
        ask(new RoverCamWire.FetchAsk(3, RoverCamWire.MEDIA_PHOTO, 1, 0, 1).encode());
        assertEquals(RoverCamWire.FILE_OK, pieces().get(pieces().size() - 1).result());
        part.tick(now.addAndGet(CamFiles.KEEP_MS + 1));
        host.toPilot.clear();
        ask(new RoverCamWire.FetchAsk(4, RoverCamWire.MEDIA_PHOTO, 1, 0, 1).encode());
        assertEquals(RoverCamWire.FILE_LOADING, pieces().get(0).result(), "fetched again");
    }

    @Test
    void theWireRoundTrips() {
        RoverCamWire.ListReply r = new RoverCamWire.ListReply(9, 0, 1, 300, 40, List.of("a.mp4", "b é.mp4"));
        byte[] p = r.encode();
        assertEquals(r, RoverCamWire.ListReply.decode(p, 0, p.length));
        RoverCamWire.FetchAsk f = new RoverCamWire.FetchAsk(1, 1, 3, 4_000_000_000L, 32);
        p = f.encode();
        assertEquals(f, RoverCamWire.FetchAsk.decode(p, 0, p.length));
        RoverCamWire.Data d = new RoverCamWire.Data(1, 0, 1, 3, 5000, 1000, new byte[]{1, 2, 3});
        p = d.encode();
        RoverCamWire.Data back = RoverCamWire.Data.decode(p, 0, p.length);
        assertEquals(5000, back.size());
        assertArrayEquals(new byte[]{1, 2, 3}, back.bytes());
        assertNull(RoverCamWire.Data.decode(new RoverCamWire.ListAsk(1, 0, 0, 5).encode(), 0, 8), "another kind");
        RoverCamWire.State s = new RoverCamWire.State();
        s.flags = 255;
        s.flags2 = 3;
        s.recordS = 83;
        s.images = 4;
        s.yawReachDeg = 135;
        RoverCamWire.State t = RoverCamWire.State.decode(s.encode());
        assertEquals(255, t.flags);
        assertEquals(3, t.flags2);
        assertEquals(83, t.recordS);
        assertEquals(4, t.images);
        assertEquals(135, t.yawReachDeg);
        assertEquals(RoverCamWire.RESULT_NONE, t.photoResult);
    }
}
