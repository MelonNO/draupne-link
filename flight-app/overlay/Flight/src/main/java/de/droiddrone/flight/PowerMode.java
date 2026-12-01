/*
 *  This file is part of DRAUPNE Flight, the phone app of DRAUPNE Link (based on DroidDrone).
 *
 *  It is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License
 *  as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later
 *  version. It is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied
 *  warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for more
 *  details. You should have received a copy of the GNU General Public License along with it. If not, see
 *  <https://www.gnu.org/licenses/>.
 */

package de.droiddrone.flight;

import static de.droiddrone.common.Logcat.log;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;

import de.droiddrone.common.PacketIds;
import de.droiddrone.common.SleepCheck;
import de.droiddrone.common.SleepSends;

import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Date;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * The phone's power modes (pc.21): the PC (packet {@link #PACKET}) or the pilot on the phone asks for one, the phone
 * reports the one in force once a second ({@link PcLinkStats#PHONE_POWER_CODE}).
 * <ul>
 * <li>{@link #NORMAL}: everything runs.</li>
 * <li>{@link #STANDBY}, before take-off: no camera and encoder, the GPS every 30 s, the flight controller polled
 * once a second, the screen at its dimmest and allowed to go off; the service, the wake lock and the link stay (the
 * PC's pings keep coming and are answered), so the PC takes the phone back with mode 0 at once.</li>
 * <li>{@link #DEEP_SLEEP}: after a short countdown the phone lets go of everything - the flight controller's port,
 * the GPS, the video, the UDP socket (the link drops; the PC expects that), the wake lock - and locks its screen when
 * it may ({@link PowerAdminReceiver}). An exact alarm ({@link PowerAlarmReceiver}) brings it back every
 * checkIntervalMin minutes for a {@link #CHECK_WINDOW_MS} window with the socket open: a Connect with the right key
 * (the PC wants it back) wakes it fully; nothing, and it sleeps on until the next alarm. The service stays a
 * foreground service throughout, or Android would end it. pc.39: CHECK EVERY "0 min" ({@link SleepCheck#ALWAYS}) is
 * a window that opens {@link SleepCheck#ALWAYS_OPEN_AFTER_MS} after the sleep began and never closes - no alarms, the
 * socket open, a "still here" every minute, the PC's "sleep on" doesn't close it, a Connect wakes the phone at once;
 * the window's wake lock is renewed with every hello.</li>
 * <li>{@link #OVERWATCH} (pc.36): deep sleep with the camera and the motion detection on and the CPU kept up for
 * them (the service's partial wake lock stays); a detection calls the PC ({@link Overwatch}). The checks for the PC
 * go on as in deep sleep. Under 20 % battery or hot it becomes deep sleep by itself ({@link #floorDrop}).</li>
 * </ul>
 * Mode 1, 2 and 3 are refused while the flight controller reports armed, and standby ends by itself when it arms.
 * Everything here runs on one worker thread; the mode and the flags are volatile for the threads that read them
 * (the receive thread drops stick frames in standby, the stats sender reports, the activity draws).
 */
final class PowerMode {
    static final int NORMAL = 0;
    static final int STANDBY = 1;
    static final int DEEP_SLEEP = 2;
    /** pc.36: overwatch sleep (OverwatchProtocol.MODE). */
    static final int OVERWATCH = de.droiddrone.common.OverwatchProtocol.MODE;
    /** PC to phone, unnumbered like StartVideo: [0x6E][mode u8][checkIntervalMin u8]. */
    static final byte PACKET = PacketIds.POWER_MODE;
    /** pc.22: the sleep check's "still here" to the PC, and the PC's answer (0 = sleep on, 1 = wake). */
    static final byte SLEEP_HELLO = PacketIds.SLEEP_HELLO, SLEEP_ANSWER = PacketIds.SLEEP_ANSWER;
    /**
     * The "still here" goes out this soon after the window opens and then this often for the whole window (pc.30:
     * three in the first second often went nowhere - a Tailscale tunnel that slept with the phone drops the first
     * packets after a wake - and the PC heard nothing of that check).
     */
    static final long HELLO_FIRST_MS = 200, HELLO_GAP_MS = 1500;
    static final int DEFAULT_CHECK_MIN = 5;
    /**
     * How long the socket listens for the PC's Connect after an alarm. pc.50: 10 s (was 20) - a PC that wants the
     * phone answers its first hellos (0.2, 1.7, 3.2, 4.7 s; 7.7 s), and the PCs time their Connects and scans to the
     * check-in it announced before sleeping; half the window's time awake.
     */
    static final long CHECK_WINDOW_MS = 10_000;
    /**
     * When the mode changes the PHONE_POWER record goes three times, this far apart; the three before deep sleep
     * carry sleepInS 3, 2, 1, and the sleep begins at {@link #SLEEP_COUNTDOWN_MS} - the burst has left by then.
     */
    static final long BURST_GAP_MS = 300;
    static final int BURST_COUNT = 3;
    static final long SLEEP_COUNTDOWN_MS = 1000;
    /**
     * pc.50: a FLEET command's countdown - its heading sensor starts cold (no pilot had it on), and the sleep notice
     * should carry a settled reading. The link's stays 1 s (its sensor runs while the pilot is connected).
     */
    static final long FLEET_COUNTDOWN_MS = 3000;
    /** How long a window's wake lock outlasts the time it is asked for. */
    private static final long WINDOW_LOCK_SPARE_MS = 10_000;
    /** How often the check window looks whether the PC has connected. */
    private static final long WINDOW_POLL_MS = 250;
    /** Preferences: the prompts that are made only once (the status card offers them again). */
    static final String PREF_ADMIN_ASKED = "powerAdminAsked";
    static final String PREF_EXACT_ALARM_ASKED = "powerExactAlarmAsked";

    private static volatile PowerMode current;
    /** pc.36: why overwatch last gave way to deep sleep by itself (PowerFloor.REASON_*), for the sleep hello; 0 none. */
    private static volatile int floorReason;
    /** The last thing that happened here, for the status card (the app has no log view). */
    private static volatile String lastEvent = "";

    private final DDService service;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "powerMode");
        t.setDaemon(true);
        return t;
    });
    /**
     * F-056: the sleep notice and the check-in hello leave from a thread of their own - a send standing in a full
     * socket held this one, and the phone stayed awake with its camera on while the PC showed it asleep.
     */
    private final SleepSends sends = new SleepSends("sleepNotice");
    /** How long the sleep waits at most for a last notice when none left in the countdown, ms. */
    static final long LAST_NOTICE_MS = 1500;
    private volatile int mode = NORMAL;
    private volatile int checkIntervalMin = DEFAULT_CHECK_MIN;
    /**
     * Deep sleep begins then; 0 when not counting down. pc.50: SystemClock.elapsedRealtime, as every interval here (the
     * wall clock steps when the network corrects it: a window that never closed, a check an hour late). Only
     * nextCheckAt is wall time - it is shown.
     */
    private volatile long sleepAt;
    /** The socket is closed: between the countdown and a check window, or between windows. */
    private volatile boolean asleep;
    /** A check window is open: the socket listens for the PC. */
    private volatile boolean checking;
    private volatile long nextCheckAt;
    private long windowOpenedAt;
    /** When the last hello of this window went (worker thread). */
    private long lastHelloAt;

    /**
     * pc.50: a task for the worker that can't end the chain. An uncaught exception in a periodic task cancels it
     * without a word, and one in the window's poll meant no close, no next alarm - a phone asleep with no check-in for
     * ever. (The alarm after a window is also set before the window does anything: {@link #openWindow}.)
     */
    private static Runnable guarded(final String what, final Runnable task) {
        return () -> {
            try {
                task.run();
            } catch (Throwable e) {
                log("Power: " + what + " failed: " + e);
            }
        };
    }
    /** pc.50: listening in deep sleep - the opening burst is over, the processor may sleep (worker thread). */
    private volatile boolean burstDone;
    /** pc.50: the minute's hello from the alarm, and a packet's handling while the processor sleeps: this long awake. */
    private static final long HELLO_LOCK_MS = 2500, PACKET_LOCK_MS = 3000; // (was 5 s) the hello and the tunnel's handshake; the PC's answer brings its own lock
    // the burst of records after a change; guarded by this
    private int burstLeft;
    private long nextBurstAt;
    /** The countdown, or the window's poll: whichever is scheduled. Worker thread only. */
    private ScheduledFuture<?> pending;
    /** The hellos through the window; cancelled with the poll. */
    private ScheduledFuture<?> helloPending;
    /** Keeps the CPU up through a check window: the alarm's own grace is only about 10 s. */
    private PowerManager.WakeLock windowLock;
    /** Until when the window lock is asked for (elapsedRealtime ms); guarded by this. */
    private long lockUntil;

    private PowerMode(DDService service) {
        this.service = service;
    }

    /** The service started: modes can be asked for. */
    static void start(DDService service) {
        PowerMode old = current;
        if (old != null) old.shutdown();
        current = new PowerMode(service);
        lastEvent = "";
    }

    /** The service stops: no alarm is left behind, and the mode is normal again (nobody runs it). */
    static void stop() {
        PowerMode p = current;
        current = null;
        if (p != null) p.shutdown();
    }

    private void shutdown() {
        cancelAlarm(service);
        SnapshotTaker.abort("the service stops");
        releaseWindowLock();
        mode = NORMAL;
        asleep = false;
        checking = false;
        sleepAt = 0;
        worker.shutdownNow();
        sends.shutdown();
    }

    static int mode() {
        PowerMode p = current;
        return p == null ? NORMAL : p.mode;
    }

    /**
     * pc.54: the deep sleep asked for is an OUT OF ACTION drone's (FLEET's request flag): its flight controller's
     * lost-signal beeper stays on through the sleep, so the drone can be found. Set by the request that asks, cleared
     * by any other request and at the wake.
     */
    private static volatile boolean outOfAction;

    static boolean outOfAction() {
        return outOfAction;
    }

    /** A FLEET request: {@link #request} with whether it is an OUT OF ACTION drone's deep sleep. */
    static void request(int mode, int intervalMin, String from, boolean forOutOfAction) {
        outOfAction = forOutOfAction && mode == DEEP_SLEEP;
        request(mode, intervalMin, from);
    }

    /** Deep sleep or overwatch: the link's socket closed between checks, the checks running (pc.36). */
    static boolean isSleepMode() {
        int m = mode();
        return m == DEEP_SLEEP || m == OVERWATCH;
    }

    private boolean sleeping() {
        return mode == DEEP_SLEEP || mode == OVERWATCH;
    }

    /** pc.39: CHECK EVERY "0 min" - the listening window stays open. */
    private boolean always() {
        return SleepCheck.isAlways(checkIntervalMin);
    }

    /**
     * pc.50 (the pilot chose it: "let it sleep"): listening in deep sleep holds no wake lock after its opening burst -
     * the window lock was renewed for 70 s with every minute's hello, so the processor never slept. The minute's hello
     * comes from an alarm; an incoming packet wakes the phone and holds it {@link #PACKET_LOCK_MS} for its handling (a
     * CONNECT may take a few seconds; the PC sends it again). Overwatch keeps its lock: its camera needs the processor.
     */
    private boolean alarmHellos() {
        return always() && mode == DEEP_SLEEP;
    }

    /** pc.50: a packet came while listening in deep sleep (Udp's receive thread): awake long enough to handle it. */
    static void packetWhileAsleep() {
        PowerMode p = current;
        if (p == null || !p.alarmHellos() || !p.checking || !p.burstDone) return;
        p.acquireWindowLock(p.service, PACKET_LOCK_MS);
    }

    /**
     * Listening in deep sleep with no lock of its own, where a packet's handling takes {@link #PACKET_LOCK_MS}: only
     * then does Udp check a packet's key for it (SleepWake) - a few volatile reads, nothing for a stick frame.
     */
    static boolean listeningAsleep() {
        PowerMode p = current;
        return p != null && p.alarmHellos() && p.checking && p.burstDone;
    }

    /** pc.50: a name query's answer is built and sent on another thread: awake this long for it. */
    private static final long REPLY_LOCK_MS = 1000;

    static void replyWhileAsleep() {
        PowerMode p = current;
        if (p == null || !p.alarmHellos() || !p.checking || !p.burstDone) return;
        p.acquireWindowLock(p.service, REPLY_LOCK_MS);
    }

    /** Asleep and always listening (pc.39): the status card and the notification say so instead of a next check. */
    static boolean isAlwaysListening() {
        PowerMode p = current;
        return p != null && p.sleeping() && p.always();
    }

    static int floorReason() {
        return floorReason;
    }

    /**
     * pc.36: overwatch's floor (PowerFloor) - deep sleep instead, now, without a countdown (everything but the camera
     * is let go of already).
     */
    static void floorDrop(int reason) {
        PowerMode p = current;
        if (p == null) return;
        p.worker.execute(guarded("the floor's drop", () -> {
            if (p.mode != OVERWATCH) return;
            floorReason = reason;
            if (p.asleep || p.checking) {
                p.overwatchToDeepSleep();
                event("Overwatch ended: " + de.droiddrone.common.PowerFloor.describe(reason));
                p.burst();
            } else {
                p.apply(DEEP_SLEEP, 0, de.droiddrone.common.PowerFloor.describe(reason));
            }
        }));
    }

    /** pc.36: overwatch asleep becomes deep sleep where it is - nothing to count down (worker thread). */
    private void overwatchToDeepSleep() {
        mode = DEEP_SLEEP;
        // pc.50: listening, the minute's hello comes from the alarm from here on (the processor may sleep): one is set
        // before anything else; the window's hello task sets the exact one when it sees the change
        if (always() && checking) scheduleAlarm(service, SleepCheck.ALWAYS_HELLO_MS);
        service.overwatchToDeepSleep(nextCheckAt);
    }

    /** Stick frames are dropped in every mode but normal: the PC sends none, and a stray one must not reach the FC. */
    static boolean dropSticks() {
        return mode() != NORMAL;
    }

    /** The socket is closed (deep sleep between checks): the service's timer has nothing to do. */
    static boolean isAsleep() {
        PowerMode p = current;
        return p != null && p.asleep;
    }

    static boolean isChecking() {
        PowerMode p = current;
        return p != null && p.checking;
    }

    static int checkIntervalMin() {
        PowerMode p = current;
        return p == null ? DEFAULT_CHECK_MIN : p.checkIntervalMin;
    }

    /** When the next check window opens (deep sleep), or 0. */
    static long nextCheckAt() {
        PowerMode p = current;
        return p == null || !p.asleep ? 0 : p.nextCheckAt;
    }

    static String lastEvent() {
        return lastEvent;
    }

    /**
     * Asks for a mode: the PC's packet, the phone's own buttons, the app being opened while asleep. intervalMin 0
     * keeps the interval there is. Refused (and said so) while the flight controller is armed.
     */
    static void request(int mode, int intervalMin, String from) {
        PowerMode p = current;
        if (p == null) {
            log("Power mode " + name(mode) + " asked for (" + from + ") while the service isn't running: ignored");
            return;
        }
        if (mode < NORMAL || mode > OVERWATCH) {
            log("Power mode " + mode + " asked for (" + from + "): no such mode");
            return;
        }
        p.worker.execute(guarded("the change to " + name(mode), () -> p.apply(mode, intervalMin, from)));
    }

    /**
     * The service's timer, once a second while the flight controller reports armed: standby ends by itself, and so
     * does a deep sleep's countdown (pc.31; it went on to close the FC's port).
     */
    static void fcArmed() {
        PowerMode p = current;
        if (p == null || p.mode == NORMAL) return;
        p.worker.execute(guarded("the wake on arming", () -> {
            if (p.mode == STANDBY || p.sleeping() && p.sleepAt != 0 && !p.asleep && !p.checking) {
                p.apply(NORMAL, 0, "FC armed");
            }
        }));
    }

    /** The alarm fired ({@link PowerAlarmReceiver}): a check window, if still asleep. */
    static void alarmFired(Context context) {
        PowerMode p = current;
        if (p == null) {
            // pc.55: a service that was stopped takes its alarm with it - one that rings with no service belongs to
            // an app that was ended while asleep (it only said "nothing to wake", and the phone never checked in again)
            CrashGuard.goneAtTheAlarm(context);
            return;
        }
        if (p.alarmHellos() && p.checking) { // pc.50: listening in deep sleep - the minute's hello
            p.acquireWindowLock(context, HELLO_LOCK_MS);
            p.worker.execute(guarded("the minute's hello", p::alarmHello));
            return;
        }
        // the lock now, on the receiver's thread: the system's own grace ends with onReceive
        p.acquireWindowLock(context);
        p.worker.execute(guarded("the check window", p::openWindow));
    }

    /** pc.50: the alarm's hello while listening in deep sleep, and the next one set; the lock lapses by itself. */
    private void alarmHello() {
        if (!alarmHellos() || !checking) return;
        // pc.50: the next alarm FIRST - set after the hello, a hello that threw was the last one for ever
        scheduleAlarm(service, SleepCheck.ALWAYS_HELLO_MS);
        burstDone = true; // the alarm brings the hellos: the opening burst is over, whatever became of its task
        if (helloPending != null) helloPending.cancel(false);
        helloPending = null;
        lastHelloAt = SystemClock.elapsedRealtime();
        final int helloMin = checkIntervalMin;
        sends.offer(() -> service.powerHello(helloMin)); // F-056: never on this thread
        // 2026-11-25: the camera picture when one is due - under a wake lock of its own (this hello's lasts 2.5 s)
        snapshotAtCheck();
    }

    /** Whether a record of the burst after a mode change is due now (the stats sender asks every 0.1 s). */
    static boolean burstDue(long now) {
        PowerMode p = current;
        if (p == null) return false;
        synchronized (p) {
            if (p.burstLeft <= 0 || now < p.nextBurstAt) return false;
            p.burstLeft--;
            p.nextBurstAt = now + BURST_GAP_MS;
            return true;
        }
    }

    /** The PHONE_POWER record, last in its packet. */
    static void writeRecordTo(DataOutputStream out) throws IOException {
        PowerMode p = current;
        if (p == null) {
            PcLinkStats.writePhonePowerTo(out, NORMAL, DEFAULT_CHECK_MIN, 0, 0);
            return;
        }
        int sleepInS;
        synchronized (p) {
            // counting down: the burst's three records say 3, 2, 1
            sleepInS = p.sleepAt == 0 ? 0 : Math.max(1, p.burstLeft + 1);
        }
        PcLinkStats.writePhonePowerTo(out, p.mode, p.checkIntervalMin, sleepInS, caps(p.service));
    }

    private synchronized void burst() {
        burstLeft = BURST_COUNT;
        nextBurstAt = 0;
    }

    // ---- on the worker thread ----

    private void apply(int wanted, int intervalMin, String from) {
        if (intervalMin > 0) checkIntervalMin = Math.min(255, intervalMin);
        // the PC chose again (2026-11-25 AG-PHONE: FLEET's "PC fleet" too - it kept an old floor's reason in the check-ins)
        if (de.droiddrone.common.PowerFloor.newChoice(from)) floorReason = 0;
        // pc.31: refused unless the FC is known to be disarmed (FcArmedState: unknown counts as armed)
        if (wanted != NORMAL && service.isFcArmed()) {
            if (mode == NORMAL) {
                event(name(wanted) + " refused (" + from + "): FC " + FcArmedState.name(service.fcArmedState()));
                burst(); // the PC asks again until it hears the mode back: mode 0 it is
                return;
            }
            wanted = NORMAL; // armed in standby: out of it
            from = "FC armed";
        }
        switch (wanted) {
            case NORMAL:
                wake(from);
                break;
            case STANDBY:
                if (mode == STANDBY) return;
                // a sleeping phone the PC reached: everything back first. pc.44: overwatch too - it was left watching
                // (the pilot, 2026-11-09: STANDBY from the fleet, then CONNECT - its preview sender took every other
                // frame off the live video: half the frames, a flickering, broken picture)
                if (mode == DEEP_SLEEP || mode == OVERWATCH) wake(from);
                mode = STANDBY;
                service.powerStandby(true);
                event("Standby (" + from + ")");
                burst();
                scheduleNotices(SLEEP_COUNTDOWN_MS);
                break;
            case DEEP_SLEEP:
                // F-051 (the pilot, 2026-11-20): OUT OF ACTION for a drone already asleep - its beeper was switched off
                // when it fell asleep, and the deep sleep asked for is the one it is in: nothing was done, and the
                // drone to be found stayed quiet. Now awake for its beeper, then back to sleep with it left on.
                if (de.droiddrone.common.BeeperRule.wakeForBeeper(outOfAction, sleeping() && (asleep || checking), service.beeperQuieted())) {
                    beeperBackThenSleep(from);
                    break;
                }
                if (mode == DEEP_SLEEP) return;
                if (mode == OVERWATCH && (asleep || checking)) { // pc.36: from overwatch, nothing to count down
                    overwatchToDeepSleep();
                    event("Deep sleep instead of overwatch (" + from + ")");
                    burst();
                    break;
                }
                mode = DEEP_SLEEP;
                long deepIn = countdown(from);
                sleepAt = SystemClock.elapsedRealtime() + deepIn;
                event("Deep sleep in " + deepIn / 1000 + " s (" + from + "), " + checksText());
                burst();
                cancelPending();
                pending = worker.schedule(guarded("falling asleep", this::fallAsleep), deepIn, TimeUnit.MILLISECONDS);
                scheduleNotices(deepIn);
                break;
            case OVERWATCH:
                if (mode == OVERWATCH) return;
                if (mode != NORMAL) wake(from); // from standby or deep sleep: everything back first, then down again
                mode = OVERWATCH;
                long owIn = countdown(from);
                sleepAt = SystemClock.elapsedRealtime() + owIn;
                event("Overwatch in " + owIn / 1000 + " s (" + from + "), " + checksText());
                burst();
                cancelPending();
                pending = worker.schedule(guarded("falling asleep", this::fallAsleep), owIn, TimeUnit.MILLISECONDS);
                scheduleNotices(owIn);
                break;
        }
    }

    /** F-051: how long the drone stays awake at most for its beeper to be put back, ms (no flight controller read: never). */
    static final long BEEPER_BACK_MAX_MS = 20_000;

    /**
     * F-051: awake (the flight controller's port opens, its beeper settings are read and the kept ones written back -
     * DDService.beeperConfigRead), then deep sleep again as OUT OF ACTION, which leaves the beeper on.
     */
    private void beeperBackThenSleep(String from) {
        event("Out of action while asleep: awake for the drone's beeper, then deep sleep again (" + from + ")");
        wake("out of action");
        outOfAction = true; // the wake clears it: this is still the OUT OF ACTION drone's sleep
        long until = SystemClock.elapsedRealtime() + BEEPER_BACK_MAX_MS;
        pending = worker.schedule(guarded("the beeper back", () -> sleepWhenBeeperBack(until)), 1000, TimeUnit.MILLISECONDS);
    }

    private void sleepWhenBeeperBack(long until) {
        if (mode != NORMAL || !outOfAction) return; // asked for something else since
        // the beeper written back, and the flight controller read as disarmed (unknown counts as armed: the deep
        // sleep would be refused) - or the time is up
        if (!de.droiddrone.common.BeeperRule.backToSleep(service.beeperQuieted(), service.isFcArmed(), SystemClock.elapsedRealtime() >= until)) {
            pending = worker.schedule(guarded("the beeper back", () -> sleepWhenBeeperBack(until)), 1000, TimeUnit.MILLISECONDS);
            return;
        }
        // F-069: "back" is the flight controller's own answer now (DDService.beeperConfigRead), not a write sent off
        if (service.beeperQuieted()) log("Out of action: the drone's beeper is NOT back - its flight controller was not read, is another board, or did not take it");
        apply(DEEP_SLEEP, 0, "out of action");
    }

    private static long countdown(String from) {
        return from != null && from.startsWith("PC fleet") ? FLEET_COUNTDOWN_MS : SLEEP_COUNTDOWN_MS;
    }

    /**
     * pc.50, the sleep notice (the pilot: "a device reports position, heading, battery percentages, Name, time until
     * next check and switched mode before starting to sleep"): the heading sensor on through the countdown, and the
     * notice at 30, 60 and 90 % of it - three, as the hellos are, for a tunnel that drops one.
     */
    private void scheduleNotices(long countdownMs) {
        PhoneHeading.keepFor(countdownMs + 500);
        PhoneHeading.start(service);
        sends.begin();
        final int target = mode;
        for (int i = 1; i <= 3; i++) {
            final boolean last = i == 3;
            worker.schedule(guarded("the sleep notice", () -> sendNotice(target, last)), countdownMs * 3 * i / 10, TimeUnit.MILLISECONDS);
        }
    }

    private void sendNotice(int target, boolean last) {
        if (mode != target || asleep || checking) return; // changed, or already asleep
        long now = SystemClock.elapsedRealtime();
        int nextInS = target == STANDBY || always() ? 0
                : (int) ((Math.max(0, sleepAt - now) + checkIntervalMin * 60_000L) / 1000);
        final int intervalMin = target == STANDBY ? 0 : checkIntervalMin;
        sends.offer(() -> { // F-056: never on this thread - a full socket would hold the countdown
            boolean out = service.powerNotice(target, intervalMin, nextInS);
            if (last && target == STANDBY) service.headingAfterNotice();
            return out;
        });
    }

    private String checksText() {
        return always() ? "always listening" : "checks every " + checkIntervalMin + " min";
    }

    /** Normal mode from whatever this was: the countdown, standby, sleep between checks or a check window. */
    private void wake(String from) {
        cancelPending();
        boolean wasStandby = mode == STANDBY;
        boolean wasOverwatch = mode == OVERWATCH;
        boolean wasDeep = mode == DEEP_SLEEP || wasOverwatch;
        boolean wasDown = asleep || checking; // things really let go of, not just the countdown
        mode = NORMAL;
        outOfAction = false; // pc.54: awake, it is flown or looked after again
        sleepAt = 0;
        if (wasStandby) service.powerStandby(false);
        if (wasOverwatch) Overwatch.end("woken: " + from); // its clip so far kept for the PC, the camera closed
        if (wasDeep) SnapshotTaker.abort("woken: " + from); // 2026-11-25: a deep sleep's picture under way - the camera closes
        if (wasDeep) {
            cancelAlarm(service);
            if (asleep) service.powerListen(); // the socket open again
            asleep = false;
            checking = false;
        }
        if (wasStandby || wasDeep) {
            service.powerWake(wasDown); // takes the service's lock
            if (wasDeep) releaseWindowLock(); // pc.50: after it - it went first, a moment with no lock at all
            event("Awake (" + from + ")");
        } else {
            event("Normal mode (" + from + ")");
        }
        burst();
    }

    private void fallAsleep() {
        if (!sleeping()) return;
        // pc.31: asked again at the end of the countdown - it was only checked when deep sleep was asked for, and the
        // flight controller's port closes here
        int armed = service.fcArmedState();
        if (armed != FcArmedState.DISARMED) {
            event("Deep sleep refused: FC " + FcArmedState.name(armed));
            wake("FC " + FcArmedState.name(armed)); // mode 0 goes back to the PC, as a refusal does
            return;
        }
        // F-056: no notice left in the countdown (a send stood in a full socket, or they went into one being opened
        // anew) - the socket anew and one more, or the PC says DEEP SLEEP wasn't taken and the sleep goes unseen
        final int noticeMode = mode, noticeMin = checkIntervalMin, noticeInS = always() ? 0 : checkIntervalMin * 60;
        if (!sends.lastChance(service.linkSocket(), () -> service.powerNotice(noticeMode, noticeMin, noticeInS), LAST_NOTICE_MS)) {
            log("Sleep notice: none left the phone - the PC was not told");
        }
        FcArmedState.closedDisarmed(); // pc.50: read disarmed just now; its port closes next
        // 2026-11-25: the camera picture of an earlier sleep may show another place - this sleep takes its own (overwatch
        // from its camera's first pictures, deep sleep at its first check)
        SnapshotTaker.sleepBegins();
        sleepAt = 0;
        asleep = true;
        if (always()) {
            // pc.39: no alarm - the window opens shortly, on this thread, and stays open; its lock keeps the CPU up
            // from now (the service's goes with the sleep)
            nextCheckAt = System.currentTimeMillis() + SleepCheck.ALWAYS_OPEN_AFTER_MS;
            acquireWindowLock(service, SleepCheck.ALWAYS_OPEN_AFTER_MS + WINDOW_LOCK_SPARE_MS);
            // pc.50, the safety net: should the window not open from this thread (a step below failed, the processor
            // slept through its time), this alarm opens it; the open window sets its own in its place, or none
            scheduleAlarm(service, SleepCheck.ALWAYS_OPEN_AFTER_MS + SleepCheck.ALWAYS_HELLO_MS);
            if (mode == OVERWATCH) service.powerOverwatch(nextCheckAt);
            else service.powerSleep(nextCheckAt);
            event((mode == OVERWATCH ? "Overwatch: " : "Deep sleep: ") + "always listening from "
                    + time(service, nextCheckAt));
            cancelPending();
            pending = worker.schedule(guarded("the listening window", this::openWindow), SleepCheck.ALWAYS_OPEN_AFTER_MS, TimeUnit.MILLISECONDS);
            return;
        }
        long interval = checkIntervalMin * 60_000L;
        nextCheckAt = System.currentTimeMillis() + interval;
        scheduleAlarm(service, interval); // before the wake lock goes
        if (mode == OVERWATCH) {
            service.powerOverwatch(nextCheckAt);
            event("Overwatch: next check " + time(service, nextCheckAt));
        } else {
            service.powerSleep(nextCheckAt);
            event("Deep sleep: next check " + time(service, nextCheckAt));
        }
    }

    private void openWindow() {
        long mono = SystemClock.elapsedRealtime();
        if (sleeping() && checking && !always() && mono - windowOpenedAt >= CHECK_WINDOW_MS + WINDOW_LOCK_SPARE_MS) {
            // pc.50: an alarm, and the last window still "open" long past its time - what should have closed it never
            // ran. Closed now, so this alarm opens a new one (it was ignored, and no check came ever again)
            log("Sleep check: the last window never closed - closed now");
            cancelPending();
            checking = false;
            asleep = true;
            try {
                service.powerListenEnd();
            } catch (RuntimeException e) {
                log("Sleep check: closing the stale window: " + e);
            }
        }
        if (!sleeping() || !asleep || checking) {
            log("Sleep check alarm in mode " + name(mode) + (checking ? " (a window is open)" : "") + ": ignored");
            releaseWindowLock();
            return;
        }
        asleep = false;
        checking = true;
        windowOpenedAt = mono;
        // pc.50, the safety net: the alarm after this window is set FIRST (it was set only when the window closed - an
        // exception in the window's poll, or anywhere below, and the phone slept with no check-in for ever). A window
        // that closes sets the real one in its place.
        if (!always()) scheduleAlarm(service, CHECK_WINDOW_MS + checkIntervalMin * 60_000L);
        else if (mode == DEEP_SLEEP) scheduleAlarm(service, SleepCheck.ALWAYS_HELLO_BURST_MS + SleepCheck.ALWAYS_HELLO_MS);
        else cancelAlarm(service); // overwatch, listening: the processor stays up and this window's task says the hellos
        if (always()) nextCheckAt = 0; // no next check: this window is it
        try {
            service.powerListen();
        } catch (RuntimeException e) { // the window goes on: it closes at its time, and the next one tries again
            log("Sleep check: the socket didn't open: " + e);
        }
        event(always() ? "Always listening" : "Sleep check: listening " + CHECK_WINDOW_MS / 1000 + " s");
        cancelPending();
        pending = worker.scheduleAtFixedRate(guarded("the window's poll", this::pollWindow), WINDOW_POLL_MS, WINDOW_POLL_MS, TimeUnit.MILLISECONDS);
        // "still here" to the PC, again and again through the window: its answer ends the window early (sleep on)
        // or wakes the phone. Always listening (pc.39): as in a window's first seconds, then once a minute, the
        // window's wake lock renewed with each
        lastHelloAt = 0;
        burstDone = false;
        helloPending = worker.scheduleAtFixedRate(guarded("the window's hello", this::windowHello), HELLO_FIRST_MS, HELLO_GAP_MS, TimeUnit.MILLISECONDS);
        snapshotAtCheck();
    }

    /** 2026-11-25: a PC's "sleep on" came while deep sleep's camera picture was being taken: the window closes after it. */
    private boolean closeAfterSnapshot;

    /**
     * 2026-11-25 (the pilot: a camera picture with each check-in, taken every 30 min): deep sleep's picture, when one is
     * due (SnapshotTaker: the first check of a sleep, then every 30 min) - the camera opened beside the window's hellos,
     * not before them (the check-in keeps its time), and closed after one picture. The hello after it says the new one;
     * a "sleep on" meanwhile waits for it. Overwatch takes its pictures from its own camera: nothing here.
     */
    private void snapshotAtCheck() {
        if (mode != DEEP_SLEEP || !checking) return;
        closeAfterSnapshot = false;
        SnapshotTaker.capture(service, taken -> worker.execute(guarded("the snapshot's end", () -> snapshotEnded(taken))));
    }

    private void snapshotEnded(boolean taken) {
        boolean close = closeAfterSnapshot;
        closeAfterSnapshot = false;
        if (mode != DEEP_SLEEP || !checking) return; // the window closed meanwhile: the next check-in says it
        if (taken) {
            // its hello now: a PC that wants it asks (and holds its "sleep on" for the pieces), any other answers it
            if (alarmHellos()) acquireWindowLock(service, HELLO_LOCK_MS);
            lastHelloAt = SystemClock.elapsedRealtime();
            final int helloMin = checkIntervalMin;
            sends.offer(() -> service.powerHello(helloMin)); // F-056: never on this thread
        } else if (close && !always()) {
            event("Sleep check: PC says sleep on");
            closeWindow();
        }
    }

    /** When the last hello asked for by {@link #helloSoon} went (worker thread). */
    private long soonHelloAt;
    /** How soon after a camera picture's pieces left the hello follows that lets the PC say "sleep on". */
    static final long HELLO_SOON_MS = 300;

    /**
     * 2026-11-25: a PC was sent the camera picture it asked for (Udp's sender thread) - and holds back its "sleep on"
     * until it has it. A hello shortly after, so the timed window doesn't wait for its next one (3 s off) to close.
     */
    static void helloSoon() {
        PowerMode p = current;
        if (p == null) return;
        try {
            p.worker.schedule(guarded("the hello after a picture", p::soonHello), HELLO_SOON_MS, TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // the service stopped
        }
    }

    private void soonHello() {
        if (!sleeping() || !checking || always()) return;
        long now = SystemClock.elapsedRealtime();
        if (now - soonHelloAt < 1000) return; // one for several PCs' asks
        soonHelloAt = now;
        lastHelloAt = now;
        final int helloMin = checkIntervalMin;
        sends.offer(() -> service.powerHello(helloMin)); // F-056: never on this thread
    }

    /** The window's hello task, every HELLO_GAP_MS (worker thread). */
    private void windowHello() {
        if (!checking) return;
        long now = SystemClock.elapsedRealtime();
        boolean byAlarm = alarmHellos();
        if (byAlarm && !burstDone && now - windowOpenedAt > SleepCheck.ALWAYS_HELLO_BURST_MS) {
            // pc.50: the burst is over - the minute's hellos come from the alarm, and the processor may sleep
            burstDone = true;
            scheduleAlarm(service, Math.max(1000, lastHelloAt + SleepCheck.ALWAYS_HELLO_MS - now));
            // pc.50: and this task ends with it (it ran on to the window's end, doing nothing). The window's poll stays:
            // it is what sees the PC's Connect and wakes the phone - it runs only while a packet or an alarm has the
            // processor up
            if (helloPending != null) helloPending.cancel(false);
            helloPending = null;
            releaseWindowLock();
            return;
        }
        if (!SleepCheck.helloDue(always(), byAlarm, now - windowOpenedAt, lastHelloAt == 0 ? Long.MAX_VALUE : now - lastHelloAt)) return;
        if (always() && !byAlarm) acquireWindowLock(service, SleepCheck.ALWAYS_HELLO_MS + WINDOW_LOCK_SPARE_MS);
        lastHelloAt = now;
        final int helloMin = checkIntervalMin;
        sends.offer(() -> service.powerHello(helloMin)); // F-056: never on this thread
    }

    /** The PC answered the hello: sleep on (the window closes now) or wake. */
    static void sleepAnswer(boolean wake) {
        PowerMode p = current;
        if (p == null) return;
        p.worker.execute(guarded("the PC's answer", () -> {
            if (!p.sleeping() || !p.checking) return;
            if (wake) p.wake("PC called");
            else if (!p.always()) { // always listening (pc.39): the window stays open whatever the PC says
                if (SnapshotTaker.capturing()) { // 2026-11-25: the camera's picture first - its hello follows
                    p.closeAfterSnapshot = true;
                    return;
                }
                p.event("Sleep check: PC says sleep on");
                p.closeWindow();
            }
        }));
    }

    private void pollWindow() {
        if (!sleeping() || !checking) {
            cancelPending();
            return;
        }
        if (service.isPcConnected()) {
            wake("PC called");
            return;
        }
        if (!always() && SystemClock.elapsedRealtime() - windowOpenedAt >= CHECK_WINDOW_MS) closeWindow();
    }

    private void closeWindow() {
        cancelPending();
        checking = false;
        asleep = true;
        // pc.50: the next check one interval after this window OPENED, not after it closed - a window nobody answered
        // put every later check its own length further on (10 s each), and a PC that counts the checks from the last one
        // it heard sent its Connects ever earlier than the window they were meant for
        long interval = checkIntervalMin * 60_000L;
        long sinceOpened = windowOpenedAt == 0 ? 0 : SystemClock.elapsedRealtime() - windowOpenedAt;
        if (sinceOpened > 0 && sinceOpened <= CHECK_WINDOW_MS + WINDOW_LOCK_SPARE_MS && interval - sinceOpened >= 5000) interval -= sinceOpened;
        nextCheckAt = System.currentTimeMillis() + interval;
        scheduleAlarm(service, interval); // pc.50: before the socket closes - whatever that does, the next check is set
        try {
            service.powerListenEnd();
            service.powerSleepOn(nextCheckAt);
        } catch (RuntimeException e) {
            log("Sleep check: closing the window: " + e);
        }
        event("Sleep check: no PC; next check " + time(service, nextCheckAt));
        releaseWindowLock(); // in overwatch the service's own lock keeps the CPU up for the camera
    }

    private void cancelPending() {
        if (pending != null) pending.cancel(false);
        pending = null;
        if (helloPending != null) helloPending.cancel(false);
        helloPending = null;
    }

    private void acquireWindowLock(Context context) {
        acquireWindowLock(context, CHECK_WINDOW_MS + WINDOW_LOCK_SPARE_MS); // a window that never closes still lets go
    }

    /**
     * Held for timeoutMs from now. Not reference counted, so asking again while it is held renews the timeout (pc.39:
     * an always-listening window's hellos keep it from lapsing, and a stuck worker still lets it go).
     */
    private synchronized void acquireWindowLock(Context context, long timeoutMs) {
        try {
            if (windowLock == null) {
                PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
                if (pm == null) return;
                windowLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DRAUPNE:sleepCheck");
                windowLock.setReferenceCounted(false);
            }
            // pc.50: never shortened - asking again resets the timeout, and a 1 s ask (a name reply) cut a Connect's 3 s
            long until = android.os.SystemClock.elapsedRealtime() + timeoutMs;
            if (windowLock.isHeld() && until <= lockUntil) return;
            lockUntil = until;
            windowLock.acquire(timeoutMs);
        } catch (Exception e) {
            log("Sleep check wake lock error: " + e);
        }
    }

    private synchronized void releaseWindowLock() {
        try {
            lockUntil = 0;
            if (windowLock != null && windowLock.isHeld()) windowLock.release();
        } catch (Exception e) {
            log("Sleep check wake lock release error: " + e);
        }
    }

    private static void event(String text) {
        lastEvent = text;
        log("Power: " + text);
    }

    static String name(int mode) {
        switch (mode) {
            case STANDBY:
                return "standby";
            case DEEP_SLEEP:
                return "deep sleep";
            case OVERWATCH:
                return "overwatch";
            default:
                return "normal";
        }
    }

    /** HH:MM as the phone shows times. */
    static String time(Context context, long at) {
        return android.text.format.DateFormat.getTimeFormat(context).format(new Date(at));
    }

    // ---- the alarm ----

    private static PendingIntent alarmIntent(Context context) {
        Intent intent = new Intent(context, PowerAlarmReceiver.class);
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /**
     * The next check. setExactAndAllowWhileIdle fires in doze too (setAlarmClock would as well, but shows an alarm
     * icon in the status bar and is meant for alarm clocks); without the exact-alarm permission (Android 12 and up,
     * asked for from the activity; pc.50: USE_EXACT_ALARM in the manifest allows them from Android 13 on without
     * asking) the inexact kind, which doze may hold back for minutes.
     * <p>
     * pc.50: in inMs from now, on the clock that counts through sleep and never steps (ELAPSED_REALTIME_WAKEUP; it was
     * a wall time on RTC_WAKEUP - a correction of the phone's clock moved the check with it). One alarm: a new one
     * takes the last one's place.
     */
    private static void scheduleAlarm(Context context, long inMs) {
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        PendingIntent pi = alarmIntent(context);
        long in = Math.max(0, inMs);
        long at = SystemClock.elapsedRealtime() + in;
        String shown = time(context, System.currentTimeMillis() + in);
        try {
            if (canExactAlarms(context)) {
                am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi);
                log("Sleep check alarm set (exact) for " + shown);
            } else {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi);
                log("Sleep check alarm set (inexact: exact alarms not allowed) for " + shown);
            }
        } catch (SecurityException e) {
            log("Sleep check alarm error: " + e);
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi);
        }
    }

    private static void cancelAlarm(Context context) {
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am != null) am.cancel(alarmIntent(context));
    }

    // ---- what the phone may do (the caps byte, and the status card's lines) ----

    static ComponentName adminComponent(Context context) {
        return new ComponentName(context, PowerAdminReceiver.class);
    }

    /** Whether the app is a device admin with force-lock: it can turn the screen off itself in deep sleep. */
    static boolean isDeviceAdmin(Context context) {
        DevicePolicyManager dpm = (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
        return dpm != null && dpm.isAdminActive(adminComponent(context));
    }

    /** The system's "activate device admin" screen, with why. */
    static Intent addDeviceAdminIntent(Context context) {
        return new Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComponent(context))
                .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, context.getString(R.string.dd_power_admin_why));
    }

    /** Whether exact alarms may be set: always before Android 12, the pilot's choice from then on. */
    static boolean canExactAlarms(Context context) {
        if (Build.VERSION.SDK_INT < 31) return true;
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        return am != null && am.canScheduleExactAlarms();
    }

    /** Whether the app is off the battery optimisation list: in doze it may then use the network during a check. */
    static boolean ignoresBatteryOptimisation(Context context) {
        PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        return pm != null && pm.isIgnoringBatteryOptimizations(context.getPackageName());
    }

    static int caps(Context context) {
        int caps = 0;
        if (isDeviceAdmin(context)) caps |= PcLinkStats.CAP_DEVICE_ADMIN;
        if (canExactAlarms(context)) caps |= PcLinkStats.CAP_EXACT_ALARMS;
        if (ignoresBatteryOptimisation(context)) caps |= PcLinkStats.CAP_NO_BATTERY_OPTIMISATION;
        // pc.36: overwatch can watch - unless the internal camera refused the motion detection's picture
        Config config = MainActivity.config;
        if (config != null && (config.isUseUsbCamera() || !InternalCamera.analysisRefused(config.getCameraId()))) caps |= PcLinkStats.CAP_OVERWATCH;
        return caps;
    }
}
