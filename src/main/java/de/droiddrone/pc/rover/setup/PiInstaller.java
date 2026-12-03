package de.droiddrone.pc.rover.setup;

import de.droiddrone.pc.Names;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Rover round 8, the Pi install page's CHECK and INSTALL for a Pi with a fresh Raspberry Pi OS, SSH with a user and a
 * password, and Tailscale logged in. CHECK logs in and says what it found, changing nothing. INSTALL, each step said and
 * safe to run again, each failure one plain line (what failed, what the pilot does):
 * <ol>
 * <li>this PC's SSH key onto the Pi (made when this PC has none), so later updates and the scripts need no password;</li>
 * <li>the rover program sent (whole, checked by SHA-256) and installed by its own install.sh --no-start: a system
 * service when sudo works (the password to sudo -S on the channel's input only; Java and ffmpeg by apt, the bundled Java
 * when the Pi has no internet), else the user mode;</li>
 * <li>the settings (NAME, PORT, CAMERA_URL, FC) written by install.sh in that same run;</li>
 * <li>the pilot's link key from this PC's settings, on the channel's input as the login user;</li>
 * <li>(install.sh, step 2) starts at boot without a login (linger in user mode), dialout, ModemManager off the Pixhawk;</li>
 * <li>install.sh --start - refused by the script itself without the key - and the page waits until the rover ANSWERS
 * BY ITS NAME on the tailnet: "RoverBravo found".</li>
 * </ol>
 * Nothing on the Pi starts before the key and the settings are there (2 Dec: a start without the key looped and the
 * install hung). The password is wiped when CHECK or INSTALL ends, and never logged, saved or part of a command.
 */
public final class PiInstaller {
    /** Logs in (the app: {@link SshShell}; the tests: the same against an SSH server playing the Pi). */
    public interface Connector {
        PiShell open(PiLogin login) throws PiFailure;
    }

    /** The app's own discovery: does the rover answer by its name? */
    public interface Finder {
        /** One try, a second or two: the address that answers as this rover now (it is asked at piAddress too), or null. */
        String answers(String name, String piAddress) throws InterruptedException;

        /** Another device that answers by this name now (its address), or null. */
        default String elsewhere(String name, String piAddress) {
            return null;
        }
    }

    static final long FACTS_MS = 30_000, SHORT_MS = 30_000, INSTALL_MS = 45 * 60_000L, START_MS = 2 * 60_000L;
    /** Free space wanted on the Pi: the program, the bundled Java when sent, apt's Java and ffmpeg when missing (MB). */
    static final long PROGRAM_MB = 50, JRE_MB = 250, APT_JAVA_MB = 250, APT_FFMPEG_MB = 250;

    private final Connector connector;
    private final Supplier<RoverBundle> bundle;
    private final Supplier<String> linkKey;
    private final PcSshKey pcKey;
    private final Finder finder;
    /** How long the page waits for the rover to answer by its name, and how often it asks. */
    volatile long nameWaitMs = 120_000, nameEveryMs = 2000;
    /** This PC's clock (s), for the Pi's clock's check. */
    volatile LongSupplier clockS = () -> System.currentTimeMillis() / 1000;

    public PiInstaller(Connector connector, Supplier<RoverBundle> bundle, Supplier<String> linkKey, PcSshKey pcKey, Finder finder) {
        this.connector = connector;
        this.bundle = bundle;
        this.linkKey = linkKey;
        this.pcKey = pcKey;
        this.finder = finder;
    }

    // ------------------------------------------------------------------ CHECK

