package de.droiddrone.pc.launch;

import de.droiddrone.common.launch.LaunchSequence;
import de.droiddrone.common.launch.LaunchWire;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static de.droiddrone.pc.launch.ReserveQueueTest.GLAT;
import static de.droiddrone.pc.launch.ReserveQueueTest.GLON;
import static de.droiddrone.pc.launch.ReserveQueueTest.reserve;
import static de.droiddrone.pc.launch.ReserveQueueTest.status;
import static org.junit.jupiter.api.Assertions.*;

/**
 * I-013 (2026-11-25, the pilot): CALL RESERVE - a reserve whose phone hasn't taken its order and armed within 20 s is
 * given up ("MIKE NO ANSWER - CALLING TANGO") and the next one is called. Names made up.
 */
class ReserveNoAnswerTest {
    private final ReserveQueueTest.Air air = new ReserveQueueTest.Air();
    private final ReserveQueue q = new ReserveQueue(new ReserveChoice(ReserveChoice.Pace.DEFAULT), air);
    private final List<ReserveChoice.Reserve> two = List.of(reserve("Mike", 500, 0), reserve("Tango", 900, 0));

    private ReserveQueue.Out check(long now) {
        return q.noAnswers(now, two, GLAT, GLON, Set.of());
    }

    @Test
    void noAnswerIn20sCallsTheNext() {
        int call = q.press(0, two, GLAT, GLON).orders().get(0).callId;
        q.sent("Mike", call, 0);
        assertTrue(check(19_999).events().isEmpty(), "still its time");
        ReserveQueue.Out out = check(20_000);
        assertEquals(List.of("CALLED Tango", "Mike NO ANSWER - CALLING Tango"), out.events()); // the OSD: upper case
        assertEquals(2, out.orders().size());
        assertEquals(LaunchWire.KIND_CANCEL, out.orders().get(0).kind, "Mike's phone told");
        assertEquals(call, out.orders().get(0).callId);
        assertEquals(LaunchWire.KIND_LAUNCH, out.orders().get(1).kind, "Tango's order");
        assertEquals(List.of("Tango"), q.active().stream().map(c -> c.name).toList());
        assertTrue(check(60_000).events().stream().noneMatch(e -> e.startsWith("Mike")), "Mike said once");
    }

    @Test
    void armedInTimeStays() {
        int call = q.press(0, two, GLAT, GLON).orders().get(0).callId;
        q.sent("Mike", call, 0);
        LaunchWire.Status s = status(call, LaunchSequence.ARMING);
        s.armed = true;
        q.onStatus(12_000, "Mike", s, two, GLAT, GLON);
        assertTrue(check(25_000).events().isEmpty());
        assertEquals(List.of("Mike"), q.active().stream().map(c -> c.name).toList());
    }

    /**
     * Its phone took its order (any word of its launch): never "no answer" - its launch is under way and ends by its own
     * word (the pilot's P1, 14:15: a woken reserve took 30 s from its wake to flying; CHECKING, BEEPING, ARMING ...).
     * 2026-11-26 (F-209): within its launch time - not armed by then, it is NOT LAUNCHED, said with its last word.
     */
    @Test
    void aPhoneThatTookItsOrderIsNeverGivenUpWithinItsLaunchTime() {
        int call = q.press(0, two, GLAT, GLON).orders().get(0).callId;
        q.sent("Mike", call, 0);
        q.onStatus(1000, "Mike", status(call, LaunchSequence.CHECKING), two, GLAT, GLON);
        assertTrue(check(1000 + ReserveQueue.LAUNCH_TIME_MS - 1).events().isEmpty());
        q.onStatus(25_000, "Mike", status(call, LaunchSequence.BEEPING), two, GLAT, GLON);
        assertTrue(check(1000 + ReserveQueue.LAUNCH_TIME_MS - 1).events().isEmpty());
        assertEquals(List.of("CALLED Tango", "NOT LAUNCHED: Mike - stuck at BEEPING. The next reserve is called."),
                check(1000 + ReserveQueue.LAUNCH_TIME_MS).events());
    }

    /**
     * Q-31 (the lab again, 2026-11-25 13:20): a sleeper is never given up before its order went to it awake - asleep, not
     * woken, it was never asked anything (before: "NO ANSWER" 20 s after the check-in it slept through). F-209: within
     * its launch time from its check-in.
     */
    @Test
    void aSleeperIsGivenItsTwentySecondsOnlyOnceItsOrderWent() {
        List<ReserveChoice.Reserve> one = List.of(reserve("Mike", 500, 60_000));
        int call = q.press(0, one, GLAT, GLON).orders().get(0).callId;
        assertTrue(q.noAnswers(60_000 + 30_000, one, GLAT, GLON, Set.of()).events().isEmpty(), "never woken: waits");
        q.sent("Mike", call, 100_000); // woken, calibrated: its order goes
        assertTrue(q.noAnswers(100_000 + 19_999, one, GLAT, GLON, Set.of()).events().isEmpty());
        assertEquals(List.of("Mike NO ANSWER - NO RESERVE"), q.noAnswers(100_000 + 20_000, one, GLAT, GLON, Set.of()).events(),
                "awake, its order with it, not a word");
    }

