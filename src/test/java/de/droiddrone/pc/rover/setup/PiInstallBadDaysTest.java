package de.droiddrone.pc.rover.setup;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static de.droiddrone.pc.rover.setup.PiInstallerTest.LINK_KEY;
import static de.droiddrone.pc.rover.setup.PiInstallerTest.PASSWORD;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Round 8, the Pi install's bad days against the SSH server playing the Pi: each ends in one plain line (what failed,
 * what the pilot does), in its time, changing nothing it should not - and the next INSTALL goes on.
 */
class PiInstallBadDaysTest {
    @TempDir
    Path dir;
    FakePiServer pi;
    Path known, sshDir;
    RoverBundle bundle;
    String linkKey = LINK_KEY;
    String elsewhere;
    final List<String> log = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        pi = new FakePiServer(PASSWORD);
        known = dir.resolve("pc").resolve(".ssh").resolve("known_hosts");
        sshDir = known.getParent();
        Files.createDirectories(sshDir);
        Files.writeString(sshDir.resolve("id_ed25519.pub"), PiInstallerTest.PC_KEY + "\n");
        bundle = PiInstallerTest.makeBundle(dir.resolve("bundle"), false);
    }

    @AfterEach
    void tearDown() throws Exception {
        pi.close();
    }

    PiInstaller installer() {
        PiInstaller.Finder f = new PiInstaller.Finder() {
            public String answers(String name, String address) {
                return pi.running && LINK_KEY.equals(pi.linkKey) && name.equals(pi.conf.get("NAME")) && pi.tailscale.equals(address) ? address : null;
            }

            public String elsewhere(String name, String address) {
                return elsewhere;
            }
        };
        PiInstaller i = new PiInstaller(login -> SshShell.open(login, known, 5000), () -> bundle, () -> linkKey, new PcSshKey(sshDir, p -> false), f);
        i.nameWaitMs = 2000;
        i.nameEveryMs = 20;
        return i;
    }

    PiLogin login() {
        return login(PASSWORD);
    }

    PiLogin login(String password) {
        return new PiLogin("127.0.0.1", pi.port(), "admin", password.toCharArray());
    }

    RoverSetupSteps.Outcome install() {
        return installer().install(login(), PiSettings.of("RoverBravo", ""), log::add);
    }

    boolean noPasswordOnAnyInput() {
        for (FakePiServer.Received r : pi.received) if (new String(r.input(), StandardCharsets.UTF_8).contains(PASSWORD)) return false;
        return true;
    }

    // ------------------------------------------------------------------ the login and the fields

    @Test
    void aWrongPasswordIsSaidAndNothingRuns() {
        RoverSetupSteps.Outcome c = installer().check(login("not the one"), log::add);
        assertEquals("Not ready: Wrong user or password for 127.0.0.1: check both, then CHECK again.", c.line());
        RoverSetupSteps.Outcome i = installer().install(login("not the one"), PiSettings.of("RoverBravo", ""), log::add);
        assertEquals("Wrong user or password for 127.0.0.1: check both, then CHECK again.", i.line());
        assertTrue(pi.received.isEmpty(), "nothing ran: " + pi.steps());
    }

    @Test
    void emptyFieldsAreSaidBeforeAnythingIsTried() {
        assertEquals("PASSWORD: the Pi user's password.", installer().install(login(""), PiSettings.of("RoverBravo", ""), log::add).line());
        assertEquals("PI: pick the Pi from the list, or type its Tailscale name or address.",
                installer().install(new PiLogin("", 22, "admin", PASSWORD.toCharArray()), PiSettings.of("RoverBravo", ""), log::add).line());
        assertEquals("PI: pick the Pi from the list, or type its Tailscale name or address.",
                installer().check(new PiLogin("a b", 22, "admin", PASSWORD.toCharArray()), log::add).line().replace("Not ready: ", ""));
        assertEquals("USER: the Pi's login, like admin.",
                installer().install(new PiLogin("127.0.0.1", pi.port(), "Admin;x", PASSWORD.toCharArray()), PiSettings.of("RoverBravo", ""), log::add).line());
        assertEquals("ROVER NAME: RoverAlpha, RoverBravo ... RoverZulu.", installer().install(login(), PiSettings.of("Bravo", ""), log::add).line());
        assertEquals("ROVER NAME: RoverAlpha, RoverBravo ... RoverZulu.", installer().install(login(), PiSettings.of("RoverNew", ""), log::add).line());
        assertTrue(pi.received.isEmpty(), "nothing ran: " + pi.steps());
    }

    @Test
    void noLinkKeyOrNoProgramIsSaidBeforeTheLogin() {
        linkKey = "";
        assertEquals("This PC has no link key yet: SETUP > First-time setup first.", install().line());
        linkKey = LINK_KEY;
        bundle = null;
        assertEquals(RoverBundle.MISSING, install().line());
        assertTrue(pi.received.isEmpty(), "nothing ran: " + pi.steps());
    }

    // ------------------------------------------------------------------ sudo

    @Test
    void sudoRefusedInstallsInUserModeWithoutRoot() {
        pi.sudo = FakePiServer.Sudo.REFUSED;
        pi.java = "openjdk version \"21.0.5\" 2024-10-15";
        pi.ffmpeg = true;
        RoverSetupSteps.Outcome o = install();
        assertTrue(o.done(), o.line() + " " + log);
        assertEquals("user", pi.mode);
        assertTrue(String.join("\n", log).contains("sudo: admin may not use it: user mode (nothing as root)."), String.join("\n", log));
        assertTrue(String.join("\n", log).contains("5/6 Starts at boot without a login (linger)."), String.join("\n", log));
        for (FakePiServer.Received r : pi.received) {
            if (r.step().equals("sudo") || r.step().equals("facts")) continue; // the one try, and CHECK's "sudo -n true"
            assertFalse(r.command().contains("sudo "), r.step() + " ran with sudo");
            assertFalse(new String(r.input(), StandardCharsets.UTF_8).contains(PASSWORD), r.step() + " got the password");
        }
        assertEquals(List.of("install --no-start", "key", "start"), pi.events);
    }

    @Test
    void sudoNotTakingThePasswordAndNoFfmpegStopsBeforeSending() {
        pi.sudoPassword = "another made-up one";
        pi.java = "openjdk version \"21.0.5\" 2024-10-15";
        RoverSetupSteps.Outcome o = install();
        assertEquals("No ffmpeg on the Pi, and the user mode installs nothing: on the Pi run  sudo apt-get install -y ffmpeg  then INSTALL again.", o.line());
        assertTrue(String.join("\n", log).contains("sudo: does not take this password: user mode"), String.join("\n", log));
        assertEquals(List.of("facts", "sudo"), pi.steps(), "nothing sent");
    }

    @Test
    void sudoWithoutAPasswordNeverGetsIt() {
        pi.sudo = FakePiServer.Sudo.NOPASS;
        RoverSetupSteps.Outcome o = install();
        assertTrue(o.done(), o.line() + " " + log);
        assertEquals("system", pi.mode);
        assertTrue(noPasswordOnAnyInput(), "the password went nowhere");
        assertFalse(pi.steps().contains("sudo"), "no sudo check with it");
    }

    // ------------------------------------------------------------------ no internet, the disk

    @Test
    void noInternetAndNoJavaSaysHowToGoOn() {
        pi.internet = false;
        RoverSetupSteps.Outcome o = install();
        assertEquals("No Java 21 on the Pi and no internet for apt: give the Pi internet (the router's mobile data), or make the bundled Java "
                + "here (gradlew roverJre), then INSTALL again.", o.line());
        assertEquals(List.of("facts", "sudo"), pi.steps(), "nothing sent");
    }

    @Test
    void noInternetSendsTheBundledJava() throws Exception {
        pi.internet = false;
        bundle = PiInstallerTest.makeBundle(dir.resolve("bundle-jre"), true);
        RoverSetupSteps.Outcome o = install();
        assertTrue(o.done(), o.line() + " " + log);
        assertTrue(pi.bundledJre, "the bundled Java installed");
        String install = pi.received.stream().filter(r -> r.step().equals("install")).findFirst().orElseThrow().command();
        assertTrue(install.contains("--jre "), install);
        assertTrue(String.join("\n", log).contains("Note: no ffmpeg and no internet: no camera picture"), String.join("\n", log));
    }

    @Test
    void aFullDiskStopsTheUpload() {
        pi.diskRoomBytes = 1000;
        RoverSetupSteps.Outcome o = install();
        assertEquals("The Pi's disk is full: free some space on its card, then INSTALL again.", o.line());
        assertFalse(pi.steps().contains("install"), "no install after a failed upload");
        assertTrue(pi.uploads.isEmpty());
    }

    @Test
    void tooLittleRoomIsSaidBeforeSending() {
        pi.diskKb = 100 * 1024;
        RoverSetupSteps.Outcome o = install();
        assertEquals("The Pi has 100 MB free, 550 MB are needed: free some space on its card, then INSTALL again.", o.line());
        assertEquals(List.of("facts", "sudo"), pi.steps());
    }

    // ------------------------------------------------------------------ the network

    @Test
    void aConnectionDroppedDuringTheUploadIsSaidAndTheNextInstallGoesOn() {
        pi.dropUploadAfter = 64_000;
        long t0 = System.nanoTime();
        RoverSetupSteps.Outcome o = install();
        assertEquals("The connection to the Pi broke during sending the program: check its network, then try again (what is done stays done).", o.line());
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 30_000, "said in its time");
        assertTrue(pi.events.isEmpty(), "nothing installed");
        pi.dropUploadAfter = -1;
        log.clear();
        RoverSetupSteps.Outcome again = install();
        assertEquals("RoverBravo found (100.64.0.7).", again.line(), String.join("\n", log));
        assertTrue(String.join("\n", log).contains("1/6 This PC's SSH key: on the Pi already."), "done stays done: " + log);
    }

    @Test
    void aPiThatNeverAnswersTheLoginEndsInItsTime() throws Exception {
        try (java.net.ServerSocket silent = new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            Thread t = new Thread(() -> {
                try {
                    java.net.Socket s = silent.accept(); // takes the connection and says nothing
                    Thread.sleep(30_000);
                    s.close();
                } catch (Exception ignored) {
                }
            });
            t.setDaemon(true);
            t.start();
            long t0 = System.nanoTime();
            RoverSetupSteps.Outcome o = installer().check(new PiLogin("127.0.0.1", silent.getLocalPort(), "admin", PASSWORD.toCharArray()), log::add);
            long ms = (System.nanoTime() - t0) / 1_000_000;
            assertFalse(o.done());
            assertEquals("Not ready: 127.0.0.1 does not answer: is the Pi on, and online in Tailscale? Then CHECK again.", o.line());
            assertTrue(ms < 15_000, "gave up after " + ms + " ms");
        }
    }

    @Test
    void aCommandThatNeverEndsEndsInItsTime() throws Exception {
        pi.hangOn = "facts";
        try (SshShell sh = SshShell.open(login(), known, 5000)) {
            long t0 = System.nanoTime();
            assertThrows(PiShell.TimedOut.class, () -> sh.run(PiScripts.FACTS, null, 500));
            assertTrue((System.nanoTime() - t0) / 1_000_000 < 5000, "ended in its time");
        }
    }

    @Test
    void aChangedHostKeyIsRefused() throws Exception {
        assertTrue(installer().check(login(), log::add).done(), String.join("\n", log));
        assertTrue(Files.readString(known).contains("[127.0.0.1]:" + pi.port() + " "), "the Pi's key kept for later: " + Files.readString(known));
        int port = pi.port();
        pi.close();
        pi = new FakePiServer(PASSWORD, port); // another Pi (a new SD card) on the same address: another host key
        RoverSetupSteps.Outcome o = installer().check(login(), log::add);
        assertEquals("Not ready: 127.0.0.1's SSH key is not the one this PC knew (a new SD card?). If so, run  ssh-keygen -R 127.0.0.1  "
                + "in PowerShell, then CHECK again.", o.line());
        assertTrue(pi.received.isEmpty(), "nothing ran on it");
    }

    // ------------------------------------------------------------------ the Pi itself

    @Test
    void notA64BitArmOrNoTailscaleIsSaid() {
        pi.arch = "armv7l";
        assertEquals("Not ready: The Pi runs armv7l, not 64-bit ARM: write Raspberry Pi OS (64-bit) onto its card.", installer().check(login(), log::add).line());
        pi.arch = "aarch64";
        pi.tailscale = "";
        assertEquals("Tailscale is not up on the Pi: on the Pi run  sudo tailscale up  then CHECK again.", install().line());
        assertFalse(pi.steps().contains("upload"));
    }

    @Test
    void anOlderRoverProgramIsUpdatedWithoutAStartBeforeTheKey() {
        pi.olderRoverProgram("1.0.73-20261201-101500", "RoverAlpha");
        RoverSetupSteps.Outcome c = installer().check(login(), log::add);
        assertTrue(c.done(), c.line());
        assertTrue(String.join("\n", log).contains("Rover program: 1.0.73-20261201-101500 (system service), named RoverAlpha."), String.join("\n", log));
        RoverSetupSteps.Outcome o = installer().install(login(), PiSettings.of("RoverAlpha", ""), log::add);
        assertEquals("RoverAlpha found (100.64.0.7).", o.line(), String.join("\n", log));
        assertEquals(List.of("install --no-start", "key", "start"), pi.events, "the old one ran on until the start");
        assertEquals("releases/1.0.73-20261201-101500", pi.previous, "the old release kept to go back to");
        assertEquals(LINK_KEY, pi.keyAtStart, "this PC's key");
    }

    @Test
    void aUserModeInstallOverASystemOneIsRefused() {
        pi.olderRoverProgram("1.0.73-20261201-101500", "RoverAlpha");
        pi.sudo = FakePiServer.Sudo.REFUSED;
        assertEquals("This Pi has the rover program as a system service, and sudo does not work for admin: give admin sudo, then INSTALL again.",
                install().line());
        assertFalse(pi.steps().contains("upload"));
    }

    @Test
    void aNameTakenByAnotherDeviceStopsBeforeAnything() {
        elsewhere = "100.64.0.9";
        assertEquals("RoverBravo is taken: another device answers by it (100.64.0.9). Pick another ROVER NAME.", install().line());
        assertEquals(List.of("facts", "sudo"), pi.steps());
    }

    @Test
    void aProgramThatStopsAtOnceIsSaid() {
        pi.startStops = true;
        assertEquals("Installed, but the rover program stops at once. Its log: tools\\rover\\pi-logs.ps1 -Pi admin@127.0.0.1:" + pi.port(), install().line());
    }

    @Test
    void startedButNotAnsweringByItsNameIsNotFound() {
        PiInstaller i = new PiInstaller(login -> SshShell.open(login, known, 5000), () -> bundle, () -> linkKey, new PcSshKey(sshDir, p -> false),
                (name, address) -> null);
        i.nameWaitMs = 300;
        i.nameEveryMs = 20;
        RoverSetupSteps.Outcome o = i.install(login(), PiSettings.of("RoverBravo", ""), log::add);
        assertFalse(o.done());
        assertEquals("RoverBravo started but does not answer by its name. Is this PC's link on, with the same key? Its log: "
                + "tools\\rover\\pi-logs.ps1 -Pi admin@127.0.0.1:" + pi.port(), o.line());
        assertTrue(pi.running, "it was started");
    }
}
