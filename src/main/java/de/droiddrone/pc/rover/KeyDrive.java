package de.droiddrone.pc.rover;

import de.droiddrone.rover.RoverRules;

import java.awt.event.KeyEvent;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * The keyboard as a controller, the pattern of the DEMO wedge's keys (gui/WedgeDemo: a set of keys held, cleared the
 * moment the window loses the focus, nothing while a text field takes the typing) turned into the pad's reading, so
 * DriveInput's rules for the pad hold for the keys word for word:
 * <ul>
 * <li>W forward, S reverse: the throttle rises to full over {@link #THROTTLE_RAMP_MS} while held and is at the centre
 * the moment the key is let go; both held: the centre.</li>
 * <li>A left, D right: the steering, over {@link #STEER_RAMP_MS}; let go: straight at once.</li>
 * <li>Arrows aim the camera, Page Up / Page Down zoom in / out, Home looks forward.</li>
 * <li>Round 4 (the pilot: no STOP, no GO): Enter held 1 s arms / disarms (the pad's Menu; a locked rover: unlocks).
 * Space cancels a self-driving action (and nothing else). Backspace is the pad's View: held 2 s on a disarmed rover
 * LOCK, a tap cancels a self-driving action too.</li>
 * </ul>
 * In doubt - the window loses the focus, a key comes with Ctrl, Alt or the Windows key (its release may come as another
 * key), the typing goes to a text field, KEYS switched off - every key is let go at once ({@link #clear}): neutral.
 * The keys only drive while the pilot has switched them on ({@link #on}); which source drives is RoverDriving's.
 * <p>
 * Threads: press / release / clear on the window's; {@link #reading} on the joystick thread (one reader).
 */
public final class KeyDrive {
    public static final long THROTTLE_RAMP_MS = 800, STEER_RAMP_MS = 300;
    /** The camera's rate while an arrow is held, percent. */
    public static final int AIM_RATE = 60;
    static final int[] KEYS = {KeyEvent.VK_W, KeyEvent.VK_S, KeyEvent.VK_A, KeyEvent.VK_D, KeyEvent.VK_LEFT, KeyEvent.VK_RIGHT,
            KeyEvent.VK_UP, KeyEvent.VK_DOWN, KeyEvent.VK_SPACE, KeyEvent.VK_ENTER, KeyEvent.VK_PAGE_UP, KeyEvent.VK_PAGE_DOWN,
            KeyEvent.VK_HOME, KeyEvent.VK_BACK_SPACE};

    /** The window's thread must have proved itself alive within this, or every key is let go (a frozen window). */
    public static final long ALIVE_MS = 250;
    /** The word for a stall's let-go. */
    public static final String STALLED = "window stalled";
    /**
     * Review R4-9: a key held must be refreshed by Windows' auto-repeat (KEY_PRESSED again and again: after the repeat
     * delay, 250 ms to 1 s by the Control Panel's setting - this PC: about 500 ms - then up to 30 a second; only the key
     * pressed last repeats). No key event for this long while a key is held: its release may have been lost - every key
     * is let go. The price: W held while A was pressed and let go again stops repeating; it is let go and W is pressed again.
     */
    public static final long NO_REPEAT_MS = 1500;
    public static final String NO_REPEAT = "no key repeat - press again";
    /** The newest key event (a press or Windows' repeat of one). */
    private volatile long keyEventAt = Long.MIN_VALUE / 2;
    /**
     * The keyboard's real state (Windows: GetAsyncKeyState), asked each poll for every key held: a key it says is up is
     * let go at once - every lost release is caught, and W held while A is tapped drives on. Null: none here (not
     * Windows, or it failed): the NO_REPEAT_MS rule instead.
     */
    private volatile KeyState real;
    private volatile Consumer<String> realLog;

    /** The real key state to ask (null: none - the repeat rule), and where to say once that it failed. */
    public void realState(KeyState state, Consumer<String> log) {
        real = state;
        realLog = log;
    }

    /** The real key state is asked (false: the repeat rule holds). */
    public boolean realStateUsed() {
        return real != null;
    }

    /** When the window's thread last proved itself alive (its timer, a key event, KEYS switched on). */
    private volatile long aliveAt = Long.MIN_VALUE / 2;
    /** Keys let go by a stall while held: they count again only once seen released (a repeat from before is no press). */
    private final java.util.Set<Integer> stale = ConcurrentHashMap.newKeySet();

    /**
     * A window watches the keys (its timer has stamped once): from then on they count only while it stamps. In the app
     * always - the keys reach here only through the rover panel, whose timer runs while it is in the window; without
     * one (a test, a bench) nothing is judged.
     */
    private volatile boolean watched;

    /** The window's thread is alive now (its timer, every 50 ms). */
    public void alive(long now) {
        aliveAt = now;
        watched = true;
    }

    private volatile boolean on;
    private volatile long onAt = Long.MIN_VALUE;
    /** The keys held, each with when it went down (the window's clock = DriveInput's). */
    private final Map<Integer, Long> down = new ConcurrentHashMap<>();
    private volatile String doubt;
    /** Presses of Enter, Space and Home so far: a tap shorter than a poll still counts (a STOP is never missed). */
    private final java.util.concurrent.atomic.AtomicInteger enters = new java.util.concurrent.atomic.AtomicInteger(),
            spaces = new java.util.concurrent.atomic.AtomicInteger(), homes = new java.util.concurrent.atomic.AtomicInteger();
    // the reader's own (the joystick thread): the counts at its last reading
    private int lastEnters, lastSpaces, lastHomes;

    /** A key the keys drive with (the window takes these from everything else while KEYS is on). */
    public static boolean isDriveKey(int code) {
        for (int k : KEYS) if (k == code) return true;
        return false;
    }

    /** KEYS switched on or off by the pilot (every key let go either way). */
    public synchronized void on(boolean on, long now) {
        down.clear();
        stale.clear();
        this.on = on;
        if (on) {
            onAt = now;
            aliveAt = now; // switched on on the window's thread: alive
        }
    }

    public boolean on() {
        return on;
    }

    /** When KEYS was last switched on (Long.MIN_VALUE: never). */
    public long onAt() {
        return onAt;
    }

    /** A key went down (a held key's repeats change nothing: its first press counts). Only while KEYS is on. */
    public synchronized void press(int code, long now) {
        if (!on || !isDriveKey(code)) return;
        aliveAt = now; // a key event: the window's thread runs - a press is never judged stale (no delay added)
        keyEventAt = now; // R4-9: a held key's repeats keep every held key
        if (stale.contains(code)) return; // held through a stall: let go first
        if (down.putIfAbsent(code, now) == null) {
            if (code == KeyEvent.VK_ENTER) enters.incrementAndGet();
            if (code == KeyEvent.VK_SPACE || code == KeyEvent.VK_BACK_SPACE) spaces.incrementAndGet(); // View: STOP on the press
            if (code == KeyEvent.VK_HOME) homes.incrementAndGet();
        }
        doubt = null;
    }

    public synchronized void release(int code) {
        down.remove(code);
        stale.remove(code);
    }

    /** In doubt: every key let go at once (neutral); why, for the screen (null: no word). */
    public synchronized void clear(String why) {
        boolean any = !down.isEmpty();
        down.clear();
        if (why != null && any) doubt = why;
    }

    /** Why the keys were last let go by themselves (focus lost ...), until the next press; null: none. */
    public String doubt() {
        return doubt;
    }

    public boolean anyDown() {
        return !down.isEmpty();
    }

    boolean held(int code) {
        return down.containsKey(code);
    }

    /** 0..1: how far a held key has ramped up (0 not held). */
    private double ramp(int code, long now, long rampMs) {
        Long at = down.get(code);
        if (at == null) return 0;
        return Math.max(0, Math.min(1, (now - at) / (double) rampMs));
    }

    private long heldMs(int code, long now) {
        Long at = down.get(code);
        return at == null ? 0 : Math.max(0, now - at);
    }

    /**
     * The window's thread has not proved itself alive within ALIVE_MS (frozen: a release could not come): every key held
     * is let go, and counts again only once seen released. One volatile read when nothing is held.
     */
    private void stallRule(long now) {
        if (!watched || down.isEmpty() || now - aliveAt <= ALIVE_MS) return;
        synchronized (this) {
            if (down.isEmpty() || now - aliveAt <= ALIVE_MS) return;
            stale.addAll(down.keySet());
            down.clear();
            doubt = STALLED;
        }
    }

    /**
     * Each poll while keys are held: the real state asked for each; a key it says is up is let go (never one set down).
     * A query that throws: the repeat rule from then on, said once.
     */
    private void realRule() {
        KeyState k = real;
        if (k == null || down.isEmpty()) return;
        try {
            for (Integer code : down.keySet()) if (!k.down(code)) release(code);
        } catch (RuntimeException | Error e) {
            real = null;
            Consumer<String> log = realLog;
            if (log != null) log.accept("Keys: the key query failed (" + e.getClass().getSimpleName()
                    + ") - a held key is kept by the keyboard's repeats from now on.");
        }
    }

    /** R4-9: no key event for NO_REPEAT_MS while a key is held: every key let go (watched as the stall rule). */
    private void repeatRule(long now) {
        if (real != null) return; // the real state catches every lost release
        if (!watched || down.isEmpty() || now - keyEventAt <= NO_REPEAT_MS) return;
        synchronized (this) {
            if (down.isEmpty() || now - keyEventAt <= NO_REPEAT_MS) return;
            down.clear();
            doubt = NO_REPEAT;
        }
    }

    /**
     * KEYS is on but a pad or a radio drives - Space (or Backspace, View) still cancels a self-driving action: whether one
     * was pressed since the last look. The other presses of that time are dropped, so none acts later when the keys drive
     * (one reader: the joystick thread, as reading).
     */
    public boolean takeCancel() {
        int e = enters.get(), sp = spaces.get(), h = homes.get();
        boolean stop = sp != lastSpaces;
        lastEnters = e;
        lastSpaces = sp;
        lastHomes = h;
        return stop;
    }

    /** The keys now as the pad's reading (one reader: the joystick thread). */
    public PadReading reading(long now) {
        stallRule(now);
        realRule();
        repeatRule(now);
        boolean w = held(KeyEvent.VK_W), s = held(KeyEvent.VK_S);
        double throttle = w && s ? 0 : w ? ramp(KeyEvent.VK_W, now, THROTTLE_RAMP_MS) : s ? -ramp(KeyEvent.VK_S, now, THROTTLE_RAMP_MS) : 0;
        boolean a = held(KeyEvent.VK_A), d = held(KeyEvent.VK_D);
        double steer = a && d ? 0 : d ? ramp(KeyEvent.VK_D, now, STEER_RAMP_MS) : a ? -ramp(KeyEvent.VK_A, now, STEER_RAMP_MS) : 0;
        int yaw = (held(KeyEvent.VK_RIGHT) ? AIM_RATE : 0) - (held(KeyEvent.VK_LEFT) ? AIM_RATE : 0);
        int pitch = (held(KeyEvent.VK_UP) ? AIM_RATE : 0) - (held(KeyEvent.VK_DOWN) ? AIM_RATE : 0);
        boolean in = held(KeyEvent.VK_PAGE_UP), out = held(KeyEvent.VK_PAGE_DOWN);
        int zoom = in == out ? 0 : in ? 100 : -100;
        // round 4: Backspace = View (held: LOCK); Space only its tap (the self-driving's cancel), never a hold
        boolean enter = held(KeyEvent.VK_ENTER), view = held(KeyEvent.VK_BACK_SPACE);
        int e = enters.get(), sp = spaces.get(), h = homes.get();
        boolean enterPressed = e != lastEnters, spacePressed = sp != lastSpaces, homePressed = h != lastHomes;
        lastEnters = e;
        lastSpaces = sp;
        lastHomes = h;
        return new PadReading(us(steer), us(throttle), !w && !s, yaw, pitch, zoom,
                homePressed ? java.util.Set.of(PadButtons.Act.CAM_FORWARD) : java.util.Set.of(),
                enterPressed, enter, heldMs(KeyEvent.VK_ENTER, now), spacePressed, view, heldMs(KeyEvent.VK_BACK_SPACE, now), true);
    }

    private static int us(double v) {
        return RoverRules.NEUTRAL_US + (int) Math.round(500 * Math.max(-1, Math.min(1, v)));
    }
}
