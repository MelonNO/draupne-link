package de.droiddrone.pc.rover.setup;

import com.jcraft.jsch.JSch;
import com.jcraft.jsch.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 8, the Pi install's CHECK and INSTALL against an SSH server inside the test that plays a Pi with a fresh
 * Raspberry Pi OS ({@link FakePiServer}): the real SSH client, the real commands. What a pilot gets on a good day, the
 * order (settings and the link key before any start), "found by its name", and the password's rule: never in a
 * command, a log line (also not JSch's, switched on here at every level), a file on either side - only on sudo's input.
 */
class PiInstallerTest {
    /** A made-up password with a space, quotes and a non-ASCII letter (never a real one). */
    static final String PASSWORD = "Made-up pw 'æ' 7731!";
    static final String LINK_KEY = "made-up-link-key-0042";
    static final String PC_KEY = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAImadeuptestkey draupne-link";

    @TempDir
    Path dir;
    FakePiServer pi;
    Path known, sshDir;
    RoverBundle bundle;
    final List<String> log = new CopyOnWriteArrayList<>(), jschLog = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        pi = new FakePiServer(PASSWORD);
        known = dir.resolve("pc").resolve(".ssh").resolve("known_hosts");
        sshDir = known.getParent();
        Files.createDirectories(sshDir);
        Files.writeString(sshDir.resolve("id_ed25519.pub"), PC_KEY + "\n");
        bundle = makeBundle(dir.resolve("bundle"), false);
        JSch.setLogger(new Logger() { // everything JSch says, to look for the password in
            public boolean isEnabled(int level) {
                return true;
            }

            public void log(int level, String message) {
                jschLog.add(message);
            }
        });
    }

    @AfterEach
    void tearDown() throws Exception {
        JSch.setLogger(null); // its own default again: nothing logged
        pi.close();
    }

    static RoverBundle makeBundle(Path d, boolean withJre) throws Exception {
        Files.createDirectories(d);
        byte[] b = new byte[300_000];
        new Random(8).nextBytes(b);
        Files.write(d.resolve("draupne-rover-9.9.9.tar.gz"), b);
        String props = "build=9.9.9-20261203-120000\nprogram=draupne-rover-9.9.9.tar.gz\njre=draupne-rover-jre-21.0.0_0.tar.gz\n";
        Files.writeString(d.resolve("bundle.properties"), props);
        if (withJre) {
            byte[] j = new byte[200_000];
            new Random(9).nextBytes(j);
            Files.write(d.resolve("draupne-rover-jre-21.0.0_0.tar.gz"), j);
        }
        return RoverBundle.in(d);
    }

    PiInstaller installer() {
        return installer(new PcSshKey(sshDir, p -> false));
    }

    PiInstaller installer(PcSshKey key) {
        PiInstaller i = new PiInstaller(login -> SshShell.open(login, known), () -> bundle, () -> LINK_KEY, key, finder());
        i.nameWaitMs = 3000;
        i.nameEveryMs = 20;
        return i;
    }

    /** The made-up discovery: the rover answers by the name in its conf, at its Tailscale address, once running with this key. */
    PiInstaller.Finder finder() {
        return (name, address) -> pi.running && LINK_KEY.equals(pi.linkKey) && name.equals(pi.conf.get("NAME"))
                && pi.tailscale.equals(address) ? address : null;
    }

    PiLogin login() {
        return new PiLogin("127.0.0.1", pi.port(), "admin", PASSWORD.toCharArray());
    }

    // ------------------------------------------------------------------ CHECK

    @Test
    void checkSaysWhatItFoundAndChangesNothing() throws Exception {
        RoverSetupSteps.Outcome o = installer().check(login(), log::add);
        assertTrue(o.done(), o.line() + " " + log);
        assertEquals("Ready to INSTALL.", o.line());
        String all = String.join("\n", log);
        assertTrue(all.contains("Logged in to 127.0.0.1 as admin."), all);
        assertTrue(all.contains("System: Debian GNU/Linux 12 (bookworm), 64-bit ARM, Raspberry Pi 5 Model B Rev 1.0."), all);
        assertTrue(all.contains("Tailscale: 100.64.0.7."), all);
        assertTrue(all.contains("sudo: works with this password: system service."), all);
        assertTrue(all.contains("Java 21: none."), all);
        assertTrue(all.contains("ffmpeg (the camera): none."), all);
        assertTrue(all.contains("Internet for apt: yes."), all);
        assertTrue(all.contains("Rover program: none."), all);
        assertTrue(all.contains("To send: rover program 9.9.9-20261203-120000."), all);
        assertEquals(List.of("facts", "sudo"), pi.steps(), "CHECK reads and asks sudo, nothing else");
        assertTrue(pi.uploads.isEmpty() && pi.authorizedKeys.isEmpty() && pi.mode.isEmpty() && pi.events.isEmpty(), "nothing changed");
    }

    // ------------------------------------------------------------------ INSTALL

    @Test
    void installsAFreshPiAndItIsFoundByItsName() throws Exception {
        RoverSetupSteps.Outcome o = installer().install(login(), PiSettings.of("RoverBravo", ""), log::add);
        assertTrue(o.done(), o.line() + "\n" + String.join("\n", log));
        assertEquals("RoverBravo found (100.64.0.7).", o.line(), "found - not only installed");
        assertEquals(List.of("facts", "sudo", "pckey", "have", "upload", "script", "install", "linkkey", "start", "tidy"), pi.steps());
        // the settings and the key were there before the start, and nothing started before
        assertEquals(List.of("install --no-start", "key", "start"), pi.events);
        assertEquals("RoverBravo", pi.confAtStart.get("NAME"));
        assertEquals("", pi.confAtStart.get("PORT"), "the program's own port");
        assertEquals(PiSettings.CAMERA, pi.confAtStart.get("CAMERA_URL"));
        assertEquals("rtsp://192.168.144.25:8554/main.264", pi.confAtStart.get("CAMERA_URL"));
        assertEquals(PiSettings.FC_USB, pi.confAtStart.get("FC"), "the Pixhawk by USB");
        assertEquals(LINK_KEY, pi.keyAtStart);
        assertEquals("system", pi.mode, "sudo works with the password: the system service");
        assertTrue(pi.java.contains("\"21"), "Java by apt");
        assertTrue(pi.ffmpeg, "ffmpeg by apt");
        assertEquals(List.of(PC_KEY), pi.authorizedKeys, "this PC's key on the Pi");
        assertTrue(pi.uploads.isEmpty(), "the upload folder tidied away");
        String all = String.join("\n", log);
        for (String step : List.of("1/6 This PC's SSH key: put on the Pi.", "2/6 Installed: system service.", "3/6 Settings: RoverBravo, camera "
                + PiSettings.CAMERA + ", Pixhawk by USB.", "4/6 Link key: set (this PC's).", "5/6 Starts at boot: system service",
                "6/6 Started. Waiting for RoverBravo to answer")) {
            assertTrue(all.contains(step), step + " in:\n" + all);
        }
        // the install ran as root with sudo -S, the start too; the key went as the login user
        assertTrue(cmd("install").startsWith("# draupne-install\nsudo -S -k -p '' -- bash -c "), cmd("install"));
        assertTrue(cmd("install").contains("--no-start"), cmd("install"));
        assertFalse(cmd("linkkey").contains("sudo"), "the key is written by the login user");
    }

    @Test
    void aPortOtherThanTheProgramsOwnGoesIntoTheSettings() throws Exception {
        RoverSetupSteps.Outcome o = installer().install(login(), PiSettings.of("RoverCharlie", PiSettings.portFor(7101)), log::add);
        assertTrue(o.done(), o.line() + " " + log);
        assertEquals("7101", pi.confAtStart.get("PORT"));
        assertEquals("", PiSettings.portFor(de.droiddrone.rover.pi.PiLink.DEFAULT_PORT), "this PC on the program's own port: empty");
    }

    @Test
    void thePasswordGoesOnlyToSudoAndIsNeverInACommandALogOrAFile() throws Exception {
        char[] typed = PASSWORD.toCharArray();
        PiLogin login = new PiLogin("127.0.0.1", pi.port(), "admin", typed);
        RoverSetupSteps.Outcome check = installer().check(login, log::add);
        assertTrue(check.done(), check.line());
        assertArrayEquals(new char[typed.length], typed, "the password wiped once CHECK ended");
        char[] typed2 = PASSWORD.toCharArray();
        RoverSetupSteps.Outcome o = installer().install(new PiLogin("127.0.0.1", pi.port(), "admin", typed2), PiSettings.of("RoverBravo", ""), log::add);
        assertTrue(o.done(), o.line() + " " + log);
        assertArrayEquals(new char[typed2.length], typed2, "the password wiped once INSTALL ended");

        assertNoPassword(pi, log, jschLog, List.of(check.line(), o.line()), dir);
        assertFalse(jschLog.isEmpty(), "JSch's log was on (and said nothing of the password)");
        // on sudo's input only, as its one line, and only for sudo -S
        int withPassword = 0;
        for (FakePiServer.Received r : pi.received) {
            String in = new String(r.input(), StandardCharsets.UTF_8);
            if (in.contains(PASSWORD)) {
                withPassword++;
                assertEquals(PASSWORD + "\n", in, "the password alone on its line: " + r.step());
                assertTrue(r.command().contains("\nsudo -S -k -p '' "), "only sudo -S reads it: " + r.step());
            }
        }
        assertEquals(4, withPassword, "CHECK's and INSTALL's sudo check, the install, the start");
    }

    /** The password is in no command, no log line, no outcome, no file on the Pi, no file on the PC side. */
    static void assertNoPassword(FakePiServer pi, List<String> log, List<String> jschLog, List<String> outcomes, Path pcFiles) throws Exception {
        byte[] pwBytes = PASSWORD.getBytes(StandardCharsets.UTF_8);
        for (FakePiServer.Received r : pi.received) assertFalse(r.command().contains(PASSWORD) || r.command().contains("7731"), "a command: " + r.step());
        for (String l : log) assertFalse(l.contains(PASSWORD) || l.contains("7731"), "a log line: " + l);
        for (String l : jschLog) assertFalse(l.contains(PASSWORD) || l.contains("7731"), "JSch's log: " + l);
        for (String l : outcomes) assertFalse(l.contains("7731"), "an outcome: " + l);
        for (byte[] f : pi.uploads.values()) assertFalse(contains(f, pwBytes), "a file sent to the Pi");
        assertFalse(pi.conf.toString().contains("7731") || pi.linkKey.contains("7731"), "the Pi's settings");
        List<Path> files = new ArrayList<>();
        try (Stream<Path> s = Files.walk(pcFiles)) {
            s.filter(Files::isRegularFile).forEach(files::add);
        }
        assertFalse(files.isEmpty());
        for (Path f : files) assertFalse(contains(Files.readAllBytes(f), pwBytes), "a file on the PC side: " + f);
    }

    static boolean contains(byte[] hay, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= hay.length; i++) {
            for (int j = 0; j < needle.length; j++) if (hay[i + j] != needle[j]) continue outer;
            return true;
        }
        return false;
    }

    @Test
    void runTwiceChangesNothingMore() throws Exception {
        assertTrue(installer().install(login(), PiSettings.of("RoverBravo", ""), log::add).done(), String.join("\n", log));
        java.util.Map<String, String> conf = new java.util.LinkedHashMap<>(pi.conf);
        String current = pi.current;
        log.clear();
        RoverSetupSteps.Outcome again = installer().install(login(), PiSettings.of("RoverBravo", ""), log::add);
        assertTrue(again.done(), again.line() + " " + log);
        assertEquals("RoverBravo found (100.64.0.7).", again.line());
        assertEquals(List.of(PC_KEY), pi.authorizedKeys, "this PC's key once");
        assertTrue(String.join("\n", log).contains("1/6 This PC's SSH key: on the Pi already."), String.join("\n", log));
        assertEquals(conf, pi.conf, "the same settings");
        assertEquals(current, pi.current, "the same release");
        assertEquals("", pi.previous, "no release pushed out by the same one");
        assertEquals(LINK_KEY, pi.linkKey);
        assertEquals(List.of("install --no-start", "key", "start", "install --no-start", "key", "start"), pi.events);
    }

    String cmd(String step) {
        for (FakePiServer.Received r : pi.received) if (r.step().equals(step)) return r.command();
        throw new AssertionError("no " + step + " in " + pi.steps());
    }
}
