package de.droiddrone.rover.pi.cam;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The SIYI web server's answers as SIYI's ZR10 manual v1.7 (p.69-75) prints them, and a made-up server on loopback. */
class SiyiMediaTest {
    @Test
    void theManualsSamples() throws IOException {
        assertEquals(12, SiyiMedia.count("{\"code\":200,\"data\":{\"media_type\":1,\"count\":12,\"path\":\"\"},\"success\":true}"));
        List<SiyiMedia.Entry> l = SiyiMedia.list("{\"code\":200,\"data\":{\"media_type\":0,\"path\":\"\",\"list\":"
                + "[{\"name\":\"aa.jpg\",\"url\":\"http://xxx/yyy/aa.jpg\"},{\"name\":\"b \\\"2\\\".jpg\",\"url\":\"http://xxx/yyy/b.jpg\"}]},\"success\":true}");
        assertEquals(2, l.size());
        assertEquals("aa.jpg", l.get(0).name());
        assertEquals("http://xxx/yyy/aa.jpg", l.get(0).url());
        assertEquals("b \"2\".jpg", l.get(1).name());
        IOException e = assertThrows(IOException.class, () -> SiyiMedia.list("{\"code\":400,\"message\":\"path not exist\",\"success\":false}"));
        assertTrue(e.getMessage().contains("path not exist"), "the camera's own word: " + e.getMessage());
        assertThrows(IOException.class, () -> SiyiMedia.count("<html>404</html>"));
        assertTrue(SiyiMedia.list("{\"code\":200,\"data\":{\"media_type\":0,\"path\":\"\",\"list\":[]},\"success\":true}").isEmpty());
    }

    @Test
    void addressesAndUrls() {
        assertEquals("192.0.2.25", SiyiMedia.hostOf("rtsp://192.0.2.25:8554/main.264"));
        assertNull(SiyiMedia.hostOf(null));
        assertNull(SiyiMedia.hostOf("  "));
        assertEquals("http://192.0.2.25:82/cgi-bin/media.cgi/api/v1/getmedialist?media_type=1&path=&start=20&count=20",
                SiyiMedia.listUrl("192.0.2.25", 1, 20, 20), "media_type first");
        assertEquals("http://192.0.2.25:82/cgi-bin/media.cgi/api/v1/getmediacount?media_type=0&path=", SiyiMedia.countUrl("192.0.2.25", 0));
        assertEquals("http://192.0.2.25:82/photo/101SIYI_IMG/a.jpg", SiyiMedia.fixUrl("http://192.168.144.25:82/photo/101SIYI_IMG/a.jpg", "192.0.2.25"),
                "the camera's address put in, as ArduPilot's tool does");
        assertEquals("http://192.0.2.25/yyy/aa.jpg", SiyiMedia.fixUrl("http://xxx/yyy/aa.jpg", "192.0.2.25"));
        assertEquals("http://192.0.2.25:82/photo/a.jpg", SiyiMedia.fixUrl("/photo/a.jpg", "192.0.2.25"));
        assertNull(SiyiMedia.fixUrl("", "192.0.2.25"));
    }

    @Test
    void theRealClientAgainstAMadeUpServer() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        byte[] photo = new byte[5000];
        for (int i = 0; i < photo.length; i++) photo[i] = (byte) i;
        server.createContext("/photo.jpg", x -> {
            x.sendResponseHeaders(200, photo.length);
            try (OutputStream o = x.getResponseBody()) {
                o.write(photo);
            }
        });
        server.createContext("/bad", x -> {
            byte[] b = "{\"code\":400,\"message\":\"Invalid media type\",\"success\":false}".getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(400, b.length);
            try (OutputStream o = x.getResponseBody()) {
                o.write(b);
            }
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            assertArrayEquals(photo, SiyiMedia.HTTP.get(base + "/photo.jpg", 10_000));
            assertThrows(SiyiMedia.TooBig.class, () -> SiyiMedia.HTTP.get(base + "/photo.jpg", 4000), "its length says too big");
            IOException e = assertThrows(IOException.class, () -> SiyiMedia.HTTP.get(base + "/bad", 10_000));
            assertTrue(e.getMessage().contains("400"));
        } finally {
            server.stop(0);
        }
    }
}
