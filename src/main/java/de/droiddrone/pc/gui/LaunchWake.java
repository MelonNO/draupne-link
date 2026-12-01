package de.droiddrone.pc.gui;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Reserves called while asleep (2026-11-24: CALL RESERVE, AUTOLAUNCH, DISPATCH): their check-ins are answered "wake"
 * ({@link PowerController#checkIn}).
 * <p>
 * G3 (review 2026-11-25): a call was done at its first "wake" - the window dropped it and the sleep record at once. That
 * one answer lost (one datagram), the next hello was filed as a new sleep and got no answer (pc.51 on) or "sleep on":
 * the reserve slept through its call, and nothing called it again. Now a call stands until the drone is heard awake (its
 * own answer to the name scan, a fleet report) or is {@link #WAKE_MS} old. Pure; any thread.
 */
final class LaunchWake {
    /** A call's wake stands this long (a phone checking in less often isn't a reserve worth waiting for). */
    static final long WAKE_MS = 20 * 60_000L;

    /** A call: the drone's name as called, when (wall ms), and when its first "wake" went (wall ms; 0: not yet). */
    private record Call(String name, long at, AtomicLong answeredAt) {
    }

    /** By lower-case name. */
    private final Map<String, Call> calls = new ConcurrentHashMap<>();

    /** Called while asleep: its check-ins are answered "wake" from now on. @return true for a new call (the log says it) */
    boolean call(String name, long now) {
        if (name == null) return false;
        Call before = calls.get(key(name));
        boolean live = before != null && now - before.at() < WAKE_MS;
        calls.put(key(name), new Call(name, now, live ? before.answeredAt() : new AtomicLong())); // called again: from now
        return !live;
    }

    /** Its check-in is to be answered "wake": called, not heard awake since, within WAKE_MS. */
    boolean wanted(String name, long now) {
        Call c = name == null ? null : calls.get(key(name));
        if (c == null) return false;
        if (now - c.at() < WAKE_MS) return true;
        calls.remove(key(name), c); // run out
        return false;
    }

    /**
     * Its check-in was answered "wake". The call stands: that answer may be lost, and the window's next hello gets
     * another. @return true the first time for this call (the log says it once)
     */
    boolean answered(String name) {
        Call c = name == null ? null : calls.get(key(name));
        return answered(name, c == null ? 0 : c.at() + 1);
    }

    /** As above, answered at now (wall ms): fleet reports from then on say it awake ({@link #reportHeard}). */
    boolean answered(String name, long now) {
        Call c = name == null ? null : calls.get(key(name));
        return c != null && c.answeredAt().compareAndSet(0, Math.max(1, now));
    }

    /** Heard awake (its own answer to the name scan, a fleet report): the call is done. */
    void heardAwake(String name) {
        if (name != null) calls.remove(key(name));
    }

    /**
     * Its last fleet report came heardAgoMs ago (now: wall ms): heard awake - the call done, true - only when that report
     * came after its check-in was answered "wake".
     * The lab, 2026-11-25 (call-reserve scene): a reserve called a second after it took DEEP SLEEP - its last report, from
     * before it slept, was "reporting now", the call was taken for done, and its next check-in was answered "sleep on":
     * it woke a check-in late.
     */
    boolean reportHeard(String name, long heardAgoMs, long now) {
        Call c = name == null ? null : calls.get(key(name));
        // the lab again (2026-11-25, 13:20): a phone that has just taken DEEP SLEEP keeps reporting for a few seconds, after
        // the call too - that report ended it, and the first check-in was "sleep on". Only one since its "wake" counts
        long woken = c == null ? 0 : c.answeredAt().get();
        return c != null && woken != 0 && heardAgoMs >= 0 && now - heardAgoMs > woken && calls.remove(key(name), c);
    }

    /** The drones called now (their names as called): the window looks for their fleet reports. */
    List<String> called() {
        List<String> out = new ArrayList<>();
        for (Call c : calls.values()) out.add(c.name());
        return out;
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }
}