    /**
     * F-209 (2026-11-26, the pilot's SITL session): MobileOscar, overwatching, was called; its order was held back (its
     * mark dropped on the PC) and never went - 2 min later it was still CALLED on the ground and nothing was said. Not
     * armed in its launch time from its check-in: NOT LAUNCHED with the PC's reason, its phone told, the next one called.
     */
    @Test
    void aCallWhoseOrderNeverWentIsNotLaunchedAfterItsLaunchTime() {
        List<ReserveChoice.Reserve> both = List.of(reserve("MobileOscar", 500, 0), reserve("MobileMike", 900, 0));
        int call = q.press(0, both, GLAT, GLON).orders().get(0).callId;
        q.resting("MobileOscar", call); // overwatching: never "no answer" before its order went
        assertTrue(q.noAnswers(ReserveQueue.LAUNCH_TIME_MS - 1, both, GLAT, GLON, Set.of()).events().isEmpty(), "its launch time");
        ReserveQueue.Out out = q.noAnswers(ReserveQueue.LAUNCH_TIME_MS, both, GLAT, GLON, Set.of(), d -> null);
        assertEquals(List.of("CALLED MobileMike", "NOT LAUNCHED: MobileOscar - no answer. The next reserve is called."), out.events());
        assertEquals(LaunchWire.KIND_CANCEL, out.orders().get(0).kind, "its phone told");
        assertEquals(List.of("MobileOscar"), out.givenUp(), "its mark comes off");
        assertEquals(List.of("MobileMike"), q.active().stream().map(c -> c.name).toList());
        assertTrue(q.noAnswers(10 * 60_000, both, GLAT, GLON, Set.of()).events().stream().noneMatch(e -> e.contains("MobileOscar")),
                "said once");

        // the PC's own reason for holding its order back, when it has one; a sleeper's time from its check-in
        ReserveQueue q2 = new ReserveQueue(new ReserveChoice(ReserveChoice.Pace.DEFAULT), new ReserveQueueTest.Air());
        List<ReserveChoice.Reserve> one = List.of(reserve("MobileOscar", 500, 120_000));
        int c2 = q2.press(0, one, GLAT, GLON).orders().get(0).callId;
        q2.resting("MobileOscar", c2);
        assertTrue(q2.noAnswers(120_000 + ReserveQueue.LAUNCH_TIME_MS - 1, one, GLAT, GLON, Set.of()).events().isEmpty());
        assertEquals(List.of("NOT LAUNCHED: MobileOscar - return height not confirmed. No other reserve."),
                q2.noAnswers(120_000 + ReserveQueue.LAUNCH_TIME_MS, one, GLAT, GLON, Set.of(), d -> "return height not confirmed").events());
        // AUTOLAUNCH: the pilot's own pick - left to its own word
        ReserveQueue q3 = new ReserveQueue(new ReserveChoice(ReserveChoice.Pace.DEFAULT), new ReserveQueueTest.Air());
        q3.press(0, one, GLAT, GLON);
        assertTrue(q3.noAnswers(10 * 60_000, one, GLAT, GLON, Set.of("mobileoscar")).events().isEmpty());
    }

    /**
     * The pilot's P1 (2026-11-25 14:14-14:19, the BTR scene, all three phones in OVERWATCH - always listening, so its
     * check-in wait reads 0): November called at 14:15:24, its wake queued; no check-in in the next 20 s. It waits - it
     * was given up at 14:15:45 ("NO ANSWER - NO RESERVE", cancelled). Its check-in at 14:15:50 wakes it; its barometer
     * and return height, its order at 14:16:00; its phone takes it at once and launches, CHECKING over 20 s: flies.
     */
    @Test
    void anOverwatchingReserveWaitsForItsCheckInLaterThanTwentySeconds() {
        long t = 14 * 3_600_000L + 15 * 60_000L + 24_000; // 14:15:24
        List<ReserveChoice.Reserve> one = List.of(reserve("MobileNovember", 500, 0)); // OVERWATCH, always listening: wait 0
        int call = q.press(t, one, GLAT, GLON).orders().get(0).callId;
        q.resting("MobileNovember", call); // its call queued a wake (FleetOps: the host says it rests)
        assertTrue(q.noAnswers(t + 21_000, one, GLAT, GLON, Set.of()).events().isEmpty(), "14:15:45: still waiting for its check-in");
        assertTrue(q.noAnswers(t + 26_000, one, GLAT, GLON, Set.of()).events().isEmpty());
        q.sent("MobileNovember", call, t + 36_000); // 14:16:00, after its wake (14:15:50) and calibration
        q.onStatus(t + 36_500, "MobileNovember", status(call, LaunchSequence.WAKING), one, GLAT, GLON);
        q.onStatus(t + 40_000, "MobileNovember", status(call, LaunchSequence.CHECKING), one, GLAT, GLON);
        assertTrue(q.noAnswers(t + 62_000, one, GLAT, GLON, Set.of()).events().isEmpty(), "under way: never cut off");
        assertEquals(List.of("MobileNovember"), q.active().stream().map(c -> c.name).toList());
    }

