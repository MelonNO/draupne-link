package de.droiddrone.pc.map;

import com.sun.net.httpserver.HttpServer;
import de.droiddrone.pc.NetBudget;
import de.droiddrone.pc.Outside;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 2026-11-24, the pilot ("is it not better to slow it down instead of stopping entirely"): while a drone here may fly
 * the map's tiles, the height tiles and the height lookups come slowly under the PC's budget - not refused as since
 * 1.0.49. A local server stands in for the web (nothing leaves the PC).
 */
class SlowedNetworkTest {
    @TempDir
    Path dir;
    private HttpServer server;
    private final AtomicInteger tileAsks = new AtomicInteger(), heightAsks = new AtomicInteger();
    private byte[] png;

    @BeforeEach
    void serve() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB), "png", out);
        png = out.toByteArray();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/tile", ex -> {
            tileAsks.incrementAndGet();
            ex.getResponseHeaders().add("Content-Type", "image/png");
            ex.sendResponseHeaders(200, png.length);
            ex.getResponseBody().write(png);
            ex.close();
        });
        server.createContext("/height", ex -> {
            heightAsks.incrementAndGet();
            byte[] b = "{\"z\": 251.5}".getBytes();
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        Outside.use(new Outside.Doors() {
            @Override
            public String url(String url) {
                // the height services (Kartverket, Open-Meteo); every picture tile (the Terrarium ones too) to /tile
                return url.contains("ws.geonorge") || url.contains("open-meteo") ? base + "/height" : base + "/tile";
            }
        });
    }

    @AfterEach
    void stop() {
        Outside.use(null);
        server.stop(0);
    }

    @Test
    void aTileWhileFlyingComesSlowlyNotRefused() {
        TileCache c = new TileCache(dir, "test", true, false, () -> true); // network on, a drone may fly
        c.budget = new NetBudget();
        c.slowedTurnMs = 200;
        AtomicInteger ready = new AtomicInteger();
        assertNull(c.get(TileSource.KARTVERKET_TOPO, 10, 3, 4, ready::incrementAndGet));
        c.load(c.takeNext());
        assertEquals(1, ready.get(), "it came");
        assertEquals(1, tileAsks.get(), "fetched, slowly - not refused as before");
        assertNotNull(c.get(TileSource.KARTVERKET_TOPO, 10, 3, 4, () -> { }));
        assertTrue(c.isHeld(), "the map still says it is slowed");
    }

    @Test
    void aTileWithNoTurnInTheBudgetWaitsAndIsAskedAgainLater() {
        TileCache c = new TileCache(dir, "test", true, false, () -> true);
        c.budget = new NetBudget();
        c.slowedTurnMs = 100;
        NetBudget.Permit hog = c.budget.tryTake(true, 1024); // another request is out
        c.get(TileSource.KARTVERKET_TOPO, 10, 5, 5, () -> { });
        c.load(c.takeNext());
        assertEquals(0, tileAsks.get(), "no turn in time: nothing asked of the server");
        assertNull(c.get(TileSource.KARTVERKET_TOPO, 10, 5, 5, () -> { }), "not there yet");
        hog.close();
    }

    @Test
    void theTerrainsFetchNowWhileFlyingComesSlowlyToo() {
        TileCache c = new TileCache(dir, "test", true, false, () -> true);
        c.budget = new NetBudget();
        // 2026-11-25 (test day, AG-UI): a tile bigger than the burst - the plain one (a few hundred bytes) was paid
        // back by the budget's refill within milliseconds, and under load the check below came too late (flaky)
        java.util.Random r = new java.util.Random(7);
        BufferedImage noise = new BufferedImage(256, 256, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 256; y++) for (int x = 0; x < 256; x++) noise.setRGB(x, y, r.nextInt(0x1000000));
        ByteArrayOutputStream big = new ByteArrayOutputStream();
        assertDoesNotThrow(() -> ImageIO.write(noise, "png", big));
        png = big.toByteArray();
        assertTrue(png.length > NetBudget.BURST_BYTES, "bigger than a burst: " + png.length);
        assertNotNull(c.fetchNow("terrarium", "https://s3.amazonaws.com/elevation-tiles-prod/terrarium/12/2162/1100.png", 12, 2162, 1100));
        assertEquals(1, tileAsks.get());
        assertTrue(c.budget.tokensNow() < NetBudget.BURST_BYTES, "it took its share of the budget");
    }

    @Test
    void notFlyingTheBudgetIsNotInTheWay() {
        TileCache c = new TileCache(dir, "test", true, false, () -> false);
        c.budget = new NetBudget();
        NetBudget.Permit hog = c.budget.tryTake(true, 1024); // would stop a slowed one
        c.get(TileSource.KARTVERKET_TOPO, 10, 6, 6, () -> { });
        c.load(c.takeNext());
        assertEquals(1, tileAsks.get(), "landed: at once");
        hog.close();
    }

    @Test
    void anAreaDownloadStillWaitsWhileFlying() throws Exception {
        boolean[] held = {true};
        TileCache c = new TileCache(dir, "test", true, false, () -> held[0]);
        TileCache.Download d = c.download(TileSource.KARTVERKET_TOPO, 3, 3, 59.910, 59.918, 10.745, 10.760);
        Thread.sleep(400);
        assertEquals(0, d.done());
        assertTrue(d.isHeldForFlight(), "the heavy ones wait for the landing, as before");
        assertEquals(0, tileAsks.get());
        d.cancel();
    }

    @Test
    void heightsWhileFlyingAreLookedUpSlowly() throws Exception {
        Elevation e = new Elevation("test", true, () -> true);
        e.budget = new NetBudget();
        e.slowedTurnMs = 2000;
        assertEquals(251.5, e.heightNow(61.18, 11.37), 0.01, "looked up - before, none while a drone may fly");
        assertEquals(1, heightAsks.get());
        // no turn in time (another request out): not known now, asked again later
        NetBudget.Permit hog = e.budget.tryTake(true, 1024);
        e.slowedTurnMs = 100;
        assertNull(e.heightNow(61.30, 11.50));
        assertEquals(1, heightAsks.get(), "nothing asked without a turn");
        hog.close();
    }
}