    /** Logs in, says what it found; changes nothing on the Pi. The login is wiped when it ends. */
    public RoverSetupSteps.Outcome check(PiLogin login, Consumer<String> log) {
        try {
            loginFields(login);
            try (PiShell sh = connector.open(login)) {
                log.accept("Logged in to " + login.host + " as " + login.user + ".");
                PiFacts f = facts(sh);
                log.accept("System: " + f.system() + ".");
                log.accept("Disk free: " + mb(f.diskFreeKb()) + ". Clock: " + clock(f) + ".");
                log.accept("Tailscale: " + (f.tailscale().isEmpty() ? "not up." : f.tailscale() + "."));
                PiScripts.Root root = root(sh, login, f, log);
                boolean user = root == PiScripts.Root.USER_MODE;
                log.accept("Java 21: " + (f.javaMajor() >= 21 ? "yes." : f.java21(user) ? "the bundled one."
                        : f.javaMajor() > 0 ? "no (Java " + f.javaMajor() + ")." : "none."));
                log.accept("ffmpeg (the camera): " + (f.ffmpeg() ? "yes." : "none."));
                log.accept("Internet for apt: " + (f.internet() ? "yes." : "no."));
                log.accept("Rover program: " + roverThere(f) + ".");
                RoverBundle b = bundle.get();
                log.accept(b == null ? "To send: none on this PC." : "To send: rover program " + b.build() + ".");
                Plan p = plan(f, root, b, login);
                if (keyProblem(linkKey.get()) != null) throw new PiFailure(keyProblem(linkKey.get()));
                return RoverSetupSteps.Outcome.ok("Ready to INSTALL" + (p.note == null ? "." : ". " + p.note));
            }
        } catch (PiFailure e) {
            return RoverSetupSteps.Outcome.no("Not ready: " + e.line());
        } catch (IOException e) {
            return RoverSetupSteps.Outcome.no(broken("the check", e));
        } finally {
            login.wipe();
        }
    }

    // ------------------------------------------------------------------ INSTALL