    /** The PC held its order a while (its rally point, its mark's answer): 20 s from when it went. */
    @Test
    void anOrderHeldBackCountsFromWhenItWent() {
        int call = q.press(0, two, GLAT, GLON).orders().get(0).callId;
        q.sent("Mike", call, 15_000);
        assertTrue(check(34_999).events().isEmpty());
        assertFalse(check(35_000).events().isEmpty());
    }

    /** AUTOLAUNCH: the pilot picked that drone - not given up for another. */
    @Test
    void anAutolaunchIsNotGivenUp() {
        int call = q.press(0, two, GLAT, GLON).orders().get(0).callId;
        q.sent("Mike", call, 0);
        assertTrue(q.noAnswers(30_000, two, GLAT, GLON, Set.of("mike")).events().isEmpty());
    }

    /** Q-32 (2026-11-25, the pilot: "Unmark it."): the drones given up are named, for their marks to come off. */
    @Test
    void theOneGivenUpIsNamedForItsMarkToComeOff() {
        int call = q.press(0, two, GLAT, GLON).orders().get(0).callId;
        q.sent("Mike", call, 0);
        assertTrue(check(19_999).givenUp().isEmpty());
        assertEquals(List.of("Mike"), check(20_000).givenUp());
        assertFalse(check(60_000).givenUp().contains("Mike"), "once (Tango, silent too, is its own)");
    }

    /**
     * Q-35 (2026-11-25, the pilot): a reserve given up for no answer keeps its launch column and approach layer until its
     * phone says CANCELLED - 20 s of silence is its link down, not the drone on the ground, and an armed phone ignores the
     * cancel. Before: both freed at the give-up. No one else is called for its late words.
     */
    @Test
    void aReserveGivenUpHoldsItsColumnAndLayerUntilItsPhoneSaysCancelled() {
        int call = q.press(0, two, GLAT, GLON).orders().get(0).callId;
        q.sent("Mike", call, 0);
        double mikes = air.layers.get("Mike");
        ReserveQueue.Out out = check(20_000);
        assertEquals(List.of("CALLED Tango", "Mike NO ANSWER - CALLING Tango"), out.events());
        assertTrue(air.columns.contains("Mike") && air.layers.containsKey("Mike"), "its column and layer held");
        assertNotEquals(mikes, out.orders().get(1).approachHeightM, 1e-6, "Tango: another layer");
        assertTrue(q.tick(60_000).events().isEmpty(), "still held");
        assertTrue(q.onStatus(61_000, "Mike", status(call, LaunchSequence.CHECKING), two, GLAT, GLON).events().isEmpty(),
                "a late word of its launch: held, nothing said");
        ReserveQueue.Out c = q.onStatus(62_000, "Mike", status(call, LaunchSequence.CANCELLED), two, GLAT, GLON);
        assertEquals(List.of("Mike COLUMN AND LAYER FREE - CANCELLED"), c.events());
        assertTrue(c.orders().isEmpty(), "nobody else called for it");
        assertFalse(air.columns.contains("Mike") || air.layers.containsKey("Mike"));
        assertTrue(q.onStatus(63_000, "Mike", status(call, LaunchSequence.CANCELLED), two, GLAT, GLON).events().isEmpty(), "said once");
        assertEquals(List.of("Tango"), q.active().stream().map(x -> x.name).toList());
    }

    /** Q-35: never the next one into the held layer - with no other layer to give, nobody is sent up. */
    @Test
    void theNextReserveIsNeverGivenTheHeldLayer() {
        ReserveQueueTest.Air oneLayer = new ReserveQueueTest.Air() {
            @Override
            public double approachLayerFor(String drone, double lat, double lon) {
                layers.put(drone, 60.0);
                return 60;
            }
        };
        ReserveQueue one = new ReserveQueue(new ReserveChoice(ReserveChoice.Pace.DEFAULT), oneLayer);
        int call = one.press(0, two, GLAT, GLON).orders().get(0).callId;
        one.sent("Mike", call, 0);
        ReserveQueue.Out out = one.noAnswers(20_000, two, GLAT, GLON, Set.of());
        assertTrue(out.events().contains("NO LAYER FREE"), out.events().toString());
        assertTrue(out.events().stream().noneMatch(e -> e.startsWith("CALLED")), "Tango not sent into Mike's layer: " + out.events());
        assertEquals(1, out.orders().size(), "only Mike's cancel");
    }

