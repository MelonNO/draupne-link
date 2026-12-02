package de.droiddrone.rover.pi.park;

import de.droiddrone.common.PacketIds;
import de.droiddrone.common.SleepCheck;
import de.droiddrone.rover.pi.PiPart;
import de.droiddrone.rover.pi.health.CommandRunner;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;

/**
 * DEEP SLEEP of the rover's Pi, as a phone's (POWER_MODE mode 2, the PC's DEEP SLEEP): refused while the rover isn't
 * known DISARMED; a countdown of {@link #COUNTDOWN_S} s (PHONE_POWER says it, as the phone's three); then the Pi's
 * clock alarm is set for the next check-in and the Pi halts - the Pi 5 powers its processor off and its clock starts
 * it again. After the start the program checks in as a sleeping phone does: SLEEP_HELLO to the PC that put it to sleep,
 * 1.5 s apart, then 3 s apart, for a {@link #WINDOW_MS} window; the PC's SLEEP_ANSWER wake (or a pilot's session) keeps
 * it awake, "sleep on" or no answer sends it back to sleep until the next check-in.
 *
 * <p>The alarm and the halt need root: the program (a plain user service) runs ONE helper the system install provides
 * ({@link #HELPER}: {@code sudo -n} with a sudoers line for that file only) through a {@link CommandRunner}; tests give
 * a made-up runner. NOT PROVEN on a real Pi: the helper, the sudoers line, the Pi 5's wake on its clock after a halt
 * on the rover's power, the start time.
 *
 * <p>The state that outlives the halt is {@code <state>/sleep-state} (the PC's address and port, the interval); it is
 * removed when the rover is woken. Threads: the countdown and the check-in window run on a thread of their own.
 */
public final class DeepSleep {
    /** The countdown before the halt (the phone: three PHONE_POWER records, 1 s apart). */
    public static final int COUNTDOWN_S = 3;
    /** The check-in window after the start (the phone's pc.50: 10 s). */
    public static final long WINDOW_MS = 10_000;
    /** The Pi's start until the program checks in (measured on the real Pi: 17 s; with Tailscale's way up more). */
    public static final int START_S = 40;
    /** The system install's helper: {@code draupne-rover-sleep <seconds>} sets the clock alarm that far ahead and halts. */
    public static final String HELPER = "/usr/local/sbin/draupne-rover-sleep";
    static final String STATE_FILE = "sleep-state";

    /** What the deep sleep needs of the core beyond the host. */
    public interface Env {
        /** The pilot PC's link address now; null: none. */
        InetSocketAddress pilot();

        /** A PHONE_POWER record to the pilot (mode, interval, sleepInS). */
        void phonePower(int mode, int intervalMin, int sleepInS);

        /** A packet from the Pi's link port (PiLink.sendTo): the check-in; the PC's answer comes back there. */
        boolean sendTo(InetSocketAddress to, byte[] packet);
    }

    private final Env env;
    private final CommandRunner runner;
    private final List<String> helper;
    private PiPart.Host host;
    private volatile boolean sleeping, checkingIn, awakeAsked;
    private volatile String lastSay = "";
    /** The check-in's PC (only its answer counts) and its answer: -1 none, 0 sleep on, 1 wake. */
    private volatile InetSocketAddress askedPc;
    private volatile int answer = -1;

    public DeepSleep(Env env, CommandRunner runner) {
        this(env, runner, List.of("sudo", "-n", HELPER));
    }

    /** @param helper the alarm-and-halt command before its seconds (tests: anything) */
    public DeepSleep(Env env, CommandRunner runner, List<String> helper) {
        this.env = env;
        this.runner = runner;
        this.helper = helper;
    }

    /** The program starts: a sleep-state left from before means it woke from deep sleep - the check-in, on its own thread. */
    public void start(PiPart.Host host) {
        this.host = host;
        Properties p = state();
        if (p == null) return;
        checkingIn = true;
        Thread t = new Thread(() -> checkIn(p), "roverSleepCheckIn");
        t.setDaemon(true);
        t.start();
    }

    /**
     * The PC's DEEP SLEEP (POWER_MODE mode 2).
     * @return false: refused (not known DISARMED)
     */
    public boolean request(int intervalMin) {
        if (sleeping) return true;
        if (host == null || host.fc() == null || !host.fc().disarmedKnown()) {
            log("DEEP SLEEP refused: the rover is not known DISARMED");
            return false;
        }
        InetSocketAddress pc = env.pilot();
        int interval = Math.max(1, Math.min(254, SleepCheck.checkInMinutes(intervalMin)));
        sleeping = true;
        awakeAsked = false;
        Thread t = new Thread(() -> countdownAndSleep(pc, interval), "roverSleep");
        t.setDaemon(true);
        t.start();
        return true;
    }

    /** The PC asked normal (or woke it) during the countdown: no sleep. */
    public void cancel() {
        awakeAsked = true;
    }

    public boolean sleeping() {
        return sleeping;
    }

    public boolean checkingIn() {
        return checkingIn;
    }

    private void countdownAndSleep(InetSocketAddress pc, int interval) {
        try {
            for (int i = COUNTDOWN_S; i >= 1; i--) {
                env.phonePower(2, interval, i);
                Thread.sleep(1000);
                if (awakeAsked || host.fc() == null || !host.fc().disarmedKnown()) {
                    log("DEEP SLEEP called off" + (awakeAsked ? "" : ": the rover is not known DISARMED"));
                    sleeping = false;
                    env.phonePower(0, interval, 0);
                    return;
                }
            }
            saveState(pc, interval);
            sleepNow(interval);
        } catch (InterruptedException e) {
            sleeping = false;
        }
    }

