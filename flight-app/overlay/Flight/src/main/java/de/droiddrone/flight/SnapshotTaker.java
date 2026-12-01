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

import android.content.Context;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import de.droiddrone.common.PowerFloor;
import de.droiddrone.common.SleepSnapshot;
import de.droiddrone.common.WatchRun;

/**
 * 2026-11-25 (the pilot: a picture from the camera with each check-in of deep sleep and overwatch, taken every 30 min,
 * for the PCs' map): the one picture a sleeping phone keeps ({@link SleepSnapshot}), taken again when the last try is
 * 30 min old.
 * <ul>
 * <li>Overwatch: one of the motion detection's own pictures ({@link MotionWatch} hands each to {@link #offer}) - its
 * camera runs anyway, nothing more is switched on.</li>
 * <li>Deep sleep: the camera is off. At a check-in when one is due ({@link PowerMode}) it is opened for the picture
 * alone (overwatch's watch-only session, the detection's small picture), the picture taken
 * {@link SleepSnapshot#SETTLE_MS} after the first (its exposure found), and closed again - after
 * {@link SleepSnapshot#CAPTURE_MAX_MS} at the latest, picture or not, under a wake lock of its own that ends with it.</li>
 * </ul>
 * A sleep that begins drops the picture of before ({@link #sleepBegins}): the drone may have flown somewhere else since.
 * Each check-in says which picture this is (Udp.sendSleepHello), and a PC that hasn't it asks (Udp.onSnapshotGet).
 */
final class SnapshotTaker {
    /** One picture: its id (the wall time it was taken: told apart only), the JPEG, when it was taken (elapsedRealtime). */
    static final class Shot {
        final long id;
        final byte[] jpeg;
        final long takenAt;

        Shot(long id, byte[] jpeg, long takenAt) {
            this.id = id;
            this.jpeg = jpeg;
            this.takenAt = takenAt;
        }
    }

    /** A deep sleep's camera run for one picture. */
    private static final class Run {
        final DDService service;
        final Consumer<Boolean> done;
        final long startedAt;
        volatile boolean taken;
        // the worker thread's
        boolean ended, cameraOn;
        ScheduledFuture<?> ticking;
        PowerManager.WakeLock lock;

        Run(DDService service, Consumer<Boolean> done, long startedAt) {
            this.service = service;
            this.done = done;
            this.startedAt = startedAt;
        }
    }