    /** Q-35: or once {@link ReserveQueue#GIVEN_UP_HOLD_MS} (3 min) have passed. */
    @Test
    void aReserveGivenUpHoldsItsColumnAndLayerThreeMinutesAtMost() {
        int call = q.press(0, two, GLAT, GLON).orders().get(0).callId;
        q.sent("Mike", call, 0);
        check(20_000);
        assertEquals(3 * 60_000L, ReserveQueue.GIVEN_UP_HOLD_MS);
        assertTrue(q.tick(20_000 + ReserveQueue.GIVEN_UP_HOLD_MS - 1).events().isEmpty());
        assertTrue(air.layers.containsKey("Mike"));
        assertEquals(List.of("Mike COLUMN AND LAYER FREE - AFTER 3 MIN"), q.tick(20_000 + ReserveQueue.GIVEN_UP_HOLD_MS).events());
        assertFalse(air.columns.contains("Mike") || air.layers.containsKey("Mike"));
        assertTrue(q.tick(20_000 + ReserveQueue.GIVEN_UP_HOLD_MS + 60_000).events().isEmpty(), "said once");
    }

    /**
     * Q-35: or once heard disarmed on the ground - a report from after it was given up, its phone's late launch not about
     * to arm (CALLED ... ARMING is disarmed on the ground too, but may arm in a moment).
     */
    @Test
    void aReserveGivenUpHeardDisarmedOnTheGroundFreesItsColumnAndLayer() {
        int call = q.press(0, two, GLAT, GLON).orders().get(0).callId;
        q.sent("Mike", call, 0);
        check(20_000);
        assertEquals(java.util.Map.of("Mike", 20_000L), q.holding());
        assertTrue(q.heardDown("Mike", 19_500).events().isEmpty(), "its last report from before: says nothing of now");
        q.onStatus(21_000, "Mike", status(call, LaunchSequence.BEEPING), two, GLAT, GLON);
        assertTrue(q.heardDown("Mike", 22_000).events().isEmpty(), "disarmed, but its launch runs");
        assertTrue(q.onStatus(23_000, "Mike", status(call, LaunchSequence.NOT_LAUNCHED), two, GLAT, GLON).events().isEmpty(),
                "its launch over: nobody else called for it");
        assertEquals(List.of("Mike COLUMN AND LAYER FREE - ON THE GROUND"), q.heardDown("Mike", 24_000).events());
        assertFalse(air.columns.contains("Mike") || air.layers.containsKey("Mike"));
        assertTrue(q.holding().isEmpty());
        assertTrue(q.heardDown("Mike", 25_000).events().isEmpty(), "said once");
    }

    /**
     * Q-66 (2026-11-25, the pilot: "free"): a reserve given up that launches all the same and joins the group frees its
     * held column and layer once in its cell or place (IN GROUP), said in one line. Before: held until the 3 min were up.
     * On its way it holds them as before; nobody else is called for it, and it is no call to be said ARRIVED.
     */
    @Test
    void aReserveGivenUpThatJoinsAllTheSameFreesItsColumnAndLayerInItsPlace() {
        int call = q.press(0, two, GLAT, GLON).orders().get(0).callId;
        q.sent("Mike", call, 0);
        check(20_000);
        LaunchWire.Status up = status(call, LaunchSequence.ON_THE_WAY);
        up.armed = up.passedFloor = true;
        assertTrue(q.onStatus(30_000, "Mike", up, two, GLAT, GLON).events().isEmpty(), "on its way: held");
        assertTrue(air.columns.contains("Mike") && air.layers.containsKey("Mike"));
        ReserveQueue.Out in = q.onStatus(40_000, "Mike", status(call, LaunchSequence.IN_GROUP), two, GLAT, GLON);
        assertEquals(List.of("Mike COLUMN AND LAYER FREE - IN ITS PLACE"), in.events());
        assertTrue(in.orders().isEmpty(), "nobody else called for it");
        assertFalse(air.columns.contains("Mike") || air.layers.containsKey("Mike"));
        assertTrue(q.holding().isEmpty());
        assertTrue(q.onStatus(41_000, "Mike", status(call, LaunchSequence.IN_GROUP), two, GLAT, GLON).events().isEmpty(), "said once");
        assertTrue(q.tick(20_000 + ReserveQueue.GIVEN_UP_HOLD_MS).events().isEmpty(), "nothing left for the 3 min");
        assertEquals(List.of("Tango"), q.active().stream().map(x -> x.name).toList());
    }
}