    /** The six steps, then the wait for the name. The login is wiped when it ends. */
    public RoverSetupSteps.Outcome install(PiLogin login, PiSettings s, Consumer<String> log) {
        String doing = "the login";
        String where = login.toString();
        String name = s.name(), piAddress;
        try {
            loginFields(login);
            if (!Names.isValidName(name, Names.Kind.ROVER) || Names.letterOf(name) < 0) {
                throw new PiFailure("ROVER NAME: RoverAlpha, RoverBravo ... RoverZulu.");
            }
            String key = linkKey.get();
            if (keyProblem(key) != null) throw new PiFailure(keyProblem(key));
            RoverBundle b = bundle.get();
            if (b == null) throw new PiFailure(RoverBundle.MISSING);
            try (PiShell sh = connector.open(login)) {
                log.accept("Logged in to " + login.host + " as " + login.user + ".");
                doing = "the check";
                PiFacts f = facts(sh);
                PiScripts.Root root = root(sh, login, f, log);
                boolean user = root == PiScripts.Root.USER_MODE;
                Plan plan = plan(f, root, b, login);
                piAddress = f.tailscale();
                String other = finder.elsewhere(name, piAddress);
                if (other != null) throw new PiFailure(name + " is taken: another device answers by it (" + other + "). Pick another ROVER NAME.");
                long skew = Math.abs(f.clockS() - clockS.getAsLong());
                if (f.clockS() > 0 && skew > 300) log.accept("Note: the Pi's clock is " + skew / 60 + " min off - apt may refuse until it is right.");
                if (plan.note != null) log.accept("Note: " + plan.note);

                doing = "this PC's SSH key";
                String pub = pcKey.get();
                if (pub == null) {
                    log.accept("1/6 This PC's SSH key: none, and none could be made (ssh-keygen) - later updates by script ask for the password.");
                } else {
                    PiShell.Answer a = sh.run(PiScripts.PC_KEY, text(pub + "\n"), SHORT_MS);
                    if (!a.ok()) throw new PiFailure("This PC's SSH key could not be put on the Pi: " + a.lastWords() + ". INSTALL again.");
                    log.accept("1/6 This PC's SSH key: " + (a.out().contains("KEYADDED") ? "put on the Pi." : "on the Pi already."));
                }

                doing = "sending the program";
                send(sh, b.program(), log);
                if (plan.jre != null) send(sh, plan.jre, log);
                PiShell.Answer sc = sh.run(PiScripts.script(b.program().getFileName().toString(), b.top()), null, SHORT_MS);
                if (!sc.ok()) throw new PiFailure("The rover program on the Pi could not be opened: " + sc.lastWords() + ". INSTALL again.");
                log.accept("2/6 Rover program " + b.build() + " on the Pi. Installing" + (user ? " (user mode)" : "")
                        + (!f.java21(user) && plan.jre == null ? ": Java by apt, some minutes" : "") + " ...");

                doing = "the install";
                PiShell.Answer in = sudo(sh, login, root, PiScripts.install(root, f.home(), login.user, b.program().getFileName().toString(),
                        plan.jre == null ? null : plan.jre.getFileName().toString(), s), INSTALL_MS);
                if (!in.ok()) throw new PiFailure("The install on the Pi stopped: " + scriptWords(in) + ". Fix that, then INSTALL again.");
                for (String w : notes(in)) log.accept("Note: " + w);
                log.accept("2/6 Installed: " + (user ? "user mode (the service of " + login.user + ", nothing as root)." : "system service."));
                log.accept("3/6 Settings: " + name + (s.port().isEmpty() ? "" : ", port " + s.port()) + ", camera " + s.cameraUrl()
                        + ", Pixhawk " + (PiSettings.FC_USB.equals(s.fc()) ? "by USB" : s.fc()) + ".");

                doing = "the link key";
                PiShell.Answer k = sh.run(PiScripts.linkKey(user), text("key=" + key + "\n"), SHORT_MS);
                if (!k.ok() || !k.out().contains("KEYSET")) throw new PiFailure("The link key could not be written on the Pi: " + k.lastWords() + ". INSTALL again.");
                log.accept("4/6 Link key: set (this PC's).");
                log.accept("5/6 Starts at boot" + (user ? " without a login (linger)." : ": system service; Pixhawk port (dialout) and ModemManager seen to."));

                doing = "the start";
                PiShell.Answer st = sudo(sh, login, root, PiScripts.start(root, f.home()), START_MS);
                if (st.exit() == 3) {
                    throw new PiFailure("Installed, but the rover program stops at once. Its log: tools\\rover\\pi-logs.ps1 -Pi " + where);
                }
                if (!st.ok()) throw new PiFailure("Not started: " + scriptWords(st) + ". INSTALL again.");
                sh.run(PiScripts.TIDY, null, SHORT_MS);
                log.accept("6/6 Started. Waiting for " + name + " to answer (up to " + Math.max(1, nameWaitMs / 60_000) + " min) ...");
            }
        } catch (PiFailure e) {
            return RoverSetupSteps.Outcome.no(e.line());
        } catch (IOException e) {
            return RoverSetupSteps.Outcome.no(broken(doing, e));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return RoverSetupSteps.Outcome.no("Stopped during " + doing + ": INSTALL again.");
        } finally {
            login.wipe();
        }
        try {
            String at = waitForName(name, piAddress);
            if (at != null) return RoverSetupSteps.Outcome.ok(name + " found (" + at + ").");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return RoverSetupSteps.Outcome.no(name + " started but does not answer by its name. Is this PC's link on, with the same key? "
                + "Its log: tools\\rover\\pi-logs.ps1 -Pi " + where);
    }

    private String waitForName(String name, String piAddress) throws InterruptedException {
        long end = System.nanoTime() + nameWaitMs * 1_000_000L;
        while (true) {
            String at = finder.answers(name, piAddress);
            if (at != null) return at;
            if (System.nanoTime() > end) return null;
            Thread.sleep(nameEveryMs);
        }
    }

    // ------------------------------------------------------------------ the parts

    /** What the page's fields must hold before anything is tried. */
    static void loginFields(PiLogin login) throws PiFailure {
        if (login.host.isEmpty() || !login.host.matches("[A-Za-z0-9._:%\\[\\]-]+")) {
            throw new PiFailure("PI: pick the Pi from the list, or type its Tailscale name or address.");
        }
        if (!login.user.matches("[a-z_][a-z0-9_-]{0,31}")) throw new PiFailure("USER: the Pi's login, like admin.");
        if (!login.hasPassword()) throw new PiFailure("PASSWORD: the Pi user's password.");
    }

    static String keyProblem(String key) {
        if (key == null || key.isBlank()) return "This PC has no link key yet: SETUP > First-time setup first.";
        if (!key.matches("[\\x21-\\x7e]+")) return "This PC's link key has characters the Pi's settings cannot hold.";
        return null;
    }

    private static PiFacts facts(PiShell sh) throws IOException, PiFailure {
        PiShell.Answer a = sh.run(PiScripts.FACTS, null, FACTS_MS);
        if (!PiFacts.complete(a)) throw new PiFailure("The Pi's answer was cut short: CHECK again.");
        return PiFacts.parse(a);
    }

    /** sudo: without a password, with this one (sudo -S, the password on the input only), or not: the user mode. */
    private static PiScripts.Root root(PiShell sh, PiLogin login, PiFacts f, Consumer<String> log) throws IOException {
        if (f.sudoWithoutPassword()) {
            log.accept("sudo: works (no password asked): system service.");
            return PiScripts.Root.SUDO_NOPASS;
        }
        PiShell.Answer a = withPassword(sh, login, PiScripts.SUDO_CHECK, SHORT_MS);
        if (a.ok()) {
            log.accept("sudo: works with this password: system service.");
            return PiScripts.Root.SUDO_PASSWORD;
        }
        String e = a.err().toLowerCase(java.util.Locale.ROOT);
        boolean refused = e.contains("sudoers") || e.contains("not allowed") || e.contains("may not run");
        log.accept("sudo: " + (refused ? login.user + " may not use it" : "does not take this password") + ": user mode (nothing as root).");
        return PiScripts.Root.USER_MODE;
    }

    /** A command as root: with sudo -S, the password is the input's one line (wiped once the command ended). */
    private static PiShell.Answer sudo(PiShell sh, PiLogin login, PiScripts.Root root, String command, long ms) throws IOException {
        return root == PiScripts.Root.SUDO_PASSWORD ? withPassword(sh, login, command, ms) : sh.run(command, null, ms);
    }

    private static PiShell.Answer withPassword(PiShell sh, PiLogin login, String command, long ms) throws IOException {
        byte[] line = login.sudoLine();
        try {
            return sh.run(command, new ByteArrayInputStream(line), ms);
        } finally {
            PiLogin.wipe(line);
        }
    }

    /** What INSTALL will do, or why it cannot: the Pi's machine, Tailscale, the mode, Java, ffmpeg, the disk. */
    record Plan(Path jre, String note) {
    }

    private static Plan plan(PiFacts f, PiScripts.Root root, RoverBundle b, PiLogin login) throws PiFailure {
        boolean user = root == PiScripts.Root.USER_MODE;
        if (f.home().isEmpty()) throw new PiFailure("The Pi did not say its user's home folder: CHECK again.");
        if (!f.arm64()) throw new PiFailure("The Pi runs " + (f.arch().isEmpty() ? "an unknown system" : f.arch())
                + ", not 64-bit ARM: write Raspberry Pi OS (64-bit) onto its card.");
        if (f.tailscale().isEmpty()) throw new PiFailure("Tailscale is not up on the Pi: on the Pi run  sudo tailscale up  then CHECK again.");
        if (user && !f.roverSystem().isEmpty()) {
            throw new PiFailure("This Pi has the rover program as a system service, and sudo does not work for " + login.user
                    + ": give " + login.user + " sudo, then INSTALL again.");
        }
        if (!user && !f.roverUser().isEmpty()) {
            throw new PiFailure("This Pi has the rover program in user mode: on the Pi run  ~/draupne-rover/current/uninstall.sh  "
                    + "then INSTALL again (it then goes in as a system service).");
        }
        if (b == null) throw new PiFailure(RoverBundle.MISSING);
        Path jre = null;
        String note = null;
        long needMb = PROGRAM_MB;
        if (!f.java21(user)) {
            if (!user && f.internet()) needMb += APT_JAVA_MB;
            else if (b.jre() != null) {
                jre = b.jre();
                needMb += JRE_MB;
            } else if (user) {
                throw new PiFailure("No Java 21 on the Pi, and the user mode installs nothing: on the Pi run  sudo apt-get install -y "
                        + "openjdk-21-jre-headless  (or make the bundled Java here: gradlew roverJre), then INSTALL again.");
            } else {
                throw new PiFailure("No Java 21 on the Pi and no internet for apt: give the Pi internet (the router's mobile data), "
                        + "or make the bundled Java here (gradlew roverJre), then INSTALL again.");
            }
        }
        if (!f.ffmpeg()) {
            if (user) throw new PiFailure("No ffmpeg on the Pi, and the user mode installs nothing: on the Pi run  sudo apt-get install -y ffmpeg  "
                    + "then INSTALL again.");
            if (f.internet()) needMb += APT_FFMPEG_MB;
            else note = "no ffmpeg and no internet: no camera picture until the Pi has ffmpeg (INSTALL again with internet).";
        }
        long freeKb = user ? f.homeFreeKb() : f.diskFreeKb();
        if (freeKb >= 0 && freeKb / 1024 < needMb) {
            throw new PiFailure("The Pi has " + freeKb / 1024 + " MB free, " + needMb + " MB are needed: free some space on its card, then INSTALL again.");
        }
        return new Plan(jre, note);
    }

    /** A file into the Pi's upload folder - not again when it is there whole (the same SHA-256). */
    private static void send(PiShell sh, Path file, Consumer<String> log) throws IOException, PiFailure {
        String n = file.getFileName().toString();
        String sha = RoverBundle.sha256(file);
        PiShell.Answer have = sh.run(PiScripts.have(n), null, SHORT_MS);
        if (have.ok() && have.out().strip().equals(sha)) {
            log.accept("2/6 " + n + ": on the Pi already.");
            return;
        }
        long size = Files.size(file);
        log.accept(String.format(java.util.Locale.ROOT, "2/6 Sending %s (%.1f MB) ...", n, size / 1048576.0));
        PiShell.Answer a;
        try (InputStream in = Files.newInputStream(file)) {
            a = sh.run(PiScripts.upload(n, sha), in, 60_000 + size / 25); // at least 25 kB/s
        }
        if (a.ok() && a.out().contains("UPLOADED")) return;
        if (a.err().contains("No space left")) throw new PiFailure("The Pi's disk is full: free some space on its card, then INSTALL again.");
        if (a.out().contains("DAMAGED")) throw new PiFailure(n + " arrived damaged: INSTALL again.");
        throw new PiFailure("Sending " + n + " failed: " + a.lastWords() + ". INSTALL again.");
    }

    /** install.sh's ERROR line (its reason), else its last words. */
    private static String scriptWords(PiShell.Answer a) {
        for (String s : new String[]{a.err(), a.out()}) {
            for (String l : s.split("\n")) if (l.startsWith("ERROR: ")) return l.substring("ERROR: ".length()).strip();
        }
        String w = a.lastWords();
        return w.isEmpty() ? "exit " + a.exit() : w;
    }

    /** install.sh's warnings (what the Pi's owner may still do), without their prefix. */
    private static java.util.List<String> notes(PiShell.Answer a) {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String l : a.err().split("\n")) if (l.startsWith("WARNING: ")) out.add(l.substring("WARNING: ".length()).strip());
        return out;
    }

