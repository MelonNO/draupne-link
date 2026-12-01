package de.droiddrone.pc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 2026-11-24, the pilot: "is it not better to slow it down instead of stopping entirely" - the background's budget. */
class NetBudgetTest {
    private final long[] now = {1_000};
    private final NetBudget b = new NetBudget(() -> now[0]);

    @Test
    void notSlowedItIsNotInTheWayAtAll() {
        java.util.List<NetBudget.Permit> out = new java.util.ArrayList<>();
        for (int i = 0; i < 100; i++) {
            NetBudget.Permit p = b.tryTake(false, 200_000);
            assertNotNull(p, "every request, at once, however big");
            out.add(p);
        }
        out.forEach(NetBudget.Permit::close);
    }

    @Test
    void slowedOneRequestAtATime() {
        NetBudget.Permit first = b.tryTake(true, 10_000);
        assertNotNull(first);
        assertNull(b.tryTake(true, 10_000), "never two at once");
        first.close();
        assertNotNull(b.tryTake(true, 10_000), "the next once the first is over");
    }

    @Test
    void slowedItKeepsToItsBytesPerSecond() {
        int tile = 24 * 1024, taken = 0;
        for (NetBudget.Permit p; (p = b.tryTake(true, tile)) != null; taken++) {
            p.used(tile);
            p.close();
        }
        assertEquals(NetBudget.BURST_BYTES / tile, taken, "a burst first");
        now[0] += 500; // half a second: 16 KB back, not a tile's worth
        assertNull(b.tryTake(true, tile));
        now[0] += 250; // 24 KB back
        NetBudget.Permit p = b.tryTake(true, tile);
        assertNotNull(p, "then about one tile per " + (1000L * tile / NetBudget.BYTES_PER_S) + " ms");
        p.close();
        // over a minute it never gives more than its rate (and the one burst)
        long bytes = 0;
        for (int s = 0; s < 600; s++) {
            now[0] += 100;
            NetBudget.Permit q = b.tryTake(true, tile);
            if (q != null) {
                q.used(tile);
                q.close();
                bytes += tile;
            }
        }
        assertTrue(bytes <= 60L * NetBudget.BYTES_PER_S + tile, "at most its rate: " + bytes);
        assertTrue(bytes >= 55L * NetBudget.BYTES_PER_S, "and it is used: " + bytes);
    }

    @Test
    void anAnswerBiggerThanGuessedMakesTheNextWaitLonger() {
        NetBudget.Permit p = b.tryTake(true, 1024);
        p.used(NetBudget.BURST_BYTES + 32 * 1024); // a height tile of 128 KB, guessed 1 KB
        p.close();
        assertTrue(b.tokensNow() < 0, "in debt: " + b.tokensNow());
        assertNull(b.tryTake(true, 1024));
        now[0] += 1100;
        assertNotNull(b.tryTake(true, 1024), "paid off after about a second");
    }

    @Test
    void aWaitEndsAtOnceWhenTheFlagDrops() {
        NetBudget real = new NetBudget();
        NetBudget.Permit hog = real.tryTake(true, 1024); // one out: the next has to wait
        boolean[] slowed = {true};
        new Thread(() -> {
            try {
                Thread.sleep(150);
            } catch (InterruptedException ignored) {
            }
            slowed[0] = false; // landed
        }).start();
        long t0 = System.nanoTime();
        NetBudget.Permit p = real.take(() -> slowed[0], 1024, 5000);
        long waited = (System.nanoTime() - t0) / 1_000_000;
        assertNotNull(p, "landed: at once");
        assertTrue(waited < 2000, "not the whole wait: " + waited);
        p.close();
        hog.close();
        assertEquals(0, real.inFlightNow());
    }

    @Test
    void noTurnInTimeIsNotNow() {
        NetBudget real = new NetBudget();
        NetBudget.Permit hog = real.tryTake(true, 1024);
        assertNull(real.take(() -> true, 1024, 100), "none in time: the caller tries again later");
        hog.close();
    }
}