    private static volatile Shot shot;
    /** The last try (elapsedRealtime); SleepSnapshot.NEVER since the sleep began. */
    private static volatile long triedAt = SleepSnapshot.NEVER;
    private static volatile Run run;
    /** The camera's pictures as they come (the analysis thread's): the first of this run of them, and the last. */
    private static long firstAt, lastAt;
    private static final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(() -> {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
            r.run();
        }, "sleepSnapshot");
        t.setDaemon(true);
        return t;
    });

    private SnapshotTaker() {
    }

    /** The picture this phone has now; null: none since the sleep began. */
    static Shot current() {
        return shot;
    }

    /** The check-in's block for it (SleepSnapshot.block); null: none to say. */
    static byte[] block() {
        Shot s = shot;
        if (s == null) return null;
        return SleepSnapshot.block(s.id, (SystemClock.elapsedRealtime() - s.takenAt) / 1000, s.jpeg.length);
    }

    /** A deep sleep's run has the camera now (MotionWatch is ticked from here meanwhile). */
    static boolean capturing() {
        return run != null;
    }

    /** A sleep begins (PowerMode.fallAsleep): the picture of before goes - the next check-in (or overwatch's camera) takes one. */
    static void sleepBegins() {
        abort("a new sleep");
        shot = null;
        triedAt = SleepSnapshot.NEVER;
    }

    /**
     * Each of the motion detection's pictures (MotionWatch's analysis thread; I420 planes, w x h, reused after this
     * returns). Taken for a deep sleep's run, or in overwatch asleep when one is due; else back at once.
     */
    static void offer(byte[] y, byte[] u, byte[] v, int w, int h, long wallMs, long monoMs) {
        Run r = run;
        boolean watch = r == null && PowerMode.mode() == PowerMode.OVERWATCH && (PowerMode.isAsleep() || PowerMode.isChecking());
        if (r == null && !watch) return;
        // a gap (the camera opened again) or a run of its own starts the count to the settled picture anew
        if (lastAt == 0 || monoMs - lastAt > WatchRun.GAP_MS || r != null && firstAt < r.startedAt) firstAt = monoMs;
        lastAt = monoMs;
        if (monoMs - firstAt < SleepSnapshot.SETTLE_MS) return;
        if (r != null ? r.taken : !SleepSnapshot.due(triedAt, monoMs)) return;
        if (watch) triedAt = monoMs; // overwatch: one try per 30 min; a run counts from its start
        byte[] jpeg = jpeg(y, u, v, w, h);
        if (jpeg == null) return; // a run tries the next picture until its time is up
        shot = new Shot(wallMs, jpeg, monoMs);
        log("Snapshot: " + w + "x" + h + ", " + jpeg.length + " bytes" + (watch ? " (overwatch)" : ""));
        if (r != null) r.taken = true;
    }

    /** Deep sleep, at a check-in: a picture is due, and the camera may be opened for it. */
    static boolean dueInDeepSleep(DDService service) {
        if (run != null || !SleepSnapshot.due(triedAt, SystemClock.elapsedRealtime())) return false;
        // pc.36's floor (battery under 20 %, or hot): no camera for a picture either. G8 (review 2026-11-25): read now,
        // at each check (PowerFloor) - the floor's last drop (PowerMode.floorReason) let a phone put straight into deep
        // sleep at 5 % or hot open its camera, and kept one dropped once from any picture until the app restarted
        int[] r = service.batteryReadings();
        int bar = PowerFloor.oneReading(r[0], r[1] != 0, r[2], r[3]);
        if (bar != PowerFloor.REASON_NONE) log("Snapshot: none (" + PowerFloor.describe(bar) + ")");
        return bar == PowerFloor.REASON_NONE;
    }

    /**
     * Deep sleep: the camera opened for one picture and closed again; done.accept(taken) on this class's thread at the
     * end. False: not started (one runs, or none due).
     */
    static boolean capture(DDService service, Consumer<Boolean> done) {
        final Run r;
        synchronized (SnapshotTaker.class) {
            if (service == null || !dueInDeepSleep(service)) return false;
            r = new Run(service, done, SystemClock.elapsedRealtime());
            triedAt = r.startedAt;
            run = r;
        }
        worker.execute(() -> start(r));
        return true;
    }

    /** The run ends now, its picture or not (woken, a new sleep, the service stops); the camera closes. */
    static void abort(String why) {
        final Run r;
        synchronized (SnapshotTaker.class) {
            r = run;
            if (r == null) return;
            run = null;
        }
        worker.execute(() -> end(r, false, why));
    }

    private static void start(Run r) {
        if (run != r || r.ended) return; // ended before it began
        r.lock = wakeLock(r.service, SleepSnapshot.CAPTURE_MAX_MS + 2000);
        log("Snapshot: the camera on for a picture (deep sleep)");
        MotionWatch.snapshot(true);
        r.cameraOn = true;
        r.service.sleepSnapshotCamera(true);
        r.ticking = worker.scheduleAtFixedRate(() -> tick(r), 100, 100, TimeUnit.MILLISECONDS);
    }

    /** Every 0.1 s of a run: the detection's picture switched on (as overwatch's tick does), and the end looked for. */
    private static void tick(Run r) {
        try {
            if (r.ended) return;
            if (r.taken) {
                end(r, true, null);
                return;
            }
            if (SystemClock.elapsedRealtime() - r.startedAt >= SleepSnapshot.CAPTURE_MAX_MS) {
                end(r, false, "no picture in " + SleepSnapshot.CAPTURE_MAX_MS / 1000 + " s");
                return;
            }
            MotionWatch.tick(r.service.fcArmedState() == FcArmedState.DISARMED, r.service.camera());
        } catch (Throwable e) { // never a camera left on: the run ends
            end(r, false, e.toString());
        }
    }

    private static void end(Run r, boolean taken, String why) {
        if (r.ended) return;
        r.ended = true;
        if (r.ticking != null) r.ticking.cancel(false);
        synchronized (SnapshotTaker.class) {
            if (run == r) run = null;
        }
        if (r.cameraOn) {
            MotionWatch.snapshot(false);
            try {
                MotionWatch.tick(r.service.fcArmedState() == FcArmedState.DISARMED, r.service.camera()); // its picture off
            } catch (RuntimeException e) {
                log("Snapshot: " + e);
            }
            // never overwatch's camera: it opens its own after a countdown, its "on" queued after this "off"
            if (!Overwatch.isWatching()) r.service.sleepSnapshotCamera(false);
        }
        Shot s = shot;
        log(taken && s != null ? "Snapshot: taken, the camera off" : "Snapshot: none (" + why + ")" + (r.cameraOn ? ", the camera off" : ""));
        if (r.lock != null) {
            try {
                // not let go at once: a little more for what the end sets off (the camera's close on its own thread,
                // PowerMode's hello with the new picture - listening in deep sleep nothing else keeps the processor up)
                r.lock.acquire(END_LOCK_MS);
            } catch (RuntimeException ignored) {
                // it lets go by its first timeout
            }
        }
        if (r.done != null) {
            try {
                r.done.accept(taken);
            } catch (RuntimeException e) {
                log("Snapshot: " + e);
            }
        }
    }

    /** How long the run's wake lock outlasts its end. */
    private static final long END_LOCK_MS = 2000;

    private static PowerManager.WakeLock wakeLock(Context context, long ms) {
        try {
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            if (pm == null) return null;
            PowerManager.WakeLock l = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DRAUPNE:snapshot");
            l.setReferenceCounted(false);
            l.acquire(ms); // lets go by itself should the run never end
            return l;
        } catch (RuntimeException e) {
            log("Snapshot wake lock error: " + e);
            return null;
        }
    }

    /**
     * I420 to NV21 to a JPEG (Android's own encoder), at the first of SleepSnapshot.QUALITIES that keeps it to
     * MAX_BYTES; null when none could be made.
     */
    static byte[] jpeg(byte[] y, byte[] u, byte[] v, int w, int h) {
        try {
            int frame = w * h;
            byte[] nv21 = new byte[frame + frame / 2];
            System.arraycopy(y, 0, nv21, 0, frame);
            int q = frame / 4;
            for (int i = 0, o = frame; i < q && o + 1 < nv21.length; i++) {
                nv21[o++] = v[i];
                nv21[o++] = u[i];
            }
            YuvImage image = new YuvImage(nv21, ImageFormat.NV21, w, h, null);
            byte[] out = null;
            for (int quality : SleepSnapshot.QUALITIES) {
                ByteArrayOutputStream b = new ByteArrayOutputStream(16 * 1024);
                if (!image.compressToJpeg(new Rect(0, 0, w, h), quality, b)) return null;
                out = b.toByteArray();
                if (out.length <= SleepSnapshot.MAX_BYTES) break;
            }
            return out != null && SleepSnapshot.keeps(out.length) ? out : null;
        } catch (RuntimeException e) {
            return null;
        }
    }
}