    /** The alarm for the next check-in, then the halt (through the helper). */
    void sleepNow(int intervalMin) {
        int seconds = Math.max(60, intervalMin * 60 - START_S);
        log("DEEP SLEEP: the clock alarm in " + seconds + " s, then halt");
        java.util.ArrayList<String> cmd = new java.util.ArrayList<>(helper);
        cmd.add(String.valueOf(seconds));
        CommandRunner.Result r = runner.run(cmd, 15_000);
        if (!r.ok()) {
            log("DEEP SLEEP failed (" + r.exit() + "): " + r.out().trim() + " - the rover stays awake");
            sleeping = false;
            clearState();
            env.phonePower(0, intervalMin, 0); // the PC hears it stays awake
        }
    }

    /** After the start: SLEEP_HELLO to the PC for the window; wake or sleep on. */
    private void checkIn(Properties p) {
        try {
            InetSocketAddress pc = new InetSocketAddress(InetAddress.getByName(p.getProperty("pc")), Integer.parseInt(p.getProperty("port")));
            int interval = Integer.parseInt(p.getProperty("interval", "10"));
            boolean wake = window(pc, interval);
            if (wake) {
                log("woken from DEEP SLEEP" + (lastSay.isEmpty() ? "" : " (" + lastSay + ")"));
                clearState();
                checkingIn = false;
                return;
            }
            checkingIn = false;
            log("DEEP SLEEP on: " + (lastSay.isEmpty() ? "no answer from the PC" : lastSay));
            sleeping = true;
            sleepNow(interval);
        } catch (IOException | RuntimeException e) { // the PC's address unreadable: awake
            log("sleep check-in: " + e.getMessage() + " - staying awake");
            clearState();
            checkingIn = false;
        }
    }

    /**
     * The window: hellos as the phone's (SleepCheck.helloDue) from the Pi's link port, true when the PC that put the rover
     * to sleep says wake (or a pilot came). No socket of its own: the answer comes through {@link #onPacket}.
     */
    boolean window(InetSocketAddress pc, int interval) {
        askedPc = pc;
        answer = -1;
        long open = System.nanoTime() / 1_000_000L, last = Long.MIN_VALUE / 2;
        byte[] hello = {PacketIds.SLEEP_HELLO, (byte) 255, 0, (byte) interval, 0, 0, 0, 0};
        try {
            while (true) {
                long now = System.nanoTime() / 1_000_000L;
                int a = answer;
                if (a >= 0) {
                    lastSay = a == 1 ? "the PC says wake" : "the PC says sleep on";
                    return a == 1;
                }
                if (now - open >= WINDOW_MS) return false;
                if (host != null && host.pilotFresh()) {
                    lastSay = "a pilot connected";
                    return true;
                }
                if (SleepCheck.helloDue(false, false, now - open, now - last)) {
                    last = now;
                    env.sendTo(pc, hello);
                }
                try {
                    Thread.sleep(50);
                } catch (InterruptedException e) {
                    return true; // the program ends: awake
                }
            }
        } finally {
            askedPc = null;
        }
    }

    /**
     * A packet that came to the Pi's link port from outside the pilot's session (PiLink: Tailscale peers only): a
     * SLEEP_ANSWER counts only during the check-in and only from the PC that put the rover to sleep (its address).
     * @return true: a SLEEP_ANSWER (taken or dropped), false: not this part's
     */
    public boolean onPacket(byte[] d, int len, InetSocketAddress from) {
        if (d == null || len < 2 || d[0] != PacketIds.SLEEP_ANSWER) return false;
        InetSocketAddress pc = askedPc;
        if (pc == null || from == null || !pc.getAddress().equals(from.getAddress())) return true; // a stranger's, or none asked
        answer = d[1] != 0 ? 1 : 0;
        return true;
    }

    // ------------------------------------------------------------------ the state that outlives the halt

    private Path file() {
        return host == null || host.stateDir() == null ? null : host.stateDir().resolve(STATE_FILE);
    }

    private Properties state() {
        Path f = file();
        if (f == null || !Files.isReadable(f)) return null;
        try (var r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
            Properties p = new Properties();
            p.load(r);
            return p.getProperty("pc") == null ? null : p;
        } catch (IOException e) {
            return null;
        }
    }

    private void saveState(InetSocketAddress pc, int interval) {
        Path f = file();
        if (f == null || pc == null) return;
        try {
            Files.createDirectories(f.getParent());
            Path tmp = f.resolveSibling(STATE_FILE + ".tmp");
            Files.writeString(tmp, "pc=" + pc.getAddress().getHostAddress() + "\nport=" + pc.getPort() + "\ninterval=" + interval + "\n",
                    StandardCharsets.UTF_8);
            Files.move(tmp, f, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            log("DEEP SLEEP: the check-in address not kept: " + e.getMessage());
        }
    }

    private void clearState() {
        Path f = file();
        try {
            if (f != null) Files.deleteIfExists(f);
        } catch (IOException ignored) {
            // the next start checks in once more
        }
    }

    private void log(String line) {
        PiPart.Host h = host;
        if (h != null) h.log(line);
    }
}