    private static String broken(String doing, IOException e) {
        if (e instanceof PiShell.TimedOut) return "No end to " + doing + " (" + e.getMessage() + "): check the Pi's network, then INSTALL again.";
        return "The connection to the Pi broke during " + doing + ": check its network, then try again (what is done stays done).";
    }

    private static InputStream text(String s) {
        return new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8));
    }

    private static String roverThere(PiFacts f) {
        if (!f.roverSystem().isEmpty()) return PiFacts.build(f.roverSystem()) + " (system service)" + named(f.nameSystem());
        if (!f.roverUser().isEmpty()) return PiFacts.build(f.roverUser()) + " (user mode)" + named(f.nameUser());
        return "none";
    }

    private static String named(String n) {
        return n == null || n.isEmpty() ? "" : ", named " + n;
    }

    private static String mb(long kb) {
        if (kb < 0) return "unknown";
        return kb >= 1024 * 1024 ? String.format(java.util.Locale.ROOT, "%.1f GB", kb / 1048576.0) : kb / 1024 + " MB";
    }

    private String clock(PiFacts f) {
        if (f.clockS() <= 0) return "unknown";
        long skew = Math.abs(f.clockS() - clockS.getAsLong());
        return skew <= 300 ? "right" : skew / 60 + " min off";
    }
}
